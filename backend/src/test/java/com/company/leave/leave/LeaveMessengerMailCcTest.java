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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 메일 참조 안내를 보내는 사건과 보내지 않는 사건, 숨김 종류 표시, 담당 팀장·처리한 사람 빼기.
 * 받는 사람 고르기는 {@link MailCcService}(가짜)로 두고 messenger 가 무엇을 보내는지만 본다.
 */
@DisplayName("휴가 메일 참조 안내")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveMessengerMailCcTest {

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MailCcService mailCc = mock(MailCcService.class);
    private LeaveMessenger messenger;

    private final Employee 신청자 = 직원(1L, "신청자", Role.EMPLOYEE);
    private final Employee 팀장 = 직원(2L, "팀장", Role.TEAM_LEAD);
    private final Employee 인사 = 직원(3L, "인사", Role.HR_ADMIN);
    private final Employee 동료 = 직원(4L, "동료", Role.EMPLOYEE);
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);
    private final LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#000", 5)
            .hideFromCoworkers(true);

    @BeforeEach
    void setUp() {
        messenger = new LeaveMessenger(mock(NotificationService.class), events,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), mailCc);
        받는_사람(true, 동료);
    }

    @Test
    void 캘린더가_바뀌는_일에는_참조_안내를_보낸다() {
        LeaveRequest r = 신청(연차);
        List<Consumer<LeaveMessenger>> 사건 = List.of(
                m -> m.approved(r, 팀장, null),
                m -> m.registered(r, 인사, 팀장),
                m -> m.cancelApproved(r, 팀장, null),
                m -> m.leadCancelledInfo(r, null, 신청자),
                m -> m.forceCancelled(r, 인사, "사유", 팀장),
                m -> m.blackoutCancelled(r, 인사, "2026-12-24 ~ 2026-12-31", "결산", false, 팀장));

        사건.forEach(e -> e.accept(messenger));

        assertThat(참조_메일()).hasSize(사건.size()).allSatisfy(m -> assertThat(m.bcc()).containsExactly("e4@company.com"));
    }

    @Test
    void 신청_반려_취소_요청_취소_반려_철회_대기_취소_자동_반려에는_보내지_않는다() {
        LeaveRequest r = 신청(연차);

        messenger.submitted(r, List.of(팀장), "팀장 승인");
        messenger.rejected(r, 팀장, "사유");
        messenger.cancelRequested(r, List.of(팀장));
        messenger.cancelRejected(r, 팀장, "사유");
        messenger.withdrawn(r, List.of(팀장), e -> 0);
        messenger.cancelledByHr(r, 인사, "사유");
        messenger.blackoutRejected(r, 인사, "결산", true);

        assertThat(참조_메일()).isEmpty();
    }

    @Test
    void 승인은_승인_안내이고_취소는_취소_안내이며_제목에_종류를_넣지_않는다() {
        messenger.approved(신청(연차), 팀장, null);
        messenger.forceCancelled(신청(연차), 인사, "사유", null);

        List<LeaveCcMail> mails = 참조_메일();
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 신청자님 휴가 승인 안내 (2026-11-03)");
        assertThat(mails.get(0).text()).contains("신청자님의 휴가가 승인되었습니다.").contains("연차");
        assertThat(mails.get(1).subject()).isEqualTo("[연차관리] 신청자님 휴가 취소 안내 (2026-11-03)");
        assertThat(mails.get(1).text()).contains("신청자님의 승인된 휴가가 취소되었습니다.")
                .doesNotContain("개인 사정"); // 신청 사유는 넣지 않는다
    }

    @Test
    void 참조_안내에는_처리자가_들어가고_자동_승인이면_따른_설정도_들어간다() {
        LeaveRequest r = 신청(연차);

        messenger.registered(r, 인사, 팀장);
        messenger.autoApproved(r, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장));
        messenger.autoCancelApproved(r, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장));

        List<LeaveCcMail> mails = 참조_메일();
        assertThat(mails.get(0).text()).contains("처리자").contains("인사 (인사관리자)").doesNotContain("결재 방식");
        assertThat(mails.get(0).html()).contains("인사 (인사관리자)");
        assertThat(mails.get(1).text()).contains("팀장 (팀장)").contains("자동 승인 (팀장 팀장 설정)");
        assertThat(mails.get(2).text()).contains("취소 자동 승인 (팀장 팀장 설정)");
    }

    @Test
    void 숨김_종류는_고르지_않아_전체에게_갈_때만_휴가로_쓴다() {
        받는_사람(false, 동료);
        messenger.approved(신청(병가), 팀장, null);
        받는_사람(true, 동료);
        messenger.approved(신청(병가), 팀장, null);

        List<LeaveCcMail> mails = 참조_메일();
        // 전 직원 전송에는 "참조를 고르지 않아…" 설명을 넣지 않는다
        assertThat(mails.get(0).text()).doesNotContain("병가").contains("휴가 구분")
                .doesNotContain("전 직원에게 보내는 안내").doesNotContain("고르지 않아");
        assertThat(mails.get(0).html()).doesNotContain("병가");
        assertThat(mails.get(1).text()).contains("병가").contains("고른 분께 보내는 안내");
    }

    @Test
    void 숨기지_않는_종류는_전체에게_가도_종류를_그대로_쓴다() {
        받는_사람(false, 동료);

        messenger.approved(신청(연차), 팀장, null);

        assertThat(참조_메일()).singleElement().satisfies(m -> assertThat(m.text()).contains("연차"));
    }

    @Test
    void 결과_메일을_받는_담당_팀장과_처리한_사람은_받는_사람에서_뺀다() {
        messenger.registered(신청(연차), 인사, 팀장);

        verify(mailCc).recipientsFor(eq(신청자), eq(Set.of(2L, 3L)));
    }

    @Test
    void 자동_승인과_취소_자동_승인에도_보내고_안내를_받는_결재_팀장은_뺀다() {
        LeaveRequest r = 신청(연차);

        messenger.autoApproved(r, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장));
        messenger.autoCancelApproved(r, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장));

        List<LeaveCcMail> mails = 참조_메일();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).text()).contains("신청자님의 휴가가 승인되었습니다.");
        assertThat(mails.get(1).text()).contains("신청자님의 승인된 휴가가 취소되었습니다.");
        verify(mailCc, org.mockito.Mockito.times(2)).recipientsFor(eq(신청자), eq(Set.of(2L)));
    }

    @Test
    void 최상위_팀장_본인_신청의_자동_승인은_뺄_결재자_없이_보내고_날짜_지나_자동_취소에는_보내지_않는다() {
        LeaveRequest r = 신청(연차);

        messenger.autoApproved(r, LeaveMessenger.handler(신청자), "경영지원팀 설정", List.of());
        messenger.expiredPending(r, LeaveMessenger.handler(팀장), "신청한 날짜가 지나 자동 취소되었습니다.");

        assertThat(참조_메일()).hasSize(1);
        verify(mailCc).recipientsFor(eq(신청자), eq(Set.of()));
    }

    @Test
    void 받을_사람이_없으면_보내지_않는다() {
        받는_사람(true);

        messenger.approved(신청(연차), 팀장, null);

        assertThat(참조_메일()).isEmpty();
    }

    private void 받는_사람(boolean chosen, Employee... people) {
        lenient().when(mailCc.recipientsFor(any(), any())).thenReturn(new MailCcService.Recipients(List.of(people), chosen));
    }

    private List<LeaveCcMail> 참조_메일() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(LeaveCcMail.class::isInstance).map(LeaveCcMail.class::cast).toList();
    }

    private LeaveRequest 신청(LeaveType type) {
        LocalDate day = LocalDate.of(2026, 11, 3);
        return new LeaveRequest(신청자, type, day, day, BigDecimal.ONE, BigDecimal.ONE, 2026, "개인 사정");
    }

    private static Employee 직원(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
