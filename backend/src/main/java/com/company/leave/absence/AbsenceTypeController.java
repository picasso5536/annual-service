package com.company.leave.absence;

import com.company.leave.absence.dto.AbsenceTypeDtos;
import com.company.leave.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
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
 * 휴직 종류(관리 › 휴직 종류, 2026-11-17 결정 2. 2026-11-19 사용자 요청으로 시스템 설정에서 옮김). 목록은 로그인한 누구나(사원이 휴직을 신청할 때 고른다),
 * 추가·수정·순서 바꾸기·지우기는 인사관리자·시스템 관리자만(휴가 종류·직급과 같다).
 */
@Tag(name = "AbsenceType", description = "휴직 종류")
@RestController
@RequestMapping("/api/absence-types")
@RequiredArgsConstructor
public class AbsenceTypeController {

    private static final String HR = "hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')";

    private final AbsenceTypeService service;

    @Operation(summary = "휴직 종류 목록", description = "목록 순서대로")
    @GetMapping
    public ApiResponse<List<AbsenceTypeDtos.Item>> list() {
        return ApiResponse.ok(service.list());
    }

    @Operation(summary = "휴직 종류 추가", description = "맨 뒤에 넣는다. 이름이 겹치면 409")
    @PreAuthorize(HR)
    @PostMapping
    public ApiResponse<AbsenceTypeDtos.Item> create(@Valid @RequestBody AbsenceTypeDtos.Request req) {
        return ApiResponse.ok(service.create(req));
    }

    @Operation(summary = "휴직 종류 수정", description = "이미 있는 휴직 기록은 그때 값(스냅샷)을 쓰므로 바뀌지 않는다")
    @PreAuthorize(HR)
    @PutMapping("/{id}")
    public ApiResponse<AbsenceTypeDtos.Item> update(@PathVariable Long id,
                                                    @Valid @RequestBody AbsenceTypeDtos.Request req) {
        return ApiResponse.ok(service.update(id, req));
    }

    @Operation(summary = "휴직 종류 순서 바꾸기", description = "모든 휴직 종류 id 를 새 순서대로 보낸다")
    @PreAuthorize(HR)
    @PutMapping("/order")
    public ApiResponse<List<AbsenceTypeDtos.Item>> reorder(@Valid @RequestBody AbsenceTypeDtos.Order req) {
        return ApiResponse.ok(service.reorder(req));
    }

    @Operation(summary = "휴직 종류 삭제", description = "쓰인 종류도 지울 수 있다. 휴직 기록은 이름·구분·연차 계산 스냅샷으로 남는다")
    @PreAuthorize(HR)
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ApiResponse.ok(null);
    }
}
