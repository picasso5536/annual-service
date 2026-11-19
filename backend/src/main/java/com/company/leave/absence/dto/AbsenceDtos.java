package com.company.leave.absence.dto;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceKind;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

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

    /** 휴직이 확정되면 겹치는 휴가 한 건에 일어날 일: 반려(결재 대기), 취소하고 연차 돌려줌(승인·취소 요청 중), 처리 못 함 */
    public enum ImpactAction { REJECT, CANCEL, NONE }

    /**
     * 휴직 확정(승인·강제 등록·연장)으로 처리될 휴가 한 건(미리보기, 휴직 결정 7).
     *
     * @param days          휴가 일수(반차 0.5, 시간차는 시간 ÷ 8)
     * @param deductedDays  차감한 연차(취소하면 돌려받는 몫, 기간을 걸치면 두 기간 합)
     * @param hours         시간차면 시간 수, 아니면 null
     */
    public record ImpactItem(Long requestId, String leaveTypeName, LocalDate startDate, LocalDate endDate,
                             BigDecimal days, BigDecimal deductedDays, DayPortion portion, Integer hours,
                             HalfDayPart halfDayPart, String timeRange, LeaveRequestStatus status,
                             ImpactAction action) {

        public static ImpactItem from(LeaveRequest r, ImpactAction action) {
            DayPortion portion = r.getPortion();
            return new ImpactItem(r.getId(), r.getLeaveType().getName(), r.getStartDate(), r.getEndDate(),
                    r.getDays(), r.getDeductedDays(), portion,
                    portion == DayPortion.HOURLY ? WorkdayCalculator.hoursOf(r.getDays()) : null,
                    r.getHalfDayPart(), r.timeRange(), r.getStatus(), action);
        }
    }

    /**
     * 휴직이 확정되면 겹치는 휴가 처리 미리보기(휴직 결정 7). 실제 처리와 같은 계산이다.
     *
     * @param affected            반려·취소될 휴가(시작일순)
     * @param untouched           처리할 수 없는 휴가: 바로 앞 연차 기간 시작일 전에 시작한 승인·취소 요청 중 휴가(그대로 남는다)
     * @param firstCorrectableDay 그 기준 날짜(바로 앞 연차 기간 시작일). 겹치는 휴가가 없으면 null
     */
    public record Impact(List<ImpactItem> affected, List<ImpactItem> untouched, LocalDate firstCorrectableDay) {

        public static final Impact NONE = new Impact(List.of(), List.of(), null);

        public static Impact from(LeaveRequestService.AbsenceConflicts c) {
            List<ImpactItem> affected = new ArrayList<>();
            c.reject().forEach(r -> affected.add(ImpactItem.from(r, ImpactAction.REJECT)));
            c.cancel().forEach(r -> affected.add(ImpactItem.from(r, ImpactAction.CANCEL)));
            affected.sort(Comparator.comparing(ImpactItem::startDate).thenComparing(ImpactItem::requestId));
            List<ImpactItem> untouched = c.untouched().stream().map(r -> ImpactItem.from(r, ImpactAction.NONE))
                    .toList();
            return new Impact(affected, untouched, c.firstCorrectableDay());
        }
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
