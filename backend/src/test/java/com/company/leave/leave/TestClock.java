package com.company.leave.leave;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

/**
 * 휴가 서비스 단위 테스트가 함께 쓰는 고정 "오늘": 2026-10-21(수) 09:00, 한국 시각.
 *
 * <p>서비스({@link LeaveRequestService})와 연차 기간 계산기에 이 시계를 넣고, 테스트 안의 "오늘"도 이 시계로 센다.
 * 그러면 2027년처럼 고정 날짜로 쓴 테스트가 그 날짜가 지난 뒤에도, 주말·자정에 돌려도 결과가 같다.
 * 날짜를 바꾸면 고정 날짜를 쓰는 테스트의 기대값(지난 날짜인지, 사전 신청 기한 등)을 함께 확인해야 한다.
 */
public final class TestClock {

    public static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-21T00:00:00Z"), ZoneId.of("Asia/Seoul"));

    private TestClock() {
    }
}
