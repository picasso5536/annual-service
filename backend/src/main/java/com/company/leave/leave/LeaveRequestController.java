package com.company.leave.leave;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.common.dto.PageResponse;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.dto.LeaveBalanceResponse;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import com.company.leave.common.web.PageRequests;
import com.company.leave.common.web.RequestParams;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "LeaveRequest", description = "휴가 신청/결재")
@RestController
@RequestMapping("/api/leave-requests")
public class LeaveRequestController {

    private final LeaveRequestService leaveRequestService;
    private final LeaveBalanceService leaveBalanceService;

    public LeaveRequestController(LeaveRequestService leaveRequestService,
                                 LeaveBalanceService leaveBalanceService) {
        this.leaveRequestService = leaveRequestService;
        this.leaveBalanceService = leaveBalanceService;
    }

    @Operation(summary = "휴가 신청")
    @PostMapping
    public ApiResponse<LeaveRequestDtos.Response> create(
            @Valid @RequestBody LeaveRequestDtos.Create req) {
        return ApiResponse.ok(leaveRequestService.create(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "휴가 신청 (여러 날짜 묶음 한 번에)",
            description = "달력에서 고른 날짜를 이어진 묶음(spans)으로 보낸다. 묶음마다 신청 한 건이 생기고 결재·취소는 건마다 따로다. "
                    + "하나라도 규칙에 걸리면 아무것도 신청하지 않고, 사유 앞에 그 날짜를 붙인다.")
    @PostMapping("/batch")
    public ApiResponse<List<LeaveRequestDtos.Response>> createMany(
            @Valid @RequestBody LeaveRequestDtos.CreateMany req) {
        return ApiResponse.ok(leaveRequestService.createMany(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "휴가 강제 등록 (여러 날짜 묶음 한 번에, 인사관리자·시스템 관리자)",
            description = "묶음마다 바로 승인 상태로 등록한다. 하나라도 규칙에 걸리면 아무것도 등록하지 않는다.")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/batch/register")
    public ApiResponse<List<LeaveRequestDtos.Response>> registerMany(
            @Valid @RequestBody LeaveRequestDtos.RegisterMany req) {
        return ApiResponse.ok(leaveRequestService.registerMany(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "여러 날짜 묶음 신청 미리보기",
            description = "spans 는 \"2026-10-11~2026-10-13\" 또는 \"2026-10-15\"(하루)를 여러 번. 묶음마다 미리보기를 주고, "
                    + "앞 묶음의 차감 몫을 결재 대기에 더해 계산한다. 걸린 묶음에서 멈춘다(저장 안 함).")
    @GetMapping("/eligibility/batch")
    public ApiResponse<LeaveRequestDtos.ManyEligibility> eligibilityMany(
            @RequestParam Long leaveTypeId,
            @RequestParam List<String> spans,
            @RequestParam(required = false) Integer hours,
            @RequestParam(required = false) Long specialRuleId,
            @RequestParam(required = false) HalfDayPart halfDayPart,
            @RequestParam(required = false) LocalTime startTime) {
        return ApiResponse.ok(leaveRequestService.eligibilityMany(SecurityUtils.currentEmployeeId(), leaveTypeId,
                DateSpan.parseAll(spans), hours, specialRuleId, halfDayPart, startTime));
    }

    @Operation(summary = "휴가 강제 등록 (인사관리자·시스템 관리자)",
            description = "다른 직원의 휴가를 바로 승인 상태로 등록한다. 지난 날짜도 가능, 시작일은 근무일(주말·공휴일 불가). "
                    + "블랙아웃·사전 신청 등 사용 통제는 적용하지 않고 겹침·잔액·경조사·공가 규정은 확인한다.")
    @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/register")
    public ApiResponse<LeaveRequestDtos.Response> register(@Valid @RequestBody LeaveRequestDtos.Register req) {
        return ApiResponse.ok(leaveRequestService.register(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "휴가 종류별 신청 가능 여부 · 신청 미리보기",
            description = "정책 사용 여부와 병가 등 연차 소진 후 쓰는 종류의 조건(잔여 연차 1일 미만, 대기 중 연차 신청 없음)을 확인하고, "
                    + "승인 시 소멸될 남은 연차를 알려 준다(신청 화면 경고용). "
                    + "startDate·endDate 를 모두 주면 신청과 같은 계산으로 기간 근무일·연차 차감·신청 후 잔여를 "
                    + "미리 보여 주고, 시작일·겹침·잔액 등 규칙 위반이면 allowed=false 와 사유를 준다(저장 안 함).")
    @GetMapping("/eligibility")
    public ApiResponse<LeaveRequestDtos.Eligibility> eligibility(
            @RequestParam Long leaveTypeId,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Integer hours,
            @RequestParam(required = false) Long specialRuleId,
            @RequestParam(required = false) HalfDayPart halfDayPart,
            @RequestParam(required = false) LocalTime startTime) {
        return ApiResponse.ok(leaveRequestService.eligibility(SecurityUtils.currentEmployeeId(), leaveTypeId,
                startDate, endDate, hours, specialRuleId, halfDayPart, startTime));
    }

    @Operation(summary = "내 결재 경로",
            description = "결재자 종류(LEAD 결재 팀장 / HR 인사관리자 / SELF 자가 승인 가능)와 결재 팀장 이름. "
                    + "어느 경우든 인사관리자도 결재할 수 있다.")
    @GetMapping("/approval-route")
    public ApiResponse<LeaveRequestDtos.ApprovalRoute> approvalRoute() {
        return ApiResponse.ok(leaveRequestService.approvalRoute(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "내 휴가 신청 목록", description = "includePast=false 면 이미 지나간 휴가(끝나는 날이 어제 이전)는 뺀다")
    @GetMapping("/me")
    public ApiResponse<PageResponse<LeaveRequestDtos.Response>> myRequests(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "true") boolean includePast) {
        return ApiResponse.ok(PageResponse.from(leaveRequestService.myRequests(
                SecurityUtils.currentEmployeeId(), includePast, PageRequests.of(page, size, 100))));
    }

    @Operation(summary = "휴가 목록 (결재함): 상태·기간·검색어·부서로 찾기. 팀장은 맡은 부서(하위 포함)만",
            description = "departmentIds 는 부서 트리에서 체크한 부서(그 부서 소속만, 하위 부서를 펼치지 않음).")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping
    public ApiResponse<PageResponse<LeaveRequestDtos.Response>> search(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Set<LeaveRequestStatus> statuses,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) List<Long> departmentIds,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        // 빈 값(null)은 빼고, 남는 것이 없으면 조건 없음(전부)
        return ApiResponse.ok(PageResponse.from(leaveRequestService.search(SecurityUtils.currentEmployeeId(),
                keyword, RequestParams.withoutNullsSet(statuses), from, to, RequestParams.withoutNulls(departmentIds),
                PageRequests.page(page), PageRequests.size(size, 100))));
    }

    @Operation(summary = "결재 대기 목록")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/pending")
    public ApiResponse<List<LeaveRequestDtos.Response>> pending() {
        return ApiResponse.ok(leaveRequestService.pendingForApprover(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴가 승인")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/{id}/approve")
    public ApiResponse<LeaveRequestDtos.Response> approve(@PathVariable Long id) {
        return ApiResponse.ok(leaveRequestService.approve(id, SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴가 반려")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/{id}/reject")
    public ApiResponse<LeaveRequestDtos.Response> reject(
            @PathVariable Long id, @Valid @RequestBody LeaveRequestDtos.Reject req) {
        return ApiResponse.ok(
                leaveRequestService.reject(id, SecurityUtils.currentEmployeeId(), req.reason()));
    }

    @Operation(summary = "휴가 취소",
            description = "본인: 대기 건은 즉시 취소, 승인 건은 시작 전까지 취소 요청. "
                    + "인사관리자·시스템 관리자: 즉시 취소, 다른 직원의 승인 휴가나 이미 시작된 휴가는 강제 취소(사유 필수). "
                    + "force=true 면 관리자 본인 휴가도 강제 취소.")
    @PostMapping("/{id}/cancel")
    public ApiResponse<LeaveRequestDtos.Response> cancel(
            @PathVariable Long id,
            @Valid @RequestBody(required = false) LeaveRequestDtos.CancelRequest req) {
        String reason = req != null ? req.reason() : null;
        boolean force = req != null && Boolean.TRUE.equals(req.force());
        return ApiResponse.ok(leaveRequestService.cancel(id, SecurityUtils.currentEmployeeId(), reason, force));
    }

    @Operation(summary = "휴가 취소 요청 승인 (결재자: 담당 팀장·인사관리자·시스템 관리자)")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/{id}/cancel/approve")
    public ApiResponse<LeaveRequestDtos.Response> approveCancellation(@PathVariable Long id) {
        return ApiResponse.ok(
                leaveRequestService.approveCancellation(id, SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴가 취소 요청 반려 (결재자: 담당 팀장·인사관리자·시스템 관리자)")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/{id}/cancel/reject")
    public ApiResponse<LeaveRequestDtos.Response> rejectCancellation(
            @PathVariable Long id, @Valid @RequestBody LeaveRequestDtos.Reject req) {
        return ApiResponse.ok(
                leaveRequestService.rejectCancellation(id, SecurityUtils.currentEmployeeId(), req.reason()));
    }

    // --- 잔액 ---

    @Operation(summary = "내 연차 잔액 (연도별)")
    @GetMapping("/balances/me")
    public ApiResponse<LeaveBalanceResponse> myBalance(@RequestParam(required = false) Integer year) {
        int y = year != null ? year : leaveBalanceService.currentYear(SecurityUtils.currentEmployeeId());
        return ApiResponse.ok(leaveBalanceService.getResponse(SecurityUtils.currentEmployeeId(), y));
    }

    @Operation(summary = "내 연차 잔액 전체 이력")
    @GetMapping("/balances/me/history")
    public ApiResponse<List<LeaveBalanceResponse>> myBalanceHistory() {
        return ApiResponse.ok(leaveBalanceService.listResponses(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "특정 사용자 연차 잔액")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/balances/{employeeId}")
    public ApiResponse<LeaveBalanceResponse> employeeBalance(
            @PathVariable Long employeeId, @RequestParam(required = false) Integer year) {
        // 팀장은 본인 팀원만 조회 가능(IDOR 방지). 관리자는 전체 허용.
        leaveRequestService.assertCanViewEmployeeData(SecurityUtils.currentEmployeeId(), employeeId);
        int y = year != null ? year : leaveBalanceService.currentYear(employeeId);
        return ApiResponse.ok(leaveBalanceService.getResponse(employeeId, y));
    }
}
