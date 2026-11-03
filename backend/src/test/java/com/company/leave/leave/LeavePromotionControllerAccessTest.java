package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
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
 * 연차 촉진 API 인가: 대상 조회와 발송은 인사관리자·시스템 관리자만. 발송자는 로그인한 관리자. DB는 기동하지 않는다.
 *
 * <p>촉진 대상 목록에는 다른 직원들의 남은 연차·사용 기한이 나오고, 발송은 전 직원에게 알림·메일을 보내므로
 * 컨트롤러 전체가 {@code hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')} 이다. 팀장도 쓸 수 없다.
 * 규칙: docs/policy/policy-overview.md 9장(대상 = 사용 기한이 오늘부터 1~6개월 안이고 남은 연차가 있는 재직자).
 * 부서 필터는 커밋 70eb730, 권한 하나·상위 권한 포함은 69739e1.
 */
@DisplayName("연차 촉진 API 인가")
class LeavePromotionControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private LeavePromotionService service;
    private MockMvc mvc;

    // 준비: 메서드 보안만 켠 스프링 컨텍스트에 가짜 촉진 서비스와 실제 컨트롤러를 올리고 MockMvc 로 호출한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(LeavePromotionService.class);
        context.register(MethodSecurity.class);
        context.registerBean(LeavePromotionService.class, () -> service);
        context.registerBean(LeavePromotionController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(LeavePromotionController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 다른 직원의 남은 연차를 보고 회사 이름으로 촉진 안내를 보내는 기능이라, 팀장을 포함한 일반 권한은 막는다.
    @Test
    @DisplayName("일반 직원과 팀장은 촉진 대상을 보거나 안내를 보낼 수 없다")
    void employeeAndLeadCannotViewTargetsOrSend() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 팀장 순서로 로그인
            authenticate(Set.of(role));
            // when & then: 대상 조회·발송 모두 403
            mvc.perform(get("/api/leave/promotion/targets")).andExpect(status().isForbidden());
            mvc.perform(post("/api/leave/promotion/send").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"employeeIds\":[3]}")).andExpect(status().isForbidden());
        }
        // then: 서비스는 전혀 호출되지 않음
        verifyNoInteractions(service);
    }

    // 화면이 값을 안 보내면 정책 기본인 "사용 기한 6개월 안"으로 조회하고, 고른 개월·검색어·부서는 그대로 넘겨야 한다.
    @Test
    @DisplayName("대상 조회는 기본 6개월이고 개월과 검색어와 고른 부서를 넘긴다")
    void targetQueryDefaults6MonthsAndPassesFilters() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when: 값 없이, 2개월+검색어 '연구소', 부서 3·4번으로 각각 조회
        mvc.perform(get("/api/leave/promotion/targets")).andExpect(status().isOk());
        mvc.perform(get("/api/leave/promotion/targets").param("months", "2").param("keyword", "연구소"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/leave/promotion/targets").param("departmentIds", "3,4"))
                .andExpect(status().isOk());
        // then: (6개월, 검색어 없음, 부서 없음)·(2개월, 연구소)·(6개월, 부서 3·4)로 서비스 호출
        verify(service).targets(6, null, List.of());
        verify(service).targets(2, "연구소", List.of());
        verify(service).targets(6, null, List.of(3L, 4L));
    }

    // 시스템 관리자(admin)도 인사관리자처럼 보낼 수 있고, 발송 이력의 보낸 사람은 요청 본문이 아니라 로그인한 사람이다.
    @Test
    @DisplayName("시스템 관리자가 보내면 고른 직원과 보낸 사람 id를 넘긴다")
    void systemAdminSendPassesSelectedEmployeesAndSenderId() throws Exception {
        // given: 시스템 관리자(1번)로 로그인
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when: 3·4번 직원에게 발송
        mvc.perform(post("/api/leave/promotion/send").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeIds\":[3,4]}")).andExpect(status().isOk());
        // then: 고른 직원 3·4번, 보낸 사람 1번으로 서비스 호출
        verify(service).send(List.of(3L, 4L), 1L);
    }

    // 받는 사람 목록은 필수(@NotEmpty)다. 빈 목록이나 값 없는 요청을 "아무도 안 보냄"으로 200 처리하지 않는다.
    @Test
    @DisplayName("아무도 고르지 않으면 400이고 보내지 않는다")
    void noSelectionGets400AndSendsNothing() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 빈 목록, 목록 없는 본문 모두 400
        mvc.perform(post("/api/leave/promotion/send").contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeIds\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/leave/promotion/send").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        // then: 발송도 조회도 하지 않음
        verify(service, never()).send(any(), any());
        verify(service, never()).targets(anyInt(), any(), any());
    }

    // 준비: 주어진 역할 중 가장 높은 것 하나를 가진 1번 직원으로 로그인한 상태를 만든다(SYSTEM_ADMIN 이면 시스템 계정)
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
