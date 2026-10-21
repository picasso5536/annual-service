package com.company.leave.audit;

import com.company.leave.audit.dto.AuditLogResponse;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Audit", description = "이벤트(감사) 로그")
@RestController
@RequestMapping("/api/audit-logs")
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @Operation(summary = "이벤트 로그 목록 (검색/페이지)",
            description = "order=asc 면 오래된 순, 그 밖(기본 desc)은 최신순. 전체 기록을 그 순서로 정렬한 뒤 페이지를 나눈다.")
    @GetMapping
    public ApiResponse<PageResponse<AuditLogResponse>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size,
            @RequestParam(defaultValue = "desc") String order) {
        return ApiResponse.ok(PageResponse.from(auditService.search(keyword,
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)), "asc".equalsIgnoreCase(order))));
    }
}
