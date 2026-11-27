package com.company.leave.employee.repository;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface EmployeeRepository extends JpaRepository<Employee, Long>, EmployeeRepositoryCustom {

    // 주의: Employee 에는 편의 getter getDepartmentId() 가 있어 파생 쿼리(findByDepartmentId)가
    // department.id 로 분해되지 않고 충돌한다. 따라서 명시적 JPQL 로 작성한다.
    @Query("select e from Employee e where e.department.id = :departmentId")
    List<Employee> findByDepartmentId(@Param("departmentId") Long departmentId);

    /** 부서 소속 계정 수(관리 전용 계정 포함). 부서 삭제 가능 여부 판단용. */
    @Query("select count(e) from Employee e where e.department.id = :departmentId")
    long countByDepartmentId(@Param("departmentId") Long departmentId);

    /** 상태별 전체(관리 전용 계정 포함). 연차 부여용: 관리 전용 계정도 휴가를 쓸 수 있다. */
    List<Employee> findByStatus(EmployeeStatus status);

    /** 해당 상태의 직원 수(관리 전용 계정 제외). 라이선스 인원. */
    long countByStatusAndSystemAccountFalse(EmployeeStatus status);

    /** 해당 상태의 직원 수(관리 전용 계정 포함). 대시보드 인원. */
    long countByStatus(EmployeeStatus status);

    @Query("select count(e) from Employee e")
    long countAll();

    /** 부서별 재직 인원 수(퇴사자·관리 전용 계정 제외): [departmentId, count] */
    @Query("select e.department.id, count(e) from Employee e "
            + "where e.department.id is not null and e.status = com.company.leave.employee.domain.EmployeeStatus.ACTIVE "
            + "and e.systemAccount = false group by e.department.id")
    List<Object[]> countGroupByDepartment();

    /**
     * 한 부서(하위 부서 제외)에 소속된 재직 직원 ID(퇴사자·관리 전용 계정 제외). 소속은 {@link #findIdsByDepartmentIdIn} 과 같다:
     * 대표 소속 부서가 이 부서이거나 이 부서의 팀장(동시 소속, V20). 팀 최소 보류 인원 계산용.
     */
    @Query("select e.id from Employee e where e.status = com.company.leave.employee.domain.EmployeeStatus.ACTIVE "
            + "and e.systemAccount = false and (e.department.id = :departmentId or exists (select r.id from RoleAssignment r "
            + "where r.employee = e and r.role = com.company.leave.employee.domain.Role.TEAM_LEAD "
            + "and r.department.id = :departmentId))")
    List<Long> findActiveStaffIds(@Param("departmentId") Long departmentId);

    @Query("select e.id from Employee e")
    List<Long> findAllIds();

    /** 이 부서들 소속 직원 ID: 소속 부서가 맞거나, 그 부서의 팀장(동시 소속, V20). */
    @Query("select e.id from Employee e where e.department.id in :deptIds or exists (select r.id from RoleAssignment r "
            + "where r.employee = e and r.role = com.company.leave.employee.domain.Role.TEAM_LEAD "
            + "and r.department.id in :deptIds)")
    List<Long> findIdsByDepartmentIdIn(@Param("deptIds") java.util.Collection<Long> deptIds);

    /** 주어진 역할 중 하나라도 가진(권한 줄이 있는), 해당 상태의 직원 ID (예: 결재 알림을 받을 재직 관리자). */
    @Query("select distinct r.employee.id from RoleAssignment r where r.role in :roles and r.employee.status = :status")
    List<Long> findIdsByAnyRoleAndStatus(@Param("roles") java.util.Collection<Role> roles,
                                         @Param("status") EmployeeStatus status);

    /** 이 역할의 권한 줄이 있는 직원 ID(재직 상태와 상관없이). 메일에서 시스템 관리자를 빼는 데 쓴다(2026-11-19). */
    @Query("select distinct r.employee.id from RoleAssignment r where r.role = :role")
    List<Long> findIdsByRole(@Param("role") Role role);

    /**
     * 사용자 생성·퇴사 복원 직렬화용 트랜잭션 advisory lock (라이선스 인원 TOCTOU 방지).
     * 사용자 수정·내 정보 수정에서 전화번호를 바꿀 때도 잡는다(전화번호 중복 검사 직렬화).
     * 커밋/롤백 시 자동 해제된다. (PostgreSQL 전용)
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(90001)) t", nativeQuery = true)
    Integer lockForUserCreation();

    /**
     * 본인 비밀번호 변경 저장: 비밀번호 해시가 아직 oldHash 일 때만 newHash 로 바꾸고 변경 요구를 푼다. 바꾼 줄 수(0 또는 1).
     * 비밀번호 비교·해시 계산(BCrypt)을 트랜잭션 밖에서 하고 저장만 짧게 하려고 쓴다(2026-11-10 점검 M2). 그 사이 다른 곳에서
     * 비밀번호가 바뀌었으면 0 이다. 해시 칸은 암호화 칸이 아니라 조건에 써도 된다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE Employee e SET e.passwordHash = :newHash, e.passwordChangeRequired = false"
            + " WHERE e.id = :id AND e.passwordHash = :oldHash")
    int changeOwnPassword(@Param("id") Long id, @Param("oldHash") String oldHash, @Param("newHash") String newHash);
}
