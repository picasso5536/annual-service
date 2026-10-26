package com.company.leave.leave.domain;

import java.time.Duration;
import java.time.LocalTime;

/**
 * 반차·시간차의 시각 계산. 2026-10-26 사용자 결정: 유연근무제라 사람·파트마다 출퇴근·점심시간이 달라 회사 근무 시간
 * (V21 연차 정책 근무 시간)을 없앴다(V26). 시간차는 본인이 고른 시작 시각부터 시간 수만큼이고, 반차는 정오(12:00)로만
 * 나눈다(오전 반차 = 12:00 전, 오후 반차 = 12:00부터). 반차를 실제 몇 시부터 쓰는지는 ❓ 보류
 * (docs/decisions/2026-10-26-flexible-work-hours.md).
 */
public final class LeaveTimes {

    /** 오전·오후 반차를 나누는 시각 */
    public static final LocalTime NOON = LocalTime.NOON;

    private LeaveTimes() {
    }

    /** 시각 구간 [start, end). */
    public record TimeWindow(LocalTime start, LocalTime end) {

        public boolean overlaps(TimeWindow other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }

        /** "10:00~12:00" */
        public String label() {
            return start + "~" + end;
        }
    }

    /** 반차가 차지하는 시각: 오전은 12:00 전 전부, 오후는 12:00부터 하루 끝까지. */
    public static TimeWindow halfDay(HalfDayPart part) {
        return part == HalfDayPart.AM ? new TimeWindow(LocalTime.MIN, NOON) : new TimeWindow(NOON, LocalTime.MAX);
    }

    /** 반차 시각을 화면 문구로: "12:00 전" / "12:00부터" */
    public static String halfDayLabel(HalfDayPart part) {
        return part == HalfDayPart.AM ? NOON + " 전" : NOON + "부터";
    }

    /**
     * 시간차의 시각: 시작부터 hours 시간(점심시간 계산 없음). 그날 안에 끝나야 한다.
     *
     * @throws IllegalArgumentException 자정을 넘기면(화면에 보일 문구)
     */
    public static TimeWindow hourly(LocalTime start, int hours) {
        LocalTime end = start.plus(Duration.ofHours(hours));
        // 자정을 넘기면 시각이 작아진다(22:00부터 2시간 = 00:00)
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("시간차가 자정을 넘습니다. 시작 시각이나 시간을 줄여 주세요.");
        }
        return new TimeWindow(start, end);
    }
}
