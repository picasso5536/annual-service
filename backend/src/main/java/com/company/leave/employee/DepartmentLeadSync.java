package com.company.leave.employee;

import com.company.leave.audit.AuditService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 부서장(결재 팀장) 지정. 사용자 관리에서 고른 "팀장을 맡은 부서"대로 팀장 줄(employee_department_roles, V20)을 맞춘다
 * (2026-10-23 사용자 결정, docs/decisions/2026-10-23-department-role-mapping.md).
 * <ul>
 *   <li>한 사람이 여러 부서의 팀장일 수 있고, 맡은 부서 전부에 동시 소속이다</li>
 *   <li>한 부서에 팀장은 한 명: 다른 팀장이 있는 부서는 맡을 수 없다({@link #checkSingleLead})</li>
 *   <li>퇴사하면 맡던 부서의 팀장 자리를 모두 비운다({@link #vacateAll}). 다른 팀장으로 자동으로 채우지 않는다</li>
 * </ul>
 * 부서장을 정하는 길은 이것뿐이다(부서 관리 화면·API 는 부서장을 받지 않는다).
 * 결재·결재함·일정 범위는 모두 부서장(팀장 줄)을 기준으로 판단한다.
 * <p>부서장이 바뀌면 그 부서의 자동 승인 설정이 꺼진다({@link Department#assignLead}). 켜져 있던 것이 꺼지면 이벤트 로그에
 * "자동 승인 해제"를 남긴다(팀원 신청이 왜 다시 결재 대기로 가는지 찾을 수 있게).
 */
@Component
public class DepartmentLeadSync {

    private final AuditService auditService;

    public DepartmentLeadSync(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * 이 직원이 팀장을 맡은 부서를 {@code wanted} 로 맞춘다(빈 목록이면 팀장 아님). 다른 팀장이 있는 부서가 있으면 아무것도
     * 바꾸지 않고 막는다({@link #checkSingleLead}).
     */
    public void assign(Employee employee, Collection<Department> wanted) {
        checkSingleLead(employee, wanted);
        for (Department led : List.copyOf(employee.getLedDepartments())) {
            if (wanted.stream().noneMatch(d -> sameDepartment(d, led))) {
                changeLead(led, null);
            }
        }
        for (Department d : wanted) {
            if (!sameEmployee(d.getLead(), employee)) {
                changeLead(d, employee);
            }
        }
    }

    /** 퇴사: 맡던 부서의 팀장 자리를 모두 비운다(그 부서 자동 승인도 꺼진다). 인사관리자 줄은 남긴다. */
    public void vacateAll(Employee employee) {
        for (Department led : List.copyOf(employee.getLedDepartments())) {
            changeLead(led, null);
        }
    }

    /**
     * 한 부서에 팀장은 한 명(2026-10-22 사용자 테스트 B2, 매핑 테이블에서도 유지). 맡으려는 부서에 이미 다른 팀장이 있으면 막는다.
     * 이미 그 부서의 팀장이던 사람은 그대로 둔다. DB 에도 같은 제약이 있다(ex_one_team_lead_per_department).
     */
    static void checkSingleLead(Employee employee, Collection<Department> wanted) {
        for (Department d : wanted) {
            Employee lead = d.getLead();
            if (lead != null && !sameEmployee(lead, employee)) {
                throw new BusinessException(ErrorCode.DEPARTMENT_LEAD_EXISTS, d.getName() + "에는 이미 팀장 "
                        + lead.getName() + "님이 있습니다. 한 부서에는 팀장을 한 명만 둘 수 있습니다.");
            }
        }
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

    private static boolean sameEmployee(Employee a, Employee b) {
        return a == b || (a != null && b != null && a.getId() != null && Objects.equals(a.getId(), b.getId()));
    }

    private static boolean sameDepartment(Department a, Department b) {
        return a == b || (a != null && b != null && a.getId() != null && Objects.equals(a.getId(), b.getId()));
    }
}
