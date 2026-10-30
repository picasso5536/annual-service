package com.company.leave.leave;

import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 연속 사용 한도(정책 "최대 연속 사용일")를 볼 때 이어진 휴가를 합치는 계산(2026-10-27 사용자 결정).
 * 나눠 신청해도 날짜가 이어지면 한 번의 연속 사용으로 본다.
 * <ul>
 *   <li>이어짐 = 영업일 기준. 사이에 주말·공휴일만 있으면 이어진 것이고, 주말·공휴일은 일수에 넣지 않는다</li>
 *   <li>합치는 휴가: 같은 직원의 결재 대기 · 승인 · 취소 요청 중 휴가. 반려·취소된 휴가는 없는 것과 같다</li>
 *   <li>일수: 연차처럼 차감하는 종류(DEDUCT)만, 날마다 그 날 쓴 몫(종일 1, 반차 0.5, 시간차 시간 ÷ 8).
 *       반차·시간차가 있는 날도 출근해 쉬지 않은 날이 아니라서 이어 준다</li>
 *   <li>경조사·병가·공가처럼 차감하지 않는 휴가가 사이에 끼면 이어 주되 일수에는 넣지 않는다(그날도 출근하지 않았다)</li>
 *   <li>끊김 = 휴가가 하나도 없는 근무일</li>
 * </ul>
 */
final class ConsecutiveUse {

    /** 합치는 휴가 상태(취소 요청은 반려되면 승인으로 돌아가 아직 날짜를 차지한다) */
    static final Set<LeaveRequestStatus> STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    /** 이어진 휴가: 첫 휴가 날 ~ 마지막 휴가 날, 연차 일수 합계. 창 끝에 닿았으면(더 넓게 다시 봐야 함) reachedEdge */
    record Run(LocalDate first, LocalDate last, BigDecimal days, boolean reachedEdge) {
    }

    /** 날마다 연차 일수(DEDUCT 몫)와, 휴가가 있는 날(종류 무관) */
    private final Map<LocalDate, BigDecimal> counted = new HashMap<>();
    private final Set<LocalDate> covered = new HashSet<>();
    private final Predicate<LocalDate> workday;

    /** @param workday 근무일인지(주말·공휴일이 아님) */
    ConsecutiveUse(Predicate<LocalDate> workday) {
        this.workday = workday;
    }

    /** 저장된 휴가들을 더한다(상태가 {@link #STATUSES} 가 아니면 건너뜀). */
    ConsecutiveUse addAll(Collection<LeaveRequest> requests) {
        for (LeaveRequest r : requests) {
            if (STATUSES.contains(r.getStatus())) {
                add(r.getStartDate(), r.getEndDate(), r.getPortion(), r.getDays(),
                        r.getLeaveType().isDeductFromAnnual());
            }
        }
        return this;
    }

    /**
     * 휴가 하나를 더한다. 종일은 기간의 근무일마다 1일, 반차·시간차는 시작일에 days.
     *
     * @param deducts 연차처럼 차감하는 종류인지(아니면 이어 주기만 하고 일수에는 넣지 않음)
     */
    ConsecutiveUse add(LocalDate start, LocalDate end, DayPortion portion, BigDecimal days, boolean deducts) {
        if (portion != DayPortion.FULL) {
            mark(start, days, deducts);
            return this;
        }
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (workday.test(d)) {
                mark(d, BigDecimal.ONE, deducts);
            } else if (!deducts) {
                // 달력일 기준 경조사·공가 규정처럼 주말·공휴일에 걸친 비차감 휴가: 이어짐에는 상관없지만 기간 표시에 넣는다
                covered.add(d);
            }
        }
        return this;
    }

    private void mark(LocalDate d, BigDecimal days, boolean deducts) {
        covered.add(d);
        if (deducts) {
            counted.merge(d, days, BigDecimal::add);
        }
    }

    /**
     * [start, end] 휴가와 앞뒤로 이어진 휴가 전체. from ~ to 는 휴가·공휴일을 읽어 온 범위(창)이고, 그 밖은 모른다.
     * 창 끝까지 이어졌으면 reachedEdge = true(더 넓은 창으로 다시 본다).
     */
    Run around(LocalDate start, LocalDate end, LocalDate from, LocalDate to) {
        LocalDate first = start;
        LocalDate d = start.minusDays(1);
        for (; !d.isBefore(from) && (!workday.test(d) || covered.contains(d)); d = d.minusDays(1)) {
            if (covered.contains(d)) {
                first = d;
            }
        }
        boolean edge = d.isBefore(from);
        LocalDate last = end;
        d = end.plusDays(1);
        for (; !d.isAfter(to) && (!workday.test(d) || covered.contains(d)); d = d.plusDays(1)) {
            if (covered.contains(d)) {
                last = d;
            }
        }
        edge |= d.isAfter(to);
        BigDecimal days = BigDecimal.ZERO;
        for (LocalDate x = first; !x.isAfter(last); x = x.plusDays(1)) {
            days = days.add(counted.getOrDefault(x, BigDecimal.ZERO));
        }
        return new Run(first, last, days, edge);
    }
}
