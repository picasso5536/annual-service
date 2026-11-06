package com.company.leave.employee.domain;

import com.company.leave.department.domain.Department;
import jakarta.persistence.Column;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 권한 한 줄: 직원 | 부서 | 권한(V20, 표 이름 role_assignments 는 V36, docs/decisions/2026-10-23-department-role-mapping.md).
 * <ul>
 *   <li>{@link Role#TEAM_LEAD}: 그 부서의 팀장. 부서마다 한 줄만(DB 제약). 한 사람이 여러 부서의 팀장일 수 있다</li>
 *   <li>{@link Role#HR_ADMIN}·{@link Role#SYSTEM_ADMIN}: 회사 전체 권한. 부서는 최상위 부서로 고정</li>
 * </ul>
 * 줄이 없으면 사원이다({@link Role#EMPLOYEE} 줄은 만들지 않는다). 직원 쪽({@link Employee#getRoleAssignments})이 저장을 맡고,
 * 부서 쪽은 읽기만 한다({@link Department#getLead}). 둘 다 바꾸는 것은 {@link Employee}·{@link Department} 의 메서드로만 한다.
 */
@Entity
@Table(name = "role_assignments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RoleAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "department_id", nullable = false)
    private Department department;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Role role;

    RoleAssignment(Employee employee, Department department, Role role) {
        this.employee = employee;
        this.department = department;
        this.role = role;
    }

    public boolean isTeamLead() {
        return role == Role.TEAM_LEAD;
    }
}
