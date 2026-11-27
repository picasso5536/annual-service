package com.company.leave.employee;

import com.company.leave.audit.AuditNotes;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.excel.ProtectedExportService.ExportFile;
import com.company.leave.excel.ProtectedExportService.ProtectedFile;
import com.company.leave.common.dto.PageResponse;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import com.company.leave.common.web.PageRequests;
import com.company.leave.common.web.RequestParams;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Employee", description = "사용자 관리")
@RestController
@RequestMapping("/api/employees")
@RequiredArgsConstructor
public class EmployeeController {

    /** 목록 한 번에 최대 인원. 리포트 화면이 직원 고르기에 전체(1000명)를 한 번에 받는다 */
    private static final int MAX_PAGE_SIZE = 1000;

    private final EmployeeService employeeService;
    private final EmployeeExcelService excelService;
    private final SessionTerminator sessionTerminator;
    private final ProtectedExportService protectedExport;
    /** 내보내기 파일 이름에 붙이는 내려받은 날(예: 20261127) */
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;

    @Autowired
    public EmployeeController(EmployeeService employeeService, EmployeeExcelService excelService,
                              SessionTerminator sessionTerminator, ProtectedExportService protectedExport) {
        this(employeeService, excelService, sessionTerminator, protectedExport, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    @Operation(summary = "사용자 목록/검색 (페이지)",
            description = "departmentIds 는 부서 트리에서 체크한 부서(그 부서 소속만, 하위 부서를 펼치지 않음).")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
    @GetMapping
    public ApiResponse<PageResponse<EmployeeResponse>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Set<Long> departmentIds,
            @RequestParam(required = false) EmployeeStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        // 빈 값(null)은 빼고, 남는 것이 없으면 부서 조건 없음(전부)
        var condition = new EmployeeSearchCondition(keyword, RequestParams.withoutNullsSet(departmentIds), status);
        return ApiResponse.ok(PageResponse.from(employeeService.search(condition,
                PageRequests.of(page, size, MAX_PAGE_SIZE))));
    }

    @Operation(summary = "사용자 단건 조회")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN','TEAM_LEAD')")
    @GetMapping("/{id}")
    public ApiResponse<EmployeeResponse> get(@PathVariable Long id) {
        return ApiResponse.ok(employeeService.get(id));
    }

    @Operation(summary = "사용자 생성")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping
    public ApiResponse<EmployeeResponse> create(@Valid @RequestBody EmployeeRequests.Create req) {
        return ApiResponse.ok(employeeService.create(req));
    }

    @Operation(summary = "사용자 수정")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PutMapping("/{id}")
    public ApiResponse<EmployeeResponse> update(
            @PathVariable Long id, @Valid @RequestBody EmployeeRequests.Update req) {
        return ApiResponse.ok(employeeService.update(SecurityUtils.currentEmployeeId(), id, req));
    }

    @Operation(summary = "사용자 퇴사 처리")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> resign(
            @PathVariable Long id,
            @RequestParam(required = false) LocalDate resignedDate) {
        employeeService.resign(SecurityUtils.currentEmployeeId(), id, resignedDate);
        return ApiResponse.ok();
    }

    @Operation(summary = "사용자 재직 복원")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PatchMapping("/{id}/reactivate")
    public ApiResponse<Void> reactivate(@PathVariable Long id) {
        employeeService.reactivate(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "비밀번호 재설정 메일 발송(관리자)",
            description = "비밀번호는 바꾸지 않고, 본인에게 1회용 재설정 링크(30분 유효)를 메일로 보낸다.")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PatchMapping("/{id}/password")
    public ApiResponse<Void> resetPassword(@PathVariable Long id) {
        employeeService.sendPasswordResetMail(id);
        return ApiResponse.ok();
    }

    // --- 본인 ---

    @Operation(summary = "내 프로필 수정")
    @PutMapping("/me/profile")
    public ApiResponse<EmployeeResponse> updateMyProfile(
            @Valid @RequestBody EmployeeRequests.UpdateMyProfile req) {
        return ApiResponse.ok(employeeService.updateMyProfile(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "내 비밀번호 변경", description = "성공 시 현재 세션 ID 재발급, 다른 기기 세션 종료.")
    @PatchMapping("/me/password")
    public ApiResponse<Void> changeMyPassword(
            @Valid @RequestBody EmployeeRequests.ChangeMyPassword req, HttpServletRequest request) {
        Long employeeId = SecurityUtils.currentEmployeeId();
        employeeService.changeMyPassword(employeeId, req.currentPassword(), req.newPassword());
        // 변경이 커밋된 뒤: 현재 세션은 새 ID 로 유지, 다른 기기 로그인은 종료
        sessionTerminator.renewCurrentAndTerminateOthers(employeeId, request);
        return ApiResponse.ok();
    }

    // --- 엑셀 ---

    /**
     * 사용자 엑셀 내려받기 요청(2026-10-30). 사유는 개인정보일 수 있어 주소가 아니라 본문으로 받는다.
     *
     * @param reason              내려받는 사유(필수)
     * @param passwordRecipientId 비밀번호 받을 재직자. 내 메일 주소가 없을 때(관리 전용 계정)만 보낸다
     */
    public record ExportRequest(String reason, Long passwordRecipientId) {
    }

    @Operation(summary = "사용자 엑셀 내보내기(비밀번호를 건 파일)",
            description = "사유(reason)는 필수다. 파일은 내려받을 때마다 새 비밀번호로 잠그고, 비밀번호는 내려받는 사람 메일"
                    + "(메일 주소가 없으면 passwordRecipientId 의 재직자)로만 보낸다. 메일이 실패하면 파일을 주지 않는다(502). "
                    + "보낸 주소(일부 가림)는 응답 머리글 " + ProtectedExportService.MAIL_TO_HEADER + " 에 담는다.")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/export")
    public ResponseEntity<ByteArrayResource> export(@RequestBody ExportRequest req, HttpServletRequest request) {
        // 파일 이름: 사용자_목록_내려받은날.xlsx(서울 날짜, 연차현황표와 같은 방식). 화면은 이 이름(Content-Disposition)으로
        // 저장하고, 비밀번호 메일의 파일 이름도 같다. 한글을 못 읽는 프로그램에는 영문 이름 employees_내려받은날.xlsx
        String downloadedOn = LocalDate.now(clock).format(FILE_DATE);
        String koreanName = "사용자_목록_" + downloadedOn + ".xlsx";
        ProtectedFile file = protectedExport.export(SecurityUtils.currentEmployeeId(), req.reason(),
                req.passwordRecipientId(), new ExportFile("사용자 엑셀", koreanName, "/admin/employees"), null,
                excelService::export, note -> AuditNotes.add(request, note));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"employees_" + downloadedOn + ".xlsx\"; filename*=UTF-8''"
                                + URLEncoder.encode(koreanName, StandardCharsets.UTF_8))
                .header(ProtectedExportService.MAIL_TO_HEADER,
                        URLEncoder.encode(file.maskedMailTo(), StandardCharsets.UTF_8))
                .contentType(ProtectedExportService.XLSX)
                .body(new ByteArrayResource(file.bytes()));
    }

    @Operation(summary = "사용자 엑셀 일괄 등록")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<EmployeeExcelService.ImportResult> importExcel(
            @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResponse.ok(excelService.importFrom(SecurityUtils.currentEmployeeId(), file.getInputStream()));
    }
}
