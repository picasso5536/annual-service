package com.company.leave.audit;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 이벤트 로그 조회 기간(한국 날짜, 양끝 포함). 검색에는 늘 기간이 붙는다: 화면을 거치지 않은 요청도 전체 기록을 읽지 못하게 하고,
 * 나중에 연도별 파티셔닝을 하면 기간에 걸친 연도 칸만 읽게 하기 위해서다(docs/decisions/2026-11-23-audit-log-period-and-partitioning.md).
 * <ul>
 *   <li>둘 다 없으면 최근 6개월: 오늘 ~ 오늘 − 6개월 + 1일(예: 2026-11-23 이면 2026-05-24 ~ 2026-11-23)</li>
 *   <li>종료일만 없으면 오늘, 시작일만 없으면 종료일 기준 6개월</li>
 *   <li>시작일 ≤ 종료일, 한 번에 1년까지(시작일 ≥ 종료일 − 1년 + 1일: 1월 1일 ~ 12월 31일은 윤년도 통과),
 *       연도는 {@link AuditLogSearch#MIN_YEAR}~{@link AuditLogSearch#MAX_YEAR}</li>
 * </ul>
 */
record AuditLogPeriod(LocalDate from, LocalDate to) {

    static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    /** 값이 없을 때 보여 주는 기간(개월) */
    static final int DEFAULT_MONTHS = 6;

    static final String MESSAGE_REVERSED = "시작일이 종료일보다 늦습니다.";
    static final String MESSAGE_TOO_LONG = "한 번에 볼 수 있는 기간은 1년까지입니다.";
    static final String MESSAGE_YEAR_RANGE = "기간은 " + AuditLogSearch.MIN_YEAR + "년부터 " + AuditLogSearch.MAX_YEAR
            + "년 사이로 입력해 주세요.";

    /**
     * 받은 값으로 기간을 정하고 검사한다.
     *
     * @param from  시작일(없으면 종료일 기준 6개월)
     * @param to    종료일(없으면 오늘)
     * @param today 오늘(한국 날짜)
     */
    static AuditLogPeriod resolve(LocalDate from, LocalDate to, LocalDate today) {
        requireYearInRange(from);
        requireYearInRange(to);
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.minusMonths(DEFAULT_MONTHS).plusDays(1);
        if (start.isAfter(end)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, MESSAGE_REVERSED);
        }
        // 종료일에서 1년을 빼서 비교한다. 시작일에 1년을 더하면 2028-02-29 + 1년이 2029-02-28 로 당겨져,
        // 화면의 "최근 1년"(종료일 − 1년 + 1일)이 2029-02-28 하루만 거절된다
        if (start.isBefore(end.minusYears(1).plusDays(1))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, MESSAGE_TOO_LONG);
        }
        return new AuditLogPeriod(start, end);
    }

    /** 시작일 0시(한국 시간) */
    Instant startInclusive() {
        return from.atStartOfDay(ZONE).toInstant();
    }

    /** 종료일 다음 날 0시(한국 시간). 이 시각 미만까지 */
    Instant endExclusive() {
        return to.plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    private static void requireYearInRange(LocalDate date) {
        if (date != null && (date.getYear() < AuditLogSearch.MIN_YEAR || date.getYear() > AuditLogSearch.MAX_YEAR)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, MESSAGE_YEAR_RANGE);
        }
    }
}
