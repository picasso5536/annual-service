package com.company.leave.common.web;

import org.springframework.core.Ordered;

/**
 * 세션·보안 필터보다 앞에서 도는 우리 서블릿 필터 네 개의 순서(2026-11-16 사용자 결정). 숫자가 작을수록 먼저 돈다.
 * 예전에는 앞의 셋이 모두 {@link Ordered#HIGHEST_PRECEDENCE} 라 셋 사이 순서가 정해져 있지 않았다.
 * <ol>
 *   <li>{@link #ENCODED_PATH_REJECT} 인코딩 경로 거부({@code security/EncodedPathRejectFilter}): 다른 필터가 경로를 보기 전에
 *       {@code /%61pi/...} 같은 우회 시도를 400 으로 끝낸다</li>
 *   <li>{@link #LICENSE} 라이선스 집행({@code license/LicenseEnforcementFilter}): 라이선스가 없거나 만료되면 상태 조회 말고는 막는다</li>
 *   <li>{@link #MAINTENANCE} 점검 모드({@code backup/MaintenanceFilter}): 복원 중이면 503. 세션을 읽기 전이어야 한다</li>
 *   <li>{@link #REQUEST_BODY_LIMIT} 요청 본문 1MB 제한({@link RequestBodyLimitFilter}): 로그인 전 요청에도 걸리게 세션·보안 필터 앞</li>
 * </ol>
 * 넷 모두 Spring Session 의 세션 필터({@code SessionRepositoryFilter.DEFAULT_ORDER} = {@code Integer.MIN_VALUE + 50})와
 * Spring Security 필터 체인(-100)보다 앞이다. 계정 상태 필터(AccountStateFilter)는 보안 체인 안에 있어 이 숫자와 상관없다.
 */
public final class FilterOrders {

    public static final int ENCODED_PATH_REJECT = Ordered.HIGHEST_PRECEDENCE;
    public static final int LICENSE = Ordered.HIGHEST_PRECEDENCE + 1;
    public static final int MAINTENANCE = Ordered.HIGHEST_PRECEDENCE + 2;
    public static final int REQUEST_BODY_LIMIT = Ordered.HIGHEST_PRECEDENCE + 3;

    private FilterOrders() {
    }
}
