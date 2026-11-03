package com.company.leave.leave.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 반차·시간차의 시각({@link LeaveTimes}).
 * <p>지키는 규칙: 2026-10-26 사용자 결정(유연근무제, docs/decisions/2026-10-26-flexible-work-hours.md).
 * 회사 근무 시간을 없애 반차는 정오로만 나누고(오전 = 12:00 전, 오후 = 12:00부터), 시간차는 고른 시작 시각부터 시간 수만큼이다
 * (점심시간 계산 없음, 자정을 넘기면 안 됨). docs/policy/policy-overview.md 5장 "기본".
 */
@DisplayName("반차·시간차 시각")
class LeaveTimesTest {

    // 오전·오후 반차는 정오 하나로만 나뉜다. 정오에 시작하는 시간차는 오전 반차와 겹치지 않는다(끝 시각은 구간에 들지 않음).
    @Test
    @DisplayName("반차는 정오로 나뉜다")
    void halfDaySplitsAtNoon() {
        // given: 오전·오후 반차
        LeaveTimes.TimeWindow morning = LeaveTimes.halfDay(HalfDayPart.AM);
        LeaveTimes.TimeWindow afternoon = LeaveTimes.halfDay(HalfDayPart.PM);

        // then: 12:00~13:00 시간차는 오후와만, 11:00~12:00 은 오전과만, 11:00~13:00 은 둘 다와 겹친다
        LeaveTimes.TimeWindow fromNoon = new LeaveTimes.TimeWindow(LocalTime.of(12, 0), LocalTime.of(13, 0));
        LeaveTimes.TimeWindow untilNoon = new LeaveTimes.TimeWindow(LocalTime.of(11, 0), LocalTime.of(12, 0));
        LeaveTimes.TimeWindow straddlesNoon = new LeaveTimes.TimeWindow(LocalTime.of(11, 0), LocalTime.of(13, 0));
        assertThat(morning.overlaps(fromNoon)).isFalse();
        assertThat(afternoon.overlaps(fromNoon)).isTrue();
        assertThat(morning.overlaps(untilNoon)).isTrue();
        assertThat(afternoon.overlaps(untilNoon)).isFalse();
        assertThat(morning.overlaps(straddlesNoon)).isTrue();
        assertThat(afternoon.overlaps(straddlesNoon)).isTrue();
        // then: 늦은 밤 시간차도 오후 반차와 겹친다(오후 = 12:00부터 하루 끝까지)
        assertThat(afternoon.overlaps(new LeaveTimes.TimeWindow(LocalTime.of(22, 0), LocalTime.of(23, 0)))).isTrue();
        assertThat(LeaveTimes.halfDayLabel(HalfDayPart.AM)).isEqualTo("12:00 전");
        assertThat(LeaveTimes.halfDayLabel(HalfDayPart.PM)).isEqualTo("12:00부터");
    }

    // 예전에는 점심시간을 지나면 끝이 늦어졌다(11:00부터 2시간 = 11:00~14:00). 점심시간이 파트마다 달라 없앴다.
    @Test
    @DisplayName("시간차는 점심시간 계산 없이 시작부터 시간 수만큼이다")
    void hourlyRunsFromStartForHoursWithoutLunch() {
        // when: 11:00 부터 2시간
        LeaveTimes.TimeWindow time = LeaveTimes.hourly(LocalTime.of(11, 0), 2);

        // then: 11:00~13:00
        assertThat(time.label()).isEqualTo("11:00~13:00");
    }

    // 경계: 23:59 까지는 그날 안이고, 00:00 에 끝나면(22:00부터 2시간) 자정을 넘긴 것으로 본다.
    @Test
    @DisplayName("자정을 넘기는 시간차는 안 된다")
    void rejectsHourlyCrossingMidnight() {
        // when & then: 21:00 부터 2시간은 되고, 22:00 부터 2시간·23:00 부터 3시간은 거부
        assertThat(LeaveTimes.hourly(LocalTime.of(21, 0), 2).label()).isEqualTo("21:00~23:00");
        assertThatThrownBy(() -> LeaveTimes.hourly(LocalTime.of(22, 0), 2)).hasMessageContaining("자정을 넘습니다");
        assertThatThrownBy(() -> LeaveTimes.hourly(LocalTime.of(23, 0), 3)).hasMessageContaining("자정을 넘습니다");
    }
}
