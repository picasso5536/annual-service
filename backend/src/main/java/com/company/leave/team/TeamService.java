package com.company.leave.team;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.AutoApprovalSource;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "팀" 메뉴: 팀원 현황과 자동 승인 설정(2026-10-20 기획, docs/decisions/2026-10-20-auto-approval-and-mail-cc.md).
 * <ul>
 *   <li>팀장: 맡은 부서(부서장으로 지정된 부서)마다 신청·취소 자동 승인</li>
 *   <li>자가 승인할 수 있는 사람(최상위 부서 팀장·인사관리자·시스템 관리자): 내 연차 자동 승인</li>
 *   <li>인사관리자·시스템 관리자: 팀장 없는 부서 설정</li>
 * </ul>
 * 어느 신청이 어느 설정을 따르는지는 {@link LeaveRequestService} 의 한 곳(autoApprovalOf)에서 정한다.
 */
@Service
public class TeamService {

    private static final Logger log = LoggerFactory.getLogger(TeamService.class);

    /** 팀원 현황의 오늘·이번 주 휴가: 결재 대기·승인·취소 요청 중 */
    private static final Set<LeaveRequestStatus> SHOWN_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
    private static final Set<LeaveRequestStatus> WAITING_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED);

    private final EmployeeService employeeService;
    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final PolicyService policyService;
    private final LeaveRequestService leaveRequestService;
    private final LeaveRequestRepository requestRepository;
    private final LeaveBalanceService balanceService;
    private final LeavePeriodCalculator periods;
    /** 설정 저장과 화면 응답 읽기. 켠 스위치의 기존 결재 처리는 저장이 커밋된 뒤 건마다 따로 한다({@link #save}) */
    private final TransactionOperations tx;

    @Autowired
    public TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                       DepartmentRepository departmentRepository, PolicyService policyService,
                       LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                       LeaveBalanceService balanceService, LeavePeriodCalculator periods,
                       PlatformTransactionManager transactionManager) {
        this(employeeService, employeeRepository, departmentRepository, policyService, leaveRequestService,
                requestRepository, balanceService, periods, new TransactionTemplate(transactionManager));
    }

    TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                DepartmentRepository departmentRepository, PolicyService policyService,
                LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                LeaveBalanceService balanceService, LeavePeriodCalculator periods, TransactionOperations tx) {
        this.employeeService = employeeService;
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.policyService = policyService;
        this.leaveRequestService = leaveRequestService;
        this.requestRepository = requestRepository;
        this.balanceService = balanceService;
        this.periods = periods;
        this.tx = tx;
    }

    // --- 자동 승인 설정 ---

    public TeamDtos.Settings settings(Long callerId) {
        return tx.execute(status -> readSettings(callerId));
    }

    /**
     * 설정 저장. 다룰 수 없는 설정(맡지 않은 부서, 자가 승인할 수 없는데 본인 설정, 인사관리자가 아닌데 팀장 없는 부서)은
     * 아무것도 바꾸지 않고 FORBIDDEN.
     * <p>꺼져 있던 스위치를 켜면 그 스위치를 따르는 기존 결재도 처리한다(2026-10-20 사용자 결정): 신청 스위치는 결재 대기
     * 신청을 자동 승인(검사에 걸리면 결재 대기로 남김), 취소 스위치는 취소 요청을 확정 취소. 설정 저장을 먼저 커밋하고
     * (처리할 때 새 설정을 읽어야 하므로) 건마다 따로 트랜잭션을 연다: 한 건이 실패해도 나머지는 처리되고, 한 트랜잭션은
     * 그 신청의 직원 한 명만 잠근다(L5 잠금끼리 서로 기다리지 않음).
     */
    public TeamDtos.SaveResult save(Long callerId, TeamDtos.SaveRequest req) {
        List<AutoApprovalScope> turnedOn = tx.execute(status -> apply(callerId, req));
        int approved = 0;
        int left = 0;
        int cancelled = 0;
        List<String> leftReasons = new ArrayList<>();
        for (AutoApprovalScope scope : turnedOn) {
            for (Long id : leaveRequestService.pendingIdsFor(scope)) {
                PendingResult result;
                try {
                    result = leaveRequestService.autoApprovePending(id, scope);
                } catch (RuntimeException ex) {
                    // 동시에 다른 결재자가 처리한 경우(@Version) 등. 그 건만 그대로 두고 계속한다
                    log.warn("자동 승인 설정을 켜며 신청 id={} 처리 실패: {}", id, ex.toString());
                    continue;
                }
                switch (result.outcome()) {
                    case APPROVED -> {
                        if (scope.kind() == AutoApprovalKind.REQUESTS) {
                            approved++;
                        } else {
                            cancelled++;
                        }
                    }
                    case LEFT_PENDING -> {
                        left++;
                        leftReasons.add(result.reason());
                    }
                    case SKIPPED -> {
                    }
                }
            }
        }
        return new TeamDtos.SaveResult(settings(callerId), approved, left, cancelled, leftReasons);
    }

    /** 권한을 확인하고 바꾼다. 꺼져 있다가 켜진 스위치 목록을 돌려준다. */
    private List<AutoApprovalScope> apply(Long callerId, TeamDtos.SaveRequest req) {
        Employee caller = employeeService.getEntity(callerId);
        Map<Long, Department> led = ledDepartments(callerId).stream()
                .collect(Collectors.toMap(Department::getId, Function.identity()));
        List<TeamDtos.DepartmentSwitches> departments = req.departments() != null ? req.departments() : List.of();
        if (departments.stream().anyMatch(d -> !led.containsKey(d.departmentId()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "맡은 부서의 설정만 바꿀 수 있습니다.");
        }
        if (req.self() != null && !leaveRequestService.canSelfApprove(callerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "내 연차 자동 승인은 위에 결재할 팀장이 없는 사람만 쓸 수 있습니다.");
        }
        if (req.leadless() != null && !isHr(caller)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "팀장 없는 부서 설정은 인사관리자만 바꿀 수 있습니다.");
        }

        List<AutoApprovalScope> turnedOn = new ArrayList<>();
        for (TeamDtos.DepartmentSwitches s : departments) {
            Department d = led.get(s.departmentId());
            collectTurnedOn(turnedOn, AutoApprovalSource.DEPARTMENT, d.getId(),
                    d.isAutoApproveRequests(), d.isAutoApproveCancellations(), s.requests(), s.cancellations());
            d.changeAutoApproval(s.requests(), s.cancellations());
        }
        if (req.self() != null) {
            collectTurnedOn(turnedOn, AutoApprovalSource.SELF, callerId, caller.isSelfAutoApproveRequests(),
                    caller.isSelfAutoApproveCancellations(), req.self().requests(), req.self().cancellations());
            caller.changeSelfAutoApproval(req.self().requests(), req.self().cancellations());
        }
        if (req.leadless() != null) {
            LeavePolicy policy = policyService.getActivePolicy();
            collectTurnedOn(turnedOn, AutoApprovalSource.LEADLESS, null, policy.isLeadlessAutoApproveRequests(),
                    policy.isLeadlessAutoApproveCancellations(), req.leadless().requests(),
                    req.leadless().cancellations());
            policy.changeLeadlessAutoApproval(req.leadless().requests(), req.leadless().cancellations());
        }
        return turnedOn;
    }

    private static void collectTurnedOn(List<AutoApprovalScope> out, AutoApprovalSource source, Long ownerId,
                                        boolean requestsBefore, boolean cancellationsBefore,
                                        boolean requests, boolean cancellations) {
        if (!requestsBefore && requests) {
            out.add(new AutoApprovalScope(source, ownerId, AutoApprovalKind.REQUESTS));
        }
        if (!cancellationsBefore && cancellations) {
            out.add(new AutoApprovalScope(source, ownerId, AutoApprovalKind.CANCELLATIONS));
        }
    }

    private TeamDtos.Settings readSettings(Long callerId) {
        Employee caller = employeeService.getEntity(callerId);
        List<TeamDtos.DepartmentSetting> departments = ledDepartments(callerId).stream()
                .sorted(Comparator.comparing(Department::getSortOrder).thenComparing(Department::getName))
                .map(d -> new TeamDtos.DepartmentSetting(d.getId(), d.getName(), d.isAutoApproveRequests(),
                        d.isAutoApproveCancellations()))
                .toList();
        TeamDtos.Switches self = leaveRequestService.canSelfApprove(callerId)
                ? new TeamDtos.Switches(caller.isSelfAutoApproveRequests(), caller.isSelfAutoApproveCancellations())
                : null;
        TeamDtos.Switches leadless = null;
        if (isHr(caller)) {
            LeavePolicy policy = policyService.getActivePolicy();
            leadless = new TeamDtos.Switches(policy.isLeadlessAutoApproveRequests(),
                    policy.isLeadlessAutoApproveCancellations());
        }
        return new TeamDtos.Settings(departments, self, leadless);
    }

    // --- 팀원 현황 ---

    /**
     * 맡은 부서(하위 포함) 팀원 현황: 이름·부서·직위, 지금 기간의 남은 연차, 오늘·이번 주 휴가, 결재 대기 수.
     * 본인·퇴사자·관리 전용 계정은 뺀다. 맡은 부서가 없으면 빈 목록(인사관리자도 맡은 부서만 보인다).
     * 휴가 종류는 캘린더와 같은 판단(leaveTypeVisibility, 점검 L15)으로 가린다. 조회만 하고 잔액 행을 만들지 않는다.
     */
    public List<TeamDtos.Member> members(Long callerId) {
        return tx.execute(status -> readMembers(callerId));
    }

    private List<TeamDtos.Member> readMembers(Long callerId) {
        Set<Long> deptIds = new HashSet<>();
        for (Department d : ledDepartments(callerId)) {
            deptIds.addAll(departmentRepository.findSubtreeIds(d.getId()));
        }
        if (deptIds.isEmpty()) {
            return List.of();
        }
        List<Employee> members = employeeRepository.findAllById(employeeService.employeeIdsInDepartments(deptIds))
                .stream()
                .filter(e -> e.isActive() && !e.isSystemAccount() && !e.getId().equals(callerId))
                .sorted(Comparator.comparing((Employee e) -> e.getDepartment() != null ? e.getDepartment().getName() : "")
                        .thenComparing(Employee::getName))
                .toList();
        if (members.isEmpty()) {
            return List.of();
        }
        Set<Long> memberIds = members.stream().map(Employee::getId).collect(Collectors.toSet());

        LocalDate today = LocalDate.now();
        LocalDate monday = today.with(DayOfWeek.MONDAY);
        LocalDate sunday = monday.plusDays(6);
        Predicate<LeaveRequest> typeVisible = leaveRequestService.leaveTypeVisibility(callerId);
        Map<Long, List<LeaveRequest>> weekLeaves = requestRepository
                .findByStatusInOverlapping(SHOWN_STATUSES, monday, sunday).stream()
                .filter(r -> memberIds.contains(r.getEmployee().getId()))
                .sorted(Comparator.comparing(LeaveRequest::getStartDate).thenComparing(LeaveRequest::getId))
                .collect(Collectors.groupingBy(r -> r.getEmployee().getId()));
        Map<Long, Long> waiting = new HashMap<>();
        requestRepository.findForApproval(memberIds, WAITING_STATUSES)
                .forEach(r -> waiting.merge(r.getEmployee().getId(), 1L, Long::sum));

        LeavePolicy policy = policyService.getActivePolicy();
        return members.stream().map(e -> {
            List<LeaveRequestDtos.DayLeave> week = weekLeaves.getOrDefault(e.getId(), List.of()).stream()
                    .map(r -> {
                        LeaveRequestDtos.DayLeave leave = LeaveRequestDtos.DayLeave.from(r, false);
                        return typeVisible.test(r) ? leave : leave.withHiddenType();
                    })
                    .toList();
            List<LeaveRequestDtos.DayLeave> onToday = week.stream()
                    .filter(l -> !l.startDate().isAfter(today) && !l.endDate().isBefore(today))
                    .toList();
            return new TeamDtos.Member(e.getId(), e.getName(),
                    e.getDepartment() != null ? e.getDepartment().getName() : null, e.getPosition(),
                    balanceService.remainingWithoutCreating(e.getId(), periods.currentYear(e.getHireDate(), policy)),
                    onToday, week, waiting.getOrDefault(e.getId(), 0L).intValue());
        }).toList();
    }

    // --- 공통 ---

    /** 내가 부서장으로 지정된 부서(하위 제외). 자동 승인 설정은 이 부서마다 있다. */
    private List<Department> ledDepartments(Long callerId) {
        return departmentRepository.findByLeadId(callerId).stream().filter(Objects::nonNull).toList();
    }

    private static boolean isHr(Employee e) {
        return e.hasRole(Role.HR_ADMIN) || e.hasRole(Role.SYSTEM_ADMIN);
    }
}
