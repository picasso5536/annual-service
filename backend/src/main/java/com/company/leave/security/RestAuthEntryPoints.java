package com.company.leave.security;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/**
 * 인증/인가 실패 시 표준 JSON 에러 응답을 반환한다.
 */
@Component
@RequiredArgsConstructor
public class RestAuthEntryPoints {

    private final ObjectMapper objectMapper;

    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authException) ->
                write(response, ErrorCode.UNAUTHORIZED);
    }

    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, accessDeniedException) ->
                write(response, ErrorCode.FORBIDDEN);
    }

    /** 표준 JSON 오류 응답 작성(보안 필터에서 직접 응답할 때도 사용). */
    public void write(HttpServletResponse response, ErrorCode code) throws IOException {
        write(response, code, code.defaultMessage());
    }

    /** 표준 JSON 오류 응답을 기본 문구 대신 주어진 안내로 작성(예: 휴직 기간을 넣은 안내). */
    public void write(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(code.name(), message));
    }
}
