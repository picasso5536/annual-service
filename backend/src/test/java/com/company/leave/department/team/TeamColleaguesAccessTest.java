package com.company.leave.department.team;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 팀 API 중 같은 부서 동료 현황({@code GET /api/team/colleagues}): 로그인한 누구나, 본인 기준으로만 본다.
 *
 * <p>규칙 출처: 2026-10-21 사용자 요청(팀 메뉴를 사원에게도, 팀원 현황만). 팀 컨트롤러는 클래스 전체가
 * 팀장 이상 제한이라, 이 API 의 메서드 권한이 그 제한을 덮어쓰는지 확인한다. 나머지 팀 API(팀장용 팀원 현황·설정)가
 * 사원에게 계속 막혀 있는지는 {@link TeamControllerAccessTest} 가 본다. DB는 기동하지 않는다.
 */
@DisplayName("팀 API 권한: 같은 부서 동료 현황")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TeamColleaguesAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private TeamService service;
    private MockMvc mvc;

    // 공통 준비: 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스만 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(TeamService.class);
        context.register(MethodSecurity.class);
        context.registerBean(TeamService.class, () -> service);
        context.registerBean(TeamController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(TeamController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 사원도 팀 메뉴에서 동료 현황을 봐야 한다. 클래스의 팀장 이상 제한에 걸려 403 이 나면 메뉴가 빈 화면이 된다.
    @ParameterizedTest
    @EnumSource(Role.class)
    void 모든_역할이_본인_기준으로_동료_현황을_본다(Role role) throws Exception {
        // given: 이 역할로 로그인
        authenticate(role, 13L);

        // when & then: 200, 서비스는 로그인한 본인 ID 로 부른다
        mvc.perform(get("/api/team/colleagues")).andExpect(status().isOk());
        verify(service).colleagues(13L);
    }

    private void authenticate(Role role, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
