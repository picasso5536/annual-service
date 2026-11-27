package com.company.leave.leave;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.audit.AuditRequestLine;
import com.company.leave.audit.AuditService;
import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import com.company.leave.common.text.KoreanParticles;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.LeadScope;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveTimes;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.LeaveMailTemplates;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class LeaveRequestService {

    private static final Logger log = LoggerFactory.getLogger(LeaveRequestService.class);
    private static final String NO_APPROVER_WARNING = "결재할 팀장이나 인사관리자가 없습니다. 관리자에게 문의하세요.";

    private final LeaveRequestRepository requestRepository;
    private final LeaveTypeService leaveTypeService;
    private final EmployeeService employeeService;
    private final LeaveBalanceService balanceService;
    private final HolidayRepository holidayRepository;
    private final WorkdayCalculator workdayCalculator;
    private final PolicyService policyService;
    private final LeavePeriodCalculator periods;
    private final CalendarEventRepository calendarEventRepository;
    private final NotificationService notificationService;
    private final DepartmentRepository departmentRepository;
    private final BlackoutPeriodRepository blackoutPeriodRepository;
    private final LeaveMessenger messenger;
    private final AuditService auditService;
    /** 결재 경로(결재자·본인 결재·자동 승인·알림 받을 결재자). 휴직 신청과 같은 판단을 쓴다 */
    private final ApprovalRouting routing;
    /** 확정된 휴직 기간과 겹치는 휴가를 막는다(휴직 결정 7). 휴직 중인 팀장 = 공석 판단도 이것으로 한다({@link #routing}) */
    private final AbsenceStatusLookup absenceLookup;
    /**
     * "오늘"과 처리 시각을 정하는 시계. 기본은 한국 시각.
     * 테스트는 고정 시계를 넣어, 고정 날짜로 쓴 테스트가 그 날짜가 지난 뒤에도 같은 결과를 내게 한다.
     */
    private final Clock clock;

    @Autowired
    public LeaveRequestService(LeaveRequestRepository requestRepository,
                               LeaveTypeService leaveTypeService,
                               EmployeeService employeeService,
                               LeaveBalanceService balanceService,
                               HolidayRepository holidayRepository,
                               WorkdayCalculator workdayCalculator,
                               PolicyService policyService,
                               LeavePeriodCalculator periods,
                               CalendarEventRepository calendarEventRepository,
                               NotificationService notificationService,
                               DepartmentRepository departmentRepository,
                               BlackoutPeriodRepository blackoutPeriodRepository,
                               LeaveMessenger messenger,
                               AuditService auditService,
                               AbsenceStatusLookup absenceLookup) {
        this(requestRepository, leaveTypeService, employeeService, balanceService, holidayRepository,
                workdayCalculator, policyService, periods, calendarEventRepository, notificationService,
                departmentRepository, blackoutPeriodRepository, messenger, auditService, absenceLookup,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    /** 휴직을 보지 않는 서비스(휴직과 상관없는 테스트용), 한국 시각 */
    public LeaveRequestService(LeaveRequestRepository requestRepository,
                               LeaveTypeService leaveTypeService,
                               EmployeeService employeeService,
                               LeaveBalanceService balanceService,
                               HolidayRepository holidayRepository,
                               WorkdayCalculator workdayCalculator,
                               PolicyService policyService,
                               LeavePeriodCalculator periods,
                               CalendarEventRepository calendarEventRepository,
                               NotificationService notificationService,
                               DepartmentRepository departmentRepository,
                               BlackoutPeriodRepository blackoutPeriodRepository,
                               LeaveMessenger messenger,
                               AuditService auditService) {
        this(requestRepository, leaveTypeService, employeeService, balanceService, holidayRepository,
                workdayCalculator, policyService, periods, calendarEventRepository, notificationService,
                departmentRepository, blackoutPeriodRepository, messenger, auditService,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public LeaveRequestService(LeaveRequestRepository requestRepository,
                               LeaveTypeService leaveTypeService,
                               EmployeeService employeeService,
                               LeaveBalanceService balanceService,
                               HolidayRepository holidayRepository,
                               WorkdayCalculator workdayCalculator,
                               PolicyService policyService,
                               LeavePeriodCalculator periods,
                               CalendarEventRepository calendarEventRepository,
                               NotificationService notificationService,
                               DepartmentRepository departmentRepository,
                               BlackoutPeriodRepository blackoutPeriodRepository,
                               LeaveMessenger messenger,
                               AuditService auditService,
                               Clock clock) {
        this(requestRepository, leaveTypeService, employeeService, balanceService, holidayRepository,
                workdayCalculator, policyService, periods, calendarEventRepository, notificationService,
                departmentRepository, blackoutPeriodRepository, messenger, auditService, AbsenceStatusLookup.none(),
                clock);
    }

    public LeaveRequestService(LeaveRequestRepository requestRepository,
                               LeaveTypeService leaveTypeService,
                               EmployeeService employeeService,
                               LeaveBalanceService balanceService,
                               HolidayRepository holidayRepository,
                               WorkdayCalculator workdayCalculator,
                               PolicyService policyService,
                               LeavePeriodCalculator periods,
                               CalendarEventRepository calendarEventRepository,
                               NotificationService notificationService,
                               DepartmentRepository departmentRepository,
                               BlackoutPeriodRepository blackoutPeriodRepository,
                               LeaveMessenger messenger,
                               AuditService auditService,
                               AbsenceStatusLookup absenceLookup,
                               Clock clock) {
        this.requestRepository = requestRepository;
        this.leaveTypeService = leaveTypeService;
        this.employeeService = employeeService;
        this.balanceService = balanceService;
        this.holidayRepository = holidayRepository;
        this.workdayCalculator = workdayCalculator;
        this.policyService = policyService;
        this.periods = periods;
        this.calendarEventRepository = calendarEventRepository;
        this.notificationService = notificationService;
        this.departmentRepository = departmentRepository;
        this.blackoutPeriodRepository = blackoutPeriodRepository;
        this.messenger = messenger;
        this.auditService = auditService;
        this.absenceLookup = absenceLookup;
        this.routing = new ApprovalRouting(employeeService, departmentRepository, absenceLookup);
        this.clock = clock;
    }

    @Transactional
    public LeaveRequestDtos.Response create(Long employeeId, LeaveRequestDtos.Create req) {
        return create(employeeId, req, null);
    }

    /** @param batch 묶음 신청이면 그 메일 모음(알림은 건마다, 메일은 끝에 묶음 한 통), 아니면 null */
    private LeaveRequestDtos.Response create(Long employeeId, LeaveRequestDtos.Create req,
                                             LeaveMessenger.BatchMail batch) {
        lockEmployee(employeeId);
        Employee employee = employeeService.getEntity(employeeId);
        LeaveType type = leaveTypeService.getEntity(req.leaveTypeId());
        if (!type.isActive()) {
            throw new BusinessException(ErrorCode.LEAVE_TYPE_NOT_FOUND, "사용할 수 없는 휴가 종류입니다.");
        }
        LeavePolicy policy = policyService.getActivePolicy();
        if (!policy.allows(type.getPortion())) {
            throw new BusinessException(ErrorCode.LEAVE_TYPE_DISABLED,
                    "현재 정책에서 사용할 수 없는 휴가 종류입니다: " + type.getName());
        }

        LocalDate start = req.startDate();
        LocalDate end = req.endDate();
        Plan plan = plan(employee, type, policy, start, end, req.hours(), req.startTime(), req.specialRuleId(),
                req.halfDayPart(), false, false, Map.of(), List.of());

        LeaveRequest request = new LeaveRequest(
                employee, type, start, end, plan.days(), plan.deduction(), plan.appliedYear(), req.reason());
        request.assignPeriods(plan.appliedYear(), plan.nextPeriodDeduction());
        SpecialLeaveRule specialRule = plan.specialRule();
        if (specialRule != null) {
            request.attachSpecialRule(specialRule.getId(), specialRule.getName(), specialRule.getDays(),
                    specialRule.getDayBasis());
        }
        request.markHalfDay(plan.halfDay());
        markTime(request, plan);
        requestRepository.save(request);
        if (batch != null) {
            request.joinBatch(batch.rootIdFor(request));
        }

        // 신청 자동 승인이 켜져 있으면 저장한 뒤 결재자 이름으로 바로 승인한다. 승인 검사에 걸리면 결재 대기로 남긴다
        AutoApproval auto = autoApprovalOf(employee);
        if (auto.requests() && tryAutoApprove(request, auto, batch, true) == null) {
            return LeaveRequestDtos.Response.from(request);
        }
        String warning = notifyApprovers(request, batch);
        return LeaveRequestDtos.Response.from(request).withRequestWarning(warning);
    }

    /**
     * 인사관리자(·시스템 관리자) 강제 등록: 다른 직원의 휴가를 바로 승인 상태로 등록한다.
     * <ul>
     *   <li>지난 날짜도 가능. 시작일은 근무일이어야 한다(주말·공휴일 불가)</li>
     *   <li>사용 통제(블랙아웃·사전 신청·연속 일수)는 적용하지 않는다</li>
     *   <li>겹침·잔액(마이너스 연차 정책)·경조사·공가 규정·병가 조건은 신청과 같다(남은 1일 미만 연차는 그대로 둔다).
     *       경조사·공가 규정의 연간 사용 횟수를 넘으면 막지 않고, 화면에서 경고를 확인(limitAcknowledged)한 뒤에만 등록한다</li>
     * </ul>
     * 신청자와 담당 팀장에게 알림·메일을 보낸다.
     */
    @Transactional
    public LeaveRequestDtos.Response register(Long registrarId, LeaveRequestDtos.Register req) {
        return register(registrarId, req, null);
    }

    /** @param batch 여러 날짜를 한 번에 등록하면 그 묶음(메일은 모았다가 {@link LeaveMessenger#sendBatch}), 아니면 null */
    private LeaveRequestDtos.Response register(Long registrarId, LeaveRequestDtos.Register req,
                                               LeaveMessenger.BatchMail batch) {
        Employee registrar = employeeService.getEntity(registrarId);
        if (!isHrApprover(registrar)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "휴가 강제 등록은 인사관리자만 할 수 있습니다.");
        }
        lockEmployee(req.employeeId());
        Employee employee = employeeService.getEntity(req.employeeId());
        // 강제 등록은 바로 승인 상태라 연차를 빼고 캘린더·메일까지 나간다. 퇴사자에게는 하지 않는다(포상 지급과 같은 규칙,
        // Fable 점검 2026-11-12 L6)
        if (employee.getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "퇴사한 직원의 휴가는 등록할 수 없습니다.");
        }
        LeaveType type = leaveTypeService.getEntity(req.leaveTypeId());
        LeavePolicy policy = policyService.getActivePolicy();
        if (!type.isActive() || !policy.allows(type.getPortion())) {
            throw new BusinessException(ErrorCode.LEAVE_TYPE_DISABLED,
                    "현재 정책에서 사용할 수 없는 휴가 종류입니다: " + type.getName());
        }
        Plan plan = plan(employee, type, policy, req.startDate(), req.endDate(), req.hours(), req.startTime(),
                req.specialRuleId(), req.halfDayPart(), false, true, Map.of(), List.of());
        // 경조사·공가 규정의 연간 사용 횟수를 넘으면 막지는 않고, 화면에서 경고를 확인한 뒤에만 등록한다
        if (plan.limitWarning() != null && !Boolean.TRUE.equals(req.limitAcknowledged())) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED, plan.limitWarning());
        }

        LeaveRequest request = new LeaveRequest(employee, type, req.startDate(), req.endDate(), plan.days(),
                plan.deduction(), plan.appliedYear(), req.reason());
        // 뒤이은 취소·강제 취소 메일도 "등록 사유"로 쓰도록 직접 등록한 휴가임을 남긴다(V40)
        request.markDirectRegistered();
        request.assignPeriods(plan.appliedYear(), plan.nextPeriodDeduction());
        SpecialLeaveRule specialRule = plan.specialRule();
        if (specialRule != null) {
            request.attachSpecialRule(specialRule.getId(), specialRule.getName(), specialRule.getDays(),
                    specialRule.getDayBasis());
        }
        request.markHalfDay(plan.halfDay());
        markTime(request, plan);
        requestRepository.save(request);
        if (batch != null) {
            request.joinBatch(batch.rootIdFor(request));
        }

        LeaveCharges.charge(balanceService, request);
        request.approve(registrar, clock.instant());
        createCalendarEvent(request);
        // 지난 날짜 등록(시작일이 오늘 이전)이면 승인 안내 대신 등록 전용 메일(2026-10-23 사용자 답변)
        messenger.registered(request, registrar, informedLead(request, registrar),
                request.getStartDate().isBefore(LocalDate.now(clock)), batch);
        // 본인 휴가 강제 등록은 막지 않되 이벤트 로그에 따로 남긴다: 강제 등록은 금지 기간·사전 신청·연속 한도를 건너뛰므로
        // 누가 자기 휴가를 그렇게 넣었는지 보여야 한다(포상 본인 지급 self_grant 와 같은 방식, 보안 점검 2026-10-28 L7)
        if (registrar.getId().equals(employee.getId())) {
            auditAfterCommit("self_register", request, "본인 휴가 강제 등록: " + summary(request));
        }
        return LeaveRequestDtos.Response.from(request);
    }

    /**
     * 신청 검증·계산 결과. 신청 생성과 미리보기가 같은 계산({@link #plan})을 써서 화면 안내와 실제 처리가 어긋나지 않게 한다.
     *
     * @param days        기록 일수(종일=근무일 수, 달력일 기준 경조사·공가 규정이면 달력일 수, 반차 0.5 …)
     * @param workdays    기간 내 근무일 수(주말·공휴일 제외). 달력일 기준 경조사·공가 규정이면 달력일 수
     * @param deduction   연차 차감액(비차감 종류는 0)
     * @param appliedYear 시작일이 속한 연차 기간
     * @param nextPeriodDeduction 차감액 중 다음 연차 기간에서 뺄 몫(기산일을 걸친 휴가)
     * @param specialRule 고른 경조사·공가 규정(없으면 null)
     * @param halfDay     종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사·공가 규정), 그 외 null
     * @param limitWarning 인사관리자 직접 등록이 경조사·공가 규정의 연간 사용 횟수를 넘으면 그 안내(그 외 null)
     * @param time        시간차의 시각(시작 + 시간 수). 그 외·시각을 아직 안 고른 미리보기는 null
     */
    private record Plan(BigDecimal days, int workdays, BigDecimal deduction, int appliedYear,
                        BigDecimal nextPeriodDeduction, SpecialLeaveRule specialRule, HalfDayPart halfDay,
                        String limitWarning, LeaveTimes.TimeWindow time) {
    }

    /** 시간차의 시각을 신청에 적는다(시간차가 아니면 그대로). */
    private static void markTime(LeaveRequest request, Plan plan) {
        if (plan.time() != null) {
            request.markTime(plan.time().start(), plan.time().end());
        }
    }

    /**
     * 신청 기간·종류에 대한 검증과 일수·차감 계산(저장하지 않음). 규칙 위반은 BusinessException.
     *
     * @param preview 미리보기면 true: 경조사·공가 규정을 아직 고르지 않았으면 규정 검사를 건너뛴다
     * @param forced  인사관리자 강제 등록이면 true: 사용 통제(블랙아웃·사전 신청·연속 일수)를 건너뛴다
     * @param halfDayPart 종일 종류를 오전·오후 반차로 신청(0.5일 경조사·공가 규정에서만). 그 외 null
     * @param extraPending 아직 저장하지 않은 결재 대기 차감(연차 기간 → 일수). 여러 묶음 미리보기에서 앞 묶음 몫. 그 외 빈 맵
     * @param earlierSpans 아직 저장하지 않은 같은 묶음의 앞 날짜들(여러 묶음 미리보기, 연속 사용 한도에 합친다). 그 외 빈 목록
     * @param startTime   시간차의 시작 시각(시간차 신청·등록에 필수, 미리보기는 비어 있으면 시각 검사를 건너뛴다)
     */
    private Plan plan(Employee employee, LeaveType type, LeavePolicy policy, LocalDate start, LocalDate end,
                      Integer requestedHours, LocalTime startTime, Long specialRuleId, HalfDayPart halfDayPart,
                      boolean preview, boolean forced, Map<Integer, BigDecimal> extraPending,
                      List<DateSpan> earlierSpans) {
        Long employeeId = employee.getId();
        if (halfDayPart != null && type.getPortion() != DayPortion.FULL) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    KoreanParticles.topic(type.getName()) + " 오전·오후를 따로 고를 수 없습니다.");
        }
        // 이 신청의 실제 단위. 종일 종류를 반차로 신청하면(0.5일 경조사·공가 규정) 반차와 같이 계산한다
        DayPortion portion = halfDayPart != null ? DayPortion.HALF : type.getPortion();
        validatePeriod(start, end, type, portion);
        // 날짜 범위(과거·먼 미래)는 하루씩 세기 전에 먼저 본다: 9999년 같은 날짜도 계산 없이 바로 거부
        validateDateRange(employee, type, start, end, policy, forced);
        // 확정된 휴직 기간과 하루라도 겹치면 막는다. 인사관리자 강제 등록도 마찬가지다(휴직 결정 7). 결재 대기 휴직 기간도 막는다
        // (2026-11-20 점검 L5, 사용자 결정): 휴직은 늘 하루 단위라 같은 날 나눠 쓰는 조합이 없고, 막지 않으면 늦은 승인 동안
        // 시간차를 넣어 월차를 지킬 수 있었다. 반대로 휴가가 있는 날의 휴직 신청은 그대로 받고 확정 때 정리한다.
        // 미리보기와 실제 신청이 모두 이 길을 지난다
        absenceLookup.approvedOverlapping(employeeId, start, end).ifPresent(absence -> {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, AbsenceStatusLookup.leaveBlockedMessage(absence));
        });
        absenceLookup.pendingOverlapping(employeeId, start, end).ifPresent(absence -> {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    AbsenceStatusLookup.leaveBlockedByPendingMessage(absence));
        });
        Integer hours = hoursFor(type, requestedHours);
        LeaveTimes.TimeWindow time = hourlyTime(hours, startTime, preview);

        Set<LocalDate> holidays = holidaysBetween(start, end);
        // 시작일은 근무일이어야 한다(반차 포함). 기간 중간·끝의 주말·공휴일은 허용하고 차감에서만 뺀다.
        if (!workdayCalculator.isWorkday(start, holidays)) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    "시작일이 주말 또는 공휴일입니다. 근무일부터 신청해 주세요.");
        }
        // 미리보기에서 아직 규정을 고르지 않았으면 규정 검사를 건너뛴다(null)
        List<SpecialLeaveRule> rules = preview && specialRuleId == null ? null : leaveTypeService.specialRulesOf(type);
        // 달력일 기준 규정을 고른 종일 신청은 기간의 주말·공휴일도 일수로 센다(반일 규정 반차는 그대로 0.5일)
        boolean calendarDays = portion == DayPortion.FULL && rules != null && rules.stream()
                .anyMatch(r -> r.getId().equals(specialRuleId) && r.isCalendarDays());
        BigDecimal days = calendarDays
                ? BigDecimal.valueOf(workdayCalculator.countCalendarDays(start, end))
                : workdayCalculator.computeLeaveDays(start, end, portion, holidays, hours);
        if (days.signum() <= 0) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, "주말과 공휴일에는 휴가를 신청할 수 없습니다.");
        }

        SpecialLeaveRule specialRule = rules == null
                ? null
                : resolveSpecialRule(type, rules, specialRuleId, days, halfDayPart);
        String limitWarning = specialRule == null ? null : checkAnnualLimit(employee, specialRule, start, forced);

        validateNoOverlap(requestRepository.findActiveOverlapping(employeeId, start, end), portion,
                halfDayPart != null ? halfDayPart : type.halfDayPart(), time, days, true);

        if (!forced) {
            validateUsagePolicy(employee, type, start, end, portion, days, policy, earlierSpans);
        }
        // 시작일이 속한 연차 기간. 기산일을 걸치면 기산일부터의 날짜분은 다음 기간에서 뺀다(nextPeriodDeduction)
        int appliedYear = periods.yearOf(employee.getHireDate(), start, policy);

        // 미리보기는 잔액 행을 만들지 않고 같은 값으로 계산한다(persist=false). 실제 신청은 지금처럼 만든다
        boolean persist = !preview;
        if (type.isRequiresAnnualExhausted()) {
            requireWithinOnePeriod(employee, type, appliedYear, end, policy, false);
            requireAnnualExhausted(employeeId, appliedYear, type, false, persist);
        }

        // 실제 차감액 = 근무일수 × 휴가유형 deductDays (반차는 deductDays, 비차감 유형은 0)
        BigDecimal deduction = workdayCalculator.deductionFor(type, days);
        BigDecimal nextPart = periods.nextPeriodDeduction(employee.getHireDate(), appliedYear, type, start, end,
                holidays, hours, policy, calendarDays);
        BigDecimal currentPart = deduction.subtract(nextPart);

        if (type.isDeductFromAnnual()) {
            BigDecimal available = available(employee, appliedYear, policy, persist)
                    .subtract(pendingOf(employeeId, appliedYear, extraPending));
            // 차감 뒤 잔여가 바닥(마이너스 허용이면 −상한, 아니면 0) 아래로 가면 막는다. 기산일을 걸친 다음 기간 몫도 같다
            String shortfall = balanceShortfall(employee, appliedYear, currentPart, available, policy, false);
            if (shortfall == null && nextPart.signum() > 0) {
                BigDecimal nextAvailable = available(employee, appliedYear + 1, policy, persist)
                        .subtract(pendingOf(employeeId, appliedYear + 1, extraPending));
                shortfall = balanceShortfall(employee, appliedYear + 1, nextPart, nextAvailable, policy, false);
            }
            if (shortfall != null) {
                if (!forced) {
                    throw new BusinessException(ErrorCode.INSUFFICIENT_LEAVE_BALANCE, shortfall);
                }
                // 인사관리자 강제 등록은 잔여가 모자라도 막지 않고, 등록 창에서 확인받는다. 당겨쓰기 상한을 넘을 때(2026-10-21)에
                // 더해 당겨쓰기가 꺼져 있어도 그렇다(2026-10-26 사용자 결정: 정책에 어긋나도 등록되어야 강제 등록). 모자란 만큼은
                // 마이너스 잔여(당겨쓴 연차)가 되어 다음 기간에서 갚는다
                String overLimit = policy.isAllowNegative()
                        ? "당겨쓰기 한도(" + plain(policy.getNegativeLimitDays()) + "일)를 넘습니다. " + shortfall
                        : shortfall + " 등록하면 모자란 만큼은 당겨쓴 연차가 되어 다음 연차 기간에서 갚습니다.";
                limitWarning = limitWarning == null ? overLimit : limitWarning + "\n" + overLimit;
            }
        }
        int workdays = calendarDays ? days.intValue() : workdayCalculator.countWorkdays(start, end, holidays);
        return new Plan(days, workdays, deduction, appliedYear, nextPart, specialRule, halfDayPart, limitWarning,
                time);
    }

    /** 연간 사용 횟수에 세는 신청: 결재 대기 · 승인 · 취소 요청 중 */
    private static final Set<LeaveRequestStatus> SPECIAL_LIMIT_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    /**
     * 경조사·공가 규정의 연간 사용 횟수 검사(예: 생일 반차 연 1회). 1년은 달력 연도(1~12월), 휴가 시작일 기준.
     * 직원 신청·미리보기는 넘으면 거부하고, 인사관리자 직접 등록(forced)은 막지 않고 안내 문구를 돌려준다.
     * 같은 직원의 신청이 동시에 들어와도 직원 잠금({@link #lockEmployee})으로 하나씩 센다. 승인 때 다시 센다
     * ({@link #checkAnnualLimitOnApproval}).
     *
     * @return 직접 등록이 횟수를 넘을 때의 안내(그 외 null)
     */
    private String checkAnnualLimit(Employee employee, SpecialLeaveRule rule, LocalDate start, boolean forced) {
        Integer limit = rule.getAnnualLimit();
        if (limit == null) {
            return null;
        }
        int year = start.getYear();
        long used = requestRepository.countSpecialRuleUses(employee.getId(), rule.getId(), SPECIAL_LIMIT_STATUSES,
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        if (used < limit) {
            return null;
        }
        String usedText = annualLimitText(rule) + employee.getName() + "님은 " + year + "년에 이미 " + used + "회 신청";
        if (!forced) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT, usedText + "해 더 신청할 수 없습니다.");
        }
        // 인사관리자 직접 등록은 막지 않고 확인을 받으므로 "더 신청할 수 없다"고 쓰지 않는다
        return usedText + "했습니다.";
    }

    /** 승인 때 세는 신청: 승인 · 취소 요청 중(이미 쓴 것). 결재 대기끼리는 먼저 승인되는 쪽이 쓴다 */
    private static final Set<LeaveRequestStatus> SPECIAL_LIMIT_USED_STATUSES = EnumSet.of(
            LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    /**
     * 승인 시점에 경조사·공가 규정의 연간 사용 횟수를 다시 센다(점검 L5). 그해(달력 연도, 시작일 기준) 승인된 같은 규정이
     * 이미 횟수만큼 있으면 결재자가 누구든 승인을 막는다. 꼭 넣어야 하면 인사관리자가 강제 등록(경고 확인)을 쓴다.
     * 승인하는 이 신청은 아직 결재 대기라 세지 않는다. 규정이 지워졌거나 횟수 제한이 없으면 그대로 승인한다.
     */
    private void checkAnnualLimitOnApproval(LeaveRequest request) {
        Long ruleId = request.getSpecialRuleId();
        if (ruleId == null) {
            return;
        }
        SpecialLeaveRule rule = leaveTypeService.specialRulesOf(request.getLeaveType()).stream()
                .filter(r -> r.getId().equals(ruleId)).findFirst().orElse(null);
        if (rule == null || rule.getAnnualLimit() == null) {
            return;
        }
        Employee applicant = request.getEmployee();
        int year = request.getStartDate().getYear();
        long used = requestRepository.countSpecialRuleUses(applicant.getId(), ruleId, SPECIAL_LIMIT_USED_STATUSES,
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        if (used >= rule.getAnnualLimit()) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT, annualLimitText(rule)
                    + applicant.getName() + "님은 " + year + "년에 이미 " + used + "회 승인되어 이 신청은 승인할 수 없습니다.");
        }
    }

    private static String annualLimitText(SpecialLeaveRule rule) {
        return KoreanParticles.topic(rule.getName()) + " 1년(1~12월)에 " + rule.getAnnualLimit() + "회만 쓸 수 있습니다. ";
    }

    /**
     * 직원 한 명의 휴가 신청·강제 등록·승인을 한 번에 하나씩 하게 한다(점검 L5, 트랜잭션이 끝나면 풀린다).
     * 경조사·공가 규정의 연간 횟수처럼 세어 본 뒤 저장하는 검사를 같은 직원의 요청 두 개가 동시에 통과하지 못하게 한다.
     * 트랜잭션 앞쪽, 검사용 조회보다 먼저 부른다. 한 트랜잭션에서 두 직원을 잠그지 않는다(서로 기다리는 일이 없게).
     * 미리보기는 저장하지 않으므로 잠그지 않는다.
     */
    private void lockEmployee(Long employeeId) {
        requestRepository.lockEmployee(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS, Long.hashCode(employeeId));
    }

    /**
     * 신청자의 결재 경로(신청 화면 안내용). 상위 결재 팀장이 있으면 그 팀장, 본인이 자가 승인할 수 있으면(최상위 부서 팀장·
     * 인사관리자) 본인, 그 외(팀장이 없는 부서)는 인사관리자. 어느 경우든 인사관리자도 결재할 수 있다.
     */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.ApprovalRoute approvalRoute(Long employeeId) {
        Employee employee = employeeService.getEntity(employeeId);
        Employee lead = leadApproverOf(employee);
        if (lead != null) {
            return new LeaveRequestDtos.ApprovalRoute(LeaveRequestDtos.ApproverKind.LEAD, lead.getName());
        }
        return new LeaveRequestDtos.ApprovalRoute(canSelfApprove(employee)
                ? LeaveRequestDtos.ApproverKind.SELF : LeaveRequestDtos.ApproverKind.HR, null);
    }

    /**
     * 휴가 종류별 신청 가능 여부(신청 화면 안내용). 정책·병가 조건만 본다(기간·잔액 검사는 신청 때).
     *
     * @param startDate 신청 예정 시작일(적용 연도 판단). 없으면 오늘
     */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.Eligibility eligibility(Long employeeId, Long leaveTypeId, LocalDate startDate) {
        return eligibility(employeeId, leaveTypeId, startDate, null, null, null);
    }

    /**
     * 신청 가능 여부. 시작일과 종료일을 모두 주면 신청 미리보기: 신청과 같은 계산({@link #plan})으로
     * 기간 근무일·연차 차감·신청 후 잔여를 알려 주고, 규칙 위반이면 allowed=false 와 사유를 준다. 저장하지 않는다.
     * 종료일이 없으면 종류 단위 조건(정책·병가)만 본다.
     *
     * @param hours         시간차의 시간 수(시간차 미리보기에 필요)
     * @param specialRuleId 경조사·공가 규정(아직 안 골랐으면 null, 규정 일수 검사를 건너뛴다)
     */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.Eligibility eligibility(Long employeeId, Long leaveTypeId, LocalDate startDate,
                                                   LocalDate endDate, Integer hours, Long specialRuleId) {
        return eligibility(employeeId, leaveTypeId, startDate, endDate, hours, specialRuleId, null);
    }

    /**
     * @param halfDayPart 0.5일 경조사·공가 규정의 오전·오후(그 외 null)
     * 조회 전용: 잔액 행이 없는 연도여도 만들지 않고 실제 신청과 같은 값(빈 행 = 0)으로 계산한다.
     */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.Eligibility eligibility(Long employeeId, Long leaveTypeId, LocalDate startDate,
                                                   LocalDate endDate, Integer hours, Long specialRuleId,
                                                   HalfDayPart halfDayPart) {
        return eligibility(employeeId, leaveTypeId, startDate, endDate, hours, specialRuleId, halfDayPart, null);
    }

    /** @param startTime 시간차의 시작 시각(비어 있으면 시각 검사 없이 미리보기) */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.Eligibility eligibility(Long employeeId, Long leaveTypeId, LocalDate startDate,
                                                   LocalDate endDate, Integer hours, Long specialRuleId,
                                                   HalfDayPart halfDayPart, LocalTime startTime) {
        LeaveType type = leaveTypeService.getEntity(leaveTypeId);
        LeavePolicy policy = policyService.getActivePolicy();
        if (!type.isActive() || !policy.allows(type.getPortion())) {
            return new LeaveRequestDtos.Eligibility(false, "현재 정책에서 사용할 수 없는 휴가 종류입니다.", null);
        }
        Employee employee = employeeService.getEntity(employeeId);
        int year = periods.yearOf(employee.getHireDate(), previewBasis(employee, startDate, policy), policy);
        BigDecimal remaining = available(employee, year, policy, false);
        if (startDate != null && endDate != null) {
            return preview(employee, type, policy, startDate, endDate, hours, startTime, specialRuleId, halfDayPart,
                    remaining, Map.of(), List.of());
        }
        if (!type.isRequiresAnnualExhausted()) {
            return new LeaveRequestDtos.Eligibility(true, null, remaining);
        }
        try {
            requireAnnualExhausted(employeeId, year, type, false, false);
            return new LeaveRequestDtos.Eligibility(true, null, remaining);
        } catch (BusinessException ex) {
            return new LeaveRequestDtos.Eligibility(false, ex.getMessage(), remaining);
        }
    }

    /**
     * 신청 미리보기. 신청 후 잔여 = 잔여 − 결재 대기 차감 − 이번 차감(시작일 기간 몫).
     * 기산일을 걸치면 다음 기간 몫은 따로 알려 준다(nextPeriodDeduction).
     */
    private LeaveRequestDtos.Eligibility preview(Employee employee, LeaveType type, LeavePolicy policy,
                                                 LocalDate start, LocalDate end, Integer hours, LocalTime startTime,
                                                 Long specialRuleId, HalfDayPart halfDayPart,
                                                 BigDecimal remaining, Map<Integer, BigDecimal> extraPending,
                                                 List<DateSpan> earlierSpans) {
        Long employeeId = employee.getId();
        Plan plan;
        try {
            plan = plan(employee, type, policy, start, end, hours, startTime, specialRuleId, halfDayPart, true, false,
                    extraPending, earlierSpans);
        } catch (BusinessException ex) {
            return new LeaveRequestDtos.Eligibility(false, ex.getMessage(), remaining);
        }
        BigDecimal pending = pendingOf(employeeId, plan.appliedYear(), extraPending);
        BigDecimal currentPart = plan.deduction().subtract(plan.nextPeriodDeduction());
        BigDecimal remainingAfter = remaining.subtract(pending).subtract(currentPart);
        LeavePeriodCalculator.Period period = periods.period(employee.getHireDate(), plan.appliedYear(), policy);
        return new LeaveRequestDtos.Eligibility(true, null, remaining,
                plan.workdays(), plan.deduction(), pending, remainingAfter,
                period.start(), period.end(), plan.nextPeriodDeduction(),
                plan.time() != null ? plan.time().label() : null);
    }

    /** 결재 대기 차감 합계(저장된 신청 + 아직 저장하지 않은 앞 묶음 몫). */
    private BigDecimal pendingOf(Long employeeId, int year, Map<Integer, BigDecimal> extraPending) {
        return requestRepository.sumPendingDeductedDays(employeeId, year)
                .add(extraPending.getOrDefault(year, BigDecimal.ZERO));
    }

    // --- 여러 묶음 한 번에(달력에서 여러 날짜를 골라 신청) ---

    /**
     * 여러 묶음을 한 번에 신청한다. 묶음마다 {@link #create} 와 같은 검증·저장을 차례로 하고(앞 묶음은 결재 대기로 저장되어
     * 다음 묶음의 잔액 검사에 들어간다), 하나라도 걸리면 예외로 전부 되돌린다.
     * 신청·결재·앱 알림은 건마다 따로지만, 묶음이 둘 이상이면 신청 메일(자동 승인이면 승인 메일)은 묶음에 한 통이고
     * 건마다 나중에 오는 메일은 그 대화에 답장으로 붙는다(batch_root_id, 2026-10-23 사용자 답변).
     */
    @Transactional
    public List<LeaveRequestDtos.Response> createMany(Long employeeId, LeaveRequestDtos.CreateMany req) {
        List<DateSpan> spans = checkSpans(req.spans(), req.leaveTypeId(), req.specialRuleId(), req.halfDayPart());
        LeaveMessenger.BatchMail batch = spans.size() > 1 ? new LeaveMessenger.BatchMail() : null;
        List<LeaveRequestDtos.Response> created = new ArrayList<>();
        for (DateSpan span : spans) {
            try {
                created.add(create(employeeId, req.toCreate(span), batch));
            } catch (BusinessException ex) {
                throw span.label(ex, spans.size());
            }
        }
        if (batch != null) {
            messenger.sendBatch(batch);
        }
        return created;
    }

    /**
     * 휴가 강제 등록을 여러 묶음으로. 묶음마다 {@link #register}(바로 승인), 하나라도 걸리면 전부 되돌린다.
     * 묶음이 둘 이상이면 직원 묶음 신청({@link #createMany})처럼 batch_root_id 로 묶고, 등록 메일은 날짜마다 한 통이되 첫 날짜
     * 메일에 나머지가 답장으로 붙는다(2026-10-27 사용자 결정, 2차 테스트 M-08 피드백).
     */
    @Transactional
    public List<LeaveRequestDtos.Response> registerMany(Long registrarId, LeaveRequestDtos.RegisterMany req) {
        List<DateSpan> spans = checkSpans(req.spans(), req.leaveTypeId(), req.specialRuleId(), req.halfDayPart());
        LeaveMessenger.BatchMail batch = spans.size() > 1 ? new LeaveMessenger.BatchMail() : null;
        List<LeaveRequestDtos.Response> created = new ArrayList<>();
        for (DateSpan span : spans) {
            try {
                created.add(register(registrarId, req.toRegister(span), batch));
            } catch (BusinessException ex) {
                throw span.label(ex, spans.size());
            }
        }
        if (batch != null) {
            messenger.sendBatch(batch);
        }
        return created;
    }

    /**
     * 여러 묶음 신청 미리보기({@link #createMany} 와 같은 순서·계산, 저장 안 함). 앞 묶음이 차감할 몫은 결재 대기에 더해
     * 다음 묶음을 계산한다. 걸린 묶음에서 멈추고 그 날짜를 사유 앞에 붙인다. 조회 전용(잔액 행을 만들지 않음).
     */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.ManyEligibility eligibilityMany(Long employeeId, Long leaveTypeId, List<DateSpan> rawSpans,
                                                           Integer hours, Long specialRuleId, HalfDayPart halfDayPart) {
        return eligibilityMany(employeeId, leaveTypeId, rawSpans, hours, specialRuleId, halfDayPart, null);
    }

    /** @param startTime 시간차의 시작 시각(비어 있으면 시각 검사 없이 미리보기) */
    @Transactional(readOnly = true)
    public LeaveRequestDtos.ManyEligibility eligibilityMany(Long employeeId, Long leaveTypeId, List<DateSpan> rawSpans,
                                                           Integer hours, Long specialRuleId, HalfDayPart halfDayPart,
                                                           LocalTime startTime) {
        List<DateSpan> spans;
        try {
            spans = checkSpans(rawSpans, leaveTypeId, specialRuleId, halfDayPart);
        } catch (BusinessException ex) {
            return new LeaveRequestDtos.ManyEligibility(false, ex.getMessage(), List.of());
        }
        LeaveType type = leaveTypeService.getEntity(leaveTypeId);
        LeavePolicy policy = policyService.getActivePolicy();
        if (!type.isActive() || !policy.allows(type.getPortion())) {
            return new LeaveRequestDtos.ManyEligibility(false, "현재 정책에서 사용할 수 없는 휴가 종류입니다.", List.of());
        }
        Employee employee = employeeService.getEntity(employeeId);
        Map<Integer, BigDecimal> extraPending = new HashMap<>();
        List<DateSpan> earlier = new ArrayList<>();
        List<LeaveRequestDtos.Eligibility> items = new ArrayList<>();
        for (DateSpan span : spans) {
            LeaveRequestDtos.Eligibility e = preview(employee, type, policy, span.startDate(), span.endDate(), hours,
                    startTime, specialRuleId, halfDayPart, available(employee, periods.yearOf(employee.getHireDate(),
                            previewBasis(employee, span.startDate(), policy), policy), policy, false),
                    extraPending, List.copyOf(earlier));
            items.add(e);
            if (!e.allowed()) {
                String reason = spans.size() > 1 ? span.label() + ": " + e.reason() : e.reason();
                return new LeaveRequestDtos.ManyEligibility(false, reason, items);
            }
            // 통과한 날짜는 신청할 수 있는 범위 안이라 기간을 셀 수 있다
            int year = periods.yearOf(employee.getHireDate(), span.startDate(), policy);
            // 실제 신청은 앞 날짜를 저장한 뒤 다음 날짜를 보므로 저장된 휴가로 합쳐진다. 미리보기는 저장하지 않아 따로 넘긴다
            earlier.add(span);
            if (type.isDeductFromAnnual()) {
                BigDecimal next = e.nextPeriodDeduction() != null ? e.nextPeriodDeduction() : BigDecimal.ZERO;
                extraPending.merge(year, e.deduction().subtract(next), BigDecimal::add);
                if (next.signum() > 0) {
                    extraPending.merge(year + 1, next, BigDecimal::add);
                }
            }
        }
        return new LeaveRequestDtos.ManyEligibility(true, null, items);
    }

    /**
     * 묶음 목록 검사: 정렬·겹침·개수({@link DateSpan#normalize}), 그리고 하루만 신청하는 경우(반차·시간차·반일 규정)와
     * 경조사·공가 규정은 묶음 하나만. 규정 일수를 묶음마다 세면 나눠 신청해 규정보다 많이 쓸 수 있어서다.
     */
    private List<DateSpan> checkSpans(List<DateSpan> raw, Long leaveTypeId, Long specialRuleId,
                                      HalfDayPart halfDayPart) {
        List<DateSpan> spans = DateSpan.normalize(raw);
        if (spans.size() > 1) {
            LeaveType type = leaveTypeService.getEntity(leaveTypeId);
            if (type.getPortion() != DayPortion.FULL || halfDayPart != null) {
                throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                        "반차·시간차는 날짜 하나만 신청할 수 있습니다.");
            }
            if (specialRuleId != null) {
                throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                        KoreanParticles.topic(type.getName()) + " 이어진 날짜 하나로 신청해 주세요.");
            }
        }
        return spans;
    }

    /**
     * 내 휴가 신청 목록(신청한 때 최신순).
     *
     * @param includePast false 면 이미 지나간 휴가(끝나는 날이 어제 이전)는 뺀다. 오늘 쓰는 중인 휴가는 남는다
     */
    @Transactional(readOnly = true)
    public Page<LeaveRequestDtos.Response> myRequests(Long employeeId, boolean includePast, Pageable pageable) {
        Page<LeaveRequest> page = includePast
                ? requestRepository.findByEmployeeIdOrderByCreatedAtDescIdDesc(employeeId, pageable)
                : requestRepository.findByEmployeeIdAndEndDateGreaterThanEqualOrderByCreatedAtDescIdDesc(
                        employeeId, LocalDate.now(clock), pageable);
        return page.map(LeaveRequestDtos.Response::from);
    }

    /**
     * 결재함 "휴가 목록": 캘린더에서만 보이던 휴가를 목록으로 찾는다. 순서는 마지막으로 바뀐 때 최신순
     * ({@link LeaveRequestSearch#LATEST_ACTIVITY_FIRST}).
     * 인사관리자·시스템 관리자는 전 직원, 팀장은 맡은 부서(하위 포함) 소속 직원만. 맡은 부서가 없으면 빈 목록.
     * 검색 조건은 {@link LeaveRequestSearch}.
     */
    @Transactional(readOnly = true)
    public Page<LeaveRequestDtos.Response> search(Long callerId, String keyword, Set<LeaveRequestStatus> statuses,
                                                  LocalDate from, LocalDate to, Collection<Long> departmentIds,
                                                  int page, int size) {
        Employee caller = employeeService.getEntity(callerId);
        LeadScope scope = isHrApprover(caller) ? null : leadScope(caller);
        PageRequest pageable = PageRequest.of(page, size, LeaveRequestSearch.LATEST_ACTIVITY_FIRST);
        if (scope != null && scope.isEmpty()) {
            return Page.empty(pageable);
        }
        boolean noKeyword = SearchKeywords.tokens(keyword).isEmpty();
        List<DepartmentNode> departments = noKeyword ? List.of()
                : departmentRepository.findAll().stream()
                        .map(d -> new DepartmentNode(d.getId(),
                                d.getParent() != null ? d.getParent().getId() : null, d.getName()))
                        .toList();
        List<EmployeeText> employees = noKeyword ? List.of() : employeeService.searchTexts();
        return requestRepository.findAll(
                        LeaveRequestSearch.of(keyword, statuses, from, to,
                                scope != null ? scope.departmentIds() : null,
                                scope != null ? scope.superiorIds() : Set.of(), departmentIds, departments, employees),
                        pageable)
                .map(LeaveRequestDtos.Response::from);
    }

    /**
     * 결재자가 처리할 목록(대기·취소 요청).
     * <ul>
     *   <li>인사관리자·시스템 관리자: 전 직원(본인 포함)</li>
     *   <li>팀장: 맡은 부서(하위 포함) 직원의 신청. 본인 신청은 최상위 부서 팀장일 때만(자가 승인)</li>
     * </ul>
     * 둘 다인 사람은 합쳐서(중복 없이) 본다. 결재가 들어온 때({@link LeaveRequest#requestedAt}) 최신순.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestDtos.Response> pendingForApprover(Long approverId) {
        Employee approver = employeeService.getEntity(approverId);
        LeavePolicy policy = policyService.getActivePolicy();
        return approvalQueue(approver).stream()
                .sorted(java.util.Comparator.comparing(LeaveRequest::requestedAt,
                                java.util.Comparator.nullsLast(java.util.Comparator.<Instant>reverseOrder()))
                        .thenComparing(LeaveRequest::getId, java.util.Comparator.reverseOrder()))
                .map(r -> LeaveRequestDtos.Response.from(r)
                        .withInbox(r.getEmployee().getId().equals(approverId), teamLimitWarning(r, policy)))
                .toList();
    }

    /** 이 결재자가 처리할 신청(대기·취소 요청). 결재함 목록과 철회 안내 메일의 남은 건수가 같은 기준을 쓴다. */
    private List<LeaveRequest> approvalQueue(Employee approver) {
        boolean hr = isHrApprover(approver);
        java.util.Collection<Long> targets = routing.inboxEmployeeIds(approver);
        if (!hr && targets.isEmpty()) {
            return List.of(); // 맡은 부서가 없는 팀장 역할자
        }
        return requestRepository.findForApproval(targets,
                        EnumSet.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED)).stream()
                .filter(r -> canApprove(approver, r))
                .toList();
    }

    /**
     * 캘린더 날짜 상세용: 그날에 걸친 휴가 목록(부서·이름 순).
     * <ul>
     *   <li>승인(취소 요청 중 포함): 캘린더처럼 모두에게 보인다</li>
     *   <li>결재 대기: 본인, 그 신청을 결재할 수 있는 사람(인사관리자·시스템 관리자·담당 팀장)에게만</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public List<LeaveRequestDtos.DayLeave> leavesOnDay(Long callerId, LocalDate date) {
        Employee caller = employeeService.getEntity(callerId);
        Predicate<LeaveRequest> typeVisible = leaveTypeVisibility(callerId);
        return requestRepository.findByStatusInOverlapping(EnumSet.of(LeaveRequestStatus.PENDING,
                        LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED), date, date).stream()
                .filter(r -> !r.isAwaitingApproval() || r.getEmployee().getId().equals(callerId)
                        || canApprove(caller, r))
                .sorted(java.util.Comparator
                        .comparing((LeaveRequest r) -> r.getEmployee().getDepartment() != null
                                        ? r.getEmployee().getDepartment().getName() : null,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(r -> r.getEmployee().getName()))
                .map(r -> {
                    LeaveRequestDtos.DayLeave leave = LeaveRequestDtos.DayLeave.from(r, r.getEmployee().getId().equals(callerId));
                    return typeVisible.test(r) ? leave : leave.withHiddenType();
                })
                .toList();
    }

    /**
     * 다른 직원의 데이터(연차 잔액 등) 조회 권한 검증.
     * 본인 · 관리자 · 대상자의 팀장(하위 부서 포함)만 허용. 그 외 FORBIDDEN.
     */
    @Transactional(readOnly = true)
    public void assertCanViewEmployeeData(Long callerId, Long targetEmployeeId) {
        if (callerId.equals(targetEmployeeId)) {
            return;
        }
        Employee caller = employeeService.getEntity(callerId);
        Employee target = employeeService.getEntity(targetEmployeeId);
        if (!isHrApprover(caller) && !leadScope(caller).covers(target)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    /**
     * 승인. 결재 권한({@link #canApprove})이 있는 한 명이 승인하면 바로 확정된다(잔액 차감·캘린더 등록).
     * 자가 승인(최상위 부서 팀장·인사관리자 본인 신청)은 감사 로그에 따로 남긴다.
     */
    @Transactional
    public LeaveRequestDtos.Response approve(Long requestId, Long approverId) {
        LeaveRequest request = getRequest(requestId);
        // 같은 직원의 두 신청을 동시에 승인해도 아래 재확인(연간 횟수)이 앞 승인을 보게 한다.
        // 같은 신청을 두 번 승인하는 경우는 @Version 이 막는다
        lockEmployee(request.getEmployee().getId());
        Employee approver = employeeService.getEntity(approverId);
        // 잠금을 기다리는 동안 다른 결재자가 먼저 처리했을 수 있다. 위에서 읽은 신청은 잠금 전 값이라 상태를 DB 에서
        // 다시 읽는다: 예전에는 그대로 검사로 넘어가 "승인 시점 잔여 연차가 부족합니다"처럼 엉뚱한 문구가 났다(오류 분석 L3)
        if (!request.isAwaitingApproval()
                || requestRepository.findCurrentStatus(requestId).filter(s -> s != LeaveRequestStatus.PENDING).isPresent()) {
            throw new BusinessException(ErrorCode.LEAVE_NOT_PENDING, "이미 처리된 신청입니다. 목록을 새로고침해 주세요.");
        }
        requireApprover(approver, request);
        checkApprovable(request);
        confirmApproval(request, approver, false);

        messenger.approved(request, approver, informedLead(request, approver));
        if (request.getEmployee().getId().equals(approverId)) {
            // 이 줄이 요청의 결과를 다 적으므로 같은 요청의 "휴가 승인" 줄은 따로 남기지 않는다(강제 취소와 같다)
            auditAfterCommit("self_approve", request, "자가 승인: " + summary(request), true);
        }
        return LeaveRequestDtos.Response.from(request);
    }

    /**
     * 승인 검사: 신청자 퇴사 여부, 연차 사용 금지 기간, 경조사·공가 규정 연간 횟수, 이미 승인된 휴가와의 겹침,
     * 승인 시점 잔여 연차, 병가 조건.
     * 인사관리자 강제 등록은 이 검사를 거치지 않는다(금지 기간에도 등록할 수 있다).
     * 잔액·상태는 바꾸지 않는다(잔액 행이 없으면 빈 행을 만드는 것만 한다). 걸리면 BusinessException.
     * 사람의 승인과 자동 승인이 같이 쓴다: 검사가 모두 끝난 뒤에만 {@link #confirmApproval} 로 바꾸므로, 자동 승인이
     * 검사에 걸려도 반쯤 처리된 채로 남지 않는다.
     */
    private void checkApprovable(LeaveRequest request) {
        // 결재 대기 중에 퇴사 처리된 직원의 휴가는 승인하지 않는다: 승인하면 연차를 빼고 캘린더에 올리고 참조 메일까지
        // 나간다. 반려·취소는 그대로 된다(포상 승인과 같은 규칙, Fable 점검 2026-11-12 L6)
        if (request.getEmployee().getStatus() == EmployeeStatus.RESIGNED) {
            throw new BusinessException(ErrorCode.CONFLICT, "퇴사한 직원의 휴가는 승인할 수 없습니다. 반려해 주세요.");
        }
        // 신청한 뒤 금지 기간이 생겼는데 결재 대기로 남은 신청(금지 기간 저장과 같은 때 낸 신청 등)은 승인하지 않는다.
        // 금지 기간 저장은 그때 보이는 결재 대기를 자동 반려하지만, 아직 커밋되지 않은 신청은 못 본다(오류 분석 L4)
        if (!request.getLeaveType().isAllowedDuringBlackout()
                && blackoutPeriodRepository.existsOverlap(request.getStartDate(), request.getEndDate())) {
            throw new BusinessException(ErrorCode.LEAVE_BLACKOUT,
                    "연차 사용 금지 기간과 겹쳐 승인할 수 없습니다. 반려해 주세요.");
        }
        checkAnnualLimitOnApproval(request);
        // 동시에 같은 날을 두 번 신청하면(더블클릭·탭 두 개) 둘 다 결재 대기가 될 수 있다.
        // 승인할 때 이미 승인된(취소 요청 중 포함) 휴가와 다시 겹침 규칙을 확인해 두 번 차감되지 않게 한다.
        // 취소 요청 중인 휴가는 아직 승인된 휴가로 본다: 신청 때의 "취소 요청 중이면 모두 막음"을 여기서도 쓰면, 오전 반차를
        // 취소 요청하는 동안 먼저 낸 오후 반차를 승인할 수 없었다(오류 분석 L2)
        validateNoOverlap(requestRepository.findActiveOverlapping(request.getEmployee().getId(),
                        request.getStartDate(), request.getEndDate()).stream()
                        .filter(r -> !r.getId().equals(request.getId()) && !r.isAwaitingApproval())
                        .toList(),
                request.getPortion(), request.halfSide(), timeOf(request), request.getDays(), false);

        // 신청 때 정해 저장한 차감액으로 판단한다. 그 사이 종류의 차감 방식이 바뀌어도 승인·취소가 같은 양을 쓰게
        if (request.getDeductedDays().signum() > 0) {
            LeavePolicy policy = policyService.getActivePolicy();
            Employee applicant = request.getEmployee();
            int year = request.getAppliedYear();
            BigDecimal deduction = request.getCurrentPeriodDeductedDays();
            BigDecimal nextPart = request.getNextPeriodDeductedDays();
            // 승인 시점 재검증: 그 사이 잔액이 줄어 초과되면 차단(동시 승인 over-spend 방지, @Version 과 병행).
            // 마이너스 허용이면 당겨쓰기 상한까지 본다(예전에는 검사를 통째로 건너뛰었다)
            String shortfall = balanceShortfall(applicant, year, deduction, available(applicant, year, policy, true),
                    policy, true);
            if (shortfall == null && nextPart.signum() > 0) {
                shortfall = balanceShortfall(applicant, year + 1, nextPart,
                        available(applicant, year + 1, policy, true), policy, true);
            }
            if (shortfall != null) {
                throw new BusinessException(ErrorCode.INSUFFICIENT_LEAVE_BALANCE, shortfall);
            }
        }
        if (request.getLeaveType().isRequiresAnnualExhausted()) {
            // 신청 후 상황이 바뀌었을 수 있으므로 승인 시점에 조건을 다시 확인한다. 남은 연차(1일 미만)는 그대로 둔다
            // (2026-10-27 사용자 결정, 예전에는 승인할 때 소멸)
            // 기산일을 걸친 병가는 이 검사가 생기기 전에 결재 대기로 들어온 것도 승인하지 않는다(Fable 점검 2026-11-12 M4)
            requireWithinOnePeriod(request.getEmployee(), request.getLeaveType(), request.getAppliedYear(),
                    request.getEndDate(), policyService.getActivePolicy(), true);
            requireAnnualExhausted(request.getEmployee().getId(), request.getAppliedYear(),
                    request.getLeaveType(), true, true);
        }
    }

    /**
     * 검사({@link #checkApprovable})를 통과한 신청을 승인 상태로: 연차 차감, 상태, 캘린더 등록.
     *
     * @param approver 결재자(자동 승인의 최상위 부서 팀장 공석 설정이면 null)
     * @param auto     자동 승인이면 true(신청에 자동 승인 표시)
     */
    private void confirmApproval(LeaveRequest request, Employee approver, boolean auto) {
        // 저장된 차감액만큼 뺀다(0이면 아무것도 안 함). 취소 때 돌려주는 양과 같다
        LeaveCharges.charge(balanceService, request);
        if (auto) {
            request.autoApprove(approver, clock.instant());
        } else {
            request.approve(approver, clock.instant());
        }
        createCalendarEvent(request);
    }

    /** 반려. 승인과 같은 결재 권한. */
    @Transactional
    public LeaveRequestDtos.Response reject(Long requestId, Long approverId, String reason) {
        LeaveRequest request = getRequest(requestId);
        Employee approver = employeeService.getEntity(approverId);
        if (!request.isAwaitingApproval()) {
            throw new BusinessException(ErrorCode.LEAVE_NOT_PENDING, "이미 처리된 신청입니다.");
        }
        requireApprover(approver, request);
        request.reject(approver, reason, clock.instant());
        messenger.rejected(request, approver, reason);
        return LeaveRequestDtos.Response.from(request);
    }

    /**
     * 취소 처리.
     * <ul>
     *   <li>대기(PENDING): 본인·인사관리자 → 즉시 취소. 본인이 철회하면 결재자에게, 인사관리자가 취소하면 신청자에게 안내</li>
     *   <li>승인(APPROVED), 본인: 시작일 전까지만 취소 요청(결재자 결재 대기). 인사관리자 본인도 같다.
     *       취소 자동 승인이 켜져 있으면({@link #autoApprovalOf}) 취소 요청 없이 바로 확정 취소한다.
     *       인사관리자의 취소 요청은 신청처럼 결재함에서 본인(또는 다른 결재자)이 결재한다</li>
     *   <li>승인(APPROVED), 인사관리자가 다른 직원의 휴가: 시작 전후 상관없이 강제 취소. 사유가 필수이며,
     *       신청자·담당 팀장에게 알리고 감사 로그를 남긴다</li>
     *   <li>취소 요청(CANCEL_REQUESTED): 인사관리자가 다른 직원의 휴가 → 즉시 확정</li>
     * </ul>
     * 팀장은 이 경로로 다른 직원의 휴가를 직접 취소할 수 없다(취소 요청 결재는 {@link #approveCancellation}).
     */
    @Transactional
    public LeaveRequestDtos.Response cancel(Long requestId, Long requesterId, String reason) {
        return cancel(requestId, requesterId, reason, false);
    }

    /**
     * @param force 관리자가 강제 취소 창(휴가 목록·캘린더 날짜 상세)에서 보냈으면 true: 본인 휴가도 다른 직원 휴가처럼
     *              강제 취소(승인)·즉시 확정(취소 요청)한다(2026-10-27 사용자 요청: 인사관리자가 휴가 목록에서 자기 연차를
     *              강제 취소하지 못했다). 관리자가 아니면 무시한다
     */
    @Transactional
    public LeaveRequestDtos.Response cancel(Long requestId, Long requesterId, String reason, boolean force) {
        LeaveRequest request = getRequest(requestId);
        Employee requester = employeeService.getEntity(requesterId);
        boolean admin = isHrApprover(requester);
        // 강제 취소면 본인 휴가도 "다른 직원의 휴가"와 같은 길로 간다
        boolean owner = request.getEmployee().getId().equals(requesterId) && !(force && admin);
        if (!owner && !admin) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        switch (request.getStatus()) {
            case PENDING -> {
                request.cancel();
                if (owner) {
                    messenger.withdrawn(request, approversToNotify(request.getEmployee()),
                            approver -> approvalQueue(approver).size());
                } else {
                    messenger.cancelledByHr(request, requester, reason);
                }
            }
            case APPROVED -> {
                // 본인 휴가(내 휴가의 취소): 시작 전에만 취소 요청, 시작 후 불가. 취소 자동 승인 대상(본인 결재인 인사관리자·최상위 팀장,
                // 자동 승인을 켠 부서)이면 바로 확정되고, 아니면 결재함에서 결재한다.
                // 강제 취소 창에서 보낸 본인 휴가는 위에서 owner 가 아니므로 강제 취소로 간다
                if (!owner) {
                    forceCancel(request, requester, reason);
                } else if (!request.getStartDate().isAfter(LocalDate.now(clock))) {
                    throw new BusinessException(ErrorCode.LEAVE_ALREADY_STARTED);
                } else {
                    AutoApproval auto = autoApprovalOf(request.getEmployee());
                    if (auto.cancellations()) {
                        autoApproveCancel(request, reason, auto);
                    } else {
                        request.requestCancel(reason);
                        messenger.cancelRequested(request, approversToNotify(request.getEmployee()));
                    }
                }
            }
            case CANCEL_REQUESTED -> {
                if (!owner) {
                    finalizeCancel(request, requester);
                } else {
                    throw new BusinessException(ErrorCode.CONFLICT, "이미 취소 요청 상태입니다.");
                }
            }
            default -> throw new BusinessException(ErrorCode.LEAVE_NOT_PENDING,
                    "취소할 수 없는 상태입니다.");
        }
        return LeaveRequestDtos.Response.from(request);
    }

    /**
     * 인사관리자 강제 취소: 승인된 휴가를 시작 전후 상관없이 취소한다. 사유 필수.
     * 잔액·소멸분 환원, 캘린더 삭제, 신청자·담당 팀장 알림·메일, 감사 로그.
     */
    private void forceCancel(LeaveRequest request, Employee hr, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "강제 취소 사유를 입력해 주세요.");
        }
        String trimmed = reason.trim();
        requireCorrectable(request);
        restoreAndClearCalendar(request);
        request.forceCancel(trimmed);
        messenger.forceCancelled(request, hr, trimmed, informedLead(request, hr));
        // 이 줄이 요청의 결과를 다 적으므로 이벤트 로그에 요청 줄("휴가 취소")을 따로 남기지 않는다
        auditAfterCommit("force_cancel", request, "강제 취소: " + summary(request) + " / 사유: " + trimmed, true);
    }

    /** 취소 요청 승인 → 확정 취소(잔액 환원, 캘린더 삭제, 팀장 안내). 승인과 같은 결재 권한. */
    @Transactional
    public LeaveRequestDtos.Response approveCancellation(Long requestId, Long approverId) {
        LeaveRequest request = getRequest(requestId);
        Employee approver = employeeService.getEntity(approverId);
        if (!request.isCancelRequested()) {
            throw new BusinessException(ErrorCode.CONFLICT, "취소 요청 상태가 아닙니다.");
        }
        requireApprover(approver, request);
        finalizeCancel(request, approver);
        return LeaveRequestDtos.Response.from(request);
    }

    /** 취소 요청 반려 → 승인 상태로 복귀. 승인과 같은 결재 권한. */
    @Transactional
    public LeaveRequestDtos.Response rejectCancellation(Long requestId, Long approverId, String reason) {
        LeaveRequest request = getRequest(requestId);
        Employee approver = employeeService.getEntity(approverId);
        if (!request.isCancelRequested()) {
            throw new BusinessException(ErrorCode.CONFLICT, "취소 요청 상태가 아닙니다.");
        }
        requireApprover(approver, request);
        request.rejectCancel();
        messenger.cancelRejected(request, approver, reason);
        return LeaveRequestDtos.Response.from(request);
    }

    /**
     * 확정 취소 공통 처리: 잔액 환원 + 캘린더 일정 삭제 + 상태 CANCELLED + 안내.
     * 다른 사람이 처리했으면 신청자에게 취소 승인 안내(담당 팀장은 참조), 신청자 본인이 처리했으면(인사관리자의 본인 휴가)
     * 담당 팀장에게만 안내한다. 처리한 사람이 그 팀장이면 팀장 안내는 생략. 휴가 메일 참조 안내는 어느 경우든 messenger 가 보낸다.
     */
    private void finalizeCancel(LeaveRequest request, Employee actor) {
        requireCorrectable(request);
        restoreAndClearCalendar(request);
        request.cancel();
        Employee lead = informedLead(request, actor);
        if (!actor.getId().equals(request.getEmployee().getId())) {
            messenger.cancelApproved(request, actor, lead);
        } else {
            messenger.leadCancelledInfo(request, lead, actor); // 팀장이 없으면(null) 참조 안내만
        }
    }

    // --- 연차 사용 금지 기간 등록 시 기존 휴가 처리 ---

    /** 자동 반려·취소 사유 */
    public static final String BLACKOUT_REASON = "연차 사용 금지 기간 지정";
    private static final Set<LeaveRequestStatus> BLACKOUT_TARGET_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    /** 날짜 구간(양 끝 포함). */
    public record DateRange(LocalDate start, LocalDate end) {
        boolean overlaps(LocalDate from, LocalDate to) {
            return !from.isAfter(end) && !to.isBefore(start);
        }
    }

    /**
     * 금지 기간 처리 계획(저장 전 미리보기와 실제 처리가 같은 계산을 쓴다).
     *
     * @param reject 자동 반려할 결재 대기 휴가
     * @param cancel 자동 취소할 승인 휴가(취소 요청 중 포함). "모두 취소" 정책일 때만
     * @param kept   금지 기간과 겹치지만 처리하지 않는 휴가(승인 유지, 늘려 수정할 때 원래 기간에 있던 휴가)
     */
    public record BlackoutPlan(List<LeaveRequest> reject, List<LeaveRequest> cancel, List<LeaveRequest> kept) {
        public boolean isEmpty() {
            return reject.isEmpty() && cancel.isEmpty();
        }
    }

    /**
     * 금지 기간 [start, end] 와 겹치는 휴가를 처리 방식에 따라 나눈다(저장하지 않음).
     * <ul>
     *   <li>처리 대상: segments(등록이면 금지 기간 전체, 늘려 수정하면 새로 늘어난 날짜만)와 하루라도 겹치는 신청 건 전체</li>
     *   <li>결재 대기 → 자동 반려. 승인·취소 요청 중 → "모두 취소"면 자동 취소, "승인된 휴가만 유지"면 유지</li>
     *   <li>금지 기간에도 신청할 수 있는 종류(연차와 무관: 경조사·공가 등)는 처리하지 않는다(목록에서도 뺀다)</li>
     *   <li>오늘 전에 시작한(이미 쓰고 있거나 지난) 승인·취소 요청 중 휴가는 처리하지 않는다(유지 목록)</li>
     *   <li>결재 대기는 시작일과 상관없이 겹치면 자동 반려한다(2026-11-23 정적 점검 L12). 전에는 이미 시작한 결재 대기도
     *       유지 목록에 남았는데, 승인은 금지 기간과 겹쳐 막히고 신청자는 반려 알림도 받지 못했다. 실제로 쉰 날은 인사가 직접 등록한다</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public BlackoutPlan planBlackout(LocalDate start, LocalDate end, List<DateRange> segments,
                                     BlackoutConflictMode mode) {
        List<LeaveRequest> reject = new ArrayList<>();
        List<LeaveRequest> cancel = new ArrayList<>();
        List<LeaveRequest> kept = new ArrayList<>();
        List<LeaveRequest> candidates = requestRepository.findByStatusInOverlapping(BLACKOUT_TARGET_STATUSES, start, end)
                .stream()
                .filter(r -> !r.getLeaveType().isAllowedDuringBlackout())
                .sorted(Comparator.comparing(LeaveRequest::getStartDate)
                        .thenComparing(r -> r.getEmployee().getName()))
                .toList();
        LocalDate today = LocalDate.now(clock);
        for (LeaveRequest r : candidates) {
            boolean inSegment = segments.stream().anyMatch(s -> s.overlaps(r.getStartDate(), r.getEndDate()));
            if (inSegment && r.isAwaitingApproval()) {
                reject.add(r); // 결재 대기는 이미 시작했어도 반려한다(금지 기간과 겹쳐 승인할 길이 없다)
            } else if (r.getStartDate().isBefore(today)) {
                kept.add(r); // 이미 시작했거나 지난 승인 휴가는 건드리지 않는다(지난 날짜를 금지 기간에 넣어도 쓴 연차가 돌아오지 않게)
            } else if (inSegment && mode == BlackoutConflictMode.CANCEL_ALL) {
                cancel.add(r);
            } else {
                kept.add(r);
            }
        }
        return new BlackoutPlan(reject, cancel, kept);
    }

    /**
     * 금지 기간 등록·늘려 수정할 때 겹치는 휴가를 처리한다({@link #planBlackout}). 금지 기간 저장과 같은 트랜잭션.
     * 처리자는 금지 기간을 등록·수정한 관리자. 한 건마다 당사자에게 알림·메일(커밋 뒤)을 보내고 감사 로그를 남긴다.
     * <ul>
     *   <li>자동 반려: 기존 반려 메일(신청자)</li>
     *   <li>자동 취소: 연차·소멸분 환원, 캘린더 삭제, 기존 강제 취소 메일(신청자, 담당 팀장 참조)</li>
     * </ul>
     * 사유에는 금지 기간만 적는다. 금지 기간과 겹치지 않는 근무일이 있으면 메일·알림 안내 문장에 오늘부터의 날짜는 다시 신청하고
     * 지난 날짜는 인사관리자에게 등록을 요청하라고 쓴다({@link LeaveMailTemplates.BlackoutLeftover}).
     */
    @Transactional
    public BlackoutPlan applyBlackout(String name, LocalDate start, LocalDate end, List<DateRange> segments,
                                      BlackoutConflictMode mode, Long actorId) {
        BlackoutPlan plan = planBlackout(start, end, segments, mode);
        if (plan.isEmpty()) {
            return plan;
        }
        Employee actor = employeeService.getEntity(actorId);
        String reason = BLACKOUT_REASON + " (" + name + ", " + start + " ~ " + end + ")";
        for (LeaveRequest r : plan.reject()) {
            r.reject(actor, reason, clock.instant());
            messenger.blackoutRejected(r, actor, reason, blackoutLeftover(r, start, end));
            auditAfterCommit("blackout_reject", r, "금지 기간 자동 반려: " + summary(r) + " / " + name);
        }
        for (LeaveRequest r : plan.cancel()) {
            restoreAndClearCalendar(r);
            r.forceCancel(reason);
            messenger.blackoutCancelled(r, actor, start + " ~ " + end, reason, blackoutLeftover(r, start, end),
                    informedLead(r, actor));
            auditAfterCommit("blackout_cancel", r, "금지 기간 자동 취소: " + summary(r) + " / " + name);
        }
        return plan;
    }

    /** 휴가 기간 중 휴직 기간 밖의 근무일이 있는지: 있으면 그 날은 다시 신청(휴직 중이면 인사관리자 등록)하라고 안내한다. */
    private boolean hasWorkdayOutside(LeaveRequest r, LocalDate start, LocalDate end) {
        return blackoutLeftover(r, List.of(new DateSpan(start, end))) != LeaveMailTemplates.BlackoutLeftover.NONE;
    }

    /**
     * 휴가 기간 중 어느 금지 기간 묶음에도 들지 않는 근무일이 언제인지. 오늘(서울)부터의 근무일은 다시 신청할 수 있고,
     * 지난 근무일은 직원이 신청할 수 없어 인사관리자 등록 안내로 간다(2026-11-24 최종 점검 L3: 전에는 지난 날도 "다시 신청"으로 셌다).
     */
    private LeaveMailTemplates.BlackoutLeftover blackoutLeftover(LeaveRequest r, List<DateSpan> spans) {
        Set<LocalDate> holidays = holidaysBetween(r.getStartDate(), r.getEndDate());
        LocalDate today = LocalDate.now(clock);
        boolean future = false;
        boolean past = false;
        for (LocalDate d = r.getStartDate(); !d.isAfter(r.getEndDate()); d = d.plusDays(1)) {
            LocalDate day = d;
            if (spans.stream().noneMatch(s -> s.overlaps(day, day)) && workdayCalculator.isWorkday(d, holidays)) {
                if (d.isBefore(today)) {
                    past = true;
                } else {
                    future = true;
                }
            }
        }
        return LeaveMailTemplates.BlackoutLeftover.of(future, past);
    }

    private LeaveMailTemplates.BlackoutLeftover blackoutLeftover(LeaveRequest r, LocalDate start, LocalDate end) {
        return blackoutLeftover(r, List.of(new DateSpan(start, end)));
    }

    /**
     * 여러 묶음으로 새로 등록하는 금지 기간의 처리 계획(달력에서 여러 날짜를 골라 등록). 묶음마다 {@link #planBlackout} 을
     * 하고 합친다: 한 휴가가 여러 묶음에 걸쳐도 한 번만, 어느 묶음에서든 처리 대상이면 처리(유지 목록에서는 뺀다).
     */
    @Transactional(readOnly = true)
    public BlackoutPlan planBlackouts(List<DateSpan> spans, BlackoutConflictMode mode) {
        java.util.LinkedHashMap<Long, LeaveRequest> reject = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<Long, LeaveRequest> cancel = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<Long, LeaveRequest> kept = new java.util.LinkedHashMap<>();
        for (DateSpan s : spans) {
            BlackoutPlan p = planBlackout(s.startDate(), s.endDate(), List.of(new DateRange(s.startDate(), s.endDate())),
                    mode);
            p.reject().forEach(r -> reject.put(r.getId(), r));
            p.cancel().forEach(r -> cancel.put(r.getId(), r));
            p.kept().forEach(r -> kept.put(r.getId(), r));
        }
        kept.keySet().removeAll(reject.keySet());
        kept.keySet().removeAll(cancel.keySet());
        Comparator<LeaveRequest> order = Comparator.comparing(LeaveRequest::getStartDate)
                .thenComparing(r -> r.getEmployee().getName());
        return new BlackoutPlan(reject.values().stream().sorted(order).toList(),
                cancel.values().stream().sorted(order).toList(), kept.values().stream().sorted(order).toList());
    }

    /**
     * 여러 묶음 금지 기간 등록의 휴가 처리({@link #planBlackouts}, 금지 기간 저장과 같은 트랜잭션). 처리 방식·알림은
     * {@link #applyBlackout} 과 같고, 사유에는 첫 묶음과 나머지 묶음 수를 적으며({@link #spansLabel}) 다시 신청 안내는
     * 어느 묶음에도 없는 근무일이 있을 때만 쓴다.
     */
    @Transactional
    public BlackoutPlan applyBlackouts(String name, List<DateSpan> spans, BlackoutConflictMode mode, Long actorId) {
        if (spans.size() == 1) {
            DateSpan s = spans.get(0);
            return applyBlackout(name, s.startDate(), s.endDate(), List.of(new DateRange(s.startDate(), s.endDate())),
                    mode, actorId);
        }
        BlackoutPlan plan = planBlackouts(spans, mode);
        if (plan.isEmpty()) {
            return plan;
        }
        Employee actor = employeeService.getEntity(actorId);
        String period = spansLabel(spans);
        String reason = BLACKOUT_REASON + " (" + name + ", " + period + ")";
        for (LeaveRequest r : plan.reject()) {
            r.reject(actor, reason, clock.instant());
            messenger.blackoutRejected(r, actor, reason, blackoutLeftover(r, spans));
            auditAfterCommit("blackout_reject", r, "금지 기간 자동 반려: " + summary(r) + " / " + name);
        }
        for (LeaveRequest r : plan.cancel()) {
            restoreAndClearCalendar(r);
            r.forceCancel(reason);
            messenger.blackoutCancelled(r, actor, period, reason, blackoutLeftover(r, spans), informedLead(r, actor));
            auditAfterCommit("blackout_cancel", r, "금지 기간 자동 취소: " + summary(r) + " / " + name);
        }
        return plan;
    }

    /**
     * 여러 묶음 금지 기간을 사유·알림에 쓰는 이름: "2026-11-02 ~ 2026-11-06 외 3묶음".
     * 묶음을 모두 늘어놓으면 15~20묶음에서 반려·취소 사유와 알림 문구(500자)를 넘어 저장이 실패했다(보안 점검 L1).
     * 31묶음·이름 100자에서도 500자 안에 든다.
     */
    static String spansLabel(List<DateSpan> spans) {
        DateSpan first = spans.get(0);
        String label = first.startDate() + " ~ " + first.endDate();
        return spans.size() > 1 ? label + " 외 " + (spans.size() - 1) + "묶음" : label;
    }

    // --- 휴직이 확정될 때 겹치는 휴가 처리(docs/decisions/2026-11-17-leave-of-absence.md 결정 7) ---

    /**
     * 휴직 확정으로 겹치는 휴가를 처리하는 계획(미리보기와 실제 처리가 같은 계산을 쓴다, {@link #planAbsenceConflicts}).
     *
     * @param reject 자동 반려할 결재 대기 휴가(날짜와 상관없이)
     * @param cancel 자동 취소하고 연차를 돌려줄 승인·취소 요청 중 휴가: 오늘이나 그 뒤에 시작하는 것
     * @param kept   그대로 두는 휴가(이미 지난 휴가): 오늘 전에 시작한 승인·취소 요청 중 휴가(아직 이어지는 것 포함).
     *               이미 쉰 날이라 기록 그대로 두고, 화면에 따로 보여 준다
     */
    public record AbsenceConflicts(List<LeaveRequest> reject, List<LeaveRequest> cancel, List<LeaveRequest> kept) {
        public boolean isEmpty() {
            return reject.isEmpty() && cancel.isEmpty();
        }
    }

    /**
     * 이 직원의 휴가 중 [start, end] 와 하루라도 겹치는 것을 나눈다(저장하지 않음). 금지 기간 처리({@link #planBlackout})와 같이
     * 일부만 겹쳐도 신청 건 전체를 처리한다. 금지 기간과 다른 점:
     * <ul>
     *   <li>종류를 가리지 않는다(휴직 기간에는 경조사·공가도 신청할 수 없다, {@link #plan} 의 휴직 겹침 검사)</li>
     *   <li>결재 대기 휴가는 날짜와 상관없이 늘 반려한다(잔여에 영향이 없다)</li>
     *   <li>승인·취소 요청 중 휴가는 시작일로 나눈다(2026-11-19 사용자 결정): 오늘 전에 시작한 것은 이미 쉰 날이라 그대로 두고
     *       ({@code kept}. 오늘 전에 시작해 아직 이어지는 휴가도 일부를 썼고 신청 건은 나눌 수 없어 그대로 둔다), 오늘이나 그 뒤에
     *       시작하는 것은 쓰지 않게 되었으니 취소하고 연차를 돌려준다. 사원 신청은 오늘부터라 모두 취소 쪽이고, 그대로 두는
     *       경우는 인사관리자의 지난 날짜 강제 등록·연장에서만 생긴다</li>
     * </ul>
     * 시작일, id 순.
     */
    @Transactional(readOnly = true)
    public AbsenceConflicts planAbsenceConflicts(Employee employee, LocalDate start, LocalDate end) {
        LocalDate today = LocalDate.now(clock);
        List<LeaveRequest> reject = new ArrayList<>();
        List<LeaveRequest> cancel = new ArrayList<>();
        List<LeaveRequest> kept = new ArrayList<>();
        requestRepository.findActiveOverlapping(employee.getId(), start, end).stream()
                .sorted(Comparator.comparing(LeaveRequest::getStartDate).thenComparing(LeaveRequest::getId))
                .forEach(r -> {
                    if (r.isAwaitingApproval()) {
                        reject.add(r);
                    } else if (r.getStartDate().isBefore(today)) {
                        kept.add(r);
                    } else {
                        cancel.add(r);
                    }
                });
        return new AbsenceConflicts(reject, cancel, kept);
    }

    /**
     * 휴직이 확정되거나(승인·자동 승인·직접 등록) 확정 기간이 늘어날 때(연장) 겹치는 휴가를 처리한다
     * ({@link #planAbsenceConflicts}). 휴직 처리와 같은 트랜잭션이다. 처리 방식·알림은 금지 기간 처리({@link #applyBlackout})를
     * 따른다: 결재 대기는 반려(신청자에게 반려 안내), 오늘이나 그 뒤에 시작하는 승인·취소 요청 중은 강제 취소(연차·소멸분 환원,
     * 캘린더 삭제, 신청자에게 안내·담당 팀장 참조, 휴가 메일 참조 안내), 건마다 이벤트 로그. 오늘 전에 시작한 승인·취소 요청 중
     * 휴가는 그대로 둔다.
     *
     * @param start        처리할 기간 시작(새로 확정되면 휴직 시작일, 연장이면 늘어난 첫날)
     * @param end          처리할 기간 끝
     * @param absenceStart 사유·안내에 쓸 휴직 전체 기간 시작
     * @param absenceEnd   사유·안내에 쓸 휴직 전체 기간 끝
     * @param typeName     사유·알림·메일 첫 문장·이벤트 로그에 쓸 휴직 종류 이름(휴직 기록에 남은 이름, 예: 육아휴직).
     *                     비어 있으면 "휴직"
     * @param actor        처리한 사람(결재자·등록·연장한 인사관리자). 팀장 공석 설정의 자동 승인이면 null(처리자 줄 없음)
     */
    @Transactional
    public AbsenceConflicts resolveAbsenceConflicts(Employee employee, LocalDate start, LocalDate end,
                                                    LocalDate absenceStart, LocalDate absenceEnd, String typeName,
                                                    Employee actor) {
        AbsenceConflicts plan = planAbsenceConflicts(employee, start, end);
        if (plan.isEmpty()) {
            return plan;
        }
        String period = absenceStart + " ~ " + absenceEnd;
        String type = typeName != null && !typeName.isBlank() ? typeName : "휴직";
        LeaveMailTemplates.Handler by = actor != null ? LeaveMessenger.handler(actor) : null;
        for (LeaveRequest r : plan.reject()) {
            String reason = absenceReason(type, period, "반려");
            r.reject(actor, reason, clock.instant());
            messenger.absenceRejected(r, by, type, period, reason, hasWorkdayOutside(r, absenceStart, absenceEnd));
            auditAfterCommit("absence_reject", r, "휴직 확정 자동 반려: " + summary(r) + " / " + type + " " + period);
        }
        for (LeaveRequest r : plan.cancel()) {
            String reason = absenceReason(type, period, "취소");
            restoreAndClearCalendar(r);
            r.forceCancel(reason);
            messenger.absenceCancelled(r, actor, by, type, period, reason,
                    hasWorkdayOutside(r, absenceStart, absenceEnd), actor != null ? informedLead(r, actor) : leadApproverOf(r.getEmployee()));
            auditAfterCommit("absence_cancel", r, "휴직 확정 자동 취소: " + summary(r) + " / " + type + " " + period);
        }
        return plan;
    }

    /**
     * 휴직으로 자동 반려·취소한 휴가의 사유: "육아휴직 기간(2027-01-04 ~ 2027-06-30)과 겹쳐 자동 반려되었습니다."
     * 본인·결재 팀장·인사관리자·시스템 관리자가 본다. 휴가 메일 참조 안내에는 사유를 넣지 않는다.
     */
    static String absenceReason(String typeName, String period, String what) {
        return typeName + " 기간(" + period + ")과 겹쳐 자동 " + what + "되었습니다.";
    }

    /** 승인 때 반영한 것 되돌리기: 연차 차감 환원, 병가 등 소멸분 환원, 캘린더 일정 삭제. */
    private void restoreAndClearCalendar(LeaveRequest request) {
        LeaveCharges.restore(balanceService, request);
        // 병가 등 승인으로 소멸시켰던 남은 연차 되돌림
        BigDecimal forfeited = request.takeForfeitForRestore();
        if (forfeited.signum() > 0) {
            balanceService.getOrCreate(request.getEmployee().getId(), request.getAppliedYear())
                    .restoreForfeit(forfeited);
        }
        calendarEventRepository.deleteByLeaveRequestId(request.getId());
    }

    // --- 결재 권한·결재자 ---

    /** 결재 권한({@link ApprovalRouting#canDecide}): 인사관리자·시스템 관리자, 맡은 팀장, 본인 결재 대상의 본인 신청. */
    private boolean canApprove(Employee approver, LeaveRequest request) {
        return routing.canDecide(approver, request.getEmployee());
    }

    private void requireApprover(Employee approver, LeaveRequest request) {
        if (!canApprove(approver, request)) {
            throw new BusinessException(ErrorCode.LEAVE_NO_APPROVAL_PERMISSION);
        }
    }

    /** 자가 승인 가능({@link ApprovalRouting#canSelfApprove}): 인사관리자·시스템 관리자, 최상위 부서 팀장 본인. */
    private boolean canSelfApprove(Employee e) {
        return routing.canSelfApprove(e);
    }

    /** 신청자를 결재할 팀장({@link ApprovalRouting#leadApproverOf}). 없으면 null. */
    private Employee leadApproverOf(Employee applicant) {
        return routing.leadApproverOf(applicant);
    }

    /**
     * 팀장 공석인 최상위 부서(부모 없는 부서 중 오늘 결재할 팀장이 없는 곳, {@link ApprovalRouting#isLeadVacantToday}: 자리가
     * 비었거나 관리 전용 계정이거나 팀장이 오늘 휴직 중). 결재 팀장 찾기와 같은 판단이다. 인사관리자·시스템 관리자가
     * 팀 › 설정에서 이 부서의 자동 승인 스위치를 다룬다(2026-10-28 사용자 결정). 최상위에 결재 팀장이 있으면 빈 목록.
     */
    @Transactional(readOnly = true)
    public List<Department> vacantTopDepartments() {
        return departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc().stream()
                .filter(routing::isLeadVacantToday)
                .toList();
    }

    // --- 자동 승인(팀 설정) ---

    /**
     * 신청자에게 적용되는 자동 승인({@link #autoApprovalOf}). 팀원 신청은 결재 팀장이 있는 부서의 설정을 따르고,
     * 자가 승인할 수 있는 사람의 본인 신청은 설정과 상관없이 항상 자동이다(2026-10-21 사용자 결정).
     * 위로 끝까지 결재 팀장이 없는 신청은 최상위 부서(팀장 공석) 설정을 따른다({@link #vacantTop}, 2026-10-28 사용자 결정).
     *
     * @param approver   자동 승인·취소 승인을 처리한 사람으로 남길 결재자: 그 부서 팀장(본인 결재면 본인).
     *                   최상위 부서 팀장 공석 설정이면 결재자가 없어 null(신청의 결재자 칸은 비고 자동 승인 표시만 남는다)
     * @param department 설정을 가진 부서(본인 결재면 null)
     * @param own        자가 승인할 수 있는 사람(인사관리자·시스템 관리자, 최상위 부서 팀장)의 본인 신청
     */
    public record AutoApproval(Employee approver, Department department, boolean requests, boolean cancellations,
                               boolean own) {

        /** 자동 승인이 없는 신청자(소속 부서가 없거나 부서 고리로 최상위에 닿지 못함): 인사관리자가 결재함에서 결재한다 */
        static final AutoApproval NONE = new AutoApproval(null, null, false, false, false);

        static AutoApproval of(Department department) {
            return new AutoApproval(department.getLead(), department, department.isAutoApproveRequests(),
                    department.isAutoApproveCancellations(), false);
        }

        /**
         * 최상위 부서 팀장 공석: 위로 끝까지 결재 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장 없는 부서 사원 휴가)은
         * 최상위 부서 설정을 따른다. 인사관리자·시스템 관리자가 팀 › 설정에서 켠다. 결재자는 없다(null).
         */
        static AutoApproval vacantTop(Department top) {
            return new AutoApproval(null, top, top.isAutoApproveRequests(), top.isAutoApproveCancellations(), false);
        }

        /** 본인 결재: 수동이면 자기가 신청하고 자기가 승인해야 하므로 신청·취소 모두 늘 자동이다 */
        static AutoApproval self(Employee applicant) {
            return new AutoApproval(applicant, null, true, true, true);
        }

        /**
         * 알림·메일·이벤트 로그에 쓰는 설정 이름: "담당자 | 홍길동 (플랫폼파트, 파트장)"(직위가 없으면 부서만, 2026-10-22 사용자 요청), 자가 승인 대상의 본인 신청이면 "본인 결재".
         */
        public String label() {
            if (own) {
                return "본인 결재";
            }
            // 최상위 부서 팀장 공석 설정: "MLsoft, 팀장 공석"(이벤트 로그 "자동 승인(MLsoft, 팀장 공석): …")
            if (approver == null) {
                return department.getName() + ", 팀장 공석";
            }
            String position = approver.getPosition();
            String where = position == null || position.isBlank()
                    ? department.getName() : department.getName() + ", " + position.trim();
            return "담당자 | " + approver.getName() + " (" + where + ")";
        }

        /** 메일 표의 처리자 줄: 결재자(팀장, 최상위 팀장 본인 신청이면 본인). 팀장 공석 설정이면 null(처리자 줄 없음). */
        LeaveMailTemplates.Handler handler() {
            return approver != null ? LeaveMessenger.handler(approver) : null;
        }

        /** 이 설정이 scope(켠 스위치) 의 것인지. */
        boolean belongsTo(AutoApprovalScope scope) {
            return department != null && department.getId().equals(scope.departmentId());
        }
    }

    /** 자동 승인 스위치 종류: 신청 자동 승인 · 취소 자동 승인. */
    public enum AutoApprovalKind { REQUESTS, CANCELLATIONS }

    /**
     * 자동 승인 스위치 하나: 부서의 신청 또는 취소 스위치. 스위치를 켤 때 이미 들어온 결재(신청이면 결재 대기, 취소면 취소 요청)
     * 중 이 스위치를 따르는 것만 처리한다({@link #pendingIdsFor}).
     */
    public record AutoApprovalScope(Long departmentId, AutoApprovalKind kind) {

        LeaveRequestStatus waitingStatus() {
            return kind == AutoApprovalKind.REQUESTS ? LeaveRequestStatus.PENDING : LeaveRequestStatus.CANCEL_REQUESTED;
        }
    }

    /** 신청자에게 적용할 자동 승인({@link ApprovalRouting#autoApprovalOf}, 휴직 신청과 같은 판단). */
    private AutoApproval autoApprovalOf(Employee applicant) {
        return routing.autoApprovalOf(applicant);
    }

    /** 이 직원의 본인 신청이 설정과 상관없이 늘 자동 승인되는지(팀 설정 화면 안내용). */
    @Transactional(readOnly = true)
    public boolean ownLeaveAutoApproved(Long employeeId) {
        return autoApprovalOf(employeeService.getEntity(employeeId)).own();
    }


    /**
     * 신청 자동 승인. 승인 검사({@link #checkApprovable})에 걸리면 아무것도 바꾸지 않고 사유를 돌려준다
     * (결재 대기로 남기고 호출한 쪽이 평소처럼 결재 요청을 보낸다). 승인하면 null.
     * 신청자에게는 평소 승인과 같은 안내, 결재자에게는 결재 요청 대신 자동 승인 안내를 보낸다.
     * 이벤트 로그는 auto_approve 하나다(자가 승인 대상의 본인 신청이어도 self_approve 를 따로 남기지 않는다: 내용에
     * "본인 결재"가 들어간다).
     *
     * @param batch    묶음 신청이면 그 메일 모음(메일은 끝에 묶음 한 통), 아니면 null
     * @param atSubmit 신청과 함께 승인(승인 메일이 대화의 첫 메일). 스위치를 켤 때·기동 때 처리하는 결재 대기 건은 false
     */
    private String tryAutoApprove(LeaveRequest request, AutoApproval auto, LeaveMessenger.BatchMail batch,
                                  boolean atSubmit) {
        try {
            checkApprovable(request);
        } catch (BusinessException ex) {
            // 문구에 신청자 이름이 들어갈 수 있어("홍길동님은 …") 로그에는 오류 코드만 쓴다(2026-10-29 추가 결정 1)
            log.info("휴가 신청 id={} 자동 승인 안 함(결재 대기로 남김): {}", request.getId(), ex.getErrorCode());
            return ex.getMessage();
        }
        confirmApproval(request, auto.approver(), true);
        messenger.autoApproved(request, auto.handler(), auto.label(), approversToNotify(request.getEmployee()),
                batch, atSubmit);
        auditAfterCommit("auto_approve", request, "자동 승인(" + auto.label() + "): " + summary(request));
        return null;
    }

    /**
     * 취소 자동 승인: 본인이 시작 전에 취소한 승인 휴가를 취소 요청 없이 바로 확정한다(잔액 환원·캘린더 삭제).
     * 처리자는 결재자. 신청자에게 취소 승인 안내, 결재자에게는 취소 요청 대신 취소 안내.
     */
    private void autoApproveCancel(LeaveRequest request, String reason, AutoApproval auto) {
        restoreAndClearCalendar(request);
        request.autoApproveCancel(reason);
        messenger.autoCancelApproved(request, auto.handler(), auto.label(), approversToNotify(request.getEmployee()));
        auditAfterCommit("auto_approve_cancel", request, "취소 자동 승인(" + auto.label() + "): " + summary(request));
    }

    /**
     * 스위치를 켤 때 처리할 신청 ID(신청한 순서): 신청 스위치면 결재 대기, 취소 스위치면 취소 요청 중.
     * 스위치를 따르는 신청만 고르는 것은 처리할 때({@link #autoApprovePending}) 다시 판단하므로 여기서는 넉넉히 고른다:
     * 그 부서(하위 포함) 직원. 자가 승인 대상의 본인 신청은 부서 설정을 따르지 않으므로 처리할 때 건너뛴다.
     * 최상위 부서(팀장 공석) 스위치면 전 직원을 고르고, 처리할 때 위로 끝까지 결재 팀장이 없는 신청만 남는다.
     */
    @Transactional(readOnly = true)
    public List<Long> pendingIdsFor(AutoApprovalScope scope) {
        Collection<Long> employeeIds = employeeService.employeeIdsInDepartments(
                new HashSet<>(departmentRepository.findSubtreeIds(scope.departmentId())));
        if (employeeIds.isEmpty()) {
            return List.of();
        }
        return requestRepository.findForApproval(employeeIds, EnumSet.of(scope.waitingStatus())).stream()
                .sorted(Comparator.comparing(LeaveRequest::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(LeaveRequest::getId))
                .map(LeaveRequest::getId)
                .toList();
    }

    /**
     * 이미 들어온 결재 하나를 자동 처리한 결과. APPROVED = 신청 승인 또는 취소 확정, EXPIRED = 신청한 날짜가 지나 자동 취소,
     * LEFT_PENDING = 사람이 처리하도록 결재 대기로 남음(승인 검사에 걸린 신청, 이미 시작한 휴가의 취소 요청),
     * SKIPPED = 처리하지 않음(그 사이 처리됨·다른 설정을 따름·스위치가 다시 꺼짐).
     */
    public enum PendingOutcome { APPROVED, EXPIRED, LEFT_PENDING, SKIPPED }

    /** 날짜가 지난 결재 대기 신청을 자동 처리할 때의 취소 사유 */
    public static final String EXPIRED_REASON = "신청한 날짜가 지나 자동 취소되었습니다.";

    /**
     * 스위치를 켤 때 이미 들어온 결재 하나를 자동 처리한다. 건마다 따로 부르는 트랜잭션이라 한 건이 실패해도 나머지는
     * 처리된다. 승인과 같이 그 직원 잠금(L5)을 먼저 잡고, 한 트랜잭션에서 다른 직원을 잠그지 않는다(서로 기다리지 않게).
     * 잠근 뒤 상태와 적용 설정을 다시 본다: 그 사이 처리됐거나 이 스위치를 따르지 않으면(부서 이동 등) 건너뛴다.
     * <ul>
     *   <li>신청 스위치: 신규 신청의 자동 승인과 같이 처리하고, 승인 검사에 걸리면 결재 대기로 남기고 사유를 돌려준다(결재
     *       요청은 신청 때 이미 갔다). 시작일이 지난 결재 대기도 승인한다: 팀장이 결재함에서 직접 승인할 수 있는 것과 같게
     *       (2026-10-26 사용자 결정, 예전에는 자동 취소했다). 켜기 전에 화면이 처리될 건을 보여 준다({@link #waitingFor})</li>
     *   <li>취소 스위치: 시작 전 휴가의 취소 요청만 확정 취소. 이미 시작한 휴가(시작일 ≤ 오늘)의 취소 요청은 사람이 처리하도록
     *       남긴다(2026-10-20 사용자 결정. 본인 취소의 자동 승인도 시작 전만 된다)</li>
     * </ul>
     * 새 신청은 오늘 이전 날짜를 받지 않으므로({@link #validateDateRange}) 날짜가 지난 신청이 자동 승인되는 길은 켤 때 처리뿐이다.
     */
    @Transactional
    public PendingResult autoApprovePending(Long requestId, AutoApprovalScope scope) {
        LeaveRequest request = getRequest(requestId);
        lockEmployee(request.getEmployee().getId());
        if (request.getStatus() != scope.waitingStatus()) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        AutoApproval auto = autoApprovalOf(request.getEmployee());
        boolean on = scope.kind() == AutoApprovalKind.REQUESTS ? auto.requests() : auto.cancellations();
        if (!on || !auto.belongsTo(scope)) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        return processWaiting(request, auto, false);
    }

    /**
     * 스위치를 켜면 처리될 결재(화면이 켜기 전에 "누구의 휴가가 승인되는지" 보여 주는 데 쓴다, 2026-10-26 사용자 요청).
     * {@link #autoApprovePending} 과 같은 기준이다: 이 스위치를 따르는 결재 대기 신청 전부(승인 검사에 걸리면 남는다),
     * 취소 스위치면 시작 전 휴가의 취소 요청만. 신청한 순서.
     */
    @Transactional(readOnly = true)
    public List<LeaveRequest> waitingFor(AutoApprovalScope scope) {
        LocalDate today = LocalDate.now(clock);
        return pendingIdsFor(scope).stream()
                .map(this::getRequest)
                .filter(r -> autoApprovalOf(r.getEmployee()).belongsTo(scope))
                .filter(r -> scope.kind() == AutoApprovalKind.REQUESTS || r.getStartDate().isAfter(today))
                .toList();
    }

    /**
     * 이미 들어온 결재 하나를 자동 처리한다(켤 때 처리·기동 때 본인 결재 처리 공통). 호출하는 쪽이 직원 잠금을 잡고 상태와
     * 적용 설정을 확인한 뒤 부른다. 이미 시작한 휴가의 취소 요청은 팀원 것이면 결재자가 직접 처리하도록 남기고, 본인 결재
     * ({@link AutoApproval#own})면 어차피 본인이 결재하므로 확정한다(2026-10-21 사용자 결정).
     */
    private PendingResult processWaiting(LeaveRequest request, AutoApproval auto, boolean expirePast) {
        LocalDate today = LocalDate.now(clock);
        if (request.getStatus() == LeaveRequestStatus.CANCEL_REQUESTED) {
            if (!auto.own() && !request.getStartDate().isAfter(today)) {
                return left(request, "이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다.");
            }
            autoApproveCancel(request, request.getCancelReason(), auto);
            return new PendingResult(PendingOutcome.APPROVED, null);
        }
        if (expirePast && request.getStartDate().isBefore(today)) {
            expirePending(request, auto);
            return new PendingResult(PendingOutcome.EXPIRED, null);
        }
        String reason = tryAutoApprove(request, auto, null, false);
        return reason == null ? new PendingResult(PendingOutcome.APPROVED, null) : left(request, reason);
    }

    /**
     * 서버가 뜰 때 한 번 처리할 결재(신청한 순서): 결재 대기·취소 요청 중 전부. 본인 결재 대상인지는 처리할 때
     * ({@link #autoApproveOwnWaiting}) 판단한다. 본인 결재 대상의 본인 신청은 설정과 상관없이 자동이 되면서(2026-10-21)
     * 그 전에 들어와 남아 있던 것을 정리하기 위해서다.
     */
    @Transactional(readOnly = true)
    public List<Long> waitingIdsForOwnApproval() {
        return requestRepository.findByStatusIn(EnumSet.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED))
                .stream()
                .filter(r -> canSelfApprove(r.getEmployee()))
                .sorted(Comparator.comparing(LeaveRequest::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(LeaveRequest::getId))
                .map(LeaveRequest::getId)
                .toList();
    }

    /**
     * 본인 결재 대상(자가 승인할 수 있는 사람)의 본인 결재 하나를 자동 처리한다: 날짜가 지난 신청은 자동 취소, 취소 요청은
     * 이미 시작한 휴가여도 확정한다. 건마다 따로 부르는 트랜잭션이고 직원 잠금(L5)을 먼저 잡는다.
     * 그 사이 처리됐거나 이제 본인 결재 대상이 아니면 건너뛴다(두 번 불러도 같다).
     */
    @Transactional
    public PendingResult autoApproveOwnWaiting(Long requestId) {
        LeaveRequest request = getRequest(requestId);
        lockEmployee(request.getEmployee().getId());
        if (request.getStatus() != LeaveRequestStatus.PENDING
                && request.getStatus() != LeaveRequestStatus.CANCEL_REQUESTED) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        AutoApproval auto = autoApprovalOf(request.getEmployee());
        if (!auto.own()) {
            return new PendingResult(PendingOutcome.SKIPPED, null);
        }
        return processWaiting(request, auto, true);
    }

    /** @param reason 결재 대기로 남은 건의 사유("홍길동 2026-11-03: 승인 시점 잔여 연차가 부족합니다 …"), 그 외 null */
    public record PendingResult(PendingOutcome outcome, String reason) {
    }

    private static PendingResult left(LeaveRequest request, String reason) {
        return new PendingResult(PendingOutcome.LEFT_PENDING,
                request.getEmployee().getName() + " " + periodText(request) + ": " + reason);
    }

    /**
     * 날짜가 지난 결재 대기 신청을 자동 취소한다(승인하지 않음). 결재 전이라 차감·캘린더는 없다. 처리자로 남기는 사람은 없고
     * 알림·메일에는 "자동 취소 (담당자 | 홍길동 (플랫폼파트, 파트장))"으로 쓴다. 신청자에게 알림·메일, 이벤트 로그 auto_expire.
     */
    private void expirePending(LeaveRequest request, AutoApproval auto) {
        request.autoCancel(EXPIRED_REASON);
        messenger.expiredPending(request, new LeaveMailTemplates.Handler(auto.label(), "자동 취소"), EXPIRED_REASON);
        auditAfterCommit("auto_expire", request, "기한 경과 자동 취소(" + auto.label() + "): " + summary(request));
    }

    private static String periodText(LeaveRequest request) {
        return request.getStartDate().equals(request.getEndDate())
                ? request.getStartDate().toString()
                : request.getStartDate() + " ~ " + request.getEndDate();
    }

    /** 신청·철회·취소 요청 알림을 받을 결재자({@link ApprovalRouting#approversToNotify}). */
    private List<Employee> approversToNotify(Employee applicant) {
        return routing.approversToNotify(applicant);
    }

    /** 승인·등록·강제 취소·취소 승인 결과 메일에 참조로 걸 담당 팀장(결재·처리한 사람 본인이면 생략). */
    private Employee informedLead(LeaveRequest request, Employee actor) {
        Employee lead = leadApproverOf(request.getEmployee());
        return lead != null && !lead.getId().equals(actor.getId()) ? lead : null;
    }

    /** 결재 트랜잭션이 커밋된 뒤에만 감사 로그를 남긴다(동시 승인 충돌 등으로 롤백되면 남기지 않음). */
    private void auditAfterCommit(String action, LeaveRequest request, String detail) {
        auditAfterCommit(action, request, detail, false);
    }

    /**
     * @param replacesRequestLine true 면 이 줄을 남긴 뒤 같은 요청의 일반 요청 줄을 쓰지 않게 표시한다({@link AuditRequestLine}).
     *                            커밋 뒤 실제로 남겼을 때만 표시하므로, 롤백되면 요청 줄(실패)이 그대로 남는다.
     */
    private void auditAfterCommit(String action, LeaveRequest request, String detail, boolean replacesRequestLine) {
        String id = String.valueOf(request.getId());
        Runnable write = () -> {
            boolean saved = auditService.record(action, "leave-requests", id, detail, true);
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

    private static String summary(LeaveRequest request) {
        String period = request.getStartDate().equals(request.getEndDate())
                ? request.getStartDate().toString()
                : request.getStartDate() + " ~ " + request.getEndDate();
        return request.getEmployee().getName() + " " + request.getLeaveType().getName() + " " + period;
    }

    // --- helpers ---

    /**
     * 정책 기반 사용 통제 검증 (블랙아웃/사전신청/연속일). 팀 최소 보류 인원은 막지 않고 결재할 때 경고한다(teamLimitWarning).
     *
     * @param portion      이 신청의 실제 단위(종일·반차·시간차)
     * @param earlierSpans 아직 저장하지 않은 같은 묶음의 앞 날짜들(여러 묶음 미리보기)
     */
    private void validateUsagePolicy(Employee employee, LeaveType type, LocalDate start, LocalDate end,
                                     DayPortion portion, BigDecimal days, LeavePolicy policy,
                                     List<DateSpan> earlierSpans) {
        // 연차 사용 금지 기간: 연차와 무관인 종류(경조사·공가)는 허용, 병가·연차는 불가(V29, 차감 방식으로 정해짐).
        if (!type.isAllowedDuringBlackout() && blackoutPeriodRepository.existsOverlap(start, end)) {
            throw new BusinessException(ErrorCode.LEAVE_BLACKOUT);
        }
        // 나머지 사용 통제는 연차처럼 차감하는 종류에만. 경조사·병가·공가는 갑자기 생기거나 회사가 막을 수 없는 휴가다.
        if (type.getAnnualDeductionMode() != AnnualDeductionMode.DEDUCT) {
            return;
        }
        if (policy.getMinAdvanceDays() > 0) {
            LocalDate earliest = LocalDate.now(clock).plusDays(policy.getMinAdvanceDays());
            if (start.isBefore(earliest)) {
                throw new BusinessException(ErrorCode.LEAVE_MIN_ADVANCE,
                        "최소 " + policy.getMinAdvanceDays() + "일 전에 신청해야 합니다.");
            }
        }
        if (policy.getMaxConsecutiveDays() > 0) {
            validateConsecutive(employee, start, end, portion, days, policy.getMaxConsecutiveDays(), earlierSpans);
        }
    }

    /** 연속 사용 한도에서 처음 읽어 올 앞뒤 범위(일). 이어진 휴가가 끝에 닿으면 두 배씩 넓혀 다시 본다 */
    private static final int CONSECUTIVE_REACH_DAYS = 62;
    /** 넓혀 보는 횟수 상한(62 → 124 → 248 → 496일) */
    private static final int CONSECUTIVE_REACH_TRIES = 4;

    /**
     * 연속 사용 한도: 나눠 신청해도 앞뒤로 이어진 휴가와 합쳐 한도를 넘으면 막는다(2026-10-27 사용자 결정,
     * 이어짐·일수 규칙은 {@link ConsecutiveUse}). 신청과 미리보기가 같이 쓴다(plan). 인사관리자 강제 등록은 보지 않는다.
     */
    private void validateConsecutive(Employee employee, LocalDate start, LocalDate end, DayPortion portion,
                                     BigDecimal days, int limit, List<DateSpan> earlierSpans) {
        ConsecutiveUse.Run run = null;
        int reach = CONSECUTIVE_REACH_DAYS;
        for (int i = 0; i < CONSECUTIVE_REACH_TRIES && (run == null || run.reachedEdge()); i++, reach *= 2) {
            LocalDate from = start.minusDays(reach);
            LocalDate to = end.plusDays(reach);
            Set<LocalDate> holidays = holidaysBetween(from, to);
            ConsecutiveUse use = new ConsecutiveUse(d -> workdayCalculator.isWorkday(d, holidays))
                    .addAll(requestRepository.findActiveOverlapping(employee.getId(), from, to))
                    .add(start, end, portion, days, true);
            // 묶음 미리보기의 앞 날짜(같은 종류의 종일, 아직 저장 안 함)
            for (DateSpan span : earlierSpans) {
                use.add(span.startDate(), span.endDate(), DayPortion.FULL, BigDecimal.ONE, true);
            }
            run = use.around(start, end, from, to);
        }
        if (run.days().compareTo(BigDecimal.valueOf(limit)) <= 0) {
            return;
        }
        if (run.first().equals(start) && run.last().equals(end)) {
            throw new BusinessException(ErrorCode.LEAVE_MAX_CONSECUTIVE,
                    "최대 연속 " + limit + "일까지 사용할 수 있습니다.");
        }
        throw new BusinessException(ErrorCode.LEAVE_MAX_CONSECUTIVE,
                "앞뒤로 이어진 휴가와 합치면 " + run.first() + " ~ " + run.last() + " 동안 " + plain(run.days())
                        + "일(주말·공휴일 제외)이 되어 최대 연속 " + limit + "일을 넘습니다.");
    }

    /** 팀 최소 보류 인원에서 부재로 세는 휴가: 결재 대기·승인·취소 요청 중(취소 요청은 반려되면 승인으로 돌아간다). */
    private static final Set<LeaveRequestStatus> TEAM_ABSENCE_STATUSES = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    /**
     * 결재자에게 보여 줄 팀 최소 보류 인원 경고(결재 대기 신청만). 휴가 종류와 상관없이 신청자가 소속된 부서마다
     * (팀장은 맡은 부서 전부에 동시 소속, 상위·하위 부서 인원은 합치지 않음) 근무일마다 그 부서 소속 재직 인원
     * (관리 전용 계정 제외)에서 그날 쉬는 사람을 빼서, 남는 인원이 최소 보류 인원보다 적은 날이 있으면
     * 가장 적게 남는 날(과 그 부서)을 알려 준다.
     * <p>그날 쉬는 사람: 그날 휴가(결재 대기·승인·취소 요청 중, 이 신청 포함)가 있거나 그날이 확정(승인)된 휴직 기간 안인 사람.
     * 결재 대기·반려·취소된 휴직은 세지 않는다. 휴가와 휴직이 겹쳐도 한 사람은 한 번만 세고 "휴직"으로 따로 보여 준다
     * (휴직자가 있을 때만 " · 휴직 N명", 2026-11-19 사용자 요청).
     * 반차·시간차도 한 명으로 센다. 신청은 막지 않고 승인 여부는 결재자가 판단한다. 해당 없으면 null.
     */
    private String teamLimitWarning(LeaveRequest request, LeavePolicy policy) {
        int minStaff = policy.getMinTeamStaff();
        Employee applicant = request.getEmployee();
        List<Department> departments = applicant.getMemberDepartments();
        if (request.getStatus() != LeaveRequestStatus.PENDING || minStaff <= 0 || departments.isEmpty()) {
            return null;
        }
        LocalDate from = request.getStartDate();
        LocalDate to = request.getEndDate();
        List<LeaveRequest> others = requestRepository.findByStatusInOverlapping(TEAM_ABSENCE_STATUSES, from, to)
                .stream().filter(r -> !r.getEmployee().getId().equals(applicant.getId())).toList();
        // 신청자 본인은 "이 신청"으로 한 번만 센다
        List<LeaveOfAbsence> absences = absenceLookup.approvedBetween(from, to).stream()
                .filter(a -> !a.getEmployee().getId().equals(applicant.getId())).toList();
        // 주말·공휴일은 근무일이 아니라 부재로 세지 않는다
        Set<LocalDate> holidays = holidaysBetween(from, to);
        StaffShortage worst = null;
        for (Department department : departments) {
            Set<Long> staff = employeeService.activeStaffIds(department.getId());
            // 이 부서 재직 인원에 들지 않는 사람(다른 부서·관리 전용 계정·퇴사자)의 휴가·휴직은 남는 인원을 줄이지 않는다
            boolean applicantCounts = staff.contains(applicant.getId());
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                if (day.getDayOfWeek() == java.time.DayOfWeek.SATURDAY
                        || day.getDayOfWeek() == java.time.DayOfWeek.SUNDAY || holidays.contains(day)) {
                    continue;
                }
                LocalDate d = day;
                List<LeaveRequest> onDay = others.stream()
                        .filter(r -> staff.contains(r.getEmployee().getId()))
                        .filter(r -> !r.getStartDate().isAfter(d) && !r.getEndDate().isBefore(d)).toList();
                // 휴직이 먼저: 그날 휴직인 사람은 휴가가 겹쳐도 휴직으로만 센다
                Set<Long> onAbsence = absences.stream().filter(a -> staff.contains(a.getEmployee().getId()))
                        .filter(a -> a.overlaps(d, d)).map(a -> a.getEmployee().getId()).collect(Collectors.toSet());
                Set<Long> approved = onDay.stream().filter(r -> r.getStatus() != LeaveRequestStatus.PENDING)
                        .map(r -> r.getEmployee().getId()).filter(id -> !onAbsence.contains(id))
                        .collect(Collectors.toSet());
                Set<Long> pending = onDay.stream().filter(r -> r.getStatus() == LeaveRequestStatus.PENDING)
                        .map(r -> r.getEmployee().getId())
                        .filter(id -> !onAbsence.contains(id) && !approved.contains(id))
                        .collect(Collectors.toSet());
                long remaining = staff.size() - onAbsence.size() - approved.size() - pending.size()
                        - (applicantCounts ? 1 : 0);
                if (remaining < minStaff && (worst == null || remaining < worst.remaining())) {
                    worst = new StaffShortage(day, department.getName(), staff.size(), remaining, approved.size(),
                            pending.size(), onAbsence.size(), applicantCounts);
                }
            }
        }
        if (worst == null) {
            return null;
        }
        int absent = worst.approved() + worst.pending() + worst.onAbsence() + (worst.applicantCounts() ? 1 : 0);
        return worst.day().getMonthValue() + "/" + worst.day().getDayOfMonth() + " " + worst.team() + " 남는 인원 "
                + Math.max(worst.remaining(), 0) + "명(전체 " + worst.headcount() + "명 · 부재 " + absent + "명: 승인 "
                + worst.approved() + "명 · 결재 대기 " + worst.pending() + "명"
                + (worst.onAbsence() > 0 ? " · 휴직 " + worst.onAbsence() + "명" : "")
                + (worst.applicantCounts() ? " · 이 신청" : "") + ")으로 최소 보류 인원(" + minStaff
                + "명)보다 적습니다. 승인 여부를 판단해 주세요.";
    }

    /** 팀 최소 보류 인원 경고에 쓰는, 한 부서의 가장 적게 남는 날. onAbsence 는 확정 휴직 중인 사람 수(휴가와 겹쳐도 여기만) */
    private record StaffShortage(LocalDate day, String team, long headcount, long remaining, int approved,
                                 int pending, int onAbsence, boolean applicantCounts) {
    }

    private void validatePeriod(LocalDate start, LocalDate end, LeaveType type, DayPortion portion) {
        if (end.isBefore(start)) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, "종료일이 시작일보다 빠릅니다.");
        }
        if (portion.isPartial() && !start.isEqual(end)) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    // 조사는 마지막 말에 맞춘다: 종류 "외출"이면 "외출은", 반일 규정이면 "… 반차는"(2026-11-24 최종 점검 L4)
                    KoreanParticles.topic(type.getName() + (type.isPartialDay() ? "" : " 반차"))
                            + " 하루만 신청할 수 있습니다.");
        }
    }

    /**
     * 경조사·공가 규정 확인. 종류에 규정이 연결돼 있으면 하나를 골라야 하고,
     * 신청 일수가 규정 일수를 넘을 수 없다. 일수는 규정의 기준대로 센다: 근무일 기준(주말·공휴일 제외) 또는
     * 달력일 기준(주말·공휴일 포함). 연간 사용 횟수는 {@link #checkAnnualLimit}.
     * 1일 미만 규정(예: 생일 0.5일)은 오전·오후 반차로만, 오전·오후 반차는 그런 규정에서만 신청할 수 있다.
     *
     * @param rules 이 종류에 연결된 규정({@link LeaveTypeService#specialRulesOf})
     * @param days  규정 기준으로 센 신청 일수
     * @return 고른 규정(규정이 없는 종류면 null)
     */
    private SpecialLeaveRule resolveSpecialRule(LeaveType type, List<SpecialLeaveRule> rules, Long specialRuleId,
                                                BigDecimal days, HalfDayPart halfDayPart) {
        if (rules.isEmpty()) {
            if (specialRuleId != null) {
                throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_INVALID,
                        type.getName() + "에는 선택할 규정이 없습니다.");
            }
            if (halfDayPart != null) {
                throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                        KoreanParticles.topic(type.getName()) + " 오전·오후를 따로 고를 수 없습니다.");
            }
            return null;
        }
        if (specialRuleId == null) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_INVALID,
                    KoreanParticles.topic(type.getName()) + " 사유(규정)를 선택해야 신청할 수 있습니다.");
        }
        SpecialLeaveRule rule = rules.stream().filter(r -> r.getId().equals(specialRuleId)).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_INVALID,
                        type.getName() + "에 해당하지 않는 규정입니다."));
        boolean halfDayRule = rule.getDays().compareTo(BigDecimal.ONE) < 0;
        if (halfDayRule && halfDayPart == null) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_INVALID,
                    KoreanParticles.topic(rule.getName()) + " 반차(" + plain(rule.getDays()) + "일)로만 신청할 수 있습니다. 오전·오후를 골라 주세요.");
        }
        if (!halfDayRule && halfDayPart != null) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_INVALID,
                    "오전·오후 반차는 1일 미만 규정에서만 신청할 수 있습니다. (" + rule.getName() + " "
                            + plain(rule.getDays()) + "일)");
        }
        if (days.compareTo(rule.getDays()) > 0) {
            throw new BusinessException(ErrorCode.LEAVE_SPECIAL_RULE_EXCEEDED,
                    KoreanParticles.topic(rule.getName()) + " " + rule.getDayBasis().shortLabel() + " 기준 최대 " + plain(rule.getDays())
                            + "일까지 신청할 수 있습니다. (신청 " + plain(days) + "일)");
        }
        return rule;
    }

    /** 시간차는 1~3시간 필수, 그 외 종류는 시간 수를 쓰지 않는다. */
    private Integer hoursFor(LeaveType type, Integer hours) {
        if (type.getPortion() != DayPortion.HOURLY) {
            return null;
        }
        if (hours == null || hours < 1 || hours > DayPortion.MAX_HOURLY_HOURS) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    "시간차는 1~" + DayPortion.MAX_HOURLY_HOURS + "시간으로 신청합니다.");
        }
        return hours;
    }

    /**
     * 시간차의 시각: 시작 시각부터 시간 수만큼({@link LeaveTimes#hourly}, 점심시간 계산 없음). 시간차가 아니면 null.
     * 신청·등록은 시작 시각이 필수, 미리보기는 비어 있으면 시각 검사를 건너뛴다(시각을 고르기 전 화면).
     */
    private static LeaveTimes.TimeWindow hourlyTime(Integer hours, LocalTime startTime, boolean preview) {
        if (hours == null) {
            return null;
        }
        if (startTime == null) {
            if (preview) {
                return null;
            }
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, "시간차는 시작 시각을 골라 주세요.");
        }
        try {
            return LeaveTimes.hourly(startTime.truncatedTo(ChronoUnit.MINUTES), hours);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, ex.getMessage());
        }
    }

    /** 저장된 시간차의 시각(예전 시간차·다른 단위는 null). */
    private static LeaveTimes.TimeWindow timeOf(LeaveRequest r) {
        return r.getStartTime() != null && r.getEndTime() != null
                ? new LeaveTimes.TimeWindow(r.getStartTime(), r.getEndTime()) : null;
    }

    /**
     * 같은 날 겹침 규칙(2026-10-23 사용자 결정). 취소 요청 중인 휴가가 있는 날은 종류와 상관없이 신청할 수 없다(취소가 승인된 뒤 신청).
     * 종일 휴가는 대기·승인 중인 어떤 신청과도 겹칠 수 없다. 같은 날 부분 휴가는
     * <ul>
     *   <li>반차끼리: 오전+오후는 되고, 오전+오전·오후+오후는 막는다(오전·오후를 알 수 없는 반차는 어느 쪽과도 겹친다고 본다)</li>
     *   <li>반차와 시간차: 시간차 시각이 반차 쪽(정오로 나눔: 오전 = 12:00 전, 오후 = 12:00부터)과 겹치지 않으면 된다.
     *       시각이 없는 예전 시간차는 반차와 함께 쓸 수 없다</li>
     *   <li>시간차끼리: 시각이 겹치면 막는다(시각이 없는 예전 시간차는 시각 검사 없이)</li>
     *   <li>모두 합쳐 1일까지</li>
     * </ul>
     *
     * @param halfSide 새 신청이 반차일 때 오전·오후(알 수 없으면 null)
     * @param time     새 신청이 시간차일 때 시각(알 수 없으면 null)
     * @param submitting 신청 때 true, 승인 때 false. 신청 때는 취소 요청 중인 휴가가 있으면 모두 막고 신청자용 문구를,
     *                   승인 때는 취소 요청 중인 휴가를 승인된 휴가로 보고 반차·시간차 겹침에 결재자용 문구를 쓴다
     */
    private void validateNoOverlap(List<LeaveRequest> overlapping, DayPortion portion, HalfDayPart halfSide,
                                   LeaveTimes.TimeWindow time, BigDecimal days, boolean submitting) {
        if (overlapping.isEmpty()) {
            return;
        }
        if (submitting && overlapping.stream().anyMatch(LeaveRequest::isCancelRequested)) {
            throw overlapsCancelRequested();
        }
        if (!portion.isPartial() || overlapping.stream().anyMatch(r -> !r.isPartialDay())) {
            throw new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP);
        }
        boolean hourly = portion == DayPortion.HOURLY;
        for (LeaveRequest other : overlapping) {
            boolean otherHourly = other.getPortion() == DayPortion.HOURLY;
            LeaveTimes.TimeWindow otherTime = timeOf(other);
            if (!hourly && !otherHourly) {
                HalfDayPart otherSide = other.halfSide();
                if (halfSide == null || otherSide == null || halfSide == otherSide) {
                    throw sameDayTaken(otherSide != null ? otherSide.label() + " 반차" : "반차", submitting);
                }
            } else if (hourly && otherHourly) {
                if (time != null && otherTime != null && time.overlaps(otherTime)) {
                    throw sameDayTaken("시간차(" + otherTime.label() + ")", submitting);
                }
            } else {
                HalfDayPart side = hourly ? other.halfSide() : halfSide;
                LeaveTimes.TimeWindow hourlyTime = hourly ? time : otherTime;
                if (side == null) {
                    throw new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP, hourly
                            ? "같은 날 반차가 있어 시간차를 신청할 수 없습니다."
                            : "같은 날 시간차가 있어 반차를 신청할 수 없습니다.");
                }
                if (hourlyTime == null) {
                    if (hourly) {
                        continue; // 새 시간차의 시각을 아직 고르지 않은 미리보기: 시각을 고른 뒤 다시 본다
                    }
                    throw new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP,
                            "같은 날 시각을 알 수 없는 시간차가 있어 반차를 신청할 수 없습니다.");
                }
                if (LeaveTimes.halfDay(side).overlaps(hourlyTime)) {
                    // 이미 있는 쪽을 알린다: 새 신청이 시간차면 반차, 반차면 시간차
                    throw sameDayTaken(hourly
                            ? side.label() + " 반차(" + LeaveTimes.halfDayLabel(side) + ")"
                            : "시간차(" + hourlyTime.label() + ")", submitting);
                }
            }
        }
        BigDecimal sameDay = overlapping.stream().map(LeaveRequest::getDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sameDay.add(days).compareTo(BigDecimal.ONE) > 0) {
            throw new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP,
                    "같은 날 반차·시간차 합계는 1일을 넘을 수 없습니다. (이미 " + plain(sameDay) + "일이 신청되어 있습니다.)");
        }
    }

    /**
     * 같은 날 같은 시간대에 이미 휴가가 있을 때(반차·시간차 겹침). existing = "오전 반차", "시간차(10:00~12:00)" 등.
     * 신청 때는 신청자에게, 승인 때(자동 승인 포함)는 결재자에게 보이므로 문장을 나눈다. 승인 때 비교 대상은
     * 이미 승인된(취소 요청 중 포함) 휴가뿐이다.
     */
    private static BusinessException sameDayTaken(String existing, boolean submitting) {
        if (!submitting) {
            return new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP, "같은 날 이미 승인된 " + existing
                    + " 휴가와 겹쳐 이 휴가를 승인할 수 없습니다. 반려해 주세요.");
        }
        return new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP, "신청하려는 날짜에 이미 " + existing
                + " 신청이 있습니다. 겹치지 않는 시간대로 신청하거나 다른 날짜에 신청해 주세요.");
    }

    private static BusinessException overlapsCancelRequested() {
        return new BusinessException(ErrorCode.LEAVE_DATE_OVERLAP,
                "취소 요청 중인 휴가와 날짜가 겹칩니다. 취소가 승인된 뒤 신청해 주세요.");
    }

    /**
     * 잔여 연차를 먼저 소진해야 하는 종류(병가 등, 차감 방식 EXHAUST_FIRST)의 조건:
     * 승인 기준 잔여 연차 1일 미만 + 결재 대기 중인 연차 차감 신청 없음. 신청과 승인 때 모두 확인한다.
     * 남은 1일 미만(0.5일 등)은 그대로 둔다: 소멸·차감하지 않는다(2026-10-27 사용자 결정. 예전에는 승인할 때 소멸).
     *
     * @param approving 승인 시점 확인이면 true(결재자에게 보이는 문구)
     * @param persist   잔액 행이 없으면 만들지(신청·승인). 미리보기는 false: 만들지 않고 같은 값으로 본다
     */
    private void requireAnnualExhausted(Long employeeId, int year, LeaveType type, boolean approving,
                                              boolean persist) {
        // 아직 시작 전인 다음 기간 날짜면 그 기간에 부여될 연차(예상)로 따진다. 미래 잔액 행(부여 0)만 보면
        // 잔여 0 으로 보여 "1일 미만" 조건을 피해 갔다 — 다음 기간 날짜의 병가도 지금 기간과 똑같이 막는다.
        // 지금 기간이라도 아직 부여 전(기산일 0시 ~ 정책의 부여 시각)이면 같은 예상치로 본다(Fable 점검 2026-11-12 L11)
        Employee employee = employeeService.getEntity(employeeId);
        LeavePolicy policy = policyService.getActivePolicy();
        BigDecimal remaining = isFuturePeriod(employee, year, policy) || awaitingGrant(employee, year, policy, persist)
                ? expectedAvailable(employee, year, policy)
                : remainingOf(employeeId, year, persist);
        if (remaining.compareTo(BigDecimal.ONE) >= 0) {
            throw new BusinessException(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED,
                    (approving ? "신청자의 " : "") + "잔여 연차가 " + plain(remaining) + "일 남아 있습니다. "
                            + KoreanParticles.topic(type.getName()) + " 잔여 연차가 1일 미만일 때 "
                            + (approving ? "승인할" : "신청할") + " 수 있습니다.");
        }
        if (requestRepository.existsPendingDeducting(employeeId, year)) {
            throw new BusinessException(ErrorCode.LEAVE_PENDING_ANNUAL_EXISTS, approving
                    ? "신청자에게 결재 대기 중인 연차 신청이 있어 승인할 수 없습니다. 연차 신청을 먼저 처리해 주세요."
                    : "결재 대기 중인 연차 신청이 있습니다. 먼저 처리(승인·반려·취소)된 뒤 신청해 주세요.");
        }
    }

    /**
     * 잔여 연차를 먼저 소진해야 하는 종류(병가, EXHAUST_FIRST)는 한 연차 기간 안에서만 쓴다: 종료일이 시작일 기간의 다음
     * 기산일(입사일 기준이면 입사 기념일, 회계연도 기준이면 회계연도 시작일) 이후면 막는다.
     * "잔여 1일 미만" 조건은 시작일 기간만 보므로, 기산일을 걸친 병가는 새 기간에 연차가 새로 생겨도 그대로 통과했다
     * (Fable 점검 2026-11-12 M4). 기산일부터의 날짜는 직원이 연차로 따로 신청한다(자동으로 바꾸지 않음, 2026-11-12 사용자 결정).
     *
     * @param approving 승인 시점 확인이면 true(결재자에게 보이는 문구)
     */
    private void requireWithinOnePeriod(Employee employee, LeaveType type, int appliedYear, LocalDate end,
                                        LeavePolicy policy, boolean approving) {
        LocalDate nextStart = periods.startOf(employee.getHireDate(), appliedYear + 1, policy);
        if (end.isBefore(nextStart)) {
            return;
        }
        String rule = KoreanParticles.topic(type.getName()) + " 연차 기산일(" + nextStart + ") 전날까지만 신청할 수 있습니다. ";
        throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, approving
                ? "신청자의 " + KoreanParticles.subject(type.getName()) + " 연차 기산일(" + nextStart + ")을 걸쳐 승인할 수 없습니다. "
                        + "반려한 뒤 기산일 전날까지는 " + KoreanParticles.instrumental(type.getName()) + ", 기산일부터는 연차로 다시 신청하도록 안내해 주세요."
                : rule + "기산일부터는 새 연차가 생기므로 연차로 신청해 주세요.");
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private Set<LocalDate> holidaysBetween(LocalDate start, LocalDate end) {
        return holidayRepository.findByDateBetweenOrderByDateAsc(start, end).stream()
                .map(Holiday::getDate).collect(Collectors.toSet());
    }

    /**
     * year 연차 기간에서 쓸 수 있는 연차(결재 대기는 빼지 않음). 지난·지금 기간은 잔액,
     * 아직 시작 전인 다음 기간은 예상 부여 일수(이월 제외, 지금 기간에 당겨쓴 연차는 뺌)에서 이미 승인된 예약분을 뺀 값.
     * 입사일이 없으면 기간을 예측할 수 없어 잔액으로 본다.
     *
     * @param persist 잔액 행이 없으면 만들지(신청·승인). 미리보기는 false
     */
    private BigDecimal available(Employee employee, int year, LeavePolicy policy, boolean persist) {
        LocalDate hireDate = employee.getHireDate();
        int current = periods.currentYear(hireDate, policy);
        if (hireDate == null || year <= current) {
            BigDecimal remaining = remainingOf(employee.getId(), year, persist);
            if (year < current) {
                // 이미 정리된 지난 기간: 기간이 끝나 소멸시킨 몫도 쓸 수 있다(늦게 등록하면 그 몫에서 먼저 쓴다, LeaveCharges)
                remaining = remaining.add(balanceService.find(employee.getId(), year)
                        .map(balanceService::settledExpired).orElse(BigDecimal.ZERO));
            }
            return remaining;
        }
        return expectedAvailable(employee, year, policy);
    }

    /**
     * 아직 부여하지 않은 year 기간에서 쓸 수 있을 연차(예상): 예상 부여 일수(이월 제외)에서 그 앞 기간에 당겨쓴 연차를 빼고,
     * 그 기간 잔액 행에 이미 있는 포상·사용(예약)·소멸을 반영한다. 매일 부여 작업이 그 기간을 부여한 뒤의 잔여와 같은 값이다
     * ({@code LeaveGrantService.grant}: 부여 = 예상 부여, 당겨쓴 연차 = 이번 기간에서 갚음). 입사일이 있어야 한다.
     */
    private BigDecimal expectedAvailable(Employee employee, int year, LeavePolicy policy) {
        LocalDate hireDate = employee.getHireDate();
        // 지금 기간에 당겨쓴 연차(마이너스 잔여)가 있으면 그 기간이 시작될 때 갚으므로 예상치에서 미리 뺀다
        BigDecimal borrowed = balanceService.find(employee.getId(), year - 1)
                .map(b -> b.remaining().min(BigDecimal.ZERO))
                .orElse(BigDecimal.ZERO);
        BigDecimal expected = periods.entitlement(employee.getId(), hireDate, year, policy).add(borrowed);
        return balanceService.find(employee.getId(), year)
                .map(b -> expected.add(b.getAwarded()).subtract(b.getUsed()).subtract(b.getExpired()))
                .orElse(expected);
    }

    /**
     * 그 연도의 남은 연차. persist 면 잔액 행이 없을 때 만들고(지금까지와 같음), 아니면 만들지 않고
     * 만들어질 빈 행과 같은 값으로 본다(미리보기: GET 이 행을 만들지 않게, 숫자는 실제 신청과 같게).
     */
    private BigDecimal remainingOf(Long employeeId, int year, boolean persist) {
        return persist
                ? balanceService.getOrCreate(employeeId, year).remaining()
                : balanceService.remainingWithoutCreating(employeeId, year);
    }

    /** 아직 시작 전인 기간인지(다음 기간 예약). */
    private boolean isFuturePeriod(Employee employee, int year, LeavePolicy policy) {
        return employee.getHireDate() != null && year > periods.currentYear(employee.getHireDate(), policy);
    }

    /**
     * 지금 기간이 시작됐는데 아직 부여 전인지: 기산일 0시부터 매일 부여 작업(정책의 부여 시각, 기본 01:00)이 돌기 전까지는
     * 새 기간 잔액 행이 없거나 부여가 0이다. 부여 작업은 부여 = 예상 부여 일수로 덮어쓰므로, 예상 부여가 0보다 큰데
     * 부여가 0이면 아직 부여하지 않은 것이다(입사 첫 달처럼 예상 부여도 0이면 해당 없음).
     *
     * @param persist 신청·승인이면 잔액 행을 만들어 본다(행을 만드는 {@link #remainingOf} 와 같게). 미리보기는 만들지 않는다
     */
    private boolean awaitingGrant(Employee employee, int year, LeavePolicy policy, boolean persist) {
        LocalDate hireDate = employee.getHireDate();
        if (hireDate == null || year != periods.currentYear(hireDate, policy)) {
            return false;
        }
        BigDecimal granted = persist
                ? balanceService.getOrCreate(employee.getId(), year).getGranted()
                : balanceService.find(employee.getId(), year).map(LeaveBalance::getGranted).orElse(BigDecimal.ZERO);
        return granted.signum() == 0 && periods.entitlement(employee.getId(), hireDate, year, policy).signum() > 0;
    }

    /**
     * 차감 뒤 잔여가 바닥 아래로 가는지. 바닥은 마이너스 허용이면 −당겨쓰기 상한, 아니면 0이다(2026-10-21: 예전에는
     * 마이너스 허용이면 검사를 통째로 건너뛰어 한없이 당겨쓸 수 있었다). 아직 시작 전인 다음 기간이면 그 기간 예상치에서 본다.
     * 이미 상한보다 더 마이너스인 잔액은 그대로 두고, 그 위에 더 빼는 신청·승인만 막는다.
     *
     * @param available 그 기간에 쓸 수 있는 연차(신청 때는 결재 대기를 뺀 값, {@link #available})
     * @return 바닥 아래로 가면 화면에 보일 안내, 아니면 null
     */
    private String balanceShortfall(Employee employee, int year, BigDecimal amount, BigDecimal available,
                                    LeavePolicy policy, boolean approving) {
        boolean borrowing = policy.isAllowNegative();
        BigDecimal limit = borrowing ? policy.getNegativeLimitDays() : BigDecimal.ZERO;
        BigDecimal usable = available.add(limit);
        if (amount.compareTo(usable) <= 0) {
            return null;
        }
        boolean future = isFuturePeriod(employee, year, policy);
        String prefix = approving ? "승인 시점 " : "";
        String figures = "(차감 " + plain(amount) + "일 / " + (future ? "예약 가능 " : approving && !borrowing ? "잔여 " : "사용 가능 ")
                + plain(usable.max(BigDecimal.ZERO)) + "일)";
        String period = future ? "다음 연차 기간(" + periods.startOf(employee.getHireDate(), year, policy) + "부터) " : "";
        if (borrowing) {
            return prefix + period + "당겨쓸 수 있는 연차는 최대 " + plain(limit) + "일입니다. " + figures;
        }
        return future
                ? prefix + period + "예약 가능한 연차가 부족합니다. " + figures
                : prefix + "잔여 연차가 부족합니다. " + figures;
    }

    static final String PAST_DATE_MESSAGE =
            "지난 날짜는 직접 신청할 수 없습니다. 인사관리자에게 등록을 요청하세요.";

    /** 인사관리자·시스템 관리자가 본인 신청에서 지난 날짜를 고를 때: 지난 날짜는 휴가 직접 등록으로 넣을 수 있다(2026-11-27 사용자 요청) */
    static final String ADMIN_PAST_DATE_MESSAGE =
            "이 화면에서는 지난 날짜에 대한 연차 신청을 처리할 수 없습니다. 휴가 관리에 가서 휴가 직접 등록하기를 클릭해주세요.";

    /** 인사관리자 등록·취소가 바로 앞 연차 기간보다 앞설 때 안내 */
    static String beforePreviousPeriodMessage(LocalDate first) {
        return "바로 앞 연차 기간이 시작하는 " + first + " 전 날짜의 휴가는 등록하거나 취소할 수 없습니다.";
    }

    /**
     * 인사관리자 등록·취소로 바꿀 수 있는 가장 이른 날: 바로 앞 연차 기간의 시작일(2026-11-17 사용자 결정, 점검 M2).
     * 일일 부여 작업은 바로 앞 기간의 당겨쓴 연차만 지금 기간으로 넘기므로, 그보다 오래된 기간을 바꾸면
     * 그 기간 잔여만 바뀌고 지금 잔여에는 반영되지 않았다. 앞쪽(다음 기간 끝)과 짝을 맞춘 "앞뒤 1년".
     */
    private LocalDate firstCorrectableDay(LocalDate hireDate, LeavePolicy policy) {
        return periods.startOf(hireDate, periods.currentYear(hireDate, policy) - 1, policy);
    }

    /** 강제 취소·취소 확정 전에: 바로 앞 기간보다 오래된 휴가면 막는다(잔액을 되돌려도 지금 잔여에 닿지 않으므로) */
    private void requireCorrectable(LeaveRequest request) {
        LocalDate first = firstCorrectableDay(request.getEmployee().getHireDate(), policyService.getActivePolicy());
        if (request.getStartDate().isBefore(first)) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, beforePreviousPeriodMessage(first));
        }
    }

    /** 시작일이 입사일보다 앞일 때 안내(직원 신청·인사관리자 등록 공통) */
    static String beforeHireDateMessage(LocalDate hireDate) {
        return "입사일(" + hireDate + ") 전 날짜에는 휴가를 넣을 수 없습니다.";
    }

    /**
     * 신청할 수 있는 날짜 범위(2026-10-20 사용자 결정, 점검 M5). {@link #plan} 맨 앞, 하루씩 세기 전에 본다:
     * 범위가 없으면 병가 "~ 9999-12-31" 같은 신청이 저장되고, 아주 먼 날짜는 거부되기 전에 수억 일을 셌다.
     * <ul>
     *   <li>아래: 직원 신청은 오늘부터(모든 종류, 병가 포함). 지난 날짜는 인사관리자 등록(forced)으로, 하한은 입사일.
     *       시작일이 입사일보다 앞이면 직원 신청·인사관리자 등록 모두 막는다(2026-11-10).
     *       인사관리자 등록도 바로 앞 연차 기간 시작일보다 앞은 막는다(2026-11-17, 점검 M2, {@link #firstCorrectableDay})
     *       최소 사전 신청일(validateUsagePolicy)은 그대로 따로 본다</li>
     *   <li>위: 모든 종류가 다음 연차 기간 끝까지. 정책의 다음 기간 예약을 끄면 연차를 깎는 종류(연차·반차·시간차)만
     *       지금 기간 끝까지(잔액을 지금·다음 두 기간으로만 나눠 관리하므로). 인사관리자 등록은 늘 다음 기간 끝까지</li>
     *   <li>입사일이 없는 직원의 위 한도는 예전과 같다: 연차를 깎는 종류만, 달력 연도 기간 기준</li>
     * </ul>
     */
    private void validateDateRange(Employee employee, LeaveType type, LocalDate start, LocalDate end,
                                   LeavePolicy policy, boolean forced) {
        if (!forced && start.isBefore(LocalDate.now(clock))) {
            // "인사관리자에게 요청" 안내는 인사관리자 본인에게는 맞지 않는다: 본인이 휴가 관리에서 직접 등록할 수 있다
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD,
                    employee.hasRole(Role.HR_ADMIN) ? ADMIN_PAST_DATE_MESSAGE : PAST_DATE_MESSAGE);
        }
        LocalDate hireDate = employee.getHireDate();
        // 입사 전에는 회사에 없었으므로 인사관리자 강제 등록도 넘지 못한다(강제 등록이 건너뛰는 것은 회사 사용 통제뿐).
        // 넣으면 받은 적 없는 날이 첫 연차 기간에서 깎이고 연차현황표에 입사일보다 앞선 사용일이 찍힌다(2026-11-10 사용자 결정)
        if (hireDate != null && start.isBefore(hireDate)) {
            throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, beforeHireDateMessage(hireDate));
        }
        boolean deducting = type.isDeductFromAnnual();
        if (hireDate == null && !deducting) {
            return;
        }
        if (forced) {
            LocalDate first = firstCorrectableDay(hireDate, policy);
            if (start.isBefore(first)) {
                throw new BusinessException(ErrorCode.LEAVE_INVALID_PERIOD, beforePreviousPeriodMessage(first));
            }
        }
        boolean nextAllowed = forced || !deducting || policy.isNextPeriodReservationEnabled();
        LocalDate last = lastBookableDay(hireDate, policy, nextAllowed);
        if (end.isAfter(last)) {
            // 다음 기간 끝(또는 예약을 끈 연차는 지금 기간 끝)인지는 날짜로만 알린다(2026-11-27 UI 테스트 문구)
            throw new BusinessException(ErrorCode.LEAVE_DATE_TOO_FAR,
                    "미리 하는 휴가 신청은 " + last + "까지만 할 수 있습니다.");
        }
    }

    /** 신청할 수 있는 마지막 날({@link #validateDateRange}): 다음 연차 기간 끝, nextAllowed 가 아니면 지금 기간 끝. */
    private LocalDate lastBookableDay(LocalDate hireDate, LeavePolicy policy, boolean nextAllowed) {
        int current = periods.currentYear(hireDate, policy);
        return periods.startOf(hireDate, current + (nextAllowed ? 2 : 1), policy).minusDays(1);
    }

    /**
     * 미리보기에서 "지금 잔여"를 셀 날짜. 보통은 시작일(그 날이 속한 연차 기간의 잔여)이고, 없으면 오늘.
     * 신청할 수 있는 마지막 날(다음 연차 기간 끝)보다 뒤면 오늘로 센다: +999999999년 같은 날짜로 기간을 세면 연도가 넘쳐
     * 500 이 났다(보안 점검 2026-10-28 L1). 그런 날짜는 {@link #plan} 의 날짜 범위 검사가 실제 신청과 같은 문구로 막는다.
     */
    private LocalDate previewBasis(Employee employee, LocalDate startDate, LeavePolicy policy) {
        LocalDate today = LocalDate.now(clock);
        if (startDate == null || startDate.isAfter(lastBookableDay(employee.getHireDate(), policy, true))) {
            return today;
        }
        return startDate;
    }

    /** 캘린더 제목 끝의 시간차·반차 표시(" 3시간", " 오후 반차"). 종일이면 빈 문자열. 종류를 가린 제목에도 붙인다 */
    private static String portionSuffix(LeaveRequest request) {
        return (request.getLeaveType().getPortion() == DayPortion.HOURLY
                ? " " + WorkdayCalculator.hoursOf(request.getDays()) + "시간"
                        + (request.timeRange() != null ? " " + request.timeRange() : "") : "")
                + (request.getHalfDayPart() != null ? " " + request.getHalfDayPart().label() + " 반차" : "");
    }

    private void createCalendarEvent(LeaveRequest request) {
        Employee e = request.getEmployee();
        CalendarEvent event = CalendarEvent.builder()
                .title(e.getName() + " - " + request.getLeaveType().getName()
                        + (request.getSpecialRuleName() != null ? "(" + request.getSpecialRuleName() + ")" : "")
                        + portionSuffix(request))
                .startDate(request.getStartDate())
                .endDate(request.getEndDate())
                .allDay(true)
                .scope(CalendarEventScope.COMPANY)
                .source(CalendarEventSource.LEAVE_REQUEST)
                .colorHex(request.getLeaveType().getColorHex())
                .departmentId(e.getDepartmentId())
                .employeeId(e.getId())
                .leaveRequestId(request.getId())
                .createdBy(request.getApprover() != null ? request.getApprover().getId() : null)
                .build();
        calendarEventRepository.save(event);
    }

    /**
     * 새 신청 알림·메일: 신청자에게 접수 안내, 결재자({@link #approversToNotify})에게 결재 요청.
     * 결재할 사람이 아무도 없으면(팀장 없는 부서인데 인사관리자도 없음) 신청자에게 안내한다.
     */
    private String notifyApprovers(LeaveRequest request, LeaveMessenger.BatchMail batch) {
        Employee employee = request.getEmployee();
        List<Employee> approvers = approversToNotify(employee);
        String warning = null;
        if (approvers.isEmpty() && !canSelfApprove(employee)) {
            warning = NO_APPROVER_WARNING;
            log.warn("휴가 신청 id={}, employeeId={}: {}", request.getId(), employee.getId(), warning);
            notificationService.notify(employee.getId(), "LEAVE_NO_HR_APPROVER", "휴가 결재 안내",
                    warning, "/my-leaves");
        }
        messenger.submitted(request, approvers, routeText(employee), batch);
        return warning;
    }

    /** 신청자에게 보여 줄 결재 경로 문구({@link #approvalRoute}와 같은 판단). */
    private String routeText(Employee applicant) {
        return routing.routeText(applicant);
    }

    /**
     * 이 사람이 휴가의 종류까지 봐도 되는지 판단기. 여러 건에 쓰도록 맡은 부서는 한 번만 읽는다.
     * 휴가 종류에 "동료에게 종류 숨기기"({@link LeaveType#isHiddenFromCoworkers}, 기본 데이터는 병가·경조사)가 켜져 있으면
     * 본인·인사관리자·시스템 관리자·그 직원을 맡은 팀장이 아닌 사람에게는 캘린더·대시보드에서 "휴가"로만 보인다.
     * 꺼진 종류는 누구나 본다. 예전에는 병가·경조사 코드를 고정해 판단해서 새로 만든 민감한 종류가 보였다(보안 점검 L15).
     */
    @Transactional(readOnly = true)
    public Predicate<LeaveRequest> leaveTypeVisibility(Long viewerId) {
        Employee viewer = employeeService.getEntity(viewerId);
        if (isHrApprover(viewer)) {
            return r -> true;
        }
        LeadScope inCharge = leadScope(viewer);
        return r -> !r.getLeaveType().isHiddenFromCoworkers()
                || r.getEmployee().getId().equals(viewerId)
                || inCharge.covers(r.getEmployee());
    }

    /**
     * 캘린더의 휴가 일정 중 이 사람에게 종류를 가려야 하는 것: 휴가 신청 ID → 가린 제목("이름 - 휴가", 반차면 "이름 - 휴가 오후 반차").
     * {@link #leaveTypeVisibility}
     */
    @Transactional(readOnly = true)
    public Map<Long, String> hiddenLeaveTitles(Long viewerId, Collection<Long> requestIds) {
        if (requestIds.isEmpty()) {
            return Map.of();
        }
        Predicate<LeaveRequest> visible = leaveTypeVisibility(viewerId);
        return requestRepository.findAllById(requestIds).stream()
                .filter(visible.negate())
                .collect(Collectors.toMap(LeaveRequest::getId,
                        r -> r.getEmployee().getName() + " - " + LeaveRequestDtos.HIDDEN_TYPE_NAME + portionSuffix(r)));
    }

    /** 전사 결재·강제 취소·강제 등록 권한({@link ApprovalRouting#isHrApprover}). */
    private boolean isHrApprover(Employee e) {
        return routing.isHrApprover(e);
    }

    /** 팀장이 맡은 사람의 범위({@link ApprovalRouting#leadScope}). 결재 권한과 조회 권한이 같은 판단을 쓴다. */
    private LeadScope leadScope(Employee lead) {
        return routing.leadScope(lead);
    }

    private LeaveRequest getRequest(Long id) {
        return requestRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.LEAVE_REQUEST_NOT_FOUND));
    }
}
