package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.MeResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.security.UserPrincipal;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * AuthService#logout, #me 단위 테스트. (로그인은 AuthServiceLoginTest)
 * 지키는 규칙: 로그아웃 버튼은 그 사람의 모든 기기 세션을 끊고(developer-guide 3장), 자동 로그아웃(10분 입력 없음)은
 * 이 브라우저 세션만 끝낸다(developer-guide 2장). 내 정보(/api/auth/me)는 화면의 자동 로그아웃 시간도 함께 알려 준다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService 로그아웃·내 정보")
class AuthServiceLogoutTest {

    // 공통 준비: 로그인한 직원의 ID
    private static final long EMPLOYEE_ID = 42L;

    @Mock
    private AuthenticationManager authenticationManager;
    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private LoginAttemptService loginAttemptService;
    @Mock
    private SecurityContextRepository securityContextRepository;
    @Mock
    private SessionTerminator sessionTerminator;

    private AuthService authService;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    // 공통 준비: 목으로 만든 서비스(BCrypt 비용 4로 빠르게)와 로그아웃 요청·빈 응답
    @BeforeEach
    void setUp() {
        authService = new AuthService(authenticationManager, employeeRepository, auditService,
                loginAttemptService, securityContextRepository, CookieCsrfTokenRepository.withHttpOnlyFalse(),
                sessionTerminator, new BCryptPasswordEncoder(4));
        request = new MockHttpServletRequest("POST", "/api/auth/logout");
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 이 브라우저의 세션과 인증 정보가 남으면 로그아웃 뒤에도 같은 요청 처리 안에서 로그인 사용자로 보인다.
    @Test
    @DisplayName("로그아웃하면 현재 세션을 폐기하고 인증 정보를 비운다")
    void logoutInvalidatesSessionAndClearsAuthentication() {
        // given: 세션이 있는 로그인 상태
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);
        signedInAs(employee(false));

        // when: 로그아웃한다
        authService.logout(request, response);

        // then: 세션이 무효가 되고 인증 정보가 비워진다
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    // 로그아웃 버튼은 휴대폰 등 다른 기기 로그인까지 끊는 것이 정한 동작이다(자동 로그아웃과 다름).
    @Test
    @DisplayName("로그아웃하면 그 사람의 모든 기기 세션을 끊는다")
    void logoutEndsAllSessionsOfUser() {
        // given: 로그인 상태
        signedInAs(employee(false));

        // when: 로그아웃한다
        authService.logout(request, response);

        // then: 그 직원의 세션을 모두 끊는다
        verify(sessionTerminator).terminateAll(EMPLOYEE_ID);
    }

    // 로그아웃 뒤 남은 CSRF 토큰을 다음 사람이 이어 쓰지 않게 지운다.
    @Test
    @DisplayName("로그아웃하면 CSRF 토큰 쿠키를 삭제한다")
    void logoutDeletesCsrfTokenCookie() {
        // given: CSRF 쿠키가 있는 로그인 상태
        request.setCookies(new Cookie("XSRF-TOKEN", "token"));
        signedInAs(employee(false));

        // when: 로그아웃한다
        authService.logout(request, response);

        // then: 응답에 XSRF-TOKEN 삭제 쿠키(Max-Age=0)가 있다
        Cookie csrfCookie = response.getCookie("XSRF-TOKEN");
        assertThat(csrfCookie).isNotNull();
        assertThat(csrfCookie.getMaxAge()).isZero();
    }

    // 인증 API(/api/auth/*)는 공통 감사 기록(AuditAspect) 대신 AuthService 가 직접 남긴다. 여기서 빠지면 로그아웃이 이벤트 로그에 없다.
    @Test
    @DisplayName("로그인 사용자의 로그아웃은 감사 로그를 남긴다")
    void logoutOfSignedInUserIsAudited() {
        // given: 로그인 상태
        signedInAs(employee(false));

        // when: 로그아웃한다
        authService.logout(request, response);

        // then: 그 직원 ID·이름으로 LOGOUT 기록을 남긴다
        verify(auditService).record(eq(EMPLOYEE_ID), eq("테스트사원"), eq("LOGOUT"), eq("auth"), isNull(),
                anyString(), eq(true));
    }

    // 이미 끊긴 화면에서 로그아웃을 눌러도 500 이 나면 안 되고, 누구인지 모르는 기록을 남겨서도 안 된다.
    @Test
    @DisplayName("로그인하지 않은 상태로 로그아웃해도 오류 없이 끝나고 감사 로그는 남기지 않는다")
    void anonymousLogoutSucceedsWithoutAudit() {
        // given: 세션은 있지만 인증 정보가 없다
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);

        // when: 로그아웃한다
        authService.logout(request, response);

        // then: 세션은 무효가 되고, 감사 기록·세션 일괄 종료는 없다
        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(auditService, sessionTerminator);
    }

    // 자리를 비운 PC 때문에 휴대폰 등 다른 기기에서 쓰던 로그인까지 끊으면 안 된다(developer-guide 2장).
    @Test
    @DisplayName("자동 로그아웃은 이 브라우저의 세션만 끝내고 다른 기기 로그인은 남긴다")
    void idleLogoutEndsOnlyThisBrowserSession() {
        // given: 세션·CSRF 쿠키가 있는 로그인 상태
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);
        request.setCookies(new Cookie("XSRF-TOKEN", "token"));
        signedInAs(employee(false));

        // when: 자동 로그아웃한다
        authService.idleLogout(request, response);

        // then: 이 브라우저 세션·인증·CSRF 쿠키만 지우고, 다른 기기 세션은 건드리지 않는다
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getCookie("XSRF-TOKEN").getMaxAge()).isZero();
        verify(sessionTerminator).sessionEnded(EMPLOYEE_ID, session.getId());
        verifyNoMoreInteractions(sessionTerminator);
        // then: 자동 로그아웃 사유(10분)가 담긴 기록을 남긴다
        verify(auditService).record(eq(EMPLOYEE_ID), eq("테스트사원"), eq("LOGOUT"), eq("auth"), isNull(),
                eq("자동 로그아웃(10분 동안 사용 없음)"), eq(true));
    }

    // 보안 점검 L10: 세션을 지워도 이 브라우저가 열어 둔 실시간 연결이 최대 30분 남아 신호를 계속 받았다.
    @Test
    @DisplayName("자동 로그아웃하면 이 세션으로 연 실시간 연결을 닫게 한다")
    void idleLogoutClosesRealtimeConnectionsOfSession() {
        // given: 세션 ID 가 "idle-1" 인 로그인 상태
        MockHttpSession session = new MockHttpSession(null, "idle-1");
        request.setSession(session);
        signedInAs(employee(false));

        // when: 자동 로그아웃한다
        authService.idleLogout(request, response);

        // then: 그 직원의 "idle-1" 세션 연결만 닫도록 알린다(모든 기기 종료는 하지 않는다)
        verify(sessionTerminator).sessionEnded(EMPLOYEE_ID, "idle-1");
        verify(sessionTerminator, never()).terminateAll(any());
    }

    // 서버 세션이 먼저 만료된 뒤 화면 타이머가 자동 로그아웃을 보내는 경우가 흔하다. 이때 오류 없이 끝나야 한다.
    @Test
    @DisplayName("이미 세션이 끝난 뒤의 자동 로그아웃은 오류 없이 끝나고 감사 로그는 남기지 않는다")
    void idleLogoutAfterSessionEndedSucceedsWithoutAudit() {
        // when: 로그인 정보 없이 자동 로그아웃한다
        authService.idleLogout(request, response);

        // then: 감사 기록·세션 종료가 없다
        verifyNoInteractions(auditService, sessionTerminator);
    }

    // 화면은 이 응답으로 첫 로그인 비밀번호 변경 화면 이동과 자동 로그아웃 타이머를 정한다.
    @Test
    @DisplayName("내 정보는 직원 ID로 조회하고 입사일과 비밀번호 변경 필요 여부를 포함한다")
    void meLoadsByEmployeeIdWithHireDateAndPasswordChangeFlag() {
        // given: 비밀번호 변경이 필요한 팀장 직원
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee(true)));

        // when: 내 정보를 조회한다
        MeResponse me = authService.me(EMPLOYEE_ID);

        // then: ID·연락처·입사일·역할·비밀번호 변경 필요·자동 로그아웃 시간(600초)이 담긴다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
        assertThat(me.phone()).isEqualTo("010-1234-5678");
        assertThat(me.hireDate()).isEqualTo(LocalDate.of(2021, 7, 5));
        assertThat(me.role()).isEqualTo(Role.TEAM_LEAD);
        assertThat(me.passwordChangeRequired()).isTrue();
        assertThat(me.idleTimeoutSeconds()).isEqualTo(10 * 60);
    }

    // 세션은 남았는데 직원 행이 없는 경우(복원 등) NullPointerException(500)이 아니라 정해진 오류로 끝나야 한다.
    @Test
    @DisplayName("내 정보 조회 시 직원이 없으면 직원 없음 오류를 낸다")
    void meThrowsEmployeeNotFoundWhenMissing() {
        // given: 그 ID 의 직원이 없다
        when(employeeRepository.findById(any())).thenReturn(Optional.empty());

        // when & then: EMPLOYEE_NOT_FOUND 로 거부된다
        assertThatThrownBy(() -> authService.me(EMPLOYEE_ID))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    // --- 테스트 데이터 ---

    // 재직 중인 팀장 직원(ID 42, 이름 "테스트사원", 입사 2021-07-05)을 만든다. 필요하면 비밀번호 변경 요구를 건다
    private Employee employee(boolean passwordChangeRequired) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash("$2a$10$hash")
                .name("테스트사원")
                .phone("010-1234-5678")
                .hireDate(LocalDate.of(2021, 7, 5))
                .status(EmployeeStatus.ACTIVE)
                .role(Role.TEAM_LEAD)
                .build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        if (passwordChangeRequired) {
            employee.requirePasswordChange();
        }
        return employee;
    }

    // 그 직원으로 로그인한 것처럼 SecurityContext 에 인증 정보를 넣는다
    private void signedInAs(Employee employee) {
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }
}
