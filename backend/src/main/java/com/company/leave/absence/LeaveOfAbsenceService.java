package com.company.leave.absence;

import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.absence.repository.AbsenceTypeRepository;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.audit.AuditRequestLine;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.text.KoreanParticles;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.leave.ApprovalRouting;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AutoApproval;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.repository.LeaveRequestRepository;
import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 휴직 신청·결재·직접 등록·기간 변경(조기 복직·연장)·취소(docs/decisions/2026-11-17-leave-of-absence.md 결정 3~6).
 * <ul>
 *   <li>신청·결재·자동 승인은 연차와 똑같다(결정 3). 결재자·본인 결재·자동 승인·알림 받을 결재자는 휴가와 같은
 *       {@link ApprovalRouting} 이 정한다.</li>
 *   <li>사원은 오늘부터 신청하고, 결재 대기일 때만 철회한다. 사유는 종류가 "사유 필수"일 때만 필수다.</li>
 *   <li>인사관리자 직접 등록은 결재 없이 바로 확정된다. 지난 날짜도 되지만 입사일 전은 안 된다(결정 4).</li>
 *   <li>기간 변경(종료일 앞당기기 = 조기 복직, 늘리기 = 연장)과 취소는 인사관리자만 한다(결정 5). 연장은 횟수 제한 없이
 *       인사관리자 재량이지만, 늘린 뒤 전체 기간이 지금 종류의 최대 기간을 넘을 수는 없다(2026-11-19 사용자 결정).</li>
 *   <li>한 사람의 결재 대기·확정 휴직끼리 겹칠 수 없다. 맞닿는 것은 된다(결정 6). 같은 직원의 신청·등록·승인은 휴가와 같은
 *       직원 잠금({@link LeaveRequestRepository#lockEmployee})을 잡은 뒤 겹침을 센다(동시에 두 건이 함께 통과하지 못하게).</li>
 *   <li>최대 기간은 한 번 신청의 상한이다: 일 N 이면 달력일 N일, 개월 N 이면 시작일부터 N개월({@link #maxEndOf}).
 *       최대 기간을 비운 종류도, 종류와 상관없는 한 건도 10년까지이고, 시작일은 오늘부터 10년 안이다(2026-11-20 사용자
 *       결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안, {@link #typeMaxEnd}, {@link #requireStartWithinLimit}).</li>
 * </ul>
 * 사유·반려 사유·취소 사유는 본인·결재할 수 있는 사람·인사관리자에게만 보인다.
 */
@Service
public class LeaveOfAbsenceService {

    private static final Logger log = LoggerFactory.getLogger(LeaveOfAbsenceService.class);
    /** 이벤트 로그 대상(경로 /api/absences 와 같다) */
    static final String AUDIT_RESOURCE = "absences";

    /** 휴직 목록 정렬: 마지막으로 바뀐 때 최신순, 같으면 id 큰 순(휴가 목록 LeaveRequestSearch.LATEST_ACTIVITY_FIRST 와 같다) */
    static final Sort LATEST_ACTIVITY_FIRST = Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"));
    static final String NO_APPROVER_WARNING = "결재할 팀장이나 인사관리자가 없습니다. 관리자에게 문의하세요.";
    /**
     * 한 건 휴직의 절대 상한(년). {@link #requireWithinAbsoluteMax}. 2026-11-19 점검 H 에서 10년으로 두었고, 종류에 정할 수
     * 있는 최대(개월 120, {@link AbsenceMaxUnit#MONTHS})와 같다(2026-11-20 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터
     * 10년 안. 같은 날 잠시 100년으로 넓혔다가 되돌렸다).
     */
    static final int MAX_SPAN_YEARS = 10;
    static final String MAX_SPAN_MESSAGE = "휴직은 한 번에 최대 " + MAX_SPAN_YEARS + "년까지 신청·등록할 수 있습니다.";
    /** 최대 기간을 비운 종류의 한 번 신청 상한(년, 2026-11-20 사용자 결정). {@link #typeMaxEnd} */
    static final int DEFAULT_MAX_YEARS = 10;
    /**
     * 휴직 시작일의 위쪽 끝: 오늘(한국 시각, {@link #clock})부터 이 햇수 뒤까지({@link #requireStartWithinLimit}). 2026-11-20
     * 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안. 겹치지 않는 하루짜리 결재 대기 휴직을 9999년까지 끝없이
     * 신청해 결재자에게 알림·메일을 계속 보내지 못하게 한다.
     */
    static final int MAX_START_YEARS = 10;
    /** 휴직 날짜로 받는 마지막 해(2026-11-20 점검 L1: +999999995년 같은 날짜가 날짜 계산을 넘쳐 500 이었다) */
    static final int MAX_DATE_YEAR = 9999;
    static final String MAX_DATE_MESSAGE = "휴직 날짜는 " + MAX_DATE_YEAR + "-12-31까지 입력할 수 있습니다.";

    private final LeaveOfAbsenceRepository repository;
    private final AbsenceTypeRepository typeRepository;
    private final EmployeeService employeeService;
    private final LeaveRequestRepository requestRepository;
    private final ApprovalRouting routing;
    private final AbsenceMessenger messenger;
    private final AuditService auditService;
    /** 오늘을 덮는 휴직이 확정되면 그 직원의 로그인을 끊는다(휴직 결정 7). null 이면 끊지 않는다(테스트용) */
    private final SessionTerminator sessionTerminator;
    /** "오늘"을 정하는 시계(운영은 한국 시각, 테스트는 고정 시계) */
    private final Clock clock;
    /**
     * 휴직이 확정·연장될 때 겹치는 휴가를 반려·취소하고 미리 보여 준다(휴직 결정 7, 5단계). null 이면 휴가를 건드리지 않고
     * 미리보기도 비어 있다(휴가와 상관없는 테스트용)
     */
    private final LeaveRequestService leaveRequestService;
    /**
     * 확정·기간 변경·취소 뒤 연차 다시 계산과 연차 영향 미리보기(휴직 결정 8, 6단계). null 이면 연차를 건드리지 않고
     * 미리보기의 연차 영향도 비어 있다(연차와 상관없는 테스트용)
     */
    private final AbsenceAccrualEffects accrualEffects;

    @Autowired
    public LeaveOfAbsenceService(LeaveOfAbsenceRepository repository, AbsenceTypeRepository typeRepository,
                                 EmployeeService employeeService, LeaveRequestRepository requestRepository,
                                 ApprovalRouting routing, AbsenceMessenger messenger, AuditService auditService,
                                 SessionTerminator sessionTerminator, LeaveRequestService leaveRequestService,
                                 AbsenceAccrualEffects accrualEffects) {
        this(repository, typeRepository, employeeService, requestRepository, routing, messenger, auditService,
                sessionTerminator, Clock.system(ZoneId.of("Asia/Seoul")), leaveRequestService, accrualEffects);
    }

    /** 로그인을 끊지 않는 서비스(세션과 상관없는 테스트용) */
    public LeaveOfAbsenceService(LeaveOfAbsenceRepository repository, AbsenceTypeRepository typeRepository,
                                 EmployeeService employeeService, LeaveRequestRepository requestRepository,
                                 ApprovalRouting routing, AbsenceMessenger messenger, AuditService auditService,
                                 Clock clock) {
        this(repository, typeRepository, employeeService, requestRepository, routing, messenger, auditService,
                null, clock);
    }

    /** 겹치는 휴가를 건드리지 않는 서비스(휴가와 상관없는 테스트용) */
    public LeaveOfAbsenceService(LeaveOfAbsenceRepository repository, AbsenceTypeRepository typeRepository,
                                 EmployeeService employeeService, LeaveRequestRepository requestRepository,
                                 ApprovalRouting routing, AbsenceMessenger messenger, AuditService auditService,
                                 SessionTerminator sessionTerminator, Clock clock) {
        this(repository, typeRepository, employeeService, requestRepository, routing, messenger, auditService,
                sessionTerminator, clock, null);
    }

    public LeaveOfAbsenceService(LeaveOfAbsenceRepository repository, AbsenceTypeRepository typeRepository,
                                 EmployeeService employeeService, LeaveRequestRepository requestRepository,
                                 ApprovalRouting routing, AbsenceMessenger messenger, AuditService auditService,
                                 SessionTerminator sessionTerminator, Clock clock,
                                 LeaveRequestService leaveRequestService) {
        this(repository, typeRepository, employeeService, requestRepository, routing, messenger, auditService,
                sessionTerminator, clock, leaveRequestService, null);
    }

    public LeaveOfAbsenceService(LeaveOfAbsenceRepository repository, AbsenceTypeRepository typeRepository,
                                 EmployeeService employeeService, LeaveRequestRepository requestRepository,
                                 ApprovalRouting routing, AbsenceMessenger messenger, AuditService auditService,
                                 SessionTerminator sessionTerminator, Clock clock,
                                 LeaveRequestService leaveRequestService, AbsenceAccrualEffects accrualEffects) {
        this.leaveRequestService = leaveRequestService;
        this.accrualEffects = accrualEffects;
        this.repository = repository;
        this.typeRepository = typeRepository;
        this.employeeService = employeeService;
        this.requestRepository = requestRepository;
        this.routing = routing;
        this.messenger = messenger;
        this.auditService = auditService;
        this.sessionTerminator = sessionTerminator;
        this.clock = clock;
    }

    /** 휴직 기간(양 끝 포함). 확정 기간이 바뀔 때 바뀌기 전 기간을 넘기는 데 쓴다 */
    public record Range(LocalDate start, LocalDate end) {
        static Range of(LeaveOfAbsence a) {
            return new Range(a.getStartDate(), a.getEndDate());
        }
    }

    // --- 사원 ---

    /**
     * 사원 신청. 본인만 한다. 부서 자동 승인·본인 결재면 신청과 함께 승인하고, 아니면 결재 대기로 두고 결재자에게 알린다.
     */
    @Transactional
    public AbsenceDtos.Absence apply(Long employeeId, AbsenceDtos.Apply req) {
        lockEmployee(employeeId);
        Employee employee = employeeService.getEntity(employeeId);
        requireEligibleEmployee(employee, "신청할");
        AbsenceType type = type(req.typeId());
        String reason = checkRequest(employee, type, req.startDate(), req.endDate(), req.reason(), false);
        requireNoOverlap(employee, req.startDate(), req.endDate(), AbsenceStatus.ACTIVE, null);

        LeaveOfAbsence absence = repository.save(
                LeaveOfAbsence.request(employee, type, req.startDate(), req.endDate(), reason));
        AutoApproval auto = routing.autoApprovalOf(employee);
        if (auto.requests()) {
            absence.approve(auto.approver(), clock.instant(), true);
            messenger.autoApproved(absence, auto.label(), routing.approversToNotify(employee));
            auditAfterCommit("auto_approve", absence, "휴직 자동 승인(" + auto.label() + "): " + describe(absence));
            onConfirmedRangeChanged(absence, null, auto.approver());
            return AbsenceDtos.Absence.from(absence, true);
        }
        List<Employee> approvers = routing.approversToNotify(employee);
        String warning = null;
        if (approvers.isEmpty() && !routing.canSelfApprove(employee)) {
            warning = NO_APPROVER_WARNING;
            log.warn("휴직 신청 id={}, employeeId={}: 결재자 없음", absence.getId(), employee.getId());
            messenger.noApprover(absence, warning);
        }
        messenger.requested(absence, approvers, routing.routeText(employee));
        return AbsenceDtos.Absence.from(absence, true).withWarning(warning);
    }

    /** 결재 대기인 본인 신청을 철회한다. 남의 신청은 403. */
    @Transactional
    public AbsenceDtos.Absence withdraw(Long id, Long employeeId) {
        LeaveOfAbsence absence = absence(id);
        if (!absence.getEmployee().getId().equals(employeeId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "본인 신청만 철회할 수 있습니다.");
        }
        lockEmployee(employeeId);
        requireCurrent(absence, AbsenceStatus.PENDING);
        absence.withdraw();
        messenger.withdrawn(absence, routing.approversToNotify(absence.getEmployee()));
        return AbsenceDtos.Absence.from(absence, true);
    }

    /** 내 휴직 기록(시작일 최신순) */
    @Transactional(readOnly = true)
    public List<AbsenceDtos.Absence> mine(Long employeeId) {
        return repository.findByEmployeeIdOrderByStartDateDescIdDesc(employeeId).stream()
                .map(a -> AbsenceDtos.Absence.from(a, true)).toList();
    }

    // --- 결재 ---

    /**
     * 이 사람이 결재할 결재 대기 휴직(신청 최신순). 휴가 결재함과 같은 기준: 인사관리자·시스템 관리자는 전부, 팀장은 맡은 직원,
     * 본인 신청은 본인 결재 대상(최상위 부서 팀장·인사관리자)일 때만.
     */
    @Transactional(readOnly = true)
    public List<AbsenceDtos.Absence> pending(Long approverId) {
        return queue(employeeService.getEntity(approverId)).stream()
                .map(a -> withYearTotal(a, AbsenceDtos.Absence.from(a, true))).toList();
    }

    /** 결재함 "대기 N"에 더할 휴직 결재 대기 수({@link #pending} 과 같은 기준) */
    @Transactional(readOnly = true)
    public long pendingCount(Long approverId) {
        return queue(employeeService.getEntity(approverId)).size();
    }

    /**
     * 승인. 결재할 수 있는 사람만, 결재 대기만. 승인 직전에 기간 규칙(입사일·종류의 최대 기간(비었으면 10년)·한 건 10년·시작일은 오늘부터 10년 안, 지난 날짜는 됨,
     * {@link #checkPeriod})과 확정 휴직과의 겹침을 다시 본다.
     */
    @Transactional
    public AbsenceDtos.Absence approve(Long id, Long approverId) {
        LeaveOfAbsence absence = absence(id);
        Employee employee = absence.getEmployee();
        lockEmployee(employee.getId());
        requireCurrent(absence, AbsenceStatus.PENDING);
        Employee approver = employeeService.getEntity(approverId);
        requireDecider(approver, absence);
        // 결재 대기 중에 퇴사 처리된 직원의 휴직은 승인하지 않는다(휴가·포상 승인과 같은 규칙). 반려는 된다
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.CONFLICT, "퇴사한 직원의 휴직은 승인할 수 없습니다. 반려해 주세요.");
        }
        // 신청 뒤 입사일·종류의 최대 기간이 바뀌었을 수 있어 기간 규칙을 다시 본다(2026-11-19 점검). 늦은 승인은 된다
        checkPeriod(employee, absence.getType(), absence.getStartDate(), absence.getEndDate(), true);
        requireNoOverlap(employee, absence.getStartDate(), absence.getEndDate(), EnumSet.of(AbsenceStatus.APPROVED),
                absence.getId());
        absence.approve(approver, clock.instant(), false);
        messenger.approved(absence, approver);
        if (approver.getId().equals(employee.getId())) {
            // 이 줄이 요청의 결과를 다 적으므로 같은 요청의 "휴직 승인" 줄은 따로 남기지 않는다(강제 취소와 같다)
            auditAfterCommit("self_approve", absence, "휴직 자가 승인: " + describe(absence), true);
        }
        onConfirmedRangeChanged(absence, null, approver);
        return AbsenceDtos.Absence.from(absence, true);
    }

    /** 반려(사유 필수). 승인과 같은 결재 권한. */
    @Transactional
    public AbsenceDtos.Absence reject(Long id, Long approverId, String reason) {
        String trimmed = requireText(reason, "반려 사유를 입력해 주세요.");
        LeaveOfAbsence absence = absence(id);
        lockEmployee(absence.getEmployee().getId());
        requireCurrent(absence, AbsenceStatus.PENDING);
        Employee approver = employeeService.getEntity(approverId);
        requireDecider(approver, absence);
        absence.reject(approver, clock.instant(), trimmed);
        messenger.rejected(absence, approver, trimmed);
        return AbsenceDtos.Absence.from(absence, true);
    }

    // --- 인사관리자 ---

    /**
     * 휴직 기록 목록. 마지막으로 바뀐 때 최신순({@link #LATEST_ACTIVITY_FIRST}). 보는 범위는 결재함 "휴가 목록"과 같다: 인사관리자·시스템 관리자는 전 직원, 팀장은 맡은 직원
     * ({@link ApprovalRouting#subordinateEmployeeIds}, 결재 범위와 같은 판단), 맡은 부서가 없으면 빈 목록.
     * 팀장이 맡은 직원은 결재할 수 있는 사람이므로 사유도 보인다.
     *
     * @param callerId      보는 사람
     * @param statuses      고른 상태(비면 전부)
     * @param from          이날 이후까지 이어지는 휴직(종료일 ≥ from). null 이면 조건 없음
     * @param to            이날 이전에 시작한 휴직(시작일 ≤ to). null 이면 조건 없음
     * @param departmentIds 부서 트리에서 체크한 부서(그 부서 소속만, 휴가 목록과 같다). 비면 전부
     */
    @Transactional(readOnly = true)
    public Page<AbsenceDtos.Absence> list(Long callerId, Set<AbsenceStatus> statuses, LocalDate from, LocalDate to,
                                          Collection<Long> departmentIds, int page, int size) {
        Collection<Long> employeeIds = listScope(employeeService.getEntity(callerId), departmentIds);
        if (employeeIds != null && employeeIds.isEmpty()) {
            return Page.empty(PageRequest.of(page, size));
        }
        Specification<LeaveOfAbsence> spec = (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (statuses != null && !statuses.isEmpty()) {
                where.add(root.get("status").in(statuses));
            }
            if (from != null) {
                where.add(cb.greaterThanOrEqualTo(root.get("endDate"), from));
            }
            if (to != null) {
                where.add(cb.lessThanOrEqualTo(root.get("startDate"), to));
            }
            if (employeeIds != null) {
                where.add(root.get("employee").get("id").in(employeeIds));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
        // 휴가 목록과 같이 마지막으로 바뀐 때(신청·승인·반려·철회·기간 변경·취소) 최신순, 같으면 id 큰 순.
        // 정렬은 평문 칸으로만 한다(사유 등 암호문 칸으로 정렬하지 않는다)
        PageRequest pageable = PageRequest.of(page, size, LATEST_ACTIVITY_FIRST);
        return repository.findAll(spec, pageable).map(a -> withYearTotal(a, AbsenceDtos.Absence.from(a, true)));
    }

    /**
     * 목록에서 볼 수 있는 직원 ID. null 이면 조건 없음(인사관리자·시스템 관리자가 부서를 고르지 않음), 빈 집합이면 아무도 없음.
     * 팀장은 맡은 직원에서, 부서를 고르면 그 부서 소속과 겹치는 사람만 남긴다.
     */
    Collection<Long> listScope(Employee caller, Collection<Long> departmentIds) {
        Collection<Long> inDepartments = departmentIds == null || departmentIds.isEmpty()
                ? null : employeeService.employeeIdsInDepartments(departmentIds);
        if (routing.isHrApprover(caller)) {
            return inDepartments;
        }
        Set<Long> led = routing.subordinateEmployeeIds(caller);
        if (inDepartments == null) {
            return led;
        }
        return inDepartments.stream().filter(led::contains).collect(Collectors.toSet());
    }

    /**
     * 직접 등록: 결재 없이 바로 확정된다. 신청과 같은 규칙이되 지난 날짜도 된다(입사일 전은 안 됨).
     * 인사관리자가 자기 휴직을 등록하면 막지 않고 이벤트 로그에 따로 남긴다(휴가 본인 강제 등록과 같은 방식).
     */
    @Transactional
    public AbsenceDtos.Absence register(Long hrId, AbsenceDtos.Register req) {
        Employee hr = requireHr(hrId, "휴직 등록은 인사관리자만 할 수 있습니다.");
        lockEmployee(req.employeeId());
        Employee employee = employeeService.getEntity(req.employeeId());
        requireEligibleEmployee(employee, "등록할");
        AbsenceType type = type(req.typeId());
        String reason = checkRequest(employee, type, req.startDate(), req.endDate(), req.reason(), true);
        requireNoOverlap(employee, req.startDate(), req.endDate(), AbsenceStatus.ACTIVE, null);

        LeaveOfAbsence absence = repository.save(LeaveOfAbsence.register(employee, type, req.startDate(),
                req.endDate(), reason, hr, clock.instant()));
        messenger.registered(absence, hr);
        if (hr.getId().equals(employee.getId())) {
            auditAfterCommit("self_register_absence", absence, "본인 휴직 직접 등록: " + describe(absence));
        }
        onConfirmedRangeChanged(absence, null, hr);
        return AbsenceDtos.Absence.from(absence, true);
    }

    /**
     * 기간 변경: 확정된 휴직의 종료일을 바꾼다(인사관리자만, 2026-11-19 사용자 결정).
     * <ul>
     *   <li>앞당기기(조기 복직): 새 종료일은 시작일 이상.</li>
     *   <li>늘리기(연장): 횟수 제한은 없지만 시작일부터 새 종료일까지가 <b>지금</b> 종류의 최대 기간({@link #typeMaxEnd}, 신청과
     *       같은 계산, 비었으면 10년)을 넘을 수 없다. 종류가 지워졌으면 한 건 10년만 본다. 늘어난 날이 이 직원의 다른 결재 대기·확정 휴직과 겹치면
     *       막는다(맞닿는 것은 된다). 다른 쓰기처럼 직원 잠금을 먼저 잡는다.</li>
     *   <li>지금 종료일과 같으면 막는다.</li>
     * </ul>
     *
     * @param auditNote 이벤트 로그 상세에 덧붙일 문구("홍길동 · 육아휴직 … · 종료일 A → B (연장)")를 받는다
     */
    @Transactional
    public AbsenceDtos.Absence changeEndDate(Long hrId, Long id, LocalDate newEnd, Consumer<String> auditNote) {
        Employee hr = requireHr(hrId, "휴직 기간 변경은 인사관리자만 할 수 있습니다.");
        LeaveOfAbsence absence = absence(id);
        lockEmployee(absence.getEmployee().getId());
        requireCurrent(absence, AbsenceStatus.APPROVED);
        requireNotResigned(absence.getEmployee(), "기간을 바꿀");
        requireNewEnd(absence, newEnd);
        Range before = Range.of(absence);
        boolean extending = newEnd.isAfter(before.end());
        if (extending) {
            requireWithinTypeMax(absence, newEnd);
            requireNoOverlap(absence.getEmployee(), before.start(), newEnd, AbsenceStatus.ACTIVE, absence.getId());
        }
        absence.changeEndDate(newEnd);
        if (extending) {
            messenger.extended(absence, hr, before.end());
        } else {
            messenger.shortened(absence, hr, before.end());
        }
        auditNote.accept(describe(absence) + " · 종료일 " + before.end() + " → " + newEnd
                + (extending ? " (연장)" : " (조기 복직)"));
        onConfirmedRangeChanged(absence, before, hr);
        return AbsenceDtos.Absence.from(absence, true);
    }

    /** 확정된 휴직 취소(인사관리자만, 사유 필수). 결재 대기는 반려한다. */
    @Transactional
    public AbsenceDtos.Absence cancel(Long hrId, Long id, String reason) {
        Employee hr = requireHr(hrId, "휴직 취소는 인사관리자만 할 수 있습니다.");
        String trimmed = requireText(reason, "취소 사유를 입력해 주세요.");
        LeaveOfAbsence absence = absence(id);
        lockEmployee(absence.getEmployee().getId());
        requireCurrent(absence, AbsenceStatus.APPROVED);
        requireNotResigned(absence.getEmployee(), "취소할");
        Range before = Range.of(absence);
        absence.cancel(hr, clock.instant(), trimmed);
        messenger.cancelled(absence, hr, trimmed);
        onConfirmedRangeChanged(absence, before, hr);
        // 휴가 강제 취소와 같이 이 줄이 요청의 결과를 다 적으므로 요청 줄("확정된 휴직 취소")은 따로 남기지 않는다
        auditAfterCommit("force_cancel", absence, "강제 취소: " + describe(absence) + " / 사유: " + trimmed, true);
        return AbsenceDtos.Absence.from(absence, true);
    }

    // --- 확정 기간이 바뀔 때 ---

    /**
     * 휴직이 확정되거나(승인·자동 승인·직접 등록) 확정 기간이 바뀔 때(조기 복직·연장·취소) 한 번 부른다.
     * <ul>
     *   <li>4단계(휴직 중 로그인 막기, 결정 7): 확정된 휴직이 오늘을 덮으면(오늘 시작하는 승인, 지난 휴직을 오늘까지 연장 등)
     *       커밋된 뒤 그 직원의 모든 로그인을 끊는다. 열린 화면은 실시간 신호로 바로 로그인 화면으로 간다. 그 뒤의 요청은
     *       계정 상태 필터가 휴직 안내로 막는다. 오늘이 휴직 전이면 끊지 않는다(시작일부터 필터가 막는다).</li>
     *   <li>5단계(겹치는 휴가 처리, 결정 7): 새로 확정된 날({@link #newlyConfirmed}: 확정이면 휴직 전체, 연장이면 늘어난 날만)과
     *       겹치는 이 직원의 결재 대기 휴가는 반려, 오늘이나 그 뒤에 시작하는 승인·취소 요청 중 휴가는 강제 취소하고 연차를 돌려준다(오늘 전에 시작한 휴가는 그대로)
     *       ({@link LeaveRequestService#resolveAbsenceConflicts}). 같은 트랜잭션에서 로그인 끊기보다 먼저 한다. 조기 복직·취소는
     *       취소한 휴가를 되살리지 않는다.</li>
     *   <li>6단계(연차 다시 계산, 결정 8): "비율 차감" 휴직이 확정·변경·취소되면 바뀐 날(바뀌기 전 기간과 지금 확정 기간)에
     *       기대는 부여(그 날들이 속한 기간의 다음 기산일 연차, 입사 첫 기간이면 그 기간 월차)를 같은 트랜잭션에서 다시
     *       계산한다({@link AbsenceAccrualEffects#recalculate}). 아직 시작하지 않은 기간은 그 기간이 시작될 때 매일 부여가
     *       반영한다.</li>
     * </ul>
     *
     * @param absence 바뀐 뒤의 휴직(취소면 상태가 CANCELLED)
     * @param before  바뀌기 전 확정 기간. 새로 확정되면 null
     * @param actor   처리한 사람(결재자·인사관리자). 팀장 공석 설정의 자동 승인이면 null
     */
    private void onConfirmedRangeChanged(LeaveOfAbsence absence, Range before, Employee actor) {
        Range added = newlyConfirmed(absence, before);
        if (added != null && leaveRequestService != null) {
            leaveRequestService.resolveAbsenceConflicts(absence.getEmployee(), added.start(), added.end(),
                    absence.getStartDate(), absence.getEndDate(), absence.getTypeName(), actor);
        }
        if (absence.getStatus() == AbsenceStatus.APPROVED && covers(absence, LocalDate.now(clock))) {
            endSessionsAfterCommit(absence.getEmployee().getId());
        }
        if (accrualEffects != null) {
            accrualEffects.recalculate(absence, before != null ? before.start() : null,
                    before != null ? before.end() : null);
        }
    }

    /**
     * 이번에 새로 확정된 날: 새로 확정되면(before 가 null) 휴직 전체, 연장이면 늘어난 날(이전 종료일 다음 날 ~ 새 종료일).
     * 조기 복직·취소처럼 확정된 날이 줄거나 확정이 아니면 null.
     */
    static Range newlyConfirmed(LeaveOfAbsence absence, Range before) {
        if (absence.getStatus() != AbsenceStatus.APPROVED) {
            return null;
        }
        if (before == null) {
            return Range.of(absence);
        }
        return absence.getEndDate().isAfter(before.end())
                ? new Range(before.end().plusDays(1), absence.getEndDate()) : null;
    }

    // --- 겹치는 휴가 미리보기(휴직 결정 7) ---

    /**
     * 직접 등록 전 미리보기(인사관리자): 이 직원의 [start, end] 휴직이 등록되면 반려·취소될 휴가와 그대로 두는 휴가(이미 지난 휴가).
     * 등록과 같은 계산({@link LeaveRequestService#planAbsenceConflicts})이다.
     */
    @Transactional(readOnly = true)
    public AbsenceDtos.Impact registerImpact(Long hrId, Long employeeId, LocalDate start, LocalDate end,
                                             Long typeId) {
        requireHr(hrId, "휴직 등록은 인사관리자만 할 수 있습니다.");
        AbsenceType type = requireNewImpactRange(start, end, typeId);
        Employee employee = employeeService.getEntity(employeeId);
        return impact(employee, start, end, newAbsenceAccrual(employee, type, start, end));
    }

    /** 사원 신청 창의 미리보기: 내 [start, end] 휴직이 승인되면 반려·취소될 내 휴가와 연차 영향 */
    @Transactional(readOnly = true)
    public AbsenceDtos.Impact myImpact(Long employeeId, LocalDate start, LocalDate end, Long typeId) {
        AbsenceType type = requireNewImpactRange(start, end, typeId);
        Employee employee = employeeService.getEntity(employeeId);
        return impact(employee, start, end, newAbsenceAccrual(employee, type, start, end));
    }

    /**
     * 새 신청·직접 등록 미리보기의 기간 검사. 신청·등록과 같이 시작일은 오늘부터 10년 안이어야 한다
     * ({@link #requireStartWithinLimit}). 고른 종류가 있으면 그 종류로 신청할 수 있는 기간({@link #typeMaxEnd}: 종류의 최대
     * 기간, 비었으면 10년)도 계산 전에 본다(2026-11-20 점검 L1). 종류를 고르지 않았으면 연차를 계산하지 않으므로 절대 상한만
     * 본다. 기록된 휴직의 미리보기({@link #absenceImpact})에는 시작일 상한을 두지 않는다(이미 있는 기록이다).
     *
     * @return 고른 종류. 고르지 않았으면 null
     */
    private AbsenceType requireNewImpactRange(LocalDate start, LocalDate end, Long typeId) {
        requireImpactRange(start, end);
        requireStartWithinLimit(start);
        AbsenceType type = typeId == null ? null : type(typeId);
        // 신청·등록({@link #checkPeriod})과 같이 종류 상한을 먼저, 절대 상한을 뒤에 본다
        if (type != null) {
            requireWithinTypeMax(type, start, end);
        }
        // 미리보기도 계산 전에 한 건 절대 상한을 본다(2026-11-19 점검 H: 9999-12-31 종료일로 연도마다 계산하며 DB 연결을 붙잡았다)
        requireWithinAbsoluteMax(start, end);
        return type;
    }

    /**
     * 기록된 휴직의 미리보기.
     * <ul>
     *   <li>newEnd 가 없으면 승인 전(결재할 수 있는 사람만): 결재 대기 휴직 전체 기간. 결재 대기가 아니면 빈 결과</li>
     *   <li>newEnd 가 있으면 기간 변경 전(인사관리자만): 처리될 휴가는 연장이면 늘어난 날만, 앞당기기(조기 복직)면 없다.
     *       연차 영향은 앞당기기·연장 모두 보여 준다. 확정된 휴직이 아니거나 지금 종료일과 같으면 빈 결과</li>
     * </ul>
     * 연차 영향은 기록에 남은 종류 값(신청 때 출근 인정·비율 차감)으로 계산한다(휴직 결정 8).
     */
    @Transactional(readOnly = true)
    public AbsenceDtos.Impact absenceImpact(Long callerId, Long id, LocalDate newEnd) {
        LeaveOfAbsence absence = absence(id);
        if (newEnd == null) {
            requireDecider(employeeService.getEntity(callerId), absence);
            if (absence.getStatus() != AbsenceStatus.PENDING) {
                return AbsenceDtos.Impact.NONE;
            }
            return impact(absence.getEmployee(), absence.getStartDate(), absence.getEndDate(),
                    recordAccrual(absence, absence.getEndDate()));
        }
        requireHr(callerId, "휴직 기간 변경은 인사관리자만 할 수 있습니다.");
        if (absence.getStatus() == AbsenceStatus.APPROVED && newEnd.isAfter(absence.getEndDate())) {
            // 연장 미리보기는 연장과 같은 상한(지금 종류의 최대 기간(비었으면 10년), 그리고 한 건 10년)으로 계산 전에
            // 막는다(2026-11-20 점검 L1)
            requireWithinTypeMax(absence, newEnd);
        } else if (newEnd.isAfter(absence.getStartDate())) {
            // 기간 변경 미리보기도 계산 전에 한 건 절대 상한을 본다(2026-11-19 점검 H)
            requireWithinAbsoluteMax(absence.getStartDate(), newEnd);
        }
        if (absence.getStatus() != AbsenceStatus.APPROVED || newEnd.isEqual(absence.getEndDate())
                || newEnd.isBefore(absence.getStartDate())) {
            return AbsenceDtos.Impact.NONE;
        }
        AbsenceDtos.AccrualImpact accrual = recordAccrual(absence, newEnd);
        if (!newEnd.isAfter(absence.getEndDate())) {
            return AbsenceDtos.Impact.accrualOnly(accrual);
        }
        return impact(absence.getEmployee(), absence.getEndDate().plusDays(1), newEnd, accrual);
    }

    private AbsenceDtos.Impact impact(Employee employee, LocalDate start, LocalDate end,
                                      AbsenceDtos.AccrualImpact accrual) {
        if (leaveRequestService == null) {
            return AbsenceDtos.Impact.accrualOnly(accrual);
        }
        LeaveRequestService.AbsenceConflicts plan = leaveRequestService.planAbsenceConflicts(employee, start, end);
        if (plan.isEmpty() && plan.kept().isEmpty()) {
            return AbsenceDtos.Impact.accrualOnly(accrual);
        }
        return AbsenceDtos.Impact.from(plan, accrual);
    }

    /** 새 신청·직접 등록의 연차 영향: 고른 종류의 지금 값으로. 종류를 아직 고르지 않았으면 null */
    private AbsenceDtos.AccrualImpact newAbsenceAccrual(Employee employee, AbsenceType type, LocalDate start,
                                                       LocalDate end) {
        if (accrualEffects == null || type == null) {
            return null;
        }
        return accrualEffects.preview(employee, type.isCountsAsAttendance(), null, start, end);
    }

    /** 기록된 휴직이 [시작일, end] 로 확정되면의 연차 영향: 신청 때 남긴 종류 값으로 */
    private AbsenceDtos.AccrualImpact recordAccrual(LeaveOfAbsence absence, LocalDate end) {
        if (accrualEffects == null) {
            return null;
        }
        return accrualEffects.preview(absence.getEmployee(), absence.isCountsAsAttendance(), absence.getId(),
                absence.getStartDate(), end);
    }

    private static void requireImpactRange(LocalDate start, LocalDate end) {
        if (start == null || end == null) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직 시작일과 종료일을 입력해 주세요.");
        }
        if (end.isBefore(start)) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직 종료일은 시작일과 같거나 뒤여야 합니다.");
        }
        requireSupportedYear(end);
    }

    // --- 팀 › 설정에서 신청 자동 승인 스위치를 켤 때(휴가와 같다) ---

    /**
     * 신청 자동 승인 스위치를 켜면 승인될 결재 대기 휴직(신청한 순서). 휴가({@link LeaveRequestService#waitingFor})와 같은
     * 기준이다: 지금 적용되는 자동 승인({@link ApprovalRouting#autoApprovalOf})이 이 스위치(부서)의 것인 신청. 본인 결재
     * 대상의 본인 신청은 부서 설정을 따르지 않아 빠진다. 취소 스위치에는 휴직이 없다(확정된 휴직 취소는 인사관리자만 한다).
     */
    @Transactional(readOnly = true)
    public List<LeaveOfAbsence> waitingFor(AutoApprovalScope scope) {
        if (scope.kind() != LeaveRequestService.AutoApprovalKind.REQUESTS) {
            return List.of();
        }
        return repository.findByStatusOrderByCreatedAtDescIdDesc(AbsenceStatus.PENDING).stream()
                .filter(a -> follows(routing.autoApprovalOf(a.getEmployee()), scope))
                .sorted(java.util.Comparator.comparing(LeaveOfAbsence::getCreatedAt,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(LeaveOfAbsence::getId))
                .toList();
    }

    /**
     * 스위치를 켤 때 결재 대기 휴직 하나를 자동 승인한다. 건마다 따로 부르는 트랜잭션이고 직원 잠금을 먼저 잡는다(휴가
     * {@link LeaveRequestService#autoApprovePending} 과 같다). 잠근 뒤 상태와 적용 설정을 다시 보고, 그 사이 처리됐거나 이
     * 스위치를 따르지 않으면 건너뛴다. 승인 검사(퇴사, 확정 휴직과 겹침)에 걸리면 결재 대기로 남기고 사유를 돌려준다.
     * 승인하면 신청 때 자동 승인과 같이 알리고 기록하며, 겹치는 휴가를 처리하고 오늘을 덮으면 로그인을 끊는다.
     */
    @Transactional
    public PendingResult autoApprovePending(Long id, AutoApprovalScope scope) {
        LeaveOfAbsence absence = absence(id);
        Employee employee = absence.getEmployee();
        lockEmployee(employee.getId());
        if (absence.getStatus() != AbsenceStatus.PENDING
                || repository.findCurrentStatus(absence.getId()).orElse(null) != AbsenceStatus.PENDING) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        AutoApproval auto = routing.autoApprovalOf(employee);
        if (scope.kind() != LeaveRequestService.AutoApprovalKind.REQUESTS || !auto.requests() || !follows(auto, scope)) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        try {
            if (employee.getStatus() == EmployeeStatus.RESIGNED) {
                throw new BusinessException(ErrorCode.CONFLICT, "퇴사한 직원의 휴직은 승인할 수 없습니다.");
            }
            checkPeriod(employee, absence.getType(), absence.getStartDate(), absence.getEndDate(), true);
            requireNoOverlap(employee, absence.getStartDate(), absence.getEndDate(),
                    EnumSet.of(AbsenceStatus.APPROVED), absence.getId());
        } catch (BusinessException ex) {
            log.info("휴직 id={} 자동 승인 안 함(결재 대기로 남김): {}", absence.getId(), ex.getErrorCode());
            return new PendingResult(PendingOutcome.LEFT_PENDING,
                    employee.getName() + " 휴직 " + absence.getStartDate() + " ~ " + absence.getEndDate() + ": "
                            + ex.getMessage());
        }
        absence.approve(auto.approver(), clock.instant(), true);
        messenger.autoApproved(absence, auto.label(), routing.approversToNotify(employee));
        auditAfterCommit("auto_approve", absence, "휴직 자동 승인(" + auto.label() + "): " + describe(absence));
        onConfirmedRangeChanged(absence, null, auto.approver());
        return new PendingResult(PendingOutcome.APPROVED, null);
    }

    /** 이 자동 승인 설정이 scope(켠 스위치의 부서)의 것인지. 켜져 있는지는 보지 않는다(켜기 전 미리보기에도 쓴다) */
    private static boolean follows(AutoApproval auto, AutoApprovalScope scope) {
        return auto.department() != null
                && auto.department().getId().equals(scope.departmentId());
    }

    private static boolean covers(LeaveOfAbsence absence, LocalDate day) {
        return !day.isBefore(absence.getStartDate()) && !day.isAfter(absence.getEndDate());
    }

    /** 커밋된 뒤에만 로그인을 끊는다(되돌려진 승인으로 끊지 않게) */
    private void endSessionsAfterCommit(Long employeeId) {
        if (sessionTerminator == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            sessionTerminator.terminateAll(employeeId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sessionTerminator.terminateAll(employeeId);
            }
        });
    }

    // --- 검사 ---

    /**
     * 신청·직접 등록 공통 검사. 통과하면 저장할 사유(앞뒤 공백을 뺀 값, 비면 null)를 돌려준다.
     *
     * @param register 인사관리자 직접 등록이면 true(지난 날짜도 됨)
     */
    String checkRequest(Employee employee, AbsenceType type, LocalDate start, LocalDate end, String rawReason,
                        boolean register) {
        checkPeriod(employee, type, start, end, register);
        String reason = rawReason == null || rawReason.isBlank() ? null : rawReason.trim();
        if (type.isReasonRequired() && reason == null) {
            throw new BusinessException(ErrorCode.ABSENCE_REASON_REQUIRED,
                    KoreanParticles.topic(type.getName()) + " 사유를 입력해야 합니다.");
        }
        if (reason != null && reason.length() > AbsenceDtos.REASON_MAX) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "휴직 사유는 " + AbsenceDtos.REASON_MAX + "자까지 쓸 수 있습니다.");
        }
        return reason;
    }

    /**
     * 기간 검사(신청·강제 등록·승인 공통): 날짜 입력, 종료일 ≥ 시작일, 날짜는 9999년까지, 한 건 절대 상한 10년
     * ({@link #requireWithinAbsoluteMax}), 시작일은 오늘부터 10년 안({@link #requireStartWithinLimit}), 사원 신청이면
     * 오늘부터, 입사일 이후 시작, 종류의 최대 기간(비었으면 10년).
     * <p>승인 때도 다시 본다(2026-11-19 점검): 결재 대기 중에 입사일이나 종류의 최대 기간이 바뀌었을 수 있다. 늦은 승인은
     * 되므로 그때는 register = true 로 "오늘부터"는 보지 않는다.
     *
     * @param type     지금 종류. null 이면(종류가 지워진 기록의 승인) 종류의 최대 기간은 보지 않고 절대 상한만 본다
     * @param register true 면 지난 날짜도 된다(인사관리자 강제 등록, 승인 때 다시 보기)
     */
    void checkPeriod(Employee employee, AbsenceType type, LocalDate start, LocalDate end, boolean register) {
        if (start == null || end == null) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직 시작일과 종료일을 입력해 주세요.");
        }
        if (end.isBefore(start)) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직 종료일은 시작일과 같거나 뒤여야 합니다.");
        }
        requireSupportedYear(end);
        requireStartWithinLimit(start);
        if (!register && start.isBefore(LocalDate.now(clock))) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "휴직은 오늘부터 신청할 수 있습니다.");
        }
        LocalDate hireDate = employee.getHireDate();
        if (hireDate != null && start.isBefore(hireDate)) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD,
                    "휴직 시작일은 입사일(" + hireDate + ")보다 앞설 수 없습니다.");
        }
        // 종류 상한을 절대 상한보다 먼저 본다: 둘 다 10년이라 같은 날에 걸리면 종류 이름과 마지막 날이 든 안내가 낫다
        if (type != null) {
            requireWithinTypeMax(type, start, end);
        }
        requireWithinAbsoluteMax(start, end);
    }

    /** 신청·등록·미리보기의 종류 상한: 종료일이 이 종류로 신청할 수 있는 마지막 날({@link #typeMaxEnd}) 이하여야 한다 */
    private static void requireWithinTypeMax(AbsenceType type, LocalDate start, LocalDate end) {
        LocalDate maxEnd = typeMaxEnd(type, start);
        if (end.isAfter(maxEnd)) {
            throw new BusinessException(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED,
                    KoreanParticles.topic(type.getName()) + " " + typeMaxLabel(type) + "까지 신청할 수 있습니다("
                            + start + "에 시작하면 " + maxEnd + "까지).");
        }
    }

    /**
     * 휴직 날짜의 위쪽 끝(2026-11-20 점검 L1): 9999-12-31 까지만 받는다. +999999995년 같은 날짜는 상한 계산
     * ({@code plusMonths})이 넘쳐 500 이 되었고, DB 의 날짜 범위도 넘을 수 있다. 종료일 ≥ 시작일을 본 뒤라 종료일만 본다.
     */
    private static void requireSupportedYear(LocalDate end) {
        if (end.getYear() > MAX_DATE_YEAR) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, MAX_DATE_MESSAGE);
        }
    }

    /**
     * 시작일의 위쪽 끝: 오늘(한국 시각)부터 {@link #MAX_START_YEARS}년 뒤 같은 날까지(2월 29일이면 2월 28일). 사원 신청·인사관리자
     * 직접 등록·승인 때 다시 보기({@link #checkPeriod})와 새 신청·등록 미리보기에서 본다. 2026-11-20 사용자 결정(점검 L1): 모두
     * 10년, 시작일은 오늘부터 10년 안. 겹치지 않는 하루짜리 결재 대기 휴직을 9999년까지 끝없이 신청해 건마다 결재자에게
     * 알림·메일이 가던 것을 막는다.
     */
    private void requireStartWithinLimit(LocalDate start) {
        LocalDate limit = LocalDate.now(clock).plusYears(MAX_START_YEARS);
        if (start.isAfter(limit)) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, startLimitMessage(limit));
        }
    }

    /** 시작일 상한을 넘었을 때의 안내: "휴직 시작일은 2036-11-20까지(오늘부터 10년) 입력할 수 있습니다." */
    static String startLimitMessage(LocalDate limit) {
        return "휴직 시작일은 " + limit + "까지(오늘부터 " + MAX_START_YEARS + "년) 입력할 수 있습니다.";
    }

    /**
     * 한 건의 절대 상한: 종류와 상관없이(지워진 종류도) 종료일은 시작일부터 10년({@link #maxEndOf} 120개월)까지다. 설정 칸 없이
     * 코드에 고정한다. 종류의 상한(최대 기간, 비었으면 10년)은 이보다 길 수 없어(일 3650 ≈ 9.99년, 개월 120 = 10년) 종류를
     * 아는 검사에서는 종류 상한이 먼저이거나 같고, 이 검사는 종류를 보기 전(미리보기·지워진 종류)의 마지막 울타리다. 9999-12-31
     * 같은 종료일로 연차 미리보기가 연도마다 돌며 DB 연결을 오래 붙잡지 않게 신청·등록·연장·승인·모든 미리보기에서 계산 전에
     * 본다(2026-11-19 점검 H 에서 10년. 2026-11-20 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안).
     */
    static void requireWithinAbsoluteMax(LocalDate start, LocalDate end) {
        if (end.isAfter(maxEndOf(MAX_SPAN_YEARS * 12, AbsenceMaxUnit.MONTHS, start))) {
            throw new BusinessException(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED, MAX_SPAN_MESSAGE);
        }
    }

    /**
     * 이 종류로 한 번에 휴직할 수 있는 마지막 날: 종류의 최대 기간({@link #maxEndOf}). 최대 기간을 비운 종류는 10년(120개월,
     * 2026-11-20 사용자 결정)이다.
     */
    static LocalDate typeMaxEnd(AbsenceType type, LocalDate start) {
        LocalDate maxEnd = maxEndOf(type.getMaxAmount(), type.getMaxUnit(), start);
        return maxEnd != null ? maxEnd : maxEndOf(DEFAULT_MAX_YEARS * 12, AbsenceMaxUnit.MONTHS, start);
    }

    /** 안내 문구의 종류 상한: "한 번에 최대 18개월", 비었으면 "최대 기간을 정하지 않아 한 번에 최대 10년" */
    private static String typeMaxLabel(AbsenceType type) {
        if (type.getMaxAmount() != null && type.getMaxUnit() != null) {
            return "한 번에 최대 " + type.getMaxAmount() + type.getMaxUnit().label();
        }
        return "최대 기간을 정하지 않아 한 번에 최대 " + DEFAULT_MAX_YEARS + "년";
    }

    /**
     * 한 번 신청의 마지막 날(이날까지 휴직할 수 있다). 제한 없으면 null.
     * <ul>
     *   <li>일 N: 시작일 포함 달력일 N일 → 시작일 + (N − 1)일</li>
     *   <li>개월 N: 시작일 포함 N개월 → N개월 뒤 같은 날의 전날(2027-01-15 + 18개월 → 2028-07-14). N개월 뒤 달에 같은 날이
     *       없으면(1월 31일 + 1개월) 그 달 말일까지(민법 제160조 제3항, 2027-01-31 + 1개월 → 2027-02-28)</li>
     * </ul>
     */
    static LocalDate maxEndOf(Integer amount, AbsenceMaxUnit unit, LocalDate start) {
        if (amount == null || unit == null) {
            return null;
        }
        if (unit == AbsenceMaxUnit.DAYS) {
            return start.plusDays(amount - 1L);
        }
        LocalDate sameDay = start.plusMonths(amount);
        return sameDay.getDayOfMonth() != start.getDayOfMonth() ? sameDay : sameDay.minusDays(1);
    }

    /** 기간 변경의 새 종료일: 시작일 이상, 지금 종료일과 달라야 한다(앞당기기·늘리기 모두). */
    private static void requireNewEnd(LeaveOfAbsence absence, LocalDate newEnd) {
        if (newEnd == null) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "새 종료일을 입력해 주세요.");
        }
        if (newEnd.isEqual(absence.getEndDate())) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD, "새 종료일이 지금 종료일과 같습니다.");
        }
        if (newEnd.isBefore(absence.getStartDate())) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_PERIOD,
                    "새 종료일은 휴직 시작일(" + absence.getStartDate() + ")보다 앞설 수 없습니다. 휴직을 없애려면 취소해 주세요.");
        }
    }

    /**
     * 연장 상한: 시작일부터 새 종료일까지가 지금 종류로 신청할 수 있는 기간({@link #typeMaxEnd}: 최대 기간, 비었으면 10년) 안이어야
     * 한다. 종류가 지워졌으면(연결이 비었으면) 종류 상한은 없고 한 건 절대 상한(10년)만 본다. 종류의 최대 기간을 신청 뒤에
     * 바꿨으면 바뀐 값을 따른다.
     */
    private static void requireWithinTypeMax(LeaveOfAbsence absence, LocalDate newEnd) {
        AbsenceType type = absence.getType();
        if (type != null) {
            LocalDate maxEnd = typeMaxEnd(type, absence.getStartDate());
            if (newEnd.isAfter(maxEnd)) {
                throw new BusinessException(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED,
                        KoreanParticles.topic(type.getName()) + " " + typeMaxLabel(type) + "까지라 " + maxEnd
                                + "보다 늦게 연장할 수 없습니다(시작일 " + absence.getStartDate() + ").");
            }
        }
        // 종류가 지워졌어도 한 건 절대 상한은 넘을 수 없다(2026-11-19 점검 H). 종류 상한과 같은 날이면 위 안내가 먼저다
        requireWithinAbsoluteMax(absence.getStartDate(), newEnd);
    }

    /** 관리 전용 계정은 휴직 대상이 아니다. 퇴사자도 안 된다. */
    private static void requireEligibleEmployee(Employee employee, String verb) {
        if (employee.isSystemAccount()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "관리 전용 계정은 휴직을 " + verb + " 수 없습니다.");
        }
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "퇴사한 직원의 휴직은 " + verb + " 수 없습니다.");
        }
    }

    /**
     * 퇴사한 직원의 확정 휴직은 기간 변경·취소를 막는다: 퇴사자의 기록은 퇴사 시점 그대로 둔다(휴직 결정 4단계, 2026-11-19).
     * 결재 대기 신청의 반려는 따로 된다({@link #approve} 참고).
     */
    private static void requireNotResigned(Employee employee, String verb) {
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "퇴사한 직원의 휴직은 " + verb + " 수 없습니다. 퇴사자의 기록은 퇴사 때 그대로 둡니다.");
        }
    }

    /** 이 직원의 주어진 상태 휴직과 하루라도 겹치면 막는다(맞닿는 것은 된다). exceptId 는 자기 자신 */
    private void requireNoOverlap(Employee employee, LocalDate start, LocalDate end,
                                  Collection<AbsenceStatus> statuses, Long exceptId) {
        repository.findOverlapping(employee.getId(), statuses, start, end).stream()
                .filter(other -> !other.getId().equals(exceptId))
                .findFirst()
                .ifPresent(other -> {
                    throw new BusinessException(ErrorCode.ABSENCE_OVERLAP,
                            "이미 " + (other.getStatus() == AbsenceStatus.PENDING ? "결재 대기 중인" : "확정된")
                                    + " 휴직(" + other.getStartDate() + " ~ " + other.getEndDate() + ")과 겹칩니다.");
                });
    }

    private void requireDecider(Employee approver, LeaveOfAbsence absence) {
        if (!routing.canDecide(approver, absence.getEmployee())) {
            throw new BusinessException(ErrorCode.ABSENCE_NO_APPROVAL_PERMISSION);
        }
    }

    private Employee requireHr(Long hrId, String message) {
        Employee hr = employeeService.getEntity(hrId);
        if (!routing.isHrApprover(hr)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, message);
        }
        return hr;
    }

    /** 잠금을 기다리는 동안 다른 사람이 먼저 처리했으면 막는다(엔티티의 @Version 도 함께 지킨다). */
    private void requireCurrent(LeaveOfAbsence absence, AbsenceStatus expected) {
        if (absence.getStatus() != expected
                || repository.findCurrentStatus(absence.getId()).orElse(null) != expected) {
            throw new BusinessException(ErrorCode.ABSENCE_INVALID_STATE, LeaveOfAbsence.ALREADY_HANDLED);
        }
    }

    private static String requireText(String text, String message) {
        if (text == null || text.isBlank()) {
            throw new BusinessException(ErrorCode.ABSENCE_REASON_REQUIRED, message);
        }
        String trimmed = text.trim();
        if (trimmed.length() > AbsenceDtos.REASON_MAX) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "사유는 " + AbsenceDtos.REASON_MAX + "자까지 쓸 수 있습니다.");
        }
        return trimmed;
    }

    // --- 같은 해 같은 종류 합계 ---

    /** 최대 기간이 "일"인 종류(가족돌봄휴직 등)면 {@link #sameTypeDaysInYear} 를 붙인다 */
    private AbsenceDtos.Absence withYearTotal(LeaveOfAbsence a, AbsenceDtos.Absence dto) {
        AbsenceType type = a.getType();
        if (type == null || type.getMaxUnit() != AbsenceMaxUnit.DAYS) {
            return dto;
        }
        return dto.withSameTypeDaysInYear(sameTypeDaysInYear(a));
    }

    /**
     * 이 휴직의 시작일이 속한 해(1월 1일 ~ 12월 31일)에 같은 직원이 같은 종류로 결재 대기·확정한 달력일 수. 이 휴직은 빼고,
     * 반려·철회·취소도 뺀다. 해를 걸친 휴직은 그해 안의 날만 센다. 가족돌봄휴직은 법(남녀고용평등법 제22조의2)이 연 합계
     * 90일인데 시스템의 최대 기간은 한 번 신청의 상한이라, 연 합계는 막지 않고 결재자에게 이 값을 보여 준다(2026-11-19).
     * <p>같은 종류: 둘 다 종류가 연결돼 있으면 같은 종류 id, 다른 휴직의 종류가 지워졌으면 신청 때 남긴 종류 이름이 같은 것.
     */
    long sameTypeDaysInYear(LeaveOfAbsence a) {
        int year = a.getStartDate().getYear();
        LocalDate first = LocalDate.of(year, 1, 1);
        LocalDate last = LocalDate.of(year, 12, 31);
        return repository.findOverlapping(a.getEmployee().getId(), AbsenceStatus.ACTIVE, first, last).stream()
                .filter(other -> !other.getId().equals(a.getId()) && sameType(a, other))
                .mapToLong(other -> {
                    LocalDate from = other.getStartDate().isBefore(first) ? first : other.getStartDate();
                    LocalDate to = other.getEndDate().isAfter(last) ? last : other.getEndDate();
                    return ChronoUnit.DAYS.between(from, to) + 1;
                })
                .sum();
    }

    private static boolean sameType(LeaveOfAbsence a, LeaveOfAbsence other) {
        if (a.getType() != null && other.getType() != null) {
            return a.getType().getId().equals(other.getType().getId());
        }
        return a.getTypeName().equals(other.getTypeName());
    }

    // --- 내부 ---

    /** 이 결재자가 결재할 결재 대기 휴직(휴가 결재함과 같은 대상, 건마다 결재 권한을 다시 본다) */
    private List<LeaveOfAbsence> queue(Employee approver) {
        List<LeaveOfAbsence> candidates;
        if (routing.isHrApprover(approver)) {
            candidates = repository.findByStatusOrderByCreatedAtDescIdDesc(AbsenceStatus.PENDING);
        } else {
            Collection<Long> targets = routing.inboxEmployeeIds(approver);
            if (targets.isEmpty()) {
                return List.of(); // 맡은 부서가 없는 사람
            }
            candidates = repository.findByStatusAndEmployeeIdInOrderByCreatedAtDescIdDesc(AbsenceStatus.PENDING,
                    targets);
        }
        return candidates.stream().filter(a -> routing.canDecide(approver, a.getEmployee())).toList();
    }

    private void lockEmployee(Long employeeId) {
        requestRepository.lockEmployee(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS, Long.hashCode(employeeId));
    }

    private AbsenceType type(Long id) {
        return typeRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.ABSENCE_TYPE_NOT_FOUND));
    }

    private LeaveOfAbsence absence(Long id) {
        return repository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.ABSENCE_NOT_FOUND));
    }

    /** 이벤트 로그 내용: "홍길동 · 육아휴직 2027-01-15 ~ 2028-07-14" */
    private static String describe(LeaveOfAbsence a) {
        return a.getEmployee().getName() + " · " + AbsenceMessenger.summary(a);
    }

    /** 요청 하나의 기록(AuditAspect)과 별도로 남기는 기록: 커밋된 뒤에만 */
    private void auditAfterCommit(String action, LeaveOfAbsence absence, String detail) {
        auditAfterCommit(action, absence, detail, false);
    }

    /**
     * @param replacesRequestLine true 면 이 줄을 남긴 뒤 같은 요청의 일반 요청 줄을 쓰지 않게 표시한다({@link AuditRequestLine}).
     *                            커밋 뒤 실제로 남겼을 때만 표시하므로, 롤백되면 요청 줄(실패)이 그대로 남는다.
     */
    private void auditAfterCommit(String action, LeaveOfAbsence absence, String detail, boolean replacesRequestLine) {
        String id = String.valueOf(absence.getId());
        Runnable write = () -> {
            boolean saved = auditService.record(action, AUDIT_RESOURCE, id, detail, true);
            if (saved && replacesRequestLine) {
                AuditRequestLine.replacedByService();
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            write.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                write.run();
            }
        });
    }
}
