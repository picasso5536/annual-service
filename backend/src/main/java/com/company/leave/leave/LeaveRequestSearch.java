package com.company.leave.leave;

import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.domain.RoleAssignment;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

/**
 * 결재함 "휴가 목록" 검색 조건.
 * <ul>
 *   <li>상태: 고른 상태만(비면 전체)</li>
 *   <li>기간: 휴가 기간이 [from, to] 와 겹치는 것</li>
 *   <li>범위: 팀장은 맡은 부서(하위 포함) 소속 직원만(그 팀장보다 위에 있는 사람은 뺀다), 인사관리자·시스템 관리자는 전체</li>
 *   <li>부서: 부서 트리에서 체크한 부서 소속만(체크한 그대로, 하위 부서를 펼치지 않음). 비면 조건 없음</li>
 *   <li>범위·부서·검색어의 부서 조건에서 "소속"은 동시 소속까지 본다: 주 소속 부서이거나 그 부서의 팀장 줄이 있는 사람
 *       ({@link #memberOf}, 결재 범위의 {@code LeadScope.covers}·{@code EmployeeRepository.findIdsByDepartmentIdIn} 과
 *       같은 기준). 예전에는 주 소속 부서만 봐서, 2-1팀과 5팀(주 소속)을 맡은 팀장의 휴가가 2팀장의 결재 대기에는 보이는데
 *       휴가 목록에는 안 보였다(Fable 점검 2026-11-12 L7)</li>
 *   <li>검색어: 단어마다 신청자 이름, 부서(상위 부서로 찾으면 하위 포함), 휴가 종류, 경조사·공가 규정, 결재자, 상태(한글) 중
 *       하나라도 맞으면 되고, 단어끼리는 모두 맞아야 한다. 이름은 암호문이라(V33·V34) 자바에서 이름이 맞는 직원을 골라
 *       그 직원 ID 로 찾는다. 사유는 암호문이라 찾지 않는다(2026-10-30 결정)</li>
 * </ul>
 */
final class LeaveRequestSearch {

    static final Map<LeaveRequestStatus, String> STATUS_LABELS = Map.of(
            LeaveRequestStatus.PENDING, "결재 대기",
            LeaveRequestStatus.APPROVED, "승인",
            LeaveRequestStatus.REJECTED, "반려",
            LeaveRequestStatus.CANCEL_REQUESTED, "취소 요청",
            LeaveRequestStatus.CANCELLED, "취소");

    /**
     * 휴가 목록의 순서: 마지막으로 바뀐 때(updated_at) 최신순, 같으면 id 큰 순.
     * updated_at 은 신청 때 정해지고 승인·반려·취소·취소 요청·취소 반려처럼 상태가 바뀔 때마다 다시 정해지므로, 가장 최근에
     * 신청되거나 처리된 휴가가 맨 위에 온다(공휴일 지정으로 일수만 다시 계산된 휴가도 그때 바뀐 것으로 친다).
     * 예전에는 신청한 때(created_at) 최신순이라, 오래전에 신청한 휴가를 방금 승인해도 목록 뒤쪽에 남았다(UI 테스트 S09-15).
     */
    static final Sort LATEST_ACTIVITY_FIRST = Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"));

    private LeaveRequestSearch() {
    }

    /**
     * @param departmentScope 팀장이 볼 수 있는 부서 id(인사관리자·시스템 관리자는 null = 전체)
     * @param excludedEmployeeIds 범위 부서에 있어도 뺄 직원: 그 팀장보다 위에 있는 사람(LeadScope, 점검 2026-10-28 M2)
     * @param departmentIds   화면 부서 트리에서 체크한 부서 id(비면 조건 없음)
     * @param departments     검색어의 부서 조건용 전체 부서(검색어가 없으면 빈 목록이어도 된다)
     * @param employees       검색어의 이름 조건용 전체 직원 이름(검색어가 없으면 빈 목록이어도 된다)
     */
    static Specification<LeaveRequest> of(String keyword, Collection<LeaveRequestStatus> statuses, LocalDate from,
                                          LocalDate to, Collection<Long> departmentScope,
                                          Collection<Long> excludedEmployeeIds,
                                          Collection<Long> departmentIds, List<DepartmentNode> departments,
                                          List<EmployeeText> employees) {
        List<String> tokens = SearchKeywords.tokens(keyword);
        return (root, query, cb) -> {
            Join<LeaveRequest, Employee> employee = root.join("employee", JoinType.INNER);
            List<Predicate> all = new ArrayList<>();
            if (statuses != null && !statuses.isEmpty()) {
                all.add(root.get("status").in(statuses));
            }
            if (from != null) {
                all.add(cb.greaterThanOrEqualTo(root.get("endDate"), from));
            }
            if (to != null) {
                all.add(cb.lessThanOrEqualTo(root.get("startDate"), to));
            }
            if (departmentScope != null) {
                all.add(memberOf(query, cb, employee, departmentScope));
            }
            if (excludedEmployeeIds != null && !excludedEmployeeIds.isEmpty()) {
                all.add(cb.not(employee.get("id").in(excludedEmployeeIds)));
            }
            if (departmentIds != null && !departmentIds.isEmpty()) {
                all.add(memberOf(query, cb, employee, departmentIds));
            }
            if (!tokens.isEmpty()) {
                Join<LeaveRequest, LeaveType> type = root.join("leaveType", JoinType.INNER);
                Join<LeaveRequest, Employee> approver = root.join("approver", JoinType.LEFT);
                for (String token : tokens) {
                    all.add(cb.or(anyColumn(query, cb, root, employee, type, approver, departments, employees, token)
                            .toArray(Predicate[]::new)));
                }
            }
            return cb.and(all.toArray(Predicate[]::new));
        };
    }

    private static List<Predicate> anyColumn(CriteriaQuery<?> query, CriteriaBuilder cb, Root<LeaveRequest> root,
                                             Join<LeaveRequest, Employee> employee, Join<LeaveRequest, LeaveType> type,
                                             Join<LeaveRequest, Employee> approver, List<DepartmentNode> departments,
                                             List<EmployeeText> employees, String token) {
        String like = SearchKeywords.likePattern(token);
        List<Predicate> or = new ArrayList<>();
        or.add(cb.like(cb.lower(type.get("name")), like, '\\'));
        or.add(cb.like(cb.lower(root.get("specialRuleName")), like, '\\'));
        Set<Long> named = employees.stream().filter(e -> e.nameContains(token)).map(EmployeeText::id)
                .collect(Collectors.toSet());
        if (!named.isEmpty()) {
            or.add(employee.get("id").in(named));
            or.add(approver.get("id").in(named));
        }
        Set<Long> deptIds = SearchKeywords.departmentSubtrees(departments, token);
        if (!deptIds.isEmpty()) {
            or.add(memberOf(query, cb, employee, deptIds));
        }
        Set<LeaveRequestStatus> statuses = SearchKeywords.codesMatching(STATUS_LABELS, token);
        if (!statuses.isEmpty()) {
            or.add(root.get("status").in(statuses));
        }
        return or;
    }

    /**
     * 이 부서들 소속: 주 소속 부서가 맞거나 그 부서의 팀장 줄(동시 소속, V20)이 있다.
     * 직원 검색의 {@code EmployeeRepositoryImpl.memberOf} 와 같은 조건이다.
     */
    private static Predicate memberOf(CriteriaQuery<?> query, CriteriaBuilder cb, Join<LeaveRequest, Employee> employee,
                                      Collection<Long> deptIds) {
        Subquery<Long> lead = query.subquery(Long.class);
        Root<RoleAssignment> role = lead.from(RoleAssignment.class);
        lead.select(role.get("id")).where(
                cb.equal(role.get("employee").get("id"), employee.get("id")),
                cb.equal(role.get("role"), Role.TEAM_LEAD),
                role.get("department").get("id").in(deptIds));
        return cb.or(employee.get("department").get("id").in(deptIds), cb.exists(lead));
    }
}
