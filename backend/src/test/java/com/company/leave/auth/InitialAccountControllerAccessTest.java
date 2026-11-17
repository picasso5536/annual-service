package com.company.leave.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
 * 처음 관리 계정 변경 API(POST /api/auth/initial-account) 인가: 관리 전용 계정(SYSTEM_ADMIN)만 부를 수 있다. DB 는 기동하지 않는다.
 * <p>근거: docs/decisions/2026-11-12-initial-admin-account.md, InitialAccountController 의 @PreAuthorize.
 * 그 계정이 아직 처음 상태인지는 서비스가 본다(InitialAccountServiceTest).
 */
@DisplayName("처음 관리 계정 변경 API 인가")
class InitialAccountControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String BODY =
            "{\"currentPassword\":\"admin1234!\",\"newLoginId\":\"it-admin\",\"newPassword\":\"Leave#2026\"}";

    private AnnotationConfigApplicationContext context;
    private InitialAccountService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(InitialAccountService.class);
        context.register(MethodSecurity.class);
        context.registerBean(InitialAccountService.class, () -> service);
        context.registerBean(InitialAccountController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(InitialAccountController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 직원·팀장·인사관리자가 이 길로 자기 아이디를 바꾸면 사용자 관리의 규칙(아이디는 인사가 바꾼다)을 우회한다.
    @Test
    @DisplayName("사원·팀장·인사관리자는 처음 관리 계정 변경을 부를 수 없다")
    void nonSystemAdminCannotCallInitialAccountChange() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD, Role.HR_ADMIN)) {
            // given: 관리 전용 계정이 아닌 사람으로 로그인
            authenticate(role, 7L);
            // when & then: 403
            mvc.perform(post("/api/auth/initial-account").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
        }
        // then: 서비스는 불리지 않았다
        verifyNoInteractions(service);
    }

    // 처음 관리 계정(시스템 관리자)이 막히면 첫 로그인 변경을 할 수 없어 갇힌다. 본문은 그대로 서비스로 간다.
    @Test
    @DisplayName("관리 전용 계정은 부를 수 있고 본문이 그대로 서비스로 간다")
    void systemAdminCanCallAndBodyReachesService() throws Exception {
        // given: 관리 전용 계정(ID 1)으로 로그인
        authenticate(Role.SYSTEM_ADMIN, 1L);

        // when & then: 200
        mvc.perform(post("/api/auth/initial-account").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk());

        // then: 로그인한 사람의 ID 와 보낸 값이 그대로 넘어간다
        verify(service).change(eq(1L), argThat(r -> r.currentPassword().equals("admin1234!")
                && r.newLoginId().equals("it-admin") && r.newPassword().equals("Leave#2026")), any(), any());
    }

    // 주어진 권한·ID 의 직원으로 로그인 상태를 만든다(시스템 관리자면 시스템 계정)
    private void authenticate(Role role, Long id) {
        Employee employee = Employee.builder().email(role == Role.SYSTEM_ADMIN ? "admin" : "user@company.com")
                .name("사용자").role(role).systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
