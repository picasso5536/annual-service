package com.company.leave.department;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.EmployeeService;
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
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 부서 API 인가: 목록은 누구나, 만들기·고치기·옮기기·지우기·팀장 지정은 인사관리자·시스템 관리자만. DB는 기동하지 않는다.
 * <p>부서 구조는 결재 경로(위로 올라가며 처음 만나는 부서장)를 정하므로 팀장이 바꿀 수 있으면 자기 결재 범위를 넓힐 수 있다.
 * 근거: docs/policy/policy-overview.md 6장(결재), 13장(부서와 팀장).
 */
@DisplayName("부서 API 인가")
class DepartmentControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String BODY = "{\"name\":\"개발팀\",\"parentId\":1}";
    private static final String LEAD_BODY = "{\"employeeId\":7,\"replaceLead\":true}";

    private AnnotationConfigApplicationContext context;
    private DepartmentService service;
    private EmployeeService employeeService;
    private MockMvc mvc;

    /** 메서드 보안(@PreAuthorize)을 켠 작은 스프링 컨텍스트에 컨트롤러와 가짜 서비스를 올리고 MockMvc 로 감싼다. */
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(DepartmentService.class);
        context.register(MethodSecurity.class);
        employeeService = mock(EmployeeService.class);
        context.registerBean(DepartmentService.class, () -> service);
        context.registerBean(EmployeeService.class, () -> employeeService);
        context.registerBean(DepartmentController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(DepartmentController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    /** 로그인 상태와 컨텍스트를 정리한다. */
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 캘린더 부서 탭·부서 필터 등 일반 화면도 부서 목록을 쓰므로 막으면 안 된다.
    @Test
    @DisplayName("일반 직원도 부서 목록을 트리나 평면으로 볼 수 있다")
    void employeeCanViewDepartmentTreeOrFlatList() throws Exception {
        // given: 사원으로 로그인
        authenticate(Set.of(Role.EMPLOYEE));
        // when: 트리·평면 목록 조회 → 200
        mvc.perform(get("/api/departments")).andExpect(status().isOk());
        mvc.perform(get("/api/departments").param("view", "flat")).andExpect(status().isOk());
        // then: view 값에 따라 각각 트리·평면 조회를 부른다
        verify(service).getTree();
        verify(service).getFlat();
    }

    // 팀장은 부서 관련 화면을 많이 쓰지만 부서 구조를 바꾸는 권한은 없다. 네 가지 변경 API 를 모두 확인한다.
    @Test
    @DisplayName("일반 직원과 팀장은 부서를 만들거나 고치거나 옮기거나 지울 수 없다")
    void employeeAndLeadCannotManageDepartments() throws Exception {
        // when & then: 사원·팀장 각각 만들기·고치기·옮기기·지우기 → 모두 403
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            authenticate(Set.of(role));
            mvc.perform(post("/api/departments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/departments/5").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
            mvc.perform(patch("/api/departments/5/move").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"newParentId\":2}")).andExpect(status().isForbidden());
            mvc.perform(delete("/api/departments/5")).andExpect(status().isForbidden());
            mvc.perform(put("/api/departments/5/lead").contentType(MediaType.APPLICATION_JSON)
                    .content(LEAD_BODY)).andExpect(status().isForbidden());
        }
        // then: 서비스의 변경 메서드는 한 번도 불리지 않는다
        verify(service, never()).create(any());
        verify(service, never()).update(anyLong(), any());
        verify(service, never()).move(anyLong(), any());
        verify(service, never()).delete(anyLong());
        verify(employeeService, never()).assignDepartmentLead(any(), any(), any(), anyBoolean());
    }

    // 시스템 관리자는 HR 과 같은 권한이다. 제한이 너무 좁아 관리자까지 막지 않는지 본다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 부서를 관리할 수 있다")
    void hrAndSystemAdminCanManageDepartments() throws Exception {
        // when: 인사관리자·시스템 관리자 각각 네 가지 변경 → 모두 200
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            authenticate(Set.of(role));
            mvc.perform(post("/api/departments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/departments/5").contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk());
            mvc.perform(patch("/api/departments/5/move").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"newParentId\":2}")).andExpect(status().isOk());
            mvc.perform(delete("/api/departments/5")).andExpect(status().isOk());
            mvc.perform(put("/api/departments/5/lead").contentType(MediaType.APPLICATION_JSON)
                    .content(LEAD_BODY)).andExpect(status().isOk());
        }
        // then: 두 사람 몫으로 각 메서드가 두 번씩, 경로의 부서 5 로 불린다
        verify(service, times(2)).create(any());
        verify(service, times(2)).update(eq(5L), any());
        verify(service, times(2)).move(eq(5L), any());
        verify(service, times(2)).delete(5L);
        // then: 팀장 지정은 로그인한 사람(1번)·부서 5·고른 사람 7·교체 확인으로 불린다
        verify(employeeService, times(2)).assignDepartmentLead(1L, 5L, 7L, true);
    }

    // 이름 없는 부서는 트리·필터·리포트 경로에서 구분할 수 없다. 공백만 있는 이름도 빈 이름으로 본다.
    @Test
    @DisplayName("부서 이름이 비어 있으면 400이고 만들지 않는다")
    void blankDepartmentNameReturns400() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 공백 이름으로 만들기, 이름 없이 고치기 → 400, 서비스는 불리지 않는다
        mvc.perform(post("/api/departments").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/departments/5").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verify(service, never()).create(any());
        verify(service, never()).update(anyLong(), any());
    }

    /** 주어진 권한 중 가장 높은 것으로 로그인한다. 시스템 관리자면 관리 전용 계정으로 만든다. */
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
