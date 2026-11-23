package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 조회 기간(AuditLogPeriod.resolve): 값이 없으면 최근 6개월, 한 번에 1년까지, 시작일 ≤ 종료일, 연도 1900~9999.
 * <p>근거: docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 1단계(❓1 최대 1년, ❓2 처음 최근 6개월).
 * 기간이 늘 붙어야 나중에 연도별 파티셔닝에서 걸친 연도 칸만 읽는다.
 */
@DisplayName("이벤트 로그 조회 기간")
class AuditLogPeriodTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    // 화면을 거치지 않은 요청도 전체 기록을 읽지 못하게 서버가 기간을 정한다. 오늘을 넣어 6개월이 "꼭 6개월"인지 본다
    @Test
    @DisplayName("기간 값이 없으면 오늘을 포함한 최근 6개월이다")
    void defaultsToLastSixMonthsIncludingToday() {
        // when: 시작일·종료일 없이, 오늘 2026-11-23
        AuditLogPeriod period = AuditLogPeriod.resolve(null, null, TODAY);

        // then: 2026-05-24 ~ 2026-11-23
        assertThat(period.from()).isEqualTo(LocalDate.of(2026, 5, 24));
        assertThat(period.to()).isEqualTo(TODAY);
    }

    // 하나만 보낸 요청도 기간이 열린 채로 남으면 안 된다: 종료일이 없으면 오늘, 시작일이 없으면 종료일 기준 6개월
    @Test
    @DisplayName("한쪽만 보내면 종료일은 오늘 시작일은 종료일 기준 6개월로 채운다")
    void fillsMissingSideFromTodayOrSixMonthsBeforeEnd() {
        // when: 종료일만 2025-12-31, 시작일만 2026-10-01
        AuditLogPeriod onlyTo = AuditLogPeriod.resolve(null, LocalDate.of(2025, 12, 31), TODAY);
        AuditLogPeriod onlyFrom = AuditLogPeriod.resolve(LocalDate.of(2026, 10, 1), null, TODAY);

        // then: 2025-07-01 ~ 2025-12-31, 2026-10-01 ~ 오늘
        assertThat(onlyTo.from()).isEqualTo(LocalDate.of(2025, 7, 1));
        assertThat(onlyFrom.to()).isEqualTo(TODAY);
    }

    // 연도 고르기는 그해 1월 1일 ~ 12월 31일을 채운다. 윤년(366일)이라고 거절하면 연도 단추가 4년마다 고장 난다
    @Test
    @DisplayName("윤년 한 해 전체(2028-01-01 ~ 2028-12-31)는 통과한다")
    void leapYearWholeYearPasses() {
        // when: 2028년(윤년) 1월 1일 ~ 12월 31일
        AuditLogPeriod period = AuditLogPeriod.resolve(LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31), TODAY);

        // then: 그대로 받고, 한국 시간 2028-01-01 0시 이상 2029-01-01 0시 미만
        assertThat(period.startInclusive()).isEqualTo(LocalDate.of(2028, 1, 1).atStartOfDay(SEOUL).toInstant());
        assertThat(period.endExclusive()).isEqualTo(LocalDate.of(2029, 1, 1).atStartOfDay(SEOUL).toInstant());
    }

    // 1년 경계는 하루 차이로 갈린다. 하루라도 넘으면 화면과 같은 문장으로 거절해야 한다
    @Test
    @DisplayName("1년을 하루라도 넘으면 거절한다")
    void rejectsOneDayOverAYear() {
        // when & then: 2025-01-01 ~ 2026-01-01 은 1년 + 하루
        assertThatThrownBy(() -> AuditLogPeriod.resolve(LocalDate.of(2025, 1, 1), LocalDate.of(2026, 1, 1), TODAY))
                .isInstanceOf(BusinessException.class)
                .hasMessage(AuditLogPeriod.MESSAGE_TOO_LONG)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
    }

    // 화면의 "최근 1년"은 종료일 − 1년 + 1일이다. 시작일에 1년을 더해 비교하면 2028-02-29 + 1년이 2029-02-28 로 당겨져 그날만 거절됐다
    @Test
    @DisplayName("2월 29일에 걸친 최근 1년도 통과한다")
    void lastYearAcrossFebruary29Passes() {
        // when: 2028-02-29 ~ 2029-02-28 (2029-02-28 기준 최근 1년)
        AuditLogPeriod period = AuditLogPeriod.resolve(LocalDate.of(2028, 2, 29), LocalDate.of(2029, 2, 28), TODAY);

        // then: 그대로 받는다
        assertThat(period.from()).isEqualTo(LocalDate.of(2028, 2, 29));
    }

    // 거꾸로 된 기간은 늘 빈 목록이라 사용자가 "기록이 없다"고 오해한다. 이유를 알려 준다
    @Test
    @DisplayName("시작일이 종료일보다 늦으면 거절한다")
    void rejectsStartAfterEnd() {
        // when & then: 2026-11-02 ~ 2026-11-01
        assertThatThrownBy(() -> AuditLogPeriod.resolve(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 1), TODAY))
                .isInstanceOf(BusinessException.class)
                .hasMessage(AuditLogPeriod.MESSAGE_REVERSED);
    }

    // 날짜 검색어와 같은 연도 범위(1900~9999). 범위 밖은 다음 날 계산·DB 시각에서 넘쳐 500 이 날 수 있다(2026-10-21 오류 분석 M4)
    @Test
    @DisplayName("연도가 1900년 전이거나 9999년 뒤면 거절한다")
    void rejectsYearsOutsideRange() {
        // when & then: 1899년 시작일, 10000년 종료일
        assertThatThrownBy(() -> AuditLogPeriod.resolve(LocalDate.of(1899, 12, 31), LocalDate.of(1900, 1, 1), TODAY))
                .hasMessage(AuditLogPeriod.MESSAGE_YEAR_RANGE);
        assertThatThrownBy(() -> AuditLogPeriod.resolve(LocalDate.of(9999, 12, 31), LocalDate.of(10000, 1, 1), TODAY))
                .hasMessage(AuditLogPeriod.MESSAGE_YEAR_RANGE);
    }
}
