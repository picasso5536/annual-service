package com.company.leave.report;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Report", description = "리포트")
@RestController
@RequestMapping("/api/reports")
// 팀장도 맡은 팀(하위 포함) 범위로 본다(2026-10-23 사용자 요청). 범위는 서버가 정한다(ReportScopeService)
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
public class ReportController {

    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyy_MM_dd");

    private final LeaveReportService reportService;
    private final ReportScopeService scopeService;

    public ReportController(LeaveReportService reportService, ReportScopeService scopeService) {
        this.reportService = reportService;
        this.scopeService = scopeService;
    }

    /** 화면이 부서 트리를 범위 안으로 줄이고 안내를 띄우는 데 쓴다. all 이면 전체, 아니면 맡은 부서(하위 포함). */
    public record ScopeResponse(boolean all, List<Long> departmentIds) {
    }

    @Operation(summary = "리포트 범위", description = "인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서(하위 포함)")
    @GetMapping("/scope")
    public ApiResponse<ScopeResponse> scope() {
        ReportScope scope = scopeService.of(SecurityUtils.currentEmployeeId());
        return ApiResponse.ok(new ScopeResponse(scope.all(),
                scope.all() ? List.of() : scope.departmentIds().stream().sorted().toList()));
    }

    @Operation(summary = "연차현황표 엑셀",
            description = "부서(departmentIds)·사용자(employeeIds)를 고르면 그 대상만(둘을 합침), 아무것도 고르지 않으면 전체. "
                    + "팀장은 맡은 부서(하위 포함) 범위 안에서만, 범위 밖 부서·사용자를 보내면 403.")
    @GetMapping("/leave-usage/export")
    public ResponseEntity<ByteArrayResource> exportUsage(
            // 범위 밖이면 400. 전에는 999999999 는 409, 20억은 500, 0·음수는 빈 엑셀이었다(보안 점검 L2)
            @RequestParam(required = false) @Min(2000) @Max(2100) Integer year,
            @RequestParam(required = false) List<Long> departmentIds,
            @RequestParam(required = false) List<Long> employeeIds) {
        int y = year != null ? year : LocalDate.now().getYear();
        byte[] bytes = reportService.exportUsage(y,
                departmentIds != null ? departmentIds : List.of(),
                employeeIds != null ? employeeIds : List.of(),
                scopeService.of(SecurityUtils.currentEmployeeId()));
        // 파일 이름: 연차현황표_내려받은날짜.xlsx. 한글은 filename*=UTF-8 로, 한글을 못 읽는 프로그램에는 영문 이름
        String date = LocalDate.now().format(FILE_DATE);
        String fileName = URLEncoder.encode("연차현황표_" + date + ".xlsx", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"leave-status_" + date + ".xlsx\"; filename*=UTF-8''" + fileName)
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(new ByteArrayResource(bytes));
    }
}
