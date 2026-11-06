package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.audit.domain.AuditLog;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 검색어의 날짜·시각 해석. 검색어 한 단어가 날짜면 그날(그달·그해) 기록도, 시각이면 하루 중 그 시각(초·분·시) 기록도 찾는다.
 *
 * <p>기록 시각은 시각대 없는 Instant 로 비교하므로 "그날"은 한국 시간 0시 기준으로 잘라야 한다. 1900~9999년 밖의 날짜는 다음 날 계산·DB 시각에서
 * 넘쳐 500 이 났으므로 날짜로 보지 않고 글자로만 찾는다(BUG-M4).
 */
@DisplayName("이벤트 로그 검색어의 날짜와 시각")
class AuditLogSearchTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private CriteriaBuilder cb;
    private Root<AuditLog> root;

    /** 어떤 호출에도 가짜 값을 돌려주는 JPA 조건 만들기 도구와 루트를 준비한다(만들어진 조건만 검사한다). */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cb = mock(CriteriaBuilder.class, RETURNS_MOCKS);
        root = mock(Root.class, RETURNS_MOCKS);
    }

    // UTC 0시로 자르면 한국 시간 오전 9시 전 기록이 전날로 빠진다. 끝은 "다음 날 0시 미만"이라야 자정 기록이 겹치지 않는다.
    @Test
    @DisplayName("날짜를 넣으면 그날 한국 시간 0시부터 다음 날 0시 전까지 찾는다")
    void dateSearchCoversThatKoreanDayFromMidnight() {
        // when: "2026-10-01" 로 검색
        AuditLogSearch.of("2026-10-01", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 10월 1일 0시(서울) 이상, 10월 2일 0시(서울) 미만
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(2026, 10, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).lessThan(any(Expression.class), eq(LocalDate.of(2026, 10, 2).atStartOfDay(SEOUL).toInstant()));
    }

    // BUG-M4: "+999999999-12-31" 처럼 Java 는 읽지만 다음 날 계산·DB 시각에서 넘치는 날짜가 500 을 냈다.
    @Test
    @DisplayName("아주 먼 날짜는 오류 없이 날짜가 아닌 글자로만 찾는다")
    void farDateIsSearchedAsTextWithoutError() {
        // when & then: 아주 먼 미래·서기 1년·다섯 자리 연도 모두 예외 없이 조건을 만든다
        for (String keyword : new String[] {"+999999999-12-31", "+999999999-12", "0001-01-01", "10000-01"}) {
            assertThatCode(() -> AuditLogSearch.of(keyword, List.of()).toPredicate(root, mock(CriteriaQuery.class), cb))
                    .as(keyword).doesNotThrowAnyException();
        }

        // then: 어느 것도 날짜 범위 조건으로 쓰지 않았다
        verify(cb, never()).greaterThanOrEqualTo(any(Expression.class), any(Instant.class));
    }

    // 범위를 막으면서 경계 안쪽 끝(1900년 1월 1일, 9999년 12월)까지 막지 않았는지 본다.
    @Test
    @DisplayName("날짜로 보는 연도는 1900년부터 9999년까지다")
    void dateYearsRangeFrom1900To9999() {
        // when: 범위 양 끝의 날짜·달로 검색
        AuditLogSearch.of("1900-01-01", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);
        AuditLogSearch.of("9999-12", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 둘 다 날짜로 보고 그날·그달 1일 0시(서울)부터 찾는다
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(1900, 1, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(9999, 12, 1).atStartOfDay(SEOUL).toInstant()));
    }

    // 2026-11-06 기능 테스트: "2026-11" 은 되는데 "2026" 만 넣으면 그해 기록이 나오지 않았다
    @Test
    @DisplayName("연도만 넣으면 그해 1월 1일부터 다음 해 1월 1일 전까지 찾는다")
    void yearSearchCoversThatKoreanYear() {
        // when: "2026" 으로 검색
        AuditLogSearch.of("2026", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 2026년 1월 1일 0시(서울) 이상, 2027년 1월 1일 0시(서울) 미만
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(2026, 1, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).lessThan(any(Expression.class), eq(LocalDate.of(2027, 1, 1).atStartOfDay(SEOUL).toInstant()));
    }

    // 2026-11-06 사용자 요청: 화면 시각(13:01:13)을 초·분·시 단위로 찾는다. "1시"가 10~19시를 찾으면 안 되고, 없는 시각은 시각이 아니다
    @Test
    @DisplayName("시각은 초 분 시 단위로 읽고 범위 밖이나 숫자만은 시각이 아니다")
    void clockWordsReadAsSecondMinuteOrHour() {
        // when & then: 초·분·시(한 자리 시 포함)는 화면 시각의 앞부분으로 바뀐다
        assertThat(AuditLogSearch.clockPrefix("13:01:13")).isEqualTo("13:01:13");
        assertThat(AuditLogSearch.clockPrefix("13:01")).isEqualTo("13:01:");
        assertThat(AuditLogSearch.clockPrefix("13시")).isEqualTo("13:");
        assertThat(AuditLogSearch.clockPrefix("13:")).isEqualTo("13:");
        assertThat(AuditLogSearch.clockPrefix("1시")).isEqualTo("01:");
        assertThat(AuditLogSearch.clockPrefix("9:05")).isEqualTo("09:05:");
        // when & then: 없는 시각과 숫자만(대상 ID 와 헷갈림)은 시각으로 보지 않는다
        for (String notClock : new String[] {"24:00", "13:60", "13:01:60", "13", "2026", "13:1"}) {
            assertThat(AuditLogSearch.clockPrefix(notClock)).as(notClock).isNull();
        }
    }

    // 2026-11-06 사용자 요청: 연도 없이 "11-03" 으로 해마다 그날을 찾는다. 연월(2026-11)과 없는 날은 월·일로 읽으면 안 된다
    @Test
    @DisplayName("연도 없는 월 일은 해마다 그날로 읽고 연월이나 없는 날은 아니다")
    void monthDayWithoutYearReadsAsThatDayEveryYear() {
        // when & then: 구분자(- . /)와 한 자리 월·일, 윤년 2월 29일은 "MM-DD" 로 바뀐다
        assertThat(AuditLogSearch.monthDay("11-03")).isEqualTo("11-03");
        assertThat(AuditLogSearch.monthDay("11.3")).isEqualTo("11-03");
        assertThat(AuditLogSearch.monthDay("1/5")).isEqualTo("01-05");
        assertThat(AuditLogSearch.monthDay("02-29")).isEqualTo("02-29");
        // when & then: 연월·전체 날짜·없는 날·시각은 월·일이 아니다
        for (String notMonthDay : new String[] {"2026-11", "2026-11-03", "13-01", "02-30", "11:03"}) {
            assertThat(AuditLogSearch.monthDay(notMonthDay)).as(notMonthDay).isNull();
        }
    }
}
