package com.company.leave.award.repository;

import com.company.leave.award.domain.AwardStatus;
import com.company.leave.award.domain.LeaveAward;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LeaveAwardRepository extends JpaRepository<LeaveAward, Long> {

    /** 내 포상: 최근 것부터 */
    List<LeaveAward> findByEmployeeIdOrderByCreatedAtDescIdDesc(Long employeeId);

    /** 인사관리자 목록: 상태로 거르고 최근 것부터 */
    List<LeaveAward> findByStatusInOrderByCreatedAtDescIdDesc(Collection<AwardStatus> statuses);

    /**
     * 기록의 지금 상태를 DB 에서 읽는다(이미 불러온 엔티티의 예전 값이 아니라). 직원 잠금을 기다리는 동안 다른 인사관리자가
     * 먼저 처리했는지 확인할 때 쓴다.
     */
    @Query("select a.status from LeaveAward a where a.id = :id")
    Optional<AwardStatus> findCurrentStatus(@Param("id") Long id);
}
