package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.mail.LeaveMail;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 결재 메일: 신청·승인·반려·취소·강제 취소·강제 등록 때 누가 받는지(받는 사람·참조), 한 대화로 묶이는지, 처리자가 어떻게 보이는지.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * <p>근거: 34ed854, fdb36e8, 1fe7892.
 */
@DisplayName("결재 메일")
class LeaveRequestServiceApprovalMailTest extends LeaveDecisionFixture {

    private static final String PART_MEMBER_EMAIL = "e13@company.com";
    private static final String PART_LEAD_EMAIL = "e7@company.com";

    // 신청하면 신청자(접수)와 결재 팀장(결재 요청)에게 메일이 따로 가고, 같은 제목이라 한 대화로 묶인다.
    @Test
    @DisplayName("신청하면 신청자에게 접수 메일 결재 팀장에게 결재 요청 메일이 간다")
    void applyingMailsReceiptToApplicantAndRequestToApproverLead() {
        // when: 파트원이 신청
        service.create(partMember.getId(), createForm());

        // then: 파트원·파트장에게 한 통씩, 같은 제목, 신청자 메일은 "결재 대기" 상태, 팀장 메일은 결재자용 Message-ID
        List<LeaveMail> mails = sentMails();
        assertThat(mails).extracting(LeaveMail::to)
                .containsExactlyInAnyOrder(List.of(PART_MEMBER_EMAIL), List.of(PART_LEAD_EMAIL));
        assertThat(mailTo(mails, PART_MEMBER_EMAIL).subject()).startsWith("[연차관리] 휴가 - 직원13 연차");
        assertThat(mailTo(mails, PART_MEMBER_EMAIL).text()).contains("처리 상태: 결재 대기").doesNotContain("결재: ");
        assertThat(mailTo(mails, PART_LEAD_EMAIL).subject()).isEqualTo(mailTo(mails, PART_MEMBER_EMAIL).subject());
        assertThat(mailTo(mails, PART_LEAD_EMAIL).messageId()).endsWith(".approver@company.com>");
    }

    // 메일은 받는 사람마다 따로 보내므로 표의 "수신자" 칸에 받는 사람 자신의 이름이 들어가야 한다.
    @Test
    @DisplayName("메일은 받는 사람마다 따로 가고 표의 수신자에 자기 이름이 들어간다")
    void mailsEachRecipientSeparatelyWithOwnNameInTable() {
        // when: 파트원이 신청
        service.create(partMember.getId(), createForm());

        // then: 신청자 메일 수신자는 직원13, 팀장 메일 수신자는 직원7, 팀장 메일 제목은 "휴가 결재 요청"
        List<LeaveMail> mails = sentMails();
        assertThat(mailTo(mails, PART_MEMBER_EMAIL).text()).contains("수신자: 직원13\n");
        assertThat(mailTo(mails, PART_LEAD_EMAIL).text()).contains("수신자: 직원7\n");
        assertThat(mailTo(mails, PART_LEAD_EMAIL).html()).contains(">휴가 결재 요청</h1>").contains(">직원7</td>");
    }

    // 담당 팀장이 직접 승인하면 팀장은 이미 아니까 신청자에게만 답장 메일을 보내고 팀장 안내 알림도 없다.
    @Test
    @DisplayName("담당 팀장이 승인하면 신청자에게만 답장 메일이 간다")
    void leadApprovalMailsOnlyApplicant() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 파트장이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 신청자에게만 한 통(참조 없음, 접수 메일에 대한 답장 "RE:"), 파트장 승인 안내 알림은 없다
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).isEmpty();
            assertThat(m.subject()).startsWith("RE: [연차관리] 휴가 - 직원13");
            assertThat(m.inReplyTo()).isEqualTo("<leave-" + request.getId() + "-0.applicant@company.com>");
            assertThat(m.text()).contains("직원13님의 휴가가 승인되었습니다").contains("처리자: 직원7 (팀장)");
        });
        verify(notificationService, never())
                .notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
    }

    // 담당 팀장이 아닌 사람이 처리하면 신청자에게 한 통 보내며 담당 팀장을 참조(CC)로 건다(fdb36e8).
    @Test
    @DisplayName("인사관리자가 승인하면 신청자에게 한 통을 보내며 담당 팀장을 참조로 건다")
    void hrApprovalMailsApplicantOnceWithLeadCc() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 신청자에게 한 통(참조 파트장), 접수·결재 요청 메일과 같은 대화, 처리자 "직원11 (인사관리자)"
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
            assertThat(m.inReplyTo()).isEqualTo("<leave-" + request.getId() + "-0.applicant@company.com>");
            assertThat(m.references()).containsExactly(
                    "<leave-" + request.getId() + "-0.applicant@company.com>",
                    "<leave-" + request.getId() + "-0.approver@company.com>");
            assertThat(m.text()).contains("직원13님의 휴가가 승인되었습니다")
                    .contains("수신자: 직원13").doesNotContain("참조:")
                    .contains("처리자: 직원11 (인사관리자)")
                    .contains("내 휴가 확인하기:").contains("캘린더 보기:");
        });
        // 앱 알림은 지금처럼 신청자·팀장에게 따로
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_APPROVED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
    }

    // 상위 부서 팀장도 담당 팀장이 아니므로 담당 팀장(파트장)을 참조로 건다.
    @Test
    @DisplayName("상위 부서 팀장이 승인해도 담당 팀장을 참조로 건다")
    void parentLeadApprovalAlsoCcsOwnLead() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 상위 부서 팀장(개발팀장)이 승인
        service.approve(request.getId(), devLead.getId());

        // then: 신청자에게 보내며 파트장 참조, 처리자 "직원2 (팀장)"
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
            assertThat(m.text()).contains("처리자: 직원2 (팀장)");
        });
    }

    // 담당 팀장 이메일이 없으면 참조를 빼고 신청자에게만 보내되, 앱 알림은 그대로 보낸다.
    @Test
    @DisplayName("담당 팀장에게 이메일이 없으면 신청자에게만 보내고 앱 알림은 간다")
    void leadWithoutEmailGetsInAppNoticeAndOnlyApplicantIsMailed() {
        // given: 파트장 이메일 없음, 파트원의 결재 대기
        ReflectionTestUtils.setField(partLead, "email", null);
        LeaveRequest request = pendingRequest(partMember);

        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 신청자에게만(참조 없음, 팀장용 "캘린더 보기" 링크도 없음), 파트장 앱 알림은 간다
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).isEmpty();
            assertThat(m.text()).doesNotContain("참조:").doesNotContain("캘린더 보기:");
        });
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
    }

    // 자가 승인도 신청자에게는 일반 승인과 같게 안내한다("자가 승인"이라는 말을 메일에 쓰지 않는다).
    @Test
    @DisplayName("자가 승인 메일도 승인되었다고 안내하고 처리자 줄에 본인이 남는다")
    void selfApprovalMailSaysApprovedWithSelfAsProcessor() {
        // given: 최상위 부서(제품개발팀) 팀장 본인의 결재 대기
        makeTopDepartment(productTeam);
        LeaveRequest request = pendingRequest(devLead);

        // when: 본인이 승인
        service.approve(request.getId(), devLead.getId());

        // then: 승인 안내, 처리자는 본인 "직원2 (팀장)", "자가 승인" 문구 없음
        assertThat(sentMails()).singleElement()
                .satisfies(m -> assertThat(m.text()).contains("직원2님의 휴가가 승인되었습니다")
                        .contains("처리자: 직원2 (팀장)").doesNotContain("자가 승인"));
    }

    // 반려 메일에는 반려한 사람과 반려 사유가 들어가야 한다.
    @Test
    @DisplayName("반려하면 신청자에게 반려 사유와 함께 메일이 간다")
    void rejectionMailsApplicantWithReason() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 파트장이 "프로젝트 마감"으로 반려
        service.reject(request.getId(), partLead.getId(), "프로젝트 마감");

        // then: 신청자에게 반려자와 사유가 담긴 메일 한 통
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.text()).contains("직원7님이 휴가 신청을 반려했습니다").contains("반려 사유: 프로젝트 마감");
        });
    }

    // 강제 취소(601ae68)는 "강제로 취소되었습니다"와 사유를 알리고 담당 팀장을 참조로 건다.
    @Test
    @DisplayName("강제 취소하면 신청자에게 사유와 함께 보내며 담당 팀장을 참조로 건다")
    void forceCancelMailsApplicantWithReasonAndLeadCc() {
        // given: 파트원의 이틀 전 시작한 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(2));

        // when: 인사관리자가 "근태 정정"으로 강제 취소
        service.cancel(request.getId(), hrAdmin.getId(), "근태 정정");

        // then: 신청자에게 한 통(참조 파트장), 강제 취소 문구·사유·문의 안내, 파트장 앱 알림
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
            assertThat(m.text()).contains("직원13님의 휴가가 직원11님에 의해 강제로 취소되었습니다.")
                    .contains("취소 사유: 근태 정정").contains("문제가 있을 시 담당자에게 문의하세요.");
        });
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 강제 등록 메일(821ab4e, d27ed71): 대상자에게 등록을 알리고 담당 팀장은 참조, 표에는 참조 줄 없이 "대상자" 칸.
    // 지난 날짜라 등록 전용 문구다(2026-10-23 사용자 답변, 오늘 이후 등록 문구는 LeaveMailTemplatesTest).
    @Test
    @DisplayName("강제 등록하면 신청자에게 등록 메일을 보내며 담당 팀장을 참조로 건다")
    void forceRegisterMailsApplicantWithLeadCc() {
        // when: 인사관리자가 파트원의 지난 화요일 휴가를 등록
        service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: 신청자에게 한 통(참조 파트장), 대화의 첫 메일(신청자 Message-ID), 지난 날짜 등록 문구와 대상자 표시
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
            assertThat(m.messageId()).endsWith(".applicant@company.com>");
            assertThat(m.text()).contains("직원11님이 직원13님의 지난 날짜 휴가를 등록했습니다")
                    .contains("수신자: 직원13").doesNotContain("참조:").contains("대상자: 직원13");
        });
    }

    // 시스템 관리자가 처리하면 처리자 자격을 "시스템 관리자"로 쓰고, 관리 전용 계정 자신에게는 메일을 보내지 않는다.
    @Test
    @DisplayName("시스템 관리자가 승인하면 시스템 관리자로 안내하고 관리 전용 계정에는 메일을 보내지 않는다")
    void systemAdminApprovalSaysSystemAdminAndSkipsAdminAccountMail() {
        // given: 총무팀원의 결재 대기(담당 팀장이 없어 참조도 없음)
        LeaveRequest request = pendingRequest(generalAffairsMember);

        // when: 시스템 관리자가 승인
        service.approve(request.getId(), systemAdmin.getId());

        // then: 총무팀원에게만 한 통, 처리자 "직원1 (시스템 관리자)"
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly("e14@company.com");
            assertThat(m.text()).contains("직원14님의 휴가가 승인되었습니다").contains("처리자: 직원1 (시스템 관리자)");
        });
    }

    // 1fe7892: 승인·반려·강제 취소 결과 메일마다 처리자가 "이름 (자격)"으로 맞게 들어간다(부서는 일부러 쓰지 않는다).
    @Test
    @DisplayName("승인 반려 강제 취소 메일에는 처리자의 이름과 자격이 들어간다")
    void approveRejectForceCancelMailsShowProcessorNameAndRole() {
        // when: 파트원 휴가 세 건을 파트장 승인, 인사관리자 반려, 인사관리자 강제 취소
        service.approve(pendingRequest(partMember).getId(), partLead.getId());
        service.reject(pendingRequest(partMember).getId(), hrAdmin.getId(), "마감");
        service.cancel(approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(2)).getId(), hrAdmin.getId(), "근태 정정");

        // then: 신청자 메일 세 통의 처리자가 차례로 직원7(팀장), 직원11(인사관리자), 직원11(인사관리자)
        assertThat(sentMails()).filteredOn(m -> m.to().contains(PART_MEMBER_EMAIL)).extracting(LeaveMail::text)
                .satisfiesExactly(
                        approved -> assertThat(approved).contains("처리자: 직원7 (팀장)"),
                        rejected -> assertThat(rejected).contains("처리자: 직원11 (인사관리자)"),
                        forced -> assertThat(forced).contains("처리자: 직원11 (인사관리자)"));
    }

    // 취소 요청을 승인하거나 반려한 메일에도 처리자가 들어간다.
    @Test
    @DisplayName("취소 요청을 승인하거나 반려하면 처리자가 메일에 들어간다")
    void cancelRequestDecisionMailShowsProcessor() {
        // given: 파트원의 승인 휴가 두 건이 각각 취소 요청 중
        LeaveRequest approveTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        approveTarget.requestCancel("일정 변경");
        LeaveRequest rejectTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(40));
        rejectTarget.requestCancel("일정 변경");

        // when: 파트장은 취소 승인, 인사관리자는 취소 반려
        service.approveCancellation(approveTarget.getId(), partLead.getId());
        service.rejectCancellation(rejectTarget.getId(), hrAdmin.getId(), "인력 부족");

        // then: 취소 완료 안내(처리자 파트장)와 취소 반려 안내(처리자 인사관리자)
        assertThat(sentMails()).extracting(LeaveMail::text).satisfiesExactly(
                approved -> assertThat(approved)
                        .contains("직원13님의 휴가 취소 요청이 승인되어 휴가가 취소되었습니다")
                        .contains("처리자: 직원7 (팀장)"),
                rejected -> assertThat(rejected)
                        .contains("직원11님이 휴가 취소 요청을 반려했습니다")
                        .contains("처리자: 직원11 (인사관리자)"));
    }

    // 취소 요청을 담당 팀장이 아닌 인사관리자가 승인하면 신청자에게 보내며 담당 팀장을 참조로 건다.
    @Test
    @DisplayName("인사관리자가 취소 요청을 승인하면 신청자에게 보내며 담당 팀장을 참조로 건다")
    void hrCancelApprovalMailsApplicantWithLeadCc() {
        // given: 파트원의 승인 휴가가 취소 요청 중
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        request.requestCancel("일정 변경");

        // when: 인사관리자가 취소 요청을 승인
        service.approveCancellation(request.getId(), hrAdmin.getId());

        // then: 신청자에게 한 통(참조 파트장), 신청자·파트장 앱 알림
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
            assertThat(m.text()).contains("처리자: 직원11 (인사관리자)");
        });
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 담당 팀장이 직접 취소 요청을 승인하면 참조 없이 신청자에게만 간다.
    @Test
    @DisplayName("담당 팀장이 취소 요청을 승인하면 신청자에게만 간다")
    void leadCancelApprovalMailsOnlyApplicant() {
        // given: 파트원의 승인 휴가가 취소 요청 중
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        request.requestCancel("일정 변경");

        // when: 파트장이 취소 요청을 승인
        service.approveCancellation(request.getId(), partLead.getId());

        // then: 신청자에게만 한 통, 참조 없음
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
            assertThat(m.cc()).isEmpty();
        });
    }

    // 결재 대기 철회는 신청자 본인이 처리자다. 결재 팀장에게 철회 안내 메일이 간다.
    @Test
    @DisplayName("신청자가 대기 중인 신청을 철회하면 처리자는 신청자 본인이다")
    void applicantWithdrawingPendingRequestIsTheProcessor() {
        // when: 파트원이 자기 결재 대기 신청을 철회
        service.cancel(pendingRequest(partMember).getId(), partMember.getId(), null);

        // then: 파트장 메일의 처리자는 "직원13 (신청자)", 남은 결재 대기는 없음
        assertThat(mailTo(sentMails(), PART_LEAD_EMAIL).text()).contains("처리자: 직원13 (신청자)")
                .contains("결재 대기 중인 연차 없음");
    }

    // 철회 안내 메일에 받는 결재자의 결재함에 남은 건수를 알려 준다(LeaveMessenger 의 waiting).
    @Test
    @DisplayName("철회 안내 메일에는 받는 결재자의 결재함에 남은 건수가 들어간다")
    void withdrawalMailShowsApproverRemainingInboxCount() {
        // given: 파트장 결재함에 파트원의 다른 결재 대기 한 건이 남아 있음
        LeaveRequest remainingRequest = pendingRequest(partMember);
        when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(7L, 13L, 20L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(remainingRequest));

        // when: 파트원이 또 다른 결재 대기를 철회
        service.cancel(pendingRequest(partMember).getId(), partMember.getId(), null);

        // then: 파트장 메일에 "결재 대기 중인 연차 1건"
        assertThat(mailTo(sentMails(), PART_LEAD_EMAIL).text()).contains("결재 대기 중인 연차 1건");
    }

    // 발행된 이벤트 중 휴가 결재 메일만 모은다
    private List<LeaveMail> sentMails() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
    }

    // 특정 주소로 간 첫 메일
    private LeaveMail mailTo(List<LeaveMail> mails, String to) {
        return mails.stream().filter(m -> m.to().contains(to)).findFirst().orElseThrow();
    }
}
