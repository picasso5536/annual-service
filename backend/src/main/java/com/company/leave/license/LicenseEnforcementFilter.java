package com.company.leave.license;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.web.FilterOrders;
import com.company.leave.common.web.RequestPaths;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 라이선스 집행 필터. 라이선스가 유효하지 않으면(키 없음·위조·설치처 불일치·만료) 라이선스 상태 조회를 제외한 모든 API 를
 * 차단한다. 만료는 물을 때마다 오늘 날짜로 다시 보므로 서버가 켜져 있는 동안 만료일이 지나도 바로 막힌다({@link LicenseService}).
 * 인코딩 경로 거부 다음, 점검 모드·세션·보안 필터보다 먼저 돈다({@link FilterOrders}).
 */
@Order(FilterOrders.LICENSE)
@Component
@RequiredArgsConstructor
public class LicenseEnforcementFilter extends OncePerRequestFilter {

    private final LicenseService licenseService;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        String path = RequestPaths.of(request); // 디코딩한 경로(인코딩으로 검사를 피하지 못하게)
        boolean apiCall = path.startsWith("/api/");
        boolean whitelisted = path.startsWith("/api/license");

        if (apiCall && !whitelisted && !licenseService.valid()) {
            response.setStatus(ErrorCode.LICENSE_INVALID.status().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            String reason = licenseService.status().reason();
            objectMapper.writeValue(response.getWriter(),
                    ApiResponse.error(ErrorCode.LICENSE_INVALID.name(),
                            "라이선스가 유효하지 않습니다: " + reason));
            return;
        }
        filterChain.doFilter(request, response);
    }
}
