package com.company.leave.absence;

import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.audit.AuditNotes;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.dto.PageResponse;
import com.company.leave.common.web.PageRequests;
import com.company.leave.common.web.RequestParams;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴직(2026-11-17 결정 3~5). 신청·내 기록·철회는 모든 직원, 결재(대기 목록·승인·반려)는 팀장 이상이고 건마다 서비스가
 * 결재할 수 있는 사람인지 다시 본다(휴가 결재와 같은 판단), 목록은 휴가 목록처럼 팀장 이상(팀장은 맡은 직원만),
 * 직접 등록·기간 변경(조기 복직·연장)·취소는 인사관리자·시스템 관리자만.
 */
@Tag(name = "Absence", description = "휴직 신청·결재")
@RestController
@RequestMapping("/api/absences")
@RequiredArgsConstructor
public class LeaveOfAbsenceController {

    private static final String HR = "hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')";
    private static final String APPROVER = "hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')";

    private final LeaveOfAbsenceService service;

    // --- 사원 ---

    @Operation(summary = "내 휴직 기록")
    @GetMapping("/me")
    public ApiResponse<List<AbsenceDtos.Absence>> mine() {
        return ApiResponse.ok(service.mine(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴직 신청", description = "오늘부터. 부서 자동 승인·본인 결재면 신청과 함께 승인된다")
    @PostMapping
    public ApiResponse<AbsenceDtos.Absence> apply(@Valid @RequestBody AbsenceDtos.Apply req) {
        return ApiResponse.ok(service.apply(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "내 휴직이 승인되면 처리될 내 휴가(미리보기)",
            description = "신청 창에서 날짜를 고른 뒤: 이 기간과 겹치는 내 결재 대기 휴가는 반려, 승인 휴가는 취소되고 연차를 돌려받는다. "
                    + "typeId 를 주면 연차 계산 영향(비율 차감이면 줄어드는 기산일 연차·월차, accrual)도 함께")
    @GetMapping("/impact/me")
    public ApiResponse<AbsenceDtos.Impact> myImpact(@RequestParam LocalDate startDate,
                                                    @RequestParam LocalDate endDate,
                                                    @RequestParam(required = false) Long typeId) {
        return ApiResponse.ok(service.myImpact(SecurityUtils.currentEmployeeId(), startDate, endDate, typeId));
    }

    @Operation(summary = "결재 대기 휴직 철회(본인)")
    @PostMapping("/{id}/withdraw")
    public ApiResponse<AbsenceDtos.Absence> withdraw(@PathVariable Long id) {
        return ApiResponse.ok(service.withdraw(id, SecurityUtils.currentEmployeeId()));
    }

    // --- 결재 ---

    @Operation(summary = "휴직 결재 대기 목록", description = "이 사람이 결재할 수 있는 신청만(휴가 결재함과 같은 기준)")
    @PreAuthorize(APPROVER)
    @GetMapping("/pending")
    public ApiResponse<List<AbsenceDtos.Absence>> pending() {
        return ApiResponse.ok(service.pending(SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴직 결재 대기 수")
    @PreAuthorize(APPROVER)
    @GetMapping("/pending/count")
    public ApiResponse<AbsenceDtos.PendingCount> pendingCount() {
        return ApiResponse.ok(new AbsenceDtos.PendingCount(service.pendingCount(SecurityUtils.currentEmployeeId())));
    }

    @Operation(summary = "휴직 승인·기간 변경 전 미리보기: 처리될 휴가",
            description = "endDate 가 없으면 승인 전(결재할 수 있는 사람만): 휴직 기간과 겹치는 결재 대기 휴가는 반려, 오늘 이후 승인 휴가는 "
                    + "취소. endDate 가 있으면 기간 변경 전(인사관리자만): 처리될 휴가는 연장이면 늘어난 날만, 앞당기기면 없음. "
                    + "연차 계산 영향(accrual)은 기록에 남은 종류 값으로 승인·앞당기기·연장 모두 준다. "
                    + "오늘 전에 시작한 승인 휴가는 그대로 두는 휴가(이미 지난 휴가, kept)로 따로 준다")
    @PreAuthorize(APPROVER)
    @GetMapping("/{id}/impact")
    public ApiResponse<AbsenceDtos.Impact> absenceImpact(@PathVariable Long id,
                                                         @RequestParam(required = false) LocalDate endDate) {
        return ApiResponse.ok(service.absenceImpact(SecurityUtils.currentEmployeeId(), id, endDate));
    }

    @Operation(summary = "휴직 승인")
    @PreAuthorize(APPROVER)
    @PostMapping("/{id}/approve")
    public ApiResponse<AbsenceDtos.Absence> approve(@PathVariable Long id) {
        return ApiResponse.ok(service.approve(id, SecurityUtils.currentEmployeeId()));
    }

    @Operation(summary = "휴직 반려", description = "사유 필수")
    @PreAuthorize(APPROVER)
    @PostMapping("/{id}/reject")
    public ApiResponse<AbsenceDtos.Absence> reject(@PathVariable Long id,
                                                   @Valid @RequestBody AbsenceDtos.Reject req) {
        return ApiResponse.ok(service.reject(id, SecurityUtils.currentEmployeeId(), req.reason()));
    }

    // --- 인사관리자 ---

    @Operation(summary = "휴직 기록 목록",
            description = "statuses·기간(from~to 와 겹침)·부서(그 부서 소속만)로 찾기. 마지막으로 바뀐 때 최신순. "
                    + "휴가 목록과 같이 인사관리자·시스템 관리자는 전 직원, 팀장은 맡은 직원만")
    @PreAuthorize(APPROVER)
    @GetMapping
    public ApiResponse<PageResponse<AbsenceDtos.Absence>> list(
            @RequestParam(required = false) Set<AbsenceStatus> statuses,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) List<Long> departmentIds,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "15") int size) {
        return ApiResponse.ok(PageResponse.from(service.list(SecurityUtils.currentEmployeeId(),
                RequestParams.withoutNullsSet(statuses), from, to,
                RequestParams.withoutNulls(departmentIds), PageRequests.page(page), PageRequests.size(size, 100))));
    }

    @Operation(summary = "휴직 직접 등록 전 미리보기: 처리될 휴가",
            description = "이 직원의 기간과 겹치는 결재 대기 휴가는 반려, 오늘 이후 승인 휴가는 취소(연차 돌려줌). "
                    + "오늘 전에 시작한 승인 휴가는 그대로 두는 휴가(kept)로 함께. typeId 를 주면 연차 계산 영향(accrual)도 함께")
    @PreAuthorize(HR)
    @GetMapping("/impact")
    public ApiResponse<AbsenceDtos.Impact> registerImpact(@RequestParam Long employeeId,
                                                          @RequestParam LocalDate startDate,
                                                          @RequestParam LocalDate endDate,
                                                          @RequestParam(required = false) Long typeId) {
        return ApiResponse.ok(service.registerImpact(SecurityUtils.currentEmployeeId(), employeeId, startDate,
                endDate, typeId));
    }

    @Operation(summary = "휴직 직접 등록", description = "결재 없이 바로 확정. 지난 날짜도 되지만 입사일 전은 안 된다")
    @PreAuthorize(HR)
    @PostMapping("/register")
    public ApiResponse<AbsenceDtos.Absence> register(@Valid @RequestBody AbsenceDtos.Register req) {
        return ApiResponse.ok(service.register(SecurityUtils.currentEmployeeId(), req));
    }

    @Operation(summary = "휴직 기간 변경(조기 복직·연장)",
            description = "확정된 휴직만. 새 종료일은 시작일 이상, 지금 종료일과 달라야 한다. 늘리면(연장) 횟수 제한은 없지만 "
                    + "시작일부터 새 종료일까지가 지금 종류의 최대 기간 안이어야 하고 다른 휴직과 겹치면 안 된다. "
                    + "이벤트 로그 상세에 바뀌기 전 → 후 종료일을 남긴다")
    @PreAuthorize(HR)
    @PostMapping("/{id}/end-date")
    public ApiResponse<AbsenceDtos.Absence> changeEndDate(@PathVariable Long id,
                                                          @Valid @RequestBody AbsenceDtos.EndDate req,
                                                          HttpServletRequest request) {
        return ApiResponse.ok(service.changeEndDate(SecurityUtils.currentEmployeeId(), id, req.endDate(),
                note -> AuditNotes.add(request, note)));
    }

    @Operation(summary = "확정된 휴직 취소", description = "사유 필수")
    @PreAuthorize(HR)
    @PostMapping("/{id}/cancel")
    public ApiResponse<AbsenceDtos.Absence> cancel(@PathVariable Long id,
                                                   @Valid @RequestBody AbsenceDtos.Cancel req) {
        return ApiResponse.ok(service.cancel(SecurityUtils.currentEmployeeId(), id, req.reason()));
    }
}
