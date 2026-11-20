package com.company.leave.leave.accrual;

import com.company.leave.leave.domain.LeaveType;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 연차 사용 기간(회차) 계산기 (순수 계산 로직).
 *
 * <p>연차 잔액({@code leave_balances.year})과 휴가의 적용 연도({@code leave_requests.applied_year})는
 * "그 해에 시작한 연차 기간"을 가리킨다.
 * <ul>
 *   <li>입사일 기준: 입사 기념일 ~ 다음 기념일 전날. 2월 29일 입사자는 평년에 2월 28일이 기념일</li>
 *   <li>회계연도 기준: 회계연도 시작일 ~ 다음 시작일 전날</li>
 * </ul>
 * 입사일이 없으면(데이터 누락) 달력 연도로 본다.
 */
@Component
public class LeavePeriodCalculator {

    private final LeaveAccrualCalculator accrualCalculator;
    private final WorkdayCalculator workdayCalculator;
    private final ServiceAwardLookup awards;
    /** "비율 차감" 확정 휴직과 공휴일(휴직 결정 8). 없으면 {@link AbsenceAccrualSource#NONE} */
    private final AbsenceAccrualSource absences;
    private final AbsenceAccrualReduction reduction;
    /** "오늘"을 정하는 시계. 기본은 한국 시각, 날짜 경계 테스트는 고정 시계를 넣는다 */
    private final Clock clock;

    /** 포상 없이 계산만(테스트 등). */
    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator) {
        this(accrualCalculator, workdayCalculator, ServiceAwardLookup.NONE);
    }

    /** 휴직 없이 계산(테스트 등). */
    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards) {
        this(accrualCalculator, workdayCalculator, awards, AbsenceAccrualSource.NONE);
    }

    @Autowired
    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards, AbsenceAccrualSource absences) {
        this(accrualCalculator, workdayCalculator, awards, absences, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards, Clock clock) {
        this(accrualCalculator, workdayCalculator, awards, AbsenceAccrualSource.NONE, clock);
    }

    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards, AbsenceAccrualSource absences, Clock clock) {
        this.accrualCalculator = accrualCalculator;
        this.workdayCalculator = workdayCalculator;
        this.awards = awards;
        this.absences = absences;
        this.reduction = new AbsenceAccrualReduction(workdayCalculator);
        this.clock = clock;
    }

    /** 이 계산기 시계로 본 오늘. */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /** 연차 기간 [start, end] (양 끝 포함). */
    public record Period(int year, LocalDate start, LocalDate end) {
    }

    /** year 에 시작하는 연차 기간의 첫날. */
    public LocalDate startOf(LocalDate hireDate, int year, LeavePolicy policy) {
        if (policy.getGrantBasis() == GrantBasis.FISCAL_YEAR) {
            LocalDate first = LocalDate.of(year, policy.getFiscalStartMonth(), 1);
            return first.withDayOfMonth(Math.min(policy.getFiscalStartDay(), first.lengthOfMonth()));
        }
        if (hireDate == null) {
            return LocalDate.of(year, 1, 1);
        }
        return LeaveAccrualCalculator.anniversary(hireDate, year);
    }

    public Period period(LocalDate hireDate, int year, LeavePolicy policy) {
        return new Period(year, startOf(hireDate, year, policy), startOf(hireDate, year + 1, policy).minusDays(1));
    }

    /** date 가 속한 연차 기간의 연도. 입사 전 날짜는 첫 기간(입사 연도)으로 본다. */
    public int yearOf(LocalDate hireDate, LocalDate date, LeavePolicy policy) {
        if (policy.getGrantBasis() == GrantBasis.HIRE_DATE && hireDate != null && date.isBefore(hireDate)) {
            return hireDate.getYear();
        }
        int year = date.getYear();
        return date.isBefore(startOf(hireDate, year, policy)) ? year - 1 : year;
    }

    /** 오늘이 속한 연차 기간의 연도. */
    public int currentYear(LocalDate hireDate, LeavePolicy policy) {
        return yearOf(hireDate, today(), policy);
    }

    /** 입사일이 속한 첫 연차 기간의 연도. 입사일을 모르면 지금 기간. 이보다 앞선 기간은 없다. */
    public int firstYear(LocalDate hireDate, LeavePolicy policy) {
        return hireDate != null ? yearOf(hireDate, hireDate, policy) : currentYear(null, policy);
    }

    /**
     * year 기간에 부여할(또는 부여될 것으로 예상하는) 연차 일수. 이월분은 넣지 않는다.
     * 입사 첫 기간(1년 미만)은 오늘까지 쌓인 월차, 그 뒤 기간은 기간 시작일 기준 근속 연차.
     * 기간 시작일에 근속 N년이 되었고 N년 포상 규칙이 있으면 그 기간에 한 번 포상 일수를 더한다.
     */
    public BigDecimal entitlement(LocalDate hireDate, int year, LeavePolicy policy) {
        return entitlement(hireDate, year, policy, List.of());
    }

    /**
     * 이 직원의 year 기간 부여 일수: {@link #entitlement(LocalDate, int, LeavePolicy)} 에 휴직 차감(결정 8)을 더한 값.
     * 매일 부여({@code LeaveGrantService})와 다음 기간 예상 잔여({@code LeaveRequestService})가 쓴다.
     * "비율 차감" 확정 휴직이 없으면 휴직 없는 계산과 같다.
     */
    public BigDecimal entitlement(Long employeeId, LocalDate hireDate, int year, LeavePolicy policy) {
        if (employeeId == null || hireDate == null) {
            return entitlement(hireDate, year, policy);
        }
        List<AbsenceSpan> spans = absences.reducingSpans(employeeId);
        if (spans.isEmpty()) {
            return entitlement(hireDate, year, policy);
        }
        return entitlement(hireDate, year, policy, spans, annualLeaveDaysWithin(employeeId, spans));
    }

    /**
     * spans 가 걸친 날(가장 이른 시작일 ~ 가장 늦은 종료일) 중 이 직원이 연차를 차감하는 휴가를 쓴 날(2026-11-19 점검 L).
     * 휴직 근로일에서 뺀다. 부여와 미리보기가 같이 쓴다. spans 가 비면 조회하지 않는다.
     */
    public Set<LocalDate> annualLeaveDaysWithin(Long employeeId, List<AbsenceSpan> spans) {
        if (employeeId == null || spans.isEmpty()) {
            return Set.of();
        }
        LocalDate from = spans.stream().map(AbsenceSpan::start).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = spans.stream().map(AbsenceSpan::end).max(Comparator.naturalOrder()).orElseThrow();
        return absences.annualLeaveDays(employeeId, from, to);
    }

    /**
     * 주어진 "비율 차감" 휴직 기간(spans)을 반영한 year 기간 부여 일수. 부여와 미리보기가 같이 쓰는 한 경로다.
     * <ul>
     *   <li>입사일 기준 첫 기간(1년 미만 월차): 휴직 근로일이 하루라도 낀 달은 월차가 없다. 상한(월차 최대)은 그대로.</li>
     *   <li>그 밖의 기간: 바로 앞 기간의 소정근로일(회계연도 도중 입사면 입사일부터) 중 휴직 근로일 비율만큼 줄인다.
     *       정책 상한을 먼저 적용한 연차에 비율을 곱하고({@link AbsenceAccrualReduction#reduce}), 장기근속 포상은 줄이지 않는다.</li>
     * </ul>
     */
    public BigDecimal entitlement(LocalDate hireDate, int year, LeavePolicy policy, List<AbsenceSpan> spans) {
        return entitlement(hireDate, year, policy, spans, Set.of());
    }

    /**
     * {@link #entitlement(LocalDate, int, LeavePolicy, List)} 에서 annualLeaveDays(연차를 차감하는 휴가를 쓴 날,
     * {@link #annualLeaveDaysWithin})를 휴직 근로일로 세지 않는 계산(2026-11-19 점검 L). 부여와 미리보기가 같이 쓰는 한 경로다.
     */
    public BigDecimal entitlement(LocalDate hireDate, int year, LeavePolicy policy, List<AbsenceSpan> spans,
                                  Set<LocalDate> annualLeaveDays) {
        if (hireDate == null) {
            return BigDecimal.ZERO;
        }
        LocalDate reference = referenceDate(hireDate, year, policy);
        BigDecimal base = accrualCalculator.annualEntitlement(hireDate, reference, policy);
        if (!spans.isEmpty()) {
            base = isMonthlyPeriod(hireDate, year, policy)
                    ? monthlyWithAbsences(hireDate, LeaveAccrualCalculator.monthsCompleted(hireDate, reference),
                            policy, spans, annualLeaveDays, base)
                    : reducedByPreviousPeriod(hireDate, year, policy, spans, annualLeaveDays, base);
        }
        return base.add(serviceAward(hireDate, year, policy));
    }

    /** 입사일 기준 첫 기간인지(1년 미만 월차를 쌓는 기간, {@link #referenceDate} 와 같은 판단). */
    private static boolean isMonthlyPeriod(LocalDate hireDate, int year, LeavePolicy policy) {
        return policy.getGrantBasis() == GrantBasis.HIRE_DATE && year == hireDate.getYear();
    }

    /** 휴직 근로일이 낀 달을 뺀 월차(months 개월까지). 그런 달이 없으면 base 그대로. */
    private BigDecimal monthlyWithAbsences(LocalDate hireDate, int months, LeavePolicy policy,
                                           List<AbsenceSpan> spans, Set<LocalDate> annualLeaveDays, BigDecimal base) {
        if (!policy.isMonthlyAccrualEnabled() || months <= 0) {
            return base;
        }
        return monthlyTotal(hireDate, months, policy, firstYearAbsenceWorkdays(hireDate, spans, annualLeaveDays), base);
    }

    /** months 개월까지 생긴 월차(휴직 근로일이 낀 달 제외, 상한 반영). 빠진 달이 없으면 base 그대로 */
    private static BigDecimal monthlyTotal(LocalDate hireDate, int months, LeavePolicy policy,
                                           Set<LocalDate> absentWorkdays, BigDecimal base) {
        int earned = AbsenceAccrualReduction.earnedMonths(hireDate, months, absentWorkdays);
        if (earned == months) {
            return base;
        }
        return BigDecimal.valueOf(Math.min(policy.getMonthlyAccrualMax(), earned));
    }

    /** 입사일 기준 첫 기간(입사일 ~ 첫 기념일 전날)의 휴직 근로일 */
    private Set<LocalDate> firstYearAbsenceWorkdays(LocalDate hireDate, List<AbsenceSpan> spans,
                                                    Set<LocalDate> annualLeaveDays) {
        LocalDate from = hireDate;
        LocalDate to = LeaveAccrualCalculator.anniversary(hireDate, hireDate.getYear() + 1).minusDays(1);
        if (!AbsenceAccrualReduction.anyOverlap(spans, from, to)) {
            return Set.of();
        }
        return reduction.absenceWorkdays(spans, from, to, absences.holidays(from, to), annualLeaveDays);
    }

    /** 바로 앞 기간의 휴직 근로일 비율만큼 줄인 연차. 앞 기간이 없거나 그 기간에 휴직 근로일이 없으면 base 그대로. */
    private BigDecimal reducedByPreviousPeriod(LocalDate hireDate, int year, LeavePolicy policy,
                                               List<AbsenceSpan> spans, Set<LocalDate> annualLeaveDays,
                                               BigDecimal base) {
        if (year - 1 < firstYear(hireDate, policy)) {
            return base;
        }
        Period previous = period(hireDate, year - 1, policy);
        // 회계연도 도중 입사한 첫 기간은 입사일부터 센다
        LocalDate from = previous.start().isBefore(hireDate) ? hireDate : previous.start();
        LocalDate to = previous.end();
        if (from.isAfter(to) || !AbsenceAccrualReduction.anyOverlap(spans, from, to)) {
            return base;
        }
        Set<LocalDate> holidays = absences.holidays(from, to);
        int scheduled = workdayCalculator.countWorkdays(from, to, holidays);
        int absent = reduction.absenceWorkdays(spans, from, to, holidays, annualLeaveDays).size();
        return AbsenceAccrualReduction.reduce(base, scheduled, absent);
    }

    /**
     * 휴직 기간이 [from, to] 일 때 다시 계산해야 하는 부여의 기간(연도, 오름차순): 그 날들이 속한 기간마다 다음 기간(기산일
     * 부여), 입사일 기준 첫 기간이면 그 기간(월차)도.
     */
    public SortedSet<Integer> affectedGrantYears(LocalDate hireDate, LocalDate from, LocalDate to, LeavePolicy policy) {
        SortedSet<Integer> years = new TreeSet<>();
        if (hireDate == null) {
            return years;
        }
        for (int y = yearOf(hireDate, from, policy); y <= yearOf(hireDate, to, policy); y++) {
            if (isMonthlyPeriod(hireDate, y, policy)) {
                years.add(y);
            }
            years.add(y + 1);
        }
        return years;
    }

    /**
     * 휴직 미리보기(결정 8, 2026-11-19 사용자 요청): 휴직 기간이 before 에서 after 로 바뀌면 [from, to] 의 날 때문에 달라지는
     * 지급(언제, 몇 일). 부여와 같은 {@link #entitlement(LocalDate, int, LeavePolicy, List)} 계산이라 실제 부여와 같다.
     * <ul>
     *   <li>월차: 입사일 기준 첫 기간이면 [from, to] 와 겹치는 달마다 그 달 몫(앞 달까지 합과의 차이, 상한 반영)</li>
     *   <li>연차: [from, to] 가 걸친 기간마다 다음 기산일의 부여 일수(장기근속 포상 포함)</li>
     * </ul>
     * 달라지지 않는 지급은 넣지 않는다. 지급일 순.
     */
    public List<AccrualChange> accrualChanges(LocalDate hireDate, LeavePolicy policy, List<AbsenceSpan> before,
                                              List<AbsenceSpan> after, LocalDate from, LocalDate to) {
        return accrualChanges(hireDate, policy, before, after, from, to, Set.of());
    }

    /**
     * annualLeaveDays(연차를 차감하는 휴가를 쓴 날, {@link #annualLeaveDaysWithin})를 휴직 근로일로 세지 않는 미리보기
     * (2026-11-19 점검 L). 부여({@link #entitlement(Long, LocalDate, int, LeavePolicy)})와 같은 날을 빼야 숫자가 같다.
     */
    public List<AccrualChange> accrualChanges(LocalDate hireDate, LeavePolicy policy, List<AbsenceSpan> before,
                                              List<AbsenceSpan> after, LocalDate from, LocalDate to,
                                              Set<LocalDate> annualLeaveDays) {
        List<AccrualChange> changes = new ArrayList<>();
        if (hireDate == null) {
            return changes;
        }
        LeavePeriodCalculator calc = memoized();
        for (int y = yearOf(hireDate, from, policy); y <= yearOf(hireDate, to, policy); y++) {
            if (isMonthlyPeriod(hireDate, y, policy) && policy.isMonthlyAccrualEnabled()) {
                calc.addMonthlyChanges(changes, hireDate, y, policy, before, after, from, to, annualLeaveDays);
            }
            int next = y + 1;
            BigDecimal was = calc.entitlement(hireDate, next, policy, before, annualLeaveDays);
            BigDecimal will = calc.entitlement(hireDate, next, policy, after, annualLeaveDays);
            if (was.compareTo(will) != 0) {
                changes.add(new AccrualChange(startOf(hireDate, next, policy), AccrualChange.Kind.ANNUAL, next,
                        was, will));
            }
        }
        changes.sort(Comparator.comparing(AccrualChange::date));
        return changes;
    }

    /**
     * 미리보기 한 번 동안 같은 조회를 다시 하지 않는 계산기(2026-11-20 점검 L1). 휴직 한 건이 길면(한 건 10년까지, 2026-11-20
     * 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안) 미리보기가 기간을 열 번 넘게 도는데, 기간마다 바뀌기 전·뒤 부여를 따로 계산하면 같은 장기근속 포상(근속 연수)과 같은 앞 기간 공휴일을
     * 두 번씩 읽는다. 같은 인자의 조회는 한 번만 하고 결과는 그대로 쓴다(계산 결과는 같다). 이 미리보기 호출 안에서만 쓰고
     * 버리므로 정책·공휴일이 바뀐 것을 놓치지 않는다.
     */
    private LeavePeriodCalculator memoized() {
        Map<Integer, BigDecimal> bonus = new HashMap<>();
        Map<List<LocalDate>, Set<LocalDate>> holidays = new HashMap<>();
        ServiceAwardLookup cachedAwards = years -> bonus.computeIfAbsent(years, awards::bonusDays);
        AbsenceAccrualSource cachedAbsences = new AbsenceAccrualSource() {
            @Override
            public List<AbsenceSpan> reducingSpans(Long employeeId) {
                return absences.reducingSpans(employeeId);
            }

            @Override
            public Set<LocalDate> holidays(LocalDate from, LocalDate to) {
                return holidays.computeIfAbsent(List.of(from, to), k -> absences.holidays(from, to));
            }

            @Override
            public Set<LocalDate> annualLeaveDays(Long employeeId, LocalDate from, LocalDate to) {
                return absences.annualLeaveDays(employeeId, from, to);
            }
        };
        return new LeavePeriodCalculator(accrualCalculator, workdayCalculator, cachedAwards, cachedAbsences, clock);
    }

    /** 첫 기간의 달마다(월차가 생기는 달) [from, to] 와 겹치면 그 달 몫을 견준다 */
    private void addMonthlyChanges(List<AccrualChange> changes, LocalDate hireDate, int year, LeavePolicy policy,
                                   List<AbsenceSpan> before, List<AbsenceSpan> after, LocalDate from, LocalDate to,
                                   Set<LocalDate> annualLeaveDays) {
        Set<LocalDate> wasAbsent = firstYearAbsenceWorkdays(hireDate, before, annualLeaveDays);
        Set<LocalDate> willAbsent = firstYearAbsenceWorkdays(hireDate, after, annualLeaveDays);
        // 첫 기간 마지막 날까지 채운 달 수(보통 11): 12번째 달은 월차 없이 기념일 연차로 넘어간다
        int lastMonth = LeaveAccrualCalculator.monthsCompleted(hireDate, period(hireDate, year, policy).end());
        for (int month = 1; month <= lastMonth; month++) {
            LocalDate monthStart = AbsenceAccrualReduction.monthGrantDate(hireDate, month - 1);
            LocalDate grantDate = AbsenceAccrualReduction.monthGrantDate(hireDate, month);
            if (grantDate.minusDays(1).isBefore(from) || monthStart.isAfter(to)) {
                continue;
            }
            BigDecimal was = monthShare(hireDate, month, policy, wasAbsent);
            BigDecimal will = monthShare(hireDate, month, policy, willAbsent);
            if (was.compareTo(will) != 0) {
                changes.add(new AccrualChange(grantDate, AccrualChange.Kind.MONTHLY, year, was, will));
            }
        }
    }

    /** month 번째 달에 생기는 월차(그 달까지 합 − 앞 달까지 합, 부여와 같은 {@link #monthlyTotal}). 상한에 닿았으면 0 */
    private static BigDecimal monthShare(LocalDate hireDate, int month, LeavePolicy policy, Set<LocalDate> absent) {
        BigDecimal upTo = monthlyTotal(hireDate, month, policy, absent,
                BigDecimal.valueOf(Math.min(policy.getMonthlyAccrualMax(), month)));
        BigDecimal upToPrevious = monthlyTotal(hireDate, month - 1, policy, absent,
                BigDecimal.valueOf(Math.min(policy.getMonthlyAccrualMax(), month - 1)));
        return upTo.subtract(upToPrevious);
    }

    /** year 기간의 장기근속 포상 일수: 기간 시작일에 채운 근속 연수의 포상 규칙(없으면 0). */
    public BigDecimal serviceAward(LocalDate hireDate, int year, LeavePolicy policy) {
        if (hireDate == null) {
            return BigDecimal.ZERO;
        }
        LocalDate start = startOf(hireDate, year, policy);
        int years = start.isBefore(hireDate) ? 0 : LeaveAccrualCalculator.completedYears(hireDate, start);
        return years < 1 ? BigDecimal.ZERO : awards.bonusDays(years); // 입사 첫 기간에는 포상이 없다
    }

    /** 연차 산정 기준일. */
    private LocalDate referenceDate(LocalDate hireDate, int year, LeavePolicy policy) {
        Period period = period(hireDate, year, policy);
        if (policy.getGrantBasis() == GrantBasis.HIRE_DATE && year == hireDate.getYear()) {
            // 입사 첫 기간: 오늘까지 쌓인 월차(기간이 끝났으면 기간 끝까지)
            LocalDate today = today();
            return today.isBefore(period.end()) ? today : period.end();
        }
        if (policy.getGrantBasis() == GrantBasis.FISCAL_YEAR
                && period.start().isBefore(hireDate) && !hireDate.isAfter(period.end())) {
            // 회계연도 도중 입사한 첫 기간: 기간 시작일은 입사 전이라 0이 되므로 입사일 기준(남은 기간 비례)으로 본다
            return hireDate;
        }
        return period.start();
    }

    /**
     * 휴가 중 다음 연차 기간(기산일 이후)에 속한 날짜의 차감액. v2 "미래 차감 분리"와 같은 규칙:
     * 기산일 전 날짜는 시작일이 속한 기간에서, 기산일부터의 날짜는 다음 기간에서 뺀다.
     * 연차를 차감하지 않는 종류나 기간을 넘지 않는 휴가는 0. 부분 휴가(반차·시간차)는 하루짜리라 넘지 않는다.
     *
     * @param appliedYear 시작일이 속한 기간({@link #yearOf})
     */
    public BigDecimal nextPeriodDeduction(LocalDate hireDate, int appliedYear, LeaveType type,
                                          LocalDate start, LocalDate end, Set<LocalDate> holidays,
                                          Integer hours, LeavePolicy policy) {
        return nextPeriodDeduction(hireDate, appliedYear, type, start, end, holidays, hours, policy, false);
    }

    /**
     * @param calendarDays 달력일 기준 경조사·공가 규정이면 true: 기산일부터의 주말·공휴일도 센다
     */
    public BigDecimal nextPeriodDeduction(LocalDate hireDate, int appliedYear, LeaveType type,
                                          LocalDate start, LocalDate end, Set<LocalDate> holidays,
                                          Integer hours, LeavePolicy policy, boolean calendarDays) {
        if (!type.isDeductFromAnnual() || type.isPartialDay()) {
            return BigDecimal.ZERO;
        }
        LocalDate nextStart = startOf(hireDate, appliedYear + 1, policy);
        if (end.isBefore(nextStart)) {
            return BigDecimal.ZERO;
        }
        LocalDate from = start.isAfter(nextStart) ? start : nextStart;
        BigDecimal days = calendarDays
                ? BigDecimal.valueOf(workdayCalculator.countCalendarDays(from, end))
                : workdayCalculator.computeLeaveDays(from, end, type, holidays, hours);
        return workdayCalculator.deductionFor(type, days);
    }

    /**
     * 휴가 중 다음 연차 기간(기산일 이후)에 속한 근무일 수. 기간을 넘지 않으면 0.
     * 반차·시간차는 하루짜리라 기간을 넘지 않는다.
     */
    public int nextPeriodWorkdays(LocalDate hireDate, int appliedYear, LocalDate start, LocalDate end,
                                  Set<LocalDate> holidays, LeavePolicy policy) {
        LocalDate nextStart = startOf(hireDate, appliedYear + 1, policy);
        if (end.isBefore(nextStart)) {
            return 0;
        }
        return workdayCalculator.countWorkdays(start.isAfter(nextStart) ? start : nextStart, end, holidays);
    }
}
