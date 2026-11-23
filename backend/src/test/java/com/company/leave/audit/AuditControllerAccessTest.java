package com.company.leave.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 이벤트 로그 API 의 권한과 조회 기간 입력: 목록과 연도 목록은 인사관리자 이상만 보고, 기간(from·to)은 YYYY-MM-DD 날짜로만 받는다.
 * DB 없이 컨트롤러와 가짜 서비스만 띄운다(CLAUDE.md 권한 테스트 방식).
 * <p>근거: docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 1단계·❓6(연도 고르기).
 * 기간 값 해석과 검사는 AuditLogPeriodTest.
 */
@DisplayName("이벤트 로그 API 권한과 기간 입력")
class AuditControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private AuditService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다(로그인 역할은 테스트마다 정한다)
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(AuditService.class);
        context.register(MethodSecurity.class);
        context.registerBean(AuditService.class, () -> service);
        context.registerBean(AuditController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(AuditController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 연도 목록은 기록이 처음 생긴 해를 알려 준다. 목록과 같은 권한이어야 하고, 직원·팀장에게 열리면 안 된다
    @Test
    @DisplayName("연도 목록은 직원과 팀장에게 403 이고 인사관리자에게는 최신 연도부터 준다")
    void yearsForbiddenForEmployeeAndLeadButOpenToHr() throws Exception {
        // given: 기록이 2024년부터 있다
        when(service.years()).thenReturn(List.of(2026, 2025, 2024));

        // when & then: 직원·팀장은 403
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            authenticate(role);
            mvc.perform(get("/api/audit-logs/years")).andExpect(status().isForbidden());
        }

        // when & then: 인사관리자는 200 이고 최신 연도가 먼저다
        authenticate(Role.HR_ADMIN);
        mvc.perform(get("/api/audit-logs/years"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0]").value(2026))
                .andExpect(jsonPath("$.data[2]").value(2024));
    }

    // 화면이 보낸 시작일·종료일이 날짜 그대로 서비스에 가야 한다. 값이 없으면 서비스가 최근 6개월로 정한다(null 로 넘긴다)
    @Test
    @DisplayName("기간은 날짜로 받아 서비스에 넘기고 없으면 비워 넘긴다")
    void passesPeriodDatesOrNullToService() throws Exception {
        // given: 인사관리자, 검색 결과는 빈 페이지
        authenticate(Role.HR_ADMIN);
        when(service.search(any(), any(), any(), any(), anyBoolean())).thenReturn(Page.empty(PageRequest.of(0, 30)));

        // when & then: 2025년 한 해와 기간 없는 요청 모두 200
        mvc.perform(get("/api/audit-logs").param("from", "2025-01-01").param("to", "2025-12-31"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/audit-logs")).andExpect(status().isOk());

        // then: 받은 날짜, 그리고 null·null 이 서비스로 갔다
        verify(service).search(isNull(), eq(LocalDate.of(2025, 1, 1)), eq(LocalDate.of(2025, 12, 31)), any(), eq(false));
        verify(service).search(isNull(), isNull(), isNull(), any(), eq(false));
    }

    // 날짜가 아닌 값이 500(서버 오류)으로 가면 스택 로그가 쌓이고 화면은 "서버 오류"를 띄운다. 입력 오류(400)여야 한다
    @Test
    @DisplayName("날짜 모양이 아닌 기간은 400 INVALID_INPUT 이고 서비스까지 가지 않는다")
    void malformedDateIsBadRequest() throws Exception {
        // given: 인사관리자
        authenticate(Role.HR_ADMIN);

        // when & then: from=abc, to=2026-13-01 모두 400 INVALID_INPUT
        mvc.perform(get("/api/audit-logs").param("from", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        mvc.perform(get("/api/audit-logs").param("to", "2026-13-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));

        // then: 검색은 불리지 않았다
        verify(service, never()).search(any(), any(), any(), any(), anyBoolean());
    }

    // 주어진 역할의 직원 7번으로 로그인 상태를 만든다
    private void authenticate(Role role) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role).build();
        ReflectionTestUtils.setField(employee, "id", 7L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
