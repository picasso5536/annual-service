package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
 * "아직 시작하지 않은 휴가 수" API 인가(Fable 점검 2026-11-12 L10). 연차 정책 저장(부여 기준·회계연도 시작일)과
 * 사용자 수정(입사일) 전에 경고를 띄울지 정하는 읽기 API 라, 그 두 저장과 같이 인사관리자·시스템 관리자만 부를 수 있다.
 * 팀장·일반 직원이 부르면 회사 전체 휴가 건수가 새어 나간다. DB는 기동하지 않는다(CLAUDE.md 권한 테스트 방식).
 */
@DisplayName("아직 시작하지 않은 휴가 수 API 인가")
class FutureLeaveCountControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private FutureLeaveCountService service;
    private MockMvc mvc;

    // 준비: 메서드 보안만 켠 스프링 컨텍스트에 가짜 서비스와 실제 컨트롤러를 올리고 MockMvc 로 호출한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(FutureLeaveCountService.class);
        context.register(MethodSecurity.class);
        context.registerBean(FutureLeaveCountService.class, () -> service);
        context.registerBean(FutureLeaveCountController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(FutureLeaveCountController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 정책 저장·사용자 수정을 못 하는 사람에게는 경고용 건수도 필요 없다. 팀장도 회사 전체 건수를 보면 안 된다.
    @Test
    @DisplayName("일반 직원과 팀장은 휴가 수를 볼 수 없다")
    void employeeAndLeadCannotReadCount() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 팀장 순서로 로그인
            authenticate(role);
            // when & then: 전체·한 직원 건수 모두 403
            mvc.perform(get("/api/leave-requests/future-count")).andExpect(status().isForbidden());
            mvc.perform(get("/api/leave-requests/future-count").param("employeeId", "7"))
                    .andExpect(status().isForbidden());
        }
        // then: 서비스는 한 번도 불리지 않는다
        verify(service, never()).countAll();
        verify(service, never()).countFor(anyLong());
    }

    // 인사관리자와 그보다 위인 시스템 관리자(admin)는 정책·사용자를 저장하므로 건수를 본다. employeeId 유무로 범위가 갈린다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 전체 또는 한 직원의 휴가 수를 본다")
    void hrAndSystemAdminReadAllOrOneEmployee() throws Exception {
        // given: 전체 12건, 7번 직원 2건
        when(service.countAll()).thenReturn(12L);
        when(service.countFor(7L)).thenReturn(2L);
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자, 시스템 관리자 순서로 로그인
            authenticate(role);
            // when & then: employeeId 가 없으면 전체, 있으면 그 직원 건수가 응답 data 에 담긴다
            mvc.perform(get("/api/leave-requests/future-count"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(12));
            mvc.perform(get("/api/leave-requests/future-count").param("employeeId", "7"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(2));
        }
        // then: 두 역할 각각 한 번씩 서비스에 전달
        verify(service, times(2)).countAll();
        verify(service, times(2)).countFor(7L);
    }

    // 준비: 주어진 역할을 가진 1번 직원으로 로그인한 상태를 만든다(SYSTEM_ADMIN 이면 시스템 계정)
    private void authenticate(Role role) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role)
                .systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
