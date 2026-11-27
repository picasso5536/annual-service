package com.company.leave.report;

import com.company.leave.audit.AuditNotes;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.web.RequestParams;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.excel.ProtectedExportService.ExportFile;
import com.company.leave.excel.ProtectedExportService.ProtectedFile;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Report", description = "리포트")
@RestController
@RequestMapping("/api/reports")
// 팀장도 맡은 팀(하위 포함) 범위로 본다(2026-10-23 사용자 요청). 범위는 서버가 정한다(ReportScopeService)
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
@RequiredArgsConstructor
public class ReportController {

    private final LeaveReportService reportService;
    private final ReportScopeService scopeService;
    private final ProtectedExportService protectedExport;
    /** 파일 이름에 붙이는 내려받은 날(예: 20261127) */
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;

    @Autowired
    public ReportController(LeaveReportService reportService, ReportScopeService scopeService,
                            ProtectedExportService protectedExport) {
        this(reportService, scopeService, protectedExport, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    /** 화면이 부서 트리를 범위 안으로 줄이고 안내를 띄우는 데 쓴다. all 이면 전체, 아니면 맡은 부서(하위 포함). */
    public record ScopeResponse(boolean all, List<Long> departmentIds) {
    }

    /**
     * 연차현황표 내려받기 요청. 사유는 개인정보일 수 있어 주소(쿼리)가 아니라 본문으로 받는다(2026-10-30).
     *
     * @param year                연도(없으면 올해). 범위 밖이면 400(전에는 999999999 는 409, 20억은 500, 0·음수는 빈 엑셀, 보안 점검 L2)
     * @param departmentIds       고른 부서
     * @param employeeIds         고른 사용자
     * @param reason              내려받는 사유(필수)
     * @param passwordRecipientId 비밀번호 받을 재직자. 내 메일 주소가 없을 때(관리 전용 계정)만 보낸다
     */
    public record UsageExportRequest(@Min(2000) @Max(2100) Integer year, List<Long> departmentIds,
                                     List<Long> employeeIds, String reason, Long passwordRecipientId) {
    }

    @Operation(summary = "리포트 범위", description = "인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서(하위 포함)")
    @GetMapping("/scope")
    public ApiResponse<ScopeResponse> scope() {
        ReportScope scope = scopeService.of(SecurityUtils.currentEmployeeId());
        return ApiResponse.ok(new ScopeResponse(scope.all(),
                scope.all() ? List.of() : scope.departmentIds().stream().sorted().toList()));
    }

    @Operation(summary = "연차 사용 현황 엑셀(연도 요약 시트 + 직원별 시트, 비밀번호를 건 파일)",
            description = "부서(departmentIds)·사용자(employeeIds)를 고르면 그 대상만(둘을 합침), 아무것도 고르지 않으면 전체. "
                    + "팀장은 맡은 부서(하위 포함) 범위 안에서만, 범위 밖 부서·사용자를 보내면 403. "
                    + "사유(reason)는 필수다. 파일은 내려받을 때마다 새 비밀번호로 잠그고, 비밀번호는 내려받는 사람 메일"
                    + "(메일 주소가 없으면 passwordRecipientId 의 재직자)로만 보낸다. 메일이 실패하면 파일을 주지 않는다(502). "
                    + "보낸 주소(일부 가림)는 응답 머리글 " + ProtectedExportService.MAIL_TO_HEADER + " 에 담는다.")
    @PostMapping("/leave-usage/export")
    public ResponseEntity<ByteArrayResource> exportUsage(@Valid @RequestBody UsageExportRequest req,
                                                         HttpServletRequest request) {
        int y = req.year() != null ? req.year() : LocalDate.now(clock).getYear();
        // 본문 목록에 null 이 섞이면("departmentIds":[null]) 범위 검사·Set.copyOf 에서 NPE(500)가 났다(2026-11-10 점검 L7). 빼고 쓴다
        List<Long> departmentIds = RequestParams.withoutNulls(req.departmentIds());
        List<Long> employeeIds = RequestParams.withoutNulls(req.employeeIds());
        Long me = SecurityUtils.currentEmployeeId();
        // 파일 이름: 연차_사용현황_연도_내려받은날.xlsx(2026-10-27 사용자가 준 양식 이름, 2026-11-27 사용자 요청으로 서울 날짜를 붙임).
        // 화면은 이 이름(Content-Disposition)으로 저장하고, 비밀번호 메일의 파일 이름도 같다
        String downloadedOn = LocalDate.now(clock).format(FILE_DATE);
        String koreanName = "연차_사용현황_" + y + "_" + downloadedOn + ".xlsx";
        ProtectedFile file = protectedExport.export(me, req.reason(), req.passwordRecipientId(),
                new ExportFile("연차현황표 엑셀", koreanName, "/admin/reports"),
                conditions(y, departmentIds, employeeIds),
                () -> reportService.exportUsage(y, departmentIds, employeeIds, scopeService.of(me)),
                note -> AuditNotes.add(request, note));
        // 한글은 filename*=UTF-8 로, 한글을 못 읽는 프로그램에는 영문 이름
        String fileName = URLEncoder.encode(koreanName, StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"leave-usage_" + y + "_" + downloadedOn + ".xlsx\"; filename*=UTF-8''"
                                + fileName)
                .header(ProtectedExportService.MAIL_TO_HEADER,
                        URLEncoder.encode(file.maskedMailTo(), StandardCharsets.UTF_8))
                .contentType(ProtectedExportService.XLSX)
                .body(new ByteArrayResource(file.bytes()));
    }

    /** 이벤트 로그에 남길 조회 조건: "연도 2026 · 부서 ID 26, 27 · 직원 ID 112"(예전 GET 의 주소 조건과 같은 모양) */
    static String conditions(int year, List<Long> departmentIds, List<Long> employeeIds) {
        List<String> parts = new ArrayList<>();
        parts.add("연도 " + year);
        if (!departmentIds.isEmpty()) {
            parts.add("부서 ID " + join(departmentIds));
        }
        if (!employeeIds.isEmpty()) {
            parts.add("직원 ID " + join(employeeIds));
        }
        return String.join(" · ", parts);
    }

    private static String join(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(", "));
    }
}
