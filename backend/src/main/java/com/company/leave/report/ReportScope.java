package com.company.leave.report;

import com.company.leave.employee.domain.Employee;
import java.util.Collection;
import java.util.Set;

/**
 * 리포트(연차현황표 엑셀, 회사 현황)에서 볼 수 있는 사람의 범위(2026-10-23 사용자 요청: 팀장도 맡은 팀 범위로).
 * 인사관리자·시스템 관리자는 전체({@link #ALL}), 팀장은 맡은 부서와 그 하위 부서에 소속된 사람만.
 * 소속은 동시 소속(팀장 줄)까지 본다({@code EmployeeRepository.findIdsByDepartmentIdIn}, {@link Employee#belongsToAny}).
 *
 * @param departmentIds 맡은 부서(하위 포함). 전체면 null
 * @param employeeIds   그 부서들에 소속된 직원(퇴사자 포함). 전체면 null
 */
public record ReportScope(Set<Long> departmentIds, Set<Long> employeeIds) {

    /** 제한 없음(인사관리자·시스템 관리자). */
    public static final ReportScope ALL = new ReportScope(null, null);

    public boolean all() {
        return departmentIds == null;
    }

    public boolean includes(Employee e) {
        return all() || employeeIds.contains(e.getId());
    }

    /** 고른 부서·사용자가 모두 범위 안인지(전체면 늘 true). */
    public boolean covers(Collection<Long> departments, Collection<Long> employees) {
        return all() || (departmentIds.containsAll(departments) && employeeIds.containsAll(employees));
    }
}
