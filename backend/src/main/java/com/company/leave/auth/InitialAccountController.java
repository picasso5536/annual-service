package com.company.leave.auth;

import com.company.leave.auth.dto.InitialAccountRequest;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 처음 관리 계정의 첫 로그인 변경(2026-11-12). 로그아웃처럼 세션을 끝내는 요청이라 인증 API(/api/auth) 아래에 둔다.
 * 로그인이 필요하다(SecurityConfig 의 공개 경로가 아니다). 관리 전용 계정만 SYSTEM_ADMIN 이다.
 */
@Tag(name = "Auth", description = "인증")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class InitialAccountController {

    private final InitialAccountService initialAccountService;

    @Operation(summary = "처음 관리 계정 아이디·비밀번호 변경",
            description = "처음 설치한 관리 전용 계정(아이디 admin)이 첫 로그인 때 아이디와 비밀번호를 함께 바꾼다. "
                    + "새 아이디는 admin 을 쓸 수 없고(대소문자 무시) 다른 사용자와 겹치면 안 된다. "
                    + "성공하면 그 사람의 모든 세션을 끝내므로 새 아이디로 다시 로그인한다.")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @PostMapping("/initial-account")
    public ApiResponse<Void> changeInitialAccount(@Valid @RequestBody InitialAccountRequest req,
                                                  HttpServletRequest request, HttpServletResponse response) {
        initialAccountService.change(SecurityUtils.currentEmployeeId(), req, request, response);
        return ApiResponse.ok();
    }
}
