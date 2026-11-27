package com.company.leave.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.AnnouncementMail;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.mail.AnnouncementMailTemplates.Schedule;
import com.company.leave.notification.AnnouncementMessenger.EventView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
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
 * 금지 기간(블랙아웃)·캘린더 일정 공지를 누구에게 보내는지(AnnouncementMessenger) 검증한다.
 * 규칙: 금지 기간·전체 일정은 재직자 전원, 부서 일정은 그 부서와 하위 부서 재직자(캘린더에서 그 일정을 보는 사람),
 * 범위가 바뀌면 전·후 모두, 개인 일정과 내용이 그대로인 변경은 보내지 않는다. 처리한 본인과 퇴사자는 빼고,
 * 앱 알림은 모두에게, 메일은 주소가 있는 사람에게만 숨은 참조 한 통으로 보낸다. 관리 전용 계정도 직원처럼 받는다.
 * 근거: docs/policy/policy-overview.md 5장(금지 기간 안내)·11장(부서 일정 알림·메일).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("블랙아웃·일정 공지 받는 사람")
class AnnouncementMessengerTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private NotificationService notifications;
    @Mock private ApplicationEventPublisher publisher;

    private AnnouncementMessenger messenger;

    private final Department qaTeam = department(3L, "QA팀");
    private final Department devTeam = department(4L, "개발팀");
    private Employee hrAdmin;
    private Employee qa1;
    private Employee qa2;
    private Employee dev1;

    // 직원 네 명(부서 없는 인사관리자 1, QA팀 11·12(12는 메일 없음), 개발팀 21)과 하위 부서 없는 QA팀·개발팀을 준비한다
    @BeforeEach
    void setUp() {
        messenger = new AnnouncementMessenger(employees, departments, notifications, publisher,
                new AccountMailProperties("no-reply@company.com", "http://localhost"));
        hrAdmin = employee(1L, null, "hr@company.com", Role.HR_ADMIN);
        qa1 = employee(11L, qaTeam, "qa1@company.com", Role.EMPLOYEE);
        qa2 = employee(12L, qaTeam, null, Role.EMPLOYEE); // 이메일 없음: 알림만
        dev1 = employee(21L, devTeam, "dev1@company.com", Role.EMPLOYEE);
        lenient().when(employees.findById(1L)).thenReturn(Optional.of(hrAdmin));
        lenient().when(employees.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(List.of(hrAdmin, qa1, qa2, dev1));
        stubMembers(List.of(qa1, qa2, dev1));
        lenient().when(departments.findById(3L)).thenReturn(Optional.of(qaTeam));
        lenient().when(departments.findById(4L)).thenReturn(Optional.of(devTeam));
        // 하위 부서 없음: 자기 부서만
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(departments.findSubtreeIds(4L)).thenReturn(List.of(4L));
    }

    // 알림 받는 사람은 캘린더에서 그 일정을 보는 사람과 같아야 한다. 하위 부서 직원이 일정은 보는데 알림을 못 받으면 안 된다(정책 11장)
    @Test
    @DisplayName("부서 일정은 하위 부서 직원에게도 알린다")
    void departmentEventNotifiesSubDepartmentMembers() {
        // given: QA팀(3) 아래에 개발팀(4)이 있다고 하면, QA팀 일정은 개발팀 직원도 캘린더에서 본다
        when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));

        // when: 인사관리자가 QA팀 일정을 추가한다
        messenger.event(Change.CREATED, new EventView("QA 회의", DAY, DAY, CalendarEventScope.DEPARTMENT, 3L), null, 1L);

        // then: QA팀 직원과 하위 부서(개발팀) 직원 모두 알림·메일을 받는다
        verify(notifications).notify(eq(11L), anyString(), anyString(), anyString(), anyString());
        verify(notifications).notify(eq(21L), anyString(), anyString(), anyString(), anyString());
        assertThat(sentMail().bcc()).contains("qa1@company.com", "dev1@company.com");
    }

    /** 금지 기간은 모든 직원의 연차 신청에 걸리므로 전원에게 알린다. 저장한 관리자 본인은 이미 알고 있어 뺀다(정책 5장). */
    @Test
    @DisplayName("블랙아웃은 처리한 본인을 뺀 전 직원에게 알리고 메일은 주소 있는 사람만 한 통으로 보낸다")
    void blackoutNotifiesAllButActorAndSendsOneMailToAddresses() {
        // when: 인사관리자(1)가 금지 기간을 추가한다
        messenger.blackout(Change.CREATED, new Schedule("결산 주간", DAY, DAY, null), null, 1L);

        // then: 본인을 뺀 세 명에게 캘린더 링크 알림, 메일은 주소 있는 두 명에게 숨은 참조 한 통, 수신자·처리자 줄과 HTML 제목
        verify(notifications).notify(eq(11L), eq("BLACKOUT_CREATED"), anyString(), anyString(), eq("/calendar"));
        verify(notifications).notify(eq(12L), eq("BLACKOUT_CREATED"), anyString(), anyString(), eq("/calendar"));
        verify(notifications).notify(eq(21L), eq("BLACKOUT_CREATED"), anyString(), anyString(), eq("/calendar"));
        verify(notifications, never()).notify(eq(1L), anyString(), anyString(), anyString(), anyString());
        AnnouncementMail mail = sentMail();
        assertThat(mail.bcc()).containsExactly("qa1@company.com", "dev1@company.com");
        assertThat(mail.text()).contains("수신자: 재직 중인 전 직원").contains("처리자: 직원1 (인사관리자)");
        assertThat(mail.html()).contains(">연차 사용 금지 기간 추가</h1>");
    }

    // 사용자 결정(2026-11-27): 금지 기간을 바꾸면 이름만 바꾸든 기간을 바꾸든 "연차 사용 금지 기간 내용 변경"으로 안내한다.
    // 일정 안내는 같은 "변경" 라벨을 쓰므로 그대로 "… 일정 변경"이어야 한다.
    @Test
    @DisplayName("금지 기간 변경 안내 제목은 연차 사용 금지 기간 내용 변경이고 일정 변경 제목은 그대로다")
    void blackoutUpdateTitleSaysContentChanged() {
        // when: 금지 기간 이름만 바꾸고, 전체 일정도 바꾼다
        messenger.blackout(Change.UPDATED, new Schedule("결산 주간", DAY, DAY, null),
                new Schedule("결산", DAY, DAY, null), 1L);
        AnnouncementMail mail = sentMail();
        messenger.event(Change.UPDATED, event(CalendarEventScope.COMPANY, null),
                new EventView("이전 일정", DAY, DAY, CalendarEventScope.COMPANY, null), 1L);

        // then: 금지 기간 알림·메일 제목·머리말이 "내용 변경", 일정 알림 제목은 "변경"으로 끝난다
        verify(notifications).notify(eq(11L), eq("BLACKOUT_UPDATED"), eq("연차 사용 금지 기간 내용 변경"), anyString(),
                eq("/calendar"));
        assertThat(mail.subject()).contains("연차 사용 금지 기간 내용 변경");
        assertThat(mail.html()).contains(">연차 사용 금지 기간 내용 변경</h1>");
        assertThat(mail.text()).contains("연차 사용 금지 기간의 내용이 변경되었습니다.");
        verify(notifications).notify(eq(11L), eq("CALENDAR_EVENT_UPDATED"),
                endsWith("일정 변경"), anyString(), anyString());
        verify(notifications, never()).notify(eq(11L), eq("CALENDAR_EVENT_UPDATED"),
                contains("내용 변경"), anyString(), anyString());
    }

    // 다른 부서 직원에게 상관없는 일정 알림이 쏟아지면 안 된다. 메일 주소가 없는 직원도 앱 알림은 받아야 한다
    @Test
    @DisplayName("부서 일정은 그 부서 소속에게만 간다")
    void departmentEventGoesOnlyToItsMembers() {
        // when: QA팀 일정을 추가한다(하위 부서 없음)
        messenger.event(Change.CREATED, event(CalendarEventScope.DEPARTMENT, 3L), null, 1L);

        // then: 메일은 QA팀 주소 있는 사람만, 메일 없는 QA팀원도 "QA팀 일정 추가" 알림, 개발팀은 받지 않는다
        assertThat(sentMail().bcc()).containsExactly("qa1@company.com");
        verify(notifications).notify(eq(12L), eq("CALENDAR_EVENT_CREATED"), eq("QA팀 일정 추가"), anyString(), anyString());
        verify(notifications, never()).notify(eq(21L), anyString(), anyString(), anyString(), anyString());
    }

    // 옮기기 전 부서 직원은 일정이 캘린더에서 사라지므로 그 이유를 알아야 한다
    @Test
    @DisplayName("부서 일정을 다른 부서로 옮기면 옮기기 전과 후 부서 모두에게 간다")
    void movedDepartmentEventGoesToBothOldAndNewDepartments() {
        // when: QA팀 일정을 개발팀 일정으로 옮긴다
        messenger.event(Change.UPDATED, event(CalendarEventScope.DEPARTMENT, 4L),
                event(CalendarEventScope.DEPARTMENT, 3L), 1L);

        // then: 두 부서 직원 모두 메일을 받고, 수신자 줄에 두 부서, 새 범위와 변경 전 범위가 보인다
        AnnouncementMail mail = sentMail();
        assertThat(mail.bcc()).containsExactlyInAnyOrder("qa1@company.com", "dev1@company.com");
        assertThat(mail.text()).contains("수신자: 개발팀·QA팀(하위 부서 포함) 소속 직원")
                .contains("범위: 개발팀 일정").contains("변경 전 범위: QA팀 일정");
    }

    // 개인 일정은 본인만 보는 일정이라 다른 사람에게 알릴 것이 없다
    @Test
    @DisplayName("개인 일정은 아무에게도 보내지 않는다")
    void personalEventNotifiesNoOne() {
        // when: 개인 일정 추가를 알린다
        messenger.event(Change.CREATED, event(CalendarEventScope.PERSONAL, null), null, 1L);

        // then: 알림도 메일도 없다
        verifyNoInteractions(notifications, publisher);
    }

    // 저장 버튼만 다시 눌러 내용이 같을 때 전 직원에게 "변경" 공지가 가면 안 된다
    @Test
    @DisplayName("바뀐 내용이 없으면 보내지 않는다")
    void sendsNothingWhenNothingChanged() {
        // when: 변경 전후가 같은 전체 일정·금지 기간 변경을 알린다
        messenger.event(Change.UPDATED, event(CalendarEventScope.COMPANY, null), event(CalendarEventScope.COMPANY, null), 1L);
        messenger.blackout(Change.UPDATED, new Schedule("결산", DAY, DAY, null), new Schedule("결산", DAY, DAY, null), 1L);

        // then: 알림도 메일도 없다
        verifyNoInteractions(notifications, publisher);
    }

    /**
     * 부서 소속 목록에는 퇴사자도 남아 있어 걸러야 한다. 관리 전용 계정(admin)은 휴가를 쓰는 직원처럼 다루므로 공지도 받는다.
     */
    @Test
    @DisplayName("퇴사자는 받지 않고 관리 전용 계정은 받는다")
    void resignedExcludedButAdminAccountIncluded() {
        // given: QA팀 소속 목록에 재직자 1명, 퇴사자 1명, 시스템 관리자 계정 1명
        Employee resigned = employee(31L, qaTeam, "gone@company.com", Role.EMPLOYEE);
        ReflectionTestUtils.setField(resigned, "status", EmployeeStatus.RESIGNED);
        Employee adminAccount = employee(32L, qaTeam, "admin@company.com", Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(adminAccount, "systemAccount", true);
        stubMembers(List.of(qa1, resigned, adminAccount));

        // when: QA팀 일정 삭제를 알린다
        messenger.event(Change.DELETED, event(CalendarEventScope.DEPARTMENT, 3L), null, 1L);

        // then: 메일·알림은 재직자와 관리 계정이 받고 퇴사자는 받지 않는다
        assertThat(sentMail().bcc()).containsExactly("qa1@company.com", "admin@company.com");
        verify(notifications, never()).notify(eq(31L), anyString(), anyString(), anyString(), anyString());
        verify(notifications).notify(eq(32L), anyString(), anyString(), anyString(), anyString());
    }

    // 휴직 결정 7: 휴직 중에는 로그인할 수 없으니 "재직 중인 전 직원" 안내에서 뺀다. 휴직이 끝나면 다시 받는다(오늘 기준).
    @Test
    @DisplayName("오늘 휴직 중인 직원은 블랙아웃 안내의 알림·메일을 받지 않는다")
    void blackoutSkipsEmployeeOnAbsenceToday() {
        // given: 개발팀원(21)은 오늘이 종료일인 확정 휴직 중
        LocalDate today = LocalDate.now(TestClock.CLOCK);
        AnnouncementMessenger withAbsences = new AnnouncementMessenger(employees, departments, notifications,
                publisher, new AccountMailProperties("no-reply@company.com", "http://localhost"),
                AbsenceFixtures.lookup(List.of(
                        AbsenceFixtures.approved(dev1, today.minusDays(3), today)),
                        TestClock.CLOCK));

        // when: 인사관리자(1)가 금지 기간을 추가한다
        withAbsences.blackout(Change.CREATED, new Schedule("결산 주간", DAY, DAY, null), null, 1L);

        // then: 휴직 중인 개발팀원은 알림·메일 모두 없고, 다른 재직자는 그대로 받는다
        verify(notifications, never()).notify(eq(21L), anyString(), anyString(), anyString(), anyString());
        verify(notifications).notify(eq(11L), eq("BLACKOUT_CREATED"), anyString(), anyString(), eq("/calendar"));
        assertThat(sentMail().bcc()).containsExactly("qa1@company.com");
    }

    // 발행한 공지 메일 이벤트를 꺼낸다(한 번 발행됐어야 한다)
    private AnnouncementMail sentMail() {
        ArgumentCaptor<AnnouncementMail> captor = ArgumentCaptor.forClass(AnnouncementMail.class);
        verify(publisher).publishEvent(captor.capture());
        return captor.getValue();
    }

    // 2026-12-28 하루짜리 "워크숍" 일정(범위·부서 지정)
    private static EventView event(CalendarEventScope scope, Long departmentId) {
        return new EventView("워크숍", DAY, DAY, scope, departmentId);
    }

    // ID 를 정해 둔 최상위 부서
    private static Department department(Long id, String name) {
        Department department = new Department(name, null, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 이름이 "직원{id}"인 재직자(부서·메일·역할 지정)
    /** 부서 소속 조회(부서 id 목록 → 그 부서 소속 직원)를 이 직원 목록으로 답한다. */
    private void stubMembers(List<Employee> members) {
        lenient().when(employees.findIdsByDepartmentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return members.stream().filter(e -> e.belongsToAny(ids)).map(Employee::getId).toList();
        });
        lenient().when(employees.findAllById(anyIterable())).thenAnswer(inv -> {
            List<Long> ids = new ArrayList<>();
            ((Iterable<Long>) inv.getArgument(0)).forEach(ids::add);
            return members.stream().filter(e -> ids.contains(e.getId())).toList();
        });
    }

    private static Employee employee(Long id, Department department, String email, Role role) {
        Employee employee = Employee.builder()
                .email(email).passwordHash("h").name("직원" + id)
                .department(department).role(role)
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        return employee;
    }
}
