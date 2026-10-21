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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 검색어의 날짜 해석. 검색어 한 단어가 날짜면 그날(그달) 기록도 찾는다.
 */
@DisplayName("이벤트 로그 검색어의 날짜")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AuditLogSearchTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private CriteriaBuilder cb;
    private Root<AuditLog> root;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cb = mock(CriteriaBuilder.class, RETURNS_MOCKS);
        root = mock(Root.class, RETURNS_MOCKS);
    }

    @Test
    void 날짜를_넣으면_그날_한국_시간_0시부터_다음_날_0시_전까지_찾는다() {
        AuditLogSearch.of("2026-10-01").toPredicate(root, mock(CriteriaQuery.class), cb);

        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(2026, 10, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).lessThan(any(Expression.class), eq(LocalDate.of(2026, 10, 2).atStartOfDay(SEOUL).toInstant()));
    }

    @Test
    void 아주_먼_날짜는_오류_없이_날짜가_아닌_글자로만_찾는다() {
        for (String keyword : new String[] {"+999999999-12-31", "+999999999-12", "0001-01-01", "10000-01"}) {
            assertThatCode(() -> AuditLogSearch.of(keyword).toPredicate(root, mock(CriteriaQuery.class), cb))
                    .as(keyword).doesNotThrowAnyException();
        }

        verify(cb, never()).greaterThanOrEqualTo(any(Expression.class), any(Instant.class));
    }

    @Test
    void 날짜로_보는_연도는_1900년부터_9999년까지다() {
        AuditLogSearch.of("1900-01-01").toPredicate(root, mock(CriteriaQuery.class), cb);
        AuditLogSearch.of("9999-12").toPredicate(root, mock(CriteriaQuery.class), cb);

        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(1900, 1, 1).atStartOfDay(SEOUL).toInstant()));
        verify(cb).greaterThanOrEqualTo(any(Expression.class),
                eq(LocalDate.of(9999, 12, 1).atStartOfDay(SEOUL).toInstant()));
    }
}
