package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.notification.NotificationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 메일 참조 안내를 보내는 사건과 보내지 않는 사건, 숨김 종류 표시, 담당 팀장·처리한 사람 빼기.
 * 받는 사람 고르기는 {@link MailCcService}(가짜)로 두고 messenger 가 무엇을 보내는지만 본다.
 *
 * <p>규칙 출처: policy-overview 8-1장 "휴가 메일 참조", 결정 기록 docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
 * <ul>
 *   <li>보내는 때 = 캘린더가 바뀌는 일(승인·자동 승인·강제 등록·취소 확정·강제 취소·금지 기간 자동 취소)뿐이다.</li>
 *   <li>결과 메일을 이미 받는 담당 팀장과 처리한 사람은 받는 사람에서 뺀다.</li>
 *   <li>"동료에게 종류 숨기기" 종류는 고르지 않아 전원에게 갈 때만 "휴가"로 쓴다.</li>
 *   <li>제목에 종류·신청 사유를 넣지 않고, 처리자 줄과 자동 승인이면 따른 설정을 넣는다(commit 8ddb11a).</li>
 * </ul>
 * 등장인물: 신청자(1), 팀장(2), 인사관리자(3), 참조로 받는 동료(4). 휴가는 2026-11-03 하루.
 */
@DisplayName("휴가 메일 참조 안내")
class LeaveMessengerMailCcTest {

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MailCcService mailCc = mock(MailCcService.class);
    private LeaveMessenger messenger;

    private final Employee applicant = employee(1L, "신청자", Role.EMPLOYEE);
    private final Employee teamLead = employee(2L, "팀장", Role.TEAM_LEAD);
    private final Employee hr = employee(3L, "인사", Role.HR_ADMIN);
    private final Employee colleague = employee(4L, "동료", Role.EMPLOYEE);
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);
    private final LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#000", 5)
            .hideFromCoworkers(true);

    // 기본: 신청자가 동료(4번)를 참조로 직접 골라 둔 상태
    @BeforeEach
    void setUp() {
        messenger = new LeaveMessenger(mock(NotificationService.class), events,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), mailCc, null);
        givenRecipients(true, colleague);
    }

    // 8-1장 표의 "보냄" 칸: 승인·강제 등록·취소 승인·본인 확정 취소·강제 취소·금지 기간 자동 취소
    @Test
    @DisplayName("캘린더가 바뀌는 일에는 참조 안내를 보낸다")
    void sendsCcNoticeForCalendarChanges() {
        // given: 2026-11-03 연차 한 건과 캘린더가 바뀌는 사건 6가지
        LeaveRequest r = leaveRequest(annual);
        List<Consumer<LeaveMessenger>> messengerCalls = List.of(
                m -> m.approved(r, teamLead, null),
                m -> m.registered(r, hr, teamLead),
                m -> m.cancelApproved(r, teamLead, null),
                m -> m.leadCancelledInfo(r, null, applicant),
                m -> m.forceCancelled(r, hr, "사유", teamLead),
                m -> m.blackoutCancelled(r, hr, "2026-12-24 ~ 2026-12-31", "결산",
                        com.company.leave.mail.LeaveMailTemplates.BlackoutLeftover.NONE, teamLead));

        // when: 사건마다 한 번씩 알림 처리
        messengerCalls.forEach(e -> e.accept(messenger));

        // then: 사건마다 참조 안내 한 통씩, 고른 동료에게 숨은 참조로
        assertThat(ccMails()).hasSize(messengerCalls.size()).allSatisfy(m -> assertThat(m.bcc()).containsExactly("e4@company.com"));
    }

    // 8-1장 표의 "보내지 않음" 칸: 캘린더에 승인 휴가가 생기거나 없어지지 않는 일에는 안내하지 않는다.
    @Test
    @DisplayName("신청 반려 취소 요청 취소 반려 철회 대기 취소 자동 반려에는 보내지 않는다")
    void skipsCcForRequestRejectCancelRequestWithdrawAndAutoReject() {
        // given: 2026-11-03 연차 한 건
        LeaveRequest r = leaveRequest(annual);

        // when: 신청·반려·취소 요청·취소 반려·결재 대기 철회·결재 대기 강제 취소·금지 기간 자동 반려
        messenger.submitted(r, List.of(teamLead), "팀장 승인");
        messenger.rejected(r, teamLead, "사유");
        messenger.cancelRequested(r, List.of(teamLead));
        messenger.cancelRejected(r, teamLead, "사유");
        messenger.withdrawn(r, List.of(teamLead), e -> 0);
        messenger.cancelledByHr(r, hr, "사유");
        messenger.blackoutRejected(r, hr, "결산", com.company.leave.mail.LeaveMailTemplates.BlackoutLeftover.FUTURE);

        // then: 참조 안내는 한 통도 없음
        assertThat(ccMails()).isEmpty();
    }

    // 받는 사람이 많으므로 제목에는 종류를, 본문에는 신청 사유를 넣지 않는다(개인 사정 노출 방지).
    @Test
    @DisplayName("승인은 일정 추가이고 취소는 일정 취소이며 제목에 종류를 넣지 않는다")
    void approvalAddsAndCancelRemovesEventWithoutTypeInSubject() {
        // when: 팀장 승인 한 건, 인사관리자 강제 취소 한 건
        messenger.approved(leaveRequest(annual), teamLead, null);
        messenger.forceCancelled(leaveRequest(annual), hr, "사유", null);

        // then: 제목은 "휴가 승인/취소 안내 (날짜)"로만, 종류(연차)는 본문에만, 신청 사유 "개인 사정"은 없음
        List<LeaveCcMail> mails = ccMails();
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 신청자님의 일정 (2026-11-03)");
        assertThat(mails.get(0).text()).contains("신청자님의 일정이 추가되었습니다.").contains("연차");
        assertThat(mails.get(1).subject()).isEqualTo("[연차관리] 신청자님의 일정 (2026-11-03)");
        assertThat(mails.get(1).text()).contains("신청자님의 일정이 취소되었습니다.")
                .doesNotContain("개인 사정"); // 신청 사유는 넣지 않는다
    }

    // 누가 처리했는지, 자동 승인이면 어느 팀 설정 때문인지 받는 사람이 알 수 있어야 한다(commit 8ddb11a).
    @Test
    @DisplayName("참조 안내에는 처리자가 들어가고 자동 승인이면 따른 설정도 들어간다")
    void ccNoticeIncludesProcessorAndAutoApprovalSetting() {
        // given: 2026-11-03 연차 한 건
        LeaveRequest r = leaveRequest(annual);

        // when: 인사관리자 강제 등록, 팀장 설정에 따른 자동 승인, 취소 자동 승인
        messenger.registered(r, hr, teamLead);
        messenger.autoApproved(r, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead));
        messenger.autoCancelApproved(r, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead));

        // then: 강제 등록은 처리자 "인사 (인사관리자)"만(결재 방식 줄 없음), 자동 처리는 처리자와 따른 설정 줄
        List<LeaveCcMail> mails = ccMails();
        assertThat(mails.get(0).text()).contains("처리자").contains("인사 (인사관리자)").doesNotContain("결재 방식");
        assertThat(mails.get(0).html()).contains("인사 (인사관리자)");
        assertThat(mails.get(1).text()).contains("팀장 (팀장)").contains("자동 승인 (팀장 팀장 설정)");
        assertThat(mails.get(2).text()).contains("취소 자동 승인 (팀장 팀장 설정)");
    }

    // 병가처럼 "동료에게 종류 숨기기"를 켠 종류는 전원 발송 때 종류를 감춘다. 직접 고른 사람에게는 그대로 보인다.
    @Test
    @DisplayName("숨김 종류는 고르지 않아 전체에게 갈 때만 휴가로 쓴다")
    void hiddenTypeShownAsLeaveOnlyWhenSentToEveryone() {
        // when: 참조를 고르지 않아 전원에게 가는 병가 승인, 이어서 동료를 직접 고른 병가 승인
        givenRecipients(false, colleague);
        messenger.approved(leaveRequest(sick), teamLead, null);
        givenRecipients(true, colleague);
        messenger.approved(leaveRequest(sick), teamLead, null);

        // then: 전원 발송은 "병가" 대신 휴가로, 고른 사람에게는 "병가". 문장은 둘 다 "일정이 추가되었습니다"
        List<LeaveCcMail> mails = ccMails();
        // 전 직원 전송에는 "참조를 고르지 않아…" 설명을 넣지 않는다
        assertThat(mails.get(0).text()).doesNotContain("병가").contains("휴가 구분")
                .doesNotContain("전 직원에게 보내는 안내").doesNotContain("고르지 않아");
        assertThat(mails.get(0).html()).doesNotContain("병가");
        assertThat(mails.get(1).text()).contains("병가").contains("일정이 추가되었습니다.\n자세한 내용은 캘린더를 참고해주세요.");
        assertThat(mails.get(0).text()).contains("일정이 추가되었습니다.");
    }

    // 숨김은 켠 종류에만 적용된다. 연차는 전원 발송이어도 종류를 그대로 쓴다.
    @Test
    @DisplayName("숨기지 않는 종류는 전체에게 가도 종류를 그대로 쓴다")
    void visibleTypeKeepsNameEvenWhenSentToEveryone() {
        // given: 참조를 고르지 않아 전원에게 가는 상황
        givenRecipients(false, colleague);

        // when: 연차 승인
        messenger.approved(leaveRequest(annual), teamLead, null);

        // then: 안내 한 통, 본문에 "연차"
        assertThat(ccMails()).singleElement().satisfies(m -> assertThat(m.text()).contains("연차"));
    }

    // 담당 팀장은 결과 메일 참조로, 처리한 인사관리자는 자기가 한 일이라 이미 안다. 같은 내용을 두 번 받지 않게 뺀다.
    @Test
    @DisplayName("결과 메일을 받는 담당 팀장과 처리한 사람은 받는 사람에서 뺀다")
    void excludesResultMailLeadAndProcessorFromRecipients() {
        // when: 인사관리자(3번)가 강제 등록, 담당 팀장은 2번
        messenger.registered(leaveRequest(annual), hr, teamLead);

        // then: 받는 사람을 고를 때 2번·3번을 빼 달라고 요청
        verify(mailCc).recipientsFor(eq(applicant), eq(Set.of(2L, 3L)));
    }

    // 자동 승인도 캘린더가 바뀌는 일이다. 결재자인 팀장은 "자동 승인됨" 안내를 따로 받으므로 참조에서 뺀다.
    @Test
    @DisplayName("자동 승인과 취소 자동 승인에도 보내고 안내를 받는 결재 팀장은 뺀다")
    void sendsOnAutoApprovalsExcludingNotifiedApprover() {
        // given: 2026-11-03 연차 한 건
        LeaveRequest r = leaveRequest(annual);

        // when: 팀장 설정에 따른 자동 승인과 취소 자동 승인
        messenger.autoApproved(r, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead));
        messenger.autoCancelApproved(r, LeaveMessenger.handler(teamLead), "팀장 팀장 설정", List.of(teamLead));

        // then: 승인 안내·취소 안내 두 통, 두 번 모두 팀장(2번)만 빼고 받는 사람을 고름
        List<LeaveCcMail> mails = ccMails();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).text()).contains("신청자님의 일정이 추가되었습니다.");
        assertThat(mails.get(1).text()).contains("신청자님의 일정이 취소되었습니다.");
        verify(mailCc, org.mockito.Mockito.times(2)).recipientsFor(eq(applicant), eq(Set.of(2L)));
    }

    // 위에 결재할 팀장이 없는 팀장의 본인 신청은 결재자가 없으니 뺄 사람도 없다.
    // 날짜가 지나 자동 취소된 결재 대기는 승인된 적이 없어 캘린더가 바뀌지 않는다.
    @Test
    @DisplayName("최상위 팀장 본인 신청의 자동 승인은 뺄 결재자 없이 보내고 날짜 지나 자동 취소에는 보내지 않는다")
    void topLeadSelfApprovalSendsWithoutExclusionAndExpiryCancelSkips() {
        // given: 2026-11-03 연차 한 건
        LeaveRequest r = leaveRequest(annual);

        // when: 본인 결재로 자동 승인(결재자 없음), 그리고 날짜가 지난 결재 대기 자동 취소
        messenger.autoApproved(r, LeaveMessenger.handler(applicant), "경영지원팀 설정", List.of());
        messenger.expiredPending(r, LeaveMessenger.handler(teamLead), "신청한 날짜가 지나 자동 취소되었습니다.");

        // then: 자동 승인 안내 한 통만, 빼는 사람 없이 받는 사람을 고름
        assertThat(ccMails()).hasSize(1);
        verify(mailCc).recipientsFor(eq(applicant), eq(Set.of()));
    }

    // 최상위 부서 팀장 공석 설정의 자동 승인(2026-10-28)은 결재자가 없고, 자동 승인 안내는 인사관리자 여럿이 받는다.
    // 안내를 받은 인사관리자 모두를 참조에서 빼야 같은 내용을 두 번 받지 않는다(예전에는 첫 사람만 뺐다).
    @Test
    @DisplayName("팀장 공석 설정의 자동 승인은 처리자 줄 없이 보내고 안내받는 인사관리자를 모두 뺀다")
    void vacantLeadAutoApprovalOmitsProcessorAndExcludesNotifiedHr() {
        // given: 2026-11-03 연차 한 건, 자동 승인 안내를 받는 인사관리자 두 명(3번, 5번)
        LeaveRequest r = leaveRequest(annual);
        Employee hr2 = employee(5L, "인사2", Role.HR_ADMIN);

        // when: 회사(팀장 공석) 설정으로 자동 승인과 취소 자동 승인, 처리자 없음
        messenger.autoApproved(r, null, "회사, 팀장 공석", List.of(hr, hr2));
        messenger.autoCancelApproved(r, null, "회사, 팀장 공석", List.of(hr, hr2));

        // then: 두 통 모두 처리자 줄 없이 "자동 승인 (회사, 팀장 공석)", 3번·5번을 빼고 받는 사람을 고름
        List<LeaveCcMail> mails = ccMails();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).text()).contains("자동 승인 (회사, 팀장 공석)").doesNotContain("처리자");
        assertThat(mails.get(1).text()).contains("취소 자동 승인 (회사, 팀장 공석)");
        verify(mailCc, org.mockito.Mockito.times(2)).recipientsFor(eq(applicant), eq(Set.of(3L, 5L)));
    }

    // 고른 사람이 담당 팀장뿐이라 빼고 나면 아무도 없는 경우 등: 빈 숨은 참조 메일을 보내지 않는다.
    @Test
    @DisplayName("받을 사람이 없으면 보내지 않는다")
    void sendsNothingWithoutRecipients() {
        // given: 받는 사람 목록이 비어 있음
        givenRecipients(true);

        // when: 팀장 승인
        messenger.approved(leaveRequest(annual), teamLead, null);

        // then: 참조 안내 없음
        assertThat(ccMails()).isEmpty();
    }

    // 참조 받는 사람을 고르는 서비스의 답: chosen = 신청자가 직접 골랐는지(false 면 재직자 전원)
    private void givenRecipients(boolean chosen, Employee... people) {
        lenient().when(mailCc.recipientsFor(any(), any())).thenReturn(new MailCcService.Recipients(List.of(people), chosen));
    }

    // 발행된 이벤트 중 참조 안내 메일만 순서대로(결과 메일·결재 요청 메일은 제외)
    private List<LeaveCcMail> ccMails() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(LeaveCcMail.class::isInstance).map(LeaveCcMail.class::cast).toList();
    }

    private LeaveRequest leaveRequest(LeaveType type) {
        LocalDate day = LocalDate.of(2026, 11, 3);
        return new LeaveRequest(applicant, type, day, day, BigDecimal.ONE, BigDecimal.ONE, 2026, "개인 사정");
    }

    private static Employee employee(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
