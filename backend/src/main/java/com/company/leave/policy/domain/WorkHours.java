package com.company.leave.policy.domain;

import com.company.leave.leave.domain.HalfDayPart;
import java.time.Duration;
import java.time.LocalTime;

/**
 * 근무 시간(연차 정책 탭, V21): 반차·시간차의 시각 계산 기준. 기본 09:00~18:00, 점심 12:00~13:00, 오전·오후 경계 14:00
 * (오전 반차 09:00~14:00, 오후 반차 14:00~18:00 = 각 4시간). 2026-10-23 사용자 결정: 시간차는 시작 시각을 고르고,
 * 같은 날 반차와 시간이 겹치는 시간차는 막는다.
 */
public record WorkHours(LocalTime workStart, LocalTime lunchStart, LocalTime lunchEnd, LocalTime workEnd,
                        LocalTime halfDaySplit) {

    public static final WorkHours DEFAULT = new WorkHours(LocalTime.of(9, 0), LocalTime.of(12, 0),
            LocalTime.of(13, 0), LocalTime.of(18, 0), LocalTime.of(14, 0));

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

    /**
     * 순서가 맞는지 확인한다: 출근 &lt; 점심 시작 ≤ 점심 끝 &lt; 퇴근, 오전·오후 경계는 출근과 퇴근 사이이고 점심시간 안이 아니다.
     *
     * @throws IllegalArgumentException 화면에 보일 문구와 함께
     */
    public WorkHours {
        if (workStart == null || lunchStart == null || lunchEnd == null || workEnd == null || halfDaySplit == null) {
            throw new IllegalArgumentException("근무 시간을 모두 입력해 주세요.");
        }
        if (!workStart.isBefore(lunchStart) || lunchEnd.isBefore(lunchStart) || !lunchEnd.isBefore(workEnd)) {
            throw new IllegalArgumentException("근무 시간은 출근 < 점심 시작 ≤ 점심 끝 < 퇴근 순서여야 합니다.");
        }
        if (!workStart.isBefore(halfDaySplit) || !halfDaySplit.isBefore(workEnd)
                || (lunchStart.isBefore(halfDaySplit) && halfDaySplit.isBefore(lunchEnd))) {
            throw new IllegalArgumentException("오전·오후 반차 경계는 출근과 퇴근 사이, 점심시간 밖이어야 합니다.");
        }
    }

    /** 반차의 시각: 오전은 출근~경계, 오후는 경계~퇴근. */
    public TimeWindow halfDay(HalfDayPart part) {
        return part == HalfDayPart.AM ? new TimeWindow(workStart, halfDaySplit) : new TimeWindow(halfDaySplit, workEnd);
    }

    /**
     * 시간차의 시각: 시작부터 hours 시간. 점심시간을 지나면 그만큼 끝이 늦어진다(11:00부터 2시간 → 11:00~14:00).
     *
     * @throws IllegalArgumentException 근무 시간 밖이거나 점심시간에 시작하면(화면에 보일 문구)
     */
    public TimeWindow hourly(LocalTime start, int hours) {
        if (start.isBefore(workStart)) {
            throw new IllegalArgumentException("시간차는 출근 시각(" + workStart + ") 이후로 골라 주세요.");
        }
        if (!start.isBefore(lunchStart) && start.isBefore(lunchEnd)) {
            throw new IllegalArgumentException("점심시간(" + lunchStart + "~" + lunchEnd + ")에는 시간차를 시작할 수 없습니다.");
        }
        Duration length = Duration.ofHours(hours);
        LocalTime end = start.plus(length);
        if (start.isBefore(lunchStart) && end.isAfter(lunchStart)) {
            end = end.plus(Duration.between(lunchStart, lunchEnd));
        }
        // 자정을 넘기면 시각이 작아진다: 퇴근 뒤로 본다
        if (end.isAfter(workEnd) || end.isBefore(start)) {
            throw new IllegalArgumentException("시간차가 퇴근 시각(" + workEnd + ")을 넘습니다. 시작 시각이나 시간을 줄여 주세요.");
        }
        return new TimeWindow(start, end);
    }
}
