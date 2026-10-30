package com.company.leave.department.repository;

import com.company.leave.department.domain.Department;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DepartmentRepository extends JpaRepository<Department, Long> {

    /** 부서 구조(상위 부서) 변경을 한 번에 하나씩 하게 하는 PostgreSQL advisory lock 키("DEPT"). */
    long TREE_LOCK_KEY = 0x44455054L;

    /**
     * 부서 구조 잠금. 트랜잭션이 끝날 때(커밋·롤백) 풀린다. 다른 트랜잭션이 잡고 있으면 끝날 때까지 기다린다.
     * 부서 이동·생성·삭제 트랜잭션의 맨 앞에서 부른다. READ COMMITTED 라 기다린 뒤의 조회는 앞 트랜잭션이 커밋한 결과를 본다.
     */
    @Query(value = "SELECT count(*) FROM (SELECT pg_advisory_xact_lock(:key)) AS locked", nativeQuery = true)
    long lockTree(@Param("key") long key);

    /**
     * 주어진 부서와 그 모든 하위 부서의 id를 재귀 CTE로 조회한다.
     * 부서 이동 시 순환참조(자기 자신 또는 하위로의 이동) 검증에 사용.
     * UNION(중복 제거)이라 혹시 부서가 서로를 상위로 가리키는 고리가 있어도 한 바퀴 돌고 끝난다.
     */
    @Query(value = """
            WITH RECURSIVE subtree AS (
                SELECT id FROM departments WHERE id = :rootId
                UNION
                SELECT d.id FROM departments d
                JOIN subtree s ON d.parent_id = s.id
            )
            SELECT id FROM subtree
            """, nativeQuery = true)
    List<Long> findSubtreeIds(@Param("rootId") Long rootId);

    /**
     * 부서 행을 잠그고(SELECT ... FOR UPDATE) 지금 값으로 읽는다. 트랜잭션이 끝날 때 풀린다. id 순으로 잠가 두 저장이 서로
     * 기다리다 멈추지 않게 한다. 팀 자동 승인 저장이 팀장 교체(자동 승인을 끔)와 겹칠 때 쓴다(2026-10-28 보안 점검 L4).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Department d where d.id in :ids order by d.id")
    List<Department> lockAllById(@Param("ids") Collection<Long> ids);

    /**
     * 신청·취소 자동 승인 중 하나라도 DB 에서 지금 켜져 있는지. 엔티티가 아니라 값만 읽어 영속성 컨텍스트(1차 캐시)의 예전 값을
     * 거치지 않는다. 팀장 교체가 부서 행을 잠근 뒤에 부른다(2026-10-28 보안 점검 L4).
     */
    @Query("select (count(d) > 0) from Department d where d.id = :id "
            + "and (d.autoApproveRequests = true or d.autoApproveCancellations = true)")
    boolean isAutoApprovalOn(@Param("id") Long id);

    /**
     * 자동 승인 두 칸을 DB 에서 바로 끈다. 메모리의 부서가 이미 꺼짐으로 읽혀 있으면 엔티티 저장은 바뀐 칸이 없다고 보고 쓰지 않으므로,
     * 팀장 교체가 그사이 커밋된 "켜짐"을 끌 때 쓴다(2026-10-28 보안 점검 L4).
     */
    @Modifying
    @Query("update Department d set d.autoApproveRequests = false, d.autoApproveCancellations = false where d.id = :id")
    int turnOffAutoApproval(@Param("id") Long id);

    List<Department> findByParentIsNullOrderBySortOrderAscNameAsc();

    List<Department> findAllByOrderBySortOrderAscNameAsc();

    // 주의: Department 에 편의 getter getParentId()/getLeadId() 가 있어 파생 쿼리가
    // parent.id 로 분해되지 않고 충돌한다. 따라서 명시적 JPQL 로 작성한다.
    @Query("select (count(d) > 0) from Department d where d.parent.id = :parentId")
    boolean existsByParentId(@Param("parentId") Long parentId);

    List<Department> findByName(String name);

    /** 이 사람이 팀장을 맡은 부서(팀장 줄, V20). */
    @Query("select r.department from RoleAssignment r where r.employee.id = :leadId "
            + "and r.role = com.company.leave.employee.domain.Role.TEAM_LEAD")
    List<Department> findByLeadId(@Param("leadId") Long leadId);

    /** 이 부서에 걸린 권한 줄이 있는지(팀장, 최상위 부서면 인사관리자·시스템 관리자). 부서 삭제 가능 여부 판단용. */
    @Query("select (count(r) > 0) from RoleAssignment r where r.department.id = :departmentId")
    boolean hasRoleAssignments(@Param("departmentId") Long departmentId);
}
