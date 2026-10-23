package com.company.leave.report;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리포트를 보는 사람의 범위({@link ReportScope})를 정한다. 화면이 아니라 서버가 이 범위로 거른다.
 * 인사관리자(시스템 관리자 포함)는 팀장을 겸해도 전체다. 팀장은 맡은 부서마다 하위 부서까지 펼친다
 * (사용자 관리의 팀장 조회 범위 {@code EmployeeService} 와 같은 규칙).
 */
@Service
public class ReportScopeService {

    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;

    public ReportScopeService(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository) {
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
    }

    @Transactional(readOnly = true)
    public ReportScope of(Long callerId) {
        Employee caller = employeeRepository.findById(callerId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
        if (caller.hasRole(Role.HR_ADMIN)) {
            return ReportScope.ALL;
        }
        Set<Long> departments = new HashSet<>();
        for (Department led : departmentRepository.findByLeadId(callerId)) {
            departments.addAll(departmentRepository.findSubtreeIds(led.getId()));
        }
        Set<Long> employees = departments.isEmpty() ? Set.of()
                : Set.copyOf(employeeRepository.findIdsByDepartmentIdIn(departments));
        return new ReportScope(Set.copyOf(departments), employees);
    }
}
