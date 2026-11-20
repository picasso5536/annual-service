package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 캘린더의 휴직 표시(2026-11-20 사용자 요청: 갱신 시작일·종료일 표시처럼 시작일·종료일에 하루짜리 표시, 기간 막대로 긋지 않는다).
 * 규칙: 확정(승인)된 휴직만 누구나 본다. 조회 범위 안에 든 날만 보낸다. 휴직 종류(육아휴직 등)는 본인과 인사관리자에게만
 * 보이고 동료에게는 "이름 - 휴직 시작"으로 나온다. 일정 표에 저장하지 않고 휴직 기록에서 바로 만든다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 휴직 표시")
class CalendarServiceAbsenceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2027, 2, 28);
    private static final LocalDate START = LocalDate.of(2026, 11, 16);
    private static final LocalDate END = LocalDate.of(2027, 2, 15);
    private static final Long MEMBER = 30L;
    private static final Long COLLEAGUE = 31L;
    private static final Long DEV_TEAM = 3L;

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;
    @Mock private LeaveOfAbsenceRepository absences;

    private CalendarService service;

    // 개발팀 직원(30)의 육아휴직(2026-11-16 ~ 2027-02-15), 조회 범위 11월 ~ 다음 해 2월
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, null, null, null,
                absences);
        lenient().when(events.findBetween(any(), any())).thenReturn(List.of());
        lenient().when(holidays.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS,
                false, 0);
        Employee member = employee(MEMBER, "김휴직", Role.EMPLOYEE);
        LeaveOfAbsence absence = LeaveOfAbsence.register(member, childcare, START, END, null,
                employee(10L, "인사", Role.HR_ADMIN), Instant.parse("2026-11-10T00:00:00Z"));
        ReflectionTestUtils.setField(absence, "id", 7L);
        lenient().when(absences.findApprovedBetween(any(), any())).thenReturn(List.of(absence));
    }

    // 갱신 시작일·종료일 표시처럼 날 하나에만 찍혀야 한다(시작~끝 막대가 되면 몇 달 동안 칸을 차지한다). 종일 일정의 끝은 다음 날(배타적)
    @Test
    @DisplayName("확정된 휴직은 시작일과 종료일에 하루짜리 표시 두 개로 나온다")
    void approvedAbsenceIsTwoOneDayMarks() {
        // when: 같은 부서 동료가 11월 ~ 다음 해 2월을 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(FROM, TO, principal(COLLEAGUE, Role.EMPLOYEE));

        // then: 시작일(A7-start)과 종료일(A7-end) 하루씩, 부서·직원 id 가 붙어 부서·개인 탭에서 거를 수 있다
        assertThat(visible).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::start,
                        CalendarDtos.EventResponse::end)
                .containsExactly(tuple("A7-start", START, START.plusDays(1)), tuple("A7-end", END, END.plusDays(1)));
        assertThat(visible).allSatisfy(e -> {
            assertThat(e.source()).isEqualTo(CalendarEventSource.ABSENCE);
            assertThat(e.allDay()).isTrue();
            assertThat(e.editable()).isFalse();
            assertThat(e.departmentId()).isEqualTo(DEV_TEAM);
            assertThat(e.employeeId()).isEqualTo(MEMBER);
        });
    }

    // 범위 밖 날까지 보내면 달력이 다른 달의 표시를 그리게 된다
    @Test
    @DisplayName("조회 범위 밖의 종료일은 보내지 않는다")
    void omitsMarkOutsideRange() {
        // when: 11~12월만 조회한다(종료일 2027-02-15 는 범위 밖)
        List<CalendarDtos.EventResponse> visible = service.getEvents(FROM, LocalDate.of(2026, 12, 31),
                principal(COLLEAGUE, Role.EMPLOYEE));

        // then: 시작일 표시만
        assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("A7-start");
    }

    // 휴직 사유(육아·질병 등)는 민감할 수 있어 동료에게는 종류를 가린다
    @Test
    @DisplayName("동료에게는 휴직 종류를 가리고 이름 - 휴직 시작 · 종료로 보인다")
    void colleagueSeesAbsenceWithoutTypeName() {
        // when: 동료가 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(FROM, TO, principal(COLLEAGUE, Role.EMPLOYEE));

        // then: 종류 없이 이름과 "휴직 시작" · "휴직 종료"만
        assertThat(visible).extracting(CalendarDtos.EventResponse::title)
                .containsExactly("김휴직 - 휴직 시작", "김휴직 - 휴직 종료");
    }

    // 본인과 인사관리자는 어떤 휴직인지 알아야 한다
    @Test
    @DisplayName("본인과 인사관리자에게는 휴직 종류까지 보인다")
    void selfAndHrSeeTypeName() {
        // when: 본인과 인사관리자가 각각 조회한다
        List<CalendarDtos.EventResponse> mine = service.getEvents(FROM, TO, principal(MEMBER, Role.EMPLOYEE));
        List<CalendarDtos.EventResponse> hr = service.getEvents(FROM, TO, principal(11L, Role.HR_ADMIN));

        // then: 둘 다 종류가 괄호로 붙는다
        assertThat(mine).extracting(CalendarDtos.EventResponse::title)
                .containsExactly("김휴직 - 휴직 시작(육아휴직)", "김휴직 - 휴직 종료(육아휴직)");
        assertThat(hr).extracting(CalendarDtos.EventResponse::title)
                .containsExactly("김휴직 - 휴직 시작(육아휴직)", "김휴직 - 휴직 종료(육아휴직)");
    }

    private static Employee employee(Long id, String name, Role role) {
        Department devTeam = new Department("개발팀", null, 0);
        ReflectionTestUtils.setField(devTeam, "id", DEV_TEAM);
        Employee e = Employee.builder().email("user" + id + "@company.com").name(name)
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).department(devTeam)
                .role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private static UserPrincipal principal(Long id, Role role) {
        return UserPrincipal.from(employee(id, "조회자", role));
    }
}
