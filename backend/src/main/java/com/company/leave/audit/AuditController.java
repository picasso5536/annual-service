package com.company.leave.audit;

import com.company.leave.audit.dto.AuditLogResponse;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.company.leave.common.web.PageRequests;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Audit", description = "이벤트(감사) 로그")
@RestController
@RequestMapping("/api/audit-logs")
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
@RequiredArgsConstructor
public class AuditController {

    private final AuditService auditService;

    @Operation(summary = "이벤트 로그 목록 (기간/검색/페이지)",
            description = "from~to(YYYY-MM-DD, 한국 날짜, 양끝 포함) 안의 기록만 찾는다. 둘 다 없으면 최근 6개월, "
                    + "to 가 없으면 오늘, from 이 없으면 to 기준 6개월. 한 번에 1년까지. "
                    + "order=asc 면 오래된 순, 그 밖(기본 desc)은 최신순. 기간 안 전체 기록을 그 순서로 정렬한 뒤 페이지를 나눈다.")
    @GetMapping
    public ApiResponse<PageResponse<AuditLogResponse>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size,
            @RequestParam(defaultValue = "desc") String order) {
        return ApiResponse.ok(PageResponse.from(auditService.search(keyword, from, to,
                PageRequests.of(page, size, 100), "asc".equalsIgnoreCase(order))));
    }

    @Operation(summary = "기록이 있는 연도 목록",
            description = "가장 오래된 기록의 연도(한국 시간)부터 올해까지, 최신 연도 먼저. 기록이 없으면 올해 하나.")
    @GetMapping("/years")
    public ApiResponse<List<Integer>> years() {
        return ApiResponse.ok(auditService.years());
    }
}
