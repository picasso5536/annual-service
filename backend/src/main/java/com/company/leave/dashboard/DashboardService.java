package com.company.leave.dashboard;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.dashboard.dto.DashboardDtos;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.report.ReportScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DashboardService {

    /** 그래프 기간으로 고를 수 있는 가장 긴 달 수 */
    static final int MAX_RANGE_MONTHS = 24;

    /**
     * 연차를 쓴 것으로 세는 상태: 승인과 취소 요청 중. 취소 요청 중인 휴가는 취소가 확정될 때까지 잔액에서 빠져 있으므로
     * (LeaveCharges) 숫자 카드의 사용(잔액 used)과 같은 기준으로 그래프와 지난달 사용률도 센다(2026-11-23 사용자 결정:
     * 같은 화면에서 카드는 사용 8일, 그래프는 총 6일로 달랐고, 지난달 사용률은 취소 요청 몫을 빼지 못해 0% 대신 6.3%였다).
     * 오늘 휴가·지난달 같은 날 휴가 건수는 그대로 승인만 센다.
     */
    static final java.util.Set<LeaveRequestStatus> CHARGED_STATUSES =
            java.util.EnumSet.of(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository requestRepository;
    private final LeaveBalanceService balanceService;
    private final HolidayRepository holidayRepository;
    /** 팀 일정에서 동료에게 숨긴 종류(병가·경조사 등)를 가릴지 판단({@link LeaveRequestService#leaveTypeVisibility}) */
    private final LeaveRequestService leaveRequestService;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;

    @Autowired
    public DashboardService(EmployeeRepository employeeRepository, LeaveRequestRepository requestRepository,
                            LeaveBalanceService balanceService, HolidayRepository holidayRepository,
                            LeaveRequestService leaveRequestService) {
        this(employeeRepository, requestRepository, balanceService, holidayRepository, leaveRequestService,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    @Transactional(readOnly = true)
    public DashboardDtos.AdminDashboard admin() {
        return admin(ReportScope.ALL);
    }

    /** 그래프 기간은 올해 1월~12월. */
    @Transactional(readOnly = true)
    public DashboardDtos.AdminDashboard admin(ReportScope scope) {
        return admin(scope, null, null);
    }

    /**
     * 리포트 › 회사(팀) 현황. 팀장은 맡은 팀(하위 포함) 사람만 세고 더한다(scope, 2026-10-23 사용자 요청).
     * 인사관리자·시스템 관리자는 {@link ReportScope#ALL} 로 전체.
     * 숫자 카드 네 개는 오늘·지금 연차 기간 기준이고, 그래프(월별·유형별·부서별)만 고른 기간(from~to, 비우면 올해)이다
     * (2026-10-26 사용자 결정: 직원마다 연차 기간이 달라 카드·직원별 표는 달 범위로 자를 수 없다).
     */
    @Transactional(readOnly = true)
    public DashboardDtos.AdminDashboard admin(ReportScope scope, YearMonth from, YearMonth to) {
        LocalDate today = LocalDate.now(clock);
        YearMonth rangeFrom = from != null ? from : YearMonth.of(today.getYear(), 1);
        YearMonth rangeTo = to != null ? to : YearMonth.of(today.getYear(), 12);
        if (rangeTo.isBefore(rangeFrom)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "기간의 끝 달이 시작 달보다 빠릅니다.");
        }
        if (ChronoUnit.MONTHS.between(rangeFrom, rangeTo) + 1 > MAX_RANGE_MONTHS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "기간은 " + MAX_RANGE_MONTHS + "개월까지 고를 수 있습니다.");
        }
        java.util.EnumSet<LeaveRequestStatus> waiting = java.util.EnumSet.of(
                LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED);

        LocalDate lastMonthEnd = YearMonth.from(today).minusMonths(1).atEndOfMonth();

        long totalEmployees;
        long pending;
        List<Employee> people;
        if (scope.all()) {
            // 관리 전용 계정(admin)은 회사 현황에서 뺀다(S11-01): 리포트 엑셀처럼 직원 집계가 아니다
            people = employeeRepository.findAll().stream().filter(e -> !e.isSystemAccount()).toList();
            totalEmployees = people.stream().filter(e -> e.getStatus() == EmployeeStatus.ACTIVE).count();
            pending = requestRepository.countByStatusIn(waiting);
        } else if (scope.employeeIds().isEmpty()) {
            totalEmployees = 0;
            pending = 0;
            people = List.of();
        } else {
            people = employeeRepository.findAllById(scope.employeeIds()).stream().filter(e -> !e.isSystemAccount()).toList();
            totalEmployees = people.stream().filter(e -> e.getStatus() == EmployeeStatus.ACTIVE).count();
            pending = requestRepository.countByStatusInAndEmployeeIdIn(waiting, scope.employeeIds());
        }
        // 지난달 말일 재직: 그날까지 입사했고, 그날 퇴사한 상태가 아니었다(퇴사일이 그 뒤이거나 아직 퇴사 전)
        long employeesLastMonth = people.stream()
                .filter(e -> e.getHireDate() == null || !e.getHireDate().isAfter(lastMonthEnd))
                .filter(e -> e.getResignedDate() == null ? e.getStatus() != EmployeeStatus.RESIGNED
                        : e.getResignedDate().isAfter(lastMonthEnd))
                .count();
        int onLeaveToday = (int) requestRepository.findApprovedBetween(today, today).stream()
                .filter(r -> counted(scope, r.getEmployee())).count();
        LocalDate sameDayLastMonth = today.minusMonths(1);
        int onLeaveSameDayLastMonth = (int) requestRepository.findApprovedBetween(sameDayLastMonth, sameDayLastMonth)
                .stream().filter(r -> counted(scope, r.getEmployee())).count();

        // 직원마다 지금 쓰고 있는 연차 기간(입사일 기준이면 기간이 서로 다르다)
        List<LeaveBalanceService.PeriodBalance> periodBalances = balanceService.balancesAsOf(today, true, false).stream()
                .filter(pb -> scope.includes(pb.employee())).toList();
        List<LeaveBalance> balances = periodBalances.stream()
                .map(LeaveBalanceService.PeriodBalance::balance).toList();
        BigDecimal totalGranted = balances.stream()
                .map(LeaveBalance::getGranted).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalUsed = balances.stream()
                .map(LeaveBalance::getUsed).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCarried = balances.stream()
                .map(LeaveBalance::getCarriedOver).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalAwarded = balances.stream()
                .map(LeaveBalance::getAwarded).reduce(BigDecimal.ZERO, BigDecimal::add);
        // 쓸 수 있던 연차 = 부여 + 포상 + carriedOver(당겨쓴 연차 차감, 0 이하). 새 기간에서 갚은 몫은 그 기간에 쓸 수 없다
        BigDecimal usable = totalGranted.add(totalAwarded).add(totalCarried);
        double usageRate = usable.signum() > 0
                ? totalUsed.divide(usable, 4, RoundingMode.HALF_UP).doubleValue() * 100 : 0;
        BigDecimal usedBefore = totalUsed.subtract(usedAfter(periodBalances, lastMonthEnd)).max(BigDecimal.ZERO);
        double usageRateLastMonth = usable.signum() > 0
                ? usedBefore.divide(usable, 4, RoundingMode.HALF_UP).doubleValue() * 100 : 0;

        LocalDate start = rangeFrom.atDay(1);
        LocalDate end = rangeTo.atEndOfMonth();
        List<DayShare> shares = dayShares(requestRepository.findByStatusInOverlapping(CHARGED_STATUSES, start, end).stream()
                .filter(r -> counted(scope, r.getEmployee())).toList(), start, end, LeaveRequest::getDays);

        return new DashboardDtos.AdminDashboard(totalEmployees, onLeaveToday, pending,
                totalGranted, totalAwarded, totalUsed, totalCarried, rate(usageRate),
                rangeFrom.toString(), rangeTo.toString(),
                monthlyUsage(shares, rangeFrom, rangeTo), departmentUsage(shares), leaveTypeUsage(shares),
                employeesLastMonth, onLeaveSameDayLastMonth, rate(usageRateLastMonth));
    }

    /** 회사 현황에 세는 사람: 보는 범위 안이고 관리 전용 계정(admin)이 아니다(S11-01, 리포트 엑셀과 같다) */
    private static boolean counted(ReportScope scope, Employee employee) {
        return !employee.isSystemAccount() && scope.includes(employee);
    }

    /**
     * 지금 연차 기간의 사용 중 date 다음 날 이후 날짜의 몫(직원마다 그 사람의 기간 안만). 지난달 대비 사용률에 쓴다:
     * 잔액의 사용은 날짜별로 남지 않아, 승인·취소 요청 중인 휴가의 차감 일수를 근무일마다 나눠 뒤쪽 몫을 뺀다(앞으로의 휴가 포함).
     */
    private BigDecimal usedAfter(List<LeaveBalanceService.PeriodBalance> periodBalances, LocalDate date) {
        Map<Long, LeaveBalanceService.PeriodBalance> byEmployee = new HashMap<>();
        LocalDate last = date;
        for (LeaveBalanceService.PeriodBalance pb : periodBalances) {
            byEmployee.put(pb.employee().getId(), pb);
            if (pb.period().end().isAfter(last)) {
                last = pb.period().end();
            }
        }
        if (byEmployee.isEmpty() || !last.isAfter(date)) {
            return BigDecimal.ZERO;
        }
        LocalDate from = date.plusDays(1);
        List<LeaveRequest> after = requestRepository.findByStatusInOverlapping(CHARGED_STATUSES, from, last).stream()
                .filter(r -> byEmployee.containsKey(r.getEmployee().getId())).toList();
        BigDecimal sum = BigDecimal.ZERO;
        for (DayShare s : dayShares(after, from, last, LeaveRequest::getDeductedDays)) {
            var period = byEmployee.get(s.request().getEmployee().getId()).period();
            if (!s.date().isBefore(period.start()) && !s.date().isAfter(period.end())) {
                sum = sum.add(s.days());
            }
        }
        return sum;
    }

    /**
     * 직원별 사용(리포트 › 회사 현황): 재직 중인 직원마다 지금 연차 기간의 부여·당겨쓴 연차 차감·사용·남은 연차와 사용률.
     * 관리자 대시보드의 사용률과 같은 잔액을 쓰므로 합계가 맞는다. 부서 이름 → 이름 순(부서 없으면 맨 뒤).
     */
    @Transactional(readOnly = true)
    public List<DashboardDtos.EmployeeUsage> employeeUsage() {
        return employeeUsage(ReportScope.ALL);
    }

    /** 팀장은 맡은 팀(하위 포함) 사람만(scope). */
    @Transactional(readOnly = true)
    public List<DashboardDtos.EmployeeUsage> employeeUsage(ReportScope scope) {
        return balanceService.balancesAsOf(LocalDate.now(clock), true, false).stream()
                .filter(pb -> scope.includes(pb.employee()))
                .map(pb -> {
                    Employee e = pb.employee();
                    LeaveBalance b = pb.balance();
                    BigDecimal usable = b.usable();
                    double rate = usable.signum() > 0
                            ? b.getUsed().divide(usable, 4, RoundingMode.HALF_UP).doubleValue() * 100 : 0;
                    return new DashboardDtos.EmployeeUsage(e.getId(), e.getName(),
                            e.getTeamNames(),
                            pb.period().start(), pb.period().end(),
                            b.getGranted(), b.getAwarded(), b.getCarriedOver(), b.getUsed(), b.remaining(), rate(rate));
                })
                .sorted(Comparator.comparing(DashboardDtos.EmployeeUsage::departmentName,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(DashboardDtos.EmployeeUsage::name))
                .toList();
    }

    @Transactional
    public DashboardDtos.PersonalDashboard personal(Long employeeId) {
        var balance = balanceService.getResponse(employeeId, balanceService.currentYear(employeeId));
        long pendingCount = requestRepository
                .findByEmployeeIdAndStatusOrderByStartDateDesc(employeeId, LeaveRequestStatus.PENDING)
                .size();

        LocalDate today = LocalDate.now(clock);
        List<LeaveRequestDtos.Response> upcoming = requestRepository
                .findByEmployeeIdAndStatusOrderByStartDateDesc(employeeId, LeaveRequestStatus.APPROVED)
                .stream()
                .filter(r -> !r.getEndDate().isBefore(today))
                .sorted((a, b) -> a.getStartDate().compareTo(b.getStartDate()))
                .limit(5)
                .map(LeaveRequestDtos.Response::from)
                .toList();

        // 같은 부서 사람(본인 포함, 2026-10-21 사용자 요청: 나도 팀원이다)의 이번 주(월~일) 승인된 휴가.
        // 오늘 팀 부재는 그중 오늘 쉬는 사람 수. 여러 팀을 맡은 팀장은 맡은 팀 전부(동시 소속)
        Employee me = employeeRepository.findById(employeeId).orElseThrow();
        List<LeaveRequest> teamThisWeek = List.of();
        List<Long> myTeams = me.getMemberDepartmentIds();
        if (!myTeams.isEmpty()) {
            LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            teamThisWeek = requestRepository.findApprovedBetween(weekStart, weekStart.plusDays(6)).stream()
                    .filter(r -> r.getEmployee().belongsToAny(myTeams))
                    .sorted(Comparator.comparing(LeaveRequest::getStartDate)
                            .thenComparing(r -> r.getEmployee().getName()))
                    .toList();
        }
        int teamOnLeave = (int) teamThisWeek.stream()
                .filter(r -> !r.getStartDate().isAfter(today) && !r.getEndDate().isBefore(today))
                .map(r -> r.getEmployee().getId())
                .distinct()
                .count();
        // 동료에게 숨긴 종류(병가·경조사 등)는 "휴가"로만(팀장이면 맡은 팀원 것은 그대로)
        Predicate<LeaveRequest> typeVisible = teamThisWeek.isEmpty()
                ? r -> true : leaveRequestService.leaveTypeVisibility(employeeId);
        List<DashboardDtos.TeamLeave> teamLeaves = teamThisWeek.stream()
                .map(r -> {
                    boolean visible = typeVisible.test(r);
                    return new DashboardDtos.TeamLeave(r.getEmployee().getId(), r.getEmployee().getName(),
                            visible ? r.getLeaveType().getName() : LeaveRequestDtos.HIDDEN_TYPE_NAME,
                            r.getPortion(), r.getStartDate(), r.getEndDate(),
                            visible ? r.getLeaveType().getColorHex() : null, r.halfSide());
                })
                .toList();

        return new DashboardDtos.PersonalDashboard(balance, pendingCount, upcoming, teamOnLeave, teamLeaves);
    }

    /** 휴가 한 건 중 하루치(쉰 날짜와 그날 몫, 그 휴가). */
    private record DayShare(LocalDate date, BigDecimal days, LeaveRequest request) {

        String department() {
            return request.getEmployee().getDepartment() != null
                    ? request.getEmployee().getDepartment().getName() : "미배정";
        }
    }

    /**
     * 승인된 휴가를 쉰 날짜마다 나눈다. from~to 날짜만 남긴다(작년 12/30~올해 1/2 휴가는 1/2 만 올해 1월).
     * 여러 날 휴가는 주말·공휴일을 뺀 근무일마다 같은 몫(amount ÷ 근무일 수), 하루짜리(반차·시간차 포함)는 그날에 전부.
     * amount 는 그래프면 휴가 일수, 지난달 대비 사용률이면 연차에서 뺀 일수.
     */
    private List<DayShare> dayShares(List<LeaveRequest> approved, LocalDate from, LocalDate to,
                                     Function<LeaveRequest, BigDecimal> amount) {
        if (approved.isEmpty()) {
            return List.of();
        }
        LocalDate min = approved.stream().map(LeaveRequest::getStartDate).min(Comparator.naturalOrder()).orElse(from);
        LocalDate max = approved.stream().map(LeaveRequest::getEndDate).max(Comparator.naturalOrder()).orElse(to);
        Set<LocalDate> holidays = holidayRepository.findByDateBetweenOrderByDateAsc(min, max).stream()
                .map(Holiday::getDate).collect(Collectors.toSet());
        List<DayShare> shares = new ArrayList<>();
        for (LeaveRequest r : approved) {
            BigDecimal total = amount.apply(r) != null ? amount.apply(r) : BigDecimal.ZERO;
            if (r.getStartDate().equals(r.getEndDate())) {
                if (!r.getStartDate().isBefore(from) && !r.getStartDate().isAfter(to)) {
                    shares.add(new DayShare(r.getStartDate(), total, r));
                }
                continue;
            }
            List<LocalDate> workdays = new ArrayList<>();
            for (LocalDate d = r.getStartDate(); !d.isAfter(r.getEndDate()); d = d.plusDays(1)) {
                if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY
                        && !holidays.contains(d)) {
                    workdays.add(d);
                }
            }
            if (workdays.isEmpty()) {
                continue;
            }
            BigDecimal each = total.divide(BigDecimal.valueOf(workdays.size()), 3, RoundingMode.HALF_UP);
            workdays.stream()
                    .filter(d -> !d.isBefore(from) && !d.isAfter(to))
                    .forEach(d -> shares.add(new DayShare(d, each, r)));
        }
        return shares;
    }

    /** 기간의 달마다(빈 달도) 사용 일수와 사용 인원(그 달에 쉰 날이 있는 사람 수) */
    private List<DashboardDtos.MonthlyUsage> monthlyUsage(List<DayShare> shares, YearMonth from, YearMonth to) {
        Map<YearMonth, BigDecimal> days = new TreeMap<>();
        Map<YearMonth, Set<Long>> people = new HashMap<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            days.put(m, BigDecimal.ZERO);
        }
        for (DayShare s : shares) {
            YearMonth m = YearMonth.from(s.date());
            days.merge(m, s.days(), BigDecimal::add);
            people.computeIfAbsent(m, k -> new HashSet<>()).add(s.request().getEmployee().getId());
        }
        List<DashboardDtos.MonthlyUsage> list = new ArrayList<>();
        days.forEach((m, d) -> list.add(new DashboardDtos.MonthlyUsage(m.getYear(), m.getMonthValue(), d,
                people.getOrDefault(m, Set.of()).size())));
        return list;
    }

    /** 휴가 종류마다 쉰 일수, 많은 종류부터 */
    private List<DashboardDtos.LeaveTypeUsage> leaveTypeUsage(List<DayShare> shares) {
        Map<String, BigDecimal> days = new LinkedHashMap<>();
        Map<String, String> colors = new HashMap<>();
        for (DayShare s : shares) {
            String name = s.request().getLeaveType().getName();
            days.merge(name, s.days(), BigDecimal::add);
            colors.putIfAbsent(name, s.request().getLeaveType().getColorHex());
        }
        List<DashboardDtos.LeaveTypeUsage> list = new ArrayList<>();
        days.forEach((name, d) -> list.add(new DashboardDtos.LeaveTypeUsage(name, colors.get(name), d)));
        list.sort((a, b) -> b.days().compareTo(a.days()));
        return list;
    }

    private List<DashboardDtos.DepartmentUsage> departmentUsage(List<DayShare> shares) {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        for (DayShare s : shares) {
            map.merge(s.department(), s.days(), BigDecimal::add);
        }
        List<DashboardDtos.DepartmentUsage> list = new ArrayList<>();
        map.forEach((name, d) -> list.add(new DashboardDtos.DepartmentUsage(name, d)));
        list.sort((a, b) -> b.days().compareTo(a.days()));
        return list;
    }

    private double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /**
     * 사용률(%)은 100에서 멈춘다. 이번 기간에 부여보다 더 쓴(당겨쓴) 몫은 사용률이 아니라 음수 잔여로 보이고,
     * 화면은 그만큼을 빨간색으로 따로 그린다(2026-10-22 사용자 요청).
     */
    private double rate(double v) {
        return round1(Math.min(v, 100));
    }
}
