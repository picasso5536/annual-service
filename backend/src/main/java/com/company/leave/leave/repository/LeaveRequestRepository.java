package com.company.leave.leave.repository;

import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LeaveRequestRepository extends JpaRepository<LeaveRequest, Long>,
        JpaSpecificationExecutor<LeaveRequest> {

    /** 직원별 휴가 잠금({@link #lockEmployee})의 앞 키("LEAV"). 뒤 키는 직원 id. */
    int EMPLOYEE_LOCK_CLASS = 0x4C454156;

    /**
     * 직원 한 명의 휴가 신청·강제 등록·승인을 한 번에 하나씩 하게 하는 PostgreSQL advisory lock.
     * 트랜잭션이 끝날 때(커밋·롤백) 풀리고, 다른 트랜잭션이 같은 직원을 잡고 있으면 끝날 때까지 기다린다.
     * 두 정수 키 형태라 한 정수 키 잠금(부서 구조·사용자 생성)과 겹치지 않는다.
     */
    @Query(value = "SELECT count(*) FROM (SELECT pg_advisory_xact_lock(:lockClass, :employeeKey)) AS locked",
            nativeQuery = true)
    long lockEmployee(@Param("lockClass") int lockClass, @Param("employeeKey") int employeeKey);

    /**
     * 신청의 지금 상태를 DB 에서 읽는다(이미 불러온 엔티티의 예전 값이 아니라). 직원 잠금({@link #lockEmployee})을
     * 기다리는 동안 다른 결재자가 먼저 처리했는지 확인할 때 쓴다.
     */
    @Query("select r.status from LeaveRequest r where r.id = :id")
    Optional<LeaveRequestStatus> findCurrentStatus(@Param("id") Long id);

    /** 내 휴가: 신청한 때 최신순 */
    Page<LeaveRequest> findByEmployeeIdOrderByCreatedAtDescIdDesc(Long employeeId, Pageable pageable);

    /** 내 휴가에서 지난 휴가 빼고 보기: 끝나는 날이 date(오늘) 이후인 것만, 신청한 때 최신순 */
    Page<LeaveRequest> findByEmployeeIdAndEndDateGreaterThanEqualOrderByCreatedAtDescIdDesc(
            Long employeeId, java.time.LocalDate date, Pageable pageable);

    List<LeaveRequest> findByEmployeeIdAndStatusOrderByStartDateDesc(
            Long employeeId, LeaveRequestStatus status);

    /** 묶음 신청의 모든 건(상태 무관), 시작일순. 묶음 메일 대화의 제목·Message-ID 를 다시 만들 때 쓴다. */
    List<LeaveRequest> findByBatchRootIdOrderByStartDateAsc(Long batchRootId);

    /**
     * 기간이 겹치는 본인의 대기/승인/취소 요청 중 신청 목록 (겹침·부분 휴가 같은 날 합계 검사용).
     * 취소 요청 중인 휴가는 취소가 반려되면 승인 상태로 돌아가므로 아직 날짜를 차지한 것으로 본다.
     */
    @Query("""
            select r from LeaveRequest r
            where r.employee.id = :employeeId
              and r.status in (com.company.leave.leave.domain.LeaveRequestStatus.PENDING,
                               com.company.leave.leave.domain.LeaveRequestStatus.APPROVED,
                               com.company.leave.leave.domain.LeaveRequestStatus.CANCEL_REQUESTED)
              and r.startDate <= :end and r.endDate >= :start
            """)
    List<LeaveRequest> findActiveOverlapping(@Param("employeeId") Long employeeId,
                                             @Param("start") LocalDate start,
                                             @Param("end") LocalDate end);

    /**
     * 이 직원의 [from, to] 와 겹치는 승인·취소 요청 중 휴가 중 연차를 차감하는 것(종류가 DEDUCT 이거나, 신청 때 실제로 차감한
     * 일수가 있는 것). 휴직 근로일을 셀 때 이 휴가 날을 뺀다(2026-11-19 점검 L: 늦게 확정된 휴직과 이미 쓴 연차가 같은 날을
     * 두 번 세지 않게). 날짜·상태·종류만 보고 암호문 칸은 쓰지 않는다.
     */
    @Query("""
            select r from LeaveRequest r
            where r.employee.id = :employeeId
              and r.status in (com.company.leave.leave.domain.LeaveRequestStatus.APPROVED,
                               com.company.leave.leave.domain.LeaveRequestStatus.CANCEL_REQUESTED)
              and (r.leaveType.annualDeductionMode = com.company.leave.leave.domain.AnnualDeductionMode.DEDUCT
                   or r.deductedDays > 0)
              and r.startDate <= :to and r.endDate >= :from
            """)
    List<LeaveRequest> findTakenDeductingBetween(@Param("employeeId") Long employeeId,
                                                 @Param("from") LocalDate from,
                                                 @Param("to") LocalDate to);

    /**
     * 본인의 year 연차 기간에서 뺄 결재 대기 신청(차감액 > 0)이 있는지 (병가 등 신청 조건).
     * 앞 기간 휴가가 기산일을 걸쳐 이 기간에서 빼는 몫도 포함한다.
     */
    @Query("""
            select count(r) > 0 from LeaveRequest r
            where r.employee.id = :employeeId
              and r.status in (com.company.leave.leave.domain.LeaveRequestStatus.PENDING)
              and ((r.appliedYear = :year and r.deductedDays - r.nextPeriodDeductedDays > 0)
                or (r.appliedYear = :year - 1 and r.nextPeriodDeductedDays > 0))
            """)
    boolean existsPendingDeducting(@Param("employeeId") Long employeeId, @Param("year") int year);

    /**
     * 본인의 year 연차 기간에서 뺄 결재 대기 신청의 "차감 예정액" 합계(비차감 유형은 0이라 자연히 제외).
     * 그 기간에 시작한 휴가의 몫(차감 − 다음 기간 몫) + 앞 기간 휴가가 기산일을 걸쳐 이 기간에서 빼는 몫.
     */
    @Query("""
            select coalesce(sum(case when r.appliedYear = :year
                                     then r.deductedDays - r.nextPeriodDeductedDays
                                     else r.nextPeriodDeductedDays end), 0)
            from LeaveRequest r
            where r.employee.id = :employeeId
              and r.status in (com.company.leave.leave.domain.LeaveRequestStatus.PENDING)
              and (r.appliedYear = :year or r.appliedYear = :year - 1)
            """)
    BigDecimal sumPendingDeductedDays(@Param("employeeId") Long employeeId, @Param("year") int year);

    /** 그 기간(applied_year)에서 병가 등 승인으로 소멸시킨 연차 합계. 그 휴가가 취소되면 0으로 돌아가 빠진다. */
    @Query("""
            select coalesce(sum(r.forfeitedDays), 0)
            from LeaveRequest r
            where r.employee.id = :employeeId and r.appliedYear = :year
            """)
    BigDecimal sumForfeitedDays(@Param("employeeId") Long employeeId, @Param("year") int year);

    /** 경조사·공가 규정 사용 횟수: 그 직원이 [from, to] 에 시작한, 주어진 상태의 그 규정 신청 수(연간 사용 횟수 검사용). */
    @Query("""
            select count(r) from LeaveRequest r
            where r.employee.id = :employeeId
              and r.specialRuleId = :ruleId
              and r.status in :statuses
              and r.startDate between :from and :to
            """)
    long countSpecialRuleUses(@Param("employeeId") Long employeeId, @Param("ruleId") Long ruleId,
                              @Param("statuses") Collection<LeaveRequestStatus> statuses,
                              @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 결재 대상: 주어진 사용자들의 신규 신청(PENDING) + 취소 요청(CANCEL_REQUESTED) */
    @Query("""
            select r from LeaveRequest r
            where r.employee.id in :employeeIds
              and r.status in :statuses
            order by r.createdAt asc
            """)
    List<LeaveRequest> findForApproval(@Param("employeeIds") Collection<Long> employeeIds,
                                       @Param("statuses") Collection<LeaveRequestStatus> statuses);

    /** 상태가 이 중 하나인 신청 전부(기동 때 본인 결재 정리 등, 건수가 적다) */
    List<LeaveRequest> findByStatusIn(Collection<LeaveRequestStatus> statuses);

    long countByStatus(LeaveRequestStatus status);

    long countByStatusIn(Collection<LeaveRequestStatus> statuses);

    /** 이 직원들의 신청 중 상태가 이 중 하나인 수(리포트 › 회사 현황을 팀장 범위로 볼 때). */
    long countByStatusInAndEmployeeIdIn(Collection<LeaveRequestStatus> statuses, Collection<Long> employeeIds);

    /** 이 휴가 종류로 주어진 상태이면서 date 이후에 끝나는 신청 수(차감 방식 변경 검사용). */
    long countByLeaveTypeIdAndStatusInAndEndDateGreaterThanEqual(Long leaveTypeId,
                                                                 Collection<LeaveRequestStatus> statuses,
                                                                 LocalDate date);

    /**
     * 주어진 상태이면서 date 당일이나 그 뒤에 끝나는 신청 수(모든 직원): 아직 시작하지 않은 휴가와 진행 중인 휴가.
     * 연차 기간 기준(부여 기준·회계연도 시작일)을 바꾸기 전에 "다시 계산하지 않는 휴가" 건수를 알려 줄 때 쓴다
     * (Fable 점검 2026-11-12 L10, 진행 중 포함은 2026-11-12 재점검 N5).
     */
    long countByStatusInAndEndDateGreaterThanEqual(Collection<LeaveRequestStatus> statuses, LocalDate date);

    /**
     * 한 직원의 신청 중 주어진 상태이면서 date 당일이나 그 뒤에 끝나는 수(입사일을 바꾸기 전 안내,
     * Fable 점검 2026-11-12 L10, 2026-11-12 재점검 N5).
     */
    long countByEmployeeIdAndStatusInAndEndDateGreaterThanEqual(Long employeeId,
                                                                Collection<LeaveRequestStatus> statuses,
                                                                LocalDate date);

    /** 특정 기간 내 승인된 휴가 (캘린더용) */
    @Query("""
            select r from LeaveRequest r
            where r.status = com.company.leave.leave.domain.LeaveRequestStatus.APPROVED
              and r.startDate <= :end and r.endDate >= :start
            """)
    List<LeaveRequest> findApprovedBetween(@Param("start") LocalDate start,
                                           @Param("end") LocalDate end);

    /** 주어진 상태이면서 기간이 [start, end] 와 겹치는 신청 (공휴일 추가 시 재계산 대상 조회). */
    @Query("""
            select r from LeaveRequest r
            where r.status in :statuses
              and r.startDate <= :end and r.endDate >= :start
            """)
    List<LeaveRequest> findByStatusInOverlapping(@Param("statuses") Collection<LeaveRequestStatus> statuses,
                                                 @Param("start") LocalDate start,
                                                 @Param("end") LocalDate end);
}
