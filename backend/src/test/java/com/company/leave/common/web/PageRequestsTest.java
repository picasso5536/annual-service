package com.company.leave.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

/**
 * 목록 API 의 page·size 범위. 아주 큰 page 는 건너뛸 행 수가 int 를 넘어 500 이 났다(2026-10-21 오류 분석 M6).
 *
 * <p>BUG-M6: page 는 0~100000 으로 맞춘다(그만큼 뒤 페이지는 빈 목록). 대상: 이벤트 로그·사용자·내 휴가·휴가 목록.
 */
@DisplayName("목록 페이지 범위")
class PageRequestsTest {

    // 가장 나쁜 경우(가장 큰 page × 가장 큰 size)에도 건너뛸 행 수가 int 안에 들어와야 한다.
    @Test
    @DisplayName("아주 큰 페이지 번호는 상한으로 줄여 건너뛸 행 수가 넘치지 않는다")
    void clampsHugePageNumberSoOffsetDoesNotOverflow() {
        // when: int 최댓값 page, 크기 1000
        PageRequest request = PageRequests.of(Integer.MAX_VALUE, 1000, 1000);

        // then: page 는 상한으로 줄고, 건너뛸 행 수는 int 최댓값보다 작다
        assertThat(request.getPageNumber()).isEqualTo(PageRequests.MAX_PAGE);
        assertThat(request.getOffset()).isEqualTo((long) PageRequests.MAX_PAGE * 1000).isLessThan(Integer.MAX_VALUE);
    }

    // 음수 page·size 0 은 Spring 이 예외(500)를 낸다. 거절 대신 가까운 정상 값으로 맞추고, 정상 값은 그대로 둔다.
    @Test
    @DisplayName("음수 페이지는 첫 페이지 크기는 1부터 상한까지다")
    void negativePageBecomesFirstAndSizeIsClampedToRange() {
        // when & then: page -5 → 0, size 0 → 1, size 500(상한 100) → 100, 정상 값은 그대로
        assertThat(PageRequests.page(-5)).isZero();
        assertThat(PageRequests.size(0, 100)).isEqualTo(1);
        assertThat(PageRequests.size(500, 100)).isEqualTo(100);
        assertThat(PageRequests.of(3, 20, 100)).isEqualTo(PageRequest.of(3, 20));
    }
}
