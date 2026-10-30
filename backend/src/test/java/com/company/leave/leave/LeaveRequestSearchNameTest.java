package com.company.leave.leave;

import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.leave.domain.LeaveRequest;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 결재함 휴가 목록 검색어의 신청자·결재자 이름과 사유. 이름과 사유는 암호문이라(V33·V34) DB 에서 글자로 찾을 수 없다.
 * 이름은 자바에서 맞는 직원을 골라 그 직원 ID 로 신청자·결재자를 찾고, 사유는 찾지 않는다(2026-10-30 결정).
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md 추가 결정 2.
 */
@DisplayName("휴가 목록 검색어의 이름")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestSearchNameTest {

    private static final List<EmployeeText> EMPLOYEES = List.of(
            new EmployeeText(7L, "홍길동", "hong@company.com", null),
            new EmployeeText(8L, "김철수", "kim@company.com", null));

    private CriteriaBuilder cb;
    private Root<LeaveRequest> root;
    private Path<Object> employeeId;
    private Path<Object> approverId;

    /** 신청자·결재자의 ID 칸만 따로 잡아 두고 나머지는 가짜 값으로 둔다 */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cb = mock(CriteriaBuilder.class, RETURNS_MOCKS);
        root = mock(Root.class, RETURNS_MOCKS);
        Join<LeaveRequest, Employee> employee = mock(Join.class, RETURNS_MOCKS);
        Join<LeaveRequest, Employee> approver = mock(Join.class, RETURNS_MOCKS);
        employeeId = mock(Path.class, RETURNS_MOCKS);
        approverId = mock(Path.class, RETURNS_MOCKS);
        doReturn(employee).when(root).join("employee", JoinType.INNER);
        doReturn(approver).when(root).join("approver", JoinType.LEFT);
        doReturn(employeeId).when(employee).get("id");
        doReturn(approverId).when(approver).get("id");
    }

    private void search(String keyword) {
        LeaveRequestSearch.of(keyword, null, null, null, null, Set.of(), null, List.of(), EMPLOYEES)
                .toPredicate(root, mock(CriteriaQuery.class), cb);
    }

    // 이름 일부로 찾던 것을 그대로 쓰게 한다: 그 사람이 신청했거나 결재한 휴가
    @Test
    void 이름_일부로_찾으면_그_직원이_신청하거나_결재한_휴가를_찾는다() {
        // when: "철수" 로 검색
        search("철수");

        // then: 김철수(8)의 ID 로 신청자·결재자 둘 다 본다
        verify(employeeId).in(Set.of(8L));
        verify(approverId).in(Set.of(8L));
    }

    // 사유는 병가 사유 같은 민감정보라 암호화했다. 암호문에 LIKE 는 늘 빈 결과라 조건에서 뺐다
    @Test
    void 사유는_검색어로_찾지_않는다() {
        // when: 사유에 있을 법한 단어로 검색
        search("병원");

        // then: 사유 칸은 꺼내지 않고, 맞는 직원도 없어 ID 조건도 없다
        verify(root, never()).get("reason");
        verify(employeeId, never()).in(org.mockito.ArgumentMatchers.<java.util.Collection<?>>any());
    }
}
