package com.company.leave.dashboard;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.report.ReportScope;
import com.company.leave.report.ReportScopeService;
import com.company.leave.security.UserPrincipal;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
 * 대시보드 API 인가: 개인 대시보드는 로그인한 본인 것. 회사 현황(리포트 › 회사 현황)과 직원별 사용은 인사관리자·시스템 관리자는
 * 전체, 팀장은 맡은 팀(하위 포함) 범위, 사원은 못 본다(2026-10-23 사용자 요청: 팀장도 리포트를 팀 범위로). DB는 기동하지 않는다.
 * 근거: DashboardController 의 @PreAuthorize, CLAUDE.md(역할과 SecurityUtils.currentEmployeeId), ReportScopeService.
 */
@DisplayName("대시보드 API 인가")
class DashboardControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    /** 7번 팀장의 범위: 개발팀(2), 직원 7·8 */
    private static final ReportScope teamLeadScope = new ReportScope(Set.of(2L), Set.of(7L, 8L));

    private DashboardService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올려, @PreAuthorize 가 실제로 걸린 MockMvc 를 준비한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(DashboardService.class);
        ReportScopeService scopes = mock(ReportScopeService.class);
        when(scopes.of(7L)).thenReturn(teamLeadScope);
        when(scopes.of(1L)).thenReturn(ReportScope.ALL);
        context.register(MethodSecurity.class);
        context.registerBean(DashboardService.class, () -> service);
        context.registerBean(ReportScopeService.class, () -> scopes);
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
    @DisplayName("개인 대시보드는 로그인한 본인 id로 조회한다")
    void personalDashboardUsesSignedInId() throws Exception {
        // given: 직원 7로 로그인
        authenticate(Set.of(Role.EMPLOYEE), 7L);
        // when & then: 개인 대시보드 요청은 200
        mvc.perform(get("/api/dashboard/me")).andExpect(status().isOk());
        // then: 직원 7로 조회했다
        verify(service).personal(7L);
    }

    // 사원은 다른 사람의 연차 숫자를 볼 수 없다. 팀장에게 열면서 사원까지 열리면 안 된다.
    @Test
    @DisplayName("사원은 회사 현황과 직원별 사용을 볼 수 없다")
    void employeeCannotViewCompanyStatusOrUsage() throws Exception {
        // given: 사원으로 로그인
        authenticate(Set.of(Role.EMPLOYEE), 9L);
        // when & then: 둘 다 403
        mvc.perform(get("/api/dashboard/admin")).andExpect(status().isForbidden());
        mvc.perform(get("/api/dashboard/admin/employees")).andExpect(status().isForbidden());
        // then: 서비스는 불리지 않았다
        verify(service, never()).admin(any(), any(), any());
        verify(service, never()).employeeUsage(any());
    }

    // 팀장은 맡은 팀(하위 포함)만 본다. 범위는 로그인한 팀장으로 서버가 정한다.
    @Test
    @DisplayName("팀장은 맡은 팀 범위로 회사 현황과 직원별 사용을 본다")
    void leadViewsCompanyStatusAndUsageForLedTeams() throws Exception {
        // given: 7번 팀장으로 로그인
        authenticate(Set.of(Role.TEAM_LEAD), 7L);
        // when & then: 둘 다 200
        mvc.perform(get("/api/dashboard/admin")).andExpect(status().isOk());
        mvc.perform(get("/api/dashboard/admin/employees")).andExpect(status().isOk());
        // then: 7번의 범위로 서비스에 넘어갔다
        verify(service).admin(teamLeadScope, null, null);
        verify(service).employeeUsage(teamLeadScope);
    }

    // 시스템 관리자는 인사관리자를 포함하는 역할이라 함께 통과하고, 둘 다 범위 제한이 없다
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 전체를 본다")
    void hrAndSystemAdminViewEverything() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(Set.of(role), 1L);
            // when & then: 회사 현황·직원별 사용 모두 200
            mvc.perform(get("/api/dashboard/admin")).andExpect(status().isOk());
            mvc.perform(get("/api/dashboard/admin/employees")).andExpect(status().isOk());
        }
        // then: 두 번 모두 전체 범위로 서비스까지 갔다
        verify(service, times(2)).admin(ReportScope.ALL, null, null);
        verify(service, times(2)).employeeUsage(ReportScope.ALL);
    }

    // 그래프 기간(2026-10-26)은 "2025-07" 같은 달로 받는다. 형식이 틀리면 서비스까지 가지 않아야 한다.
    @Test
    @DisplayName("그래프 기간은 연 월로 받아 서비스에 넘긴다")
    void chartPeriodPassedAsYearMonthToService() throws Exception {
        // given: 7번 팀장으로 로그인
        authenticate(Set.of(Role.TEAM_LEAD), 7L);
        // when & then: 2025년 7월 ~ 2026년 6월은 200, 날짜 형식(2025-07-01)은 400
        mvc.perform(get("/api/dashboard/admin").param("from", "2025-07").param("to", "2026-06"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/dashboard/admin").param("from", "2025-07-01")).andExpect(status().isBadRequest());
        // then: 고른 달이 팀장 범위와 함께 넘어갔고, 틀린 형식은 불리지 않았다
        verify(service).admin(teamLeadScope, YearMonth.of(2025, 7), YearMonth.of(2026, 6));
        verify(service, times(1)).admin(any(), any(), any());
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
