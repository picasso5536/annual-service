package com.company.leave.award;

import com.company.leave.award.domain.AwardStatus;
import com.company.leave.award.dto.AwardDtos;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 일반 포상휴가. 항목·신청 조회·신청·철회는 모든 직원, 항목 관리·자동 승인 스위치·결재·지급·회수는 인사관리자·시스템 관리자만
 * (팀장은 결재하지 않는다, 2026-10-23 사용자 결정).
 */
@Tag(name = "Award", description = "일반 포상휴가")
@RestController
@RequestMapping("/api/awards")
public class AwardController {

    private static final String HR = "hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')";

    private final AwardService service;

    public AwardController(AwardService service) {
        this.service = service;
    }

    // --- 항목 ---

    @Operation(summary = "포상 항목 목록")
    @GetMapping("/items")
    public ApiResponse<List<AwardDtos.Item>> items() {
        return ApiResponse.ok(service.items());
    }

    @Operation(summary = "포상 항목 추가")
    @PreAuthorize(HR)
    @PostMapping("/items")
    public ApiResponse<AwardDtos.Item> createItem(@Valid @RequestBody AwardDtos.ItemRequest req) {
        return ApiResponse.ok(service.createItem(req));
    }

    @Operation(summary = "포상 항목 수정")
    @PreAuthorize(HR)
    @PutMapping("/items/{id}")
    public ApiResponse<AwardDtos.Item> updateItem(@PathVariable Long id,
                                                  @Valid @RequestBody AwardDtos.ItemRequest req) {
        return ApiResponse.ok(service.updateItem(id, req));
    }

    @Operation(summary = "포상 항목 삭제", description = "이미 있는 신청·지급 기록은 이름·설명·일수 스냅샷으로 남는다")
    @PreAuthorize(HR)
    @DeleteMapping("/items/{id}")
    public ApiResponse<Void> deleteItem(@PathVariable Long id) {
        service.deleteItem(id);
        return ApiResponse.ok(null);
    }

    // --- 자동 승인 스위치 ---

    @Operation(summary = "포상 설정(신청 자동 승인)", description = "신청 화면이 \"신청하면 바로 승인됩니다\"를 안내하는 데도 쓴다")
    @GetMapping("/settings")
    public ApiResponse<AwardDtos.Settings> settings() {
        return ApiResponse.ok(service.settings());
    }

    @Operation(summary = "포상 설정 저장")
    @PreAuthorize(HR)
    @PutMapping("/settings")
    public ApiResponse<AwardDtos.Settings> updateSettings(@RequestBody AwardDtos.Settings req) {
        return ApiResponse.ok(service.updateSettings(req));
    }

    // --- 직원 ---

    @Operation(summary = "포상 신청", description = "자동 승인이 켜져 있으면 신청과 함께 승인된다")
    @PostMapping
    public ApiResponse<AwardDtos.Award> apply(@Valid @RequestBody AwardDtos.ApplyRequest req) {
        return ApiResponse.ok(service.apply(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "내 포상 기록")
    @GetMapping("/me")
    public ApiResponse<List<AwardDtos.Award>> mine() {
        return ApiResponse.ok(service.mine(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "결재 대기 신청 철회(본인)")
    @PostMapping("/{id}/withdraw")
    public ApiResponse<AwardDtos.Award> withdraw(@PathVariable Long id) {
        return ApiResponse.ok(service.withdraw(id, SecurityUtils.currentEmployeeId()));
    }

    // --- 인사관리자 ---

    @Operation(summary = "포상 기록 목록", description = "status 를 주면 그 상태만(여러 개 가능), 없으면 전부")
    @PreAuthorize(HR)
    @GetMapping
    public ApiResponse<List<AwardDtos.Award>> list(@RequestParam(required = false) Set<AwardStatus> status) {
        return ApiResponse.ok(service.list(status));
    }

    @Operation(summary = "포상 신청 승인")
    @PreAuthorize(HR)
    @PostMapping("/{id}/approve")
    public ApiResponse<AwardDtos.Award> approve(@PathVariable Long id) {
        return ApiResponse.ok(service.approve(id, SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "포상 신청 반려")
    @PreAuthorize(HR)
    @PostMapping("/{id}/reject")
    public ApiResponse<AwardDtos.Award> reject(@PathVariable Long id,
                                               @Valid @RequestBody(required = false) AwardDtos.RejectRequest req) {
        return ApiResponse.ok(service.reject(id, SecurityUtils.currentEmployeeId(), req != null ? req.reason() : null));
    }

    @Operation(summary = "포상 지급", description = "신청 없이 여러 명에게 한 번에(최대 200명). 관리 전용 계정·퇴사자는 받을 수 없다")
    @PreAuthorize(HR)
    @PostMapping("/grants")
    public ApiResponse<List<AwardDtos.Award>> grant(@Valid @RequestBody AwardDtos.GrantRequest req) {
        return ApiResponse.ok(service.grant(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "포상 회수", description = "지금 기간에 더한 포상만. 이미 써서 모자라면 잔여가 0 아래(당겨쓴 연차)가 된다")
    @PreAuthorize(HR)
    @PostMapping("/{id}/revoke")
    public ApiResponse<AwardDtos.Award> revoke(@PathVariable Long id,
                                               @Valid @RequestBody AwardDtos.RevokeRequest req) {
        return ApiResponse.ok(service.revoke(id, SecurityUtils.currentEmployeeId(), req.reason()));
    }
}
