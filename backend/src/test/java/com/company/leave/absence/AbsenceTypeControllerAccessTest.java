package com.company.leave.absence;

import static org.mockito.Mockito.mock;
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
 * 휴직 종류 API 인가: 목록은 로그인한 누구나(사원이 휴직을 신청할 때 고른다), 추가·수정·순서 바꾸기·지우기는
 * 인사관리자·시스템 관리자만(휴가 종류·직급과 같다). DB 는 기동하지 않는다.
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 2("휴직 종류는 관리자가 정책 화면에서 관리"),
 * AbsenceTypeController 의 @PreAuthorize.
 */
@DisplayName("휴직 종류 API 인가")
class AbsenceTypeControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String TYPE =
            "{\"name\":\"육아휴직\",\"category\":\"STATUTORY\",\"countsAsAttendance\":true,"
                    + "\"maxAmount\":18,\"maxUnit\":\"MONTHS\",\"reasonRequired\":false}";

    private AnnotationConfigApplicationContext context;
    private AbsenceTypeService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(AbsenceTypeService.class);
        context.register(MethodSecurity.class);
        context.registerBean(AbsenceTypeService.class, () -> service);
        context.registerBean(AbsenceTypeController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(AbsenceTypeController.class))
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
                post("/api/absence-types").contentType(MediaType.APPLICATION_JSON).content(TYPE),
                put("/api/absence-types/1").contentType(MediaType.APPLICATION_JSON).content(TYPE),
                put("/api/absence-types/order").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[2,1]}"),
                delete("/api/absence-types/1"));
    }

    // 사원·팀장도 신청하려면 종류 목록은 봐야 한다. 관리 요청은 403 이고 서비스까지 가지 않는다.
    @Test
    @DisplayName("사원과 팀장은 목록만 보고 추가 수정 순서 바꾸기 삭제는 할 수 없다")
    void employeeAndLeadCanListButNotManage() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            authenticate(role, 7L);
            // when & then: 목록은 200
            mvc.perform(get("/api/absence-types")).andExpect(status().isOk());
            for (MockHttpServletRequestBuilder request : adminRequests()) {
                // when & then: 관리 요청은 403
                mvc.perform(request).andExpect(status().isForbidden());
            }
        }
        // then: 서비스는 목록만 두 번 불렸다
        verify(service, times(2)).list();
    }

    // 인사관리자와 시스템 관리자는 모두 쓸 수 있다(시스템 관리자는 인사관리자를 포함한다).
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 관리 요청을 쓸 수 있다")
    void hrAndSystemAdminCanManage() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(role, 1L);
            for (MockHttpServletRequestBuilder request : adminRequests()) {
                // when & then: 200
                mvc.perform(request).andExpect(status().isOk());
            }
        }
        // then: 지우기가 두 번 불렸다
        verify(service, times(2)).delete(1L);
    }

    // 61자 이름이나 줄바꿈이 든 이름은 서비스에 가기 전에 400 이다(@Size·@SingleLine). 줄바꿈 이름은 엑셀을 깨뜨렸다(ZAP Z1).
    @Test
    @DisplayName("61자 이름과 줄바꿈이 든 이름은 서비스 전에 400")
    void rejectsLongOrMultiLineNameBeforeService() throws Exception {
        // given: 인사관리자
        authenticate(Role.HR_ADMIN, 1L);
        for (String name : List.of("가".repeat(61), "육아\\r휴직")) {
            String body = TYPE.replace("육아휴직", name);
            // when & then: 400
            mvc.perform(post("/api/absence-types").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        // then: 서비스는 불리지 않았다
        verifyNoInteractions(service);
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
