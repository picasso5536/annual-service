package com.company.leave.calendar;

import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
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

@Tag(name = "Calendar", description = "캘린더")
@RestController
@RequestMapping("/api/calendar")
public class CalendarController {

    private final CalendarService calendarService;

    public CalendarController(CalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @Operation(summary = "기간 내 일정 조회")
    @GetMapping("/events")
    public ApiResponse<List<CalendarDtos.EventResponse>> events(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
        return ApiResponse.ok(calendarService.getEvents(start, end, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "날짜 상세",
            description = "그날의 휴가 목록(승인 휴가는 모두에게, 결재 대기 휴가는 본인·결재할 수 있는 팀장·인사관리자에게만, "
                    + "사유 제외), 볼 수 있는 등록 일정, 공휴일 이름.")
    @GetMapping("/day")
    public ApiResponse<CalendarDtos.DayDetail> day(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ApiResponse.ok(calendarService.getDay(date, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "일정 등록 범위 선택지",
            description = "관리자는 전체 일정 + 모든 부서, 팀장은 맡은 부서(하위 포함)만. 개인 일정은 제외. "
                    + "저장 시 권한은 등록·수정 API 가 다시 검사한다.")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/event-scopes")
    public ApiResponse<List<CalendarDtos.EventScopeOption>> eventScopes() {
        return ApiResponse.ok(calendarService.eventScopes(SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "일정 생성 (관리자/팀장)")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/events")
    public ApiResponse<CalendarDtos.EventResponse> create(
            @Valid @RequestBody CalendarDtos.CreateEvent req) {
        return ApiResponse.ok(calendarService.create(req, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "일정 생성 (여러 날짜 묶음 한 번에, 관리자/팀장)",
            description = "이어진 날짜 묶음(spans)마다 일정 하나. 하나라도 걸리면 아무것도 저장하지 않는다.")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PostMapping("/events/batch")
    public ApiResponse<List<CalendarDtos.EventResponse>> createMany(
            @Valid @RequestBody CalendarDtos.CreateEvents req) {
        return ApiResponse.ok(calendarService.createMany(req, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "일정 수정")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @PutMapping("/events/{id}")
    public ApiResponse<CalendarDtos.EventResponse> update(
            @PathVariable Long id, @Valid @RequestBody CalendarDtos.CreateEvent req) {
        return ApiResponse.ok(calendarService.update(id, req, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "일정 삭제",
            description = "본문(notice)을 주면 \"일정 안내 메일 작성\" 창의 선택대로 알림·삭제 안내 메일을 보낸다. "
                    + "본문이 없으면 예전처럼 범위 전체에 알림·자동 메일.")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @DeleteMapping("/events/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id,
                                    @Valid @RequestBody(required = false) CalendarDtos.EventNotice notice) {
        calendarService.delete(id, SecurityUtils.currentPrincipal(), notice);
        return ApiResponse.ok();
    }

    @Operation(summary = "일정 상세 (수정 창용)",
            description = "시각·장소·내용·비고·참석 대상(이름 포함). 캘린더에서 볼 수 있는 등록 일정만.")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/events/{id}")
    public ApiResponse<CalendarDtos.EventDetail> detail(@PathVariable Long id) {
        return ApiResponse.ok(calendarService.getDetail(id, SecurityUtils.currentPrincipal()));
    }

    @Operation(summary = "참석 대상·메일 받는 사람 선택지",
            description = "모든 부서와 재직자(퇴사자·관리 전용 계정 제외). 이름·팀·직위·소속 부서만 주고 이메일은 주지 않는다. "
                    + "attendeeDepartmentIds: 팀장이 참석 대상으로 고를 수 있는 부서(맡은 부서와 하위), 인사관리자 이상은 null.")
    @PreAuthorize("hasAnyRole('TEAM_LEAD','HR_ADMIN','SYSTEM_ADMIN')")
    @GetMapping("/audience-options")
    public ApiResponse<CalendarDtos.AudienceOptions> audienceOptions() {
        return ApiResponse.ok(calendarService.audienceOptions(SecurityUtils.currentPrincipal()));
    }
}
