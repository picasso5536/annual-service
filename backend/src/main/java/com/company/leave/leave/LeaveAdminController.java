package com.company.leave.leave;

import com.company.leave.backup.MaintenanceMode;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "LeaveAdmin", description = "연차 운영(관리자)")
@RestController
@RequestMapping("/api/leave/admin")
@PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
public class LeaveAdminController {

    private final LeaveGrantService leaveGrantService;
    private final JobRunRecorder recorder;
    /** 연도·직원을 지정한 부여도 복원과 동시에 돌지 않게(오류 분석 H4). 지금 기간 전체 부여는 recorder 가 막는다 */
    private final MaintenanceMode maintenance;

    public LeaveAdminController(LeaveGrantService leaveGrantService, JobRunRecorder recorder,
                                MaintenanceMode maintenance) {
        this.leaveGrantService = leaveGrantService;
        this.recorder = recorder;
        this.maintenance = maintenance;
    }

    @Operation(summary = "전 직원 연차 부여/재계산 (수동 실행)")
    @PostMapping("/grant")
    public ApiResponse<Map<String, Object>> grantAll(
            @RequestParam(required = false) Integer year) {
        // 연도를 주지 않으면 직원마다 지금 연차 기간(입사일 기준이면 기간이 서로 다르다)
        // 매일 자동 작업(정책에서 정한 시각)과 같은 일이라 자동화 탭의 마지막 실행 결과에도 남긴다.
        // 이미 부여가 돌고 있으면 기록("실행 중")을 덮어쓰기 전에 409 로 돌려준다(오류 분석 M5)
        // 일부 직원만 실패하면 나머지는 부여된 채라 200 과 실패한 직원 이름을 준다(자동화 탭에는 실패로 남음)
        try {
            if (year == null) {
                int granted = leaveGrantService.exclusive(() -> {
                    int[] count = new int[1];
                    recorder.run(JobRunRecorder.LEAVE_GRANT, () -> {
                        count[0] = leaveGrantService.grantCurrentPeriods();
                        return "관리자 수동 실행: 재직자 " + count[0] + "명 부여·재계산";
                    });
                    return count[0];
                });
                return ApiResponse.ok(Map.of("granted", granted, "failed", List.of()));
            }
            int granted = maintenance.runDataJob(() -> leaveGrantService.exclusive(() -> leaveGrantService.grantAll(year)));
            return ApiResponse.ok(Map.of("year", year, "granted", granted, "failed", List.of()));
        } catch (LeaveGrantService.PartialFailure ex) {
            return ApiResponse.ok(year == null
                    ? Map.of("granted", ex.granted(), "failed", ex.failed())
                    : Map.of("year", year, "granted", ex.granted(), "failed", ex.failed()));
        }
    }

    @Operation(summary = "특정 사용자 연차 부여/재계산")
    @PostMapping("/grant/{employeeId}")
    public ApiResponse<Void> grantOne(
            @org.springframework.web.bind.annotation.PathVariable Long employeeId,
            @RequestParam(required = false) Integer year) {
        maintenance.runDataJob(() -> leaveGrantService.exclusive(() -> year == null
                ? leaveGrantService.grantCurrentPeriod(employeeId)
                : leaveGrantService.grantForEmployee(employeeId, year)));
        return ApiResponse.ok();
    }
}
