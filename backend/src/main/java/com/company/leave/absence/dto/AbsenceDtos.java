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

/** 휴직 신청·결재·강제 등록·기간 변경(조기 복직·연장)·취소 요청과 응답(2026-11-17 결정). */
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

    /**
     * 기간 변경(인사관리자): 새 마지막 휴직일. 지금 종료일보다 앞이면 조기 복직(시작일까지), 뒤면 연장(종류의 최대 기간 안에서)
     */
    public record EndDate(@NotNull LocalDate endDate) {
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
     * @param sameTypeDaysInYear 결재 대기 목록·휴직 목록에서만: 시작일이 속한 해(1월 1일 ~ 12월 31일)에 같은 직원이 같은 종류로
     *                     결재 대기·확정한 달력일 수(이 휴직 제외, 그해 안의 날만). 종류의 최대 기간이 "일"일 때만(가족돌봄휴직 연
     *                     90일을 결재자가 보도록), 그 밖은 null
     */
    public record Absence(Long id, Long employeeId, String employeeName, String teamNames,
                          EmployeeStatus employeeStatus, Long typeId, String typeName, AbsenceCategory category,
                          boolean countsAsAttendance, LocalDate startDate, LocalDate endDate, long days,
                          String reason, AbsenceKind kind, AbsenceStatus status, boolean autoApproved,
                          String decidedByName, Instant decidedAt, String rejectReason, String cancelledByName,
                          Instant cancelledAt, String cancelReason, String createdByName, Instant createdAt,
                          String warning, Long sameTypeDaysInYear) {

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
                    nameOf(a.getCreatedBy()), a.getCreatedAt(), null, null);
        }

        public Absence withWarning(String text) {
            return new Absence(id, employeeId, employeeName, teamNames, employeeStatus, typeId, typeName, category,
                    countsAsAttendance, startDate, endDate, days, reason, kind, status, autoApproved, decidedByName,
                    decidedAt, rejectReason, cancelledByName, cancelledAt, cancelReason, createdByName, createdAt,
                    text, sameTypeDaysInYear);
        }

        public Absence withSameTypeDaysInYear(Long total) {
            return new Absence(id, employeeId, employeeName, teamNames, employeeStatus, typeId, typeName, category,
                    countsAsAttendance, startDate, endDate, days, reason, kind, status, autoApproved, decidedByName,
                    decidedAt, rejectReason, cancelledByName, cancelledAt, cancelReason, createdByName, createdAt,
                    warning, total);
        }

        private static String nameOf(Employee e) {
            return e != null ? e.getName() : null;
        }
    }
}
