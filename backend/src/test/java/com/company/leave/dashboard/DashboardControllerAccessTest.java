package com.company.leave.dashboard;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 대시보드 API 인가: 개인 대시보드는 로그인한 본인 것, 전사 대시보드는 인사관리자·시스템 관리자만. DB는 기동하지 않는다.
 * 전사 대시보드와 직원별 사용(리포트 › 회사 현황)에는 모든 직원의 연차 숫자가 있어 팀장에게도 열면 안 된다.
 * 근거: DashboardController 의 @PreAuthorize, CLAUDE.md(역할과 SecurityUtils.currentEmployeeId).
 */
@DisplayName("대시보드 API 인가")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DashboardControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private DashboardService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올려, @PreAuthorize 가 실제로 걸린 MockMvc 를 준비한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(DashboardService.class);
        context.register(MethodSecurity.class);
        context.registerBean(DashboardService.class, () -> service);
        context.registerBean(DashboardController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(DashboardController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 주소에 직원 ID 를 받지 않고 로그인 정보에서 꺼내야 남의 대시보드(잔액 등)를 볼 수 없다
    @Test
    void 개인_대시보드는_로그인한_본인_id로_조회한다() throws Exception {
        // given: 직원 7로 로그인
        authenticate(Set.of(Role.EMPLOYEE), 7L);
        // when & then: 개인 대시보드 요청은 200
        mvc.perform(get("/api/dashboard/me")).andExpect(status().isOk());
        // then: 직원 7로 조회했다
        verify(service).personal(7L);
    }

    // 팀장은 역할 순서상 인사관리자 아래라 전사 숫자를 볼 수 없어야 한다
    @Test
    void 일반_직원과_팀장은_전사_대시보드를_볼_수_없다() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 직원 또는 팀장으로 로그인
            authenticate(Set.of(role), 7L);
            // when & then: 전사 대시보드 요청은 403
            mvc.perform(get("/api/dashboard/admin")).andExpect(status().isForbidden());
        }
        // then: 서비스는 불리지 않았다
        verify(service, never()).admin();
    }

    // 시스템 관리자는 인사관리자를 포함하는 역할이라 함께 통과해야 한다
    @Test
    void 인사관리자와_시스템_관리자는_전사_대시보드를_본다() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(Set.of(role), 1L);
            // when & then: 전사 대시보드 요청은 200
            mvc.perform(get("/api/dashboard/admin")).andExpect(status().isOk());
        }
        // then: 두 번 모두 서비스까지 갔다
        verify(service, times(2)).admin();
    }

    // 직원별 사용은 직원 한 명 한 명의 연차를 보여 주므로 전사 대시보드와 같은 권한이어야 한다
    @Test
    void 직원별_사용은_인사관리자와_시스템_관리자만_본다() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 직원 또는 팀장으로 로그인
            authenticate(Set.of(role), 7L);
            // when & then: 403
            mvc.perform(get("/api/dashboard/admin/employees")).andExpect(status().isForbidden());
        }
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(Set.of(role), 1L);
            // when & then: 200
            mvc.perform(get("/api/dashboard/admin/employees")).andExpect(status().isOk());
        }
        // then: 관리자 두 번만 서비스까지 갔다
        verify(service, times(2)).employeeUsage();
    }

    // 주어진 역할 중 가장 높은 역할, 주어진 ID 의 직원으로 로그인 상태를 만든다(시스템 관리자면 시스템 계정)
    private void authenticate(Set<Role> roles, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
