package com.company.leave.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.dashboard.dto.DashboardDtos;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.report.ReportScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 관리자 대시보드와 리포트 › 회사 현황(DashboardService.admin·employeeUsage): 재직자 수·오늘 부재·결재 대기,
 * 직원별 지금 연차 기간 합계와 소진율, 월별·부서별 사용, 팀장이 보는 맡은 팀 범위, 그래프 기간·유형별 비중·지난달 대비 값.
 * 규칙: 합계·사용률은 직원마다 "지금 쓰고 있는 연차 기간"(입사일 기준이면 서로 다름) 잔액으로 센다. 월별·부서별 사용은
 * 고른 기간(비우면 올해, 24개월까지) 날짜만, 여러 날 휴가는 근무일마다 나눠 센다. 월별은 사용 인원·유형별 비중도 함께,
 * 숫자 카드는 지난달 대비 값(지난달 말일 재직 인원·지난달 같은 날 휴가·지난달 말 사용률)을 함께 준다(2026-10-26 리포트 시안).
 * 근거: DashboardService 주석, docs/policy/policy-overview.md 3장(당겨쓴 연차 표시).
 * 오늘은 고정 시계(TestClock, 2026-10-21 수)로 센다. 서비스에도 같은 시계를 넣어 실행 날짜·자정과 상관없이 결과가 같다.
 * <p>개인 대시보드는 DashboardServicePersonalTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("관리자 대시보드와 회사 현황")
class DashboardServiceAdminTest {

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
        lenient().when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of());
        lenient().when(requestRepository.findApprovedBetween(TODAY, TODAY)).thenReturn(List.of());
        lenient().when(requestRepository.findApprovedBetween(WEEK_START, WEEK_END)).thenReturn(List.of());
        lenient().when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31)))
                .thenReturn(List.of());
        lenient().when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of());
    }

    // --- 관리자 ---

    // 관리자 화면 맨 위 숫자 세 개: 저장소에서 받은 값이 그대로 실려야 한다
    @Test
    @DisplayName("관리자 대시보드는 재직자 수 오늘 부재 결재 대기를 보여준다")
    void adminDashboardShowsActiveCountAbsentTodayAndPending() {
        // given: 재직자 2명, 오늘 승인 휴가 2건, 결재 대기 3건
        when(employeeRepository.findAll()).thenReturn(List.of(employee(1L, devTeam), employee(2L, qaTeam)));
        when(requestRepository.findApprovedBetween(TODAY, TODAY))
                .thenReturn(List.of(approvedLeave(employee(1L, devTeam), TODAY, TODAY, "1"), approvedLeave(employee(2L, qaTeam), TODAY, TODAY, "1")));
        when(requestRepository.countByStatusIn(any())).thenReturn(3L);

        // when: 관리자 대시보드를 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 2명, 오늘 부재 2, 결재 대기 3
        assertThat(d.totalEmployees()).isEqualTo(2L);
        assertThat(d.onLeaveToday()).isEqualTo(2);
        assertThat(d.pendingApprovals()).isEqualTo(3L);
    }

    // 사용자 테스트(S11-01): 관리 전용 계정(admin)이 회사 현황 직원별 사용 현황에 나왔다. 리포트 엑셀처럼 회사 현황은
    // 직원 집계라 admin 을 세지 않는다(카드와 표의 합계가 맞도록 둘 다). admin 은 다른 화면에서는 직원처럼 휴가를 쓴다.
    @Test
    @DisplayName("회사 현황은 관리 전용 계정을 재직자 수 오늘 부재 사용 현황에서 뺀다")
    void companyStatusExcludesSystemAccount() {
        // given: 재직자 1명과 관리 전용 계정, 둘 다 오늘 승인 휴가
        Employee member = employee(1L, devTeam);
        Employee admin = employee(9L, devTeam);
        ReflectionTestUtils.setField(admin, "systemAccount", true);
        when(employeeRepository.findAll()).thenReturn(List.of(member, admin));
        when(requestRepository.findApprovedBetween(TODAY, TODAY))
                .thenReturn(List.of(approvedLeave(member, TODAY, TODAY, "1"), approvedLeave(admin, TODAY, TODAY, "1")));

        // when: 회사 현황 카드와 직원별 사용 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin();
        service.employeeUsage();

        // then: 재직자 1명, 오늘 부재 1명, 잔액은 관리 전용 계정을 빼고 읽는다
        assertThat(d.totalEmployees()).isEqualTo(1L);
        assertThat(d.onLeaveToday()).isEqualTo(1);
        verify(balanceService, times(2)).balancesAsOf(TODAY, true, false);
        verify(balanceService, never()).balancesAsOf(TODAY, true, true);
    }

    // 취소 요청도 결재함에서 처리해야 하는 일이다. 새 신청만 세면 결재할 일이 숫자보다 많아진다
    @Test
    @DisplayName("결재 대기는 신규 신청과 취소 요청을 함께 센다")
    void pendingCountsNewRequestsAndCancelRequests() {
        // when: 관리자 대시보드를 만든다
        service.admin();

        // then: 결재 대기 수는 PENDING·CANCEL_REQUESTED 두 상태로 셌다
        verify(requestRepository).countByStatusIn(
                java.util.EnumSet.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED));
    }

    /** 입사일 기준이면 직원마다 연차 기간이 다르므로 달력 연도가 아니라 각자의 지금 기간 잔액을 더한다. 소진율은 소수 둘째 자리에서 반올림해 첫째 자리까지 쓴다. */
    @Test
    @DisplayName("부여와 사용은 직원마다 지금 연차 기간의 합계이고 소진율은 소수 첫째 자리까지다")
    void grantedAndUsedSumCurrentPeriodsWithRateToOneDecimal() {
        // given: 두 직원의 지금 기간 잔액(부여 15·사용 5, 부여 16·사용 3)
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(periodBalance("15", "5"), periodBalance("16", "3")));

        // when: 관리자 대시보드를 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 부여 31, 사용 8, 소진율 25.8%
        assertThat(d.totalGranted()).isEqualByComparingTo("31");
        assertThat(d.totalUsed()).isEqualByComparingTo("8");
        assertThat(d.usageRate()).isEqualTo(25.8); // 8 / 31 = 25.806…%
    }

    /**
     * 리포트 › 회사 현황 표: 직원마다 부여·이월(carriedOver)·사용·남은 연차와 사용률. 관리자 대시보드와 같은 잔액을 써야 합계가 맞는다.
     * 부서 없는 직원(관리 계정 등)은 맨 뒤에 두고, 쓸 수 있던 연차가 0이면 0으로 나누지 않고 사용률 0이다.
     * 이월(carriedOver)은 지금 규칙(이월 없음, 2026-10-20)에서 0 이하만 생긴다: 지난 기간에 당겨쓴 연차를 이번 기간에서 갚은 몫.
     */
    @Test
    @DisplayName("직원별 사용은 지금 연차 기간의 부여 이월 사용 남은 연차와 사용률이고 부서 이름 순이다")
    void employeeUsageShowsCurrentPeriodFiguresSortedByDepartment() {
        // given: QA팀 나QA(부여 15·지난 기간 당겨쓴 2일 갚음(이월 −2)·사용 6), 개발팀 가개발(부여 16·사용 4),
        //        부서 없는 다무소속(0·0)을 섞인 순서로 준다
        LeaveBalanceService.PeriodBalance qa = periodBalance(employee(2L, qaTeam, "나QA"), "15", "6");
        qa.balance().setCarriedOver(new BigDecimal("-2"));
        LeaveBalanceService.PeriodBalance dev = periodBalance(employee(1L, devTeam, "가개발"), "16", "4");
        LeaveBalanceService.PeriodBalance none = periodBalance(employee(3L, null, "다무소속"), "0", "0");
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(none, qa, dev));

        // when: 직원별 사용을 만든다
        List<DashboardDtos.EmployeeUsage> rows = service.employeeUsage();

        // then: 부서 이름 글자 순("QA팀" < "개발팀"), 부서 없는 직원은 맨 뒤
        assertThat(rows).extracting(DashboardDtos.EmployeeUsage::name).containsExactly("나QA", "가개발", "다무소속");
        DashboardDtos.EmployeeUsage q = rows.get(0);
        assertThat(q.departmentName()).isEqualTo("QA팀");
        assertThat(q.carriedOver()).isEqualByComparingTo("-2");
        assertThat(q.remaining()).isEqualByComparingTo("7"); // 15 - 2 - 6
        assertThat(q.usageRate()).isEqualTo(46.2); // 6 / (15 - 2) = 46.15…%
        assertThat(rows.get(1).usageRate()).isEqualTo(25.0); // 4 / 16
        assertThat(rows.get(2).usageRate()).isZero(); // 쓸 수 있던 연차가 없음
        assertThat(rows.get(2).departmentName()).isNull();
    }

    // --- 팀장 범위(리포트 › 회사 현황, 2026-10-23 사용자 요청) ---

    // 팀장은 맡은 팀(하위 포함) 사람만 세고 더한다. 숫자 하나라도 전사 값이 섞이면 다른 팀 연차가 드러난다.
    @Test
    @DisplayName("팀장 범위의 회사 현황은 맡은 팀 사람만 세고 더한다")
    void leadScopedSummaryCountsOnlyLedTeamMembers() {
        // given: 범위는 개발팀(1)·직원 1·2. 직원 1·2 는 개발팀(2 는 퇴사), 3 은 QA팀
        Employee dev1 = employee(1L, devTeam);
        Employee dev2 = employee(2L, devTeam);
        dev2.resign(TODAY);
        Employee qa3 = employee(3L, qaTeam);
        ReportScope scope = new ReportScope(java.util.Set.of(1L), java.util.Set.of(1L, 2L));
        when(employeeRepository.findAllById(scope.employeeIds())).thenReturn(List.of(dev1, dev2));
        when(requestRepository.countByStatusInAndEmployeeIdIn(any(), any())).thenReturn(1L);
        when(requestRepository.findApprovedBetween(TODAY, TODAY))
                .thenReturn(List.of(approvedLeave(dev1, TODAY, TODAY, "1"), approvedLeave(qa3, TODAY, TODAY, "1")));
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(
                periodBalance(dev1, "15", "5"), periodBalance(qa3, "16", "3")));
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31)))
                .thenReturn(List.of(approvedLeave(dev1, TODAY, TODAY, "1"), approvedLeave(qa3, TODAY, TODAY, "1")));

        // when: 팀장 범위로 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin(scope);

        // then: 재직 1명(퇴사자 제외), 오늘 휴가 1건, 결재 대기는 범위 직원 것만, 부여·사용은 개발1 것만, 부서별은 개발팀만
        assertThat(d.totalEmployees()).isEqualTo(1L);
        assertThat(d.onLeaveToday()).isEqualTo(1);
        assertThat(d.pendingApprovals()).isEqualTo(1L);
        verify(requestRepository).countByStatusInAndEmployeeIdIn(
                java.util.EnumSet.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED), scope.employeeIds());
        verify(requestRepository, never()).countByStatusIn(any());
        assertThat(d.totalGranted()).isEqualByComparingTo("15");
        assertThat(d.totalUsed()).isEqualByComparingTo("5");
        assertThat(d.departmentUsage()).extracting(DashboardDtos.DepartmentUsage::departmentName)
                .containsExactly("개발팀");
    }

    // 직원별 표도 같은 범위다(화면 표에서 다른 팀 사람이 보이면 안 된다).
    @Test
    @DisplayName("팀장 범위의 직원별 사용은 맡은 팀 사람만이다")
    void leadScopedEmployeeUsageListsOnlyLedTeamMembers() {
        // given: 개발팀 직원 1, QA팀 직원 3. 범위는 직원 1
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(
                periodBalance(employee(1L, devTeam, "가개발"), "15", "5"), periodBalance(employee(3L, qaTeam, "나QA"), "16", "3")));

        // when: 팀장 범위로 직원별 사용을 만든다
        List<DashboardDtos.EmployeeUsage> rows = service.employeeUsage(
                new ReportScope(java.util.Set.of(1L), java.util.Set.of(1L)));

        // then: 가개발 한 명
        assertThat(rows).extracting(DashboardDtos.EmployeeUsage::name).containsExactly("가개발");
    }

    // 일반 포상(2026-10-23)으로 더한 일수도 쓸 수 있던 연차다. 분모에서 빠지면 포상을 쓴 사람의 사용률이 부풀려진다.
    @Test
    @DisplayName("사용률의 분모에는 일반 포상도 들어간다")
    void usageRateDenominatorIncludesAwardLeave() {
        // given: 부여 15·포상 5·사용 10
        LeaveBalanceService.PeriodBalance pb = periodBalance(employee(1L, devTeam, "가개발"), "15", "10");
        pb.balance().addAwarded(new BigDecimal("5"));
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(pb));

        // when: 회사 현황과 직원별 사용
        DashboardDtos.AdminDashboard d = service.admin();
        List<DashboardDtos.EmployeeUsage> rows = service.employeeUsage();

        // then: 포상 합계 5, 사용률 10 / 20 = 50%, 직원별 표도 포상 5·남은 10·50%
        assertThat(d.totalAwarded()).isEqualByComparingTo("5");
        assertThat(d.usageRate()).isEqualTo(50.0);
        assertThat(rows.get(0).awarded()).isEqualByComparingTo("5");
        assertThat(rows.get(0).remaining()).isEqualByComparingTo("10");
        assertThat(rows.get(0).usageRate()).isEqualTo(50.0);
    }

    // 새 회사·연초처럼 부여가 0이면 0으로 나누기 오류가 나면 안 된다
    @Test
    @DisplayName("부여된 연차가 없으면 소진율은 0이다")
    void usageRateIsZeroWithoutGrantedLeave() {
        // given: 부여 0·사용 0인 잔액 하나
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(periodBalance("0", "0")));

        // when: 관리자 대시보드를 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 소진율 0, 부여 합계 0
        assertThat(d.usageRate()).isZero();
        assertThat(d.totalGranted()).isZero();
    }

    // 그래프는 1~12월 막대를 늘 그리므로 휴가 없는 달도 0으로 채워야 한다. 같은 달 휴가는 합친다
    @Test
    @DisplayName("월별 사용은 올해 승인된 휴가를 쉰 날의 달로 모으고 12달을 모두 채운다")
    void monthlyUsageGroupsApprovedLeaveByMonthAndFillsTwelveMonths() {
        // given: 올해 3월 2일+1일, 5월 0.5일 승인 휴가
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(employee(1L, devTeam), LocalDate.of(YEAR, 3, 2), LocalDate.of(YEAR, 3, 3), "2"),
                approvedLeave(employee(2L, qaTeam), LocalDate.of(YEAR, 3, 20), LocalDate.of(YEAR, 3, 20), "1"),
                approvedLeave(employee(3L, null), LocalDate.of(YEAR, 5, 7), LocalDate.of(YEAR, 5, 7), "0.5")));

        // when: 월별 사용을 만든다
        List<DashboardDtos.MonthlyUsage> monthly = service.admin().monthlyUsage();

        // then: 12달 모두 있고, 3월 3일, 5월 0.5일, 1월 0일
        assertThat(monthly).hasSize(12);
        assertThat(monthly).extracting(DashboardDtos.MonthlyUsage::month).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertThat(monthly.get(2).days()).isEqualByComparingTo("3");
        assertThat(monthly.get(4).days()).isEqualByComparingTo("0.5");
        assertThat(monthly.get(0).days()).isZero();
    }

    /** 달(month)만 보고 넣으면 작년 12월 29~31일이 올해 12월 막대에 들어간다. 올해 날짜만, 부서별 합계에도 같은 몫만 들어가야 한다. */
    @Test
    @DisplayName("해를 걸친 휴가는 올해 날짜만 세고 작년 날짜는 올해 12월에 넣지 않는다")
    void leaveSpanningYearsCountsOnlyThisYearDates() {
        // given: 작년 12/29 ~ 올해 1/4 휴가, 일수는 그 사이 평일 수(올해 몫은 1월 평일 수)
        LocalDate start = LocalDate.of(YEAR - 1, 12, 29);
        LocalDate end = LocalDate.of(YEAR, 1, 4);
        int workdays = 0;
        int janWorkdays = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (d.getDayOfWeek().getValue() < 6) {
                workdays++;
                if (d.getYear() == YEAR) {
                    janWorkdays++;
                }
            }
        }
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(employee(1L, devTeam), start, end, String.valueOf(workdays))));

        // when: 관리자 대시보드를 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 올해 12월은 0, 1월과 개발팀 합계는 올해 평일 몫만
        assertThat(d.monthlyUsage().get(11).days()).as("작년 12월 날짜가 올해 12월로 들어가지 않는다").isZero();
        assertThat(d.monthlyUsage().get(0).days()).isEqualByComparingTo(String.valueOf(janWorkdays));
        assertThat(d.departmentUsage().get(0).days()).isEqualByComparingTo(String.valueOf(janWorkdays));
    }

    /**
     * 여러 날 휴가는 근무일마다 같은 몫으로 나눠 그날의 달에 넣는다. 공휴일을 근무일로 세면 쉬지 않은 날에 몫이 가서 달별 합계가 틀어진다.
     * 올해 달력에서 화요일로 끝나는 달을 찾아 쓰며, 그런 달이 1~11월에 없으면 이 테스트는 건너뛴다.
     */
    @Test
    @DisplayName("달을 걸친 휴가는 공휴일을 뺀 근무일마다 그 달에 나눠 넣는다")
    void leaveSpanningMonthsSplitsWorkdaysExcludingHolidays() {
        // given: 마지막 날이 화요일인 달: 월·화는 이번 달, 수(다음 달 1일, 공휴일)·목·금은 다음 달
        LocalDate lastTue = null;
        for (int m = 1; m <= 11 && lastTue == null; m++) {
            LocalDate last = LocalDate.of(YEAR, m, 1).withDayOfMonth(LocalDate.of(YEAR, m, 1).lengthOfMonth());
            if (last.getDayOfWeek() == java.time.DayOfWeek.TUESDAY) {
                lastTue = last;
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(lastTue != null, "올해 화요일로 끝나는 달이 없음");
        LocalDate mon = lastTue.minusDays(1);
        LocalDate wedHoliday = lastTue.plusDays(1);
        com.company.leave.calendar.repository.HolidayRepository holidays =
                org.mockito.Mockito.mock(com.company.leave.calendar.repository.HolidayRepository.class);
        when(holidays.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new com.company.leave.calendar.domain.Holiday(wedHoliday, "임시공휴일")));
        DashboardService withHolidays = new DashboardService(employeeRepository, requestRepository, balanceService, holidays,
                leaveRequestService, TestClock.CLOCK);
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(employee(1L, devTeam), mon, mon.plusDays(4), "4")));

        // when: 공휴일을 아는 서비스로 월별 사용을 만든다
        List<DashboardDtos.MonthlyUsage> monthly = withHolidays.admin().monthlyUsage();

        // then: 근무일 4일(월·화·목·금)에 1일씩, 이번 달 2일·다음 달 2일
        assertThat(monthly.get(mon.getMonthValue() - 1).days()).isEqualByComparingTo("2");
        assertThat(monthly.get(wedHoliday.getMonthValue() - 1).days()).isEqualByComparingTo("2");
    }

    /**
     * 분모는 쓸 수 있던 연차(부여 + 일반 포상 + carriedOver)다(포상은 usageRateDenominatorIncludesAwardLeave 가 본다). 지금 규칙(이월 없음, 2026-10-20)에서 carriedOver 는 지난 기간에 당겨쓴
     * 연차를 갚은 몫(0 이하)이라, 갚은 만큼은 이번 기간에 쓸 수 없다. 부여만 분모로 쓰면 사용률이 실제보다 낮게 보인다.
     * 근거: docs/policy/policy-overview.md 3장(당겨쓴 연차), 개발 문서 10장.
     */
    @Test
    @DisplayName("사용률의 분모는 당겨쓴 연차를 갚고 남은 쓸 수 있던 연차다")
    void usageRateDenominatorIsUsableLeaveAfterRepayingBorrowed() {
        // given: 부여 15·지난 기간 당겨쓴 3일 갚음(이월 −3)·사용 6
        LeaveBalanceService.PeriodBalance b = periodBalance("15", "6");
        b.balance().setCarriedOver(new BigDecimal("-3"));
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(b));

        // when: 관리자 대시보드를 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 이월 합계 −3, 사용률 6/12 = 50%(부여만 분모면 40%)
        assertThat(d.totalCarriedOver()).isEqualByComparingTo("-3");
        assertThat(d.usageRate()).isEqualTo(50.0); // 6 / (15 - 3)
    }

    /**
     * 마이너스 허용으로 이번 기간에 부여보다 더 쓰면(당겨쓰기) 사용률은 100%에서 멈추고, 더 쓴 몫은 음수 잔여로 보인다
     * (2026-10-22 사용자 결정: 100% 초과 대신 화면에서 당겨쓴 만큼을 빨간색으로). 근거: docs/policy/policy-overview.md 3장(당겨쓴 연차 표시).
     */
    @Test
    @DisplayName("이번 기간에 당겨쓰면 사용률은 100퍼센트에서 멈추고 남은 연차는 음수다")
    void borrowingCapsUsageRateAt100WithNegativeRemaining() {
        // given: 부여 15·사용 17(2일 당겨씀)인 직원 한 명
        when(balanceService.balancesAsOf(TODAY, true, false))
                .thenReturn(List.of(periodBalance(employee(5L, devTeam, "라당김"), "15", "17")));

        // when: 관리자 대시보드와 직원별 사용을 만든다
        DashboardDtos.AdminDashboard d = service.admin();
        List<DashboardDtos.EmployeeUsage> rows = service.employeeUsage();

        // then: 17/15 = 113.3% 가 아니라 100%, 직원별 표의 남은 연차 −2(화면이 빨간색으로 그리는 몫)
        assertThat(d.usageRate()).isEqualTo(100.0);
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.usageRate()).isEqualTo(100.0);
            assertThat(r.remaining()).isEqualByComparingTo("-2");
        });
    }

    // 부서 없는 직원 휴가가 빠지면 부서별 합계가 월별 합계와 맞지 않는다. "미배정"으로 따로 모은다
    @Test
    @DisplayName("부서별 사용은 많이 쓴 부서부터이고 부서가 없으면 미배정으로 모은다")
    void departmentUsageSortsByUsageAndGroupsUnassigned() {
        // given: 무소속 0.5일, QA팀 1일, 개발팀 2일+1일
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(employee(3L, null), LocalDate.of(YEAR, 5, 7), LocalDate.of(YEAR, 5, 7), "0.5"),
                approvedLeave(employee(2L, qaTeam), LocalDate.of(YEAR, 3, 20), LocalDate.of(YEAR, 3, 20), "1"),
                approvedLeave(employee(1L, devTeam), LocalDate.of(YEAR, 3, 2), LocalDate.of(YEAR, 3, 3), "2"),
                approvedLeave(employee(4L, devTeam), LocalDate.of(YEAR, 4, 1), LocalDate.of(YEAR, 4, 1), "1")));

        // when: 부서별 사용을 만든다
        List<DashboardDtos.DepartmentUsage> byDept = service.admin().departmentUsage();

        // then: 개발팀(3일) → QA팀 → 미배정 순
        assertThat(byDept).extracting(DashboardDtos.DepartmentUsage::departmentName)
                .containsExactly("개발팀", "QA팀", "미배정");
        assertThat(byDept.get(0).days()).isEqualByComparingTo("3");
    }

    // --- 그래프 기간·유형별·지난달 대비(2026-10-26) ---

    // 기간을 고르면 그 달들만, 해를 걸쳐도 빈 달까지 순서대로 채워야 그래프 막대가 비지 않는다.
    @Test
    @DisplayName("그래프 기간을 고르면 해를 걸친 달들을 빈 달까지 채운다")
    void chartRangeAcrossYearsFillsEmptyMonths() {
        // given: 2025-11 ~ 2026-02, 2025-12-15 에 하루 휴가
        when(charged(LocalDate.of(2025, 11, 1), LocalDate.of(2026, 2, 28)))
                .thenReturn(List.of(approvedLeave(employee(1L, devTeam), LocalDate.of(2025, 12, 15), LocalDate.of(2025, 12, 15), "1")));

        // when: 그 기간으로 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin(ReportScope.ALL, YearMonth.of(2025, 11), YearMonth.of(2026, 2));

        // then: 네 달(연도 포함), 2025년 12월만 1일·1명, 기간도 돌려준다
        assertThat(d.monthlyUsage()).extracting(DashboardDtos.MonthlyUsage::year, DashboardDtos.MonthlyUsage::month)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2025, 11), org.assertj.core.groups.Tuple.tuple(2025, 12),
                        org.assertj.core.groups.Tuple.tuple(2026, 1), org.assertj.core.groups.Tuple.tuple(2026, 2));
        assertThat(d.monthlyUsage().get(1).days()).isEqualByComparingTo("1");
        assertThat(d.monthlyUsage().get(1).people()).isEqualTo(1L);
        assertThat(d.monthlyUsage().get(0).days()).isZero();
        assertThat(d.rangeFrom()).isEqualTo("2025-11");
        assertThat(d.rangeTo()).isEqualTo("2026-02");
    }

    // 사용 인원은 사람 수다. 한 사람이 그 달에 여러 번 쉬어도 한 명이다(일수와 다른 선).
    @Test
    @DisplayName("사용 인원은 그 달에 쉰 사람을 한 번씩 센다")
    void monthlyHeadcountCountsEachPersonOnce() {
        // given: 2026년 3월에 직원 1이 두 번, 직원 2가 한 번 쉼
        Employee dev1 = employee(1L, devTeam);
        when(charged(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31)))
                .thenReturn(List.of(approvedLeave(dev1, LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 2), "1"),
                        approvedLeave(dev1, LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 9), "1"),
                        approvedLeave(employee(2L, qaTeam), LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 10), "0.5")));

        // when: 2026년 3월 한 달로 만든다
        DashboardDtos.MonthlyUsage march = service.admin(ReportScope.ALL, YearMonth.of(2026, 3), YearMonth.of(2026, 3))
                .monthlyUsage().get(0);

        // then: 2.5일, 2명
        assertThat(march.days()).isEqualByComparingTo("2.5");
        assertThat(march.people()).isEqualTo(2L);
    }

    // 휴가 유형별 비중(도넛)은 종류마다 일수를 모으고, 종류 색을 그대로 써야 캘린더와 색이 같다.
    @Test
    @DisplayName("휴가 유형별 비중은 종류마다 일수를 많은 종류부터 모은다")
    void leaveTypeShareSumsDaysPerTypeInDescendingOrder() {
        // given: 2026년 3월 연차 2일, 병가 1일
        LeaveType sick = new LeaveType("SICK", "병가", new BigDecimal("1.0"), true, false, false, "#22c55e", 2);
        Employee dev1 = employee(1L, devTeam);
        LeaveRequest sickRequest = new LeaveRequest(dev1, sick, LocalDate.of(2026, 3, 4), LocalDate.of(2026, 3, 4),
                BigDecimal.ONE, BigDecimal.ZERO, 2026, "사유");
        sickRequest.approve(null, null);
        when(charged(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31)))
                .thenReturn(List.of(sickRequest, approvedLeave(dev1, LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 3), "2")));

        // when: 2026년 3월로 만든다
        List<DashboardDtos.LeaveTypeUsage> types = service.admin(ReportScope.ALL, YearMonth.of(2026, 3),
                YearMonth.of(2026, 3)).leaveTypeUsage();

        // then: 연차 2일(#000) → 병가 1일(#22c55e)
        assertThat(types).extracting(DashboardDtos.LeaveTypeUsage::name).containsExactly("연차", "병가");
        assertThat(types.get(0).days()).isEqualByComparingTo("2");
        assertThat(types).extracting(DashboardDtos.LeaveTypeUsage::colorHex).containsExactly("#000", "#22c55e");
    }

    // 기간은 주소로 받으므로 거꾸로 된 기간이나 너무 긴 기간(수십 년을 하루씩 나눔)을 막는다.
    @Test
    @DisplayName("끝 달이 시작 달보다 빠르거나 24개월을 넘는 기간은 거절한다")
    void rejectsRangeEndingBeforeStartOrOver24Months() {
        // when & then: 거꾸로 된 기간은 400
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.admin(ReportScope.ALL, YearMonth.of(2026, 5), YearMonth.of(2026, 4)))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessageContaining("끝 달");
        // when & then: 25개월은 400, 24개월은 된다
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.admin(ReportScope.ALL, YearMonth.of(2024, 1), YearMonth.of(2026, 1)))
                .hasMessageContaining("24개월");
        assertThat(service.admin(ReportScope.ALL, YearMonth.of(2024, 1), YearMonth.of(2025, 12)).monthlyUsage())
                .hasSize(24);
    }

    // 지난달 대비 재직 인원: 지난달 말일에 입사해 있었고 퇴사 전인 사람. 이번 달 입사·퇴사가 차이로 보여야 한다.
    @Test
    @DisplayName("지난달 재직 인원은 지난달 말일에 입사했고 퇴사하지 않은 사람이다")
    void lastMonthHeadcountIsHiredAndNotResignedByMonthEnd() {
        // given: 오래 다닌 사람, 이번 달 입사, 이번 달 퇴사, 지난달 말일 퇴사
        LocalDate lastMonthEnd = YearMonth.from(TODAY).minusMonths(1).atEndOfMonth();
        Employee veteran = hiredOn(1L, lastMonthEnd.minusYears(1));
        Employee hiredThisMonth = hiredOn(2L, lastMonthEnd.plusDays(1));
        Employee resignedThisMonth = hiredOn(3L, lastMonthEnd.minusYears(1));
        resignedThisMonth.resign(lastMonthEnd.plusDays(1));
        Employee resignedLastMonth = hiredOn(4L, lastMonthEnd.minusYears(1));
        resignedLastMonth.resign(lastMonthEnd);
        when(employeeRepository.findAll()).thenReturn(List.of(veteran, hiredThisMonth, resignedThisMonth, resignedLastMonth));

        // when: 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 오래 다닌 사람과 이번 달 퇴사자 2명
        assertThat(d.employeesLastMonth()).isEqualTo(2L);
    }

    // 지난달 대비 오늘 휴가는 지난달 같은 날의 승인 휴가 건수와 비교한다.
    @Test
    @DisplayName("지난달 같은 날의 승인 휴가 건수를 센다")
    void countsApprovedLeaveOnSameDayLastMonth() {
        // given: 지난달 같은 날 승인 휴가 1건
        LocalDate sameDay = TODAY.minusMonths(1);
        when(requestRepository.findApprovedBetween(sameDay, sameDay))
                .thenReturn(List.of(approvedLeave(employee(1L, devTeam), sameDay, sameDay, "1")));

        // when & then: 1건
        assertThat(service.admin().onLeaveSameDayLastMonth()).isEqualTo(1);
    }

    // 잔액의 사용은 날짜별로 남지 않으므로, 지난달 말일 뒤 날짜의 차감 몫을 빼서 "지난달 말 사용률"을 만든다.
    @Test
    @DisplayName("지난달 사용률은 지난달 말일 뒤 날짜에 뺀 연차를 뺀 사용률이다")
    void lastMonthUsageRateExcludesLeaveAfterLastMonthEnd() {
        // given: 올해 기간 부여 20·사용 5, 그중 오늘 하루(지난달 말일 뒤)가 1일
        Employee dev1 = employee(1L, devTeam);
        LocalDate lastMonthEnd = YearMonth.from(TODAY).minusMonths(1).atEndOfMonth();
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(periodBalance(dev1, "20", "5")));
        when(charged(lastMonthEnd.plusDays(1), LocalDate.of(YEAR, 12, 31)))
                .thenReturn(List.of(approvedLeave(dev1, TODAY, TODAY, "1")));

        // when: 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 지금 25%, 지난달 20%
        assertThat(d.usageRate()).isEqualTo(25.0);
        assertThat(d.usageRateLastMonth()).isEqualTo(20.0);
    }

    // 취소 요청 중인 휴가는 취소가 확정될 때까지 잔액에서 빠져 있어 카드의 사용에 들어간다. 그래프가 승인만 세어 같은 화면에서
    // 카드는 8일, 그래프는 6일로 달랐다(2026-11-23 사용자 결정). 조회 상태가 승인·취소 요청 중 둘이어야 한다
    @Test
    @DisplayName("그래프와 지난달 사용률은 승인과 취소 요청 중인 휴가를 함께 센다")
    void graphsAndLastMonthRateCountApprovedAndCancelRequestedLeave() {
        // given: 올해 기간 부여 20·사용 4, 3월 2일 승인 휴가와 3월 4일 취소 요청 중 휴가가 하나씩
        Employee dev1 = employee(1L, devTeam);
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(periodBalance(dev1, "20", "2")));
        when(charged(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(dev1, LocalDate.of(YEAR, 3, 2), LocalDate.of(YEAR, 3, 2), "1"),
                cancelRequestedLeave(dev1, LocalDate.of(YEAR, 3, 4), LocalDate.of(YEAR, 3, 4), "1")));

        // when: 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 3월 막대와 유형별 비중이 카드의 사용(2일)과 같고, 조회는 승인·취소 요청 중 상태로 했다
        assertThat(d.monthlyUsage().get(2).days()).isEqualByComparingTo("2");
        assertThat(d.leaveTypeUsage()).singleElement().satisfies(t -> assertThat(t.days()).isEqualByComparingTo("2"));
        assertThat(DashboardService.CHARGED_STATUSES)
                .containsExactlyInAnyOrder(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
        verify(requestRepository).findByStatusInOverlapping(DashboardService.CHARGED_STATUSES,
                LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31));
    }

    // 지난달 사용률은 지금 사용에서 지난달 말일 뒤의 몫을 빼서 만든다. 뒤쪽 몫에서 취소 요청 중 휴가를 빠뜨리면
    // 지난달까지 쓴 휴가가 없는데도 지난달 사용률이 0%가 아니었다(testenv: 0% 대신 6.3%, 2026-11-23)
    @Test
    @DisplayName("지난달 말일 뒤의 취소 요청 중 휴가만 있으면 지난달 사용률은 0이다")
    void lastMonthRateIsZeroWhenOnlyCancelRequestedLeaveFollowsLastMonthEnd() {
        // given: 올해 기간 부여 20·사용 2, 사용 2일 모두 오늘 이후(승인 1일, 취소 요청 중 1일)
        Employee dev1 = employee(1L, devTeam);
        LocalDate lastMonthEnd = YearMonth.from(TODAY).minusMonths(1).atEndOfMonth();
        when(balanceService.balancesAsOf(TODAY, true, false)).thenReturn(List.of(periodBalance(dev1, "20", "2")));
        when(charged(lastMonthEnd.plusDays(1), LocalDate.of(YEAR, 12, 31))).thenReturn(List.of(
                approvedLeave(dev1, TODAY, TODAY, "1"),
                cancelRequestedLeave(dev1, TODAY.plusDays(1), TODAY.plusDays(1), "1")));

        // when: 회사 현황을 만든다
        DashboardDtos.AdminDashboard d = service.admin();

        // then: 지금 10%, 지난달 0%(취소 요청 중 1일도 지난달 몫에서 빠진다)
        assertThat(d.usageRate()).isEqualTo(10.0);
        assertThat(d.usageRateLastMonth()).isZero();
    }

    // --- helpers ---

    // 그래프·지난달 사용률이 읽는 조회(승인 + 취소 요청 중)
    private List<LeaveRequest> charged(LocalDate start, LocalDate end) {
        return requestRepository.findByStatusInOverlapping(DashboardService.CHARGED_STATUSES, start, end);
    }

    // 승인된 뒤 취소를 요청한 연차 신청(기간·일수 지정)
    private LeaveRequest cancelRequestedLeave(Employee e, LocalDate start, LocalDate end, String days) {
        LeaveRequest r = approvedLeave(e, start, end, days);
        r.requestCancel("일정 변경");
        return r;
    }

    // 입사일을 정한 개발팀 직원
    private Employee hiredOn(Long id, LocalDate hireDate) {
        Employee e = employee(id, devTeam);
        ReflectionTestUtils.setField(e, "hireDate", hireDate);
        return e;
    }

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

    // 부서 없는 직원 1의 올해 기간 잔액(부여·사용 지정)
    private static LeaveBalanceService.PeriodBalance periodBalance(String granted, String used) {
        return periodBalance(employee(1L, null), granted, used);
    }

    // 주어진 직원의 올해(1/1~12/31) 기간 잔액(부여·사용 지정)
    private static LeaveBalanceService.PeriodBalance periodBalance(Employee employee, String granted, String used) {
        LeaveBalance b = new LeaveBalance(employee.getId(), YEAR);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        return new LeaveBalanceService.PeriodBalance(employee,
                new LeavePeriodCalculator.Period(YEAR, LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31)), b);
    }

    // 이름을 정한 직원(부서 지정)
    private static Employee employee(Long id, Department department, String name) {
        Employee e = employee(id, department);
        ReflectionTestUtils.setField(e, "name", name);
        return e;
    }
}
