package com.company.leave.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.dashboard.dto.DashboardDtos;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveBalanceResponse;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 개인 대시보드(DashboardService.personal): 지금 연차 기간 잔액, 본인 결재 대기 건수, 다가오는 휴가 5건, 오늘 팀 부재, 이번 주 팀 일정.
 * 규칙: 잔액은 그 직원의 "지금 쓰고 있는 연차 기간"(입사일 기준이면 달력 연도와 다름)으로 가져온다. 팀 일정은 본인 포함 같은 부서의
 * 이번 주 휴가이고, 동료에게 숨긴 종류는 "휴가"로 보인다.
 * 근거: DashboardService 주석, docs/policy/policy-overview.md 11장(종류 숨기기, 대시보드 팀 일정 포함).
 * 오늘은 고정 시계(TestClock, 2026-10-21 수)로 센다. 서비스에도 같은 시계를 넣어 실행 날짜·자정과 상관없이 결과가 같다.
 * <p>관리자 대시보드·회사 현황은 DashboardServiceAdminTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("개인 대시보드")
class DashboardServicePersonalTest {

    private static final LocalDate TODAY = LocalDate.now(TestClock.CLOCK);
    private static final int YEAR = TODAY.getYear();
    private static final LocalDate WEEK_START = TODAY.with(java.time.temporal.TemporalAdjusters.previousOrSame(
            java.time.DayOfWeek.MONDAY));
    private static final LocalDate WEEK_END = WEEK_START.plusDays(6);

    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private com.company.leave.leave.LeaveRequestService leaveRequestService;
    @Mock private com.company.leave.calendar.repository.HolidayRepository noHolidays;

    private DashboardService service;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final Department devTeam = department(1L, "개발팀");
    private final Department qaTeam = department(2L, "QA팀");

    // 공휴일이 없는 서비스(가짜 공휴일 저장소는 빈 목록, 주말만 뺀다). 기본으로 종류는 모두 보이고, 오늘·이번 주·올해 승인 휴가와 잔액은 비어 있다
    @BeforeEach
    void setUp() {
        service = new DashboardService(employeeRepository, requestRepository, balanceService, noHolidays, leaveRequestService,
                TestClock.CLOCK);
        lenient().when(leaveRequestService.leaveTypeVisibility(any())).thenReturn(r -> true);
        // 지난달 같은 날·지난달 말일 이후 등 정하지 않은 기간은 승인 휴가 없음
        lenient().when(requestRepository.findApprovedBetween(any(), any())).thenReturn(List.of());
        lenient().when(requestRepository.findApprovedBetween(TODAY, TODAY)).thenReturn(List.of());
        lenient().when(requestRepository.findApprovedBetween(WEEK_START, WEEK_END)).thenReturn(List.of());
        lenient().when(requestRepository.findApprovedBetween(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31)))
                .thenReturn(List.of());
        lenient().when(balanceService.balancesAsOf(TODAY, true, true)).thenReturn(List.of());
    }

    // 입사일 기준이면 지금 기간이 달력 연도와 다르다(예: 2025-07-05 ~ 2026-07-04). 그 직원의 지금 기간 연도로 잔액을 가져와야 한다
    @Test
    @DisplayName("개인 대시보드는 그 직원의 지금 연차 기간 잔액을 보여준다")
    void personalDashboardShowsCurrentPeriodBalance() {
        // given: 직원 10의 지금 기간은 2025년 기간이고 그 잔액 응답이 있다
        LeaveBalanceResponse balance = balanceResponse(2025);
        when(balanceService.currentYear(10L)).thenReturn(2025);
        when(balanceService.getResponse(10L, 2025)).thenReturn(balance);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(employee(10L, devTeam)));

        // when: 개인 대시보드를 만든다
        DashboardDtos.PersonalDashboard d = service.personal(10L);

        // then: 그 잔액 응답이 그대로 실린다
        assertThat(d.balance()).isSameAs(balance);
    }

    // 본인이 낸 신청 중 아직 결재되지 않은 건수(남이 결재할 건수가 아니다)
    @Test
    @DisplayName("개인 대시보드의 결재 대기는 본인의 대기 신청 건수다")
    void personalDashboardPendingIsOwnPendingCount() {
        // given: 직원 10의 결재 대기 신청 2건
        Employee me = employee(10L, devTeam);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(me));
        when(requestRepository.findByEmployeeIdAndStatusOrderByStartDateDesc(10L, LeaveRequestStatus.PENDING))
                .thenReturn(List.of(pendingLeave(me, TODAY.plusDays(9)), pendingLeave(me, TODAY.plusDays(3))));

        // when & then: 2건
        assertThat(service.personal(10L).pendingCount()).isEqualTo(2);
    }

    /** 저장소는 시작일 내림차순으로 준다. 끝난 휴가는 빼고, 진행 중인 휴가는 남기며, 가까운 순 5건만 보여 줘야 한다. */
    @Test
    @DisplayName("다가오는 휴가는 끝나지 않은 승인 휴가를 가까운 순으로 5건까지 보여준다")
    void upcomingLeaveShowsUpToFiveUnfinishedApprovedByDate() {
        // given: 시작일 내림차순으로 2~6주 뒤 휴가 5건(먼 것부터), 진행 중 1건, 끝난 휴가 1건
        Employee me = employee(10L, devTeam);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(me));
        List<LeaveRequest> approved = new ArrayList<>();
        for (int i = 6; i >= 2; i--) {
            approved.add(approvedLeave(me, TODAY.plusDays(i * 7L), TODAY.plusDays(i * 7L), "1"));
        }
        approved.add(approvedLeave(me, TODAY.minusDays(1), TODAY.plusDays(1), "3")); // 진행 중
        approved.add(approvedLeave(me, TODAY.minusDays(5), TODAY.minusDays(4), "2")); // 이미 끝남
        // 같은 메서드를 결재 대기(PENDING)로도 부르므로 lenient
        lenient().when(requestRepository.findByEmployeeIdAndStatusOrderByStartDateDesc(10L, LeaveRequestStatus.APPROVED))
                .thenReturn(approved);

        // when: 다가오는 휴가를 만든다
        List<LeaveRequestDtos.Response> upcoming = service.personal(10L).upcoming();

        // then: 진행 중 휴가 + 가까운 4건(6주 뒤는 잘림), 끝난 휴가는 없다
        assertThat(upcoming).extracting(LeaveRequestDtos.Response::startDate).containsExactly(
                TODAY.minusDays(1), TODAY.plusDays(14), TODAY.plusDays(21), TODAY.plusDays(28), TODAY.plusDays(35));
    }

    /** 오전·오후 반차를 따로 낸 사람을 두 명으로 세면 안 된다. 본인도 팀원으로 센다(2026-10-21 사용자 요청), 다른 부서는 뺀다. */
    @Test
    @DisplayName("오늘 팀 부재는 본인을 포함한 같은 부서 사람을 한 번씩만 센다")
    void teamAbsentTodayCountsSameDepartmentIncludingSelfOnce() {
        // given: 동료의 같은 날 반차 두 건, 본인 연차, 다른 부서 직원 연차
        Employee me = employee(10L, devTeam);
        Employee colleague = employee(11L, devTeam);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(me));
        when(requestRepository.findApprovedBetween(WEEK_START, WEEK_END)).thenReturn(List.of(
                approvedLeave(colleague, TODAY, TODAY, "0.5"),
                approvedLeave(colleague, TODAY, TODAY, "0.5"), // 같은 날 반차 두 건
                approvedLeave(me, TODAY, TODAY, "1"), // 본인도 팀원
                approvedLeave(employee(12L, qaTeam), TODAY, TODAY, "1"))); // 다른 부서

        // when & then: 동료 1명 + 본인 = 2명
        assertThat(service.personal(10L).teamOnLeaveToday()).isEqualTo(2);
    }

    // 팀 일정은 이번 주(월~일) 같은 부서 휴가를 시작일 순(같은 날이면 이름 순)으로 보여 준다. 다른 부서 휴가는 빠진다
    @Test
    @DisplayName("팀 일정은 이번 주 본인을 포함한 같은 부서 사람의 승인된 휴가를 시작일 순으로 보여준다")
    void teamScheduleShowsThisWeekApprovedLeaveByStartDate() {
        // given: 이번 주 끝날 나래, 첫날 가람·본인 휴가와 오늘 다른 부서 휴가(섞인 순서)
        Employee me = employee(10L, devTeam);
        Employee garam = employee(11L, devTeam);
        Employee narae = employee(13L, devTeam);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(me));
        LeaveRequest weekEndLeave = approvedLeave(narae, WEEK_END, WEEK_END, "1");
        LeaveRequest weekStartLeave = approvedLeave(garam, WEEK_START, WEEK_START, "1");
        when(requestRepository.findApprovedBetween(WEEK_START, WEEK_END)).thenReturn(List.of(
                weekEndLeave, weekStartLeave, approvedLeave(me, WEEK_START, WEEK_START, "1"), approvedLeave(employee(12L, qaTeam), TODAY, TODAY, "1")));

        // when: 개인 대시보드를 만든다
        DashboardDtos.PersonalDashboard d = service.personal(10L);

        // then: 본인·가람(첫날, 이름 순) → 나래(끝날), 종류 이름은 그대로 보인다
        assertThat(d.teamLeaves()).extracting(DashboardDtos.TeamLeave::employeeId, DashboardDtos.TeamLeave::startDate)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(10L, WEEK_START), // 본인(같은 날이면 이름 순)
                        org.assertj.core.groups.Tuple.tuple(11L, WEEK_START),
                        org.assertj.core.groups.Tuple.tuple(13L, WEEK_END));
        assertThat(d.teamLeaves().get(0).leaveTypeName()).isEqualTo(annual.getName());
    }

    // 캘린더에서 숨긴 종류(병가·경조사 등)가 대시보드 팀 일정에서 새면 숨긴 의미가 없다(정책 11장: 캘린더·날짜 상세·대시보드 모두 같다)
    @Test
    @DisplayName("팀 일정에서 볼 수 없는 동료의 병가 경조사는 휴가로만 보인다")
    void teamScheduleShowsHiddenSickAndCondolenceAsLeave() {
        // given: 이번 주 동료 가람의 휴가, 휴가 서비스는 본인에게 그 종류를 숨기라고 한다
        Employee me = employee(10L, devTeam);
        Employee garam = employee(11L, devTeam);
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(me));
        LeaveRequest garamLeave = approvedLeave(garam, WEEK_START, WEEK_START, "1");
        when(requestRepository.findApprovedBetween(WEEK_START, WEEK_END)).thenReturn(List.of(garamLeave));
        when(leaveRequestService.leaveTypeVisibility(10L)).thenReturn(r -> false);

        // when & then: 종류 이름은 숨김용 이름("휴가")
        assertThat(service.personal(10L).teamLeaves()).extracting(DashboardDtos.TeamLeave::leaveTypeName)
                .containsExactly(LeaveRequestDtos.HIDDEN_TYPE_NAME);
    }

    // 부서가 없으면 "같은 부서"가 없으므로 전 직원 휴가를 팀으로 보면 안 된다. 조회 자체를 하지 않는다
    @Test
    @DisplayName("부서가 없는 직원의 오늘 팀 부재는 0이다")
    void teamAbsentTodayIsZeroWithoutDepartment() {
        // given: 부서 없는 직원 10
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(employee(10L, null)));

        // when & then: 오늘 팀 부재 0, 이번 주 휴가 조회도 하지 않았다
        assertThat(service.personal(10L).teamOnLeaveToday()).isZero();
        verify(requestRepository, never()).findApprovedBetween(WEEK_START, WEEK_END);
    }

    // --- helpers ---

    // ID 를 정해 둔 최상위 부서
    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 이름이 "직원{id}"인 직원(부서 지정)
    private static Employee employee(Long id, Department department) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 승인된 연차 신청(기간·일수 지정)
    private LeaveRequest approvedLeave(Employee e, LocalDate start, LocalDate end, String days) {
        LeaveRequest r = new LeaveRequest(e, annual, start, end, new BigDecimal(days), new BigDecimal(days),
                start.getYear(), "사유");
        r.approve(null, null);
        return r;
    }

    // 결재 대기 중인 하루짜리 연차 신청
    private LeaveRequest pendingLeave(Employee e, LocalDate day) {
        return new LeaveRequest(e, annual, day, day, BigDecimal.ONE, BigDecimal.ONE, day.getYear(), "사유");
    }

    // 이름을 정한 직원(부서 지정)
    private static Employee employee(Long id, Department department, String name) {
        Employee e = employee(id, department);
        ReflectionTestUtils.setField(e, "name", name);
        return e;
    }

    // 7/5 기산일인 그 해 기간의 잔액 응답(부여 15·포상 0·사용 1·남은 14)
    private static LeaveBalanceResponse balanceResponse(int year) {
        return new LeaveBalanceResponse(year, LocalDate.of(year, 7, 5), LocalDate.of(year + 1, 7, 4),
                new BigDecimal("15"), BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("14"), BigDecimal.ZERO);
    }
}
