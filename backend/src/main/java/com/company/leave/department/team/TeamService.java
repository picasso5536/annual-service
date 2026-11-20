package com.company.leave.department.team;

import com.company.leave.absence.LeaveOfAbsenceService;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.LeadScope;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.ApprovalRouting;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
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
 * <p>"팀"은 부서와 다른 개념이 아니다. 부서({@link Department})를 팀장 시점에서 보고 설정하는 화면이라 department 아래에
 * 둔다(2026-10-30). 휴가(leave) 패키지를 쓰는 부서 코드는 이 하위 패키지에만 두고, 부서 관리({@code DepartmentService})는
 * 휴가를 모르게 둔다.
 * <ul>
 *   <li>팀장: 맡은 부서(부서장으로 지정된 부서)마다 신청·취소 자동 승인</li>
 *   <li>위에 결재할 팀장이 없는 최상위 팀장은 본인 휴가도 자기 소속 부서 설정을 따른다("내 연차 자동 승인"은 없앰)</li>
 *   <li>인사관리자·시스템 관리자: 팀장 공석인 최상위 부서의 신청·취소 자동 승인. 위로 끝까지 결재 팀장이 없는 신청
 *       (하위 부서 팀장 본인 휴가, 팀장 없는 부서 사원 휴가)에 적용된다(2026-10-28 사용자 결정)</li>
 * </ul>
 * 어느 신청이 어느 설정을 따르는지는 {@link LeaveRequestService} 의 한 곳(autoApprovalOf)에서 정한다.
 * 사원은 같은 부서 동료 현황({@link #colleagues})만 본다(2026-10-21).
 */
@Service
public class TeamService {

    private static final Logger log = LoggerFactory.getLogger(TeamService.class);

    /** 팀원 현황의 오늘·이번 주 휴가: 결재 대기·승인·취소 요청 중 */
    private static final Set<LeaveRequestStatus> SHOWN_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
    /** 동료 현황의 휴가: 승인·취소 요청 중(결재 대기는 캘린더처럼 동료에게 보이지 않는다) */
    private static final Set<LeaveRequestStatus> COLLEAGUE_STATUSES = EnumSet.of(
            LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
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
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;
    /**
     * 신청 자동 승인 스위치를 켤 때 결재 대기 휴직도 승인한다(휴직 결정 3·7, 2026-11-19). null 이면 휴직은 건드리지 않는다
     * (휴직과 상관없는 테스트용)
     */
    private final LeaveOfAbsenceService absenceService;

    @Autowired
    public TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                       DepartmentRepository departmentRepository, PolicyService policyService,
                       LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                       LeaveBalanceService balanceService, LeavePeriodCalculator periods,
                       PlatformTransactionManager transactionManager, LeaveOfAbsenceService absenceService) {
        this(employeeService, employeeRepository, departmentRepository, policyService, leaveRequestService,
                requestRepository, balanceService, periods, new TransactionTemplate(transactionManager),
                Clock.system(ZoneId.of("Asia/Seoul")), absenceService);
    }

    TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                DepartmentRepository departmentRepository, PolicyService policyService,
                LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                LeaveBalanceService balanceService, LeavePeriodCalculator periods, TransactionOperations tx) {
        this(employeeService, employeeRepository, departmentRepository, policyService, leaveRequestService,
                requestRepository, balanceService, periods, tx, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                DepartmentRepository departmentRepository, PolicyService policyService,
                LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                LeaveBalanceService balanceService, LeavePeriodCalculator periods, TransactionOperations tx,
                Clock clock) {
        this(employeeService, employeeRepository, departmentRepository, policyService, leaveRequestService,
                requestRepository, balanceService, periods, tx, clock, null);
    }

    TeamService(EmployeeService employeeService, EmployeeRepository employeeRepository,
                DepartmentRepository departmentRepository, PolicyService policyService,
                LeaveRequestService leaveRequestService, LeaveRequestRepository requestRepository,
                LeaveBalanceService balanceService, LeavePeriodCalculator periods, TransactionOperations tx,
                Clock clock, LeaveOfAbsenceService absenceService) {
        this.absenceService = absenceService;
        this.employeeService = employeeService;
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.policyService = policyService;
        this.leaveRequestService = leaveRequestService;
        this.requestRepository = requestRepository;
        this.balanceService = balanceService;
        this.periods = periods;
        this.tx = tx;
        this.clock = clock;
    }

    // --- 자동 승인 설정 ---

    public TeamDtos.Settings settings(Long callerId) {
        return tx.execute(status -> readSettings(callerId));
    }

    /**
     * 설정 저장. 맡지 않은 부서를 보내면 아무것도 바꾸지 않고 FORBIDDEN.
     * <p>꺼져 있던 스위치를 켜면 그 스위치를 따르는 기존 결재도 처리한다(2026-10-20 사용자 결정): 신청 스위치는 결재 대기
     * 신청을 자동 승인(신청한 날짜가 지난 것도 승인, 2026-10-26 사용자 결정. 승인 검사에 걸리면 결재 대기로 남김), 취소 스위치는
     * 시작 전 휴가의 취소 요청을 확정 취소(이미 시작한 휴가는 남김). 신청 스위치는 그 스위치를 따르는 결재 대기 휴직도
     * 평소 승인 경로로 승인한다(겹치는 휴가 반려·취소 포함, 휴직 결정 7, 2026-11-19). 설정 저장을 먼저 커밋하고
     * (처리할 때 새 설정을 읽어야 하므로) 건마다 따로 트랜잭션을 연다: 한 건이 실패해도 나머지는 처리되고, 한 트랜잭션은
     * 그 신청의 직원 한 명만 잠근다(L5 잠금끼리 서로 기다리지 않음).
     */
    public TeamDtos.SaveResult save(Long callerId, TeamDtos.SaveRequest req) {
        List<AutoApprovalScope> turnedOn = tx.execute(status -> apply(callerId, req));
        int approved = 0;
        int left = 0;
        int cancelled = 0;
        int approvedAbsences = 0;
        List<String> leftReasons = new ArrayList<>();
        for (AutoApprovalScope scope : turnedOn) {
            // 휴직을 먼저 승인한다: 승인된 휴직과 겹치는 결재 대기 휴가는 그 자리에서 반려되므로, 휴가를 먼저 승인했다가 바로
            // 취소하는 일(승인·취소 안내가 연달아 가는 일)이 없다
            for (Long id : absenceIdsFor(scope)) {
                PendingResult result;
                try {
                    result = absenceService.autoApprovePending(id, scope);
                } catch (RuntimeException ex) {
                    log.warn("자동 승인 설정을 켜며 휴직 id={} 처리 실패: {}", id,
                            ex instanceof BusinessException b ? b.getErrorCode() : ex.getClass().getSimpleName());
                    continue;
                }
                if (result.outcome() == PendingOutcome.APPROVED) {
                    approvedAbsences++;
                } else if (result.outcome() == PendingOutcome.LEFT_PENDING) {
                    left++;
                    leftReasons.add(result.reason());
                }
            }
            for (Long id : leaveRequestService.pendingIdsFor(scope)) {
                PendingResult result;
                try {
                    result = leaveRequestService.autoApprovePending(id, scope);
                } catch (RuntimeException ex) {
                    // 동시에 다른 결재자가 처리한 경우(@Version) 등. 그 건만 그대로 두고 계속한다
                    // 안내 문구에 이름이 들어갈 수 있어 오류 코드나 종류만 쓴다(2026-10-29 추가 결정 1)
                    log.warn("자동 승인 설정을 켜며 신청 id={} 처리 실패: {}", id,
                            ex instanceof BusinessException b ? b.getErrorCode() : ex.getClass().getSimpleName());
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
                    // EXPIRED(날짜가 지나 자동 취소)는 서버 기동 때 본인 결재 처리에서만 나온다. 켤 때는 지난 날짜도 승인한다
                    case SKIPPED, EXPIRED -> {
                    }
                }
            }
        }
        return new TeamDtos.SaveResult(settings(callerId), approved, left, cancelled, leftReasons, approvedAbsences);
    }

    /** 이 스위치를 켤 때 승인할 결재 대기 휴직 ID(신청한 순서). 휴직 서비스가 없거나 취소 스위치면 없음 */
    private List<Long> absenceIdsFor(AutoApprovalScope scope) {
        if (absenceService == null || scope.kind() != AutoApprovalKind.REQUESTS) {
            return List.of();
        }
        return tx.execute(status -> absenceService.waitingFor(scope).stream().map(LeaveOfAbsence::getId).toList());
    }

    /**
     * 권한을 확인하고 바꾼다. 꺼져 있다가 켜진 스위치 목록을 돌려준다.
     * <p>보낸 부서 행을 먼저 잠그고(FOR UPDATE) 그 뒤에 맡은 부서를 DB 에서 다시 읽어 확인한다(2026-10-28 보안 점검 L4).
     * 인사관리자가 팀장을 바꾸며 자동 승인을 끄는 저장이 먼저 커밋되면, 잠금을 기다린 뒤 새 팀장을 보고 막는다
     * (예전에는 미리 읽은 팀장 정보로 통과해 꺼진 자동 승인을 예전 팀장 설정으로 다시 켤 수 있었다).
     */
    private List<AutoApprovalScope> apply(Long callerId, TeamDtos.SaveRequest req) {
        List<TeamDtos.DepartmentSwitches> departments = req.departments() != null ? req.departments() : List.of();
        List<Long> requested = departments.stream().map(TeamDtos.DepartmentSwitches::departmentId)
                .filter(Objects::nonNull).distinct().sorted().toList();
        if (!requested.isEmpty()) {
            departmentRepository.lockAllById(requested);
        }
        // 팀장 공석인 최상위 부서도 잠근 뒤에 다시 판단한다: 그사이 팀장이 지정되면 인사관리자는 막힌다(지정하며 자동 승인도 꺼진다)
        Map<Long, Department> led = settingDepartments(callerId).stream()
                .collect(Collectors.toMap(Department::getId, Function.identity(), (a, b) -> a));
        if (departments.stream().anyMatch(d -> !led.containsKey(d.departmentId()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "맡은 부서의 설정만 바꿀 수 있습니다. 그사이 팀장이 바뀌었을 수 있으니 화면을 새로고침해 주세요.");
        }

        List<AutoApprovalScope> turnedOn = new ArrayList<>();
        for (TeamDtos.DepartmentSwitches s : departments) {
            Department d = led.get(s.departmentId());
            if (!d.isAutoApproveRequests() && s.requests()) {
                turnedOn.add(new AutoApprovalScope(d.getId(), AutoApprovalKind.REQUESTS));
            }
            if (!d.isAutoApproveCancellations() && s.cancellations()) {
                turnedOn.add(new AutoApprovalScope(d.getId(), AutoApprovalKind.CANCELLATIONS));
            }
            d.changeAutoApproval(s.requests(), s.cancellations());
        }
        return turnedOn;
    }

    /** 이 부서 스위치를 켜면 처리될 결재(이미 켜져 있으면 처리할 것이 없어 비운다) */
    private List<TeamDtos.Waiting> waiting(Department d, AutoApprovalKind kind) {
        boolean on = kind == AutoApprovalKind.REQUESTS ? d.isAutoApproveRequests() : d.isAutoApproveCancellations();
        if (on) {
            return List.of();
        }
        return leaveRequestService.waitingFor(new AutoApprovalScope(d.getId(), kind)).stream()
                .map(r -> new TeamDtos.Waiting(r.getId(), r.getEmployee().getName(), r.getLeaveType().getName(),
                        r.getStartDate(), r.getEndDate(), r.getDays()))
                .toList();
    }

    /** 이 부서의 신청 자동 승인 스위치를 켜면 승인될 결재 대기 휴직(이미 켜져 있으면 비운다). 처리할 때와 같은 기준 */
    private List<TeamDtos.WaitingAbsence> waitingAbsences(Department d) {
        if (absenceService == null || d.isAutoApproveRequests()) {
            return List.of();
        }
        return absenceService.waitingFor(new AutoApprovalScope(d.getId(), AutoApprovalKind.REQUESTS)).stream()
                .map(a -> new TeamDtos.WaitingAbsence(a.getId(), a.getEmployee().getName(), a.getTypeName(),
                        a.getStartDate(), a.getEndDate()))
                .toList();
    }

    private TeamDtos.Settings readSettings(Long callerId) {
        // 공석 판단은 결재 팀장 찾기와 같다(오늘 휴직 중인 팀장도 공석, LeaveRequestService.vacantTopDepartments)
        Set<Long> vacantTopIds = leaveRequestService.vacantTopDepartments().stream()
                .map(Department::getId).collect(Collectors.toSet());
        List<TeamDtos.DepartmentSetting> departments = settingDepartments(callerId).stream()
                .sorted(Comparator.comparing(Department::getSortOrder).thenComparing(Department::getName))
                .map(d -> new TeamDtos.DepartmentSetting(d.getId(), d.getName(), d.isAutoApproveRequests(),
                        d.isAutoApproveCancellations(), waiting(d, AutoApprovalKind.REQUESTS),
                        waiting(d, AutoApprovalKind.CANCELLATIONS), vacantTop(d, vacantTopIds), waitingAbsences(d)))
                .toList();
        // 인사관리자·최상위 부서 팀장은 본인 신청이 늘 자동이다: 화면에 안내만 한다
        return new TeamDtos.Settings(departments, leaveRequestService.ownLeaveAutoApproved(callerId));
    }

    // --- 팀원 현황 ---

    /**
     * 맡은 부서(하위 포함) 팀원 현황: 이름·부서·직위, 지금 기간의 남은 연차, 오늘·이번 주 휴가, 결재 대기 수.
     * 본인·퇴사자·관리 전용 계정은 뺀다. 맡은 부서가 없으면 빈 목록(인사관리자도 맡은 부서만 보인다).
     * 시스템 관리자는 소속 부서도 맡은 부서로 본다({@link #ledDepartments}).
     * 휴가 종류는 캘린더와 같은 판단(leaveTypeVisibility, 점검 L15)으로 가린다. 조회만 하고 잔액 행을 만들지 않는다.
     */
    public List<TeamDtos.Member> members(Long callerId) {
        return tx.execute(status -> readMembers(callerId));
    }

    private List<TeamDtos.Member> readMembers(Long callerId) {
        Set<Long> deptIds = new HashSet<>();
        // 맡은 부서마다 그 하위 부서: 여러 팀을 맡은 팀장이 팀마다 따로 보도록 사람마다 어느 팀에 드는지 알려 준다
        Map<Long, Set<Long>> subtreeByTeam = new java.util.LinkedHashMap<>();
        List<Department> led = ledDepartments(callerId);
        for (Department d : led) {
            Set<Long> subtree = new HashSet<>(departmentRepository.findSubtreeIds(d.getId()));
            subtreeByTeam.put(d.getId(), subtree);
            deptIds.addAll(subtree);
        }
        if (deptIds.isEmpty()) {
            return List.of();
        }
        // 이 팀장보다 위에 있는 사람(맡은 손자 팀에도 소속된 상위 팀장)은 팀원이 아니다(LeadScope, 점검 2026-10-28 M2)
        LeadScope scope = LeadScope.of(callerId, led, subtreeByTeam::get);
        List<Employee> members = employeeRepository.findAllById(scope.filter(employeeService.employeeIdsInDepartments(deptIds)))
                .stream()
                .filter(e -> e.isActive() && !e.isSystemAccount() && !e.getId().equals(callerId))
                .sorted(Comparator.comparing((Employee e) -> e.getDepartment() != null ? e.getDepartment().getName() : "")
                        .thenComparing(Employee::getName))
                .toList();
        if (members.isEmpty()) {
            return List.of();
        }
        Set<Long> memberIds = members.stream().map(Employee::getId).collect(Collectors.toSet());

        LocalDate today = LocalDate.now(clock);
        Map<Long, List<LeaveRequestDtos.DayLeave>> weekLeaves = weekLeaves(callerId, memberIds, SHOWN_STATUSES, today);
        Map<Long, Long> waiting = new HashMap<>();
        requestRepository.findForApproval(memberIds, WAITING_STATUSES)
                .forEach(r -> waiting.merge(r.getEmployee().getId(), 1L, Long::sum));

        LeavePolicy policy = policyService.getActivePolicy();
        return members.stream().map(e -> {
            List<LeaveRequestDtos.DayLeave> week = weekLeaves.getOrDefault(e.getId(), List.of());
            List<Long> teamIds = subtreeByTeam.entrySet().stream()
                    .filter(t -> e.belongsToAny(t.getValue())).map(Map.Entry::getKey).toList();
            return new TeamDtos.Member(e.getId(), e.getName(), e.getDepartmentId(), e.getMemberDepartmentIds(),
                    teamIds, e.getTeamNames(), e.getPosition(),
                    balanceService.remainingWithoutCreating(e.getId(), periods.currentYear(e.getHireDate(), policy)),
                    onDay(week, today), week, waiting.getOrDefault(e.getId(), 0L).intValue());
        }).toList();
    }

    /**
     * 같은 부서 동료 현황(사원용, 2026-10-21 사용자 요청): 이름·부서·직위, 오늘·이번 주 휴가만.
     * 소속 부서만 본다(하위 부서는 빼고). 본인·퇴사자·관리 전용 계정은 뺀다. 소속 부서가 없으면 빈 목록.
     * 결재 대기 휴가는 캘린더처럼 동료에게 보이지 않고, 휴가 종류는 캘린더와 같은 판단(leaveTypeVisibility)으로 가린다.
     */
    public List<TeamDtos.Colleague> colleagues(Long callerId) {
        return tx.execute(status -> readColleagues(callerId));
    }

    private List<TeamDtos.Colleague> readColleagues(Long callerId) {
        List<Long> departmentIds = employeeService.getEntity(callerId).getMemberDepartmentIds();
        if (departmentIds.isEmpty()) {
            return List.of();
        }
        List<Employee> colleagues = employeeRepository
                .findAllById(employeeService.employeeIdsInDepartments(departmentIds)).stream()
                .filter(e -> e.isActive() && !e.isSystemAccount() && !e.getId().equals(callerId))
                .sorted(Comparator.comparing(Employee::getName))
                .toList();
        if (colleagues.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = colleagues.stream().map(Employee::getId).collect(Collectors.toSet());
        LocalDate today = LocalDate.now(clock);
        Map<Long, List<LeaveRequestDtos.DayLeave>> weekLeaves = weekLeaves(callerId, ids, COLLEAGUE_STATUSES, today);
        return colleagues.stream().map(e -> {
            List<LeaveRequestDtos.DayLeave> week = weekLeaves.getOrDefault(e.getId(), List.of());
            return new TeamDtos.Colleague(e.getId(), e.getName(),
                    e.getTeamNames(), e.getPosition(),
                    onDay(week, today), week);
        }).toList();
    }

    // --- 공통 ---

    /** 이번 주(월~일)에 걸친 이 직원들의 휴가(직원별, 시작일순). 이 사람에게 가릴 종류는 "휴가"로. */
    private Map<Long, List<LeaveRequestDtos.DayLeave>> weekLeaves(Long callerId, Set<Long> employeeIds,
                                                                   Set<LeaveRequestStatus> statuses, LocalDate today) {
        LocalDate monday = today.with(DayOfWeek.MONDAY);
        LocalDate sunday = monday.plusDays(6);
        Predicate<LeaveRequest> typeVisible = leaveRequestService.leaveTypeVisibility(callerId);
        return requestRepository.findByStatusInOverlapping(statuses, monday, sunday).stream()
                .filter(r -> employeeIds.contains(r.getEmployee().getId()))
                .sorted(Comparator.comparing(LeaveRequest::getStartDate).thenComparing(LeaveRequest::getId))
                .collect(Collectors.groupingBy(r -> r.getEmployee().getId(), Collectors.mapping(r -> {
                    LeaveRequestDtos.DayLeave leave = LeaveRequestDtos.DayLeave.from(r, false);
                    return typeVisible.test(r) ? leave : leave.withHiddenType();
                }, Collectors.toList())));
    }

    private static List<LeaveRequestDtos.DayLeave> onDay(List<LeaveRequestDtos.DayLeave> leaves, LocalDate day) {
        return leaves.stream().filter(l -> !l.startDate().isAfter(day) && !l.endDate().isBefore(day)).toList();
    }

    /**
     * 자동 승인 설정을 다룰 수 있는 부서: 맡은 부서({@link #ledDepartments})에, 인사관리자·시스템 관리자면 팀장 공석인 최상위
     * 부서를 더한다(2026-10-28 사용자 결정: 최상위 부서에는 팀장 없이 인사관리자만 두고, 위로 끝까지 팀장이 없는 신청의 자동
     * 승인을 인사관리자가 켠다). 팀원 현황 범위({@link #readMembers})는 그대로 맡은 부서만이다.
     */
    private List<Department> settingDepartments(Long callerId) {
        List<Department> led = ledDepartments(callerId);
        Employee caller = employeeService.getEntity(callerId);
        if (caller == null || !caller.hasRole(Role.HR_ADMIN)) {
            return led;
        }
        List<Department> withTop = new ArrayList<>(led);
        for (Department top : leaveRequestService.vacantTopDepartments()) {
            if (withTop.stream().noneMatch(d -> d.getId().equals(top.getId()))) {
                withTop.add(top);
            }
        }
        return withTop;
    }

    /**
     * 팀장 공석인 최상위 부서인지(화면이 "팀장 공석" 안내를 붙인다). 판단은 결재 팀장 찾기와 같다: 자리가 비었거나 관리 전용
     * 계정({@link ApprovalRouting#leadVacant}), 또는 팀장이 오늘 휴직 중이라 {@code vacantTopDepartments} 에 든 부서.
     */
    private static boolean vacantTop(Department d, Set<Long> vacantTopIds) {
        return d.getParent() == null && (ApprovalRouting.leadVacant(d) || vacantTopIds.contains(d.getId()));
    }

    /**
     * 내가 맡은 부서(하위 제외): 부서장으로 지정된 부서. 자동 승인 설정은 이 부서마다 있다.
     * 시스템 관리자(관리 전용 계정)는 부서장이 아니어도 소속 부서를 팀장처럼 맡는다(팀원 현황·설정, 2026-10-22 사용자 요청).
     * 관리 전용 계정은 팀원 목록에는 들지 않는다(readMembers·readColleagues 에서 뺌).
     */
    private List<Department> ledDepartments(Long callerId) {
        List<Department> led = departmentRepository.findByLeadId(callerId).stream().filter(Objects::nonNull).toList();
        Employee caller = employeeService.getEntity(callerId);
        Department own = caller != null && caller.isSystemAccount() ? caller.getDepartment() : null;
        if (own == null || led.stream().anyMatch(d -> d.getId().equals(own.getId()))) {
            return led;
        }
        List<Department> withOwn = new ArrayList<>(led);
        withOwn.add(own);
        return withOwn;
    }
}
