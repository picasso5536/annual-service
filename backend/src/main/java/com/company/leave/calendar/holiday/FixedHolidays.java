package com.company.leave.calendar.holiday;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 공휴일 API 를 쓸 수 없을 때(폐쇄망, 키 없음) 대신 넣는 공휴일: 날짜가 고정된 양력 공휴일 8일.
 * 설날·추석·부처님오신날(음력), 대체공휴일, 선거일·임시공휴일은 계산할 수 없어 넣지 않는다
 * (음력 표·ICU4J 는 쓰지 않기로 함, docs/decisions/2026-11-12-holiday-airgap-fallback.md).
 * 이름은 예전 2026년 하드코딩 시드와 같다.
 */
public final class FixedHolidays {

    /** 월·일 → 이름(날짜 순) */
    static final Map<MonthDay, String> DATES;

    static {
        Map<MonthDay, String> dates = new LinkedHashMap<>();
        dates.put(MonthDay.of(1, 1), "신정");
        dates.put(MonthDay.of(3, 1), "삼일절");
        dates.put(MonthDay.of(5, 5), "어린이날");
        dates.put(MonthDay.of(6, 6), "현충일");
        dates.put(MonthDay.of(8, 15), "광복절");
        dates.put(MonthDay.of(10, 3), "개천절");
        dates.put(MonthDay.of(10, 9), "한글날");
        dates.put(MonthDay.of(12, 25), "크리스마스");
        DATES = Collections.unmodifiableMap(dates);
    }

    private FixedHolidays() {
    }

    /** 그해의 고정 양력 공휴일(날짜 순). */
    public static Map<LocalDate, String> of(int year) {
        Map<LocalDate, String> result = new LinkedHashMap<>();
        DATES.forEach((monthDay, name) -> result.put(monthDay.atYear(year), name));
        return result;
    }
}
