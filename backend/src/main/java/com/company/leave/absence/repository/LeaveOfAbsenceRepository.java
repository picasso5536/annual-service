package com.company.leave.absence.repository;

import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 휴직 기록. 날짜와 상태는 평문이라 SQL 로 거르고, 사유 칸(암호문)으로는 거르거나 정렬하지 않는다.
 */
public interface LeaveOfAbsenceRepository extends JpaRepository<LeaveOfAbsence, Long>,
        JpaSpecificationExecutor<LeaveOfAbsence> {

    /**
     * 한 직원의 주어진 상태 휴직 중 [start, end](양 끝 포함)와 하루라도 겹치는 것. 맞닿는 것(앞 휴직의 종료일 다음 날 시작)은
     * 겹치지 않는다.
     */
    @Query("select a from LeaveOfAbsence a where a.employee.id = :employeeId and a.status in :statuses"
            + " and a.startDate <= :end and a.endDate >= :start order by a.startDate")
    List<LeaveOfAbsence> findOverlapping(@Param("employeeId") Long employeeId,
                                         @Param("statuses") Collection<AbsenceStatus> statuses,
                                         @Param("start") LocalDate start, @Param("end") LocalDate end);

    /** 내 휴직 기록: 시작일 최신순 */
    List<LeaveOfAbsence> findByEmployeeIdOrderByStartDateDescIdDesc(Long employeeId);

    /** 상태별 전체(인사관리자 결재함): 신청 최신순 */
    List<LeaveOfAbsence> findByStatusOrderByCreatedAtDescIdDesc(AbsenceStatus status);

    /** 상태별, 주어진 직원들(팀장 결재함): 신청 최신순 */
    List<LeaveOfAbsence> findByStatusAndEmployeeIdInOrderByCreatedAtDescIdDesc(AbsenceStatus status,
                                                                             Collection<Long> employeeIds);

    /** 이 직원이 이날 확정된(승인) 휴직 기간 안인지: 그 휴직(겹침 금지라 많아야 하나) */
    @Query("select a from LeaveOfAbsence a where a.employee.id = :employeeId"
            + " and a.status = com.company.leave.absence.domain.AbsenceStatus.APPROVED"
            + " and a.startDate <= :date and a.endDate >= :date")
    Optional<LeaveOfAbsence> findApprovedCovering(@Param("employeeId") Long employeeId,
                                                  @Param("date") LocalDate date);

    /** 이날 확정된(승인) 휴직 기간 안인 직원 ID(촉진·안내 메일에서 휴직자를 뺄 때) */
    @Query("select distinct a.employee.id from LeaveOfAbsence a"
            + " where a.status = com.company.leave.absence.domain.AbsenceStatus.APPROVED"
            + " and a.startDate <= :date and a.endDate >= :date")
    List<Long> findEmployeeIdsOnApprovedAbsence(@Param("date") LocalDate date);

    /** 이날 확정된(승인) 휴직 기간 안인 직원과 그 기간(사용자 목록의 휴직 표시). 사유 칸은 읽지 않는다 */
    @Query("select new com.company.leave.absence.repository.ApprovedAbsenceSpan(a.employee.id, a.startDate, a.endDate)"
            + " from LeaveOfAbsence a"
            + " where a.status = com.company.leave.absence.domain.AbsenceStatus.APPROVED"
            + " and a.startDate <= :date and a.endDate >= :date")
    List<ApprovedAbsenceSpan> findApprovedSpansOn(@Param("date") LocalDate date);

    /**
     * 모든 직원의 확정(승인)된 휴직 중 [from, to](양 끝 포함)와 하루라도 겹치는 것, 시작일순(리포트 엑셀 "휴직 내역" 표).
     */
    @Query("select a from LeaveOfAbsence a"
            + " where a.status = com.company.leave.absence.domain.AbsenceStatus.APPROVED"
            + " and a.startDate <= :to and a.endDate >= :from order by a.startDate, a.id")
    List<LeaveOfAbsence> findApprovedBetween(@Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * 이 직원의 확정(승인)된 휴직 중 신청 때 종류가 "비율 차감"(출근 인정 아님)이던 것, 시작일순. 다음 연차를 줄이는 휴직이다
     * (휴직 결정 8). 지금 종류 값이 아니라 기록에 남긴 값으로 고른다.
     */
    @Query("select a from LeaveOfAbsence a where a.employee.id = :employeeId"
            + " and a.status = com.company.leave.absence.domain.AbsenceStatus.APPROVED"
            + " and a.countsAsAttendance = false order by a.startDate")
    List<LeaveOfAbsence> findAccrualReducing(@Param("employeeId") Long employeeId);

    /**
     * 기록의 지금 상태를 DB 에서 읽는다(이미 불러온 엔티티의 예전 값이 아니라). 직원 잠금을 기다리는 동안 다른 결재자가
     * 먼저 처리했는지 확인할 때 쓴다.
     */
    @Query("select a.status from LeaveOfAbsence a where a.id = :id")
    Optional<AbsenceStatus> findCurrentStatus(@Param("id") Long id);
}
