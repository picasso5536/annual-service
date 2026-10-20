package com.company.leave.employee.mailcc;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 개인 설정 › 휴가 메일 참조. 본인 것만 보고 바꾼다(다른 사람 ID 를 받는 주소가 없다). */
@Tag(name = "Employee", description = "사용자 관리")
@RestController
@RequestMapping("/api/employees/me/mail-cc")
@PreAuthorize("isAuthenticated()")
public class MailCcController {

    private final MailCcService service;

    public MailCcController(MailCcService service) {
        this.service = service;
    }

    /** @param ccEmployeeIds 참조로 받을 직원. 비우면 재직자 전원에게 보낸다 */
    public record SaveRequest(@NotNull @Size(max = MailCcService.MAX_SELECTED) List<Long> ccEmployeeIds) {
    }

    @Operation(summary = "내 휴가 메일 참조 대상", description = "비어 있으면 재직자 전원(본인·관리 전용 계정 제외)에게 보낸다")
    @GetMapping
    public ApiResponse<List<MailCcService.Person>> mine() {
        return ApiResponse.ok(service.selected(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "내 휴가 메일 참조 대상 저장")
    @PutMapping
    public ApiResponse<List<MailCcService.Person>> save(@Valid @RequestBody SaveRequest req) {
        return ApiResponse.ok(service.save(SecurityUtils.currentEmployeeId(), req.ccEmployeeIds()));
    }

    @Operation(summary = "참조로 고를 수 있는 직원", description = "재직자 중 메일을 받을 수 있는 사람(본인·관리 전용 계정 제외)")
    @GetMapping("/candidates")
    public ApiResponse<List<MailCcService.Person>> candidates() {
        return ApiResponse.ok(service.candidates(SecurityUtils.currentEmployeeId()));
    }
}
