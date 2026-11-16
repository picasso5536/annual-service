package com.company.leave.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.backup.MaintenanceFilter;
import com.company.leave.license.LicenseEnforcementFilter;
import com.company.leave.security.EncodedPathRejectFilter;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.session.web.http.SessionRepositoryFilter;

/**
 * 세션·보안 필터 앞에서 도는 우리 필터 네 개의 순서({@link FilterOrders}, 2026-11-16 사용자 결정):
 * 인코딩 경로 거부 → 라이선스 → 점검 모드 → 요청 본문 제한. 예전에는 앞의 셋이 같은 순위라 셋 사이 순서가 정해져 있지 않았다
 * (docs/decisions/2026-11-10-fable-review.md D25).
 */
@DisplayName("서블릿 필터 순서")
class FilterOrdersTest {

    // 같은 순위가 다시 생기면 순서가 기동마다 달라질 수 있다. 네 필터가 정한 순서대로, 서로 다른 숫자인지 본다.
    @Test
    @DisplayName("인코딩 경로 거부 라이선스 점검 모드 요청 본문 제한 순서로 돈다")
    void runsInFixedOrder() {
        // given: 네 필터 클래스에 붙은 @Order 값
        List<Integer> orders = List.of(EncodedPathRejectFilter.class, LicenseEnforcementFilter.class,
                        MaintenanceFilter.class, RequestBodyLimitFilter.class).stream()
                .map(OrderUtils::getOrder)
                .toList();

        // then: 앞 필터의 숫자가 늘 더 작다(먼저 돈다)
        assertThat(orders).doesNotContainNull().isSortedAccordingTo(Integer::compare).doesNotHaveDuplicates();
        assertThat(orders).containsExactly(FilterOrders.ENCODED_PATH_REJECT, FilterOrders.LICENSE,
                FilterOrders.MAINTENANCE, FilterOrders.REQUEST_BODY_LIMIT);
    }

    // 점검 모드는 세션을 읽기 전에 503 을 줘야 하고, 본문 제한은 로그인 전 요청에도 걸려야 한다. 넷 다 세션 필터보다 앞이어야 한다.
    @Test
    @DisplayName("네 필터 모두 세션 필터보다 먼저 돈다")
    void allRunBeforeSessionFilter() {
        // when & then: 가장 늦은 요청 본문 제한도 Spring Session 필터 순위보다 작다
        assertThat(FilterOrders.REQUEST_BODY_LIMIT).isLessThan(SessionRepositoryFilter.DEFAULT_ORDER);
    }
}
