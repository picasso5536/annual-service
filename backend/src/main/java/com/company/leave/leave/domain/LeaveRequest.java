package com.company.leave.leave.domain;

import com.company.leave.common.crypto.EncryptedStringConverter;
import com.company.leave.common.entity.BaseTimeEntity;
import com.company.leave.employee.domain.Employee;
import com.company.leave.policy.domain.SpecialRuleDayBasis;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 휴가 신청/결재 건.
 */
@Entity
@Table(name = "leave_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LeaveRequest extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "leave_type_id", nullable = false)
    private LeaveType leaveType;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    /** 기록/표시용 기간(근무일, 반차=0.5). 캘린더·리포트에 사용. */
    @Column(nullable = false)
    private BigDecimal days;

    /** 실제 연차 잔액 차감액(= 근무일수 × 휴가유형 deductDays, 반차=deductDays). 비차감 유형은 0. */
    @Column(name = "deducted_days", nullable = false)
    private BigDecimal deductedDays = BigDecimal.ZERO;

    /** 이 신청(병가 등 연차 소진 후 쓰는 종류) 승인으로 소멸시킨 남은 연차(2026-10-27 전 규칙, 이후 새 신청은 늘 0). 취소되면 되돌린다. */
    @Column(name = "forfeited_days", nullable = false)
    private BigDecimal forfeitedDays = BigDecimal.ZERO;

    /** 신청 때 고른 경조사·공가 규정(규정이 삭제되면 null, 이름·일수는 신청 당시 값으로 남음). */
    @Column(name = "special_rule_id")
    private Long specialRuleId;

    @Column(name = "special_rule_name", length = 60)
    private String specialRuleName;

    @Column(name = "special_rule_days")
    private BigDecimal specialRuleDays;

    /** 신청 당시 규정의 일수 기준(달력일 기준이면 days 가 주말·공휴일을 포함한 달력일 수). 규정 없이 낸 신청은 null */
    @Enumerated(EnumType.STRING)
    @Column(name = "special_rule_day_basis", length = 20)
    private SpecialRuleDayBasis specialRuleDayBasis;

    /** 종일 단위 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사·공가 규정). 그 외 null. */
    @Enumerated(EnumType.STRING)
    @Column(name = "half_day_part", length = 2)
    private HalfDayPart halfDayPart;

    /** 시간차의 시각(V21, 2026-10-23). 끝 = 시작 + 시간 수(2026-10-26 점심시간 계산 없앰). 예전 시간차와 다른 단위는 null. */
    @Column(name = "start_time")
    private LocalTime startTime;

    @Column(name = "end_time")
    private LocalTime endTime;

    @Column(name = "applied_year", nullable = false)
    private int appliedYear;

    /**
     * deductedDays 중 다음 연차 기간(applied_year + 1)에서 빼는 몫. 휴가가 기산일을 걸치면 기산일부터의 날짜분.
     * 나머지(deductedDays − 이 값)는 applied_year 기간에서 뺀다.
     */
    @Column(name = "next_period_deducted_days", nullable = false)
    private BigDecimal nextPeriodDeductedDays = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LeaveRequestStatus status = LeaveRequestStatus.PENDING;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String reason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approver_id")
    private Employee approver;

    @Column(name = "approved_at")
    private Instant approvedAt;

    /**
     * 결재자의 마지막 처리가 자동 승인 설정에 따라 된 것인지. 승인·취소 요청 중이면 승인이, 취소면 취소가 자동이었다.
     * 사람이 처리하면(승인·반려·취소 승인·강제 취소 등) 다시 false 가 된다. 취소 요청 반려는 승인을 되살릴 뿐이라 그대로 둔다.
     */
    @Column(name = "auto_approved", nullable = false)
    private boolean autoApproved = false;

    /**
     * 인사관리자가 휴가 직접 등록으로 만든 휴가인지(V40). 이 휴가의 메일은 모두 사유 줄을 "등록 사유"로 쓴다.
     * 자동 승인({@link #autoApproved})과는 다른 축이다: 이 값은 누가 만들었나, autoApproved 는 어떻게 승인됐나.
     * V40 전에 만든 행은 알 수 없어 false 다.
     */
    @Column(name = "direct_registered", nullable = false)
    private boolean directRegistered = false;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "reject_reason", columnDefinition = "text")
    private String rejectReason;

    /** 낙관적 락: 두 결재자가 같은 신청을 동시에 처리하면 한쪽만 반영된다. */
    @Getter(AccessLevel.NONE)
    @Version
    @Column(nullable = false)
    private long version;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "cancel_reason", columnDefinition = "text")
    private String cancelReason;

    /**
     * 묶음 신청(떨어진 날짜를 한 번에 신청)이면 그 묶음의 첫 신청 ID(첫 신청은 자기 ID), 아니면 null.
     * 이 건의 메일은 모두 묶음 메일의 대화에 붙는다(V23).
     */
    @Column(name = "batch_root_id")
    private Long batchRootId;

    public LeaveRequest(Employee employee, LeaveType leaveType, LocalDate startDate,
                        LocalDate endDate, BigDecimal days, BigDecimal deductedDays,
                        int appliedYear, String reason) {
        this.employee = employee;
        this.leaveType = leaveType;
        this.startDate = startDate;
        this.endDate = endDate;
        this.days = days;
        this.deductedDays = deductedDays != null ? deductedDays : BigDecimal.ZERO;
        this.appliedYear = appliedYear;
        this.reason = reason;
        this.status = LeaveRequestStatus.PENDING;
    }

    /** 인사관리자 직접 등록으로 만든 휴가로 표시한다. */
    public void markDirectRegistered() {
        this.directRegistered = true;
    }

    /** 묶음 신청에 넣는다(저장해 ID 가 생긴 뒤). rootId 는 묶음의 첫 신청 ID. */
    public void joinBatch(Long rootId) {
        this.batchRootId = rootId;
    }

    public void approve(Employee approver, Instant when) {
        this.status = LeaveRequestStatus.APPROVED;
        this.approver = approver;
        this.approvedAt = when;
        this.autoApproved = false;
    }

    /**
     * 자동 승인(설정에 따라 신청과 함께 승인).
     *
     * @param approver 결재자(팀장 또는 자가 승인하는 본인)
     */
    public void autoApprove(Employee approver, Instant when) {
        approve(approver, when);
        this.autoApproved = true;
    }

    public void reject(Employee approver, String reason, Instant when) {
        this.status = LeaveRequestStatus.REJECTED;
        this.approver = approver;
        this.rejectReason = reason;
        this.approvedAt = when;
        this.autoApproved = false;
    }

    public void cancel() {
        this.status = LeaveRequestStatus.CANCELLED;
        this.autoApproved = false;
    }

    /** 취소 자동 승인: 본인이 시작 전에 취소한 승인 휴가를 설정에 따라 바로 확정 취소. 취소 사유는 남긴다. */
    public void autoApproveCancel(String reason) {
        this.status = LeaveRequestStatus.CANCELLED;
        this.cancelReason = reason;
        this.autoApproved = true;
    }

    /** 공휴일 추가 등으로 일수를 다시 계산한 값으로 덮어쓴다(차감 전·후 모두 새 값 기준). */
    public void adjustDays(BigDecimal days, BigDecimal deductedDays) {
        this.days = days;
        this.deductedDays = deductedDays;
    }

    /** 연차 기간 배정: 시작일이 속한 기간과, 그중 다음 기간에서 뺄 몫(공휴일 재계산·기간 전환 때 다시 정함). */
    public void assignPeriods(int appliedYear, BigDecimal nextPeriodDeductedDays) {
        this.appliedYear = appliedYear;
        this.nextPeriodDeductedDays = nextPeriodDeductedDays != null ? nextPeriodDeductedDays : BigDecimal.ZERO;
    }

    /** 경조사·공가 규정 연결(신청 당시 이름·일수를 함께 기록). 근무일 기준 규정. */
    public void attachSpecialRule(Long ruleId, String ruleName, BigDecimal ruleDays) {
        attachSpecialRule(ruleId, ruleName, ruleDays, SpecialRuleDayBasis.WORKDAYS);
    }

    /** 경조사·공가 규정 연결(신청 당시 이름·일수·일수 기준을 함께 기록). */
    public void attachSpecialRule(Long ruleId, String ruleName, BigDecimal ruleDays, SpecialRuleDayBasis dayBasis) {
        this.specialRuleId = ruleId;
        this.specialRuleName = ruleName;
        this.specialRuleDays = ruleDays;
        this.specialRuleDayBasis = dayBasis;
    }

    /**
     * 달력일 기준 규정으로 낸 종일 신청인지: days 가 기간의 모든 날(주말·공휴일 포함)이다.
     * 반일 규정 반차는 기준과 상관없이 0.5일이라 아니다.
     */
    public boolean countsCalendarDays() {
        return specialRuleDayBasis == SpecialRuleDayBasis.CALENDAR_DAYS && getPortion() == DayPortion.FULL;
    }

    /** 종일 단위 종류를 오전·오후 반차로 신청(0.5일 경조사·공가 규정). */
    public void markHalfDay(HalfDayPart part) {
        this.halfDayPart = part;
    }

    /** 시간차의 시각을 정한다(신청·등록 때 한 번). */
    public void markTime(LocalTime start, LocalTime end) {
        this.startTime = start;
        this.endTime = end;
    }

    /** 시간차 시각 "10:00~12:00"(시각이 없으면 null). */
    public String timeRange() {
        return startTime != null && endTime != null ? startTime + "~" + endTime : null;
    }

    /** 이 신청의 실제 단위: 종일 종류를 반차로 신청했으면 HALF, 아니면 휴가 종류의 단위. */
    public DayPortion getPortion() {
        return halfDayPart != null ? DayPortion.HALF : leaveType.getPortion();
    }

    /** 반차의 오전·오후: 반일 규정으로 고른 값, 아니면 종류(오전 반차·오후 반차). 알 수 없으면 null. */
    public HalfDayPart halfSide() {
        return halfDayPart != null ? halfDayPart : leaveType.halfDayPart();
    }

    /** 반차·시간차(하루만, 1일 미만). 종일 종류의 반차 신청 포함. */
    public boolean isPartialDay() {
        return getPortion().isPartial();
    }

    /** 승인 때 소멸시킨 남은 연차를 기록한다. */
    public void recordForfeit(BigDecimal days) {
        this.forfeitedDays = days;
    }

    /** 소멸분을 되돌린 뒤 기록을 지운다(이중 복구 방지). 되돌릴 양을 반환. */
    public BigDecimal takeForfeitForRestore() {
        BigDecimal days = this.forfeitedDays;
        this.forfeitedDays = BigDecimal.ZERO;
        return days;
    }

    /** 시스템 자동 취소(예: 기간 전체가 공휴일이 됨, 자동 승인을 켤 때 날짜가 지난 결재 대기). 사유를 남긴다. */
    public void autoCancel(String reason) {
        this.status = LeaveRequestStatus.CANCELLED;
        this.cancelReason = reason;
        this.autoApproved = false;
    }

    /** 인사관리자의 강제 취소(승인된 휴가, 시작 후도 가능). 사유를 남긴다. */
    public void forceCancel(String reason) {
        this.status = LeaveRequestStatus.CANCELLED;
        this.cancelReason = reason;
        this.autoApproved = false;
    }

    /** 승인된 휴가에 대한 취소 요청 (결재자 결재 대기). 승인이 자동이었다는 표시는 그대로 둔다. */
    public void requestCancel(String reason) {
        this.status = LeaveRequestStatus.CANCEL_REQUESTED;
        this.cancelReason = reason;
    }

    /** 취소 요청 반려 → 승인 상태로 복귀. */
    public void rejectCancel() {
        this.status = LeaveRequestStatus.APPROVED;
        this.cancelReason = null;
    }

    /** 아직 결재 전(대기). 잔액·겹침 계산에서는 대기로 본다. */
    public boolean isAwaitingApproval() {
        return status == LeaveRequestStatus.PENDING;
    }

    public boolean isCancelRequested() {
        return status == LeaveRequestStatus.CANCEL_REQUESTED;
    }

    /**
     * 결재가 들어온 때: 취소 요청 중이면 취소를 요청한 때, 아니면 신청한 때.
     * 취소 요청 시각 열이 따로 없어 마지막 수정 시각을 쓴다(취소 요청 중에는 공휴일 반영으로 일수가 바뀔 때만 다시 바뀜).
     */
    public Instant requestedAt() {
        return isCancelRequested() && getUpdatedAt() != null ? getUpdatedAt() : getCreatedAt();
    }

    /** applied_year 기간에서 빼는 몫. */
    public BigDecimal getCurrentPeriodDeductedDays() {
        return deductedDays.subtract(nextPeriodDeductedDays);
    }
}
