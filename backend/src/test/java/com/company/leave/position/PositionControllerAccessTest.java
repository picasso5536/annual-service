package com.company.leave.position;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
 * 직급 API 인가: 목록·추가·이름 바꾸기·순서·지우기 모두 인사관리자·시스템 관리자만. DB 는 기동하지 않는다.
 * <p>근거: docs/decisions/2026-10-27-positions.md(직급은 인사관리자가 만들고 부여한다), PositionController 의 @PreAuthorize.
 */
@DisplayName("직급 API 인가")
class PositionControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String NAME = "{\"name\":\"선임\"}";

    private AnnotationConfigApplicationContext context;
    private PositionService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(PositionService.class);
        context.register(MethodSecurity.class);
        context.registerBean(PositionService.class, () -> service);
        context.registerBean(PositionController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(PositionController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    /** 직급 API 전부 */
    private static List<MockHttpServletRequestBuilder> allRequests() {
        return List.of(
                get("/api/positions"),
                post("/api/positions").contentType(MediaType.APPLICATION_JSON).content(NAME),
                put("/api/positions/3").contentType(MediaType.APPLICATION_JSON).content(NAME),
                put("/api/positions/order").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[3,1,2]}"),
                delete("/api/positions/3"));
    }

    // 직급은 인사관리자만 만들고 부여한다. 사원·팀장은 목록 조회도 403 이고 서비스까지 가지 않는다
    // (화면 표시용 직급 이름은 사용자 응답에 이미 들어 있다).
    @Test
    @DisplayName("사원과 팀장은 직급 API를 쓸 수 없다")
    void employeeAndTeamLeadCannotUsePositionApi() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            authenticate(role, 7L);
            for (MockHttpServletRequestBuilder request : allRequests()) {
                // when & then: 403
                mvc.perform(request).andExpect(status().isForbidden());
            }
        }
        // then: 서비스는 불리지 않았다
        verifyNoInteractions(service);
    }

    // 인사관리자와 시스템 관리자는 모두 쓸 수 있다(시스템 관리자는 인사관리자를 포함한다).
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 직급 API를 쓸 수 있다")
    void hrAndSystemAdminCanUsePositionApi() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(role, 1L);
            for (MockHttpServletRequestBuilder request : allRequests()) {
                // when & then: 200
                mvc.perform(request).andExpect(status().isOk());
            }
        }
    }

    // "order" 가 직급 id 자리({id})로 잘못 잡히면 이름 바꾸기가 불린다. 순서 바꾸기로 가는지 확인한다.
    @Test
    @DisplayName("순서 바꾸기 주소는 이름 바꾸기로 잡히지 않는다")
    void reorderPathIsNotMatchedAsRename() throws Exception {
        // given: 인사관리자
        authenticate(Role.HR_ADMIN, 1L);

        // when: 순서 바꾸기
        mvc.perform(put("/api/positions/order").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[2,1]}"))
                .andExpect(status().isOk());

        // then: 순서 바꾸기만 불렸다
        verify(service).reorder(any());
        verify(service, never()).rename(any(), any());
    }

    // 빈 이름·50자 넘는 이름은 서비스까지 가기 전에 400 이다.
    @Test
    @DisplayName("이름이 비었거나 50자를 넘으면 400")
    void blankOrOver50CharNameReturns400() throws Exception {
        // given: 인사관리자
        authenticate(Role.HR_ADMIN, 1L);

        // when & then: 빈 이름, 51자 이름 모두 400
        mvc.perform(post("/api/positions").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/positions").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "가".repeat(51) + "\"}"))
                .andExpect(status().isBadRequest());
        // then: 서비스는 불리지 않았다
        verify(service, never()).create(any());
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
