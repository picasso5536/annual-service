package com.company.leave.employee.dto;

import com.company.leave.employee.domain.EmployeeStatus;
import java.util.Set;

/**
 * 사용자 검색 조건.
 *
 * @param keyword               이름/이메일 부분일치
 * @param departmentIds         부서 필터: 부서 트리에서 체크한 부서 소속만(체크한 그대로, 하위 부서를 펼치지 않음).
 *                              null 이나 빈 집합이면 조건 없음
 * @param status                재직 상태 필터(DB 상태 그대로: 휴직 중인 사람도 ACTIVE 에 든다)
 * @param allowedDepartmentIds  조회 허용 부서 제한(권한 스코프). null=제한 없음(관리자),
 *                              빈 집합=조회 대상 없음
 * @param excludedEmployeeIds   권한 스코프에서 뺄 직원: 그 팀장보다 위에 있는 사람(LeadScope, 점검 2026-10-28 M2).
 *                              null 이나 빈 집합이면 조건 없음
 * @param onAbsenceIds          오늘 확정된 휴직 기간 안인 직원. 검색어 "휴직"·"재직"을 화면 상태대로 가르는 데만 쓴다
 *                              (docs/decisions/2026-11-17-leave-of-absence.md 결정 9). null 이나 빈 집합이면 아무도 휴직 중이 아님
 */
public record EmployeeSearchCondition(String keyword, Set<Long> departmentIds, EmployeeStatus status,
                                      Set<Long> allowedDepartmentIds, Set<Long> excludedEmployeeIds,
                                      Set<Long> onAbsenceIds) {

    public EmployeeSearchCondition(String keyword, Set<Long> departmentIds, EmployeeStatus status) {
        this(keyword, departmentIds, status, null, null, null);
    }

    public EmployeeSearchCondition(String keyword, Set<Long> departmentIds, EmployeeStatus status,
                                   Set<Long> allowedDepartmentIds, Set<Long> excludedEmployeeIds) {
        this(keyword, departmentIds, status, allowedDepartmentIds, excludedEmployeeIds, null);
    }

    public EmployeeSearchCondition withAllowedDepartmentIds(Set<Long> ids) {
        return new EmployeeSearchCondition(keyword, departmentIds, status, ids, excludedEmployeeIds, onAbsenceIds);
    }

    /** 팀장 조회 범위: 허용 부서와 뺄 직원. */
    public EmployeeSearchCondition withScope(Set<Long> allowedIds, Set<Long> excludedIds) {
        return new EmployeeSearchCondition(keyword, departmentIds, status, allowedIds, excludedIds, onAbsenceIds);
    }

    /** 오늘 휴직 중인 직원(검색어의 상태 판단용). */
    public EmployeeSearchCondition withOnAbsence(Set<Long> ids) {
        return new EmployeeSearchCondition(keyword, departmentIds, status, allowedDepartmentIds, excludedEmployeeIds,
                ids);
    }
}
