package com.company.leave.employee;

import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 팀장이 맡은 사람의 범위. 휴가 결재(승인·반려·취소 결재), 잔액·상세 조회, 결재함, 팀원 현황, 사용자 조회, 리포트가
 * 모두 이 판단 하나를 쓴다(2026-10-28 보안 점검 M2).
 * <ul>
 *   <li>부서: 맡은 부서마다 그 하위 부서까지({@link #departmentIds}). 소속은 동시 소속(팀장 줄)까지 본다
 *       ({@link Employee#belongsToAny}, {@code EmployeeRepository.findIdsByDepartmentIdIn})</li>
 *   <li>빼는 사람: 이 팀장보다 위에 있는 사람({@link #superiorIds}). 맡은 부서의 상위 부서 가운데 범위 밖 부서의 팀장이다.
 *       팀장은 맡은 모든 부서에 소속되므로, 연구소장이 연구소와 손자 팀(연구소 › 플랫폼실 › 개발1파트)을 함께 맡으면
 *       손자 팀 소속으로 플랫폼실 팀장의 범위에 들어가, 플랫폼실 팀장이 연구소장의 휴가를 결재하고 잔액을 봤다</li>
 *   <li>범위 안 부서의 팀장은 빼지 않는다: 연구소장 범위에서 플랫폼실 팀장(연구소 하위)은 그대로 담당이다</li>
 * </ul>
 * 상위 부서는 {@link Department#selfAndAncestors()} 로 올라간다(고리가 있어도 멈춘다).
 *
 * @param leadId        팀장 직원 ID
 * @param departmentIds 맡은 부서와 그 하위 부서
 * @param superiorIds   이 팀장보다 위에 있어 범위에서 빼는 직원(본인은 넣지 않는다)
 */
public record LeadScope(Long leadId, Set<Long> departmentIds, Set<Long> superiorIds) {

    /** 맡은 부서가 없는 사람(팀장 줄이 없는 사람). */
    public static LeadScope none(Long leadId) {
        return new LeadScope(leadId, Set.of(), Set.of());
    }

    /**
     * @param led        이 사람이 맡은 부서({@code DepartmentRepository.findByLeadId} 등)
     * @param subtreeIds 부서 ID → 그 부서와 하위 부서 ID({@code DepartmentRepository.findSubtreeIds})
     */
    public static LeadScope of(Long leadId, Collection<Department> led,
                               Function<Long, ? extends Collection<Long>> subtreeIds) {
        Set<Long> departments = new HashSet<>();
        for (Department d : led) {
            departments.addAll(subtreeIds.apply(d.getId()));
        }
        Set<Long> superiors = new HashSet<>();
        for (Department d : led) {
            List<Department> chain = d.selfAndAncestors();
            for (Department ancestor : chain.subList(1, chain.size())) {
                if (departments.contains(ancestor.getId())) {
                    continue; // 범위 안의 상위 부서(다른 맡은 부서의 하위): 그 팀장은 이 팀장 아래다
                }
                Employee lead = ancestor.getLead();
                if (lead != null && !lead.getId().equals(leadId)) {
                    superiors.add(lead.getId());
                }
            }
        }
        return new LeadScope(leadId, Set.copyOf(departments), Set.copyOf(superiors));
    }

    public boolean isEmpty() {
        return departmentIds.isEmpty();
    }

    /** 대상이 이 팀장이 맡은 사람인지: 범위 안 부서에 소속(동시 소속 포함)되고, 이 팀장보다 위에 있지 않다. */
    public boolean covers(Employee target) {
        return target != null && !superiorIds.contains(target.getId()) && target.belongsToAny(departmentIds);
    }

    /** 범위 안 부서 소속 직원 ID 에서 이 팀장보다 위에 있는 사람을 뺀다. */
    public Set<Long> filter(Collection<Long> memberIds) {
        return memberIds.stream().filter(id -> !superiorIds.contains(id)).collect(Collectors.toSet());
    }
}
