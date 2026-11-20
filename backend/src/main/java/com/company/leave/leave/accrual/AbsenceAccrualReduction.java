package com.company.leave.leave.accrual;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 휴직 때문에 연차를 줄이는 계산(순수 계산, 휴직 결정 8). 부여({@link LeavePeriodCalculator#entitlement})와
 * 미리보기({@link LeavePeriodCalculator#accrualChanges})가 같은 이 계산을 쓴다.
 * <ul>
 *   <li>연차: 기간이 끝나고 받는 다음 연차 = 연차 × (소정근로일 − 휴직 근로일) ÷ 소정근로일, 소수 셋째 자리 반올림,
 *       0 아래로는 가지 않는다({@link #reduce}).</li>
 *   <li>월차(입사 1년 미만): 휴직 근로일이 하루라도 낀 달은 그 달 몫이 없다({@link #earnedMonths}).</li>
 *   <li>근무일(소정근로일·휴직 근로일)은 주말과 DB 에 등록된 공휴일을 뺀 날이다({@link WorkdayCalculator#isWorkday}).</li>
 *   <li>휴직 근로일에서 연차를 차감하는 휴가(승인·취소 요청 중)를 쓴 날은 뺀다: 늦게 확정된 휴직의 지난 날에 이미 쓴 연차가
 *       남아 있으면 같은 날을 두 번 세게 된다(2026-11-19 점검 L). 반차·시간차도 하루 전체를 뺀다. 월차도 같아서 그런 날만
 *       휴직 근로일이던 달은 빠진 달이 아니다.</li>
 * </ul>
 */
public final class AbsenceAccrualReduction {

    /** 줄인 연차의 소수 자릿수(잔액 칸 NUMERIC(6,3) 과 같다) */
    static final int SCALE = 3;

    private final WorkdayCalculator workdays;

    public AbsenceAccrualReduction(WorkdayCalculator workdays) {
        this.workdays = workdays;
    }

    /**
     * base × (scheduled − absent) ÷ scheduled. 휴직 근로일이 없거나 소정근로일이 0이면 base 를 그대로 돌려준다(값·자릿수 모두).
     *
     * @param scheduled 소정근로일(기간의 근무일)
     * @param absent    그 기간 안의 휴직 근로일
     */
    public static BigDecimal reduce(BigDecimal base, int scheduled, int absent) {
        if (absent <= 0 || scheduled <= 0) {
            return base;
        }
        int worked = Math.max(0, scheduled - absent);
        return base.multiply(BigDecimal.valueOf(worked))
                .divide(BigDecimal.valueOf(scheduled), SCALE, RoundingMode.HALF_UP)
                .max(BigDecimal.ZERO);
    }

    /** spans 의 날 중 [from, to] 안에 있는 근무일(겹치는 기간은 한 번만 센다). */
    public Set<LocalDate> absenceWorkdays(List<AbsenceSpan> spans, LocalDate from, LocalDate to,
                                          Set<LocalDate> holidays) {
        return absenceWorkdays(spans, from, to, holidays, Set.of());
    }

    /**
     * {@link #absenceWorkdays(List, LocalDate, LocalDate, Set)} 에서 annualLeaveDays(연차를 차감하는 휴가를 쓴 날)를 뺀 휴직
     * 근로일(2026-11-19 점검 L). 그날은 이미 연차로 빠졌으니 다음 연차를 줄이는 데 다시 세지 않는다. 반차·시간차를 쓴 날도
     * 하루 전체를 뺀다(직원에게 유리한 쪽).
     */
    public Set<LocalDate> absenceWorkdays(List<AbsenceSpan> spans, LocalDate from, LocalDate to,
                                          Set<LocalDate> holidays, Set<LocalDate> annualLeaveDays) {
        Set<LocalDate> days = new TreeSet<>();
        for (AbsenceSpan span : spans) {
            LocalDate start = span.start().isBefore(from) ? from : span.start();
            LocalDate end = span.end().isAfter(to) ? to : span.end();
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                if (workdays.isWorkday(d, holidays) && !annualLeaveDays.contains(d)) {
                    days.add(d);
                }
            }
        }
        return days;
    }

    /** spans 중 [from, to] 와 하루라도 겹치는 것이 있는지 */
    public static boolean anyOverlap(List<AbsenceSpan> spans, LocalDate from, LocalDate to) {
        return spans.stream().anyMatch(s -> !s.start().isAfter(to) && !s.end().isBefore(from));
    }

    /**
     * 입사 후 month 번째 달의 월차가 생기는 날. 월차 수를 세는 {@code Period.between} 과 맞춘다: 입사일에서 month 개월 뒤
     * 같은 날, 그 달에 같은 날이 없으면(1월 31일 입사 → 2월) 그 다음 날(3월 1일). month 번째 달은
     * [monthGrantDate(month − 1), monthGrantDate(month) − 1] 이다.
     */
    public static LocalDate monthGrantDate(LocalDate hireDate, int month) {
        LocalDate sameDay = hireDate.plusMonths(month);
        return sameDay.getDayOfMonth() == hireDate.getDayOfMonth() ? sameDay : sameDay.plusDays(1);
    }

    /**
     * 입사 후 months 개월 중 월차가 생긴 달 수: 휴직 근로일(absentWorkdays)이 하루라도 낀 달은 빼고 센다.
     * 상한(정책의 월차 최대)은 부르는 쪽이 적용한다.
     */
    public static int earnedMonths(LocalDate hireDate, int months, Set<LocalDate> absentWorkdays) {
        int earned = 0;
        for (int month = 1; month <= months; month++) {
            LocalDate from = monthGrantDate(hireDate, month - 1);
            LocalDate to = monthGrantDate(hireDate, month).minusDays(1);
            boolean absent = absentWorkdays.stream().anyMatch(d -> !d.isBefore(from) && !d.isAfter(to));
            if (!absent) {
                earned++;
            }
        }
        return earned;
    }
}
