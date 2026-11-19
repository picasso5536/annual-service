package com.company.leave.absence.domain;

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
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 휴직 기록 하나(V38, docs/decisions/2026-11-17-leave-of-absence.md): 사원 신청({@link AbsenceKind#REQUEST}, 결재 대기에서
 * 시작) 또는 인사관리자 강제 등록({@link AbsenceKind#REGISTER}, 처음부터 승인).
 * <ul>
 *   <li>종류 이름·구분·연차 계산은 신청 시점 값을 남긴다(결정 8: 종류를 나중에 바꾸거나 지워도 지난 계산은 그대로).</li>
 *   <li>사유·반려 사유·취소 사유는 개인정보라 암호화해 저장한다.</li>
 *   <li>상태 바꾸기는 여기서 앞 상태를 확인한다: 승인·반려·철회는 결재 대기만, 취소·종료일 바꾸기는 승인만.
 *       누가 할 수 있는지와 겹침·최대 기간은 서비스가 본다.</li>
 * </ul>
 */
@Entity
@Table(name = "leave_of_absences")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LeaveOfAbsence extends BaseTimeEntity {

    /** 상태가 이미 바뀐 건을 다시 처리하려 할 때(다른 사람이 먼저 처리함) */
    public static final String ALREADY_HANDLED = "이미 처리된 휴직입니다. 화면을 새로고침해 주세요.";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    /** 고른 종류(지우면 null, 이름·구분·연차 계산은 아래 스냅샷으로 남는다) */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "type_id")
    private AbsenceType type;

    @Column(name = "type_name", nullable = false, length = 60)
    private String typeName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private AbsenceCategory category;

    /** 신청 시점의 연차 계산: 출근으로 봄(true) / 휴직한 근무일 비율만큼 다음 연차를 줄임(false) */
    @Column(name = "counts_as_attendance", nullable = false)
    private boolean countsAsAttendance;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    /** 마지막 휴직일(이날까지 휴직, 다음 날 복직). 인사관리자가 조기 복직이면 앞당기고 연장이면 늦춘다 */
    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private AbsenceKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private AbsenceStatus status;

    /** 부서 자동 승인·본인 결재로 신청과 함께 승인됐는지 */
    @Column(name = "auto_approved", nullable = false)
    private boolean autoApproved;

    /** 승인·반려·강제 등록한 사람(최상위 부서 팀장 공석 설정의 자동 승인이면 null) */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by")
    private Employee decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "reject_reason", columnDefinition = "text")
    private String rejectReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by")
    private Employee cancelledBy;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "cancel_reason", columnDefinition = "text")
    private String cancelReason;

    /** 신청한 사원 본인 또는 강제 등록한 인사관리자 */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private Employee createdBy;

    /** 낙관적 락: 두 결재자가 같은 신청을 동시에 처리하면 한쪽만 반영된다 */
    @Getter(AccessLevel.NONE)
    @Version
    @Column(nullable = false)
    private long version;

    private LeaveOfAbsence(Employee employee, AbsenceType type, LocalDate start, LocalDate end, String reason,
                           AbsenceKind kind, AbsenceStatus status, Employee createdBy) {
        this.employee = employee;
        this.type = type;
        this.typeName = type.getName();
        this.category = type.getCategory();
        this.countsAsAttendance = type.isCountsAsAttendance();
        this.startDate = start;
        this.endDate = end;
        this.reason = reason;
        this.kind = kind;
        this.status = status;
        this.createdBy = createdBy;
    }

    /** 사원 신청: 결재 대기로 시작한다. */
    public static LeaveOfAbsence request(Employee employee, AbsenceType type, LocalDate start, LocalDate end,
                                         String reason) {
        return new LeaveOfAbsence(employee, type, start, end, reason, AbsenceKind.REQUEST, AbsenceStatus.PENDING,
                employee);
    }

    /** 인사관리자 강제 등록: 결재 없이 처음부터 승인이다(결정 4). */
    public static LeaveOfAbsence register(Employee employee, AbsenceType type, LocalDate start, LocalDate end,
                                          String reason, Employee hr, Instant when) {
        LeaveOfAbsence a = new LeaveOfAbsence(employee, type, start, end, reason, AbsenceKind.REGISTER,
                AbsenceStatus.APPROVED, hr);
        a.decidedBy = hr;
        a.decidedAt = when;
        return a;
    }

    /**
     * 승인(결재자 또는 자동 승인).
     *
     * @param by   승인한 사람. 최상위 부서 팀장 공석 설정의 자동 승인이면 null
     * @param auto 부서 자동 승인·본인 결재로 신청과 함께 승인
     */
    public void approve(Employee by, Instant when, boolean auto) {
        requireStatus(AbsenceStatus.PENDING);
        this.status = AbsenceStatus.APPROVED;
        this.decidedBy = by;
        this.decidedAt = when;
        this.autoApproved = auto;
    }

    public void reject(Employee by, Instant when, String reason) {
        requireStatus(AbsenceStatus.PENDING);
        this.status = AbsenceStatus.REJECTED;
        this.decidedBy = by;
        this.decidedAt = when;
        this.rejectReason = reason;
    }

    /** 결재 전에 본인이 철회 */
    public void withdraw() {
        requireStatus(AbsenceStatus.PENDING);
        this.status = AbsenceStatus.WITHDRAWN;
    }

    /** 확정된 휴직을 인사관리자가 취소 */
    public void cancel(Employee by, Instant when, String reason) {
        requireStatus(AbsenceStatus.APPROVED);
        this.status = AbsenceStatus.CANCELLED;
        this.cancelledBy = by;
        this.cancelledAt = when;
        this.cancelReason = reason;
    }

    /**
     * 확정된 휴직의 종료일을 바꾼다. 시작일보다 앞설 수 없다. 앞당기기(조기 복직)인지 늘리기인지와 최대 기간은
     * 서비스가 정한다(늘리기 = 연장은 지금 종류의 최대 기간 안에서, 2026-11-19 사용자 결정).
     */
    public void changeEndDate(LocalDate newEnd) {
        requireStatus(AbsenceStatus.APPROVED);
        if (newEnd == null || newEnd.isBefore(startDate)) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직 종료일은 시작일과 같거나 뒤여야 합니다.");
        }
        this.endDate = newEnd;
    }

    /** 결재 대기 또는 승인(겹침을 세는 상태) */
    public boolean isActive() {
        return AbsenceStatus.ACTIVE.contains(status);
    }

    /** [from, to](양 끝 포함)와 하루라도 겹치는지 */
    public boolean overlaps(LocalDate from, LocalDate to) {
        return !startDate.isAfter(to) && !endDate.isBefore(from);
    }

    /** 기간의 달력일 수(시작일·종료일 포함) */
    public long calendarDays() {
        return ChronoUnit.DAYS.between(startDate, endDate) + 1;
    }

    private void requireStatus(AbsenceStatus expected) {
        if (status != expected) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_STATE, ALREADY_HANDLED);
        }
    }
}
