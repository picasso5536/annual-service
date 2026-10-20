package com.company.leave.department.repository;

import com.company.leave.department.domain.Department;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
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

    List<Department> findByParentIsNullOrderBySortOrderAscNameAsc();

    List<Department> findAllByOrderBySortOrderAscNameAsc();

    // 주의: Department 에 편의 getter getParentId()/getLeadId() 가 있어 파생 쿼리가
    // parent.id / lead.id 로 분해되지 않고 충돌한다. 따라서 명시적 JPQL 로 작성한다.
    @Query("select (count(d) > 0) from Department d where d.parent.id = :parentId")
    boolean existsByParentId(@Param("parentId") Long parentId);

    List<Department> findByName(String name);

    @Query("select d from Department d where d.lead.id = :leadId")
    List<Department> findByLeadId(@Param("leadId") Long leadId);
}
