package com.company.leave.position;

import com.company.leave.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 직급(시스템 설정 › 직급, 사용자 관리의 직급 고르기). 인사관리자·시스템 관리자만(2026-10-27 사용자 결정:
 * 직급은 인사관리자가 만들고 부여한다).
 */
@Tag(name = "Position", description = "직급")
@RestController
@RequestMapping("/api/positions")
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
public class PositionController {

    private final PositionService service;

    public PositionController(PositionService service) {
        this.service = service;
    }

    @Operation(summary = "직급 목록", description = "목록 순서대로, 직급마다 쓰는 사용자 수(퇴사자 포함)와 함께")
    @GetMapping
    public ApiResponse<List<PositionDtos.Item>> list() {
        return ApiResponse.ok(service.list());
    }

    @Operation(summary = "직급 추가", description = "맨 뒤에 넣는다. 이름이 겹치면 409")
    @PostMapping
    public ApiResponse<PositionDtos.Item> create(@Valid @RequestBody PositionDtos.Request req) {
        return ApiResponse.ok(service.create(req));
    }

    @Operation(summary = "직급 이름 바꾸기", description = "이 직급을 쓰는 사용자에게 바로 반영된다")
    @PutMapping("/{id}")
    public ApiResponse<PositionDtos.Item> rename(@PathVariable Long id, @Valid @RequestBody PositionDtos.Request req) {
        return ApiResponse.ok(service.rename(id, req));
    }

    @Operation(summary = "직급 순서 바꾸기", description = "모든 직급 id 를 새 순서대로 보낸다")
    @PutMapping("/order")
    public ApiResponse<List<PositionDtos.Item>> reorder(@Valid @RequestBody PositionDtos.Order req) {
        return ApiResponse.ok(service.reorder(req));
    }

    @Operation(summary = "직급 지우기", description = "쓰는 사용자(퇴사자 포함)가 있으면 409")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ApiResponse.ok(null);
    }
}
