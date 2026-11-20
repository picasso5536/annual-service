package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.CustomUserDetailsService;
import com.company.leave.security.RestAuthEntryPoints;
import com.company.leave.security.UserPrincipal;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.autoconfigure.info.InfoContributorAutoConfiguration;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.actuate.info.InfoEndpoint;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.info.ProjectInfoAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 앱 정보(/actuator/info) 접근과 내용.
 * <ul>
 *   <li>로그인한 시스템 관리자(SYSTEM_ADMIN)만 열 수 있다. 로그인하지 않으면 401, 인사관리자 이하는 403(권한 상속상 SYSTEM_ADMIN 이 맨 위).</li>
 *   <li>내용은 앱 이름·짧은 설명(application.yml 의 info.app)과 빌드 시각(build.gradle.kts 의 buildInfo → build-info.properties)이다.
 *       묶음 이름·버전 같은 다른 빌드 값은 싣지 않는다.</li>
 *   <li>컨테이너 상태 검사가 부르는 /actuator/health 는 그대로 공개다.</li>
 * </ul>
 * 실제 SecurityConfig 의 보안 필터 묶음을 쓰고(SecurityFilterChainTest 와 같은 방식), 액추에이터 대신 같은 경로에 시험용 컨트롤러를 둔다.
 * 그 컨트롤러가 돌려주는 내용은 Boot 의 info 자동 설정에 실제 application.yml 과 빌드가 만든 build-info.properties 를 넣어 만든다. DB 는 쓰지 않는다.
 * 근거: 2026-11-16 사용자 결정(/actuator/info 는 시스템 관리자만, 이름·설명·빌드 날짜).
 */
@DisplayName("앱 정보(/actuator/info) 접근")
class ActuatorInfoAccessTest {

    /** 보안 설정과 MVC 를 켜는 시험용 설정 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    @EnableWebMvc
    static class WebConfig {}

    /** 액추에이터와 같은 경로를 흉내 내는 시험용 컨트롤러. info 는 실제 설정으로 만든 내용을 돌려준다 */
    @RestController
    static class ActuatorProbe {
        static final Map<String, Object> INFO = new LinkedHashMap<>();

        @GetMapping("/actuator/info")
        Map<String, Object> info() {
            return INFO;
        }

        @GetMapping("/actuator/health")
        Map<String, Object> health() {
            return Map.of("status", "UP");
        }
    }

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    // 실제 SecurityConfig 로 보안 필터 묶음을 만들고, /actuator/info 내용은 실제 application.yml 과 빌드 정보로 만든다
    @BeforeEach
    void setUp() throws IOException {
        ActuatorProbe.INFO.clear();
        ActuatorProbe.INFO.putAll(infoFromRealConfig());

        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebConfig.class, SecurityConfig.class, ActuatorProbe.class);
        context.addBeanFactoryPostProcessor(beanFactory -> {
            beanFactory.registerSingleton("userDetailsService", mock(CustomUserDetailsService.class));
            beanFactory.registerSingleton("authEntryPoints", new RestAuthEntryPoints(JsonMapper.builder().build()));
        });
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    // 예전에는 info 가 누구에게나 열려 있었다(anyRequest().permitAll()). 빌드 시각은 공격자에게 패치 시점을 알려 주므로 로그인부터 요구한다.
    @Test
    @DisplayName("로그인하지 않으면 401 UNAUTHORIZED")
    void rejectsAnonymousWith401() throws Exception {
        // given: 로그인하지 않은 요청

        // when & then: 앱 정보는 401 과 인증 필요 오류로 막힌다
        mvc.perform(get("/actuator/info"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    // 권한 상속(SYSTEM_ADMIN > HR_ADMIN)을 잘못 쓰면 인사관리자도 통과하기 쉽다. 시스템 관리자 "만" 이라는 경계를 본다.
    @Test
    @DisplayName("인사관리자는 403 FORBIDDEN")
    void rejectsHrAdminWith403() throws Exception {
        // given: 인사관리자로 로그인한 요청
        UserPrincipal hrAdmin = login(Role.HR_ADMIN, false);

        // when & then: 앱 정보는 403 으로 막힌다
        mvc.perform(get("/actuator/info").with(user(hrAdmin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    // 하위 경로로 규칙을 건너뛰지 못하게 /actuator/info/** 도 같은 규칙이다.
    @Test
    @DisplayName("하위 경로도 인사관리자는 403 FORBIDDEN")
    void rejectsHrAdminOnSubPathWith403() throws Exception {
        // given: 인사관리자로 로그인한 요청
        UserPrincipal hrAdmin = login(Role.HR_ADMIN, false);

        // when & then: /actuator/info 아래 경로도 403
        mvc.perform(get("/actuator/info/build").with(user(hrAdmin)))
                .andExpect(status().isForbidden());
    }

    // 사용자 결정: 시스템 관리자는 앱 이름·짧은 설명·빌드 시각을 본다. 설정(application.yml·buildInfo)이 빠지면 여기서 드러난다.
    @Test
    @DisplayName("시스템 관리자는 앱 이름 설명 빌드 시각을 본다")
    void systemAdminSeesNameDescriptionAndBuildTime() throws Exception {
        // given: 시스템 관리자로 로그인한 요청
        UserPrincipal admin = login(Role.SYSTEM_ADMIN, true);

        // when & then: 200 과 함께 이름·설명·빌드 시각이 있고, 버전·묶음 이름은 싣지 않는다
        mvc.perform(get("/actuator/info").with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app.name").value("연차관리 시스템"))
                .andExpect(jsonPath("$.app.description").value("회사 연차/반차 관리 시스템"))
                .andExpect(jsonPath("$.build.time").isNotEmpty())
                .andExpect(jsonPath("$.build.version").doesNotExist())
                .andExpect(jsonPath("$.build.artifact").doesNotExist());
    }

    // 컨테이너 상태 검사(HEALTHCHECK)는 로그인 없이 /actuator/health 를 부른다. info 규칙을 넣다가 함께 막히면 늘 unhealthy 가 된다.
    @Test
    @DisplayName("health 는 로그인하지 않아도 열린다")
    void healthStaysPublic() throws Exception {
        // given: 로그인하지 않은 요청

        // when & then: 200 과 상태 값
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    // /actuator 주소 목록은 로그인 없이 "어떤 기능이 있는 Spring Boot 서버인지" 알려 준다. 쓰는 곳이 없어 끈다(2026-11-17 사용자 결정).
    // 이 시험은 액추에이터를 띄우지 않으므로 실제 application.yml 의 설정 값을 본다.
    @Test
    @DisplayName("액추에이터 주소 목록은 꺼져 있다")
    void actuatorLinkListIsDisabled() throws IOException {
        // given: 실제 application.yml
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"));

        // when: 주소 목록 설정 값을 읽는다
        Object discovery = yaml.stream()
                .map(source -> source.getProperty("management.endpoints.web.discovery.enabled"))
                .filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);

        // then: false 로 꺼져 있다(없으면 Boot 기본값 true 라 목록이 열린다)
        assertThat(discovery).hasToString("false");
    }

    /**
     * Boot 의 info 자동 설정(앱 정보 출처 = 설정의 info.*, 빌드 정보)에 실제 application.yml 과 빌드가 만든 build-info.properties 를 넣어
     * /actuator/info 가 돌려줄 내용을 만든다.
     */
    private static Map<String, Object> infoFromRealConfig() throws IOException {
        assertThat(new ClassPathResource("META-INF/build-info.properties").exists())
                .as("빌드가 build-info.properties 를 만들어야 한다(build.gradle.kts 의 springBoot.buildInfo)")
                .isTrue();
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"));
        Map<String, Object> info = new LinkedHashMap<>();
        new ApplicationContextRunner()
                .withInitializer(ctx -> yaml.forEach(source -> ctx.getEnvironment().getPropertySources().addLast(source)))
                .withConfiguration(AutoConfigurations.of(ProjectInfoAutoConfiguration.class,
                        InfoContributorAutoConfiguration.class))
                .run(ctx -> info.putAll(new InfoEndpoint(
                        ctx.getBeanProvider(InfoContributor.class).orderedStream().toList()).info()));
        return info;
    }

    // 주어진 역할로 로그인한 직원. 액추에이터 경로는 계정 상태 필터(/api/** 만)를 지나지 않아 DB 를 다시 읽지 않는다
    private static UserPrincipal login(Role role, boolean systemAccount) {
        Employee employee = Employee.builder().email("user@company.com").passwordHash("hash").name("홍길동")
                .systemAccount(systemAccount).role(role).build();
        ReflectionTestUtils.setField(employee, "id", 7L);
        return UserPrincipal.from(employee);
    }
}
