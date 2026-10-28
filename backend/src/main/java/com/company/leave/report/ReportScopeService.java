package com.company.leave.report;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.LeadScope;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리포트를 보는 사람의 범위({@link ReportScope})를 정한다. 화면이 아니라 서버가 이 범위로 거른다.
 * 인사관리자(시스템 관리자 포함)는 팀장을 겸해도 전체다. 팀장은 맡은 부서마다 하위 부서까지 펼친다
 * (사용자 관리의 팀장 조회 범위 {@code EmployeeService} 와 같은 규칙). 그 팀장보다 위에 있는 사람은 뺀다({@link LeadScope}).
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
        // 맡은 부서(하위 포함)에서 이 팀장보다 위에 있는 사람은 뺀다(휴가 결재와 같은 판단, 점검 2026-10-28 M2)
        LeadScope lead = LeadScope.of(callerId, departmentRepository.findByLeadId(callerId),
                departmentRepository::findSubtreeIds);
        Set<Long> departments = lead.departmentIds();
        Set<Long> employees = departments.isEmpty() ? Set.of()
                : Set.copyOf(lead.filter(employeeRepository.findIdsByDepartmentIdIn(departments)));
        return new ReportScope(departments, employees);
    }
}
