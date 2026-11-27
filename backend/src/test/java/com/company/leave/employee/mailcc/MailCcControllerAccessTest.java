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
    @DisplayName("일반 직원도 자기 참조 대상을 보고 저장하고 고를 수 있는 목록을 본다")
    void employeeCanViewSaveAndListOwnCcCandidates() throws Exception {
        // given: 7번 사원으로 로그인
        loginAs(7L, Role.EMPLOYEE);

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
    @DisplayName("로그인하지 않으면 보거나 저장할 수 없다")
    void anonymousCannotViewOrSave() throws Exception {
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
    @DisplayName("목록이 없으면 저장하지 않는다")
    void doesNotSaveWithoutList() throws Exception {
        // given: 7번 사원으로 로그인
        loginAs(7L, Role.EMPLOYEE);

        // when & then: ccEmployeeIds 없는 본문 → 400, 저장 안 함
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        verify(service, never()).save(anyLong(), any());
    }

    // 고른 사람을 모두 해제하는 것은 정상 동작(재직자 전원에게 보내는 기본으로 돌아가기)이라 막으면 안 된다.
    @Test
    @DisplayName("빈 목록은 전체에게 보내는 기본으로 저장한다")
    void emptyListSavesAsDefaultSendToAll() throws Exception {
        // given: 7번 팀장으로 로그인
        loginAs(7L, Role.TEAM_LEAD);

        // when: 빈 목록 저장 → 200
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ccEmployeeIds\":[]}")).andExpect(status().isOk());

        // then: 빈 목록 그대로 서비스에 넘긴다
        verify(service).save(eq(7L), eq(List.of()));
    }

    // 입구(@Size)에서 인원 상한을 막으면 "입력값이 올바르지 않습니다."만 보여 무엇을 고쳐야 할지 알 수 없었다.
    // 201명 목록도 서비스까지 가서 서비스의 안내 문구가 그대로 화면에 보여야 한다.
    @Test
    @DisplayName("200명을 넘게 고르면 참조 인원 상한 안내 문구가 그대로 보인다")
    void tooManyCcShowsServiceLimitMessage() throws Exception {
        // given: 7번 사원으로 로그인, 서비스는 201명이면 상한 안내로 거절
        loginAs(7L, Role.EMPLOYEE);
        String limitMessage = "참조는 " + MailCcService.MAX_SELECTED + "명까지 고를 수 있습니다.";
        org.mockito.Mockito.when(service.save(eq(7L), any())).thenThrow(
                new com.company.leave.common.exception.BusinessException(
                        com.company.leave.common.exception.ErrorCode.INVALID_INPUT, limitMessage));
        String ids = java.util.stream.LongStream.rangeClosed(100, 100 + MailCcService.MAX_SELECTED)
                .mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(","));

        // when & then: 201명 저장 → 400, 문구는 서비스의 상한 안내
        mvc.perform(put("/api/employees/me/mail-cc").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ccEmployeeIds\":[" + ids + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.error.message").value(limitMessage));
    }

    /** 주어진 ID·권한의 직원으로 로그인한 상태를 만든다. */
    private void loginAs(long id, Role role) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
