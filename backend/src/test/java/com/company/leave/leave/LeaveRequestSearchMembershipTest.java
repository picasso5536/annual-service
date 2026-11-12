package com.company.leave.leave;

import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.domain.RoleAssignment;
import com.company.leave.leave.domain.LeaveRequest;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 결재함 휴가 목록의 팀장 범위·부서 필터가 "소속"을 동시 소속까지 보는지: 주 소속 부서이거나 그 부서의 팀장 줄이 있는 사람.
 * 결재 범위(LeadScope.covers)와 같은 기준이어야 결재 대기에 보이는 휴가가 휴가 목록에도 보인다.
 * 근거: Fable 점검 2026-11-12 L7. 실제 SQL 결과는 LeaveRequestSearchMembershipIntegrationTest(Docker 필요)가 본다.
 */
@DisplayName("휴가 목록 검색의 동시 소속 조건")
class LeaveRequestSearchMembershipTest {

    private CriteriaBuilder cb;
    private Root<LeaveRequest> root;
    private CriteriaQuery<?> query;
    private Subquery<Long> leadRow;
    private Path<Object> primaryDepartmentId;
    private Path<Object> leadRole;
    private Path<Object> leadDepartmentId;

    /** 신청자의 주 소속 부서 ID 칸과 팀장 줄 하위 쿼리의 권한·부서 칸만 따로 잡아 두고 나머지는 가짜 값으로 둔다 */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cb = mock(CriteriaBuilder.class, RETURNS_MOCKS);
        root = mock(Root.class, RETURNS_MOCKS);
        query = mock(CriteriaQuery.class);
        Join<LeaveRequest, Employee> employee = mock(Join.class, RETURNS_MOCKS);
        Path<Object> primaryDepartment = mock(Path.class, RETURNS_MOCKS);
        primaryDepartmentId = mock(Path.class, RETURNS_MOCKS);
        doReturn(employee).when(root).join("employee", JoinType.INNER);
        doReturn(primaryDepartment).when(employee).get("department");
        doReturn(primaryDepartmentId).when(primaryDepartment).get("id");

        leadRow = mock(Subquery.class, RETURNS_MOCKS);
        Root<RoleAssignment> role = mock(Root.class, RETURNS_MOCKS);
        Path<Object> leadDepartment = mock(Path.class, RETURNS_MOCKS);
        leadRole = mock(Path.class, RETURNS_MOCKS);
        leadDepartmentId = mock(Path.class, RETURNS_MOCKS);
        doReturn(leadRow).when(query).subquery(Long.class);
        doReturn(role).when(leadRow).from(RoleAssignment.class);
        doReturn(leadRole).when(role).get("role");
        doReturn(leadDepartment).when(role).get("department");
        doReturn(leadDepartmentId).when(leadDepartment).get("id");
    }

    // 예전에는 주 소속 부서 칸만 비교해서, 다른 팀이 주 소속인 하위 팀 팀장이 2팀장 휴가 목록에서 빠졌다
    @Test
    @DisplayName("팀장 범위는 주 소속 부서 또는 그 부서의 팀장 줄로 찾는다")
    void leadScopeMatchesPrimaryDepartmentOrTeamLeadRow() {
        // given: 2팀장이 볼 수 있는 부서 = 2팀(2)과 2-1팀(21)
        Set<Long> scope = Set.of(2L, 21L);

        // when: 범위만 주고 휴가 목록 조건을 만든다
        LeaveRequestSearch.of(null, null, null, null, scope, Set.of(), null, List.of(), List.of())
                .toPredicate(root, query, cb);

        // then: 주 소속 부서가 범위 안이거나, 범위 안 부서의 팀장 줄이 있으면 된다
        verify(primaryDepartmentId).in(scope);
        verify(cb).equal(leadRole, Role.TEAM_LEAD);
        verify(leadDepartmentId).in(scope);
        verify(cb).exists(leadRow);
    }

    // 부서 트리에서 체크한 부서도 결재 범위와 같은 소속 기준이어야 한다
    @Test
    @DisplayName("부서 필터도 그 부서의 팀장 줄이 있는 사람을 소속으로 본다")
    void departmentFilterMatchesTeamLeadRow() {
        // given: 인사관리자(범위 없음)가 2-1팀(21)만 체크
        List<Long> checked = List.of(21L);

        // when: 휴가 목록 조건을 만든다
        LeaveRequestSearch.of(null, null, null, null, null, Set.of(), checked, List.of(), List.of())
                .toPredicate(root, query, cb);

        // then: 주 소속 부서 또는 2-1팀 팀장 줄
        verify(primaryDepartmentId).in(checked);
        verify(cb).equal(leadRole, Role.TEAM_LEAD);
        verify(leadDepartmentId).in(checked);
        verify(cb).exists(leadRow);
    }
}
