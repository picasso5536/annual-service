package com.company.leave.audit;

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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 검색어의 날짜 해석. 검색어 한 단어가 날짜면 그날(그달) 기록도 찾는다.
 *
 * <p>기록 시각은 시각대 없는 Instant 로 비교하므로 "그날"은 한국 시간 0시 기준으로 잘라야 한다. 1900~9999년 밖의 날짜는 다음 날 계산·DB 시각에서
 * 넘쳐 500 이 났으므로 날짜로 보지 않고 글자로만 찾는다(BUG-M4).
 */
@DisplayName("이벤트 로그 검색어의 날짜")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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
    void 날짜를_넣으면_그날_한국_시간_0시부터_다음_날_0시_전까지_찾는다() {
        // when: "2026-10-01" 로 검색
        AuditLogSearch.of("2026-10-01", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 10월 1일 0시(서울) 이상, 10월 2일 0시(서울) 미만
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(2026, 10, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).lessThan(any(Expression.class), eq(LocalDate.of(2026, 10, 2).atStartOfDay(SEOUL).toInstant()));
    }

    // BUG-M4: "+999999999-12-31" 처럼 Java 는 읽지만 다음 날 계산·DB 시각에서 넘치는 날짜가 500 을 냈다.
    @Test
    void 아주_먼_날짜는_오류_없이_날짜가_아닌_글자로만_찾는다() {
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
    void 날짜로_보는_연도는_1900년부터_9999년까지다() {
        // when: 범위 양 끝의 날짜·달로 검색
        AuditLogSearch.of("1900-01-01", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);
        AuditLogSearch.of("9999-12", List.of()).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 둘 다 날짜로 보고 그날·그달 1일 0시(서울)부터 찾는다
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(1900, 1, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(9999, 12, 1).atStartOfDay(SEOUL).toInstant()));
    }
}
