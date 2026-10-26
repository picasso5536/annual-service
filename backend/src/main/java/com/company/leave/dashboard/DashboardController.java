package com.company.leave.dashboard;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.dashboard.dto.DashboardDtos;
import com.company.leave.report.ReportScopeService;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import java.time.YearMonth;
import java.util.List;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Dashboard", description = "대시보드")
@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private final DashboardService dashboardService;
    private final ReportScopeService scopeService;

    public DashboardController(DashboardService dashboardService, ReportScopeService scopeService) {
        this.dashboardService = dashboardService;
        this.scopeService = scopeService;
    }

    @Operation(summary = "개인 대시보드")
    @GetMapping("/me")
    public ApiResponse<DashboardDtos.PersonalDashboard> me() {
        return ApiResponse.ok(dashboardService.personal(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "회사 현황 (리포트 › 회사 현황, 팀장은 팀 현황)",
            description = "인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서(하위 포함) 소속 직원만 세고 더한다. "
                    + "from·to(yyyy-MM, 24개월까지)는 그래프(월별·유형별·부서별) 기간이고 비우면 올해")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
    @GetMapping("/admin")
    public ApiResponse<DashboardDtos.AdminDashboard> admin(
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth from,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth to) {
        return ApiResponse.ok(dashboardService.admin(scopeService.of(SecurityUtils.currentEmployeeId()), from, to));
    }

    @Operation(summary = "직원별 연차 사용 (리포트 › 회사 현황)",
            description = "재직 중인 직원마다 지금 연차 기간의 부여·당겨쓴 연차 차감·사용·남은 연차와 사용률. 팀장은 맡은 팀(하위 포함)만")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
    @GetMapping("/admin/employees")
    public ApiResponse<List<DashboardDtos.EmployeeUsage>> employeeUsage() {
        return ApiResponse.ok(dashboardService.employeeUsage(scopeService.of(SecurityUtils.currentEmployeeId())));
    }
}
