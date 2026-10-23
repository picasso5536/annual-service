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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 묶음 신청(떨어진 날짜를 한 번에 신청)의 메일: 신청 메일은 묶음 한 통, 건마다 나중에 오는 메일은 그 묶음 대화에 답장.
 * 앱 알림·결재는 건마다 따로다. 신청 건의 batch_root_id 로 묶음의 다른 건을 읽어 제목·Message-ID 를 맞춘다(V23).
 *
 * <p>규칙 출처: 2026-10-23 사용자 답변(묶음 신청 메일 1통, "날짜 | 10/10, 10/14", "건수 | 2건", 승인되는 순서대로 묶음 메일의
 * 답장, 자동 승인이면 승인 메일도 1통), policy-overview 6장, developer-guide 12장.
 * 등장인물: 신청자(1), 팀장(2), 참조로 받는 동료(4). 묶음은 2026-11-03(101번, 첫 신청)과 2026-11-05(102번).
 */
@DisplayName("묶음 신청 메일")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveMessengerBatchMailTest {

    private static final String 신청자_대화 = "<leave-batch-101-1700000000000.applicant@company.com>";
    private static final String 결재자_대화 = "<leave-batch-101-1700000000000.approver@company.com>";

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final MailCcService mailCc = mock(MailCcService.class);
    private final LeaveRequestRepository requests = mock(LeaveRequestRepository.class);
    private LeaveMessenger messenger;

    private final Employee 신청자 = 직원(1L, "신청자", Role.EMPLOYEE);
    private final Employee 팀장 = 직원(2L, "팀장", Role.TEAM_LEAD);
    private final Employee 동료 = 직원(4L, "동료", Role.EMPLOYEE);
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);

    private LeaveRequest 첫째;
    private LeaveRequest 둘째;

    // 공통 준비: 묶음 두 건(101번이 첫 신청), 저장소는 묶음의 두 건을 돌려주고, 신청자는 동료를 참조로 골라 둠
    @BeforeEach
    void setUp() {
        messenger = new LeaveMessenger(notifications, events,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), mailCc, requests);
        첫째 = 신청(101L, LocalDate.of(2026, 11, 3), 1_700_000_000_000L);
        둘째 = 신청(102L, LocalDate.of(2026, 11, 5), 1_700_000_000_500L);
        lenient().when(requests.findByBatchRootIdOrderByStartDateAsc(101L)).thenReturn(List.of(첫째, 둘째));
        lenient().when(mailCc.recipientsFor(any(), any())).thenReturn(new MailCcService.Recipients(List.of(동료), true));
    }

    // 사용자 답변의 핵심: 날짜 두 개를 한 번에 신청하면 신청 메일이 두 통이 아니라 한 통이고, 결재함·알림은 건마다다.
    @Test
    void 결재_대기_묶음은_신청자와_결재자에게_한_통씩_보내고_알림은_건마다다() {
        // given: 두 건이 결재 대기로 접수됨(메일은 모아 둠)
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.submitted(첫째, List.of(팀장), "팀장 승인", batch);
        messenger.submitted(둘째, List.of(팀장), "팀장 승인", batch);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 신청자 접수 한 통·팀장 결재 요청 한 통(각 묶음 대화의 첫 메일, 날짜 두 개·2건), 알림은 사람마다 두 건
        List<LeaveMail> mails = 휴가_메일();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).to()).containsExactly("e1@company.com");
        assertThat(mails.get(0).messageId()).isEqualTo(신청자_대화);
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 휴가 - 신청자 연차 11/3, 11/5");
        assertThat(mails.get(0).text()).contains("날짜: 11/3, 11/5").contains("건수: 2건").contains("합계: 2일");
        assertThat(mails.get(1).to()).containsExactly("e2@company.com");
        assertThat(mails.get(1).messageId()).isEqualTo(결재자_대화);
        verify(notifications, times(2)).notify(eq(1L), eq("LEAVE_SUBMITTED"), any(), any(), any());
        verify(notifications, times(2)).notify(eq(2L), eq("LEAVE_REQUESTED"), any(), any(), any());
    }

    // 승인은 건마다 되는 순서대로 오고, 각 승인 메일은 묶음 메일의 답장이어야 신청자가 한 대화에서 결과를 본다.
    @Test
    void 묶음의_건을_나중에_승인하면_묶음_메일에_답장하고_그_건의_날짜만_쓴다() {
        // when: 둘째 건(11/5)을 팀장이 먼저 승인
        messenger.approved(둘째, 팀장, null);

        // then: 묶음 신청자 대화에 답장, 제목은 "RE: " + 묶음 제목, 표에는 11/5 건만
        LeaveMail mail = 휴가_메일().get(0);
        assertThat(mail.messageId()).isNull();
        assertThat(mail.inReplyTo()).isEqualTo(신청자_대화);
        assertThat(mail.references()).containsExactly(신청자_대화, 결재자_대화);
        assertThat(mail.subject()).isEqualTo("RE: [연차관리] 휴가 - 신청자 연차 11/3, 11/5");
        assertThat(mail.text()).contains("휴가 기간: 2026-11-05 (1일)").doesNotContain("건수:");
    }

    // 반려·철회도 같은 묶음 대화에 붙는다(2026-10-23 리드 동의: 묶음 신청의 이후 메일은 모두 묶음 대화).
    @Test
    void 묶음의_건을_반려하거나_철회해도_묶음_대화에_답장한다() {
        // when: 첫째 건 반려, 둘째 건 신청자 철회
        messenger.rejected(첫째, 팀장, "인원 부족");
        messenger.withdrawn(둘째, List.of(팀장), e -> 0);

        // then: 반려는 신청자 대화, 철회는 결재자 대화에 답장
        List<LeaveMail> mails = 휴가_메일();
        assertThat(mails.get(0).inReplyTo()).isEqualTo(신청자_대화);
        assertThat(mails.get(1).inReplyTo()).isEqualTo(결재자_대화);
    }

    // 자동 승인이면 한 번에 승인되므로 승인 메일도 묶음 한 통이다. 동료에게 가는 참조 안내도 건마다가 아니라 한 통이다.
    @Test
    void 자동_승인_묶음은_승인_메일과_참조_안내를_한_통씩_보낸다() {
        // given: 두 건이 팀장 설정으로 자동 승인됨(메일은 모아 둠)
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.autoApproved(첫째, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장), batch, true);
        messenger.autoApproved(둘째, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장), batch, true);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 신청자 승인 안내·팀장 자동 승인 안내 한 통씩(각 대화의 첫 메일), 동료 참조 안내 한 통(2건)
        List<LeaveMail> mails = 휴가_메일();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).messageId()).isEqualTo(신청자_대화);
        assertThat(mails.get(0).text()).contains("휴가 2건이 자동 승인 설정에 따라").contains("건수: 2건");
        assertThat(mails.get(1).messageId()).isEqualTo(결재자_대화);
        assertThat(참조_메일()).singleElement().satisfies(m -> assertThat(m.text()).contains("건수: 2건"));
    }

    // 승인 검사에 일부만 걸린 드문 경우: 같은 대화에 두 통이 가므로 뒤 메일은 답장이어야 한다(Message-ID 중복 방지).
    @Test
    void 일부만_자동_승인되면_접수_메일이_첫_메일이고_승인_메일은_답장이다() {
        // given: 첫째는 결재 대기, 둘째는 자동 승인
        LeaveMessenger.BatchMail batch = new LeaveMessenger.BatchMail();
        messenger.submitted(첫째, List.of(팀장), "팀장 승인", batch);
        messenger.autoApproved(둘째, LeaveMessenger.handler(팀장), "팀장 팀장 설정", List.of(팀장), batch, true);

        // when: 묶음 메일을 보낸다
        messenger.sendBatch(batch);

        // then: 신청자에게 접수(첫 메일)와 승인(답장), 팀장에게 결재 요청(첫 메일)과 자동 승인 안내(답장)
        List<LeaveMail> mails = 휴가_메일();
        assertThat(mails).extracting(LeaveMail::messageId)
                .containsExactly(신청자_대화, 결재자_대화, null, null);
        assertThat(mails.get(2).inReplyTo()).isEqualTo(신청자_대화);
        assertThat(mails.get(3).inReplyTo()).isEqualTo(결재자_대화);
    }

    // 묶음이 아닌 건(batch_root_id 없음)은 지금처럼 건마다 대화다.
    @Test
    void 묶음이_아닌_건은_건마다_대화다() {
        // given: 묶음 없는 신청 7번
        LeaveRequest 단건 = new LeaveRequest(신청자, 연차, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 10),
                BigDecimal.ONE, BigDecimal.ONE, 2026, "개인 사정");
        ReflectionTestUtils.setField(단건, "id", 7L);

        // when: 팀장 승인
        messenger.approved(단건, 팀장, null);

        // then: 그 건의 대화에 답장
        assertThat(휴가_메일().get(0).inReplyTo()).startsWith("<leave-7-");
    }

    // 발행된 이벤트 중 휴가 결재 메일만 순서대로
    private List<LeaveMail> 휴가_메일() {
        return 이벤트(LeaveMail.class);
    }

    // 발행된 이벤트 중 참조 안내 메일만 순서대로
    private List<LeaveCcMail> 참조_메일() {
        return 이벤트(LeaveCcMail.class);
    }

    private <T> List<T> 이벤트(Class<T> type) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(type::isInstance).map(type::cast).toList();
    }

    // 묶음 101번에 든 연차 하루(신청 번호·날짜·신청 시각)
    private LeaveRequest 신청(Long id, LocalDate day, long createdMillis) {
        LeaveRequest r = new LeaveRequest(신청자, 연차, day, day, BigDecimal.ONE, BigDecimal.ONE, 2026, "가족 여행");
        ReflectionTestUtils.setField(r, "id", id);
        ReflectionTestUtils.setField(r, "createdAt", Instant.ofEpochMilli(createdMillis));
        r.joinBatch(101L);
        return r;
    }

    private static Employee 직원(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
