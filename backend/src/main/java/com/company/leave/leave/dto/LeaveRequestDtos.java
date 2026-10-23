package com.company.leave.leave.dto;

import com.company.leave.common.dto.DateSpan;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.policy.domain.SpecialRuleDayBasis;
import jakarta.validation.constraints.Max;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

public final class LeaveRequestDtos {

    /** 종류를 가린 휴가(동료에게 숨긴 종류를 볼 수 없는 사람에게)의 이름과 색. LeaveRequestService#leaveTypeVisibility */
    public static final String HIDDEN_TYPE_NAME = "휴가";
    public static final String HIDDEN_TYPE_COLOR = "#64748b";

    /**
     * 신청·등록·반려·취소·취소 반려 사유의 최대 글자 수(2026-10-21 사용자 결정, 500 → 200). 사유가 붙는 알림 문구가
     * 알림 칸(500자)을 넘어 처리 자체가 실패하던 것(오류 분석 M1)을 막는다. 화면 입력칸(maxLength)도 같은 값.
     */
    public static final int REASON_MAX = 200;
    public static final String REASON_MAX_MESSAGE = "사유는 200자까지 쓸 수 있습니다.";

    private LeaveRequestDtos() {
    }

    /**
     * @param hours               시간차의 시간 수(1~3). 다른 종류는 무시
     * @param forfeitAcknowledged 병가·공가 승인 시 남은 연차가 소멸된다는 안내를 확인했는지(소멸분이 있을 때 필수)
     * @param specialRuleId       경조사 규정(규정이 연결된 종류면 필수, 신청 근무일 수 ≤ 규정 일수)
     * @param halfDayPart         0.5일짜리 경조사 규정(예: 생일)이면 필수인 오전·오후. 그 외에는 비워 둔다
     * @param startTime           시간차의 시작 시각(시간차면 필수, 2026-10-23). 그 외 종류는 무시
     */
    public record Create(
            @NotNull Long leaveTypeId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            @Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason,
            @Min(1) @Max(DayPortion.MAX_HOURLY_HOURS) Integer hours,
            Boolean forfeitAcknowledged,
            Long specialRuleId,
            HalfDayPart halfDayPart,
            LocalTime startTime) {

        public Create(Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason, Integer hours,
                      Boolean forfeitAcknowledged, Long specialRuleId, HalfDayPart halfDayPart) {
            this(leaveTypeId, startDate, endDate, reason, hours, forfeitAcknowledged, specialRuleId, halfDayPart, null);
        }

        public Create(Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason) {
            this(leaveTypeId, startDate, endDate, reason, null, null, null, null);
        }

        public Create(Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason,
                      Integer hours, Boolean forfeitAcknowledged) {
            this(leaveTypeId, startDate, endDate, reason, hours, forfeitAcknowledged, null, null);
        }

        public Create(Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason,
                      Integer hours, Boolean forfeitAcknowledged, Long specialRuleId) {
            this(leaveTypeId, startDate, endDate, reason, hours, forfeitAcknowledged, specialRuleId, null);
        }
    }

    /**
     * 인사관리자 강제 등록: 다른 직원의 휴가를 바로 승인 상태로 등록한다.
     * 지난 날짜도 가능하지만 시작일은 근무일이어야 한다(주말·공휴일 불가). 사용 통제(블랙아웃·사전 신청 등)는 적용하지 않는다.
     */
    public record Register(
            @NotNull Long employeeId,
            @NotNull Long leaveTypeId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            @Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason,
            @Min(1) @Max(DayPortion.MAX_HOURLY_HOURS) Integer hours,
            Long specialRuleId,
            HalfDayPart halfDayPart,
            /** 경조사 규정의 연간 사용 횟수나 당겨쓰기 상한을 넘는 등록임을 확인했는지(넘을 때 필수) */
            Boolean limitAcknowledged,
            /** 시간차의 시작 시각(시간차면 필수) */
            LocalTime startTime) {

        public Register(Long employeeId, Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason,
                        Integer hours, Long specialRuleId, HalfDayPart halfDayPart, Boolean limitAcknowledged) {
            this(employeeId, leaveTypeId, startDate, endDate, reason, hours, specialRuleId, halfDayPart,
                    limitAcknowledged, null);
        }

        public Register(Long employeeId, Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason,
                        Integer hours, Long specialRuleId) {
            this(employeeId, leaveTypeId, startDate, endDate, reason, hours, specialRuleId, null, null);
        }

        public Register(Long employeeId, Long leaveTypeId, LocalDate startDate, LocalDate endDate, String reason,
                        Integer hours, Long specialRuleId, HalfDayPart halfDayPart) {
            this(employeeId, leaveTypeId, startDate, endDate, reason, hours, specialRuleId, halfDayPart, null);
        }
    }

    /**
     * 달력에서 여러 날짜를 골라 한 번에 신청. 이어진 묶음(spans)마다 신청 한 건이 생기고, 결재·취소·알림은 건마다 따로다.
     * 하나라도 규칙에 걸리면 전부 신청하지 않는다. 다른 칸의 뜻은 {@link Create}.
     * 반차·시간차·반일 규정·경조사 규정은 묶음 하나만 받는다.
     */
    public record CreateMany(
            @NotNull Long leaveTypeId,
            @NotEmpty @Size(max = DateSpan.MAX_SPANS) List<@Valid @NotNull DateSpan> spans,
            @Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason,
            @Min(1) @Max(DayPortion.MAX_HOURLY_HOURS) Integer hours,
            Boolean forfeitAcknowledged,
            Long specialRuleId,
            HalfDayPart halfDayPart,
            LocalTime startTime) {

        public CreateMany(Long leaveTypeId, List<DateSpan> spans, String reason, Integer hours,
                          Boolean forfeitAcknowledged, Long specialRuleId, HalfDayPart halfDayPart) {
            this(leaveTypeId, spans, reason, hours, forfeitAcknowledged, specialRuleId, halfDayPart, null);
        }

        public Create toCreate(DateSpan span) {
            return new Create(leaveTypeId, span.startDate(), span.endDate(), reason, hours, forfeitAcknowledged,
                    specialRuleId, halfDayPart, startTime);
        }
    }

    /** 휴가 강제 등록을 여러 묶음으로(건마다 바로 승인). 하나라도 걸리면 전부 등록하지 않는다. 칸의 뜻은 {@link Register}. */
    public record RegisterMany(
            @NotNull Long employeeId,
            @NotNull Long leaveTypeId,
            @NotEmpty @Size(max = DateSpan.MAX_SPANS) List<@Valid @NotNull DateSpan> spans,
            @Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason,
            @Min(1) @Max(DayPortion.MAX_HOURLY_HOURS) Integer hours,
            Long specialRuleId,
            HalfDayPart halfDayPart,
            Boolean limitAcknowledged,
            LocalTime startTime) {

        public RegisterMany(Long employeeId, Long leaveTypeId, List<DateSpan> spans, String reason, Integer hours,
                            Long specialRuleId, HalfDayPart halfDayPart, Boolean limitAcknowledged) {
            this(employeeId, leaveTypeId, spans, reason, hours, specialRuleId, halfDayPart, limitAcknowledged, null);
        }

        public Register toRegister(DateSpan span) {
            return new Register(employeeId, leaveTypeId, span.startDate(), span.endDate(), reason, hours,
                    specialRuleId, halfDayPart, limitAcknowledged, startTime);
        }
    }

    /**
     * 여러 묶음 신청 미리보기. items 는 묶음마다의 미리보기이고, 앞 묶음이 차감할 몫을 결재 대기에 더해 계산한다
     * (신청 후 잔여가 차례로 줄어든다). 걸린 묶음이 있으면 allowed=false, reason 앞에 그 날짜를 붙이고 거기서 멈춘다.
     */
    public record ManyEligibility(boolean allowed, String reason, List<Eligibility> items) {
    }

    /** 결재자 종류: 팀장 / 인사관리자 / 본인(최상위 부서 팀장·인사관리자의 자가 승인). */
    public enum ApproverKind { LEAD, HR, SELF }

    /**
     * 신청자의 결재 경로(신청 화면 안내용). 팀장·인사관리자·시스템 관리자 중 한 명이 승인하면 확정된다.
     *
     * @param approverKind 주 결재자: 상위 결재 팀장(LEAD), 결재 팀장이 없으면 인사관리자(HR), 자가 승인 가능하면 SELF
     * @param leadName     결재 팀장 이름(LEAD 일 때)
     */
    public record ApprovalRoute(ApproverKind approverKind, String leadName) {
    }

    /**
     * 휴가 종류별 신청 가능 여부(신청 화면 안내용).
     *
     * @param allowed       지금 신청할 수 있는지
     * @param reason        불가 사유(allowed=false 일 때)
     * @param remainingDays 승인 기준 잔여 연차
     * @param forfeitDays   승인 시 소멸될 남은 연차(0 이면 경고 불필요)
     * @param workdays      미리보기: 기간 근무일 수(주말·공휴일 제외). 달력일 기준 경조사 규정이면 달력일 수(주말·공휴일 포함).
     *                      미리보기가 아니거나 불가면 null
     * @param deduction     미리보기: 이번 신청의 연차 차감 예정액
     * @param pendingDays   미리보기: 결재 대기 중인 다른 신청의 차감 예정액 합계
     * @param remainingAfter 미리보기: 신청 후 잔여(잔여 − 결재 대기 − 이번 차감 − 소멸 예정)
     */
    /**
     * @param remainingDays       시작일이 속한 연차 기간에서 쓸 수 있는 연차(다음 기간이면 예상 부여 − 예약분)
     * @param periodStart         시작일이 속한 연차 기간(미리보기만)
     * @param nextPeriodDeduction 차감 중 다음 연차 기간(periodEnd 다음 날부터)에서 뺄 몫(미리보기만)
     * @param timeRange           시간차 미리보기의 시각 "11:00~14:00"(점심시간을 지나면 끝이 늦다). 그 외 null
     */
    public record Eligibility(boolean allowed, String reason, BigDecimal remainingDays, BigDecimal forfeitDays,
                              Integer workdays, BigDecimal deduction, BigDecimal pendingDays,
                              BigDecimal remainingAfter, LocalDate periodStart, LocalDate periodEnd,
                              BigDecimal nextPeriodDeduction, String timeRange) {

        public Eligibility(boolean allowed, String reason, BigDecimal remainingDays, BigDecimal forfeitDays) {
            this(allowed, reason, remainingDays, forfeitDays, null, null, null, null, null, null, null, null);
        }

        public Eligibility(boolean allowed, String reason, BigDecimal remainingDays, BigDecimal forfeitDays,
                           Integer workdays, BigDecimal deduction, BigDecimal pendingDays,
                           BigDecimal remainingAfter, LocalDate periodStart, LocalDate periodEnd,
                           BigDecimal nextPeriodDeduction) {
            this(allowed, reason, remainingDays, forfeitDays, workdays, deduction, pendingDays, remainingAfter,
                    periodStart, periodEnd, nextPeriodDeduction, null);
        }
    }

    /**
     * 캘린더 날짜 상세의 휴가 한 건. 사유는 넣지 않는다(본인·결재자는 기존 화면에서 확인).
     *
     * @param hours 시간차만 시간 수, 그 외 null
     * @param mine  조회한 본인의 휴가인지
     */
    public record DayLeave(
            Long id,
            Long employeeId,
            String employeeName,
            Long departmentId,
            String departmentName,
            String leaveTypeName,
            String leaveTypeColor,
            DayPortion portion,
            Integer hours,
            LocalDate startDate,
            LocalDate endDate,
            LeaveRequestStatus status,
            boolean mine,
            HalfDayPart halfDayPart,
            /** 시간차 시각 "10:00~12:00"(예전 시간차·다른 단위는 null) */
            String timeRange) {

        public DayLeave(Long id, Long employeeId, String employeeName, Long departmentId, String departmentName,
                        String leaveTypeName, String leaveTypeColor, DayPortion portion, Integer hours,
                        LocalDate startDate, LocalDate endDate, LeaveRequestStatus status, boolean mine,
                        HalfDayPart halfDayPart) {
            this(id, employeeId, employeeName, departmentId, departmentName, leaveTypeName, leaveTypeColor, portion,
                    hours, startDate, endDate, status, mine, halfDayPart, null);
        }

        public DayLeave(Long id, Long employeeId, String employeeName, Long departmentId, String departmentName,
                        String leaveTypeName, String leaveTypeColor, DayPortion portion, Integer hours,
                        LocalDate startDate, LocalDate endDate, LeaveRequestStatus status, boolean mine) {
            this(id, employeeId, employeeName, departmentId, departmentName, leaveTypeName, leaveTypeColor, portion,
                    hours, startDate, endDate, status, mine, null);
        }

        public static DayLeave from(LeaveRequest r, boolean mine) {
            DayPortion portion = r.getPortion();
            return new DayLeave(
                    r.getId(),
                    r.getEmployee().getId(),
                    r.getEmployee().getName(),
                    r.getEmployee().getDepartmentId(),
                    r.getEmployee().getTeamNames(),
                    r.getLeaveType().getName(),
                    r.getLeaveType().getColorHex(),
                    portion,
                    portion == DayPortion.HOURLY ? WorkdayCalculator.hoursOf(r.getDays()) : null,
                    r.getStartDate(),
                    r.getEndDate(),
                    r.getStatus(),
                    mine,
                    r.getHalfDayPart(),
                    r.timeRange());
        }

        /** 종류(동료에게 숨긴 종류: 병가·경조사 등)를 가린 같은 휴가: "휴가"와 중립 색으로만 보인다. */
        public DayLeave withHiddenType() {
            return new DayLeave(id, employeeId, employeeName, departmentId, departmentName, HIDDEN_TYPE_NAME,
                    HIDDEN_TYPE_COLOR, portion, hours, startDate, endDate, status, mine, halfDayPart, timeRange);
        }
    }

    public record Reject(@Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason) {
    }

    public record CancelRequest(@Size(max = REASON_MAX, message = REASON_MAX_MESSAGE) String reason) {
    }

    public record Response(
            Long id,
            Long employeeId,
            String employeeName,
            String departmentName,
            Long leaveTypeId,
            String leaveTypeName,
            String leaveTypeColor,
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal days,
            DayPortion portion,
            Integer hours,
            /** 종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사 규정), 그 외 null */
            HalfDayPart halfDayPart,
            BigDecimal forfeitedDays,
            /** 기산일을 걸친 휴가의 차감 몫: 시작일 기간(이번 기간)·다음 기간. 걸치지 않으면 다음 기간 0 */
            BigDecimal currentPeriodDays,
            BigDecimal nextPeriodDays,
            String specialRuleName,
            BigDecimal specialRuleDays,
            /** 신청 당시 규정의 일수 기준(근무일·달력일). 규정 없이 낸 신청은 null */
            SpecialRuleDayBasis specialRuleDayBasis,
            LeaveRequestStatus status,
            String reason,
            String approverName,
            Instant approvedAt,
            /** 결재자의 마지막 처리가 자동 승인 설정에 따라 된 것인지(승인·취소 요청 중이면 승인, 취소면 취소) */
            boolean autoApproved,
            String rejectReason,
            String cancelReason,
            Instant createdAt,
            /** 결재가 들어온 때: 취소 요청 중이면 취소를 요청한 때, 아니면 신청한 때 */
            Instant requestedAt,
            /** 결재함에서만: 결재자 본인의 신청인지(자가 승인 건) */
            Boolean ownRequest,
            /** 결재함에서만: 결재자에게 보여 줄 경고(예: 팀 최소 보류 인원 부족) */
            String approvalWarning,
            /** 신청 응답: 결재할 사람이 없는 경우의 안내 */
            String requestWarning,
            /** 시간차 시각 "10:00~12:00"(예전 시간차·다른 단위는 null) */
            String timeRange) {

        public Response withInbox(boolean own, String warning) {
            return new Response(id, employeeId, employeeName, departmentName, leaveTypeId, leaveTypeName,
                    leaveTypeColor, startDate, endDate, days, portion, hours, halfDayPart, forfeitedDays,
                    currentPeriodDays, nextPeriodDays, specialRuleName, specialRuleDays, specialRuleDayBasis, status, reason, approverName, approvedAt, autoApproved, rejectReason,
                    cancelReason, createdAt, requestedAt, own, warning, requestWarning, timeRange);
        }

        public Response withRequestWarning(String warning) {
            return new Response(id, employeeId, employeeName, departmentName, leaveTypeId, leaveTypeName,
                    leaveTypeColor, startDate, endDate, days, portion, hours, halfDayPart, forfeitedDays,
                    currentPeriodDays, nextPeriodDays, specialRuleName, specialRuleDays, specialRuleDayBasis, status, reason, approverName, approvedAt, autoApproved, rejectReason,
                    cancelReason, createdAt, requestedAt, ownRequest, approvalWarning, warning, timeRange);
        }

        public static Response from(LeaveRequest r) {
            DayPortion portion = r.getPortion();
            return new Response(
                    r.getId(),
                    r.getEmployee().getId(),
                    r.getEmployee().getName(),
                    r.getEmployee().getTeamNames(),
                    r.getLeaveType().getId(),
                    r.getLeaveType().getName(),
                    r.getLeaveType().getColorHex(),
                    r.getStartDate(),
                    r.getEndDate(),
                    r.getDays(),
                    portion,
                    portion == DayPortion.HOURLY ? WorkdayCalculator.hoursOf(r.getDays()) : null,
                    r.getHalfDayPart(),
                    r.getForfeitedDays(),
                    r.getCurrentPeriodDeductedDays(),
                    r.getNextPeriodDeductedDays(),
                    r.getSpecialRuleName(),
                    r.getSpecialRuleDays(),
                    r.getSpecialRuleDayBasis(),
                    r.getStatus(),
                    r.getReason(),
                    r.getApprover() != null ? r.getApprover().getName() : null,
                    r.getApprovedAt(),
                    r.isAutoApproved(),
                    r.getRejectReason(),
                    r.getCancelReason(),
                    r.getCreatedAt(),
                    r.requestedAt(),
                    null,
                    null,
                    null,
                    r.timeRange());
        }
    }
}
