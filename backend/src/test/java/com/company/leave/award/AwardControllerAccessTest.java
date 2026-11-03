package com.company.leave.award;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 일반 포상 API 인가: 항목 보기·신청·내 기록·철회는 모든 직원, 항목 관리·자동 승인 스위치·목록·승인·반려·지급·회수는
 * 인사관리자·시스템 관리자만(팀장은 결재하지 않는다). DB 는 기동하지 않는다.
 * <p>근거: 2026-10-23 사용자 결정 3("결재는 인사관리자·시스템 관리자만"), AwardController 의 @PreAuthorize.
 */
@DisplayName("일반 포상 API 인가")
class AwardControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String ITEM = "{\"name\":\"프로젝트 완성\",\"days\":2}";

    private AnnotationConfigApplicationContext context;
    private AwardService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(AwardService.class);
        context.register(MethodSecurity.class);
        context.registerBean(AwardService.class, () -> service);
        context.registerBean(AwardController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(AwardController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    /** 인사관리자만 쓰는 요청들 */
    private static List<MockHttpServletRequestBuilder> adminRequests() {
        return List.of(
                post("/api/awards/items").contentType(MediaType.APPLICATION_JSON).content(ITEM),
                put("/api/awards/items/1").contentType(MediaType.APPLICATION_JSON).content(ITEM),
                delete("/api/awards/items/1"),
                put("/api/awards/settings").contentType(MediaType.APPLICATION_JSON).content("{\"autoApprove\":true}"),
                get("/api/awards"),
                post("/api/awards/5/approve"),
                post("/api/awards/5/reject").contentType(MediaType.APPLICATION_JSON).content("{}"),
                post("/api/awards/grants").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemId\":1,\"employeeIds\":[7]}"),
                post("/api/awards/5/revoke").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"중복\"}"));
    }

    // 팀장도 포상은 결재하지 않는다(사용자 결정 3). 사원·팀장 모두 관리 요청은 403 이고 서비스까지 가지 않는다.
    @Test
    @DisplayName("사원과 팀장은 항목 관리 결재 지급 회수를 할 수 없다")
    void employeeAndLeadCannotManageApproveGrantOrRevoke() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            authenticate(role, 7L);
            for (MockHttpServletRequestBuilder request : adminRequests()) {
                // when & then: 403
                mvc.perform(request).andExpect(status().isForbidden());
            }
        }
        // then: 서비스는 불리지 않았다
        verifyNoInteractions(service);
    }

    // 인사관리자와 시스템 관리자는 모두 쓸 수 있다(시스템 관리자는 인사관리자를 포함한다).
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 관리 요청을 쓸 수 있다")
    void hrAndSystemAdminCanUseAdminRequests() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(role, 1L);
            for (MockHttpServletRequestBuilder request : adminRequests()) {
                // when & then: 200
                mvc.perform(request).andExpect(status().isOk());
            }
        }
        // then: 처리자는 로그인한 사람(1번)이다
        verify(service, times(2)).approve(5L, 1L);
    }

    // 신청·철회·내 기록은 누구나, 그리고 언제나 로그인한 본인 이름으로 한다(주소에 직원 ID 를 받지 않는다).
    @Test
    @DisplayName("직원은 항목을 보고 본인 이름으로 신청하고 철회한다")
    void employeeViewsItemsAndAppliesAndWithdrawsOwn() throws Exception {
        // given: 사원 7번으로 로그인
        authenticate(Role.EMPLOYEE, 7L);

        // when & then: 항목·설정·내 기록 조회, 신청, 철회 모두 200
        mvc.perform(get("/api/awards/items")).andExpect(status().isOk());
        mvc.perform(get("/api/awards/settings")).andExpect(status().isOk());
        mvc.perform(get("/api/awards/me")).andExpect(status().isOk());
        mvc.perform(post("/api/awards").contentType(MediaType.APPLICATION_JSON).content("{\"itemId\":1}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/awards/5/withdraw")).andExpect(status().isOk());

        // then: 모두 7번으로 처리했다
        verify(service).mine(7L);
        verify(service).apply(eq(7L), any());
        verify(service).withdraw(5L, 7L);
    }

    // 지급은 한 번에 200명까지다. 넘으면 서비스까지 가기 전에 400 이다.
    @Test
    @DisplayName("지급은 한 번에 200명을 넘으면 400")
    void grantOver200EmployeesAtOnceGets400() throws Exception {
        // given: 인사관리자, 201명
        authenticate(Role.HR_ADMIN, 1L);
        String ids = java.util.stream.IntStream.rangeClosed(1, 201).mapToObj(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));

        // when & then: 400, 서비스는 불리지 않음
        mvc.perform(post("/api/awards/grants").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemId\":1,\"employeeIds\":[" + ids + "]}"))
                .andExpect(status().isBadRequest());
        verify(service, never()).grant(anyLong(), any());
    }

    // 주어진 권한·ID 의 직원으로 로그인 상태를 만든다(시스템 관리자면 시스템 계정)
    private void authenticate(Role role, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role)
                .systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
