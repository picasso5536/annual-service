package com.company.leave.department.team;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * "팀" 메뉴(팀장·인사관리자·시스템 관리자). 무엇을 다룰 수 있는지는 {@link TeamService} 가 사람마다 판단한다.
 * 사원은 같은 부서 동료 현황({@link #colleagues})만 본다(2026-10-21 사용자 요청).
 */
@Tag(name = "Team", description = "팀원 현황·자동 승인 설정")
@RestController
@RequestMapping("/api/team")
@PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
public class TeamController {

    private final TeamService teamService;

    public TeamController(TeamService teamService) {
        this.teamService = teamService;
    }

    @Operation(summary = "팀원 현황(맡은 부서, 하위 포함)")
    @GetMapping("/members")
    public ApiResponse<List<TeamDtos.Member>> members() {
        return ApiResponse.ok(teamService.members(SecurityUtils.currentEmployeeId()));
    }

    /** 메서드의 권한이 클래스의 팀장 이상 제한보다 우선한다: 로그인한 누구나 */
    @Operation(summary = "같은 부서 동료 현황(이름·부서·직위, 오늘·이번 주 휴가)")
    @GetMapping("/colleagues")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<TeamDtos.Colleague>> colleagues() {
        return ApiResponse.ok(teamService.colleagues(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "자동 승인 설정 조회")
    @GetMapping("/settings")
    public ApiResponse<TeamDtos.Settings> settings() {
        return ApiResponse.ok(teamService.settings(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "자동 승인 설정 저장(켜면 이미 들어온 결재도 처리)")
    @PutMapping("/settings")
    public ApiResponse<TeamDtos.SaveResult> save(@Valid @RequestBody TeamDtos.SaveRequest req) {
        return ApiResponse.ok(teamService.save(SecurityUtils.currentEmployeeId(), req));
    }
}
