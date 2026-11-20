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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 캘린더 조회: 누가 어떤 일정을 보고 고칠 수 있는지, 날짜 상세에 무엇이 담기는지.
 * 규칙: 전사 일정은 모두, 부서 일정은 내 부서와 그 상위 부서(팀장은 맡은 부서의 하위도), 개인 일정은 본인과 관리자만 본다.
 * 동료에게 종류를 숨기는 휴가는 "이름 - 휴가"로 바꿔 보낸다. 공휴일·휴가 일정은 수정할 수 없다.
 * 근거: docs/policy/policy-overview.md 11장(캘린더에서 보이는 것), BUG-L12(수정 가능 표시는 지금 맡은 팀장 기준).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 일정 보기 범위")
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

    // 전사·내 부서·다른 부서·내 개인·동료 개인·상위 부서·하위 부서 일정(응답 ID 는 "E" + 번호)
    private final CalendarEvent companyEvent = event(1L, CalendarEventScope.COMPANY, null, null, ME);
    private final CalendarEvent myDeptEvent = event(2L, CalendarEventScope.DEPARTMENT, MY_DEPT, null, COLLEAGUE);
    private final CalendarEvent otherDeptEvent = event(3L, CalendarEventScope.DEPARTMENT, OTHER_DEPT, null, COLLEAGUE);
    private final CalendarEvent myPersonalEvent = event(4L, CalendarEventScope.PERSONAL, null, ME, ME);
    private final CalendarEvent colleaguePersonalEvent = event(5L, CalendarEventScope.PERSONAL, null, COLLEAGUE, COLLEAGUE);
    private final CalendarEvent parentDeptEvent = event(6L, CalendarEventScope.DEPARTMENT, PARENT_DEPT, null, COLLEAGUE);
    private final CalendarEvent childDeptEvent = event(7L, CalendarEventScope.DEPARTMENT, CHILD_DEPT, null, COLLEAGUE);

    // 직원 저장소 없는 서비스와, 내 부서(3)의 상위가 회사(1)인 부서 구조를 준비한다
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, null, null, null, null);
        // 회사(1) 아래 내 부서(3)·다른 부서(5), 내 부서 아래 하위 부서(7)
        Department company = dept(PARENT_DEPT, null);
        Department myDept = dept(MY_DEPT, company);
        lenient().when(departments.findById(MY_DEPT)).thenReturn(java.util.Optional.of(myDept));
    }

    /** 기간 조회(캘린더 화면): 어떤 일정이 보이고, 어떤 일정에 수정 가능 표시가 붙는지. */
    @Nested
    @DisplayName("기간 조회")
    class RangeQuery {

        // 그날 전사·내 부서·다른 부서·내 개인·동료 개인 일정이 있고 공휴일은 없다
        @BeforeEach
        void setUpEvents() {
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(companyEvent, myDeptEvent, otherDeptEvent, myPersonalEvent, colleaguePersonalEvent));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
        }

        // 다른 부서 일정과 동료 개인 일정이 새어 보이면 안 된다
        @Test
        @DisplayName("직원은 전사 일정과 자기 부서 일정과 자기 개인 일정만 본다")
        void employeeSeesCompanyOwnDepartmentAndOwnPersonalEvents() {
            // when: 내 부서(3) 일반 직원이 조회한다
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 전사(E1)·내 부서(E2)·내 개인(E4)만 보인다
            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E1", "E2", "E4");
        }

        /** 상위 부서 일정(예: 회사 전체 행사)은 보여야 하지만 같은 상위 아래 다른 팀이나 하위 부서 일정은 일반 직원에게 안 보인다(정책 11장). */
        @Test
        @DisplayName("상위 부서 일정은 보이고 형제 부서와 하위 부서 일정은 보이지 않는다")
        void seesParentDepartmentEventsButNotSiblingOrChild() {
            // given: 내 부서·형제 부서·상위 부서·하위 부서 일정
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(myDeptEvent, otherDeptEvent, parentDeptEvent, childDeptEvent));

            // when: 내 부서 일반 직원이 조회한다
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 내 부서(E2)와 상위 부서(E6)만 보인다
            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E2", "E6");
        }

        // 팀장은 하위 부서 일정을 등록할 수 있으니, 등록한 일정이 본인 캘린더에서 사라지면 안 된다
        @Test
        @DisplayName("팀장은 맡은 부서의 하위 부서 일정도 본다")
        void leadSeesSubDepartmentEventsOfLedDepartment() {
            // given: 위와 같은 일정, 나는 내 부서(3)를 맡은 팀장이고 하위에 부서 7이 있다
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(myDeptEvent, otherDeptEvent, parentDeptEvent, childDeptEvent));
            when(departments.findByLeadId(ME)).thenReturn(List.of(dept(MY_DEPT, dept(PARENT_DEPT, null))));
            when(departments.findSubtreeIds(MY_DEPT)).thenReturn(List.of(MY_DEPT, CHILD_DEPT));

            // when: 팀장이 조회한다
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));

            // then: 하위 부서(7)에 등록한 일정을 본인이 보고 고칠 수 있어야 한다. 형제 부서(5)는 여전히 안 보임
            assertThat(visible).extracting(CalendarDtos.EventResponse::id).containsExactly("E2", "E6", "E7");
        }

        // 관리자는 부서가 없어도 모든 부서·개인 일정을 관리해야 하므로 전부 본다
        @Test
        @DisplayName("관리자는 모든 부서와 개인 일정을 본다")
        void adminSeesAllDepartmentAndPersonalEvents() {
            // when: 부서 없는 인사관리자가 조회한다
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

            // then: 다섯 일정이 모두 보인다
            assertThat(visible).extracting(CalendarDtos.EventResponse::id)
                    .containsExactly("E1", "E2", "E3", "E4", "E5");
        }

        /** 화면의 수정 버튼 표시도 실제 수정 검사와 같은 기준이어야 한다(BUG-L12). 같은 팀장이 부서를 맡기 전과 후를 비교한다. */
        @Test
        @DisplayName("부서 일정의 수정 가능 표시는 만든 사람이 아니라 지금 맡은 팀장에게 붙는다")
        void departmentEventEditableForCurrentLeadNotCreator() {
            // when: 맡은 부서가 없을 때, 내 부서(3)를 맡은 뒤, 인사관리자로 각각 조회한다
            List<CalendarDtos.EventResponse> notLead = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));
            when(departments.findByLeadId(ME)).thenReturn(List.of(dept(MY_DEPT, null)));
            when(departments.findSubtreeIds(MY_DEPT)).thenReturn(List.of(MY_DEPT));
            List<CalendarDtos.EventResponse> lead = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.TEAM_LEAD));
            List<CalendarDtos.EventResponse> admin = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

            // then: 전사(E1)·개인(E4)은 만든 사람, 부서(E2, 동료가 만듦)는 지금 그 부서를 맡은 팀장. 관리자는 모두 수정 가능
            assertThat(notLead).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::editable)
                    .containsExactly(tuple("E1", true), tuple("E2", false), tuple("E4", true));
            assertThat(lead).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::editable)
                    .containsExactly(tuple("E1", true), tuple("E2", true), tuple("E4", true));
            assertThat(admin).allMatch(CalendarDtos.EventResponse::editable);
        }

        /**
         * 병가·경조사처럼 "동료에게 종류 숨기기"가 켜진 휴가는 제목과 색으로 건강·가족사가 드러난다.
         * 제목뿐 아니라 종류 색도 회색으로 바꿔야 한다(정책 11장). 누구에게 숨길지는 LeaveRequestService 가 정한다.
         */
        @Test
        @DisplayName("볼 수 없는 동료의 병가 일정은 이름 휴가 제목과 중립 색으로 바꿔 보낸다")
        void hiddenSickLeaveEventShownAsNameLeaveWithNeutralColor() {
            // given: 전사 일정과 동료의 병가 일정(빨간색), 휴가 서비스는 이 병가를 "동료 - 휴가"로 숨기라고 알려 준다
            CalendarEvent sickEvent = CalendarEvent.builder().title("동료 - 병가").startDate(DAY).endDate(DAY).allDay(true)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).colorHex("#ef4444")
                    .employeeId(COLLEAGUE).leaveRequestId(900L).build();
            ReflectionTestUtils.setField(sickEvent, "id", 8L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(companyEvent, sickEvent));
            when(leaveRequests.hiddenLeaveTitles(ME, List.of(900L))).thenReturn(java.util.Map.of(900L, "동료 - 휴가"));

            // when: 일반 직원이 조회한다
            List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 병가는 "동료 - 휴가"와 숨김 색으로, 전사 일정은 그대로
            assertThat(visible).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::title,
                            CalendarDtos.EventResponse::colorHex)
                    .containsExactly(tuple("E1", "일정1", companyEvent.getColorHex()), // 다른 일정은 그대로
                            tuple("E8", "동료 - 휴가", com.company.leave.leave.dto.LeaveRequestDtos.HIDDEN_TYPE_COLOR));
        }
    }

    // 부서 탭은 휴가 일정의 직원·부서로 거른다. 이 값이 빠지면 체크한 부서의 휴가가 안 보인다(정책 11장 부서 탭)
    @Test
    @DisplayName("휴가 일정에는 휴가를 낸 직원과 부서가 들어가고 공휴일에는 없다")
    void leaveEventsCarryEmployeeAndDepartmentButHolidaysDoNot() {
        // given: 내 연차 일정(부서 3)과 같은 날 임시공휴일
        CalendarEvent leaveEvent = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST)
                .employeeId(ME).departmentId(MY_DEPT).build();
        ReflectionTestUtils.setField(leaveEvent, "id", 9L);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(leaveEvent));
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(holiday(1L, DAY, "임시공휴일")));

        // when: 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

        // then: 휴가(E9)에는 직원·부서가 있고 공휴일(H1)에는 둘 다 없다
        assertThat(visible).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::employeeId,
                        CalendarDtos.EventResponse::departmentId)
                .containsExactly(tuple("E9", ME, MY_DEPT), tuple("H1", null, null));
    }

    // 휴가 일정은 휴가 신청으로만 바뀐다. 관리자이고 만든 사람이어도 수정 버튼이 보이면 안 된다
    @Test
    @DisplayName("휴가에서 만든 일정은 관리자에게도 수정 불가로 표시된다")
    void leaveEventsAreReadOnlyEvenForAdmin() {
        // given: 인사관리자(10)가 만든 것으로 기록된 휴가 일정
        CalendarEvent leaveEvent = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).createdBy(10L).build();
        ReflectionTestUtils.setField(leaveEvent, "id", 9L);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(leaveEvent));
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());

        // when: 그 인사관리자가 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(10L, null, Role.HR_ADMIN));

        // then: 수정 불가
        assertThat(visible).singleElement().satisfies(e -> assertThat(e.editable()).isFalse());
    }

    /** 공휴일은 일정 표가 아니라 공휴일 표에서 온다. 캘린더가 하루짜리 막대로 그리려면 끝 날짜가 다음 날(끝 제외)이어야 한다. */
    @Test
    @DisplayName("공휴일을 수정 불가 일정으로 함께 내려준다")
    void includesHolidaysAsReadOnlyEvents() {
        // given: 등록 일정은 없고 한글날 공휴일 하나
        Holiday hangulDay = holiday(7L, DAY, "한글날");
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());
        when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(hangulDay));

        // when: 조회한다
        List<CalendarDtos.EventResponse> visible = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

        // then: ID "H7", 공휴일 출처, 수정 불가, 끝은 다음 날
        assertThat(visible).singleElement().satisfies(e -> {
            assertThat(e.id()).isEqualTo("H7");
            assertThat(e.title()).isEqualTo("한글날");
            assertThat(e.source()).isEqualTo(CalendarEventSource.HOLIDAY);
            assertThat(e.editable()).isFalse();
            assertThat(e.end()).isEqualTo(DAY.plusDays(1));
        });
    }

    /** 날짜를 눌렀을 때 보이는 날짜 상세: 그날의 휴가, 볼 수 있는 등록 일정, 공휴일 이름. */
    @Nested
    @DisplayName("날짜 상세")
    class DayDetailQuery {

        // 휴가는 휴가 목록(leaves)으로 따로 담기므로 등록 일정 칸에 또 나오면 두 번 보인다
        @Test
        @DisplayName("휴가에서 만든 일정은 빼고 볼 수 있는 등록 일정만 담는다")
        void excludesLeaveEventsAndIncludesOnlyVisibleRegisteredEvents() {
            // given: 전사 일정, 다른 부서 일정, 휴가 일정이 있다
            CalendarEvent leaveEvent = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).build();
            ReflectionTestUtils.setField(leaveEvent, "id", 9L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(companyEvent, otherDeptEvent, leaveEvent));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());

            // when: 내 부서 직원이 날짜 상세를 연다
            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 등록 일정은 전사(E1)만, 공휴일이 없으니 공휴일 이름도 없다
            assertThat(detail.events()).extracting(CalendarDtos.DayEvent::id).containsExactly("E1");
            assertThat(detail.holidayName()).isNull();
        }

        // 추석 연휴의 대체공휴일처럼 같은 날 공휴일이 겹칠 수 있다. 하나만 보이면 안 된다
        @Test
        @DisplayName("같은 날 공휴일이 여럿이면 이름을 쉼표로 잇는다")
        void joinsMultipleHolidayNamesWithComma() {
            // given: 같은 날 추석과 대체공휴일
            when(events.findBetween(DAY, DAY)).thenReturn(List.of());
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY))
                    .thenReturn(List.of(holiday(1L, DAY, "추석"), holiday(2L, DAY, "대체공휴일")));

            // when: 날짜 상세를 연다
            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: "추석, 대체공휴일"
            assertThat(detail.holidayName()).isEqualTo("추석, 대체공휴일");
        }

        // 누가 어떤 휴가를 보는지(결재 대기·숨긴 종류)는 LeaveRequestService#leavesOnDay 가 정한다. 여기서 다시 거르면 규칙이 두 곳에 생긴다
        @Test
        @DisplayName("휴가 목록은 조회한 사람 기준으로 받은 그대로 담는다")
        void includesLeaveListAsReceivedForViewer() {
            // given: 휴가 서비스가 조회한 사람(ME) 기준 휴가 목록을 돌려준다
            List<LeaveRequestDtos.DayLeave> leaves = List.of(new LeaveRequestDtos.DayLeave(100L, ME, "나", MY_DEPT,
                    "개발팀", "연차", "#4f46e5", null, null, DAY, DAY, null, true));
            when(events.findBetween(DAY, DAY)).thenReturn(List.of());
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
            when(leaveRequests.leavesOnDay(ME, DAY)).thenReturn(leaves);

            // when: 날짜 상세를 연다
            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 날짜와, 받은 휴가 목록 그 객체가 그대로 담긴다
            assertThat(detail.date()).isEqualTo(DAY);
            assertThat(detail.leaves()).isSameAs(leaves);
        }
    }

    /** 등록 일정에 마우스를 올리면 등록한 사람 이름이 보인다(2026-10-21 사용자 요청). 휴가·공휴일에는 등록자가 없다. */
    @Nested
    @DisplayName("등록자 이름")
    class CreatorName {

        private final com.company.leave.employee.repository.EmployeeRepository employees =
                org.mockito.Mockito.mock(com.company.leave.employee.repository.EmployeeRepository.class);

        // 직원 저장소가 있는 서비스로 바꾸고, 직원 목록에는 등록한 동료(김동료)만 있게 한다
        @BeforeEach
        void setUpEmployees() {
            service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees, null, null, null);
            Employee registrant = Employee.builder().email("c@company.com").name("김동료").build();
            ReflectionTestUtils.setField(registrant, "id", COLLEAGUE);
            lenient().when(employees.findAllById(org.mockito.ArgumentMatchers.anyIterable()))
                    .thenReturn(List.of(registrant));
            lenient().when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of());
        }

        // 휴가 일정은 같은 동료가 createdBy 로 남아 있어도 등록자 이름을 붙이지 않는다(휴가는 낸 사람이 제목에 있다)
        @Test
        @DisplayName("등록 일정에는 등록한 사람 이름이 들어가고 휴가 일정과 공휴일에는 없다")
        void registeredEventsCarryCreatorNameButLeaveAndHolidaysDoNot() {
            // given: 동료가 만든 내 부서 일정, 동료가 createdBy 인 휴가 일정, 추석 공휴일
            CalendarEvent leaveEvent = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).createdBy(COLLEAGUE).build();
            ReflectionTestUtils.setField(leaveEvent, "id", 9L);
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(myDeptEvent, leaveEvent));
            when(holidays.findByDateBetweenOrderByDateAsc(DAY, DAY)).thenReturn(List.of(holiday(1L, DAY, "추석")));

            // when: 기간 조회
            List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 등록 일정(E2)에만 "김동료", 휴가(E9)·공휴일(H1)은 비어 있다
            assertThat(result).extracting(CalendarDtos.EventResponse::id, CalendarDtos.EventResponse::createdByName)
                    .containsExactly(tuple("E2", "김동료"), tuple("E9", null), tuple("H1", null));
        }

        // 캘린더와 날짜 상세는 다른 경로(getEvents·getDay)라 둘 다 확인한다
        @Test
        @DisplayName("날짜 상세의 등록 일정에도 등록한 사람 이름이 들어간다")
        void dayDetailRegisteredEventsCarryCreatorName() {
            // given: 동료가 만든 내 부서 일정
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(myDeptEvent));

            // when: 날짜 상세를 연다
            CalendarDtos.DayDetail detail = service.getDay(DAY, employee(ME, MY_DEPT, Role.EMPLOYEE));

            // then: 등록자 "김동료"
            assertThat(detail.events()).extracting(CalendarDtos.DayEvent::createdByName).containsExactly("김동료");
        }

        // 직원 기록을 찾지 못해도 조회 전체가 실패하면 안 된다
        @Test
        @DisplayName("등록한 사람을 찾지 못하면 이름은 비워 둔다")
        void leavesCreatorNameBlankWhenNotFound() {
            // given: 등록자가 직원 목록에 없는 전사 일정
            when(events.findBetween(DAY, DAY)).thenReturn(List.of(companyEvent)); // 등록자 ME 는 직원 목록에 없다

            // when & then: 이름은 null
            assertThat(service.getEvents(DAY, DAY, employee(ME, MY_DEPT, Role.EMPLOYEE)))
                    .extracting(CalendarDtos.EventResponse::createdByName).containsExactly((String) null);
        }
    }

    // 등록 일정 "일정{id}"(범위·부서·개인 일정 주인·만든 사람 지정)
    private static CalendarEvent event(Long id, CalendarEventScope scope, Long departmentId, Long employeeId,
                                       Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("일정" + id).startDate(DAY).endDate(DAY).scope(scope)
                .source(CalendarEventSource.ADMIN_EVENT).departmentId(departmentId).employeeId(employeeId)
                .createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // ID 를 정해 둔 부서(상위 부서 지정)
    private static Department dept(Long id, Department parent) {
        Department d = new Department("부서" + id, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // ID 를 정해 둔 공휴일(응답 ID 는 "H" + 번호)
    private static Holiday holiday(Long id, LocalDate date, String name) {
        Holiday h = new Holiday(date, name);
        ReflectionTestUtils.setField(h, "id", id);
        return h;
    }

    // 주어진 부서·역할의 로그인 사용자(부서 ID 가 null 이면 부서 없음)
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
