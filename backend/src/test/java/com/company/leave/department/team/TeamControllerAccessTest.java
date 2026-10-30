package com.company.leave.department.team;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 팀 API: 팀장·인사관리자·시스템 관리자만. 사원은 403. 무엇을 다룰 수 있는지(맡은 부서·본인·팀장 없는 부서)는
 * 서비스가 로그인한 본인 기준으로 판단한다(다른 사람 id 를 받지 않음). DB는 기동하지 않는다.
 * <p>근거: docs/policy/policy-overview.md 6장 "자동 승인", docs/developer/developer-guide.md 11-3장(API 권한).
 */
@DisplayName("팀 API 권한")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TeamControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String BODY = "{\"departments\":[{\"departmentId\":3,\"requests\":true,\"cancellations\":false}]}";

    private AnnotationConfigApplicationContext context;
    private TeamService service;
    private MockMvc mvc;

    /** 메서드 보안(@PreAuthorize)을 켠 작은 스프링 컨텍스트에 컨트롤러와 가짜 서비스를 올리고 MockMvc 로 감싼다. */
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

    /** 로그인 상태와 컨텍스트를 정리한다. */
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 팀원 현황에는 동료의 잔여 연차·휴가 종류가 보이고, 설정은 팀원 휴가 자동 승인을 켠다. 사원에게 열리면 안 된다.
    @Test
    void 사원은_팀원_현황도_설정도_볼_수_없다() throws Exception {
        // given: 사원으로 로그인
        authenticate(Role.EMPLOYEE, 13L);

        // when & then: 현황·설정 조회·설정 저장 모두 403, 서비스는 불리지 않는다
        mvc.perform(get("/api/team/members")).andExpect(status().isForbidden());
        mvc.perform(get("/api/team/settings")).andExpect(status().isForbidden());
        mvc.perform(put("/api/team/settings").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verify(service, never()).members(anyLong());
        verify(service, never()).save(anyLong(), any());
    }

    // 위 권한은 아래 권한을 포함한다. 주소·본문으로 다른 사람 id 를 받지 않고 늘 로그인한 본인 id 로 서비스를 불러야 한다.
    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"})
    void 팀장_이상은_본인_기준으로_조회하고_저장한다(Role role) throws Exception {
        // given: 팀장·인사관리자·시스템 관리자 중 하나로, id 7 로 로그인
        authenticate(role, 7L);

        // when: 현황·설정 조회·설정 저장 → 모두 200
        mvc.perform(get("/api/team/members")).andExpect(status().isOk());
        mvc.perform(get("/api/team/settings")).andExpect(status().isOk());
        mvc.perform(put("/api/team/settings").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk());
        // then: 세 호출 모두 본인 id 7 로 서비스에 간다
        verify(service).members(7L);
        verify(service).settings(7L);
        verify(service).save(org.mockito.ArgumentMatchers.eq(7L), any());
    }

    // 부서 ID 가 빠지면 어느 부서 스위치인지 알 수 없다. 서비스까지 null 이 가면 권한 검사·저장에서 500 이 날 수 있다.
    @Test
    void 부서_ID_없이_보내면_저장하지_않는다() throws Exception {
        // given: 팀장으로 로그인
        authenticate(Role.TEAM_LEAD, 7L);

        // when & then: departmentId 없는 항목 → 400, 저장하지 않는다
        mvc.perform(put("/api/team/settings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"departments\":[{\"requests\":true,\"cancellations\":false}]}"))
                .andExpect(status().isBadRequest());
        verify(service, never()).save(anyLong(), any());
    }

    /** 주어진 권한·id 의 직원으로 로그인한 상태를 만든다. */
    private void authenticate(Role role, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
