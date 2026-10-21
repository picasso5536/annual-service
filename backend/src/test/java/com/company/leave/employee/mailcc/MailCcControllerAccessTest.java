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
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 개인 설정 › 휴가 메일 참조 API 인가: 로그인한 누구나 자기 것만 보고 바꾼다(주소에 다른 사람 ID 가 없다).
 * 로그인하지 않으면 서비스에 닿지 않는다. DB는 기동하지 않는다.
 * <p>근거: docs/policy/policy-overview.md 8-1장(휴가 메일 참조), docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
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

    /** 메서드 보안(@PreAuthorize)을 켠 작은 스프링 컨텍스트에 컨트롤러와 가짜 서비스를 올리고 MockMvc 로 감싼다. */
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

    /** 로그인 상태와 컨텍스트를 정리한다. */
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 개인 설정이라 권한 제한이 없어야 하고, 주소에 대상 ID 가 없으므로 다른 사람 설정을 건드릴 길이 없어야 한다.
    @Test
    void 일반_직원도_자기_참조_대상을_보고_저장하고_고를_수_있는_목록을_본다() throws Exception {
        // given: 7번 사원으로 로그인
        로그인(7L, Role.EMPLOYEE);

        // when: 조회·후보 목록·저장 세 API 호출 → 모두 200
        mvc.perform(get("/api/employees/me/mail-cc")).andExpect(status().isOk());
        mvc.perform(get("/api/employees/me/mail-cc/candidates")).andExpect(status().isOk());
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[3,4]}")).andExpect(status().isOk());

        // then: 언제나 로그인한 본인 ID 로만 부른다
        verify(service).selected(7L);
        verify(service).candidates(7L);
        verify(service).save(7L, List.of(3L, 4L));
    }

    // 로그인하지 않은 요청은 본인 ID 를 알 수 없으므로 서비스까지 가면 안 된다. 실제 앱에서는 보안 필터(/api/** 인증 필요)가
    // 먼저 401 로 막고, 이 테스트는 그 뒤의 한 겹인 컨트롤러의 @PreAuthorize("isAuthenticated()")가 막는지 본다.
    // 필터 없이 띄운 이 테스트에서는 응답 코드가 아니라 "인증 정보 없음" 예외로 막혔는지를 확인한다(다른 오류로 실패해도 통과하지 않게).
    @Test
    void 로그인하지_않으면_보거나_저장할_수_없다() throws Exception {
        // when & then: 로그인 없이 조회·저장 → @PreAuthorize 가 인증 정보 없음으로 거부
        mvc.perform(get("/api/employees/me/mail-cc")).andExpect(result ->
                org.assertj.core.api.Assertions.assertThat(result.getResolvedException())
                        .isInstanceOf(AuthenticationCredentialsNotFoundException.class));
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[3]}")).andExpect(result ->
                org.assertj.core.api.Assertions.assertThat(result.getResolvedException())
                        .isInstanceOf(AuthenticationCredentialsNotFoundException.class));

        // then: 서비스는 한 번도 불리지 않는다
        verifyNoInteractions(service);
    }

    // 목록 칸이 빠진 요청을 "빈 목록(전원에게 보냄)"으로 받으면 실수로 고른 사람이 모두 지워진다. 빠짐과 빈 목록은 달라야 한다.
    @Test
    void 목록이_없으면_저장하지_않는다() throws Exception {
        // given: 7번 사원으로 로그인
        로그인(7L, Role.EMPLOYEE);

        // when & then: ccEmployeeIds 없는 본문 → 400, 저장 안 함
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        verify(service, never()).save(anyLong(), any());
    }

    // 고른 사람을 모두 해제하는 것은 정상 동작(재직자 전원에게 보내는 기본으로 돌아가기)이라 막으면 안 된다.
    @Test
    void 빈_목록은_전체에게_보내는_기본으로_저장한다() throws Exception {
        // given: 7번 팀장으로 로그인
        로그인(7L, Role.TEAM_LEAD);

        // when: 빈 목록 저장 → 200
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[]}")).andExpect(status().isOk());

        // then: 빈 목록 그대로 서비스에 넘긴다
        verify(service).save(eq(7L), eq(List.of()));
    }

    /** 주어진 ID·권한의 직원으로 로그인한 상태를 만든다. */
    private void 로그인(long id, Role role) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
