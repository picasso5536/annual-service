package com.company.leave.security;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.audit.AuditController;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.EmployeeController;
import com.company.leave.employee.EmployeeExcelService;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.excel.ProtectedExportStub;
import com.company.leave.leave.LeaveAdminController;
import com.company.leave.batch.AutomationController;
import com.company.leave.batch.AutomationService;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.policy.PolicyController;
import com.company.leave.policy.PolicyService;
import com.company.leave.report.LeaveReportService;
import com.company.leave.report.ReportController;
import com.company.leave.report.ReportScope;
import com.company.leave.report.ReportScopeService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 관리 전용 계정이 기존 관리 API의 실제 인가 프록시를 통과하는지 검증한다.
 * 시스템 관리자(SYSTEM_ADMIN, admin 계정 전용)는 상위 역할이라 인사관리자 권한을 포함한다(SYSTEM_ADMIN > HR_ADMIN > TEAM_LEAD > EMPLOYEE).
 * 관리 API 의 @PreAuthorize 나 권한 펼치기가 바뀌어 시스템 관리자가 빠지면 관리자가 사용자·정책·보고서·연차 부여를 못 한다.
 * DB 없이 컨트롤러와 목 서비스만 띄운다(CLAUDE.md 권한 테스트 방식).
 */
@DisplayName("시스템 관리자 관리 API 접근")
class SystemAdminManagementAccessTest {
    // 공통 준비: @PreAuthorize 검사를 실제로 거치게 하는 메서드 보안 설정
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private MockMvc mvc;
    private EmployeeService employees;
    private PolicyService policy;
    private LeaveReportService reports;
    private AuditService audit;
    private LeaveGrantService grants;
    private AutomationService automation;
    /** 자동화 탭 실행 기록(scheduled_job_runs)이 쓰이는 곳. 수동 부여가 기록을 남기는지 여기서 확인한다 */
    private JdbcTemplate jobRunJdbc;

    // 공통 준비: 관리 컨트롤러들과 목 서비스를 등록하고, 관리 전용 계정(admin, SYSTEM_ADMIN)으로 로그인한 상태를 만든다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        context.register(MethodSecurity.class);
        employees = mock(EmployeeService.class);
        policy = mock(PolicyService.class);
        reports = mock(LeaveReportService.class);
        audit = mock(AuditService.class);
        grants = mock(LeaveGrantService.class);
        // 겹침 잠금은 그대로 통과시킨다(잠금 자체는 LeaveGrantServicePeriodTest)
        when(grants.exclusive(any())).thenAnswer(inv -> inv.<java.util.function.Supplier<?>>getArgument(0).get());
        automation = mock(AutomationService.class);
        context.registerBean(EmployeeService.class, () -> employees);
        context.registerBean(EmployeeExcelService.class, () -> mock(EmployeeExcelService.class));
        context.registerBean(SessionTerminator.class, () -> mock(SessionTerminator.class));
        context.registerBean(PolicyService.class, () -> policy);
        context.registerBean(LeaveReportService.class, () -> reports);
        // 시스템 관리자는 리포트 범위 제한이 없다(팀장 범위는 ReportControllerAccessTest)
        ReportScopeService scopes = mock(ReportScopeService.class);
        when(scopes.of(any())).thenReturn(ReportScope.ALL);
        context.registerBean(ReportScopeService.class, () -> scopes);
        // 엑셀 비밀번호·메일은 건너뛰고 엑셀 만들기를 그대로 부른다(검사 자체는 ProtectedExportServiceTest)
        context.registerBean(ProtectedExportService.class, ProtectedExportStub::passThrough);
        context.registerBean(AuditService.class, () -> audit);
        context.registerBean(LeaveGrantService.class, () -> grants);
        jobRunJdbc = mock(JdbcTemplate.class);
        context.registerBean(JobRunRecorder.class, () -> new JobRunRecorder(jobRunJdbc, null, null, mock(AuditService.class)));
        context.registerBean(AutomationService.class, () -> automation);
        context.registerBean(EmployeeController.class);
        context.registerBean(PolicyController.class);
        context.registerBean(ReportController.class);
        context.registerBean(AuditController.class);
        context.registerBean(com.company.leave.backup.MaintenanceMode.class);
        context.registerBean(LeaveAdminController.class);
        context.registerBean(AutomationController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(EmployeeController.class),
                context.getBean(PolicyController.class), context.getBean(ReportController.class),
                context.getBean(AuditController.class), context.getBean(LeaveAdminController.class),
                context.getBean(AutomationController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        Employee admin = Employee.builder().email("admin").name("시스템 관리자").systemAccount(true)
                .role(Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(admin, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(admin);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 사용자 관리는 관리 전용 계정의 주된 일이다. 조회·생성·수정 세 API 가 모두 열려 있어야 한다.
    @Test
    @DisplayName("시스템 관리자는 일반 직원을 조회 생성 수정할 수 있다")
    void systemAdminCanListCreateAndUpdateEmployees() throws Exception {
        // given: 직원 검색 결과는 빈 페이지
        when(employees.search(any(), any())).thenReturn(Page.empty(PageRequest.of(0, 20)));
        // when & then: 직원 목록 조회가 200 이다
        mvc.perform(get("/api/employees")).andExpect(status().isOk());
        // given: 인사관리자 역할로 만들거나 바꿀 직원 정보
        String body = """
                {"email":"new@company.com","name":"직원","hireDate":"2024-01-01","role":"HR_ADMIN"}
                """;
        // when & then: 직원 생성과 20번 직원 수정이 200 이다
        mvc.perform(post("/api/employees").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(put("/api/employees/20").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        // then: 세 요청 모두 서비스까지 전달된다
        verify(employees).search(any(), any());
        verify(employees).create(any());
        verify(employees).update(anyLong(), eq(20L), any());
    }

    // 연차 정책 저장은 인사관리자 이상만 할 수 있다. 시스템 관리자도 그 안에 들어가야 한다.
    @Test
    @DisplayName("시스템 관리자는 정책을 수정할 수 있다")
    void systemAdminCanUpdatePolicy() throws Exception {
        // when & then: 정책 저장 요청이 200 이다
        mvc.perform(put("/api/policy").contentType(MediaType.APPLICATION_JSON).content("""
                {"grantBasis":"HIRE_DATE","fiscalStartMonth":1,"fiscalStartDay":1,
                 "baseAnnualDays":15,"seniorityStepYears":2,"seniorityIncrementDays":1,"maxAnnualDays":25,
                 "monthlyAccrualEnabled":true,"monthlyAccrualMax":11,"allowNegative":false,
                 "halfDayEnabled":true,"hourlyEnabled":true,"leadApprovalRequired":true,
                 "minTeamStaff":0,"minAdvanceDays":0,"maxConsecutiveDays":0,
                 "promotionEnabled":false}
                """)).andExpect(status().isOk());
        // then: 서비스의 정책 저장이 불린다
        verify(policy).update(any());
    }

    // 보고서 엑셀 내려받기가 열려 있는지와, 한글 파일 이름이 깨지지 않게 내려가는지(filename*=UTF-8) 함께 본다.
    @Test
    @DisplayName("시스템 관리자는 보고서를 내려받을 수 있다")
    void systemAdminCanDownloadReport() throws Exception {
        // given: 2027년 전체(부서·사용자 선택 없음) 보고서 파일
        when(reports.exportUsage(2027, List.of(), List.of(), ReportScope.ALL)).thenReturn(new byte[] {1, 2, 3});
        // given: 파일 이름 "연차_사용현황_연도_내려받은날.xlsx" 를 한글이 깨지지 않게 filename*=UTF-8 로
        // (날짜 부분은 ReportControllerFileNameTest 가 고정 시계로 본다)
        String fileName = "연차_사용현황_2027_";
        // when & then: 내려받기가 200 이고 UTF-8 로 인코딩한 파일 이름이 담긴다
        mvc.perform(post("/api/reports/leave-usage/export").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"year\":2027,\"reason\":\"연말 점검\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        containsString("filename*=UTF-8''" + URLEncoder.encode(fileName, StandardCharsets.UTF_8))));
        // then: 선택 없음은 빈 목록으로 서비스에 넘어간다
        verify(reports).exportUsage(2027, List.of(), List.of(), ReportScope.ALL);
    }

    // 화면에서 고른 부서·사용자가 빠지면 전체 직원 보고서가 내려가 고른 범위와 다른 파일을 받게 된다.
    @Test
    @DisplayName("보고서는 고른 부서와 사용자를 그대로 넘긴다")
    void reportPassesChosenDepartmentsAndUsers() throws Exception {
        // given: 부서 3·4, 사용자 9 를 고른 보고서 파일
        when(reports.exportUsage(2027, List.of(3L, 4L), List.of(9L), ReportScope.ALL)).thenReturn(new byte[] {1});
        // when & then: JSON 본문 배열로 고른 값을 보낸 내려받기가 200 이다
        mvc.perform(post("/api/reports/leave-usage/export").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"year\":2027,\"departmentIds\":[3,4],\"employeeIds\":[9],\"reason\":\"연말 점검\"}"))
                .andExpect(status().isOk());
        // then: 고른 값이 그대로 서비스에 넘어간다
        verify(reports).exportUsage(2027, List.of(3L, 4L), List.of(9L), ReportScope.ALL);
    }

    // 이벤트 로그 화면도 관리자 전용 기능이다. 시스템 관리자가 볼 수 있어야 한다.
    @Test
    @DisplayName("시스템 관리자는 감사 로그를 볼 수 있다")
    void systemAdminCanViewAuditLog() throws Exception {
        // given: 감사 로그 검색 결과는 빈 페이지
        when(audit.search(isNull(), isNull(), isNull(), any(), eq(false))).thenReturn(Page.empty(PageRequest.of(0, 30)));
        // when & then: 이벤트 로그 조회가 200 이다
        mvc.perform(get("/api/audit-logs")).andExpect(status().isOk());
        // then: 검색어·기간 없이 서비스 검색이 불린다(기간은 서비스가 최근 6개월로 정한다)
        verify(audit).search(isNull(), isNull(), isNull(), any(), eq(false));
    }

    // 수동 연차 부여(연도 지정 전 직원, 직원 한 명)가 시스템 관리자에게도 열려 있어야 한다.
    @Test
    @DisplayName("시스템 관리자는 연차를 부여할 수 있다")
    void systemAdminCanGrantLeave() throws Exception {
        // given: 2027년 전 직원 부여는 3명에게 된다
        when(grants.grantAll(2027)).thenReturn(3);
        // when & then: 2027년 전 직원 부여와 20번 직원 부여가 모두 200 이다
        mvc.perform(post("/api/leave/admin/grant").param("year", "2027"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/leave/admin/grant/20").param("year", "2027"))
                .andExpect(status().isOk());
        // then: 각각 서비스로 전달된다
        verify(grants).grantAll(2027);
        verify(grants).grantForEmployee(20L, 2027);
    }

    // 연도를 고르지 않은 수동 부여는 매일 도는 부여 작업과 같은 "지금 기간 부여"로 이어져야 한다.
    @Test
    @DisplayName("시스템 관리자는 전 직원의 지금 연차 기간을 부여하고 실행 기록을 남긴다")
    void systemAdminGrantsAllCurrentPeriodsAndRecordsRun() throws Exception {
        // given: 지금 기간 부여는 20명에게 된다
        when(grants.grantCurrentPeriods()).thenReturn(20);
        // when & then: 연도 없이 부여 요청이 200 이다
        mvc.perform(post("/api/leave/admin/grant")).andExpect(status().isOk());
        // then: 지금 기간 부여가 불리고, 자동화 탭의 "연차 부여·소멸" 줄에 성공 기록이 남는다
        verify(grants).grantCurrentPeriods();
        verify(jobRunJdbc).update(contains("scheduled_job_runs"), eq(JobRunRecorder.LEAVE_GRANT), any(), any(),
                eq(true), eq("관리자 수동 실행: 재직자 20명 부여·재계산"));
    }

    // 자동화 탭 조회와 촉진 메일 자동 발송 설정이 시스템 관리자에게 열려 있어야 한다. 고른 달 목록이 그대로 넘어가는지도 본다.
    @Test
    @DisplayName("시스템 관리자는 자동화를 보고 촉진 자동 발송을 설정할 수 있다")
    void systemAdminCanViewAutomationAndSetPromotion() throws Exception {
        // when & then: 자동화 조회와 촉진 자동 발송 설정(6월·2월)이 모두 200 이다
        mvc.perform(get("/api/policy/automation")).andExpect(status().isOk());
        mvc.perform(put("/api/policy/automation/promotion").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promotionEnabled\":true,\"promotionMonths\":[6,2]}"))
                .andExpect(status().isOk());
        // then: 조회와 설정이 서비스로 전달된다
        verify(automation).overview();
        verify(automation).updatePromotion(true, java.util.List.of(6, 2));
    }
}
