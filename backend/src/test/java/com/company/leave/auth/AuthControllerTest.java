package com.company.leave.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 인증 API 의 입력 검사와 서비스 위임. 세션·CSRF 쿠키 동작은 보안 필터가 필요해 여기서 다루지 않는다
 * (로그인·로그아웃 자체는 AuthServiceLoginTest·AuthServiceLogoutTest). DB는 기동하지 않는다.
 * 잘못된 입력은 서비스(DB 조회·비밀번호 비교·메일 발송)에 닿기 전에 400 으로 끝나야 한다.
 */
@DisplayName("인증 API")
class AuthControllerTest {
    // 공통 준비: @PreAuthorize 등 메서드 보안을 켜는 설정
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private AuthService authService;
    private PasswordResetService passwordResetService;
    private MockMvc mvc;

    // 공통 준비: 목 서비스로 컨트롤러만 띄우고, 실제 오류 응답 변환(GlobalExceptionHandler)을 붙인 MockMvc
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        authService = mock(AuthService.class);
        passwordResetService = mock(PasswordResetService.class);
        context.register(MethodSecurity.class);
        context.registerBean(AuthService.class, () -> authService);
        context.registerBean(PasswordResetService.class, () -> passwordResetService);
        context.registerBean(AuthController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(AuthController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 요청 본문의 아이디·비밀번호가 바뀌거나 빠지지 않고 그대로 서비스로 가는지 본다.
    @Test
    @DisplayName("로그인은 아이디와 비밀번호를 서비스에 넘긴다")
    void loginPassesIdAndPasswordToService() throws Exception {
        // when & then: 로그인 요청이 200 이다
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"user@company.com\",\"password\":\"secret123!\"}")).andExpect(status().isOk());
        // then: 보낸 아이디·비밀번호가 그대로 서비스에 넘어간다
        verify(authService).login(argThat(r -> r.email().equals("user@company.com")
                && r.password().equals("secret123!")), any(), any());
    }

    // 빈 값으로도 로그인 처리가 돌면 시도 횟수만 쌓이고 비밀번호 비교 비용이 든다. @Valid 가 빠지지 않았는지 본다.
    @Test
    @DisplayName("아이디나 비밀번호가 비면 400이고 로그인을 시도하지 않는다")
    void blankIdOrPasswordReturns400WithoutLoginAttempt() throws Exception {
        // when & then: 빈 아이디, 비밀번호 누락 모두 400 이다
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"\",\"password\":\"secret123!\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"user@company.com\"}")).andExpect(status().isBadRequest());
        // then: 서비스의 로그인은 한 번도 불리지 않는다
        verify(authService, never()).login(any(), any(), any());
    }

    // 로그아웃 처리(모든 기기 세션 종료 등)는 서비스가 맡는다. 컨트롤러가 그 호출을 빠뜨리지 않는지 본다.
    @Test
    @DisplayName("로그아웃은 서비스에 맡긴다")
    void logoutDelegatesToService() throws Exception {
        // when & then: 로그아웃 요청이 200 이다
        mvc.perform(post("/api/auth/logout")).andExpect(status().isOk());
        // then: 서비스의 로그아웃이 불린다
        verify(authService).logout(any(), any());
    }

    // 이메일 형식이 아닌 값은 메일을 보낼 수 없으니 서비스까지 가지 않는다. 맞으면 접속 IP 도 함께 넘겨 IP 한도를 적용한다.
    @Test
    @DisplayName("비밀번호 재설정 요청은 이메일 형식이 맞을 때만 서비스에 넘긴다")
    void resetRequestPassesToServiceOnlyForValidEmail() throws Exception {
        // when & then: 이메일 형식이 아니면 400 이고 서비스는 불리지 않는다
        mvc.perform(post("/api/auth/password-reset/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"not-an-email\"}")).andExpect(status().isBadRequest());
        verify(passwordResetService, never()).requestReset(anyString(), anyString());

        // when & then: 올바른 이메일이면 200 이고, 이메일과 접속 IP 가 서비스에 넘어간다
        mvc.perform(post("/api/auth/password-reset/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"user@company.com\"}")).andExpect(status().isOk());
        verify(passwordResetService).requestReset("user@company.com", "127.0.0.1");
    }

    // 명백히 잘못된 요청(8자 미만, 토큰 없음)은 링크 조회 전에 400 으로 끝낸다. 자세한 규칙 검사는 서비스(PasswordPolicy)가 한다.
    @Test
    @DisplayName("새 비밀번호가 8자 미만이거나 토큰이 없으면 400이다")
    void returns400ForShortNewPasswordOrMissingToken() throws Exception {
        // when & then: 7자 비밀번호, 토큰 누락 모두 400 이고 서비스는 불리지 않는다
        mvc.perform(post("/api/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"abc\",\"newPassword\":\"short1!\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"longenough1!\"}")).andExpect(status().isBadRequest());
        verify(passwordResetService, never()).confirm(anyString(), anyString());

        // when & then: 토큰과 충분히 긴 비밀번호면 200 이고 그대로 서비스에 넘어간다
        mvc.perform(post("/api/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"abc\",\"newPassword\":\"longenough1!\"}")).andExpect(status().isOk());
        verify(passwordResetService).confirm("abc", "longenough1!");
    }

    // 내 정보 조회 대상은 요청 값이 아니라 로그인한 본인이어야 한다(다른 사람 정보를 볼 수 없게).
    @Test
    @DisplayName("내 정보는 로그인한 본인 id로 조회한다")
    void meLooksUpLoggedInUserId() throws Exception {
        // given: 직원 ID 7 로 로그인한 상태
        Employee employee = Employee.builder().email("user@company.com").name("사용자")
                .role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 7L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));

        // when & then: 내 정보 요청이 200 이고, 서비스는 본인 ID 7 로 조회한다
        mvc.perform(get("/api/auth/me")).andExpect(status().isOk());
        verify(authService).me(7L);
    }
}
