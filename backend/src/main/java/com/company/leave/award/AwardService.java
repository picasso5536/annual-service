package com.company.leave.award;

import com.company.leave.audit.AuditService;
import com.company.leave.award.domain.AwardItem;
import com.company.leave.award.domain.AwardStatus;
import com.company.leave.award.domain.LeaveAward;
import com.company.leave.award.dto.AwardDtos;
import com.company.leave.award.repository.AwardItemRepository;
import com.company.leave.award.repository.LeaveAwardRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 일반 포상휴가(2026-10-23 사용자 요구·결정, docs/decisions/2026-10-23-general-award-leave.md).
 * <ul>
 *   <li>항목(이름·설명·일수)은 인사관리자가 정한다. 직원은 항목을 골라 신청하고, 인사관리자·시스템 관리자가 결재한다
 *       (팀장 결재함에는 나오지 않는다). 자동 승인 스위치가 켜져 있으면 신청과 함께 승인한다.</li>
 *   <li>인사관리자는 신청 없이 여러 명에게 한 번에 지급할 수 있다(관리 전용 계정·퇴사자 제외, 한 번에 200명까지).</li>
 *   <li>승인·지급되면 그날이 속한 연차 기간의 잔액 {@code awarded} 에 일수를 더한다. 휴가를 쓰는 신청이 아니다.
 *       기간이 끝나면 남은 연차와 함께 소멸한다(이월 없음, {@code LeaveGrantService} 의 기간 정리).</li>
 *   <li>회수는 승인 상태이고 더한 기간이 아직 지금 기간일 때만(끝난 기간은 이미 정리됨). 이미 써서 모자라면 잔여가
 *       마이너스가 되는 것을 그대로 허용한다(다음 기간에서 갚는다).</li>
 *   <li>인사관리자 본인 건도 본인이 승인·지급할 수 있다. 이벤트 로그에 "본인 승인·본인 지급"을 따로 남긴다.</li>
 * </ul>
 * 잔액을 바꾸는 처리는 휴가 신청·승인과 같은 직원 잠금({@link LeaveRequestRepository#lockEmployee})을 잡는다.
 */
@Service
public class AwardService {

    private static final BigDecimal HALF = new BigDecimal("0.5");
    /** 이벤트 로그 대상(경로 /api/awards 와 같다) */
    static final String AUDIT_RESOURCE = "awards";

    private final AwardItemRepository itemRepository;
    private final LeaveAwardRepository awardRepository;
    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository requestRepository;
    private final LeaveBalanceService balanceService;
    private final LeavePeriodCalculator periods;
    private final PolicyService policyService;
    private final AwardMessenger messenger;
    private final AuditService auditService;
    private final Clock clock;

    @Autowired
    public AwardService(AwardItemRepository itemRepository, LeaveAwardRepository awardRepository,
                        EmployeeRepository employeeRepository, LeaveRequestRepository requestRepository,
                        LeaveBalanceService balanceService, LeavePeriodCalculator periods,
                        PolicyService policyService, AwardMessenger messenger, AuditService auditService) {
        this(itemRepository, awardRepository, employeeRepository, requestRepository, balanceService, periods,
                policyService, messenger, auditService, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public AwardService(AwardItemRepository itemRepository, LeaveAwardRepository awardRepository,
                        EmployeeRepository employeeRepository, LeaveRequestRepository requestRepository,
                        LeaveBalanceService balanceService, LeavePeriodCalculator periods,
                        PolicyService policyService, AwardMessenger messenger, AuditService auditService,
                        Clock clock) {
        this.itemRepository = itemRepository;
        this.awardRepository = awardRepository;
        this.employeeRepository = employeeRepository;
        this.requestRepository = requestRepository;
        this.balanceService = balanceService;
        this.periods = periods;
        this.policyService = policyService;
        this.messenger = messenger;
        this.auditService = auditService;
        this.clock = clock;
    }

    // --- 항목 ---

    @Transactional(readOnly = true)
    public List<AwardDtos.Item> items() {
        return itemRepository.findAllByOrderBySortOrderAscIdAsc().stream().map(AwardDtos.Item::from).toList();
    }

    @Transactional
    public AwardDtos.Item createItem(AwardDtos.ItemRequest req) {
        checkDays(req.days());
        int order = req.sortOrder() != null ? req.sortOrder() : (int) itemRepository.count();
        return AwardDtos.Item.from(itemRepository.save(
                new AwardItem(req.name().trim(), blankToNull(req.description()), req.days(), order)));
    }

    @Transactional
    public AwardDtos.Item updateItem(Long id, AwardDtos.ItemRequest req) {
        checkDays(req.days());
        AwardItem item = item(id);
        item.update(req.name().trim(), blankToNull(req.description()), req.days(),
                req.sortOrder() != null ? req.sortOrder() : item.getSortOrder());
        return AwardDtos.Item.from(item);
    }

    /** 지워도 이미 있는 신청·지급 기록은 이름·설명·일수 스냅샷으로 남는다(결재 대기 신청도 그 값으로 결재한다). */
    @Transactional
    public void deleteItem(Long id) {
        itemRepository.delete(item(id));
    }

    // --- 자동 승인 스위치 ---

    @Transactional(readOnly = true)
    public AwardDtos.Settings settings() {
        return new AwardDtos.Settings(policyService.getActivePolicy().isAwardAutoApprove());
    }

    @Transactional
    public AwardDtos.Settings updateSettings(AwardDtos.Settings req) {
        policyService.getActivePolicy().changeAwardAutoApprove(req.autoApprove());
        return req;
    }

    // --- 직원 신청 ---

    /**
     * 항목을 골라 신청한다. 퇴사자는 신청할 수 없다. 자동 승인이 켜져 있으면 신청과 함께 승인하고(결재자 없이),
     * 꺼져 있으면 인사관리자들에게 결재를 요청한다.
     */
    @Transactional
    public AwardDtos.Award apply(Long employeeId, AwardDtos.ApplyRequest req) {
        lockEmployee(employeeId);
        Employee employee = employee(employeeId);
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "퇴사한 직원은 포상을 신청할 수 없습니다.");
        }
        LeaveAward award = awardRepository.save(LeaveAward.request(employee, item(req.itemId()),
                blankToNull(req.reason())));
        if (policyService.getActivePolicy().isAwardAutoApprove()) {
            award.approve(null, clock.instant(), addToCurrentPeriod(employee, award.getDays()));
            messenger.autoApproved(award, hrs(), expiry(employee, award.getAppliedYear()));
            auditAfterCommit("auto_approve", award, "포상 자동 승인: " + describe(award));
        } else {
            messenger.requested(award, hrs());
        }
        return AwardDtos.Award.from(award);
    }

    @Transactional(readOnly = true)
    public List<AwardDtos.Award> mine(Long employeeId) {
        return awardRepository.findByEmployeeIdOrderByCreatedAtDescIdDesc(employeeId).stream()
                .map(AwardDtos.Award::from).toList();
    }

    /** 결재 대기인 본인 신청을 철회한다. 남의 신청은 403. */
    @Transactional
    public AwardDtos.Award withdraw(Long id, Long employeeId) {
        LeaveAward award = award(id);
        if (!award.getEmployee().getId().equals(employeeId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "본인 신청만 철회할 수 있습니다.");
        }
        lockEmployee(employeeId);
        requireCurrent(award, AwardStatus.PENDING);
        award.withdraw();
        messenger.withdrawn(award, hrs());
        return AwardDtos.Award.from(award);
    }

    // --- 인사관리자 ---

    /** 포상 기록(신청·지급) 목록. 승인 건에는 회수할 수 있는지와 더한 기간의 지금 잔여를 함께 준다. */
    @Transactional(readOnly = true)
    public List<AwardDtos.Award> list(Collection<AwardStatus> statuses) {
        Set<AwardStatus> wanted = statuses == null || statuses.isEmpty()
                ? EnumSet.allOf(AwardStatus.class) : EnumSet.copyOf(statuses);
        LeavePolicy policy = policyService.getActivePolicy();
        return awardRepository.findByStatusInOrderByCreatedAtDescIdDesc(wanted).stream()
                .map(a -> {
                    if (a.getStatus() != AwardStatus.APPROVED || a.getAppliedYear() == null) {
                        return AwardDtos.Award.from(a);
                    }
                    BigDecimal remaining = balanceService.find(a.getEmployee().getId(), a.getAppliedYear())
                            .map(LeaveBalance::remaining).orElse(BigDecimal.ZERO);
                    return AwardDtos.Award.from(a, revocable(a, policy), remaining);
                })
                .toList();
    }

    @Transactional
    public AwardDtos.Award approve(Long id, Long hrId) {
        LeaveAward award = award(id);
        lockEmployee(award.getEmployee().getId());
        requireCurrent(award, AwardStatus.PENDING);
        Employee employee = award.getEmployee();
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.CONFLICT, "퇴사한 직원의 포상은 승인할 수 없습니다. 반려해 주세요.");
        }
        Employee hr = employee(hrId);
        award.approve(hr, clock.instant(), addToCurrentPeriod(employee, award.getDays()));
        messenger.approved(award, hr, expiry(employee, award.getAppliedYear()));
        if (hr.getId().equals(employee.getId())) {
            auditAfterCommit("self_approve", award, "포상 본인 승인: " + describe(award));
        }
        return AwardDtos.Award.from(award);
    }

    @Transactional
    public AwardDtos.Award reject(Long id, Long hrId, String reason) {
        LeaveAward award = award(id);
        lockEmployee(award.getEmployee().getId());
        requireCurrent(award, AwardStatus.PENDING);
        Employee hr = employee(hrId);
        String trimmed = blankToNull(reason);
        award.reject(hr, clock.instant(), trimmed);
        messenger.rejected(award, hr, trimmed);
        return AwardDtos.Award.from(award);
    }

    /**
     * 신청 없이 여러 명에게 한 번에 지급한다. 하나라도 대상이 아니면(퇴사자·관리 전용 계정·없는 직원) 아무에게도 주지 않는다.
     * 직원 잠금은 id 순으로 잡는다(두 지급이 서로 기다리다 멈추지 않게).
     */
    @Transactional
    public List<AwardDtos.Award> grant(Long hrId, AwardDtos.GrantRequest req) {
        AwardItem item = item(req.itemId());
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(req.employeeIds()));
        if (ids.size() > AwardDtos.MAX_GRANT_EMPLOYEES) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "한 번에 " + AwardDtos.MAX_GRANT_EMPLOYEES + "명까지 지급할 수 있습니다.");
        }
        Map<Long, Employee> byId = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity()));
        for (Long id : ids) {
            Employee e = byId.get(id);
            if (e == null) {
                throw new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND);
            }
            if (e.isSystemAccount()) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "관리 전용 계정은 포상 지급 대상이 아닙니다.");
            }
            if (e.getStatus() == EmployeeStatus.RESIGNED) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "퇴사한 직원에게는 지급할 수 없습니다: " + e.getName());
            }
        }
        Employee hr = employee(hrId);
        String reason = blankToNull(req.reason());
        List<AwardDtos.Award> granted = new ArrayList<>();
        for (Long id : ids.stream().sorted().toList()) {
            lockEmployee(id);
            Employee e = byId.get(id);
            int year = addToCurrentPeriod(e, item.getDays());
            LeaveAward award = awardRepository.save(LeaveAward.grant(e, item, reason, hr, clock.instant(), year));
            messenger.granted(award, hr, expiry(e, year));
            if (hr.getId().equals(e.getId())) {
                auditAfterCommit("self_grant", award, "포상 본인 지급: " + describe(award));
            }
            granted.add(AwardDtos.Award.from(award));
        }
        return granted;
    }

    /**
     * 승인·지급한 포상을 회수한다(사유 필수). 더한 기간이 이미 끝났으면 막는다: 그 기간은 정리되어 남은 포상이 소멸했고,
     * 지난 기간에서 빼면 다음 기간의 갚을 몫으로 넘어간다(2026-10-23 사용자 결정 "지금 기간만 회수").
     * 이미 써서 모자라면 잔여가 마이너스가 되는 것을 그대로 허용한다(화면이 미리 경고).
     */
    @Transactional
    public AwardDtos.Award revoke(Long id, Long hrId, String reason) {
        LeaveAward award = award(id);
        Employee employee = award.getEmployee();
        lockEmployee(employee.getId());
        requireCurrent(award, AwardStatus.APPROVED);
        if (!revocable(award, policyService.getActivePolicy())) {
            throw new BusinessException(ErrorCode.CONFLICT, NOT_REVOCABLE);
        }
        Employee hr = employee(hrId);
        LeaveBalance balance = balanceService.getOrCreate(employee.getId(), award.getAppliedYear());
        balance.revokeAwarded(award.getDays());
        award.revoke(hr, clock.instant(), reason.trim());
        messenger.revoked(award, hr, reason.trim(), balance.remaining());
        return AwardDtos.Award.from(award, false, balance.remaining());
    }

    /** 기간이 끝난 포상 회수 */
    static final String NOT_REVOCABLE = "포상을 더한 연차 기간이 끝나 남은 연차와 함께 소멸했습니다. 지난 기간의 포상은 회수할 수 없습니다.";

    // --- 내부 ---

    /** 오늘이 속한 연차 기간 잔액에 더하고 그 기간을 돌려준다. */
    private int addToCurrentPeriod(Employee employee, BigDecimal days) {
        int year = periods.yearOf(employee.getHireDate(), LocalDate.now(clock), policyService.getActivePolicy());
        balanceService.getOrCreate(employee.getId(), year).addAwarded(days);
        return year;
    }

    /** 포상 사용 기한: 더한 연차 기간의 마지막 날(다음 기산일 전날). 지나면 남은 연차와 함께 소멸한다. */
    private LocalDate expiry(Employee employee, int year) {
        return periods.period(employee.getHireDate(), year, policyService.getActivePolicy()).end();
    }

    /** 승인 상태이고 더한 기간이 아직 지금 기간이면 회수할 수 있다. */
    private boolean revocable(LeaveAward a, LeavePolicy policy) {
        return a.getStatus() == AwardStatus.APPROVED && a.getAppliedYear() != null
                && a.getAppliedYear() >= periods.yearOf(a.getEmployee().getHireDate(), LocalDate.now(clock), policy);
    }

    /** 잠금을 기다리는 동안 다른 사람이 먼저 처리했으면 막는다(엔티티의 @Version 도 함께 지킨다). */
    private void requireCurrent(LeaveAward award, AwardStatus expected) {
        if (awardRepository.findCurrentStatus(award.getId()).orElse(null) != expected
                || award.getStatus() != expected) {
            throw new BusinessException(ErrorCode.CONFLICT, LeaveAward.ALREADY_HANDLED);
        }
    }

    private void lockEmployee(Long employeeId) {
        requestRepository.lockEmployee(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS, Long.hashCode(employeeId));
    }

    /** 결재 요청·안내를 받을 재직 중인 인사관리자·시스템 관리자 */
    private List<Employee> hrs() {
        return employeeRepository.findAllById(employeeRepository.findIdsByAnyRoleAndStatus(
                EnumSet.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN), EmployeeStatus.ACTIVE));
    }

    private static void checkDays(BigDecimal days) {
        if (days.remainder(HALF).signum() != 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "포상 일수는 0.5일 단위로 정해 주세요.");
        }
    }

    private AwardItem item(Long id) {
        return itemRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "포상 항목을 찾을 수 없습니다."));
    }

    private LeaveAward award(Long id) {
        return awardRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "포상 기록을 찾을 수 없습니다."));
    }

    private Employee employee(Long id) {
        return employeeRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    /** 이벤트 로그 내용: "홍길동 · 프로젝트 완성 2일" */
    private static String describe(LeaveAward a) {
        return a.getEmployee().getName() + " · " + a.getItemName() + " " + AwardMessenger.days(a.getDays());
    }

    /** 요청 하나의 기록(AuditAspect)과 별도로 남기는 기록: 커밋된 뒤에만 */
    private void auditAfterCommit(String action, LeaveAward award, String detail) {
        String id = String.valueOf(award.getId());
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            auditService.record(action, AUDIT_RESOURCE, id, detail, true);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                auditService.record(action, AUDIT_RESOURCE, id, detail, true);
            }
        });
    }
}
