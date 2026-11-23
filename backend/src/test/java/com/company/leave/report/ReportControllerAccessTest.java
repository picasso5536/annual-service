package com.company.leave.report;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.excel.ProtectedExportStub;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 리포트 API 인가와 범위: 사원은 못 쓰고, 팀장은 맡은 팀(하위 포함) 범위로, 인사관리자·시스템 관리자는 전체로 쓴다.
 * 범위는 로그인한 사람으로 서버가 정한다(화면이 보낸 값으로 넓힐 수 없다). DB 는 기동하지 않는다.
 * 엑셀 내려받기는 2026-10-30부터 POST(본문에 사유)이고 옛 GET 은 없다. 비밀번호·메일 검사는 가짜로 건너뛴다
 * (ProtectedExportServiceTest 가 따로 본다).
 * <p>근거: 2026-10-23 사용자 요청("팀장도 리포트를 팀 단위로 스코프를 제한해서"), ReportController 의 @PreAuthorize,
 * docs/decisions/2026-10-30-encrypted-excel-export.md.
 */
@DisplayName("리포트 API 인가와 범위")
class ReportControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String EXPORT = "/api/reports/leave-usage/export";
    /** 7번 팀장의 범위: 개발팀(2)·하위(3), 직원 7·8 */
    private static final ReportScope TEAM_LEAD_SCOPE = new ReportScope(Set.of(2L, 3L), Set.of(7L, 8L));

    private AnnotationConfigApplicationContext context;
    private LeaveReportService reports;
    private ReportScopeService scopes;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다. 범위 서비스는 7번에게 팀장 범위, 1번에게 전체를 준다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        reports = mock(LeaveReportService.class);
        scopes = mock(ReportScopeService.class);
        when(scopes.of(7L)).thenReturn(TEAM_LEAD_SCOPE);
        when(scopes.of(1L)).thenReturn(ReportScope.ALL);
        when(reports.exportUsage(anyInt(), any(), any(), any())).thenReturn(new byte[] {1});
        context.register(MethodSecurity.class);
        context.registerBean(LeaveReportService.class, () -> reports);
        context.registerBean(ReportScopeService.class, () -> scopes);
        context.registerBean(ProtectedExportService.class, ProtectedExportStub::passThrough);
        context.registerBean(ReportController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(ReportController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 사원은 다른 사람의 연차 숫자를 볼 수 없다. 팀장에게 열면서 사원까지 열리면 안 된다.
    @Test
    @DisplayName("사원은 리포트를 쓸 수 없다")
    void employeeCannotUseReports() throws Exception {
        // given: 사원으로 로그인
        authenticate(Role.EMPLOYEE, 9L);

        // when & then: 엑셀·범위 모두 403
        mvc.perform(download("{\"reason\":\"확인\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/scope")).andExpect(status().isForbidden());
        // then: 서비스는 불리지 않았다
        verifyNoInteractions(reports, scopes);
    }

    // 사유를 받지 않던 옛 GET 주소가 남아 있으면 사유·비밀번호를 건너뛰는 우회로가 된다(2026-10-30).
    @Test
    @DisplayName("옛 GET 내려받기는 없어서 엑셀을 만들지 않는다")
    void legacyGetDownloadIsGoneAndBuildsNoExcel() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Role.HR_ADMIN, 1L);

        // when & then: GET 은 받지 않는다(405)
        mvc.perform(get(EXPORT).param("year", "2026")).andExpect(status().isMethodNotAllowed());
        // then: 엑셀은 만들지 않았다
        verifyNoInteractions(reports);
    }

    // 팀장은 범위를 직접 보내지 않는다. 서버가 로그인한 팀장의 맡은 팀으로 정해 엑셀에 넘긴다.
    @Test
    @DisplayName("팀장은 자기 맡은 팀 범위로 엑셀을 받는다")
    void teamLeadGetsExcelScopedToLedTeams() throws Exception {
        // given: 7번 팀장으로 로그인
        authenticate(Role.TEAM_LEAD, 7L);

        // when & then: 200
        mvc.perform(download("{\"year\":2026,\"employeeIds\":[8],\"reason\":\"팀 연차 점검\"}"))
                .andExpect(status().isOk());
        // then: 고른 사용자와 함께 7번의 범위가 넘어갔다
        verify(reports).exportUsage(eq(2026), eq(List.of()), eq(List.of(8L)), eq(TEAM_LEAD_SCOPE));
    }

    // 범위 밖 부서·사용자는 서버가 403 으로 막고 화면은 그 안내를 보여 준다(무시하면 고른 것과 다른 파일이 나간다).
    // 범위 판단 자체는 LeaveReportServiceTest 가 본다. 여기서는 7번 팀장의 범위가 엑셀 서비스에 넘어가 그 거부가 403 안내로
    // 돌아오는지 본다(다른 범위가 넘어가면 가짜 서비스가 엑셀을 돌려줘 200 이 된다).
    @Test
    @DisplayName("팀장이 범위 밖을 고르면 403과 안내를 받는다")
    void teamLeadOutOfScopeGets403WithMessage() throws Exception {
        // given: 7번 팀장, 그 범위로 범위 밖 사용자 99 를 넘기면 서비스가 FORBIDDEN
        authenticate(Role.TEAM_LEAD, 7L);
        when(reports.exportUsage(anyInt(), any(), eq(List.of(99L)), eq(TEAM_LEAD_SCOPE)))
                .thenThrow(new BusinessException(ErrorCode.FORBIDDEN, LeaveReportService.OUT_OF_SCOPE));

        // when & then: 403 FORBIDDEN, 안내 문구
        mvc.perform(download("{\"employeeIds\":[99],\"reason\":\"팀 연차 점검\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value(LeaveReportService.OUT_OF_SCOPE));
    }

    // 화면은 이 값으로 부서 트리를 맡은 팀으로 줄이고 "맡은 팀만 보입니다" 안내를 띄운다.
    @Test
    @DisplayName("범위 조회는 팀장에게 맡은 부서를 인사관리자에게 전체를 알려 준다")
    void scopeShowsLedDepartmentsToLeadAndAllToHr() throws Exception {
        // given: 7번 팀장
        authenticate(Role.TEAM_LEAD, 7L);
        // when & then: 전체 아님, 부서 2·3
        mvc.perform(get("/api/reports/scope"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.all").value(false))
                .andExpect(jsonPath("$.data.departmentIds[0]").value(2))
                .andExpect(jsonPath("$.data.departmentIds[1]").value(3));

        // given: 1번 인사관리자
        authenticate(Role.HR_ADMIN, 1L);
        // when & then: 전체
        mvc.perform(get("/api/reports/scope"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.all").value(true));
    }

    // 인사관리자·시스템 관리자는 지금처럼 전체다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 전체로 엑셀을 받는다")
    void hrAndSystemAdminGetCompanyWideExcel() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 1번 인사관리자 또는 시스템 관리자
            authenticate(role, 1L);
            // when & then: 200
            mvc.perform(download("{\"year\":2026,\"reason\":\"연말 정산\"}")).andExpect(status().isOk());
        }
        // then: 두 번 모두 전체 범위로 넘어갔다
        verify(reports, times(2))
                .exportUsage(eq(2026), eq(List.of()), eq(List.of()), eq(ReportScope.ALL));
    }

    /** 본문(JSON)을 실은 내려받기 요청 */
    private static MockHttpServletRequestBuilder download(String json) {
        return post(EXPORT).contentType(MediaType.APPLICATION_JSON).content(json);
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
