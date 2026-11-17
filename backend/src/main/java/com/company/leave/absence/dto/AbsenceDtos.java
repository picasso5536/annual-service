package com.company.leave.absence.dto;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceKind;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;

/** 휴직 신청·결재·강제 등록·조기 복직·취소 요청과 응답(2026-11-17 결정). */
public final class AbsenceDtos {

    private AbsenceDtos() {
    }

    /** 사유·반려 사유·취소 사유의 최대 글자 수 */
    public static final int REASON_MAX = 500;

    /** 사원 신청. 사유는 종류가 "사유 필수"일 때만 필수(서비스가 종류 이름과 함께 안내) */
    public record Apply(@NotNull Long typeId, @NotNull LocalDate startDate, @NotNull LocalDate endDate,
                        @Size(max = REASON_MAX) String reason) {
    }

    /** 인사관리자 강제 등록: 지난 날짜도 되지만 입사일 전은 안 된다 */
    public record Register(@NotNull Long employeeId, @NotNull Long typeId, @NotNull LocalDate startDate,
                           @NotNull LocalDate endDate, @Size(max = REASON_MAX) String reason) {
    }

    /** 반려(사유 필수) */
    public record Reject(@NotBlank @Size(max = REASON_MAX) String reason) {
    }

    /** 확정된 휴직 취소(인사관리자, 사유 필수) */
    public record Cancel(@NotBlank @Size(max = REASON_MAX) String reason) {
    }

    /** 조기 복직: 새 마지막 휴직일(시작일 ~ 지금 종료일 전날) */
    public record Shorten(@NotNull LocalDate endDate) {
    }

    /** 결재함 "대기 N"에 더할 휴직 결재 대기 수 */
    public record PendingCount(long count) {
    }

    /**
     * 휴직 기록 하나.
     *
     * @param days         기간의 달력일 수(시작일·종료일 포함)
     * @param reason       사유. 본인·결재할 수 있는 사람·인사관리자에게만, 그 밖은 null(반려·취소 사유도 같다)
     * @param decidedByName 승인·반려·강제 등록한 사람(최상위 부서 팀장 공석 설정의 자동 승인이면 null)
     * @param warning      신청했는데 결재할 사람이 아무도 없을 때의 안내(그 밖은 null)
     */
    public record Absence(Long id, Long employeeId, String employeeName, String teamNames,
                          EmployeeStatus employeeStatus, Long typeId, String typeName, AbsenceCategory category,
                          boolean countsAsAttendance, LocalDate startDate, LocalDate endDate, long days,
                          String reason, AbsenceKind kind, AbsenceStatus status, boolean autoApproved,
                          String decidedByName, Instant decidedAt, String rejectReason, String cancelledByName,
                          Instant cancelledAt, String cancelReason, String createdByName, Instant createdAt,
                          String warning) {

        /**
         * @param showReasons 사유 칸들을 보여 줄지(본인·결재할 수 있는 사람·인사관리자)
         */
        public static Absence from(LeaveOfAbsence a, boolean showReasons) {
            Employee e = a.getEmployee();
            return new Absence(a.getId(), e.getId(), e.getName(), e.getTeamNames(), e.getStatus(),
                    a.getType() != null ? a.getType().getId() : null, a.getTypeName(), a.getCategory(),
                    a.isCountsAsAttendance(), a.getStartDate(), a.getEndDate(), a.calendarDays(),
                    showReasons ? a.getReason() : null, a.getKind(), a.getStatus(), a.isAutoApproved(),
                    nameOf(a.getDecidedBy()), a.getDecidedAt(), showReasons ? a.getRejectReason() : null,
                    nameOf(a.getCancelledBy()), a.getCancelledAt(), showReasons ? a.getCancelReason() : null,
                    nameOf(a.getCreatedBy()), a.getCreatedAt(), null);
        }

        public Absence withWarning(String text) {
            return new Absence(id, employeeId, employeeName, teamNames, employeeStatus, typeId, typeName, category,
                    countsAsAttendance, startDate, endDate, days, reason, kind, status, autoApproved, decidedByName,
                    decidedAt, rejectReason, cancelledByName, cancelledAt, cancelReason, createdByName, createdAt,
                    text);
        }

        private static String nameOf(Employee e) {
            return e != null ? e.getName() : null;
        }
    }
}
