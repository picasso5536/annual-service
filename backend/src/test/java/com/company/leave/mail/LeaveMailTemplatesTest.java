package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.LeaveMailTemplates.Handler;
import com.company.leave.mail.LeaveMailTemplates.Info;
import com.company.leave.mail.LeaveMailTemplates.Mail;
import com.company.leave.mail.LeaveMailTemplates.Thread;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 휴가 결재 메일의 제목·본문 문구와 대화 묶음(Message-ID·답장·References)을 검증한다.
 * 신청 건 하나에 대화가 둘(신청자 대화: 접수·강제 등록 → 결과, 결재자 대화: 결재 요청 → 철회·취소 요청) 있고,
 * 제목은 건마다 하나로 같아야 Gmail 등에서 한 대화로 묶인다. 표에는 대상자·처리자 줄이 들어간다.
 * 묶음 신청은 대화가 묶음 하나에 둘이고(신청 메일 한 통, 건마다의 결과는 답장), 지난 날짜 직접 등록은 승인 안내가 아닌
 * 등록 안내를 쓴다(2026-10-23 사용자 답변).
 * 근거: LeaveMailTemplates 클래스 주석, docs/policy/policy-overview.md 5장(금지 기간 자동 취소·강제 취소 문구)·6장(결재).
 */
@DisplayName("휴가 결재 메일 문구")
class LeaveMailTemplatesTest {

    private static final String DOMAIN = "company.com";
    private static final String BASE = "https://leave.company.com/";

    // 신청 42번: 홍길동(개발팀)의 경조사(본인 결혼) 2026-10-14 ~ 10-16, 3일, 사유 "결혼식"
    private final Info info = new Info(42L, 1_700_000_000_000L, "홍길동", "개발팀", "경조사(본인 결혼)",
            "2026-10-14 ~ 2026-10-16", "3일", "결혼식");
    private final Handler teamLead = new Handler("팀장", "김팀장");
    private final Handler hrHandler = new Handler("인사관리자", "이인사");

    /** 첫 메일 ID 는 신청 번호만으로 정하면 DB 를 초기화한 뒤 같은 번호의 옛 대화와 섞인다. 그래서 신청 시각도 넣는다. */
    @Test
    @DisplayName("대화의 첫 메일은 신청 번호와 신청 시각으로 정한 Message ID 를 쓴다")
    void firstMailUsesMessageIdFromRequestIdAndTime() {
        // when: 신청 접수 메일을 만든다
        Mail mail = LeaveMailTemplates.submitted(info, DOMAIN, BASE);

        // then: ID 는 "leave-번호-시각.applicant@도메인", 답장 머리글 없음, 제목은 이름·종류·기간, 처리 상태는 결재 대기
        assertThat(mail.messageId()).isEqualTo("<leave-42-1700000000000.applicant@company.com>");
        assertThat(mail.inReplyTo()).isNull();
        assertThat(mail.subject()).isEqualTo("[연차관리] 휴가 - 홍길동 경조사(본인 결혼) 2026-10-14 ~ 2026-10-16");
        assertThat(mail.references()).isEmpty();
        assertThat(mail.body()).contains("처리 상태: 결재 대기");
    }

    // 메일 프로그램은 답장 머리글과 "RE: 같은 제목"이 함께 맞아야 한 대화로 묶는다
    @Test
    @DisplayName("답장은 첫 메일 ID 에 붙고 제목은 RE 와 첫 메일 제목이다")
    void replyReferencesFirstMailIdWithReSubject() {
        // when: 접수 메일과 팀장 승인 메일을 만든다
        Mail root = LeaveMailTemplates.submitted(info, DOMAIN, BASE);
        Mail reply = LeaveMailTemplates.approved(info, DOMAIN, BASE, teamLead);

        // then: 승인 메일은 자기 ID 없이 접수 메일에 답장하고, 제목은 "RE: " + 접수 제목, 본문은 승인 안내
        assertThat(reply.messageId()).isNull();
        assertThat(reply.inReplyTo()).isEqualTo(root.messageId());
        assertThat(reply.subject()).isEqualTo("RE: " + root.subject());
        assertThat(reply.body()).contains("홍길동님의 휴가가 승인되었습니다");
    }

    /** 팀장은 결재 요청을 받고 결과는 참조로 받는다. 두 대화의 제목이 같고 결과가 두 ID 를 모두 참조해야 팀장 메일함에서도 한 대화가 된다. */
    @Test
    @DisplayName("신청자 대화와 결재 요청 대화는 제목이 같고 답장은 두 대화를 모두 참조한다")
    void applicantAndApprovalThreadsShareSubjectAndRepliesReferenceBoth() {
        // when: 접수·결재 요청·인사관리자 승인 메일을 만든다
        Mail submitted = LeaveMailTemplates.submitted(info, DOMAIN, BASE);
        Mail request = LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE);
        Mail approved = LeaveMailTemplates.approved(info, DOMAIN, BASE, hrHandler);

        // then: 두 대화는 제목이 같고 ID 는 다르며(.approver), 승인 메일은 두 ID 를 순서대로 참조한다
        assertThat(request.subject()).isEqualTo(submitted.subject());
        assertThat(request.messageId()).isNotEqualTo(submitted.messageId())
                .isEqualTo("<leave-42-1700000000000.approver@company.com>");
        assertThat(approved.references()).containsExactly(submitted.messageId(), request.messageId());
    }

    // 접수 메일은 다음에 무엇이 오는지, 취소 반려 메일은 휴가가 그대로 남는다는 것을 알려야 신청자가 헷갈리지 않는다
    @Test
    @DisplayName("신청 접수와 취소 반려 문구")
    void requestReceivedCancelAndRejectWording() {
        // when & then: 접수 메일에는 결재 후 안내 예고, 취소 반려 메일에는 승인 유지 안내
        assertThat(LeaveMailTemplates.submitted(info, DOMAIN, BASE).body())
                .contains("결재가 처리되면 안내 메일이 발송됩니다.");
        assertThat(LeaveMailTemplates.cancelRejected(info, DOMAIN, BASE, teamLead, "인력 부족").body())
                .contains("휴가가 승인 상태로 유지됩니다.");
    }

    // 철회 메일을 받은 결재자가 아직 처리할 일이 남았는지 바로 알 수 있게 남은 건수를 쓴다. 0건이면 "없음"
    @Test
    @DisplayName("철회 안내에는 받는 결재자의 남은 결재 건수가 들어간다")
    void withdrawalNoticeIncludesApproverRemainingCount() {
        // when & then: 남은 2건이면 "2건", 0건이면 "없음"
        assertThat(LeaveMailTemplates.withdrawn(info, DOMAIN, BASE, 2).body())
                .contains("결재 대기 중인 연차 2건").doesNotContain("더 결재하지");
        assertThat(LeaveMailTemplates.withdrawn(info, DOMAIN, BASE, 0).body()).contains("결재 대기 중인 연차 없음");
    }

    // 인사관리자 강제 등록은 접수 메일 없이 바로 확정되므로, 그 등록 메일이 신청자 대화의 시작이 돼야 뒤의 취소 메일이 붙는다
    @Test
    @DisplayName("강제 등록은 신청자 대화의 첫 메일이다")
    void forceRegistrationIsFirstMailOfApplicantThread() {
        // when: 인사관리자 강제 등록 메일을 만든다
        Mail mail = LeaveMailTemplates.registered(info, DOMAIN, BASE, hrHandler);

        // then: 신청자 대화의 첫 메일 ID 를 쓰고, 누가 등록했고 승인 완료 상태라는 안내로 시작한다.
        //       직원이 낸 신청이 아니므로 사유 줄은 "등록 사유"다(2026-11-27 UI 테스트)
        assertThat(mail.messageId()).isEqualTo(LeaveMailTemplates.threadId(info, Thread.APPLICANT, DOMAIN));
        assertThat(mail.body()).startsWith("휴가 등록 안내\n\n이인사님이 홍길동님의 휴가를 등록했습니다.\n아래 휴가 내역은 승인 완료 상태입니다.")
                .contains("등록 사유: 결혼식").doesNotContain("신청 사유");
    }

    // 강제 등록은 신청한 사람이 아니라 인사관리자가 넣은 것이라 "신청자"라고 쓰면 틀린 말이 된다. 모든 메일에서 "대상자"로 통일한다
    @Test
    @DisplayName("표의 휴가 주인은 신청자가 아니라 대상자로 쓴다")
    void tableShowsLeaveOwnerAsTargetNotRequester() {
        // when & then: 등록·반려·결재 요청 메일 모두 "대상자: 홍길동", "신청자:" 줄은 없다
        assertThat(LeaveMailTemplates.registered(info, DOMAIN, BASE, hrHandler).body())
                .contains("대상자: 홍길동").doesNotContain("신청자:");
        assertThat(LeaveMailTemplates.rejected(info, DOMAIN, BASE, hrHandler, "인원 부족").body())
                .contains("대상자: 홍길동").doesNotContain("신청자:");
        assertThat(LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE).body())
                .contains("대상자: 홍길동").doesNotContain("신청자:");
    }

    // 결재자가 할 일(철회로 결재가 사라짐, 취소 요청을 결재해야 함)은 결재자 대화에 이어 붙어야 결재 요청과 함께 보인다
    @Test
    @DisplayName("결재 요청에 철회와 취소 요청이 답장으로 붙는다")
    void withdrawalAndCancelRequestReplyToApprovalRequest() {
        // when: 결재 요청·철회·취소 요청 메일을 만든다
        Mail request = LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE);
        Mail withdrawn = LeaveMailTemplates.withdrawn(info, DOMAIN, BASE, 0);
        Mail cancel = LeaveMailTemplates.cancelRequested(info, DOMAIN, BASE, "일정 변경");

        // then: 결재 요청에는 제목과 결재 화면 링크, 철회·취소 요청은 결재 요청에 답장, 취소 요청에는 사유
        assertThat(request.subject()).isEqualTo("[연차관리] 휴가 - 홍길동 경조사(본인 결혼) 2026-10-14 ~ 2026-10-16");
        assertThat(request.body()).contains("결재 바로가기: https://leave.company.com/approvals");
        assertThat(withdrawn.inReplyTo()).isEqualTo(request.messageId());
        assertThat(cancel.inReplyTo()).isEqualTo(request.messageId());
        assertThat(cancel.body()).contains("취소 사유: 일정 변경");
    }

    // 본인 확정 취소처럼 팀장에게만 알리는 안내도 팀장이 가진 결재 요청 대화에 붙어야 흩어지지 않는다
    @Test
    @DisplayName("팀장에게만 가는 취소 안내는 결재 요청 대화에 답장으로 붙는다")
    void leadOnlyCancelNoticeRepliesToApprovalThread() {
        // when: 결재 요청과 팀장용 취소 안내를 만든다
        Mail request = LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE);
        Mail cancelled = LeaveMailTemplates.leadCancelledInfo(info, DOMAIN, BASE, hrHandler);

        // then: "RE: 결재 요청 제목"으로 결재 요청에 답장하고, 취소 안내와 캘린더 링크가 있다
        assertThat(cancelled.subject()).isEqualTo("RE: " + request.subject());
        assertThat(cancelled.inReplyTo()).isEqualTo(request.messageId());
        assertThat(cancelled.body()).contains("홍길동님의 승인된 휴가가 취소되었습니다")
                .contains("캘린더 보기: https://leave.company.com/calendar");
    }

    // 결과 메일 한 통을 신청자(내 휴가)와 참조 팀장(캘린더)이 함께 받으므로 두 링크가 다 있어야 한다. 수신자 줄에 "참조"가 섞이면 안 된다
    @Test
    @DisplayName("팀장 참조용 링크를 덧붙이면 내 휴가와 캘린더 링크가 모두 들어간다")
    void leadCcLinksIncludeMyLeaveAndCalendar() {
        // given: 인사관리자 승인 메일
        Mail approved = LeaveMailTemplates.approved(info, DOMAIN, BASE, hrHandler);

        // when: 수신자 줄(홍길동)을 넣고 팀장용 캘린더 링크를 덧붙인다
        MailLayout.Content content = LeaveMailTemplates.withLeadLink(
                approved.content().withRecipient("홍길동"), BASE);

        // then: 일반 텍스트에 수신자·내 휴가·캘린더 링크, HTML 에도 캘린더 링크
        assertThat(content.text())
                .contains("수신자: 홍길동").doesNotContain("참조")
                .contains("내 휴가 확인하기: https://leave.company.com/my-leaves")
                .contains("캘린더 보기: https://leave.company.com/calendar");
        assertThat(content.html()).contains("href=\"https://leave.company.com/calendar\"");
    }

    // 결재자는 메일만 보고 결재 판단을 할 수 있어야 한다(누가·어느 부서·무슨 휴가·언제·며칠·왜)
    @Test
    @DisplayName("본문에는 신청 정보와 바로가기 링크가 들어간다")
    void bodyIncludesRequestInfoAndShortcutLink() {
        // when: 결재 요청 메일을 만든다
        Mail mail = LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE);

        // then: 대상자·소속·휴가 구분·기간(일수)·사유·처리 상태가 표에 있고, 결재 바로가기 링크가 있다
        assertThat(mail.body())
                .contains("대상자: 홍길동")
                .contains("소속: 개발팀")
                .contains("휴가 구분: 경조사(본인 결혼)")
                .contains("휴가 기간: 2026-10-14 ~ 2026-10-16 (3일)")
                .contains("신청 사유: 결혼식")
                .contains("처리 상태: 결재 대기")
                .contains("결재 바로가기: https://leave.company.com/approvals");
    }

    /**
     * 인사관리자가 직접 등록한 휴가는 등록 메일뿐 아니라 그 휴가의 뒤이은 메일(강제 취소·취소 승인 등)에서도 사유 줄을
     * "등록 사유"로 쓴다(2026-11-27 사용자 결정, 재점검 B-L6, V40 direct_registered). 직원이 신청한 휴가는 "신청 사유".
     */
    @Test
    @DisplayName("직접 등록한 휴가의 강제 취소 취소 승인 메일은 사유 줄이 등록 사유다")
    void directRegisteredLeaveMailsUseRegisterReason() {
        // given: 같은 휴가를 직접 등록한 것으로 표시한 정보
        Info registered = info.asDirectRegistered();

        // when: 강제 취소 메일과 취소 승인 메일을 만든다
        Mail forced = LeaveMailTemplates.forceCancelled(registered, DOMAIN, BASE, hrHandler, "근태 정정");
        Mail cancelApproved = LeaveMailTemplates.cancelApproved(registered, DOMAIN, BASE, hrHandler);

        // then: 둘 다 "등록 사유", 직원이 신청한 같은 휴가의 강제 취소는 그대로 "신청 사유"
        assertThat(forced.body()).contains("등록 사유: 결혼식").doesNotContain("신청 사유");
        assertThat(cancelApproved.body()).contains("등록 사유: 결혼식").doesNotContain("신청 사유");
        assertThat(LeaveMailTemplates.forceCancelled(info, DOMAIN, BASE, hrHandler, "근태 정정").body())
                .contains("신청 사유: 결혼식");
    }

    /**
     * 본인이 하지 않은 반려·취소는 이유가 꼭 보여야 하고, 사유가 비면 빈 칸 대신 "미기재"로 쓴다.
     * 강제 취소·금지 기간 자동 취소·결재 대기 강제 취소의 문구는 정책 문서에 정한 그대로다(정책 5장). 금지 기간 자동 취소는
     * "담당자에게 문의" 대신 겹치지 않는 날에 다시 신청하라는 안내를 쓴다.
     */
    @Test
    @DisplayName("반려와 강제 취소에는 사유가 들어가고 없으면 미기재다")
    void rejectAndForceCancelShowReasonOrNotProvided() {
        // given: 사유 있는 반려, 공백 사유 반려, 강제 취소
        Mail rejected = LeaveMailTemplates.rejected(info, DOMAIN, BASE, teamLead, "마감 주간");
        Mail noReason = LeaveMailTemplates.rejected(info, DOMAIN, BASE, hrHandler, " ");
        Mail forced = LeaveMailTemplates.forceCancelled(info, DOMAIN, BASE, hrHandler, "근태 정정");

        // then: 반려 사유, 공백이면 "미기재", 강제 취소 문구·사유·문의 안내
        assertThat(rejected.body()).contains("김팀장님이 휴가 신청을 반려했습니다").contains("반려 사유: 마감 주간");
        assertThat(noReason.body()).contains("반려 사유: 미기재");
        assertThat(forced.body()).contains("홍길동님의 휴가가 이인사님에 의해 강제로 취소되었습니다.").contains("취소 사유: 근태 정정")
                .contains("문제가 있을 시 담당자에게 문의하세요.");
        // when & then: 금지 기간 자동 취소(겹치지 않는 근무일 있음)는 정책 문구와 재신청 안내, 문의 안내는 없음, 처리 상태 "강제 취소"
        Mail blackout = LeaveMailTemplates.blackoutCancelled(info, DOMAIN, BASE, hrHandler, "2026-12-24 ~ 2026-12-31",
                "연차 사용 금지 기간 지정 (결산, 2026-12-24 ~ 2026-12-31)", LeaveMailTemplates.BlackoutLeftover.FUTURE);
        assertThat(blackout.body()).contains("연차 사용 금지 기간(2026-12-24 ~ 2026-12-31) 등록으로 인해 연차 사용이 강제로 취소되었습니다.")
                .contains("금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다. (자세한 내용은 관리자에게 문의하세요)")
                .doesNotContain("문제가 있을 시 담당자에게").contains("취소 사유: 연차 사용 금지 기간 지정 (결산")
                .contains("처리 상태: 강제 취소");
        // when & then: 결재 대기 중 인사관리자 취소는 "휴가 신청이 … 강제로 취소" 문구·문의 안내·사유·처리 상태 "강제 취소"
        Mail pending = LeaveMailTemplates.cancelledByHr(info, DOMAIN, BASE, hrHandler, "중복 신청");
        assertThat(pending.body()).contains("홍길동님의 휴가 신청이 이인사님에 의해 강제로 취소되었습니다.")
                .contains("문제가 있을 시 담당자에게 문의하세요.").contains("취소 사유: 중복 신청").contains("처리 상태: 강제 취소");
    }

    /**
     * 휴직 확정으로 자동 반려·취소된 휴가 메일의 첫 문장은 넘겨받은 휴직 종류 이름으로 시작한다(사유 줄과 같은 이름,
     * 2026-11-19 사용자 결정). 빈 이름을 "휴직"으로 바꾸는 일은 부르는 쪽(LeaveRequestService)이 한다.
     */
    @Test
    @DisplayName("휴직으로 자동 반려와 취소된 휴가 메일의 첫 문장은 휴직 종류 이름으로 시작한다")
    void absenceConflictMailsStartWithAbsenceTypeName() {
        // given: 육아휴직 2026-12-01 ~ 2027-05-31
        String period = "2026-12-01 ~ 2027-05-31";

        // when: 자동 취소·자동 반려 메일
        Mail cancelled = LeaveMailTemplates.absenceCancelled(info, DOMAIN, BASE, hrHandler, "육아휴직", period,
                "육아휴직 기간(" + period + ")과 겹쳐 자동 취소되었습니다.", true);
        Mail rejected = LeaveMailTemplates.absenceRejected(info, DOMAIN, BASE, hrHandler, "육아휴직", period,
                "육아휴직 기간(" + period + ")과 겹쳐 자동 반려되었습니다.", false);

        // then: 첫 문장에 종류 이름과 기간, 사유 줄, 처리 상태
        assertThat(cancelled.body())
                .contains("육아휴직 기간(2026-12-01 ~ 2027-05-31)이 확정되어 겹치는 휴가가 자동으로 취소되었습니다.")
                .contains("취소 사유: 육아휴직 기간(2026-12-01 ~ 2027-05-31)과 겹쳐 자동 취소되었습니다.")
                .contains("처리 상태: 강제 취소");
        assertThat(rejected.body())
                .contains("육아휴직 기간(2026-12-01 ~ 2027-05-31)이 확정되어 겹치는 휴가 신청이 자동으로 반려되었습니다.")
                .contains("반려 사유: 육아휴직 기간(2026-12-01 ~ 2027-05-31)과 겹쳐 자동 반려되었습니다.")
                .contains("처리 상태: 반려");
    }

    // 결재는 팀장·인사관리자·시스템 관리자 중 누구든 한 번으로 확정된다(정책 6장). 누가 어떤 자격으로 처리했는지 남아야 한다
    // (처리자 줄에는 부서 칸이 없다. 이름과 자격만 적는다)
    // 최상위 팀장·인사관리자의 본인 휴가는 자기가 결재한다(정책 6장). 따로 "자가 승인" 문구를 만들지 않고 이 처리자 줄로 드러낸다
    @Test
    @DisplayName("처리 결과 메일에는 처리자의 이름과 자격이 들어간다")
    void resultMailIncludesProcessorNameAndCapacity() {
        // given: 시스템 관리자 처리자
        Handler systemAdmin = new Handler("시스템 관리자", "관리자");

        // when & then: 승인·취소 승인·취소 반려·결재 대기 취소·팀장용 취소 안내·철회 모두 "처리자: 이름 (자격)" 줄이 있다(철회는 신청자 본인)
        assertThat(LeaveMailTemplates.approved(info, DOMAIN, BASE, teamLead).body())
                .contains("처리자: 김팀장 (팀장)");
        assertThat(LeaveMailTemplates.cancelApproved(info, DOMAIN, BASE, hrHandler).body())
                .contains("홍길동님의 휴가 취소 요청이 승인되어 휴가가 취소되었습니다")
                .contains("처리자: 이인사 (인사관리자)");
        assertThat(LeaveMailTemplates.cancelRejected(info, DOMAIN, BASE, teamLead, "인력 부족").body())
                .contains("김팀장님이 휴가 취소 요청을 반려했습니다")
                .contains("처리자: 김팀장 (팀장)");
        assertThat(LeaveMailTemplates.cancelledByHr(info, DOMAIN, BASE, systemAdmin, null).body())
                .contains("처리자: 관리자 (시스템 관리자)");
        assertThat(LeaveMailTemplates.leadCancelledInfo(info, DOMAIN, BASE, hrHandler).body())
                .contains("처리자: 이인사 (인사관리자)");
        assertThat(LeaveMailTemplates.withdrawn(info, DOMAIN, BASE, 0).body())
                .contains("처리자: 홍길동 (신청자)");
    }

    // 아직 아무도 처리하지 않은 단계라 처리자 줄이 있으면 틀린 정보가 된다
    @Test
    @DisplayName("신청과 취소 요청 메일에는 처리자 줄이 없다")
    void requestAndCancelRequestMailsHaveNoProcessorRow() {
        // when & then: 접수·결재 요청·취소 요청 메일에는 처리자 줄이 없다
        assertThat(LeaveMailTemplates.submitted(info, DOMAIN, BASE).body()).doesNotContain("처리자:");
        assertThat(LeaveMailTemplates.approvalRequest(info, DOMAIN, BASE).body()).doesNotContain("처리자:");
        assertThat(LeaveMailTemplates.cancelRequested(info, DOMAIN, BASE, "일정 변경").body()).doesNotContain("처리자:");
    }

    // Message-ID 는 "<…@도메인>" 모양이라 보내는 주소에서 도메인을 꺼낸다. 표시 이름이 붙거나 주소 설정이 이상해도 깨진 ID 가 되면 안 된다
    @Test
    @DisplayName("Message ID 도메인은 보내는 주소에서 가져오고 없으면 기본값이다")
    void messageIdDomainComesFromSenderOrDefault() {
        // when & then: 일반 주소·표시 이름 붙은 주소에서는 도메인을, null·@ 없는 값이면 기본 도메인을 쓴다
        assertThat(LeaveMailTemplates.domainOf("no-reply@company.com")).isEqualTo("company.com");
        assertThat(LeaveMailTemplates.domainOf("연차관리 <hr@corp.co.kr>")).isEqualTo("corp.co.kr");
        assertThat(LeaveMailTemplates.domainOf(null)).isEqualTo("annual-leave.local");
        assertThat(LeaveMailTemplates.domainOf("no-at-sign")).isEqualTo("annual-leave.local");
    }

    // --- 묶음 신청(떨어진 날짜를 한 번에 신청, 2026-10-23 사용자 답변) ---

    // 묶음 신청 101·102번(10/10, 10/14): 묶음의 첫 신청은 101번. 제목에는 메일마다 그 건의 날짜만 쓴다
    private final LeaveMailTemplates.Batch firstBatch = new LeaveMailTemplates.Batch(101L, 1_700_000_000_000L, "10/10");
    private final LeaveMailTemplates.Batch secondBatch = new LeaveMailTemplates.Batch(101L, 1_700_000_000_000L, "10/14");

    // 묶음에 담긴 건들(두 건, 합계 2일)의 메일 정보
    private Info groupInfo(String period, String amount, int count) {
        return new Info(101L, 1_700_000_000_000L, "홍길동", "개발팀", "연차", period, amount, "가족 여행", firstBatch, count);
    }

    // 2026-10-26 사용자 결정: 묶음 신청 메일은 날짜마다인데 첫 날짜 메일이 대화의 첫 메일, 나머지는 그 답장이다.
    // 2차 테스트 M-02 피드백으로 제목도 그 건의 날짜만 쓴다(단건처럼 "… 10/10", 다음은 "RE: … 10/14").
    @Test
    @DisplayName("묶음 신청 메일은 첫 날짜가 대화의 첫 메일이고 나머지 날짜는 답장이다")
    void groupRequestMailStartsWithFirstDateAndRestReply() {
        // when: 10/10 건(첫 메일)과 10/14 건(답장)의 신청 접수 메일을 만든다
        Mail root = LeaveMailTemplates.batchSubmitted(groupInfo("2026-10-10", "1일", 1), DOMAIN, BASE, true);
        Mail reply = LeaveMailTemplates.batchSubmitted(new Info(102L, 1_700_000_000_500L, "홍길동", "개발팀", "연차",
                "2026-10-14", "1일", "가족 여행", secondBatch, 1), DOMAIN, BASE, false);

        // then: 첫 메일 ID 는 "leave-batch-첫 신청 번호-시각", 제목은 그 건의 날짜, 다른 날짜가 답장으로 온다는 안내
        assertThat(root.messageId()).isEqualTo("<leave-batch-101-1700000000000.applicant@company.com>");
        assertThat(root.subject()).isEqualTo("[연차관리] 휴가 - 홍길동 연차 10/10");
        assertThat(root.body()).contains("휴가 신청이 접수되었습니다.").contains("이 메일에 답장으로 한 건씩")
                .contains("휴가 기간: 2026-10-10 (1일)").doesNotContain("건수:");
        // then: 둘째 날짜는 첫 메일에 답장, 제목은 "RE: " + 그 건의 날짜, 표는 10/14
        assertThat(reply.messageId()).isNull();
        assertThat(reply.inReplyTo()).isEqualTo(root.messageId());
        assertThat(reply.subject()).isEqualTo("RE: [연차관리] 휴가 - 홍길동 연차 10/14");
        assertThat(reply.body()).contains("함께 신청한 휴가가 접수되었습니다.").contains("휴가 기간: 2026-10-14 (1일)");
    }

    // 승인은 건마다 나중에 오지만, 같은 묶음 대화에 붙어야 신청자가 한 대화에서 결과를 본다
    @Test
    @DisplayName("묶음에 속한 건의 승인 메일은 묶음 대화에 답장하고 표에는 그 건의 날짜만 쓴다")
    void groupedApprovalMailRepliesToGroupThreadWithOwnDates() {
        // given: 묶음 대화의 첫 메일(10/10 건 신청 접수)
        Mail root = LeaveMailTemplates.batchSubmitted(groupInfo("2026-10-10", "1일", 1), DOMAIN, BASE, true);

        // when: 그중 10/14 건(102번)의 팀장 승인 메일을 만든다
        Info second = new Info(102L, 1_700_000_000_500L, "홍길동", "개발팀", "연차", "2026-10-14", "1일", "가족 여행",
                secondBatch, 1);
        Mail reply = LeaveMailTemplates.approved(second, DOMAIN, BASE, teamLead);

        // then: 묶음 메일에 답장, 제목은 "RE: " + 그 건의 날짜, References 는 묶음의 두 대화, 표는 그 건의 기간
        assertThat(reply.inReplyTo()).isEqualTo(root.messageId());
        assertThat(reply.subject()).isEqualTo("RE: [연차관리] 휴가 - 홍길동 연차 10/14");
        assertThat(reply.references()).containsExactly("<leave-batch-101-1700000000000.applicant@company.com>",
                "<leave-batch-101-1700000000000.approver@company.com>");
        assertThat(reply.body()).contains("휴가 기간: 2026-10-14 (1일)").doesNotContain("건수:");
    }

    // 자동 승인이 일부만 된 드문 묶음은 같은 대화에 두 통을 보낸다. 같은 Message-ID 를 두 번 쓰면 받는 쪽이 뒤 메일을 버릴 수 있다
    @Test
    @DisplayName("같은 묶음 대화의 두 번째 메일은 답장이다")
    void secondMailInSameGroupThreadIsReply() {
        // when: 대화에 처음이 아닌 자동 승인 안내(신청자·결재자)
        Mail applicant = LeaveMailTemplates.batchAutoApproved(groupInfo("2026-10-14", "1일", 1), DOMAIN, BASE, teamLead,
                "김팀장 팀장 설정", false);
        Mail approver = LeaveMailTemplates.batchAutoApprovedInfo(groupInfo("2026-10-14", "1일", 1), DOMAIN, BASE, teamLead,
                "김팀장 팀장 설정", false);

        // then: 둘 다 자기 ID 없이 각 대화의 첫 메일에 답장
        assertThat(applicant.messageId()).isNull();
        assertThat(applicant.inReplyTo()).isEqualTo("<leave-batch-101-1700000000000.applicant@company.com>");
        assertThat(approver.messageId()).isNull();
        assertThat(approver.inReplyTo()).isEqualTo("<leave-batch-101-1700000000000.approver@company.com>");
    }

    // 자동 승인을 켜는 순간 처리하는 결재 대기 건은 접수 메일이 이미 대화의 첫 메일이다(같은 ID 를 다시 쓰면 안 된다)
    @Test
    @DisplayName("결재 대기였다가 자동 승인된 건의 승인 메일은 접수 메일에 답장한다")
    void autoApprovedAfterPendingMailRepliesToReceiptMail() {
        // when: 신청과 함께가 아닌(스위치를 켤 때) 자동 승인 메일
        Mail mail = LeaveMailTemplates.autoApproved(info, DOMAIN, BASE, teamLead, "김팀장 팀장 설정", false);

        // then: 접수 메일에 답장하고, 결재 대기 중이던 휴가라고 쓴다
        assertThat(mail.messageId()).isNull();
        assertThat(mail.inReplyTo()).isEqualTo(LeaveMailTemplates.threadId(info, Thread.APPLICANT, DOMAIN));
        assertThat(mail.body()).contains("결재 대기 중이던 휴가가 자동 승인 설정으로 인해 자동승인 되었습니다");
    }

    // --- 지난 날짜 직접 등록(2026-10-23 사용자 답변) ---

    // 지난 날짜는 결재를 거치지 않고 인사관리자가 넣은 기록이라 "승인" 안내가 아니라 등록 사실만 알린다
    @Test
    @DisplayName("지난 날짜 등록 메일은 승인이 아니라 등록 안내이고 등록한 사람을 쓴다")
    void pastDateRegistrationMailIsRegisteredNoticeWithRegistrar() {
        // when: 인사관리자 지난 날짜 등록 메일을 만든다
        Mail mail = LeaveMailTemplates.registeredPast(info, DOMAIN, BASE, hrHandler);

        // then: 신청자 대화의 첫 메일, 등록한 사람·종류·기간(일수)·등록 완료, "승인"이라는 말은 없다
        assertThat(mail.messageId()).isEqualTo(LeaveMailTemplates.threadId(info, Thread.APPLICANT, DOMAIN));
        assertThat(mail.body()).contains("이인사님이 홍길동님의 지난 날짜의 휴가 사용을 기록했습니다.")
                .contains("등록한 사람: 이인사 (인사관리자)")
                .contains("휴가 구분: 경조사(본인 결혼)")
                .contains("휴가 기간: 2026-10-14 ~ 2026-10-16 (3일)")
                .contains("등록 사유: 결혼식")
                .contains("처리 상태: 등록 완료")
                .doesNotContain("승인").doesNotContain("신청 사유");
    }

    // 참조로 받는 동료에게도 지난 날짜 등록은 처리 상태를 "승인"이 아니라 "등록"으로 알린다. 제목·문장은 "일정"으로(2026-10-27)
    @Test
    @DisplayName("지난 날짜 등록의 참조 안내는 일정 추가로 알리고 처리 상태는 등록이다")
    void pastDateRegistrationCcNoticeIsEventAddedWithRegisteredStatus() {
        // when: 등록 사건의 참조 안내
        Mail mail = LeaveMailTemplates.ccNotice(info, LeaveMailTemplates.CcEvent.REGISTERED, "2026-10-14", BASE,
                hrHandler, null);

        // then: 제목은 "홍길동님의 일정", 문장은 "일정이 추가", 처리 상태는 "등록 완료"
        assertThat(mail.subject()).isEqualTo("[연차관리] 홍길동님의 일정 (2026-10-14 ~ 2026-10-16)");
        assertThat(mail.body()).startsWith("홍길동님의 일정\n\n홍길동님의 일정이 추가되었습니다.\n자세한 내용은 캘린더를 참고해주세요.")
                .contains("처리 상태: 등록 완료").doesNotContain("승인");
    }
}
