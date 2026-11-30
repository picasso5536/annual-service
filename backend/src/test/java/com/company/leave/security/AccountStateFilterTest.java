package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * AccountStateFilter 단위 테스트: 세션 사용자의 최신 상태(DB)로 요청을 통과/차단하는지 확인.
 * 세션에 저장된 역할·재직 상태는 로그인 시점 값이라 믿지 않고 요청마다 DB 에서 다시 읽는다. 퇴사면 세션을 지우고 401,
 * 비밀번호 변경이 필요하면 허용 목록 밖 요청은 403. 처음 관리 계정(아이디가 아직 admin)은 첫 로그인 변경 전까지 따로 막는다
 * (docs/decisions/2026-11-12-initial-admin-account.md). 경로는 디코딩한 값으로 판단한다.
 * 근거: docs/developer/developer-reference.html 6-1장(역할 재확인)·6-7장(경로 판단), SEC-H1(/%61pi/... 로 이 필터를 건너뛰던 문제).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("계정 상태 필터")
class AccountStateFilterTest {

    // 공통 준비: 세션의 로그인 직원 ID, DB 최신 상태를 돌려줄 사용자 조회(목), 401·403 응답을 쓰는 실제 진입점
    private static final long EMPLOYEE_ID = 3L;

    @Mock
    private CustomUserDetailsService userDetailsService;

    private final RestAuthEntryPoints entryPoints = new RestAuthEntryPoints(JsonMapper.builder().build());

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 첫 로그인·관리자 초기화 뒤에는 비밀번호를 바꾸기 전까지 다른 기능을 쓸 수 없어야 한다. 화면은 이 코드를 보고 변경 화면으로 보낸다.
    @Test
    @DisplayName("비밀번호 변경이 필요하면 허용 목록 외 요청은 403 PASSWORD CHANGE REQUIRED")
    void passwordChangeRequiredBlocksNonAllowlistedWith403() throws Exception {
        // given: DB 에서 비밀번호 변경이 필요한 직원으로 로그인한 상태
        sessionLogin(employee(EmployeeStatus.ACTIVE, true));

        // when: 허용 목록 밖 API(내 휴가 목록)를 부른다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run("GET", "/api/leave-requests/me", chain);

        // then: 403 PASSWORD_CHANGE_REQUIRED 이고 요청은 더 진행되지 않는다
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("PASSWORD_CHANGE_REQUIRED");
        assertThat(chain.getRequest()).as("다음 필터로 넘어가지 않음").isNull();
    }

    // 허용 목록(로그인·CSRF·내 정보·로그아웃·비밀번호 변경·라이선스)까지 막으면 비밀번호를 바꿀 방법이 없어 갇힌다.
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("비밀번호 변경이 필요해도 허용 목록은 통과한다")
    @CsvSource({
        "POST, /api/auth/login",
        "GET, /api/auth/csrf",
        "GET, /api/auth/me",
        "POST, /api/auth/logout",
        "PATCH, /api/employees/me/password",
        "GET, /api/license",
    })
    void passwordChangeRequiredStillAllowsAllowlist(String method, String uri) throws Exception {
        // given: 비밀번호 변경이 필요한 직원으로 로그인한 상태
        sessionLogin(employee(EmployeeStatus.ACTIVE, true));

        // when: 허용 목록의 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, chain);

        // then: 다음 단계로 넘어가고 200 이다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // 허용은 "메서드 + 경로" 짝으로만 해야 한다. 경로만 보고 허용하면 같은 경로의 다른 동작까지 열린다.
    @Test
    @DisplayName("허용 목록과 경로가 같아도 메서드가 다르면 차단한다")
    void blocksAllowlistedPathWithDifferentMethod() throws Exception {
        // given: 비밀번호 변경이 필요한 직원으로 로그인한 상태
        sessionLogin(employee(EmployeeStatus.ACTIVE, true));

        // when: 허용 목록의 비밀번호 변경 경로(PATCH 만 허용)에 PUT 을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run("PUT", "/api/employees/me/password", chain);

        // then: 403 이고 요청은 더 진행되지 않는다
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(chain.getRequest()).isNull();
    }

    // 평소 상태의 직원 요청을 이 필터가 막으면 앱 전체가 멈춘다.
    @Test
    @DisplayName("비밀번호 변경이 필요 없으면 그대로 통과한다")
    void passesWhenNoPasswordChangeRequired() throws Exception {
        // given: 재직 중이고 비밀번호 변경이 필요 없는 직원으로 로그인한 상태
        sessionLogin(employee(EmployeeStatus.ACTIVE, false));

        // when: 내 휴가 목록을 부른다
        MockFilterChain chain = new MockFilterChain();
        run("GET", "/api/leave-requests/me", chain);

        // then: 다음 단계로 넘어간다
        assertThat(chain.getRequest()).isNotNull();
    }

    // 예전에는 /%61pi/... 처럼 한 글자만 인코딩하면 "/api/ 가 아님"으로 보여 이 필터를 건너뛰었다(SEC-H1).
    @Test
    @DisplayName("경로를 인코딩해도 디코딩한 경로로 보고 비밀번호 변경 전이면 막는다")
    void encodedPathIsDecodedAndBlockedBeforePasswordChange() throws Exception {
        // given: 비밀번호 변경이 필요한 직원으로 로그인한 상태
        sessionLogin(employee(EmployeeStatus.ACTIVE, true));

        // when: "a" 를 %61 로 인코딩한 /api/employees 를 부른다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run("GET", "/%61pi/employees", chain);

        // then: 디코딩한 경로로 판단해 403 PASSWORD_CHANGE_REQUIRED 로 막는다
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("PASSWORD_CHANGE_REQUIRED");
        assertThat(chain.getRequest()).isNull();
    }

    // SEC-H1 의 다른 피해: 필터를 건너뛰면 강등된 사람이 세션에 남은 옛 역할(인사관리자)로 계속 관리 기능을 쓸 수 있었다.
    @Test
    @DisplayName("경로를 인코딩해도 역할을 DB에서 다시 읽어 강등이 바로 반영된다")
    void encodedPathStillReloadsRoleSoDemotionAppliesAtOnce() throws Exception {
        // given: 로그인할 때는 인사관리자, 지금 DB 에서는 사원
        Employee atLogin = employee(EmployeeStatus.ACTIVE, false);
        atLogin.changeCompanyRoles(java.util.List.of(Role.HR_ADMIN), null);
        UserPrincipal sessionPrincipal = UserPrincipal.from(atLogin);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                sessionPrincipal, null, sessionPrincipal.getAuthorities()));
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false)));

        // when: 인코딩한 경로로 요청한다
        MockFilterChain chain = new MockFilterChain();
        run("GET", "/%61pi/employees", chain);

        // then: 통과는 하되, 이번 요청의 권한은 DB 의 사원 기준이라 인사관리자 권한이 없다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(Object::toString)
                .doesNotContain("ROLE_HR_ADMIN");
    }

    // 처음 설치한 관리 계정(admin / admin1234!)은 누구나 아는 값이라, 아이디와 비밀번호를 바꾸기 전에는 관리 기능을 쓰면 안 된다.
    // 비밀번호만 바꾸는 요청도 막아야 한다: 그것만 하면 아이디 admin 이 그대로 남는다(2026-11-12 선임 지시).
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("처음 관리 계정은 첫 로그인 변경 전에 다른 API와 비밀번호만 바꾸기를 403 INITIAL ACCOUNT CHANGE REQUIRED 로 막는다")
    @CsvSource({
        "GET, /api/employees",
        "PATCH, /api/employees/me/password",
    })
    void initialAccountBlocksOtherApisIncludingPasswordOnlyChange(String method, String uri) throws Exception {
        // given: DB 에서 아직 아이디가 admin 인 관리 전용 계정으로 로그인한 상태
        sessionLogin(initialAdmin());

        // when: 사용자 목록 또는 비밀번호만 바꾸는 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, chain);

        // then: 403 INITIAL_ACCOUNT_CHANGE_REQUIRED 이고 요청은 더 진행되지 않는다
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("INITIAL_ACCOUNT_CHANGE_REQUIRED");
        assertThat(chain.getRequest()).isNull();
    }

    // 첫 로그인 변경 요청까지 막으면 처음 관리 계정은 영영 갇힌다. 내 정보·로그아웃도 열려 있어야 화면이 변경 창을 띄우고 나갈 수 있다.
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("처음 관리 계정도 첫 로그인 변경·내 정보·로그아웃은 통과한다")
    @CsvSource({
        "POST, /api/auth/initial-account",
        "GET, /api/auth/me",
        "POST, /api/auth/logout",
    })
    void initialAccountStillAllowsInitialAccountChange(String method, String uri) throws Exception {
        // given: 아직 아이디가 admin 인 관리 전용 계정으로 로그인한 상태
        sessionLogin(initialAdmin());

        // when: 허용 목록의 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, chain);

        // then: 다음 단계로 넘어가고 200 이다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // 임시 비밀번호로 로그인만 하고 탭을 닫은 브라우저(또는 같이 쓰는 PC)에서 재설정 링크를 열면, 남은 세션 때문에
    // 재설정 저장이 "비밀번호를 변경한 뒤 이용할 수 있습니다."로 막혔다(2026-11-19 점검 L1). 재설정은 로그인과 무관해야 한다.
    @ParameterizedTest(name = "{0} {1} (처음 관리 계정={2})")
    @DisplayName("비밀번호 변경 또는 첫 로그인 변경이 남은 세션이어도 비밀번호 재설정 요청은 통과한다")
    @CsvSource({
        "POST, /api/auth/password-reset/request, false",
        "POST, /api/auth/password-reset/check, false",
        "POST, /api/auth/password-reset/confirm, false",
        "POST, /api/auth/password-reset/request, true",
        "POST, /api/auth/password-reset/check, true",
        "POST, /api/auth/password-reset/confirm, true",
    })
    void pendingChangeSessionStillAllowsPasswordReset(String method, String uri, boolean initialAccount)
            throws Exception {
        // given: 비밀번호 변경이 필요한 직원, 또는 아직 아이디가 admin 인 처음 관리 계정의 세션이 남아 있다
        sessionLogin(initialAccount ? initialAdmin() : employee(EmployeeStatus.ACTIVE, true));

        // when: 같은 브라우저에서 비밀번호 재설정 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, chain);

        // then: 403 으로 막지 않고 다음 단계로 넘긴다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // 퇴사 처리 뒤 남은 세션으로 계속 쓰지 못하게, 다음 요청에서 바로 세션을 지우고 로그인 화면으로 보낸다.
    @Test
    @DisplayName("퇴사자는 세션을 지우고 401")
    void resignedEmployeeSessionIsClearedWith401() throws Exception {
        // given: 로그인 때는 재직, 지금 DB 에서는 퇴사인 직원과 그 세션
        sessionLogin(employee(EmployeeStatus.RESIGNED, false));
        MockHttpSession session = new MockHttpSession();

        // when: 허용 목록에 있는 내 정보 요청을 보내도
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AccountStateFilter(userDetailsService, entryPoints).doFilter(request, response, chain);

        // then: 401 이고, 세션은 지워지고, 요청은 더 진행되지 않는다
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
        assertThat(chain.getRequest()).isNull();
    }

    // --- 테스트 도구 ---

    // 주어진 메서드·경로의 요청을 필터에 통과시키고 응답을 돌려준다
    private MockHttpServletResponse run(String method, String uri, MockFilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AccountStateFilter(userDetailsService, entryPoints)
                .doFilter(new MockHttpServletRequest(method, uri), response, chain);
        return response;
    }

    /** 세션에서 복원된 인증(로그인 시점 principal) + DB 에서 새로 읽힐 최신 상태. */
    private void sessionLogin(Employee latest) {
        UserPrincipal atLogin = UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(atLogin, null, atLogin.getAuthorities()));
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(UserPrincipal.from(latest));
    }

    // 주어진 재직 상태의 직원(ID 3, 역할은 기본값)을 만든다. 필요하면 비밀번호 변경 요구를 건다
    private Employee employee(EmployeeStatus status, boolean passwordChangeRequired) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash("hash")
                .name("홍길동")
                .status(status)
                .build();
        if (passwordChangeRequired) {
            employee.requirePasswordChange();
        }
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        return employee;
    }

    // 마이그레이션 V1 이 만든 것과 같은 처음 관리 계정(아이디 admin, 시스템 계정, 비밀번호 변경 요구, ID 3)
    private Employee initialAdmin() {
        Employee admin = Employee.builder()
                .email("admin")
                .passwordHash("hash")
                .name("시스템관리자")
                .role(Role.SYSTEM_ADMIN)
                .systemAccount(true)
                .build();
        admin.requirePasswordChange();
        ReflectionTestUtils.setField(admin, "id", EMPLOYEE_ID);
        return admin;
    }
}
