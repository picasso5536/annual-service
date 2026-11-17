package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.security.CustomUserDetailsService;
import com.company.leave.security.RestAuthEntryPoints;
import com.company.leave.security.UserPrincipal;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 보안 설정(SecurityConfig 의 filterChain)을 통과하는 요청 검사: 로그인 검사, CSRF 검사, 계정 상태 필터 연결.
 * <ul>
 *   <li>/api/** 는 로그인해야 들어오고(401), 로그인·CSRF 발급 같은 PUBLIC_PATHS 는 로그인 없이 통과한다.</li>
 *   <li>저장·변경 요청(POST 등)은 CSRF 토큰(X-XSRF-TOKEN 헤더)이 없으면 403, 조회(GET)는 토큰 없이 통과한다.</li>
 *   <li>퇴사자 차단(AccountStateFilter)이 보안 설정에 실제로 붙어 있다. 필터 자체의 규칙은 AccountStateFilterTest 가 본다.</li>
 *   <li>로그인하지 않은 API 조회는 세션을 만들지 않는다(요청 저장 끔, Fable 점검 2026-11-12 L1).</li>
 * </ul>
 * 권한 테스트(*ControllerAccessTest)는 보안 설정을 빼고 메서드의 @PreAuthorize 만 보므로, 사원이 쓰는 API(역할 검사 없음)를
 * 지키는 이 "정문" 규칙은 여기서만 확인된다. 실제 서비스 대신 응답만 돌려주는 시험용 컨트롤러를 두고, DB 는 쓰지 않는다.
 * 근거: CLAUDE.md "Security"(세션·XSRF-TOKEN 쿠키·AccountStateFilter), 2026-11-09 외부 테스트 피드백 3번.
 */
@DisplayName("보안 필터 묶음(로그인·CSRF·계정 상태)")
class SecurityFilterChainTest {

    private static final long EMPLOYEE_ID = 3L;

    /** 보안 설정과 MVC 를 켜는 시험용 설정 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    @EnableWebMvc
    static class WebConfig {}

    /** 로그인이 필요한 일반 API 와 공개 API(로그인 화면의 CSRF 발급)를 흉내 내는 시험용 컨트롤러 */
    @RestController
    static class ProbeController {
        @GetMapping("/api/probe")
        String read() {
            return "ok";
        }

        @PostMapping("/api/probe")
        String write() {
            return "saved";
        }

        // 실제 AuthController.csrf 처럼 CsrfToken 을 받아 XSRF-TOKEN 쿠키가 내려가게 한다
        @GetMapping("/api/auth/csrf")
        String csrfToken(CsrfToken csrfToken) {
            return "token";
        }
    }

    private AnnotationConfigWebApplicationContext context;
    private CustomUserDetailsService userDetailsService;
    private MockMvc mvc;

    // 실제 SecurityConfig 로 보안 필터 묶음을 만들고, DB 를 읽는 사용자 조회만 가짜로 넣는다
    @BeforeEach
    void setUp() {
        userDetailsService = mock(CustomUserDetailsService.class);
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebConfig.class, SecurityConfig.class, ProbeController.class);
        context.addBeanFactoryPostProcessor(beanFactory -> {
            beanFactory.registerSingleton("userDetailsService", userDetailsService);
            beanFactory.registerSingleton("authEntryPoints", new RestAuthEntryPoints(JsonMapper.builder().build()));
        });
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    // 사원이 쓰는 API 는 메서드에 역할 검사가 없어 이 규칙 하나가 로그인 여부를 지킨다. 빠지면 모든 사원 기능이 밖에 열린다.
    @Test
    @DisplayName("로그인하지 않고 API를 부르면 401 UNAUTHORIZED")
    void rejectsApiCallWithoutLoginWith401() throws Exception {
        // given: 로그인하지 않은 요청

        // when & then: 일반 API 조회는 401 과 인증 필요 오류로 막힌다
        mvc.perform(get("/api/probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    // 로그인 화면은 로그인 전에 CSRF 토큰을 받아야 하므로, 공개 목록이 막히면 아무도 로그인할 수 없다.
    @Test
    @DisplayName("공개 경로(CSRF 발급)는 로그인하지 않아도 통과한다")
    void allowsPublicPathWithoutLogin() throws Exception {
        // given: 로그인하지 않은 요청

        // when & then: PUBLIC_PATHS 의 CSRF 발급 주소는 그대로 응답한다
        mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(content().string("token"));
    }

    // 다른 사이트가 로그인한 사람의 브라우저로 몰래 저장 요청을 보내는 공격(CSRF)을 막는 장치. 꺼지면 이 테스트가 깨진다.
    @Test
    @DisplayName("로그인했어도 CSRF 토큰 없이 저장하면 403 FORBIDDEN")
    void rejectsPostWithoutCsrfTokenWith403() throws Exception {
        // given: 재직 중인 직원으로 로그인한 요청
        UserPrincipal principal = activeLogin();

        // when & then: 토큰 없이 보낸 POST 는 403 으로 막힌다
        mvc.perform(post("/api/probe").with(user(principal)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    // 화면(axios)은 XSRF-TOKEN 쿠키 값을 X-XSRF-TOKEN 헤더로 보낸다. 이 방식이 막히면 모든 저장 버튼이 동작하지 않는다.
    @Test
    @DisplayName("발급받은 XSRF TOKEN 쿠키 값을 헤더로 보내면 저장이 통과한다")
    void allowsPostWithIssuedCsrfTokenInHeader() throws Exception {
        // given: 재직 중인 직원으로 로그인했고, 화면처럼 CSRF 발급 주소에서 XSRF-TOKEN 쿠키를 받아 둔다
        UserPrincipal principal = activeLogin();
        Cookie issued = mvc.perform(get("/api/auth/csrf"))
                .andExpect(cookie().exists("XSRF-TOKEN"))
                .andReturn().getResponse().getCookie("XSRF-TOKEN");

        // when & then: 그 쿠키와 같은 값을 X-XSRF-TOKEN 헤더에 실은 POST 는 그대로 처리된다
        mvc.perform(post("/api/probe").with(user(principal))
                        .cookie(issued).header("X-XSRF-TOKEN", issued.getValue()))
                .andExpect(status().isOk())
                .andExpect(content().string("saved"));
    }

    // 조회는 CSRF 검사 대상이 아니다(다른 사이트는 응답을 읽지 못한다). 로그인한 사원은 토큰 없이 조회할 수 있어야 한다.
    @Test
    @DisplayName("로그인하면 CSRF 토큰 없이 조회할 수 있다")
    void allowsGetWithLoginWithoutCsrfToken() throws Exception {
        // given: 재직 중인 직원으로 로그인한 요청
        UserPrincipal principal = activeLogin();

        // when & then: 토큰 없는 GET 은 통과한다
        mvc.perform(get("/api/probe").with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(content().string("ok"));
    }

    // 로그인 안 한 조회마다 "로그인 뒤 돌아갈 요청"을 세션에 저장하면 spring_session 행이 끝없이 늘어난다(Fable 점검 2026-11-12 L1).
    @Test
    @DisplayName("로그인하지 않은 API 조회는 세션을 만들지 않는다")
    void doesNotCreateSessionForUnauthenticatedApiCall() throws Exception {
        // given: 로그인하지 않았고 Accept 헤더도 없는 요청(브라우저 주소창·스크립트가 보내는 모양)

        // when: 로그인이 필요한 API 를 조회한다
        var result = mvc.perform(get("/api/probe"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        // then: 401 만 돌려주고 세션은 만들지 않는다
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    // 필터 규칙은 AccountStateFilterTest 가 보지만, 보안 설정에서 이 필터를 빼면 그 테스트는 그대로 통과한다. 연결 자체를 확인한다.
    @Test
    @DisplayName("로그인 세션이 남아 있어도 지금 퇴사자면 401")
    void rejectsResignedEmployeeSessionWith401() throws Exception {
        // given: 로그인할 때는 재직이었지만 지금 DB 에서는 퇴사인 직원
        UserPrincipal atLogin = UserPrincipal.from(employee(EmployeeStatus.ACTIVE));
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(UserPrincipal.from(employee(EmployeeStatus.RESIGNED)));

        // when & then: 그 세션으로 부른 조회는 401 로 막힌다
        mvc.perform(get("/api/probe").with(user(atLogin)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    // 재직 중인 직원으로 로그인한 것으로 하고, 계정 상태 필터가 DB 에서 다시 읽을 때도 재직으로 돌려준다
    private UserPrincipal activeLogin() {
        UserPrincipal principal = UserPrincipal.from(employee(EmployeeStatus.ACTIVE));
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(principal);
        return principal;
    }

    // 주어진 재직 상태의 직원(ID 3, 역할은 기본값 사원)
    private Employee employee(EmployeeStatus status) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash("hash")
                .name("홍길동")
                .status(status)
                .build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        return employee;
    }
}
