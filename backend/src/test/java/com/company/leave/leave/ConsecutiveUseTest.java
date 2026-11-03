package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연속 사용 한도에서 이어진 휴가를 합치는 계산({@link ConsecutiveUse}).
 * 기준: 2027-05-03(월) ~ 2027-05-14(금) 두 주, 공휴일은 테스트마다 정한다.
 *
 * <p>지키는 규칙: docs/decisions/2026-10-27-consecutive-limit-sick-no-forfeit.md (2026-10-27 사용자 결정),
 * policy-overview 5장 "사용 통제"
 * <ul>
 *   <li>이어짐은 영업일 기준: 사이에 주말·공휴일만 있으면 이어지고, 주말·공휴일은 일수에 넣지 않는다</li>
 *   <li>반차·시간차는 그날 몫(0.5, 시간 ÷ 8)만 세고 이어 준다</li>
 *   <li>차감하지 않는 휴가(경조사·병가·공가)는 이어 주되 세지 않는다</li>
 *   <li>휴가 없는 근무일이 하루라도 있으면 끊긴다</li>
 * </ul>
 */
@DisplayName("연속 사용 한도: 이어진 휴가 합치기")
class ConsecutiveUseTest {

    private static final LocalDate MONDAY = LocalDate.of(2027, 5, 3);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);
    private static final LocalDate THURSDAY = MONDAY.plusDays(3);
    private static final LocalDate FRIDAY = MONDAY.plusDays(4);
    private static final LocalDate NEXT_MONDAY = MONDAY.plusWeeks(1);
    private static final LocalDate NEXT_TUESDAY = TUESDAY.plusWeeks(1);
    private static final LocalDate NEXT_WEDNESDAY = WEDNESDAY.plusWeeks(1);
    private static final LocalDate WINDOW_START = MONDAY.minusDays(30);
    private static final LocalDate WINDOW_END = MONDAY.plusDays(40);

    private final WorkdayCalculator workdays = new WorkdayCalculator();

    private ConsecutiveUse consecutiveUse(Set<LocalDate> holidays) {
        return new ConsecutiveUse(d -> workdays.isWorkday(d, holidays));
    }

    // 사용자 예: 한도 5일에서 수~금 + 다음 월~화 = 5일. 주말은 잇기만 하고 세지 않아야 5가 된다.
    @Test
    @DisplayName("주말을 사이에 둔 두 휴가는 이어지고 주말은 세지 않는다")
    void leavesAcrossWeekendJoinWithoutCountingWeekend() {
        // given: 수~금 연차
        ConsecutiveUse use = consecutiveUse(Set.of()).add(WEDNESDAY, FRIDAY, DayPortion.FULL, new BigDecimal("3"), true);

        // when: 다음 월~화 연차를 더해 이어진 범위를 본다
        ConsecutiveUse.Run run = use.add(NEXT_MONDAY, NEXT_TUESDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .around(NEXT_MONDAY, NEXT_TUESDAY, WINDOW_START, WINDOW_END);

        // then: 수 ~ 다음 화, 5일
        assertThat(run.first()).isEqualTo(WEDNESDAY);
        assertThat(run.last()).isEqualTo(NEXT_TUESDAY);
        assertThat(run.days()).isEqualByComparingTo("5");
        assertThat(run.reachedEdge()).isFalse();
    }

    // 공휴일도 주말처럼 잇기만 한다: 월요일이 공휴일이면 금요일 휴가와 화요일 휴가가 이어진다.
    @Test
    @DisplayName("사이의 공휴일은 이어 주고 일수에는 넣지 않는다")
    void holidayBetweenBridgesWithoutCounting() {
        // given: 다음 월요일이 공휴일, 목~금 연차
        ConsecutiveUse use = consecutiveUse(Set.of(NEXT_MONDAY)).add(THURSDAY, FRIDAY, DayPortion.FULL, new BigDecimal("2"), true);

        // when: 다음 화~수 연차를 더한다
        ConsecutiveUse.Run run = use.add(NEXT_TUESDAY, NEXT_WEDNESDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .around(NEXT_TUESDAY, NEXT_WEDNESDAY, WINDOW_START, WINDOW_END);

        // then: 목 ~ 다음 수, 4일(주말·공휴일 제외)
        assertThat(run.first()).isEqualTo(THURSDAY);
        assertThat(run.days()).isEqualByComparingTo("4");
    }

    // 끊김의 기준: 휴가 없는 근무일이 하루라도 끼면 따로 센다.
    @Test
    @DisplayName("휴가 없는 근무일이 끼면 끊긴다")
    void workdayWithoutLeaveBreaksRun() {
        // given: 월~화 연차, 수요일은 출근
        ConsecutiveUse use = consecutiveUse(Set.of()).add(MONDAY, TUESDAY, DayPortion.FULL, new BigDecimal("2"), true);

        // when: 목~금 연차를 더한다
        ConsecutiveUse.Run run = use.add(THURSDAY, FRIDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .around(THURSDAY, FRIDAY, WINDOW_START, WINDOW_END);

        // then: 목 ~ 금, 2일만
        assertThat(run.first()).isEqualTo(THURSDAY);
        assertThat(run.days()).isEqualByComparingTo("2");
    }

    // 반차·시간차는 그날 몫만 센다. 반차 날도 휴가가 있는 날이라 앞뒤를 이어 준다.
    @Test
    @DisplayName("반차와 시간차는 그날 몫만 세고 이어 준다")
    void halfDayAndHourlyCountTheirShareAndJoin() {
        // given: 월 오전 반차(0.5), 화~수 연차, 목 2시간 시간차(0.25)
        ConsecutiveUse use = consecutiveUse(Set.of())
                .add(MONDAY, MONDAY, DayPortion.HALF, new BigDecimal("0.5"), true)
                .add(THURSDAY, THURSDAY, DayPortion.HOURLY, new BigDecimal("0.25"), true);

        // when: 화~수 연차를 더한다
        ConsecutiveUse.Run run = use.add(TUESDAY, WEDNESDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .around(TUESDAY, WEDNESDAY, WINDOW_START, WINDOW_END);

        // then: 월 ~ 목, 0.5 + 2 + 0.25 = 2.75일
        assertThat(run.first()).isEqualTo(MONDAY);
        assertThat(run.last()).isEqualTo(THURSDAY);
        assertThat(run.days()).isEqualByComparingTo("2.75");
    }

    // 2026-10-27 결정: 경조사·병가·공가는 사이에 끼면 이어 주되, 한도 일수에는 넣지 않는다.
    @Test
    @DisplayName("차감하지 않는 휴가는 이어 주되 세지 않는다")
    void nonDeductingLeaveBridgesWithoutCounting() {
        // given: 월~화 연차, 수 경조사(차감 안 함)
        ConsecutiveUse use = consecutiveUse(Set.of())
                .add(MONDAY, TUESDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .add(WEDNESDAY, WEDNESDAY, DayPortion.FULL, BigDecimal.ONE, false);

        // when: 목~금 연차를 더한다
        ConsecutiveUse.Run run = use.add(THURSDAY, FRIDAY, DayPortion.FULL, new BigDecimal("2"), true)
                .around(THURSDAY, FRIDAY, WINDOW_START, WINDOW_END);

        // then: 월 ~ 금으로 이어지고, 경조사 하루를 뺀 4일
        assertThat(run.first()).isEqualTo(MONDAY);
        assertThat(run.last()).isEqualTo(FRIDAY);
        assertThat(run.days()).isEqualByComparingTo("4");
    }

    // 읽어 온 범위(창) 끝까지 휴가가 이어지면 그 너머를 모르므로, 더 넓게 다시 보라고 알려야 한다.
    @Test
    @DisplayName("창 끝까지 이어지면 더 넓게 보라고 알린다")
    void runReachingWindowEdgeAsksForWiderWindow() {
        // given: 월~다음 수 내내 연차
        ConsecutiveUse use = consecutiveUse(Set.of()).add(MONDAY, NEXT_WEDNESDAY, DayPortion.FULL, new BigDecimal("8"), true);

        // when: 창을 화 ~ 다음 화로 좁혀 본다
        ConsecutiveUse.Run run = use.around(WEDNESDAY, THURSDAY, TUESDAY, NEXT_TUESDAY);

        // then: 창 끝에 닿았다
        assertThat(run.reachedEdge()).isTrue();
    }
}
