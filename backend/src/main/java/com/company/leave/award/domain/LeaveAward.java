package com.company.leave.award.domain;

import com.company.leave.common.crypto.EncryptedStringConverter;
import com.company.leave.common.entity.BaseTimeEntity;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 일반 포상 기록 하나: 직원 신청({@link AwardKind#REQUEST}) 또는 인사관리자 지급({@link AwardKind#GRANT}).
 * 항목 이름·설명·일수는 신청·지급 시점 값을 남긴다(항목을 나중에 바꾸거나 지워도 기록은 그대로, 2026-10-23 사용자 결정).
 * 승인·지급되면 그날이 속한 연차 기간({@link #appliedYear}) 잔여에 일수를 더하고, 회수하면 그 기간에서 뺀다.
 * 잔여를 바꾸는 일은 서비스가 하고, 여기서는 상태만 바꾼다.
 */
@Entity
@Table(name = "leave_awards")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LeaveAward extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    /** 고른 항목(지우면 null, 이름·설명·일수는 아래 스냅샷으로 남는다) */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "item_id")
    private AwardItem item;

    @Column(name = "item_name", nullable = false, length = 60)
    private String itemName;

    @Column(name = "item_description", length = 500)
    private String itemDescription;

    @Column(nullable = false)
    private BigDecimal days;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private AwardKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private AwardStatus status;

    /** 신청 사유(선택) 또는 지급 사유(선택) */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String reason;

    /** 일수를 더한 잔액 행의 연차 기간. 승인·지급 전에는 null */
    @Column(name = "applied_year")
    private Integer appliedYear;

    /** 자동 승인 설정으로 신청과 함께 승인됐는지 */
    @Column(name = "auto_approved", nullable = false)
    private boolean autoApproved;

    /** 승인·반려·지급한 사람(자동 승인이면 null) */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by")
    private Employee decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "reject_reason", columnDefinition = "text")
    private String rejectReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "revoked_by")
    private Employee revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "revoke_reason", columnDefinition = "text")
    private String revokeReason;

    /** 낙관적 락: 두 인사관리자가 같은 신청을 동시에 처리하면 한쪽만 반영된다. */
    @Getter(AccessLevel.NONE)
    @Version
    @Column(nullable = false)
    private long version;

    private LeaveAward(Employee employee, AwardItem item, AwardKind kind, AwardStatus status, String reason) {
        this.employee = employee;
        this.item = item;
        this.itemName = item.getName();
        this.itemDescription = item.getDescription();
        this.days = item.getDays();
        this.kind = kind;
        this.status = status;
        this.reason = reason;
    }

    /** 직원 신청: 결재 대기로 시작한다. */
    public static LeaveAward request(Employee employee, AwardItem item, String reason) {
        return new LeaveAward(employee, item, AwardKind.REQUEST, AwardStatus.PENDING, reason);
    }

    /** 인사관리자 지급: 신청 없이 처음부터 승인이다. */
    public static LeaveAward grant(Employee employee, AwardItem item, String reason, Employee by, Instant when,
                                   int year) {
        LeaveAward a = new LeaveAward(employee, item, AwardKind.GRANT, AwardStatus.APPROVED, reason);
        a.decidedBy = by;
        a.decidedAt = when;
        a.appliedYear = year;
        return a;
    }

    /**
     * 승인(인사관리자 또는 자동 승인).
     *
     * @param by   승인한 사람. 자동 승인이면 null
     * @param year 일수를 더한 연차 기간
     */
    public void approve(Employee by, Instant when, int year) {
        requireStatus(AwardStatus.PENDING);
        this.status = AwardStatus.APPROVED;
        this.decidedBy = by;
        this.decidedAt = when;
        this.appliedYear = year;
        this.autoApproved = by == null;
    }

    public void reject(Employee by, Instant when, String reason) {
        requireStatus(AwardStatus.PENDING);
        this.status = AwardStatus.REJECTED;
        this.decidedBy = by;
        this.decidedAt = when;
        this.rejectReason = reason;
    }

    /** 결재 전에 본인이 철회 */
    public void withdraw() {
        requireStatus(AwardStatus.PENDING);
        this.status = AwardStatus.WITHDRAWN;
    }

    /** 승인·지급한 포상을 회수 */
    public void revoke(Employee by, Instant when, String reason) {
        requireStatus(AwardStatus.APPROVED);
        this.status = AwardStatus.REVOKED;
        this.revokedBy = by;
        this.revokedAt = when;
        this.revokeReason = reason;
    }

    private void requireStatus(AwardStatus expected) {
        if (status != expected) {
            throw new BusinessException(ErrorCode.CONFLICT, ALREADY_HANDLED);
        }
    }

    /** 상태가 이미 바뀐 건을 다시 처리하려 할 때(다른 사람이 먼저 처리함) */
    public static final String ALREADY_HANDLED = "이미 처리된 포상입니다. 화면을 새로고침해 주세요.";
}
