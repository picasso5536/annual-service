package com.company.leave.common.web;

import org.springframework.data.domain.PageRequest;

/**
 * 목록 API 의 page·size 를 안전한 범위로 맞춘다. page 를 아주 크게 주면(예: 2147483647) 건너뛸 행 수(page × size)가
 * int 를 넘어 500 이 났다(2026-10-21 오류 분석 M6). 그만큼 뒤 페이지는 어차피 비어 있으므로 상한으로 줄여 빈 페이지를 준다.
 */
public final class PageRequests {

    /** page 상한. 가장 큰 size(1000)와 곱해도 int 안이다 */
    public static final int MAX_PAGE = 100_000;

    private PageRequests() {
    }

    /** 0 ~ {@link #MAX_PAGE}. */
    public static int page(int page) {
        return Math.min(Math.max(page, 0), MAX_PAGE);
    }

    /** 1 ~ maxSize. */
    public static int size(int size, int maxSize) {
        return Math.min(Math.max(size, 1), maxSize);
    }

    public static PageRequest of(int page, int size, int maxSize) {
        return PageRequest.of(page(page), size(size, maxSize));
    }
}
