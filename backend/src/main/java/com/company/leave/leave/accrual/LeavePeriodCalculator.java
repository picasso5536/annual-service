package com.company.leave.leave.accrual;

import com.company.leave.leave.domain.LeaveType;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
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
    /** "오늘"을 정하는 시계. 기본은 한국 시각, 날짜 경계 테스트는 고정 시계를 넣는다 */
    private final Clock clock;

    /** 포상 없이 계산만(테스트 등). */
    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator) {
        this(accrualCalculator, workdayCalculator, ServiceAwardLookup.NONE);
    }

    @Autowired
    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards) {
        this(accrualCalculator, workdayCalculator, awards, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public LeavePeriodCalculator(LeaveAccrualCalculator accrualCalculator, WorkdayCalculator workdayCalculator,
                                 ServiceAwardLookup awards, Clock clock) {
        this.accrualCalculator = accrualCalculator;
        this.workdayCalculator = workdayCalculator;
        this.awards = awards;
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
        if (hireDate == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal base = accrualCalculator.annualEntitlement(hireDate, referenceDate(hireDate, year, policy), policy);
        return base.add(serviceAward(hireDate, year, policy));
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
