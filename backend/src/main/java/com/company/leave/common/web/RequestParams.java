package com.company.leave.common.web;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 주소 조건으로 받은 목록 값 정리.
 * <p>{@code ?statuses=PENDING&statuses=} 나 {@code ?departmentIds=,} 처럼 빈 값이 섞이면 Spring 은 그 자리를 null 로 바꿔 목록에
 * 넣는다. 그대로 {@code IN} 조건에 쓰면 {@code ?statuses=,} 는 "전부"가 아니라 "해당 없음"(빈 목록)이 되고, {@code Set.copyOf}·
 * {@code EnumSet.copyOf} 에서는 NPE(500)가 난다(2026-11-03 ZAP Z2). null 을 빼고, 남는 것이 없으면 빈 목록 = "조건 없음"이다
 * (주소에 그 조건이 아예 없을 때와 같다).
 */
public final class RequestParams {

    private RequestParams() {
    }

    /** null 을 뺀 목록(순서 유지). 값이 null 이면 빈 목록. */
    public static <T> List<T> withoutNulls(Collection<T> values) {
        return values == null ? List.of() : values.stream().filter(Objects::nonNull).toList();
    }

    /** null 을 뺀 집합(순서 유지). 값이 null 이면 빈 집합. */
    public static <T> Set<T> withoutNullsSet(Collection<T> values) {
        return new LinkedHashSet<>(withoutNulls(values));
    }
}
