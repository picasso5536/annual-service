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
import com.company.leave.employee.domain.Role;
import com.company.leave.security.CustomUserDetailsService;
import com.company.leave.security.RestAuthEntryPoints;
import com.company.leave.security.UserPrincipal;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.multipart.MultipartResolver;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 직원 엑셀 가져오기({@code POST /api/employees/import}) 의 URL 단계 권한 검사({@link SecurityConfig}).
 * <ul>
 *   <li>인사관리자 이상(인사관리자·시스템 관리자)만 보안 필터를 지나간다. 사원·팀장은 403 이고, 그때 DispatcherServlet 의
 *       multipart 해석과 컨트롤러는 한 번도 불리지 않는다.</li>
 *   <li>메서드의 {@code @PreAuthorize} 만 있으면 multipart 를 메모리에 다 읽은(최대 8MB) 뒤에야 403 이 났다. 사원이 자기 세션과
 *       CSRF 토큰으로 큰 업로드를 여러 번 보내 서버 메모리를 채울 수 있었다.</li>
 *   <li>{@code ;x=1} 을 붙인 꼴과 하위 경로도 같은 규칙에 걸린다.</li>
 * </ul>
 * 실제 SecurityConfig 의 보안 필터 묶음을 쓰고(SecurityFilterChainTest 와 같은 방식), 같은 경로에 시험용 컨트롤러를 둔다.
 * multipart 해석 여부는 부른 횟수를 세는 MultipartResolver 로 본다. DB 는 쓰지 않는다.
 * 근거: docs/decisions/2026-11-20-system-review.md M2.
 */
@DisplayName("직원 엑셀 가져오기 URL 권한 검사")
class EmployeeImportUrlAccessTest {

    private static final long EMPLOYEE_ID = 7L;
    private static final String IMPORT = "/api/employees/import";

    /** 보안 설정과 MVC 를 켜고, multipart 해석 횟수를 세는 해석기를 둔다 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    @EnableWebMvc
    static class WebConfig {
        @Bean(name = DispatcherServlet.MULTIPART_RESOLVER_BEAN_NAME)
        CountingMultipartResolver multipartResolver() {
            return new CountingMultipartResolver();
        }
    }

    /** 실제 해석기에 맡기되, DispatcherServlet 이 multipart 를 해석하려 한 횟수를 센다 */
    static class CountingMultipartResolver implements MultipartResolver {
        final AtomicInteger resolved = new AtomicInteger();
        private final StandardServletMultipartResolver delegate = new StandardServletMultipartResolver();

        @Override
        public boolean isMultipart(HttpServletRequest request) {
            return delegate.isMultipart(request);
        }

        @Override
        public MultipartHttpServletRequest resolveMultipart(HttpServletRequest request) throws MultipartException {
            resolved.incrementAndGet();
            return delegate.resolveMultipart(request);
        }

        @Override
        public void cleanupMultipart(MultipartHttpServletRequest request) {
            delegate.cleanupMultipart(request);
        }
    }

    /** 실제 EmployeeController.importExcel 과 같은 경로. 불린 횟수만 센다 */
    @RestController
    static class ImportProbe {
        static final AtomicInteger CALLS = new AtomicInteger();

        @PostMapping(IMPORT)
        String importExcel() {
            CALLS.incrementAndGet();
            return "imported";
        }

        // 실제 AuthController.csrf 처럼 CsrfToken 을 받아 XSRF-TOKEN 쿠키가 내려가게 한다
        @GetMapping("/api/auth/csrf")
        String csrfToken(CsrfToken csrfToken) {
            return "token";
        }
    }

    private AnnotationConfigWebApplicationContext context;
    private CustomUserDetailsService userDetailsService;
    private CountingMultipartResolver multipartResolver;
    private MockMvc mvc;

    // 실제 SecurityConfig 로 보안 필터 묶음을 만들고, DB 를 읽는 사용자 조회만 가짜로 넣는다
    @BeforeEach
    void setUp() {
        ImportProbe.CALLS.set(0);
        userDetailsService = mock(CustomUserDetailsService.class);
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebConfig.class, SecurityConfig.class, ImportProbe.class);
        context.addBeanFactoryPostProcessor(beanFactory -> {
            beanFactory.registerSingleton("userDetailsService", userDetailsService);
            beanFactory.registerSingleton("authEntryPoints", new RestAuthEntryPoints(JsonMapper.builder().build()));
        });
        context.refresh();
        multipartResolver = context.getBean(CountingMultipartResolver.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    // 점검 M2 의 공격 모양 그대로: 사원이 자기 세션과 올바른 CSRF 토큰으로 업로드한다. 본문을 읽기 전에 막혀야 한다.
    @Test
    @DisplayName("사원은 CSRF 토큰이 맞아도 403 이고 multipart 해석과 컨트롤러에 닿지 않는다")
    void rejectsEmployeeBeforeMultipartParsing() throws Exception {
        // given: 사원으로 로그인했고 CSRF 토큰도 맞는 업로드
        UserPrincipal employee = login(Role.EMPLOYEE, false);

        // when & then: 보안 필터에서 403
        mvc.perform(upload(IMPORT).with(user(employee)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // then: multipart 해석도, 컨트롤러 호출도 없었다
        assertThat(multipartResolver.resolved).hasValue(0);
        assertThat(ImportProbe.CALLS).hasValue(0);
    }

    // 팀장은 사용자 목록을 볼 수 있어(TEAM_LEAD 허용 API 가 있음) 가져오기도 열려 있다고 착각하기 쉽다. 인사관리자 "이상" 경계를 본다.
    @Test
    @DisplayName("팀장도 403 이고 multipart 해석에 닿지 않는다")
    void rejectsTeamLeadBeforeMultipartParsing() throws Exception {
        // given: 팀장으로 로그인한 업로드
        UserPrincipal teamLead = login(Role.TEAM_LEAD, false);

        // when & then: 보안 필터에서 403
        mvc.perform(upload(IMPORT).with(user(teamLead)))
                .andExpect(status().isForbidden());

        // then: multipart 해석과 컨트롤러 호출이 없었다
        assertThat(multipartResolver.resolved).hasValue(0);
        assertThat(ImportProbe.CALLS).hasValue(0);
    }

    // 규칙을 너무 좁게(시스템 관리자만) 잡거나 역할 이름을 틀리면 인사관리자의 실제 가져오기가 막힌다.
    @Test
    @DisplayName("인사관리자는 URL 규칙을 지나 가져오기에 닿는다")
    void allowsHrAdmin() throws Exception {
        // given: 인사관리자로 로그인한 업로드
        UserPrincipal hrAdmin = login(Role.HR_ADMIN, false);

        // when & then: 컨트롤러까지 가서 200
        mvc.perform(upload(IMPORT).with(user(hrAdmin)))
                .andExpect(status().isOk())
                .andExpect(content().string("imported"));

        // then: 이때는 multipart 를 해석했다(해석기를 세는 방법이 맞는지도 함께 본다)
        assertThat(multipartResolver.resolved).hasValue(1);
        assertThat(ImportProbe.CALLS).hasValue(1);
    }

    // 규칙은 hasRole(HR_ADMIN) 하나라 시스템 관리자는 권한 상속으로만 통과한다. 상속이 URL 규칙에 안 걸리면 관리 계정이 막힌다.
    @Test
    @DisplayName("시스템 관리자는 권한 상속으로 URL 규칙을 지난다")
    void allowsSystemAdminThroughRoleHierarchy() throws Exception {
        // given: 시스템 관리자 권한 하나만 가진 인증(UserPrincipal 이 펼쳐 주는 하위 권한 없이 권한 상속 빈만 믿는다)
        var admin = user("admin").roles(Role.SYSTEM_ADMIN.name());

        // when & then: 컨트롤러까지 가서 200
        mvc.perform(upload(IMPORT).with(admin))
                .andExpect(status().isOk())
                .andExpect(content().string("imported"));
    }

    // 필터들이 쓰는 RequestPaths 는 ';' 뒤를 지워 이 경로를 업로드 경로로 본다(본문 제한 8MB). 같은 꼴로 권한 규칙만 비켜 가면 안 된다.
    @Test
    @DisplayName("세미콜론을 붙인 경로도 사원은 컨트롤러와 multipart 해석에 닿지 않는다")
    void rejectsEmployeeOnSemicolonVariant() throws Exception {
        // given: 사원으로 로그인한 업로드, 경로 끝에 ;x=1
        UserPrincipal employee = login(Role.EMPLOYEE, false);

        // when: 업로드
        int status = mvc.perform(upload(IMPORT + ";x=1").with(user(employee)))
                .andReturn().getResponse().getStatus();

        // then: 4xx 로 거절되고(보안 방화벽 또는 권한 규칙) multipart 해석과 컨트롤러 호출이 없었다
        assertThat(status).isBetween(400, 499);
        assertThat(multipartResolver.resolved).hasValue(0);
        assertThat(ImportProbe.CALLS).hasValue(0);
    }

    // 끝에 '/' 를 붙이거나 하위 경로로 보내 규칙을 비켜 가지 못하게 하위 경로도 같은 규칙이다.
    @Test
    @DisplayName("하위 경로도 사원은 403 이고 multipart 해석에 닿지 않는다")
    void rejectsEmployeeOnSubPath() throws Exception {
        // given: 사원으로 로그인한 업로드
        UserPrincipal employee = login(Role.EMPLOYEE, false);

        // when & then: 끝에 '/' 를 붙인 경로와 하위 경로 모두 403
        mvc.perform(upload(IMPORT + "/").with(user(employee)))
                .andExpect(status().isForbidden());
        mvc.perform(upload(IMPORT + "/x").with(user(employee)))
                .andExpect(status().isForbidden());

        // then: multipart 해석이 없었다
        assertThat(multipartResolver.resolved).hasValue(0);
    }

    /**
     * 화면처럼 CSRF 발급 주소에서 받은 XSRF-TOKEN 쿠키 값을 X-XSRF-TOKEN 헤더에 실은 multipart 업로드.
     * MockMvc 의 multipart() 는 이미 해석된 요청을 만들어 해석기를 지나지 않으므로 본문을 직접 만든다.
     */
    private MockHttpServletRequestBuilder upload(String path) throws Exception {
        Cookie issued = mvc.perform(get("/api/auth/csrf"))
                .andExpect(cookie().exists("XSRF-TOKEN"))
                .andReturn().getResponse().getCookie("XSRF-TOKEN");
        String body = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"users.xlsx\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\nxlsx\r\n--b--\r\n";
        return post(path)
                .contentType("multipart/form-data; boundary=b")
                .content(body.getBytes(StandardCharsets.UTF_8))
                .cookie(issued)
                .header("X-XSRF-TOKEN", issued.getValue());
    }

    // 주어진 역할로 로그인한 재직 직원. 계정 상태 필터가 DB 에서 다시 읽을 때도 같은 사람을 돌려준다
    private UserPrincipal login(Role role, boolean systemAccount) {
        Employee employee = Employee.builder().email("user@company.com").passwordHash("hash").name("홍길동")
                .systemAccount(systemAccount).role(role).build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        UserPrincipal principal = UserPrincipal.from(employee);
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(principal);
        return principal;
    }
}
