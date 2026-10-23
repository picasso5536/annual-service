package com.company.leave.employee;

import com.company.leave.audit.AuditService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.Comparator;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 부서장(결재 팀장) 자동 지정. 팀장(TEAM_LEAD) 권한이 있는 재직자는 자기 부서의 부서장으로 본다.
 * <ul>
 *   <li>팀장 권한이 생기거나 그 상태로 부서에 들어왔는데 그 부서의 부서장이 비어 있으면 → 부서장으로 지정</li>
 *   <li>팀장 권한이 빠지거나, 부서장이던 부서를 떠나거나, 퇴사하면 → 그 부서의 부서장을 비우고
 *       같은 부서의 다른 재직 팀장(먼저 등록된 사람)으로 채운다</li>
 * </ul>
 * 부서장을 정하는 길은 이것뿐이다(부서 관리 화면·API 는 부서장을 받지 않는다). 그래서 부서장은 늘 그 부서 소속 팀장이다.
 * 결재·결재함·일정 범위는 모두 부서장 지정(departments.lead_id)을 기준으로 판단한다.
 * <p>부서장이 바뀌면 그 부서의 자동 승인 설정이 꺼진다({@link Department#assignLead}). 켜져 있던 것이 꺼지면 이벤트 로그에
 * "자동 승인 해제"를 남긴다(팀원 신청이 왜 다시 결재 대기로 가는지 찾을 수 있게).
 */
@Component
public class DepartmentLeadSync {

    private final DepartmentRepository departmentRepository;
    private final EmployeeRepository employeeRepository;
    private final AuditService auditService;

    public DepartmentLeadSync(DepartmentRepository departmentRepository, EmployeeRepository employeeRepository,
                              AuditService auditService) {
        this.departmentRepository = departmentRepository;
        this.employeeRepository = employeeRepository;
        this.auditService = auditService;
    }

    /**
     * 직원 저장(생성·수정·퇴사·복원) 뒤 호출.
     *
     * @param previousDepartmentId 저장 전 소속 부서(생성이면 null)
     * @param wasTeamLead          저장 전 팀장 권한 여부(생성이면 false)
     */
    public void afterSave(Employee employee, Long previousDepartmentId, boolean wasTeamLead) {
        boolean lead = isActiveTeamLead(employee);
        boolean lostRole = wasTeamLead && !lead;
        boolean movedOut = previousDepartmentId != null
                && !Objects.equals(previousDepartmentId, employee.getDepartmentId());
        if (lostRole || movedOut) {
            for (Department led : departmentRepository.findByLeadId(employee.getId())) {
                // 권한이 빠졌거나 퇴사했으면 맡던 부서 전부, 부서만 옮겼으면 떠난 부서만 비운다
                if (lostRole || led.getId().equals(previousDepartmentId)) {
                    changeLead(led, null);
                    fillFromTeamLeads(led, employee.getId());
                }
            }
        }
        Department department = employee.getDepartment();
        if (lead && department != null && department.getLead() == null) {
            changeLead(department, employee);
        }
    }

    /** 부서장이 빈 부서를 그 부서의 재직 팀장(먼저 등록된 사람)으로 채운다. 없으면 빈 채로 둔다. */
    private void fillFromTeamLeads(Department department, Long excludeId) {
        employeeRepository.findByDepartmentId(department.getId()).stream()
                .filter(e -> !e.getId().equals(excludeId))
                .filter(DepartmentLeadSync::isActiveTeamLead)
                .min(Comparator.comparing(Employee::getId))
                .ifPresent(e -> changeLead(department, e));
    }

    /** 부서장 지정. 켜져 있던 자동 승인이 꺼지면 커밋 뒤 이벤트 로그에 남긴다. */
    private void changeLead(Department department, Employee lead) {
        boolean wasOn = department.hasAutoApproval();
        String before = department.getLead() != null ? department.getLead().getName() : "없음";
        department.assignLead(lead);
        if (wasOn && !department.hasAutoApproval()) {
            recordAfterCommit(department.getId(), department.getName() + " 팀장 변경(" + before + " → "
                    + (lead != null ? lead.getName() : "없음") + ")으로 신청·취소 자동 승인을 껐습니다.");
        }
    }

    private void recordAfterCommit(Long departmentId, String detail) {
        String id = String.valueOf(departmentId);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            auditService.record("auto_approve_reset", "departments", id, detail, true);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                auditService.record("auto_approve_reset", "departments", id, detail, true);
            }
        });
    }

    /**
     * 한 부서에 팀장은 한 명(2026-10-22 사용자 테스트 B2: 같은 부서에 팀장 권한을 여러 명에게 줄 수 있었고, 먼저 등록된
     * 사람만 부서장이 되어 나머지는 이름만 팀장이었다). 저장 전에 부른다.
     * <p>팀장(TEAM_LEAD) 권한을 새로 받거나, 팀장인 채 다른 부서로 옮기거나, 팀장이 재입사할 때 그 부서에 이미 다른 부서장이
     * 있으면 막는다. 이미 그 부서의 팀장이던 사람의 다른 정보 수정은 막지 않는다(예전에 생긴 두 번째 팀장도 고칠 수 있게).
     * 인사관리자(HR_ADMIN)는 팀장 권한을 포함하지만 인사 업무 권한이라 막지 않는다.
     *
     * @param alreadyLeadHere 저장 전에도 같은 부서의 재직 팀장이었는지
     */
    static void checkSingleLead(Long employeeId, Role role, Department department, boolean alreadyLeadHere) {
        if (role != Role.TEAM_LEAD || department == null || alreadyLeadHere) {
            return;
        }
        Employee lead = department.getLead();
        if (lead != null && !lead.getId().equals(employeeId)) {
            throw new BusinessException(ErrorCode.DEPARTMENT_LEAD_EXISTS, department.getName() + "에는 이미 팀장 "
                    + lead.getName() + "님이 있습니다. 한 부서에는 팀장을 한 명만 둘 수 있습니다.");
        }
    }

    static boolean isActiveTeamLead(Employee e) {
        return e.isActive() && !e.isSystemAccount() && e.hasRole(Role.TEAM_LEAD);
    }
}
