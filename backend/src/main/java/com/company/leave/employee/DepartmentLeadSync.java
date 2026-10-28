package com.company.leave.employee;

import com.company.leave.audit.AuditService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.notification.NotificationService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 부서장(결재 팀장) 지정. 사용자 관리에서 고른 "팀장을 맡은 부서"대로 팀장 줄(employee_department_roles, V20)을 맞춘다
 * (2026-10-23 사용자 결정, docs/decisions/2026-10-23-department-role-mapping.md).
 * <ul>
 *   <li>한 사람이 여러 부서의 팀장일 수 있고, 맡은 부서 전부에 동시 소속이다</li>
 *   <li>한 부서에 팀장은 한 명: 다른 팀장이 있는 부서는 맡을 수 없다({@link #checkSingleLead}). 화면에서 교체를 확인받은
 *       요청(replace)이면 기존 팀장과 교체한다(2026-10-26 사용자 결정, {@link #replaceLead})</li>
 *   <li>퇴사하면 맡던 부서의 팀장 자리를 모두 비운다({@link #vacateAll}). 다른 팀장으로 자동으로 채우지 않는다</li>
 * </ul>
 * 부서장을 정하는 길은 이것뿐이다: 사용자 관리의 맡을 부서와 부서 수정 창의 팀장 지정
 * ({@link EmployeeService#assignDepartmentLead}, 2026-10-26) 모두 여기로 온다.
 * 결재·결재함·일정 범위는 모두 부서장(팀장 줄)을 기준으로 판단한다.
 * <p>부서장이 바뀌면 그 부서의 자동 승인 설정이 꺼진다({@link Department#assignLead}). 켜져 있던 것이 꺼지면 이벤트 로그에
 * "자동 승인 해제"를 남긴다(팀원 신청이 왜 다시 결재 대기로 가는지 찾을 수 있게).
 * <p>팀장 자리가 생기거나 비면 이벤트 로그에 "팀장 지정"·"팀장 자리 비움"을, 교체면 "팀장 교체"를 남긴다(2026-10-26 사용자
 * 결정: 예전에는 "사용자 정보 수정"·"사용자 퇴사 처리"로만 남아 누가 어느 부서 팀장이었는지 알 수 없었다).
 */
@Component
public class DepartmentLeadSync {

    /** 팀장 교체 알림(앱 알림만, 2026-10-26 사용자 결정) */
    static final String LEAD_CHANGED = "LEAD_CHANGED";

    private final AuditService auditService;
    private final NotificationService notificationService;
    private final EmployeeRepository employeeRepository;
    /** 부서 행 잠금·자동 승인 칸 읽기/끄기({@link #lockDepartments}). null 이면(DB 없는 단위 테스트) 잠그지 않는다 */
    private final DepartmentRepository departmentRepository;

    @Autowired
    public DepartmentLeadSync(AuditService auditService, NotificationService notificationService,
                              EmployeeRepository employeeRepository, DepartmentRepository departmentRepository) {
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
    }

    /** 부서 행을 잠그지 않는 생성자(DB 없는 단위 테스트용) */
    public DepartmentLeadSync(AuditService auditService, NotificationService notificationService,
                              EmployeeRepository employeeRepository) {
        this(auditService, notificationService, employeeRepository, null);
    }

    /**
     * 이 직원이 팀장을 맡은 부서를 {@code wanted} 로 맞춘다(빈 목록이면 팀장 아님). 다른 팀장이 있는 부서가 있으면
     * replace 가 아닐 때 아무것도 바꾸지 않고 막는다({@link #checkSingleLead}), replace 면 그 팀장과 교체한다.
     * 바뀔 수 있는 부서(지금 맡은 부서 + 맡을 부서)의 행을 맨 앞에서 id 순으로 잠근다({@link #lockDepartments}).
     */
    public void assign(Employee employee, Collection<Department> wanted, boolean replace) {
        List<Department> ledBefore = List.copyOf(employee.getLedDepartments());
        List<Department> touched = new ArrayList<>(ledBefore);
        touched.addAll(wanted);
        lockDepartments(touched);
        checkSingleLead(employee, wanted, replace);
        for (Department led : ledBefore) {
            if (wanted.stream().noneMatch(d -> sameDepartment(d, led))) {
                vacate(led, employee, "팀장 권한·맡을 부서 변경");
            }
        }
        for (Department d : wanted) {
            Employee current = d.getLead();
            if (sameEmployee(current, employee)) {
                continue;
            }
            if (current != null) {
                replaceLead(d, current, employee);
            } else {
                changeLead(d, employee);
                recordAfterCommit("lead_assign", d.getId(), d.getName() + " 팀장 지정: " + employee.getName());
            }
        }
        if (!ledBefore.isEmpty()) {
            moveHrToTop(employee, ledBefore.get(0));
        }
    }

    /**
     * 팀장을 겸하지 않게 된 인사관리자는 소속을 최상위 부서(회사)로 옮긴다(2026-10-26 사용자 결정: 인사관리자는 회사 전체
     * 소속, 팀장을 겸하면 맡은 팀이 소속). 부서 수정 창에서 공석으로 두거나 교체로 맡은 부서를 모두 잃을 때 쓴다.
     * 사용자 관리 저장은 {@code EmployeeService.memberDepartments} 가 먼저 최상위로 정한다.
     */
    static void moveHrToTop(Employee employee, Department anyDepartment) {
        if (!employee.holds(Role.HR_ADMIN) || employee.isTeamLead() || anyDepartment == null) {
            return;
        }
        List<Department> chain = anyDepartment.selfAndAncestors();
        employee.assignDepartment(chain.get(chain.size() - 1));
    }

    /**
     * 팀장 교체(2026-10-26 사용자 결정). 기존 팀장은 이 부서의 팀장 줄만 잃는다.
     * <ul>
     *   <li>다른 부서도 맡고 있으면 나머지 팀장 자리는 그대로, 대표 소속이 이 부서였으면 남은 맡은 부서 중 최상위에 가까운 곳으로</li>
     *   <li>맡은 부서가 없어지면 팀장 권한이 빠지고(줄 없음 = 사원, 인사관리자 줄은 그대로) 소속은 이 부서에 그대로 남는다.
     *       인사관리자면 소속이 최상위 부서로 간다({@link #moveHrToTop})</li>
     * </ul>
     * 부서의 자동 승인은 팀장이 바뀔 때처럼 꺼진다({@link #changeLead}). 이벤트 로그에 "팀장 교체"를 남기고, 그 부서 팀원
     * (새·기존 팀장 포함)에게 앱 알림을 보낸다({@link #notifyMembers}).
     * 그 부서 팀원의 결재 대기 건은 결재자를 저장하지 않고 그때그때 부서장으로 찾으므로 새 팀장 결재함으로 옮겨 간다.
     */
    private void replaceLead(Department department, Employee previous, Employee next) {
        changeLead(department, next);
        List<Department> remaining = previous.getLedDepartments();
        if (!remaining.isEmpty() && sameDepartment(previous.getDepartment(), department)) {
            previous.assignDepartment(EmployeeService.primaryDepartment(remaining));
        }
        moveHrToTop(previous, department);
        String detail = department.getName() + " 팀장 교체: " + previous.getName() + " → " + next.getName()
                + (remaining.isEmpty() ? " (" + previous.getName() + "님은 맡은 부서가 없어 팀장 권한이 빠졌습니다)" : "");
        recordAfterCommit("lead_replace", department.getId(), detail);
        notifyMembers(department, previous, next);
    }

    /**
     * 팀장 교체를 그 부서 팀원에게 알린다(2026-10-26 사용자 결정: 팀원에게 앱 알림만, 메일 없음). 받는 사람은 그 부서 소속
     * 재직자(팀장 줄의 동시 소속 포함, 하위 부서는 빼고)와 새·기존 팀장. 관리 전용 계정은 뺀다.
     */
    private void notifyMembers(Department department, Employee previous, Employee next) {
        Map<Long, Employee> recipients = new LinkedHashMap<>();
        employeeRepository.findAllById(employeeRepository.findIdsByDepartmentIdIn(List.of(department.getId())))
                .forEach(e -> recipients.put(e.getId(), e));
        recipients.put(previous.getId(), previous);
        recipients.put(next.getId(), next);
        String message = department.getName() + " 팀장이 " + previous.getName() + "님에서 " + next.getName()
                + "님으로 바뀌었습니다. 이제 휴가 결재는 " + next.getName() + "님이 합니다.";
        recipients.values().stream()
                .filter(e -> e.isActive() && !e.isSystemAccount())
                .forEach(e -> notificationService.notify(e.getId(), LEAD_CHANGED, "팀장 변경", message, null));
    }

    /** 퇴사: 맡던 부서의 팀장 자리를 모두 비운다(그 부서 자동 승인도 꺼진다). 인사관리자 줄은 남긴다. */
    public void vacateAll(Employee employee) {
        List<Department> led = List.copyOf(employee.getLedDepartments());
        lockDepartments(led);
        for (Department d : led) {
            vacate(d, employee, "퇴사");
        }
    }

    /**
     * 팀장을 바꿀 부서 행을 id 순으로 잠근다(SELECT ... FOR UPDATE, 2026-10-28 보안 점검 L4). 팀 자동 승인 저장
     * ({@code TeamService.apply})도 같은 잠금을 같은 id 순으로 잡으므로 서로 기다리다 멈추지 않는다. 어느 쪽이든 늦게 온 쪽이
     * 앞쪽 커밋을 기다린 뒤 지금 값을 본다: 팀 저장은 새 팀장을 보고 막히고, 팀장 교체는 켜진 자동 승인을 보고 끈다
     * ({@link #changeLead}).
     */
    private void lockDepartments(Collection<Department> departments) {
        if (departmentRepository == null) {
            return;
        }
        List<Long> ids = departments.stream().map(Department::getId).filter(Objects::nonNull)
                .distinct().sorted().toList();
        if (!ids.isEmpty()) {
            departmentRepository.lockAllById(ids);
        }
    }

    /** 팀장 자리를 비우고 이벤트 로그 "팀장 자리 비움: 개발팀 이개발(퇴사)"를 남긴다 */
    private void vacate(Department department, Employee lead, String why) {
        changeLead(department, null);
        recordAfterCommit("lead_vacate", department.getId(),
                department.getName() + " 팀장 자리 비움: " + lead.getName() + "(" + why + ")");
    }

    /**
     * 한 부서에 팀장은 한 명(2026-10-22 사용자 테스트 B2, 매핑 테이블에서도 유지). 맡으려는 부서에 이미 다른 팀장이 있으면 막는다.
     * 이미 그 부서의 팀장이던 사람은 그대로 둔다. DB 에도 같은 제약이 있다(ex_one_team_lead_per_department).
     * replace(화면에서 교체를 확인받은 요청)면 막지 않는다: {@link #assign} 이 기존 팀장과 교체한다.
     */
    static void checkSingleLead(Employee employee, Collection<Department> wanted, boolean replace) {
        if (replace) {
            return;
        }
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
        boolean wasOn = autoApprovalOnNow(department);
        String before = department.getLead() != null ? department.getLead().getName() : "없음";
        department.assignLead(lead);
        if (wasOn && departmentRepository != null && department.getId() != null) {
            // 메모리의 부서는 잠그기 전에 읽은 값(꺼짐)일 수 있다. 그러면 Hibernate 는 바뀐 칸이 없다고 보고 UPDATE 를 하지 않아
            // 그사이 커밋된 "켜짐"이 남는다. DB 에 직접 끈다(2026-10-28 보안 점검 L4)
            departmentRepository.turnOffAutoApproval(department.getId());
        }
        if (wasOn && !department.hasAutoApproval()) {
            recordAfterCommit("auto_approve_reset", department.getId(), department.getName() + " 팀장 변경(" + before + " → "
                    + (lead != null ? lead.getName() : "없음") + ")으로 신청·취소 자동 승인을 껐습니다.");
        }
    }

    /**
     * 자동 승인이 지금 켜져 있는지. 메모리 값과 DB 의 지금 값(잠근 뒤 읽음, 1차 캐시를 거치지 않는 조회) 중 하나라도 켜져 있으면
     * 켜짐으로 본다: 팀장이 잠금 전에 켜고 커밋한 값은 메모리에 없다.
     */
    private boolean autoApprovalOnNow(Department department) {
        if (department.hasAutoApproval()) {
            return true;
        }
        return departmentRepository != null && department.getId() != null
                && departmentRepository.isAutoApprovalOn(department.getId());
    }

    private void recordAfterCommit(String action, Long departmentId, String detail) {
        String id = String.valueOf(departmentId);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            auditService.record(action, "departments", id, detail, true);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                auditService.record(action, "departments", id, detail, true);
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
