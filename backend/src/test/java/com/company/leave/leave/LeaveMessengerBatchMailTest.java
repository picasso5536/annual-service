package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 묶음 신청(떨어진 날짜를 한 번에 신청)의 메일: 신청 메일도 건마다 한 통인데 첫 날짜 메일이 묶음 대화의 첫 메일이고 나머지 날짜는
 * 그 답장이다. 건마다 나중에 오는 메일도 그 묶음 대화에 답장. 앱 알림·결재는 건마다 따로다.
 * 신청 건의 batch_root_id 로 묶음의 첫 건을 읽어 Message-ID 를 맞춘다(V23). 제목에는 메일마다 그 건의 날짜만 쓰고, 참조 안내도
 * 건마다 한 통(첫 날짜 안내에 나머지가 답장)이다(2026-10-26 2차 테스트 M-02 피드백).
 *
 * <p>규칙 출처: 2026-10-23 사용자 답변(승인되는 순서대로 묶음 메일의 답장), 2026-10-26 사용자 결정(묶음 한 통 대신 첫 날짜 메일 +
 * 나머지 날짜는 답장: 하나씩 신청하면 앞 메일에 답장으로 다는 것과 같게), policy-overview 6장, developer-guide 12장.
 * 등장인물: 신청자(1), 팀장(2), 참조로 받는 동료(4). 묶음은 2026-11-03(101번, 첫 신청)과 2026-11-05(102번).
 */
@DisplayName("묶음 신청 메일")
class LeaveMessengerBatchMailTest {

    private static final String APPLICANT_MESSAGE_ID = "<leave-batch-101-1700000000000.applicant@company.com>";
    private static final String APPROVER_MESSAGE_ID = "<leave-batch-101-1700000000000.approver@company.com>";

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final MailCcService mailCc = mock(MailCcService.class);
    private final LeaveRequestRepository requests = mock(LeaveRequestRepository.class);
    private LeaveMessenger messenger;

    private final Employee applicant = employee(1L, "신청자", Role.EMPLOYEE);
    private final Employee teamLead = employee(2L, "팀장", Role.TEAM_LEAD);
    private final Employee colleague = employee(4L, "동료", Role.EMPLOYEE);
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);

    private LeaveRequest firstRequest;
    private LeaveRequest secondRequest;

    // 공통 준비: 묶음 두 건(101번이 첫 신청), 저장소는 묶음의 두 건을 돌려주고, 신청자는 동료를 참조로 골라 둠
    @BeforeEach
    void setUp() {
        messenger = new LeaveMessenger(notifications, events,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), mailCc, requests);
        firstRequest = request(101L, LocalDate.of(2026, 11, 3), 1_700_000_000_000L);
        secondRequest = request(102L, LocalDate.of(2026, 11, 5), 1_700_000_000_500L);
        lenient().when(requests.findByBatchRootIdOrderByStartDateAsc(101L)).thenReturn(List.of(firstRequest, secondRequest));
        lenient().when(mailCc.recipientsFor(any(), any())).thenReturn(new MailCcService.Recipients(List.of(colleague), true));
    }

    // 2026-10-26 사용자 결정의 핵심: 날짜 두 개를 한 번에 신청하면 날짜마다 메일이 가되, 둘째 날짜 메일은 첫 날짜 메일의 답장이라
    // 메일함에서 한 대화로 보인다. 결재함·알림은 건마다다.
    @Test
    @DisplayName("결재 대기 묶음은 첫 날짜 메일에 나머지 날짜가 답장으로 붙는다")
    void pendingBatchRepliesRestDatesToFirstDateMail() {
        // given: 두 건이 결재 대기로 접수됨(메일은 모아 둠)
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.submitted(firstRequest, List.of(teamLead), "팀장 승인", batch);
        messenger.submitted(secondRequest, List.of(teamLead), "팀장 승인", batch);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 11/3 건은 신청자·팀장 대화의 첫 메일(제목·표 모두 그 건의 날짜)
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).hasSize(4);
        assertThat(mails.get(0).to()).containsExactly("e1@company.com");
        assertThat(mails.get(0).messageId()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 휴가 - 신청자 연차 11/3");
        assertThat(mails.get(0).text()).contains("휴가 기간: 2026-11-03 (1일)").doesNotContain("건수:");
        assertThat(mails.get(1).to()).containsExactly("e2@company.com");
        assertThat(mails.get(1).messageId()).isEqualTo(APPROVER_MESSAGE_ID);
        // then: 11/5 건은 각 대화의 답장(제목 "RE: … 11/5"), 표에는 11/5 만
        assertThat(mails.get(2).to()).containsExactly("e1@company.com");
        assertThat(mails.get(2).messageId()).isNull();
        assertThat(mails.get(2).inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(2).subject()).isEqualTo("RE: [연차관리] 휴가 - 신청자 연차 11/5");
        assertThat(mails.get(2).text()).contains("휴가 기간: 2026-11-05 (1일)");
        assertThat(mails.get(3).to()).containsExactly("e2@company.com");
        assertThat(mails.get(3).inReplyTo()).isEqualTo(APPROVER_MESSAGE_ID);
        // then: 알림은 사람마다 두 건
        verify(notifications, times(2)).notify(eq(1L), eq("LEAVE_SUBMITTED"), any(), any(), any());
        verify(notifications, times(2)).notify(eq(2L), eq("LEAVE_REQUESTED"), any(), any(), any());
    }

    // 승인은 건마다 되는 순서대로 오고, 각 승인 메일은 묶음 메일의 답장이어야 신청자가 한 대화에서 결과를 본다.
    @Test
    @DisplayName("묶음의 건을 나중에 승인하면 묶음 메일에 답장하고 그 건의 날짜만 쓴다")
    void laterApprovalRepliesToBatchMailWithOnlyThatDate() {
        // when: 둘째 건(11/5)을 팀장이 먼저 승인
        messenger.approved(secondRequest, teamLead, null);

        // then: 묶음 신청자 대화에 답장, 제목은 "RE: " + 그 건의 날짜, 표에는 11/5 건만
        LeaveMail mail = leaveMails().get(0);
        assertThat(mail.messageId()).isNull();
        assertThat(mail.inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mail.references()).containsExactly(APPLICANT_MESSAGE_ID, APPROVER_MESSAGE_ID);
        assertThat(mail.subject()).isEqualTo("RE: [연차관리] 휴가 - 신청자 연차 11/5");
        assertThat(mail.text()).contains("휴가 기간: 2026-11-05 (1일)").doesNotContain("건수:");
    }

    // 반려·철회도 같은 묶음 대화에 붙는다(2026-10-23 리드 동의: 묶음 신청의 이후 메일은 모두 묶음 대화).
    @Test
    @DisplayName("묶음의 건을 반려하거나 철회해도 묶음 대화에 답장한다")
    void rejectOrWithdrawInBatchRepliesToBatchThread() {
        // when: 첫째 건 반려, 둘째 건 신청자 철회
        messenger.rejected(firstRequest, teamLead, "인원 부족");
        messenger.withdrawn(secondRequest, List.of(teamLead), e -> 0);

        // then: 반려는 신청자 대화, 철회는 결재자 대화에 답장
        List<LeaveMail> mails = leaveMails();
        assertThat(mails.get(0).inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(1).inReplyTo()).isEqualTo(APPROVER_MESSAGE_ID);
    }

    // 자동 승인 묶음도 승인 메일은 날짜마다이고 둘째부터는 답장이다. 동료에게 가는 참조 안내도 날짜마다 한 통이고 둘째는 첫 안내의
    // 답장이다(2026-10-26 M-02 피드백: 예전에는 "11/3, 11/5"를 한 통에 모았는데 단건처럼 따로 받기를 원함).
    @Test
    @DisplayName("자동 승인 묶음은 승인 메일도 참조 안내도 날짜마다 답장으로 이어진다")
    void autoApprovedBatchThreadsApprovalAndCcMailsPerDate() {
        // given: 두 건이 팀장 설정으로 자동 승인됨(메일은 모아 둠)
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.autoApproved(firstRequest, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead), batch, true);
        messenger.autoApproved(secondRequest, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead), batch, true);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 11/3 승인 안내가 각 대화의 첫 메일, 11/5 는 답장
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).extracting(LeaveMail::messageId).containsExactly(APPLICANT_MESSAGE_ID, APPROVER_MESSAGE_ID, null, null);
        assertThat(mails.get(0).text()).contains("자동 승인 설정으로 인해").contains("휴가 기간: 2026-11-03 (1일)");
        assertThat(mails.get(2).inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(2).text()).contains("휴가 기간: 2026-11-05 (1일)");
        assertThat(mails.get(3).inReplyTo()).isEqualTo(APPROVER_MESSAGE_ID);
        // then: 동료 참조 안내는 두 통. 11/3 안내가 첫 메일, 11/5 안내는 그 답장이고 제목·표는 각자의 날짜
        List<LeaveCcMail> cc = ccMails();
        assertThat(cc).hasSize(2);
        assertThat(cc.get(0).subject()).isEqualTo("[연차관리] 신청자님의 일정 (11/3)");
        assertThat(cc.get(0).messageId()).isEqualTo("<leave-batch-101-1700000000000.cc@company.com>");
        assertThat(cc.get(0).inReplyTo()).isNull();
        assertThat(cc.get(0).text()).contains("휴가 기간: 2026-11-03 (1일)").doesNotContain("건수:");
        assertThat(cc.get(1).subject()).isEqualTo("RE: [연차관리] 신청자님의 일정 (11/5)");
        assertThat(cc.get(1).messageId()).isNull();
        assertThat(cc.get(1).inReplyTo()).isEqualTo(cc.get(0).messageId());
        assertThat(cc.get(1).text()).contains("휴가 기간: 2026-11-05 (1일)");
    }

    // 승인 검사에 일부만 걸린 드문 경우: 첫 날짜는 접수, 둘째 날짜는 승인 메일인데 둘째는 답장이어야 한다(Message-ID 중복 방지).
    @Test
    @DisplayName("일부만 자동 승인되면 접수 메일이 첫 메일이고 승인 메일은 답장이다")
    void partialAutoApprovalStartsWithSubmitMailAndRepliesApproval() {
        // given: 첫째는 결재 대기, 둘째는 자동 승인
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.submitted(firstRequest, List.of(teamLead), "팀장 승인", batch);
        messenger.autoApproved(secondRequest, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead), batch, true);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 신청자에게 접수(첫 메일)와 승인(답장), 팀장에게 결재 요청(첫 메일)과 자동 승인 안내(답장)
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).extracting(LeaveMail::messageId)
                .containsExactly(APPLICANT_MESSAGE_ID, APPROVER_MESSAGE_ID, null, null);
        assertThat(mails.get(2).inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(3).inReplyTo()).isEqualTo(APPROVER_MESSAGE_ID);
    }

    // 2026-10-27 M-08 피드백: 인사관리자가 같은 직원의 여러 날짜를 한 번에 등록해도 직원 묶음 신청(M-01)처럼 묶는다.
    // 예전에는 날짜마다 서로 다른 새 메일이라 직원 메일함에 흩어졌다.
    @Test
    @DisplayName("인사관리자 묶음 등록은 첫 날짜 메일에 나머지가 답장으로 붙고 참조 안내도 날짜마다다")
    void hrBatchRegisterRepliesRestToFirstMailAndCcPerDate() {
        // given: 인사관리자가 두 건을 한 번에 등록(뒤 날짜를 먼저 넘겨도 날짜순으로 보낸다)
        Employee hr = employee(3L, "인사", Role.HR_ADMIN);
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.registered(secondRequest, hr, teamLead, false, batch);
        messenger.registered(firstRequest, hr, teamLead, false, batch);
        // then: 모으는 동안에는 메일을 보내지 않는다
        assertThat(leaveMails()).isEmpty();

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 직원에게(팀장 참조) 11/3 등록 안내가 대화의 첫 메일, 11/5 는 답장이고 제목은 각자의 날짜
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).to()).containsExactly("e1@company.com");
        assertThat(mails.get(0).cc()).containsExactly("e2@company.com");
        assertThat(mails.get(0).messageId()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 휴가 - 신청자 연차 11/3");
        assertThat(mails.get(0).text()).contains("함께 등록한 다른 날짜는 이 메일에 답장으로")
                .contains("휴가 기간: 2026-11-03 (1일)");
        assertThat(mails.get(1).messageId()).isNull();
        assertThat(mails.get(1).inReplyTo()).isEqualTo(APPLICANT_MESSAGE_ID);
        assertThat(mails.get(1).subject()).isEqualTo("RE: [연차관리] 휴가 - 신청자 연차 11/5");
        assertThat(mails.get(1).text()).doesNotContain("함께 등록한 다른 날짜").contains("휴가 기간: 2026-11-05 (1일)");
        // then: 참조 안내도 두 통, 둘째는 첫 안내의 답장
        List<LeaveCcMail> cc = ccMails();
        assertThat(cc).hasSize(2);
        assertThat(cc.get(0).subject()).isEqualTo("[연차관리] 신청자님의 일정 (11/3)");
        assertThat(cc.get(1).inReplyTo()).isEqualTo(cc.get(0).messageId());
        // then: 앱 알림은 건마다 바로
        verify(notifications, times(2)).notify(eq(1L), eq("LEAVE_REGISTERED"), any(), any(), any());
    }

    // 묶음이 아닌 건(batch_root_id 없음)은 지금처럼 건마다 대화다.
    @Test
    @DisplayName("묶음이 아닌 건은 건마다 대화다")
    void nonBatchRequestsEachStartOwnThread() {
        // given: 묶음 없는 신청 7번
        LeaveRequest singleRequest = new LeaveRequest(applicant, annual, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 10),
                BigDecimal.ONE, BigDecimal.ONE, 2026, "개인 사정");
        ReflectionTestUtils.setField(singleRequest, "id", 7L);

        // when: 팀장 승인
        messenger.approved(singleRequest, teamLead, null);

        // then: 그 건의 대화에 답장
        assertThat(leaveMails().get(0).inReplyTo()).startsWith("<leave-7-");
    }

    // 발행된 이벤트 중 휴가 결재 메일만 순서대로
    private List<LeaveMail> leaveMails() {
        return events(LeaveMail.class);
    }

    // 발행된 이벤트 중 참조 안내 메일만 순서대로
    private List<LeaveCcMail> ccMails() {
        return events(LeaveCcMail.class);
    }

    private <T> List<T> events(Class<T> type) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(type::isInstance).map(type::cast).toList();
    }

    // 묶음 101번에 든 연차 하루(신청 번호·날짜·신청 시각)
    private LeaveRequest request(Long id, LocalDate day, long createdMillis) {
        LeaveRequest r = new LeaveRequest(applicant, annual, day, day, BigDecimal.ONE, BigDecimal.ONE, 2026, "가족 여행");
        ReflectionTestUtils.setField(r, "id", id);
        ReflectionTestUtils.setField(r, "createdAt", Instant.ofEpochMilli(createdMillis));
        r.joinBatch(101L);
        return r;
    }

    private static Employee employee(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
