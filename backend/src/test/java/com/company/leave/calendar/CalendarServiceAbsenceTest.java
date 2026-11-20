package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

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
 * 캘린더의 휴직 막대(2026-11-20 사용자 요청: 기산일처럼 시작~끝 한 덩어리 기간).
 * 규칙: 확정(승인)된 휴직만 시작~끝 종일 막대로 누구나 본다. 휴직 종류(육아휴직 등)는 본인과 인사관리자에게만 보이고
 * 동료에게는 "이름 - 휴직"으로 나온다. 일정 표에 저장하지 않고 휴직 기록에서 바로 만든다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 휴직 막대")
class CalendarServiceAbsenceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);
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

    // 개발팀 직원(30)의 육아휴직이 화면 범위를 넘어 다음 해까지 이어진다
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, null, null, null,
                absences);
        when(events.findBetween(FROM, TO)).thenReturn(List.of());
        when(holidays.findByDateBetweenOrderByDateAsc(FROM, TO)).thenReturn(List.of());
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS,
                false, 0);
        Employee member = employee(MEMBER, "김휴직", Role.EMPLOYEE);
        LeaveOfAbsence absence = LeaveOfAbsence.register(member, childcare, START, END, null,
                employee(10L, "인사", Role.HR_ADMIN), Instant.parse("2026-11-10T00:00:00Z"));
        ReflectionTestUtils.setField(absence, "id", 7L);
        when(absences.findApprovedBetween(FROM, TO)).thenReturn(List.of(absence));
    }

    // 기산일처럼 시작일부터 끝날까지 한 막대여야 한다. 종일 일정의 끝은 다음 날(배타적)로 내려간다
    @Test
    @DisplayName("확정된 휴직은 시작일부터 종료일까지 한 막대로 나온다")
    void approvedAbsenceIsOneBarFromStartToEnd() {
        // when: 같은 부서 동료가 11~12월을 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(FROM, TO, principal(COLLEAGUE, Role.EMPLOYEE));

        // then: 휴직 막대 하나, 끝은 종료일 다음 날, 부서·직원 id 가 붙어 부서·개인 탭에서 거를 수 있다
        assertThat(visible).singleElement().satisfies(e -> {
            assertThat(e.id()).isEqualTo("A7");
            assertThat(e.source()).isEqualTo(CalendarEventSource.ABSENCE);
            assertThat(e.start()).isEqualTo(START);
            assertThat(e.end()).isEqualTo(END.plusDays(1));
            assertThat(e.allDay()).isTrue();
            assertThat(e.editable()).isFalse();
            assertThat(e.departmentId()).isEqualTo(DEV_TEAM);
            assertThat(e.employeeId()).isEqualTo(MEMBER);
        });
    }

    // 휴직 사유(육아·질병 등)는 민감할 수 있어 동료에게는 종류를 가린다
    @Test
    @DisplayName("동료에게는 휴직 종류를 가리고 이름 - 휴직으로 보인다")
    void colleagueSeesAbsenceWithoutTypeName() {
        // when: 동료가 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(FROM, TO, principal(COLLEAGUE, Role.EMPLOYEE));

        // then: 종류 없이 이름과 "휴직"만
        assertThat(visible).extracting(CalendarDtos.EventResponse::title).containsExactly("김휴직 - 휴직");
    }

    // 본인과 인사관리자는 어떤 휴직인지 알아야 한다
    @Test
    @DisplayName("본인과 인사관리자에게는 휴직 종류까지 보인다")
    void selfAndHrSeeTypeName() {
        // when: 본인과 인사관리자가 각각 조회한다
        List<CalendarDtos.EventResponse> mine = service.getEvents(FROM, TO, principal(MEMBER, Role.EMPLOYEE));
        List<CalendarDtos.EventResponse> hr = service.getEvents(FROM, TO, principal(11L, Role.HR_ADMIN));

        // then: 둘 다 종류가 괄호로 붙는다
        assertThat(mine).extracting(CalendarDtos.EventResponse::title).containsExactly("김휴직 - 휴직(육아휴직)");
        assertThat(hr).extracting(CalendarDtos.EventResponse::title).containsExactly("김휴직 - 휴직(육아휴직)");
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
