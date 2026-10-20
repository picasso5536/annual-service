package com.company.leave.employee.mailcc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 * 개인 설정 › 휴가 메일 참조 API 인가: 로그인한 누구나 자기 것만 보고 바꾼다(주소에 다른 사람 ID 가 없다).
 * 로그인하지 않으면 서비스에 닿지 않는다. DB는 기동하지 않는다.
 */
@DisplayName("휴가 메일 참조 API 인가")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MailCcControllerAccessTest {

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private MailCcService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(MailCcService.class);
        context.register(MethodSecurity.class);
        context.registerBean(MailCcService.class, () -> service);
        context.registerBean(MailCcController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(MailCcController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @Test
    void 일반_직원도_자기_참조_대상을_보고_저장하고_고를_수_있는_목록을_본다() throws Exception {
        로그인(7L, Role.EMPLOYEE);

        mvc.perform(get("/api/employees/me/mail-cc")).andExpect(status().isOk());
        mvc.perform(get("/api/employees/me/mail-cc/candidates")).andExpect(status().isOk());
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[3,4]}")).andExpect(status().isOk());

        // 언제나 로그인한 본인 ID 로만 부른다
        verify(service).selected(7L);
        verify(service).candidates(7L);
        verify(service).save(7L, List.of(3L, 4L));
    }

    @Test
    void 로그인하지_않으면_보거나_저장할_수_없다() throws Exception {
        mvc.perform(get("/api/employees/me/mail-cc")).andExpect(result ->
                org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isGreaterThanOrEqualTo(400));
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[3]}")).andExpect(result ->
                org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus()).isGreaterThanOrEqualTo(400));

        verifyNoInteractions(service);
    }

    @Test
    void 목록이_없으면_저장하지_않는다() throws Exception {
        로그인(7L, Role.EMPLOYEE);

        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        verify(service, never()).save(anyLong(), any());
    }

    @Test
    void 빈_목록은_전체에게_보내는_기본으로_저장한다() throws Exception {
        로그인(7L, Role.TEAM_LEAD);

        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[]}")).andExpect(status().isOk());

        verify(service).save(eq(7L), eq(List.of()));
    }

    private void 로그인(long id, Role role) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
