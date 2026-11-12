package com.company.leave.leave;

import com.company.leave.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연차 기간을 다시 계산하지 않는 휴가 건수(Fable 점검 2026-11-12 L10). 연차 정책 저장(부여 기준·회계연도 시작일)과
 * 사용자 수정(입사일) 전에 화면이 경고를 띄울지 정한다. 읽기만 하므로 감사 기록 대상이 아니다.
 * 권한은 그 저장과 같다: 정책 저장·사용자 수정 모두 인사관리자 이상.
 */
@Tag(name = "LeaveRequest", description = "휴가 신청/결재")
@RestController
@RequestMapping("/api/leave-requests")
@RequiredArgsConstructor
public class FutureLeaveCountController {

    private final FutureLeaveCountService service;

    @Operation(summary = "끝나지 않은 휴가 수",
            description = "결재 대기·승인·취소 요청 중이면서 종료일이 오늘이나 그 뒤인 신청 수(아직 시작하지 않은 휴가와 진행 중인 "
                    + "휴가). employeeId 를 주면 그 직원만, "
                    + "없으면 모든 직원. 이 휴가들은 부여 기준·회계연도 시작일·입사일을 바꿔도 연차 기간을 다시 계산하지 않는다.")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/future-count")
    public ApiResponse<Long> futureCount(@RequestParam(required = false) Long employeeId) {
        return ApiResponse.ok(employeeId == null ? service.countAll() : service.countFor(employeeId));
    }
}
