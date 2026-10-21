package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/** 캘린더 조회: 누가 어떤 일정을 보고 고칠 수 있는지, 날짜 상세에 무엇이 담기는지. */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 일정 보기 범위")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CalendarServiceVisibilityTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 14);
    private static final Long ME = 30L;
    private static final Long COLLEAGUE = 31L;
    private static final Long MY_DEPT = 3L;
    private static final Long OTHER_DEPT = 5L;
    /** 내 부서(3)의 상위 부서. 다른 부서(5)는 이 상위 아래의 형제 부서 */
    private static final Long PARENT_DEPT = 1L;
    private static final Long CHILD_DEPT = 7L;

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;

    private CalendarService service;

    // 전사·내 부서·다른 부서·내 개인·동료 개인 일정
    private final CalendarEvent 전사 = event(1L, CalendarEventScope.COMPANY, null, null, ME);
    private final CalendarEvent 내부서 = event(2L, CalendarEventScope.DEPARTMENT, MY_DEPT, null, COLLEAGUE);
    private final CalendarEvent 다른부서 = event(3L, CalendarEventScope.DEPARTMENT, OTHER_DEPT, null, COLLEAGUE);
    private final CalendarEvent 내개인 = event(4L, CalendarEventScope.PERSONAL, null, ME, ME);
    private final CalendarEvent 동료개인 = event(5L, CalendarEventScope.PERSONAL, null, COLLEAGUE, COLLEAGUE);
    private final CalendarEvent 상위부서 = event(6L, CalendarEventScope.DEPARTMENT, PARENT_DEPT, null, COLLEAGUE);
    private final CalendarEvent 하위부서 = event(7L, CalendarEventScope.DEPARTMENT, CHILD_DEPT, null, COLLEAGUE);

    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements);
        // 회사(1) 아래 내 부서(3)·다른 부서(5), 내 부서 아래 하위 부서(7)
        Department 회사 = dept(PARENT_DEPT, null);
        Department 내 = dept(MY_DEPT, 회사);
        lenient().when(departments.findById(MY_DEPT)).thenReturn(java.util.Optional.of(내));
    }

    @Nested
    @DisplayName("기간 조회")
    class 기간_조회 {

        @BeforeEach
        void 일정이_있다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(전사, 내부서, 다른부서, 내개인, 동료개인));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
        }

        @Test
        void 직원은_전사_일정과_자기_부서_일정과_자기_개인_일정만_본다() {
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E1", "E2", "E4");
        }

        @Test
        void 상위_부서_일정은_보이고_형제_부서와_하위_부서_일정은_보이지_않는다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(내부서, 다른부서, 상위부서, 하위부서));

            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E2", "E6");
        }

        @Test
        void 팀장은_맡은_부서의_하위_부서_일정도_본다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(내부서, 다른부서, 상위부서, 하위부서));
            when(departments.findByLeadId(ME)).thenReturn(List.of(dept(MY_DEPT, dept(PARENT_DEPT, null))));
            when(departments.findSubtreeIds(MY_DEPT)).thenReturn(List.of(MY_DEPT, CHILD_DEPT));

            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));

            // 하위 부서(7)에 등록한 일정을 본인이 보고 고칠 수 있어야 한다. 형제 부서(5)는 여전히 안 보임
            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E2", "E6", "E7");
        }

        @Test
        void 관리자는_모든_부서와_개인_일정을_본다() {
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

            assertThat(visible).extracting(CalendarDtos.EventResponse::id)
                    .containsExactly("E1", "E2", "E3", "E4", "E5");
        }

        @Test
        void 부서_일정의_수정_가능_표시는_만든_사람이_아니라_지금_맡은_팀장에게_붙는다() {
            List<CalendarDtos.EventResponse> notLead = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));
            when(departments.findByLeadId(ME)).thenReturn(List.of(dept(MY_DEPT, null)));
            when(departments.findSubtreeIds(MY_DEPT)).thenReturn(List.of(MY_DEPT));
            List<CalendarDtos.EventResponse> lead = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));
            List<CalendarDtos.EventResponse> admin = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

            // 전사(E1)·개인(E4)은 만든 사람, 부서(E2, 동료가 만듦)는 지금 그 부서를 맡은 팀장
            assertThat(notLead).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::editable)
                    .containsExactly(tuple("E1", true), tuple("E2", false), tuple("E4", true));
            assertThat(lead).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::editable)
                    .containsExactly(tuple("E1", true), tuple("E2", true), tuple("E4", true));
            assertThat(admin).allMatch(CalendarDtos.EventResponse::editable);
        }

        @Test
        void 볼_수_없는_동료의_병가_일정은_이름_휴가_제목과_중립_색으로_바꿔_보낸다() {
            CalendarEvent 병가 = CalendarEvent.builder().title("동료 - 병가").startDate(DAY).endDate(DAY).allDay(true)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).colorHex("#ef4444")
                    .employeeId(COLLEAGUE).leaveRequestId(900L).build();
            ReflectionTestUtils.setField(병가, "id", 8L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(전사, 병가));
            when(leaveRequests.hiddenLeaveTitles(ME, List.of(900L))).thenReturn(java.util.Map.of(900L, "동료 - 휴가"));

            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(visible).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::title,
                            CalendarDtos.EventResponse::colorHex)
                    .containsExactly(tuple("E1", "일정1", 전사.getColorHex()), // 다른 일정은 그대로
                            tuple("E8", "동료 - 휴가", com.company.leave.leave.dto.LeaveRequestDtos.HIDDEN_TYPE_COLOR));
        }
    }

    @Test
    void 휴가_일정에는_휴가를_낸_직원과_부서가_들어가고_공휴일에는_없다() {
        CalendarEvent 휴가 = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST)
                .employeeId(ME).departmentId(MY_DEPT).build();
        ReflectionTestUtils.setField(휴가, "id", 9L);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(휴가));
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(holiday(1L, DAY, "임시공휴일")));

        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

        assertThat(visible).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::employeeId,
                        CalendarDtos.EventResponse::departmentId)
                .containsExactly(tuple("E9", ME, MY_DEPT), tuple("H1", null, null));
    }

    @Test
    void 휴가에서_만든_일정은_관리자에게도_수정_불가로_표시된다() {
        CalendarEvent 휴가 = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).createdBy(10L).build();
        ReflectionTestUtils.setField(휴가, "id", 9L);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(휴가));
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());

        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

        assertThat(visible).singleElement().satisfies(e -> assertThat(e.editable()).isFalse());
    }

    @Test
    void 공휴일을_수정_불가_일정으로_함께_내려준다() {
        Holiday 한글날 = holiday(7L, DAY, "한글날");
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(한글날));

        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

        assertThat(visible).singleElement().satisfies(e -> {
            assertThat(e.id()).isEqualTo("H7");
            assertThat(e.title()).isEqualTo("한글날");
            assertThat(e.source()).isEqualTo(CalendarEventSource.HOLIDAY);
            assertThat(e.editable()).isFalse();
            assertThat(e.end()).isEqualTo(DAY.plusDays(1));
        });
    }

    @Nested
    @DisplayName("날짜 상세")
    class 날짜_상세 {

        @Test
        void 휴가에서_만든_일정은_빼고_볼_수_있는_등록_일정만_담는다() {
            CalendarEvent 휴가 = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).build();
            ReflectionTestUtils.setField(휴가, "id", 9L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(전사, 다른부서, 휴가));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());

            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(detail.events()).extracting(CalendarDtos.DayEvent::id).containsExactly("E1");
            assertThat(detail.holidayName()).isNull();
        }

        @Test
        void 같은_날_공휴일이_여럿이면_이름을_쉼표로_잇는다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of());
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY))
                    .thenReturn(List.of(holiday(1L, DAY, "추석"), holiday(2L, DAY, "대체공휴일")));

            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(detail.holidayName()).isEqualTo("추석, 대체공휴일");
        }

        @Test
        void 휴가_목록은_조회한_사람_기준으로_받은_그대로_담는다() {
            List<LeaveRequestDtos.DayLeave> leaves = List.of(new LeaveRequestDtos.DayLeave(100L, ME, "나", MY_DEPT,
                    "개발팀", "연차", "#4f46e5", null, null, DAY, DAY, null, true));
            when(events.findBetween(DAY, DAY)).thenReturn(List.of());
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
            when(leaveRequests.leavesOnDay(ME, DAY)).thenReturn(leaves);

            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(detail.date()).isEqualTo(DAY);
            assertThat(detail.leaves()).isSameAs(leaves);
        }
    }

    @Nested
    @DisplayName("등록자 이름")
    class 등록자_이름 {

        private final com.company.leave.employee.repository.EmployeeRepository employees =
                org.mockito.Mockito.mock(com.company.leave.employee.repository.EmployeeRepository.class);

        @BeforeEach
        void 직원_목록() {
            service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees);
            Employee 등록한_동료 = Employee.builder().email("c@company.com").name("김동료").build();
            ReflectionTestUtils.setField(등록한_동료, "id", COLLEAGUE);
            lenient().when(employees.findAllById(org.mockito.ArgumentMatchers.anyIterable()))
                    .thenReturn(List.of(등록한_동료));
            lenient().when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
        }

        @Test
        void 등록_일정에는_등록한_사람_이름이_들어가고_휴가_일정과_공휴일에는_없다() {
            CalendarEvent 휴가 = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).createdBy(COLLEAGUE).build();
            ReflectionTestUtils.setField(휴가, "id", 9L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(내부서, 휴가));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(holiday(1L, DAY, "추석")));

            List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(result).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::createdByName)
                    .containsExactly(tuple("E2", "김동료"), tuple("E9", null), tuple("H1", null));
        }

        @Test
        void 날짜_상세의_등록_일정에도_등록한_사람_이름이_들어간다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(내부서));

            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            assertThat(detail.events()).extracting(CalendarDtos.DayEvent::createdByName).containsExactly("김동료");
        }

        @Test
        void 등록한_사람을_찾지_못하면_이름은_비워_둔다() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(전사)); // 등록자 ME 는 직원 목록에 없다

            assertThat(service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE)))
                    .extracting(CalendarDtos.EventResponse::createdByName).containsExactly((String) null);
        }
    }

    private static CalendarEvent event(Long id, CalendarEventScope scope, Long departmentId, Long employeeId,
                                       Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("일정" + id).startDate(DAY).endDate(DAY).scope(scope)
                .source(CalendarEventSource.ADMIN_EVENT).departmentId(departmentId).employeeId(employeeId)
                .createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private static Department dept(Long id, Department parent) {
        Department d = new Department("부서" + id, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Holiday holiday(Long id, LocalDate date, String name) {
        Holiday h = new Holiday(date, name);
        ReflectionTestUtils.setField(h, "id", id);
        return h;
    }

    private static UserPrincipal employee(Long id, Long departmentId, Role role) {
        Department department = null;
        if (departmentId != null) {
            department = new Department("부서" + departmentId, null, 0);
            ReflectionTestUtils.setField(department, "id", departmentId);
        }
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).department(department)
                .role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return UserPrincipal.from(e);
    }
}
