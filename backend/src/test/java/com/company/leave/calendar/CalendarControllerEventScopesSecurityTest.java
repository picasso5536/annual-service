package com.company.leave.calendar;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.dto.CalendarDtos;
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
 * 실제 메서드 인가 프록시로 일정 등록 범위 API 의 권한을 검증한다. DB 는 기동하지 않는다.
 * 일정 추가는 팀장·인사관리자·시스템 관리자만 할 수 있으므로, 범위 선택지(GET /api/calendar/event-scopes)도
 * 같은 역할에만 열려 있어야 한다. 근거: docs/policy/policy-overview.md 11장(일정 추가), CalendarController 의 @PreAuthorize.
 */
@DisplayName("일정 등록 범위 API 인가")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class CalendarControllerEventScopesSecurityTest {

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private CalendarService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올려, @PreAuthorize 가 실제로 걸린 MockMvc 를 준비한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(CalendarService.class);
        context.register(MethodSecurity.class);
        context.registerBean(CalendarService.class, () -> service);
        context.registerBean(CalendarController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(CalendarController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    /** 일반 직원은 일정을 만들 수 없으므로, 부서 목록 같은 내부 정보가 서비스까지 가기 전에 막혀야 한다. */
    @Test
    void 일반_직원은_403이고_서비스를_호출하지_않는다() throws Exception {
        // given: 일반 직원으로 로그인
        authenticate(Role.EMPLOYEE);

        // when & then: 범위 목록 요청은 403
        mvc.perform(get("/api/calendar/event-scopes")).andExpect(status().isForbidden());

        // then: 서비스는 아예 불리지 않는다
        verifyNoInteractions(service);
    }

    /** 팀장은 맡은 부서 일정을 만들 수 있어 목록을 받아야 하고, 응답 JSON 모양(scope·departmentId·label)도 화면과 맞아야 한다. */
    @Test
    void 팀장은_범위_목록을_받는다() throws Exception {
        // given: 팀장으로 로그인, 서비스는 플랫폼파트 일정 하나를 돌려준다
        authenticate(Role.TEAM_LEAD);
        when(service.eventScopes(any())).thenReturn(List.of(
                new CalendarDtos.EventScopeOption(CalendarEventScope.DEPARTMENT, 3L, "플랫폼파트 일정")));

        // when & then: 200 이고 응답 data 에 범위·부서 ID·이름이 그대로 실린다
        mvc.perform(get("/api/calendar/event-scopes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].scope").value("DEPARTMENT"))
                .andExpect(jsonPath("$.data[0].departmentId").value(3))
                .andExpect(jsonPath("$.data[0].label").value("플랫폼파트 일정"));
        // then: 서비스가 한 번 불렸다
        verify(service).eventScopes(any());
    }

    /** 관리자 역할(인사관리자·시스템 관리자)은 전체·모든 부서 일정을 만들 수 있으니 막히면 안 된다. */
    @Test
    void 인사관리자와_시스템_관리자도_호출할_수_있다() throws Exception {
        // given: 서비스는 빈 목록을 돌려준다
        when(service.eventScopes(any())).thenReturn(List.of());
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 해당 역할로 로그인
            authenticate(role);
            // when & then: 200
            mvc.perform(get("/api/calendar/event-scopes")).andExpect(status().isOk());
        }
    }

    // 주어진 역할의 직원(시스템 관리자면 시스템 계정)을 로그인 상태로 둔다
    private void authenticate(Role role) {
        Employee employee = Employee.builder().email("user").name("직원").role(role)
                .systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
