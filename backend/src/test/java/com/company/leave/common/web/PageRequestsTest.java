package com.company.leave.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

/**
 * 목록 API 의 page·size 범위. 아주 큰 page 는 건너뛸 행 수가 int 를 넘어 500 이 났다(2026-10-21 오류 분석 M6).
 */
@DisplayName("목록 페이지 범위")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PageRequestsTest {

    @Test
    void 아주_큰_페이지_번호는_상한으로_줄여_건너뛸_행_수가_넘치지_않는다() {
        PageRequest request = PageRequests.of(Integer.MAX_VALUE, 1000, 1000);

        assertThat(request.getPageNumber()).isEqualTo(PageRequests.MAX_PAGE);
        assertThat(request.getOffset()).isEqualTo((long) PageRequests.MAX_PAGE * 1000).isLessThan(Integer.MAX_VALUE);
    }

    @Test
    void 음수_페이지는_첫_페이지_크기는_1부터_상한까지다() {
        assertThat(PageRequests.page(-5)).isZero();
        assertThat(PageRequests.size(0, 100)).isEqualTo(1);
        assertThat(PageRequests.size(500, 100)).isEqualTo(100);
        assertThat(PageRequests.of(3, 20, 100)).isEqualTo(PageRequest.of(3, 20));
    }
}
