package com.company.leave.leave;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.LeadScope;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService.AutoApproval;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 결재 경로: 누가 이 직원의 신청을 결재하는지, 본인 결재·자동 승인이 되는지, 누구에게 결재 요청을 알리는지.
 * 휴가 신청({@link LeaveRequestService})과 휴직 신청(2026-11-17 결정 3 "신청·결재·자동 승인은 연차와 똑같다")이
 * 같은 판단을 쓰도록 휴가 서비스에서 떼어 냈다. 판단 내용은 그대로다.
 * <ul>
 *   <li>결재 팀장: 소속 부서부터 위로 올라가며 처음 만나는 재직 중인 부서장(본인·관리 전용 계정·오늘 휴직 중인 팀장 제외,
 *       {@link #leadDepartmentOf}, {@link #isLeadVacantToday}). 끝까지 없으면 인사관리자</li>
 *   <li>인사관리자·시스템 관리자는 언제든 결재한다({@link #isHrApprover})</li>
 *   <li>본인 결재: 인사관리자·시스템 관리자, 최상위 부서 팀장({@link #canSelfApprove})</li>
 *   <li>자동 승인: 결재 팀장을 찾은 부서의 설정, 본인 결재는 늘 자동, 위로 끝까지 팀장이 없으면 최상위 부서(팀장 공석) 설정
 *       ({@link #autoApprovalOf})</li>
 * </ul>
 * 상태가 없어 휴가 서비스는 같은 저장소로 직접 만들어 쓰고(생성자 그대로), 다른 서비스는 빈으로 받는다.
 */
@Component
public class ApprovalRouting {

    private final EmployeeService employeeService;
    private final DepartmentRepository departmentRepository;
    /** 오늘 휴직 중인 팀장은 공석으로 본다(휴직 결정 7) */
    private final AbsenceStatusLookup absenceLookup;

    /** 휴직을 보지 않는 결재 경로(휴직과 상관없는 테스트용) */
    public ApprovalRouting(EmployeeService employeeService, DepartmentRepository departmentRepository) {
        this(employeeService, departmentRepository, AbsenceStatusLookup.none());
    }

    @Autowired
    public ApprovalRouting(EmployeeService employeeService, DepartmentRepository departmentRepository,
                           AbsenceStatusLookup absenceLookup) {
        this.employeeService = employeeService;
        this.departmentRepository = departmentRepository;
        this.absenceLookup = absenceLookup;
    }

    /** 전사 결재·강제 취소·강제 등록 권한: 인사관리자와 시스템 관리자(같은 권한, 회사 합의). */
    public boolean isHrApprover(Employee e) {
        return e.hasRole(Role.HR_ADMIN) || e.hasRole(Role.SYSTEM_ADMIN);
    }

    /**
     * 결재 권한(승인·반려·취소 요청 승인·반려 공통). 한 번의 승인으로 확정된다.
     * <ul>
     *   <li>인사관리자·시스템 관리자: 모든 신청(본인 신청 포함)</li>
     *   <li>팀장: 맡은 부서(하위 포함) 직원의 신청. 본인 신청은 안 됨</li>
     *   <li>최상위 부서(부모 없는 부서) 팀장: 본인 신청도 자가 승인. 그 아래 팀장은 위에 결재할 팀장이 없어도 인사관리자 결재(L8)</li>
     * </ul>
     *
     * @param applicant 신청한 직원
     */
    public boolean canDecide(Employee approver, Employee applicant) {
        if (isHrApprover(approver)) {
            return true;
        }
        if (approver.getId().equals(applicant.getId())) {
            return canSelfApprove(applicant);
        }
        return leadScope(approver).covers(applicant);
    }

    /**
     * 자가 승인 가능: 인사관리자·시스템 관리자, 또는 최상위 부서(부모 없는 부서, 회사)의 팀장 본인.
     * 최상위가 아닌 부서의 팀장은 위로 끝까지 결재할 팀장이 없어도(최상위 팀장 자리가 비었거나 관리 전용 계정) 자가 승인하지
     * 않는다: 같은 처지의 사원처럼 결재 대기로 두고 인사관리자가 결재함에서 결재한다. 예전에는 위에 팀장이 없다는 이유만으로
     * 하위 팀장 전원이 본인 휴가를 늘 자동 승인했다(보안 점검 2026-10-28 L8, 사용자 결정). 인사관리자가 최상위 부서(팀장 공석)
     * 자동 승인을 켜면 그 설정으로 자동 승인된다({@link #autoApprovalOf}).
     */
    public boolean canSelfApprove(Employee e) {
        return isHrApprover(e)
                || departmentRepository.findByLeadId(e.getId()).stream().anyMatch(d -> d.getParent() == null);
    }

    /**
     * 신청자를 결재할 팀장: 소속 부서부터 상위로 올라가며 처음 만나는 재직 중인 부서장(본인·관리 전용 계정 제외).
     * 팀장 본인의 신청이면 자기 부서는 건너뛰어 상위 부서 팀장이 된다. 끝까지 없으면 null.
     * 부서가 서로를 상위로 가리키는 고리가 있어도 이미 지나온 부서에서 멈춘다.
     */
    public Employee leadApproverOf(Employee applicant) {
        Department dept = leadDepartmentOf(applicant);
        return dept != null ? dept.getLead() : null;
    }

    /** 결재 팀장({@link #leadApproverOf})을 찾은 부서. 그 부서의 자동 승인 설정을 따른다. 없으면 null. */
    public Department leadDepartmentOf(Employee applicant) {
        Department dept = applicant.getDepartment();
        for (Department d : dept != null ? dept.selfAndAncestors() : List.<Department>of()) {
            // 자기 부서(팀장 본인 신청)는 휴직 조회 없이 건너뛴다
            if (!leadVacant(d) && !d.getLead().getId().equals(applicant.getId()) && !isLeadVacantToday(d)) {
                return d;
            }
        }
        return null;
    }

    /**
     * 이 부서에 결재할 팀장 자리가 비었는지(휴직은 보지 않는 기본 판단): 팀장 자리가 비었거나, 팀장이 재직 중이 아니거나(퇴사.
     * 퇴사 처리 때 팀장 자리가 비워지므로 보통은 생기지 않지만 막아 둔다), 관리 전용 계정(admin)이다.
     * 결재에는 오늘 휴직 중인 팀장까지 공석으로 보는 {@link #isLeadVacantToday} 를 쓴다.
     */
    public static boolean leadVacant(Department department) {
        Employee lead = department.getLead();
        return lead == null || lead.isSystemAccount() || !lead.isActive();
    }

    /**
     * 오늘 이 부서에 결재할 팀장이 없는지: {@link #leadVacant} 에 더해 팀장이 오늘 휴직 중(확정된 휴직 기간 안)이면 공석으로
     * 본다(휴직 결정 7 "휴직 중인 팀장은 공석으로 보고 결재가 윗 부서·인사로 간다"). 결재 팀장 찾기({@link #leadDepartmentOf}),
     * 그에 따른 알림 받을 결재자·자동 승인 부서, 팀 설정 화면의 최상위 부서 공석 줄이 같은 판단을 쓴다.
     * 휴직이 끝난 다음 날부터는 다시 그 팀장이 결재한다.
     */
    public boolean isLeadVacantToday(Department department) {
        return leadVacant(department) || absenceLookup.onAbsenceToday(department.getLead().getId());
    }

    /** 신청자 소속 부서의 맨 위 부서(최상위, 부모 없는 부서). 소속이 없거나 부서 고리로 맨 위에 닿지 못하면 null. */
    static Department topDepartmentOf(Employee applicant) {
        Department dept = applicant.getDepartment();
        if (dept == null) {
            return null;
        }
        List<Department> chain = dept.selfAndAncestors();
        Department top = chain.get(chain.size() - 1);
        return top.getParent() == null ? top : null;
    }

    /**
     * 신청자에게 적용할 자동 승인. 판단은 여기 한 곳에서만 한다(결재자 찾기와 같은 규칙).
     * <ol>
     *   <li>자가 승인할 수 있는 사람({@link #canSelfApprove}: 인사관리자·시스템 관리자, 최상위 부서 팀장)의
     *       본인 신청은 부서 설정과 상관없이 항상 자동({@link AutoApproval#self}, 2026-10-21 사용자 결정)</li>
     *   <li>그 밖은 결재 팀장이 있으면 그 팀장을 찾은 부서의 설정: 사원은 직속 부서(팀장이 없으면 위로 처음 팀장이 있는
     *       부서), 하위 부서 팀장은 상위 부서</li>
     *   <li>결재 팀장도 없으면 최상위 부서(팀장 공석) 설정({@link AutoApproval#vacantTop}): 위로 끝까지 팀장이 없는 부서의
     *       사원, 그리고 최상위 팀장 자리가 비었거나 관리 전용 계정인 하위 부서 팀장(L8). 기본은 꺼짐이라 인사관리자가 결재함에서
     *       결재하고, 인사관리자·시스템 관리자가 팀 › 설정에서 켜면 자동 승인된다(2026-10-28 사용자 결정: 최상위 부서에는
     *       팀장 없이 인사관리자만 둔다)</li>
     *   <li>소속 부서가 없으면(부서 고리로 최상위에 닿지 못해도) 자동 승인 없음({@link AutoApproval#NONE})</li>
     * </ol>
     */
    public AutoApproval autoApprovalOf(Employee applicant) {
        if (canSelfApprove(applicant)) {
            return AutoApproval.self(applicant);
        }
        Department dept = leadDepartmentOf(applicant);
        if (dept != null) {
            return AutoApproval.of(dept);
        }
        Department top = topDepartmentOf(applicant);
        return top != null ? AutoApproval.vacantTop(top) : AutoApproval.NONE;
    }

    /**
     * 신청·철회·취소 요청 알림을 받을 결재자: 결재 팀장이 있으면 그 팀장, 없으면(팀장 없는 부서) 인사관리자 전원.
     * 자가 승인할 수 있는 사람(최상위 부서 팀장·인사관리자)의 본인 신청은 아무에게도 보내지 않는다.
     */
    public List<Employee> approversToNotify(Employee applicant) {
        Employee lead = leadApproverOf(applicant);
        if (lead != null) {
            return List.of(lead);
        }
        if (canSelfApprove(applicant)) {
            return List.of();
        }
        return employeeService.activeAdminIds().stream()
                .filter(id -> !id.equals(applicant.getId()))
                .map(employeeService::getEntity)
                .toList();
    }

    /** 신청자에게 보여 줄 결재 경로 문구(휴가 서비스의 approvalRoute 와 같은 판단). */
    public String routeText(Employee applicant) {
        Employee lead = leadApproverOf(applicant);
        if (lead != null) {
            return "팀장 " + lead.getName() + "님 승인(인사관리자도 승인 가능)";
        }
        return canSelfApprove(applicant) ? "본인 승인(자가 승인 가능)" : "인사관리자 승인";
    }

    /**
     * 팀장이 맡은 사람의 범위: 맡은 부서(하위 포함)에 소속(동시 소속이면 그중 하나라도)되고, 이 팀장보다 위에 있지 않은 사람
     * ({@link LeadScope}, 보안 점검 2026-10-28 M2). 결재 권한과 조회 권한이 같은 판단을 쓴다.
     */
    public LeadScope leadScope(Employee lead) {
        return LeadScope.of(lead.getId(), departmentRepository.findByLeadId(lead.getId()),
                departmentRepository::findSubtreeIds);
    }

    /** 팀장이 맡은 직원 ID(본인 포함, 위에 있는 사람 제외). 맡은 부서가 없으면 빈 집합. */
    public Set<Long> subordinateEmployeeIds(Employee lead) {
        LeadScope scope = leadScope(lead);
        if (scope.isEmpty()) {
            return Set.of();
        }
        return scope.filter(employeeService.employeeIdsInDepartments(scope.departmentIds()));
    }

    /**
     * 이 결재자의 결재함에 올 수 있는 직원 ID: 인사관리자·시스템 관리자는 전원, 팀장은 맡은 직원
     * ({@link #subordinateEmployeeIds}). 실제로 결재할 수 있는지는 건마다 {@link #canDecide} 로 다시 거른다.
     */
    public Collection<Long> inboxEmployeeIds(Employee approver) {
        return isHrApprover(approver) ? employeeService.allEmployeeIds() : subordinateEmployeeIds(approver);
    }
}
