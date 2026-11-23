package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직 일정 공유 메일(2026-11-19 사용자 결정, docs/decisions/2026-11-17-leave-of-absence.md "사용자 임시 결정").
 * <ul>
 *   <li>휴직이 확정되거나(승인·자동 승인·직접 등록) 종료일이 바뀌거나(조기 복직·연장) 취소되면 직원이 고른 메일 참조자에게
 *       숨은 참조 한 통을 보낸다. 결재 대기 신청에는 보내지 않는다.</li>
 *   <li>휴가와 달리 아무도 고르지 않았으면 아무에게도 보내지 않는다(받는 사람은 {@link MailCcService#chosenRecipientsFor}).</li>
 *   <li>처리한 사람(승인한 결재자·인사관리자)은 받는 사람에서 뺀다. 사유는 넣지 않는다.</li>
 * </ul>
 * 알림 주소: 결재 요청은 휴직 결재의 결재 대기 보기로, 결재할 것이 남지 않은 결재자 알림(철회·자동 승인)은 받는 사람이 그 건을
 * 볼 수 있는 곳으로(인사관리자 휴직 관리, 팀장은 확정이면 캘린더·아니면 주소 없음, 2026-11-23 정적 점검 L14).
 * 직원: 개발팀원 11(신청자), 개발팀장 10, 인사관리자 30, 동료 40.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴직 일정 공유 메일과 알림 주소")
class AbsenceMessengerTest {

    private static final LocalDate JAN_4 = LocalDate.of(2027, 1, 4);

    @Mock private NotificationService notificationService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private MailCcService mailCc;

    private AbsenceMessenger messenger;
    private Employee member;
    private Employee devLead;
    private Employee hrAdmin;
    private Employee colleague;
    private AbsenceType childcare;

    // 공통 준비: 개발팀 조직과 직원 네 명, 육아휴직 종류
    @BeforeEach
    void setUp() {
        messenger = new AbsenceMessenger(notificationService, eventPublisher,
                new AccountMailProperties("no-reply@company.com", "https://leave.company.com"), mailCc);
        Department company = new Department("회사", null, 0);
        ReflectionTestUtils.setField(company, "id", 1L);
        Department devTeam = new Department("개발팀", company, 0);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        member = employee(11L, devTeam, Role.EMPLOYEE);
        devLead = employee(10L, devTeam, Role.TEAM_LEAD);
        hrAdmin = employee(30L, company, Role.HR_ADMIN);
        colleague = employee(40L, devTeam, Role.EMPLOYEE);
        childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS, false, 0);
        ReflectionTestUtils.setField(childcare, "id", 1L);
    }

    // 고른 동료가 일정 공유를 받아야 한다. 승인한 팀장은 이미 처리해 알고 있으므로 빼달라고 넘긴다. 사유는 개인 사정이라 넣지 않는다.
    @Test
    @DisplayName("승인되면 고른 참조자에게 사유 없이 일정 공유 메일을 보내고 승인한 사람은 뺀다")
    void approvedSendsCcToChosenWithoutReasonExcludingApprover() {
        // given: 사유가 있는 신청, 고른 참조자는 동료 40
        LeaveOfAbsence absence = LeaveOfAbsence.request(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), "가족 간병");
        absence.approve(devLead, Instant.parse("2026-10-21T01:00:00Z"), false);
        when(mailCc.chosenRecipientsFor(eq(member), eq(Set.of(10L)))).thenReturn(List.of(colleague));

        // when: 개발팀장 승인 안내
        messenger.approved(absence, devLead);

        // then: 동료 40 에게 숨은 참조 한 통, 제목·본문에 이름·종류·기간, 사유는 없음
        List<LeaveCcMail> cc = ccMails();
        assertThat(cc).hasSize(1);
        assertThat(cc.get(0).bcc()).containsExactly("e40@company.com");
        assertThat(cc.get(0).subject()).contains("직원11님의 휴직 일정").contains("2027-01-04 ~ 2027-03-31");
        assertThat(cc.get(0).text()).contains("휴직이 확정되었습니다").contains("육아휴직").contains("승인 완료")
                .doesNotContain("가족 간병");
    }

    // 휴가는 고른 사람이 없으면 재직자 전원에게 보내지만 휴직은 아무에게도 보내지 않는다(2026-11-19 사용자 결정).
    @Test
    @DisplayName("고른 참조자가 없으면 일정 공유 메일을 보내지 않는다")
    void noCcMailWhenNobodyChosen() {
        // given: 직접 등록된 휴직, 고른 참조자 없음
        LeaveOfAbsence absence = LeaveOfAbsence.register(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), null,
                hrAdmin, Instant.parse("2026-10-21T01:00:00Z"));
        when(mailCc.chosenRecipientsFor(eq(member), eq(Set.of(30L)))).thenReturn(List.of());

        // when: 직접 등록 안내
        messenger.registered(absence, hrAdmin);

        // then: 본인 결과 메일만, 일정 공유 메일은 없음
        assertThat(ccMails()).isEmpty();
    }

    // 결재 대기 신청은 아직 확정이 아니라 일정이 아니다. 참조자 조회조차 하지 않아야 한다.
    @Test
    @DisplayName("결재 대기 신청에는 일정 공유 메일을 보내지 않는다")
    void noCcMailOnPendingRequest() {
        // given: 결재 대기 신청
        LeaveOfAbsence absence = LeaveOfAbsence.request(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), null);

        // when: 결재자에게 결재 요청
        messenger.requested(absence, List.of(devLead), "팀장 직원10님 승인");

        // then: 참조자를 찾지 않고 일정 공유 메일도 없음
        verify(mailCc, never()).chosenRecipientsFor(any(), any());
        assertThat(ccMails()).isEmpty();
    }

    // 휴직 결재 화면을 휴직 목록에 합쳤고(2026-11-19 사용자 결정) 같은 날 그 목록 이름을 "휴직 결재"로 바꿨다(사용자 요청):
    // 결재 요청은 ?tab=absence-list 의 결재 대기 보기로 연결하고 메일 문구는 "관리 › 휴직 결재"여야 한다.
    // 예전 주소(?tab=absence)나 예전 이름("휴직 목록")을 다시 쓰면 메뉴에 없는 이름이 메일에 남는다.
    @Test
    @DisplayName("결재 요청 알림과 메일은 관리 › 휴직 결재의 결재 대기 보기로 연결한다")
    void approvalRequestLinksToAbsenceListPendingView() {
        // given: 결재 대기 신청
        LeaveOfAbsence absence = LeaveOfAbsence.request(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), null);

        // when: 개발팀장에게 결재 요청
        messenger.requested(absence, List.of(devLead), "팀장 직원10님 승인");

        // then: 알림 주소는 휴직 결재(?tab=absence-list) + 결재 대기
        verify(notificationService).notify(eq(10L), eq(AbsenceMessenger.REQUESTED), eq("휴직 신청 결재 요청"), any(),
                eq("/approvals?tab=absence-list&status=pending"));
        // then: 메일 본문도 휴직 결재를 가리키고 같은 주소로 바로가기, 예전 이름은 없다
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture());
        LeaveMail mail = events.getAllValues().stream().filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast)
                .findFirst().orElseThrow();
        assertThat(mail.text()).contains("관리 › 휴직 결재에서 결재를 부탁드립니다.")
                .contains("https://leave.company.com/approvals?tab=absence-list&status=pending")
                .doesNotContain("휴직 목록에서");
    }

    // 연장은 새 알림 종류(종에서 초록)로 본인에게 알리고, 참조자에게는 이전 종료일과 함께 기간 변경을 알린다. 처리한 인사관리자는 뺀다.
    @Test
    @DisplayName("연장되면 본인에게 연장 알림을 주고 참조자에게 이전 종료일과 함께 알린다")
    void extendedNotifiesEmployeeAndCcWithPreviousEnd() {
        // given: 01-04 ~ 03-31 로 연장된 휴직(이전 종료일 01-31), 고른 참조자는 동료 40
        LeaveOfAbsence absence = LeaveOfAbsence.register(member, childcare, JAN_4, LocalDate.of(2027, 1, 31), null,
                hrAdmin, Instant.parse("2026-10-21T01:00:00Z"));
        absence.changeEndDate(LocalDate.of(2027, 3, 31));
        when(mailCc.chosenRecipientsFor(eq(member), eq(Set.of(30L)))).thenReturn(List.of(colleague));

        // when: 연장 안내
        messenger.extended(absence, hrAdmin, LocalDate.of(2027, 1, 31));

        // then: 본인에게 ABSENCE_EXTENDED 알림(종료일 이전 → 이후)
        verify(notificationService).notify(eq(11L), eq(AbsenceMessenger.EXTENDED), eq("휴직 기간이 연장되었습니다."),
                eq("육아휴직 2027-01-04 ~ 2027-03-31 · 종료일 2027-01-31 → 2027-03-31 · 인사관리자 직원30님"), any());
        // then: 참조자에게 기간 변경, 이전 종료일 01-31
        List<LeaveCcMail> cc = ccMails();
        assertThat(cc).hasSize(1);
        assertThat(cc.get(0).text()).contains("휴직 기간이 변경되었습니다").contains("이전 종료일: 2027-01-31")
                .contains("2027-01-04 ~ 2027-03-31");
    }

    // 정적 점검 L14: 휴직 결재 화면은 결재 대기만 보여 줘서, 철회된 건의 알림이 그 화면을 가리키면 눌러도 그 건이 없다.
    // 인사관리자는 휴직 관리(전체)로, 휴직 관리를 볼 수 없는 팀장에게는 그 건을 볼 화면이 없으므로 주소를 붙이지 않는다.
    @Test
    @DisplayName("신청 철회 알림은 인사관리자에게 휴직 관리로 연결하고 팀장에게는 주소를 붙이지 않는다")
    void withdrawnLinksHrToManagePageAndLeadToNothing() {
        // given: 철회된 결재 대기 신청
        LeaveOfAbsence absence = LeaveOfAbsence.request(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), null);

        // when: 결재자였던 개발팀장과 인사관리자에게 철회 알림
        messenger.withdrawn(absence, List.of(devLead, hrAdmin));

        // then: 인사관리자는 휴직 관리, 팀장은 주소 없음(결재 대기만 보이는 휴직 결재로 보내지 않는다)
        verify(notificationService).notify(eq(30L), eq(AbsenceMessenger.WITHDRAWN), any(), any(), eq("/admin/absences"));
        verify(notificationService).notify(eq(10L), eq(AbsenceMessenger.WITHDRAWN), any(), any(), eq((String) null));
    }

    // 같은 L14: 자동 승인으로 확정된 휴직은 캘린더에 시작일·종료일이 보이므로 팀장에게는 캘린더가 그 건을 볼 수 있는 가장 가까운 화면이다.
    @Test
    @DisplayName("자동 승인 안내 알림은 팀장에게 캘린더로, 인사관리자에게 휴직 관리로 연결한다")
    void autoApprovedInfoLinksLeadToCalendarAndHrToManagePage() {
        // given: 자동 승인된 휴직, 고른 참조자 없음
        LeaveOfAbsence absence = LeaveOfAbsence.request(member, childcare, JAN_4, LocalDate.of(2027, 3, 31), null);
        absence.approve(devLead, Instant.parse("2026-10-21T01:00:00Z"), true);
        when(mailCc.chosenRecipientsFor(any(), any())).thenReturn(List.of());

        // when: 결재했을 팀장과 인사관리자에게 자동 승인 안내
        messenger.autoApproved(absence, "담당자 | 직원10 (개발팀)", List.of(devLead, hrAdmin));

        // then: 팀장은 캘린더, 인사관리자는 휴직 관리
        verify(notificationService).notify(eq(10L), eq(AbsenceMessenger.APPROVED_INFO), any(), any(), eq("/calendar"));
        verify(notificationService).notify(eq(30L), eq(AbsenceMessenger.APPROVED_INFO), any(), any(),
                eq("/admin/absences"));
    }

    // --- 도우미 ---

    /** 발행된 일정 공유 메일(숨은 참조)만 */
    private List<LeaveCcMail> ccMails() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture());
        return events.getAllValues().stream().filter(LeaveCcMail.class::isInstance).map(LeaveCcMail.class::cast)
                .toList();
    }

    /** 이메일 e{id}@company.com, 이름 직원{id} */
    private static Employee employee(Long id, Department department, Role role) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role).hireDate(LocalDate.of(2020, 3, 2))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        return employee;
    }
}
