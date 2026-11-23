package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.audit.AuditLogRepository;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.LoginRequest;
import com.company.leave.auth.dto.MeResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.security.UserPrincipal;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionOperations;

/**
 * AuthService#login 단위 테스트.
 * 인증·저장소·감사 로그는 목(mock)으로 대체하고, 세션 처리(ID 재발급·인덱스·CSRF 폐기)는
 * MockHttpServletRequest/Response 로 확인한다.
 * 지키는 규칙: 서버 세션 로그인(세션 고정 방지·CSRF 토큰 교체, developer-guide 1장), IP 기준 시도 제한과 차단 기록 한 번
 * (developer-guide 4장, SEC-M1·SEC-L6), 로그인 실패 기록의 아이디 가리기·@ 뒤 가리기·제어 문자 제거(SEC-L8),
 * 퇴사 계정도 비밀번호 비교를 한 번 해 응답 시간 맞추기(2026-10-13 보안 점검, developer-guide 5장),
 * 이벤트 로그 저장이 실패해도 로그인은 진행(2026-11-23 정적 점검 L1).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService 로그인")
class AuthServiceLoginTest {

    // 공통 준비: 로그인할 직원의 이메일·접속 IP·비밀번호·직원 ID
    private static final String EMAIL = "user@company.com";

    private static final String IP = "10.0.0.7";
    private static final String PASSWORD = "password1234!";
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
    @Mock
    private PasswordEncoder passwordEncoder;
    /** 쿠키만 다루는 순수 객체라 목 대신 운영과 같은 설정의 실제 저장소 사용. */
    private final CsrfTokenRepository csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();

    private AuthService authService;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    // 공통 준비: 목으로 만든 서비스와 접속 IP 가 정해진 로그인 요청·빈 응답
    @BeforeEach
    void setUp() {
        authService = new AuthService(authenticationManager, employeeRepository, auditService,
                loginAttemptService, securityContextRepository, csrfTokenRepository,
                sessionTerminator, passwordEncoder);
        request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr(IP);
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 커스텀 JSON 로그인이라 Spring Security 6 이상은 인증 정보를 세션에 자동 저장하지 않는다. 직접 저장하지 않으면 다음 요청이 로그인 안 된 상태가 된다.
    @Test
    @DisplayName("성공하면 사용자 정보를 반환하고 인증 정보를 세션 저장소에 명시적으로 저장한다")
    void successReturnsUserAndSavesAuthToSessionRepository() {
        // given: 인증에 성공하는 재직 직원
        Authentication authenticated = givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        MeResponse me = authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 내 정보(ID·이메일·역할)를 돌려준다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
        assertThat(me.email()).isEqualTo(EMAIL);
        assertThat(me.role()).isEqualTo(Role.EMPLOYEE);

        // then: 인증 정보를 세션 저장소에 저장하고, 실패 횟수를 되돌리고, 성공 감사 기록을 남긴다
        ArgumentCaptor<SecurityContext> saved = ArgumentCaptor.forClass(SecurityContext.class);
        verify(securityContextRepository).saveContext(saved.capture(), eq(request), eq(response));
        assertThat(saved.getValue().getAuthentication()).isSameAs(authenticated);
        verify(loginAttemptService).loginSucceeded(IP, EMAIL);
        verify(auditService).record(eq(EMPLOYEE_ID), anyString(), eq("LOGIN"), eq("auth"), isNull(),
                anyString(), eq(true));
    }

    // 2026-11-23 정적 점검 L1: 올해 이벤트 로그 칸이 없으면 "로그인 성공" 기록 저장이 실패한다. 예전에는 그 예외가 올라와
    // 세션을 만들기 전에 로그인이 500 으로 끝났다(시스템 관리자도 못 들어옴). 기록이 실패해도 로그인은 끝까지 진행해야 한다
    @Test
    @DisplayName("이벤트 로그 저장이 실패해도 로그인은 성공하고 세션에 인증 정보를 저장한다")
    void loginSucceedsWhenAuditLogSaveFails() {
        // given: 저장할 때마다 "칸 없음" DB 오류가 나는 실제 기록 서비스
        AuditLogRepository failingRepository = mock(AuditLogRepository.class);
        when(failingRepository.save(any())).thenThrow(
                new DataIntegrityViolationException("no partition of relation \"audit_logs\" found for row"));
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AuthService withFailingAudit = new AuthService(authenticationManager, employeeRepository,
                new AuditService(failingRepository, mock(EmployeeRepository.class), txManager),
                loginAttemptService, securityContextRepository, csrfTokenRepository, sessionTerminator, passwordEncoder);
        // given: 인증에 성공하는 재직 직원
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        MeResponse me = withFailingAudit.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 내 정보를 돌려주고 인증 정보를 세션 저장소에 저장했다. 기록 저장은 시도했다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
        verify(securityContextRepository).saveContext(any(), eq(request), eq(response));
        verify(failingRepository).save(any());
    }

    // 비밀번호 비교는 직접 하지 않고 Spring Security(BCrypt·계정 상태 검사)에 맡겨야 한다. 입력값이 그대로 전달되는지 본다.
    @Test
    @DisplayName("인증은 이메일과 비밀번호를 담은 미인증 토큰으로 AuthenticationManager에 위임한다")
    void delegatesToAuthenticationManagerWithUnauthenticatedToken() {
        // given: 인증에 성공하는 재직 직원
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 입력한 이메일·비밀번호를 담은 "아직 인증 안 됨" 토큰으로 인증을 요청했다
        ArgumentCaptor<Authentication> attempt = ArgumentCaptor.forClass(Authentication.class);
        verify(authenticationManager).authenticate(attempt.capture());
        assertThat(attempt.getValue().isAuthenticated()).isFalse();
        assertThat(attempt.getValue().getName()).isEqualTo(EMAIL);
        assertThat(attempt.getValue().getCredentials()).isEqualTo(PASSWORD);
    }

    // 퇴사·비밀번호 재설정 때 그 사람의 세션을 모두 찾아 지우는 기준이 이 인덱스다. 이메일은 바뀔 수 있어 직원 ID 로 둔다.
    @Test
    @DisplayName("세션의 사용자별 조회 인덱스를 이메일이 아닌 직원 ID로 기록한다")
    void recordsSessionPrincipalIndexAsEmployeeIdNotEmail() {
        // given: 인증에 성공하는 재직 직원
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 세션이 생기고, 사용자별 조회 인덱스 값이 직원 ID 문자열이다
        assertThat(request.getSession(false)).isNotNull();
        assertThat(request.getSession(false)
                .getAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME))
                .isEqualTo(String.valueOf(EMPLOYEE_ID));
    }

    // 로그인 전에 받은 CSRF 토큰을 계속 쓰게 두면 로그인 전에 알려진 토큰으로 요청을 위조할 수 있다.
    @Test
    @DisplayName("로그인하면 기존 CSRF 토큰을 폐기한다")
    void loginDiscardsExistingCsrfToken() {
        // given: 로그인 전 CSRF 쿠키가 있다
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));
        request.setCookies(new Cookie("XSRF-TOKEN", "old-token"));

        // when: 로그인한다
        authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 쿠키 삭제(Max-Age=0) → 프론트가 GET /api/auth/csrf 로 새 토큰을 다시 받음
        Cookie csrfCookie = response.getCookie("XSRF-TOKEN");
        assertThat(csrfCookie).isNotNull();
        assertThat(csrfCookie.getMaxAge()).isZero();
    }

    // 화면의 자동 로그아웃 타이머는 서버 세션 만료(SESSION_TIMEOUT, 기본 10분)와 같은 값을 써야 한다(developer-guide 2장).
    // 기본값(10분)으로만 보면 설정을 무시하고 10분을 박아 넣어도 통과하므로, 기본이 아닌 15분을 설정해 그 값이 나오는지 본다.
    @Test
    @DisplayName("로그인 응답에 설정한 세션 만료 시간을 자동 로그아웃 시간으로 담는다")
    void loginResponseIncludesIdleTimeout() {
        // given: 세션 만료(SESSION_TIMEOUT)를 15분으로 설정한 서비스, 인증에 성공하는 재직 직원
        authService = new AuthService(authenticationManager, employeeRepository, auditService,
                loginAttemptService, securityContextRepository, csrfTokenRepository,
                sessionTerminator, passwordEncoder, Duration.ofMinutes(15), TransactionOperations.withoutTransaction(),
                AbsenceStatusLookup.none());
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        MeResponse me = authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 응답에 900초(15분)가 담기고, "로그인 성공" 감사 기록이 남는다
        assertThat(me.idleTimeoutSeconds()).isEqualTo(15 * 60);
        verify(auditService).record(eq(EMPLOYEE_ID), anyString(), eq("LOGIN"), eq("auth"), isNull(),
                eq("로그인 성공"), eq(true));
    }

    // 공격자가 미리 심어 둔 세션 ID 로 피해자가 로그인하면 공격자가 그 로그인을 이어 쓸 수 있다(세션 고정 공격).
    // 또 세션 ID 만 바꾸면 앞사람 세션의 속성이 새 로그인에 그대로 넘어온다. 공용 PC 에서 다른 사람 정보가 섞이지 않게
    // 로그인 전 세션은 통째로 버리고 새 세션(새 ID)을 만든다.
    @Test
    @DisplayName("같은 브라우저에 앞사람 세션이 남아 있으면 버리고 새 ID 의 세션을 만든다")
    void replacesPreviousUsersSessionInSameBrowser() {
        // given: 공용 PC: 앞사람이 쓰던 세션이 남아 있다
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));
        MockHttpSession previousSession = new MockHttpSession();
        previousSession.setAttribute("앞사람_속성", "x");
        request.setSession(previousSession);
        String before = previousSession.getId();

        // when: 다른 사람이 로그인한다
        authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 앞사람 세션은 무효가 되고, 새 세션은 ID 가 다르며 앞사람 속성이 없다
        assertThat(previousSession.isInvalid()).isTrue();
        assertThat(request.getSession(false)).isNotSameAs(previousSession);
        assertThat(request.getSession(false).getId()).isNotEqualTo(before);
        assertThat(request.getSession(false).getAttribute("앞사람_속성")).isNull();
    }

    // 틀린 로그인은 세션을 만들지 않고, 시도 횟수에 남고, 누구 계정에 대한 시도인지 이벤트 로그에 남아야 한다(직원에게 연결하지는 않음).
    @Test
    @DisplayName("비밀번호가 틀리면 인증 실패로 처리하고 실패 횟수를 기록하며 세션을 만들지 않는다")
    void wrongPasswordFailsRecordsAttemptAndCreatesNoSession() {
        // given: 비밀번호가 틀려 인증이 실패하는 재직 직원 계정
        when(authenticationManager.authenticate(any()))
                .thenThrow(new BadCredentialsException("bad"));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));

        // when & then: INVALID_CREDENTIALS 로 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS));

        // then: 비교 전에 실패로 먼저 셌고(tryAcquire), 틀렸으니 되돌리지 않는다
        verify(loginAttemptService).tryAcquire(IP, EMAIL);
        verify(loginAttemptService, never()).loginSucceeded(anyString(), anyString());
        verify(securityContextRepository, never()).saveContext(any(), any(), any());
        assertThat(request.getSession(false)).isNull();
        // then: 처리자(직원 ID)는 비우고, 시도한 계정의 직원 ID 는 대상 ID 로 남긴다(이벤트 로그에서 그 직원 이름으로 찾게)
        verify(auditService).record(isNull(), eq("테스트사원 (" + EMAIL + ")"), eq("LOGIN"), eq("auth"), eq(String.valueOf(EMPLOYEE_ID)),
                eq("로그인 실패: 테스트사원 계정 · IP " + IP), eq(false));
    }

    // 사용자가 몇 번 남았는지 알아야 막히기 전에 멈출 수 있다(2026-10-22 사용자 요청: "(1 / 5)" 표시).
    @Test
    @DisplayName("틀린 로그인 안내에 이 PC의 실패 횟수를 붙인다")
    void failureMessageShowsThisIpFailureCount() {
        // given: 이 PC 에서 이번까지 2번 틀렸다
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        when(loginAttemptService.failures(IP)).thenReturn(2);

        // when & then: 기본 안내 뒤에 "(2 / 5)"가 붙는다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .hasMessage("이메일 또는 비밀번호가 올바르지 않습니다. (2 / 5)");
    }

    // 다섯 번째로 틀린 순간 막히므로, 그때부터 차단 중과 같은 안내를 보여야 다음 시도에 놀라지 않는다(2026-10-22 사용자 요청).
    // 차단 시간은 안내에 넣지 않는다(2026-11-09 사용자 결정, 안내서에 적는다).
    @Test
    @DisplayName("다섯 번째로 틀리면 차단 중과 같은 안내를 보인다")
    void fifthFailureShowsSameMessageAsWhileBlocked() {
        // given: 이번이 5번째 실패다
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        when(loginAttemptService.failures(IP)).thenReturn(5);

        // when & then: 차단 중 안내와 같은 문장(시간 없음)
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .hasMessage("로그인 시도가 너무 많습니다. 나중에 다시 시도해주세요.");
    }

    // 퇴사 계정은 Spring 이 비밀번호 비교 없이 바로 끝내 응답이 눈에 띄게 빠르다. 그 시간 차이로 "있었던 계정"을 가려내지 못하게 한다.
    @Test
    @DisplayName("퇴사자 계정도 비밀번호 비교를 한 번 거쳐 다른 실패와 응답 시간이 같다")
    void resignedAccountStillComparesPasswordForEqualTiming() {
        // given: Spring 은 비활성 계정을 비밀번호 비교 전에 DisabledException 으로 끝낸다
        when(authenticationManager.authenticate(any())).thenThrow(new DisabledException("disabled"));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.RESIGNED)));

        // when & then: 일반 실패와 같은 INVALID_CREDENTIALS 로 거부된다(퇴사 여부를 알리지 않음)
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS));

        // then: 시간 맞추기용 비밀번호 비교를 한 번 한다
        verify(passwordEncoder).matches(eq("wrong!"), any());
    }

    // 이미 BCrypt 비교를 거친 실패에서 한 번 더 비교하면 틀린 로그인만 두 배로 느려지고 서버 부하만 는다.
    @Test
    @DisplayName("비밀번호가 틀린 실패는 이미 비교를 거쳤으므로 다시 비교하지 않는다")
    void wrongPasswordFailureIsNotComparedAgain() {
        // given: 비밀번호가 틀려 실패하는 재직 직원 계정
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));

        // when & then: 로그인이 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .isInstanceOf(BusinessException.class);

        // then: 시간 맞추기용 추가 비교는 하지 않는다
        verify(passwordEncoder, never()).matches(any(), any());
    }

    // 아이디 칸에 비밀번호를 잘못 넣는 실수가 흔해, 없는 아이디를 그대로 남기면 평문 비밀번호가 이벤트 로그에 남는다.
    @Test
    @DisplayName("없는 아이디로 실패하면 이벤트 로그에 앞 두 글자만 남긴다")
    void unknownIdIsLoggedWithFirstTwoCharsOnly() {
        // given: 인증이 실패하고, 입력한 아이디의 계정은 없다
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        // when & then: 아이디 칸에 비밀번호를 잘못 넣은 경우 로그인이 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest("MySecret123!", "x"), request, response))
                .isInstanceOf(BusinessException.class);

        // then: 사용자 칸·내용 모두 앞 두 글자 + "***"만 남는다
        verify(auditService).record(isNull(), eq("My*** (존재하지 않는 아이디)"), eq("LOGIN"), eq("auth"), isNull(),
                eq("로그인 실패: My*** (존재하지 않는 아이디) · IP " + IP), eq(false));
    }

    // --- 없는 아이디의 @ 뒤, 제어 문자(보안 점검 L8) ---

    // 예전에는 @ 뒤를 그대로 붙여 비밀번호 뒷부분이 남거나("Sp***@2026!") "x@ 관리자가 승인함" 같은 글로 기록을 꾸밀 수 있었다(SEC-L8).
    @Test
    @DisplayName("없는 아이디에 골뱅이가 있으면 뒤쪽도 가린다")
    void unknownIdWithAtSignMasksDomainToo() {
        // when & then: 직원 도메인이 아닌 @ 뒤, 꾸민 글, @ 가 두 개인 값 모두 "***"로 가린다
        assertThat(authService.loginIdForLog("nobody@gmail.com").actor()).isEqualTo("no***@***");
        assertThat(authService.loginIdForLog("x@ 관리자가 승인함").actor()).isEqualTo("x***@***");
        assertThat(authService.loginIdForLog("a@b@company.com").actor()).isEqualTo("a***@***");
    }

    // 직원 도메인까지 가리면 오타로 실패한 직원 시도인지 알아볼 수 없다. 실제로 직원 이메일에 쓰는 도메인만 남긴다.
    @Test
    @DisplayName("직원 이메일에 쓰는 회사 도메인이면 뒤쪽은 그대로 둔다")
    void keepsDomainWhenItIsCompanyEmailDomain() {
        // given: company.com 으로 끝나는 직원 이메일이 DB 에 있다
        when(employeeRepository.existsByEmailEndingWithIgnoreCase("@company.com")).thenReturn(true);

        // when & then: 사용자 칸·내용 모두 앞 두 글자만 가리고 도메인은 그대로 남는다
        assertThat(authService.loginIdForLog("nobody@company.com").actor()).isEqualTo("no***@company.com");
        assertThat(authService.loginIdForLog("nobody@company.com").label()).isEqualTo("no***@company.com");
        assertThat(authService.loginIdForLog("nobody@company.com").accountId()).isNull();
    }

    // 도메인 모양이 아닌 값(비밀번호 등)은 DB 에 묻지도 않고 가려, 쓸데없는 조회와 노출을 함께 막는다.
    @Test
    @DisplayName("비밀번호처럼 생긴 값은 골뱅이 앞뒤를 모두 가리고 도메인 조회도 하지 않는다")
    void passwordLikeValueMasksBothSidesWithoutDomainLookup() {
        // given: 인증이 실패한다
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        // when & then: 아이디 칸에 "Spring@2026!" 을 넣은 로그인이 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest("Spring@2026!", "x"), request, response))
                .isInstanceOf(BusinessException.class);

        // then: @ 앞뒤 모두 가린 "Sp***@***"로 기록된다
        verify(auditService).record(isNull(), eq("Sp***@***"), eq("LOGIN"), eq("auth"), isNull(),
                eq("로그인 실패: Sp***@*** · IP " + IP), eq(false));
        // then: 도메인에 쓸 수 없는 글자(!)가 있으면 회사 도메인인지 묻지도 않는다
        verify(employeeRepository, never()).existsByEmailEndingWithIgnoreCase(anyString());
    }

    // 도메인 정규식의 반복 그룹은 입력이 아주 길면 스택을 깊게 쓴다(SonarQube 2026-10-29). 100자 넘는 값은 정규식 전에 길이로 거른다.
    @Test
    @DisplayName("아주 긴 도메인은 정규식 전에 길이로 걸러 예외 없이 가린다")
    void veryLongDomainIsMaskedByLengthCheckBeforeRegex() {
        // given: 점과 글자를 2만 번 이어 붙인 4만 자 넘는 도메인(모양은 도메인 규칙에 맞는다)
        String longDomain = "a" + ".a".repeat(20_000);

        // when: 그 도메인을 붙인 없는 아이디의 기록용 이름을 만든다
        AuthService.LoginLog log = authService.loginIdForLog("nobody@" + longDomain);

        // then: 예외 없이 @ 뒤가 "***"로 가려진다
        assertThat(log.actor()).isEqualTo("no***@***");
        // then: 길이에서 걸렸으므로 회사 도메인인지 DB 에 묻지 않는다
        verify(employeeRepository, never()).existsByEmailEndingWithIgnoreCase(anyString());
    }

    // 로그인 아이디는 형식 검사가 없어 줄바꿈·방향 바꾸기 문자 등이 들어올 수 있다. 이벤트 로그 한 줄을 여러 줄처럼 꾸미지 못하게 지운다.
    @Test
    @DisplayName("제어 문자는 기록에서 지운다")
    void stripsControlCharsFromLog() {
        // given: company.com 은 직원이 쓰는 도메인이다
        when(employeeRepository.existsByEmailEndingWithIgnoreCase("@company.com")).thenReturn(true);

        // when & then: 줄바꿈·방향 바꾸기·NUL·탭을 지운 뒤 가린다(지운 뒤 도메인이 맞으면 그대로 남는다)
        assertThat(authService.loginIdForLog("\nx\r\n@company.com").actor()).isEqualTo("x***@company.com");
        assertThat(authService.loginIdForLog("ab\u202Ecd\u0000").actor()).isEqualTo("ab*** (존재하지 않는 아이디)");
        assertThat(authService.loginIdForLog("a\tb@com\npany.com").actor()).isEqualTo("ab***@company.com");
    }

    // 있는 계정은 누구 계정에 대한 시도인지 알아보도록 "이름 (아이디)"로 남긴다. 다만 이름에 섞인 줄바꿈으로 기록을 꾸미지 못하게 한다.
    @Test
    @DisplayName("있는 계정은 이름과 아이디를 그대로 남기되 이름의 줄바꿈은 지운다")
    void existingAccountLogsNameAndIdWithoutNewlines() {
        // given: 이름에 줄바꿈이 섞인 재직 직원
        Employee targetEmployee = employee(EmployeeStatus.ACTIVE);
        org.springframework.test.util.ReflectionTestUtils.setField(targetEmployee, "name", "테스트\n사원");
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(targetEmployee));

        // when: 그 이메일의 기록용 이름을 만든다
        AuthService.LoginLog log = authService.loginIdForLog(EMAIL);

        // then: 줄바꿈만 지운 "이름 (아이디)"와 "이름 계정"이다
        assertThat(log.actor()).isEqualTo("테스트사원 (" + EMAIL + ")");
        assertThat(log.label()).isEqualTo("테스트사원 계정");
        assertThat(log.accountId()).isEqualTo(String.valueOf(EMPLOYEE_ID));
    }

    // 막힌 시도는 누가 입력했는지 모르므로 그 직원이 한 일로 연결하면 안 된다(처리자 직원 ID 없음).
    // 다만 사용자 칸이 암호문이라 이름으로 찾을 수 있게 시도한 계정을 대상 ID 로 남긴다(2026-10-30).
    @Test
    @DisplayName("막힌 IP에서 있는 계정으로 시도하면 사용자 칸에 이름과 아이디를 남기고 그 직원에 연결하지 않는다")
    void blockedIpAttemptLogsNameAndIdWithoutLinkingEmployee() {
        // given: 이 IP 는 막혀 있고 이번이 차단 기간의 첫 요청이다. 입력한 이메일의 계정은 있다
        when(loginAttemptService.tryAcquire(IP, EMAIL)).thenReturn(Optional.of(
                new LoginAttemptService.Block(java.time.Duration.ofMinutes(3), true)));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));

        // when & then: 로그인이 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOf(BusinessException.class);

        // then: 처리자 직원 ID 없이(null) "이름 (아이디)"로, 대상 ID 는 그 계정으로 차단 기록을 남긴다
        verify(auditService).record(isNull(), eq("테스트사원 (" + EMAIL + ")"), eq("LOGIN"), eq("auth"), eq(String.valueOf(EMPLOYEE_ID)),
                eq("로그인 차단(시도 과다): 테스트사원 계정 · IP " + IP), eq(false));
    }

    // 막힌 뒤에도 요청마다 DB 를 쓰면 동시 요청만으로 연결 풀이 바닥났다(SEC-M1). 두 번째부터는 DB 를 전혀 건드리지 않아야 한다.
    @Test
    @DisplayName("막힌 동안 두 번째부터는 DB를 쓰지 않고 감사 기록도 남기지 않는다")
    void whileBlockedLaterAttemptsSkipDbAndAudit() {
        // given: 이 IP 는 막혀 있고, 이번 차단 기간에 이미 한 번 기록했다
        when(loginAttemptService.tryAcquire(IP, EMAIL)).thenReturn(Optional.of(
                new LoginAttemptService.Block(java.time.Duration.ofMinutes(3), false)));

        // when & then: TOO_MANY_LOGIN_ATTEMPTS 로 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS));

        // then: 직원 조회·감사 기록·인증 모두 일어나지 않는다
        verifyNoInteractions(employeeRepository, auditService, authenticationManager);
    }

    // 비교 뒤에 세면 동시에 보낸 요청이 모두 한도를 통과했다(SEC-L6). 순서가 "세기 → 인증 → 성공이면 되돌리기"인지 본다.
    @Test
    @DisplayName("시도는 비밀번호 비교 전에 먼저 세고 성공하면 되돌린다")
    void countsAttemptBeforePasswordCheckAndRevertsOnSuccess() {
        // given: 인증에 성공하는 재직 직원
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.ACTIVE));

        // when: 로그인한다
        authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 시도 세기 → 인증 → 성공 처리 순서로 불렸다
        InOrder order = inOrder(loginAttemptService, authenticationManager);
        order.verify(loginAttemptService).tryAcquire(IP, EMAIL);
        order.verify(authenticationManager).authenticate(any());
        order.verify(loginAttemptService).loginSucceeded(IP, EMAIL);
    }

    // 막힌 동안 맞는 비밀번호를 넣어도 로그인되면 차단이 의미가 없다. 안내에는 남은 시간을 붙이지 않는다(2026-11-09 사용자 결정).
    @Test
    @DisplayName("접속 IP가 막혀 있으면 인증을 시도하지 않고 시간 없이 막혔다고 알린다")
    void blockedIpSkipsAuthenticationWithoutShowingTime() {
        // given: 이 IP 는 9분 5초 남은 차단 상태다
        when(loginAttemptService.tryAcquire(IP, EMAIL)).thenReturn(Optional.of(
                new LoginAttemptService.Block(java.time.Duration.ofSeconds(9 * 60 + 5), true)));

        // when & then: TOO_MANY_LOGIN_ATTEMPTS 와 남은 시간이 없는 차단 안내로 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
                    assertThat(ex.getMessage()).isEqualTo("로그인 시도가 너무 많습니다. 나중에 다시 시도해주세요.");
                });

        // then: 인증을 시도하지 않고 세션도 만들지 않는다
        verify(authenticationManager, never()).authenticate(any());
        verify(securityContextRepository, never()).saveContext(any(), any(), any());
        assertThat(request.getSession(false)).isNull();
    }

    // 인증 뒤 DB 에서 다시 읽은 상태가 퇴사면 막는다. 이 경우 실패 횟수를 되돌리지 않아 성공으로 치지 않는다.
    @Test
    @DisplayName("재직 중이 아닌 계정은 비활성 계정 오류를 내고 세션을 만들지 않는다")
    void inactiveAccountFailsWithDisabledErrorAndNoSession() {
        // given: 인증은 통과했지만 DB 의 직원 상태가 퇴사다
        givenAuthenticationSucceedsFor(employee(EmployeeStatus.RESIGNED));

        // when & then: ACCOUNT_INACTIVE 로 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_INACTIVE));

        // then: 세션을 만들지 않고 성공 처리(실패 횟수 되돌리기)도 하지 않는다
        verify(securityContextRepository, never()).saveContext(any(), any(), any());
        verify(loginAttemptService, never()).loginSucceeded(anyString(), anyString());
        assertThat(request.getSession(false)).isNull();
    }

    // --- 테스트 데이터 ---

    // 주어진 재직 상태의 일반 직원(ID 42, 이름 "테스트사원")을 만든다
    private Employee employee(EmployeeStatus status) {
        Employee employee = Employee.builder()
                .email(EMAIL)
                .passwordHash("$2a$10$hash")
                .name("테스트사원")
                .status(status)
                .role(Role.EMPLOYEE)
                .build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        return employee;
    }

    /** 인증 성공 + 이메일로 직원 조회 성공 상황. */
    private Authentication givenAuthenticationSucceedsFor(Employee employee) {
        UserPrincipal principal = UserPrincipal.from(employee);
        Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));
        return authenticated;
    }
}
