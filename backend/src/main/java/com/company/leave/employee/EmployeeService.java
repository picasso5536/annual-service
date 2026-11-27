package com.company.leave.employee;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.absence.repository.ApprovedAbsenceSpan;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordPolicy;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.validation.PhoneNumbers;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.license.LicenseService;
import com.company.leave.mail.AccountMailEvents;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import com.company.leave.security.SecurityUtils;
import com.company.leave.security.UserPrincipal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final LicenseService licenseService;
    private final SessionTerminator sessionTerminator;
    private final TemporaryPasswordGenerator temporaryPasswordGenerator;
    private final PasswordResetService passwordResetService;
    private final TeamLeadAssigner leadAssigner;
    /** 직급 목록(V32) */
    private final PositionRepository positionRepository;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;
    /** 목록의 휴직 표시(오늘 확정된 휴직 기간 안인 직원과 그 기간) */
    private final AbsenceStatusLookup absenceLookup;

    @Autowired
    public EmployeeService(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository,
                           PasswordEncoder passwordEncoder, ApplicationEventPublisher eventPublisher,
                           LicenseService licenseService, SessionTerminator sessionTerminator,
                           TemporaryPasswordGenerator temporaryPasswordGenerator,
                           PasswordResetService passwordResetService, TeamLeadAssigner leadAssigner,
                           PositionRepository positionRepository, AbsenceStatusLookup absenceLookup) {
        this(employeeRepository, departmentRepository, passwordEncoder, eventPublisher, licenseService,
                sessionTerminator, temporaryPasswordGenerator, passwordResetService, leadAssigner, positionRepository,
                Clock.system(ZoneId.of("Asia/Seoul")), absenceLookup);
    }

    /** 휴직을 다루지 않는 테스트용: 서울 시계, 아무도 휴직 중이 아님 */
    public EmployeeService(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository,
                           PasswordEncoder passwordEncoder, ApplicationEventPublisher eventPublisher,
                           LicenseService licenseService, SessionTerminator sessionTerminator,
                           TemporaryPasswordGenerator temporaryPasswordGenerator,
                           PasswordResetService passwordResetService, TeamLeadAssigner leadAssigner,
                           PositionRepository positionRepository) {
        this(employeeRepository, departmentRepository, passwordEncoder, eventPublisher, licenseService,
                sessionTerminator, temporaryPasswordGenerator, passwordResetService, leadAssigner, positionRepository,
                AbsenceStatusLookup.none());
    }

    /** 휴직을 다루지 않는 테스트용: 주어진 시계, 아무도 휴직 중이 아님 */
    public EmployeeService(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository,
                           PasswordEncoder passwordEncoder, ApplicationEventPublisher eventPublisher,
                           LicenseService licenseService, SessionTerminator sessionTerminator,
                           TemporaryPasswordGenerator temporaryPasswordGenerator,
                           PasswordResetService passwordResetService, TeamLeadAssigner leadAssigner,
                           PositionRepository positionRepository, Clock clock) {
        this(employeeRepository, departmentRepository, passwordEncoder, eventPublisher, licenseService,
                sessionTerminator, temporaryPasswordGenerator, passwordResetService, leadAssigner, positionRepository,
                clock, AbsenceStatusLookup.none());
    }

    /**
     * 사용자 목록. 각 줄에 오늘 들어 있는 확정된 휴직의 기간을 함께 싣는다(화면의 "휴직" 표시). 휴직 조회는 페이지 크기와 상관없이
     * 쿼리 한 번이다(오늘 휴직 중인 사람 전체를 읽어 이 페이지 사람에 붙인다).
     * <p>검색어가 있으면 그 한 번을 검색 전에 해서, 검색어 "휴직"·"재직"이 화면 상태대로 갈리게 같은 결과를 검색 조건에도 넘긴다
     * (휴직 = 재직 중 오늘 확정된 휴직 기간 안, 결정 9).
     */
    @Transactional(readOnly = true)
    public Page<EmployeeResponse> search(EmployeeSearchCondition condition, Pageable pageable) {
        LeadScope scope = currentScope();
        if (scope != null) {                       // 비관리자(팀장): 담당 부서로 제한, 그 팀장보다 위에 있는 사람은 뺀다
            condition = condition.withScope(scope.departmentIds(), scope.superiorIds());
        }
        Map<Long, ApprovedAbsenceSpan> absences = null;
        if (!SearchKeywords.tokens(condition.keyword()).isEmpty()) {
            absences = absenceLookup.approvedAbsencesToday();
            condition = condition.withOnAbsence(Set.copyOf(absences.keySet()));
        }
        Page<Employee> page = employeeRepository.search(condition, pageable);
        if (page.isEmpty()) {
            return page.map(EmployeeResponse::from);
        }
        Map<Long, ApprovedAbsenceSpan> spans = absences != null ? absences : absenceLookup.approvedAbsencesToday();
        return page.map(e -> EmployeeResponse.from(e, absenceOf(spans.get(e.getId()))));
    }

    @Transactional(readOnly = true)
    public EmployeeResponse get(Long id) {
        Employee employee = getEntity(id);
        LeadScope scope = currentScope();
        if (scope != null && !scope.covers(employee)) {
            throw new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND); // 팀 범위 밖 → 없는 것으로 처리
        }
        return withAbsence(employee);
    }

    /** 이 직원의 오늘 확정된 휴직 기간과 함께(단건 조회) */
    private EmployeeResponse withAbsence(Employee employee) {
        return EmployeeResponse.from(employee, absenceLookup.currentAbsence(employee.getId())
                .map(a -> new EmployeeResponse.Absence(a.getStartDate(), a.getEndDate()))
                .orElse(null));
    }

    private static EmployeeResponse.Absence absenceOf(ApprovedAbsenceSpan span) {
        return span == null ? null : new EmployeeResponse.Absence(span.startDate(), span.endDate());
    }

    /**
     * 현재 사용자의 조회 범위.
     * 관리자(SUPER/HR) → null(제한 없음). 그 외(팀장 등) → 맡은 부서(하위 포함)에서 그 팀장보다 위에 있는 사람을 뺀 범위
     * ({@link LeadScope}, 휴가 결재와 같은 판단, 점검 2026-10-28 M2). 맡은 부서가 없으면 빈 범위.
     */
    private LeadScope currentScope() {
        UserPrincipal p = SecurityUtils.currentPrincipal();
        boolean admin = p.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_SYSTEM_ADMIN") || a.getAuthority().equals("ROLE_HR_ADMIN"));
        if (admin) {
            return null;
        }
        return LeadScope.of(p.getId(), departmentRepository.findByLeadId(p.getId()),
                departmentRepository::findSubtreeIds);
    }

    @Transactional
    public EmployeeResponse create(EmployeeRequests.Create req) {
        return EmployeeResponse.from(register(req, true));
    }

    /**
     * 퇴사자로 등록(엑셀 일괄 등록에서 상태가 "퇴사"인 줄). 등록한 뒤 화면의 퇴사 처리({@link #resign})를 같은 트랜잭션에서 그대로 탄다.
     * <ul>
     *   <li>퇴사일: 비우면 오늘(서울). 입사일보다 앞이거나 오늘보다 뒤면 막는다</li>
     *   <li>팀장 권한은 받지 않는다: 퇴사 처리가 팀장 자리를 비우므로, 지금 그 부서의 팀장과 부딪히지 않게 처음부터 뺀다.
     *       그래서 부서는 하나만 받는다(여러 부서면 사원 규칙의 "팀장만 됩니다" 대신 퇴사 줄에 맞는 안내로 막는다)</li>
     *   <li>계정 생성 메일(임시 비밀번호)을 보내지 않고, 초기 연차도 부여하지 않는다(매일 부여도 재직자만 한다)</li>
     *   <li>재직자 수가 늘지 않으므로 라이선스 인원을 검사하지 않는다</li>
     * </ul>
     */
    @Transactional
    public EmployeeResponse createResigned(Long actorId, EmployeeRequests.Create req, LocalDate resignedDate) {
        if (req.departmentIds() != null && req.departmentIds().stream().filter(Objects::nonNull).distinct().count() > 1) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "퇴사 줄은 부서를 하나만 적어 주세요(퇴사자는 팀장 자리를 맡지 않습니다).");
        }
        if (resignedDate != null) {
            if (req.hireDate() != null && resignedDate.isBefore(req.hireDate())) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "퇴사일(" + resignedDate + ")은 입사일(" + req.hireDate() + ")보다 앞설 수 없습니다.");
            }
            if (resignedDate.isAfter(LocalDate.now(clock))) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "퇴사일(" + resignedDate + ")은 오늘보다 뒤일 수 없습니다.");
            }
        }
        List<Role> roles = req.roles() == null ? null
                : req.roles().stream().filter(r -> r != Role.TEAM_LEAD).toList();
        EmployeeRequests.Create withoutLead = new EmployeeRequests.Create(req.email(), req.name(),
                req.departmentIds(), req.positionId(), req.phone(), req.hireDate(), roles, false);
        Employee saved = register(withoutLead, false);
        resign(actorId, saved.getId(), resignedDate);
        return EmployeeResponse.from(saved);
    }

    /**
     * 직원 한 명을 만든다. active 면 라이선스 인원을 검사하고, 초기 연차 부여와 커밋 뒤 계정 생성 메일(임시 비밀번호)을 알린다.
     * 퇴사자로 등록할 때(active = false)는 모두 하지 않는다. 임시 비밀번호는 어느 쪽이든 새로 만들어 해시만 저장한다.
     */
    private Employee register(EmployeeRequests.Create req, boolean active) {
        requireHireDateNotFuture(req.hireDate());
        Set<Role> roles = resolveRoles(req.roles());
        // 동시 생성·복원 직렬화 → 라이선스 최대 사용자 수 초과(TOCTOU) 방지(복원도 같은 잠금, reactivate)
        employeeRepository.lockForUserCreation();
        if (active) {
            licenseService.checkUserQuota(
                    employeeRepository.countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE));
        }
        validateEmailUnique(req.email(), null);
        // 퇴사자로 등록하는 줄도 본다: 전화번호는 재직·퇴사와 상관없이 사람마다 다르다
        validatePhoneUnique(req.phone(), null);

        // 초기 비밀번호는 서버가 생성해 메일로만 전달(관리자는 값을 알 수 없음) → 첫 로그인 시 변경 강제
        String temporaryPassword = temporaryPasswordGenerator.generate();

        List<Department> departments = memberDepartments(req.departmentIds(), roles);

        Employee employee = Employee.builder()
                .email(req.email())
                .passwordHash(passwordEncoder.encode(temporaryPassword))
                .name(req.name())
                .department(primaryDepartment(departments))
                .position(resolvePosition(req.positionId()))
                .phone(PhoneNumbers.normalize(req.phone())) // 반쯤 하이픈(엑셀 등)도 표준 모양으로 저장
                .hireDate(req.hireDate())
                .build();
        employee.requirePasswordChange();
        // 팀장이면 고른 부서마다 팀장 줄(다른 팀장이 있으면 막음, 교체를 확인받았으면 교체)
        applyRoles(employee, roles, departments, req.replacesLeads());
        Employee saved = employeeRepository.save(employee);

        if (active) {
            // 연차 엔진에 신규 입사자 알림 → 초기 연차 부여 (Phase 3)
            eventPublisher.publishEvent(new EmployeeCreatedEvent(saved.getId()));
            // 계정 생성 메일(임시 비밀번호) — 커밋 후 발송
            eventPublisher.publishEvent(new AccountMailEvents.AccountCreated(
                    saved.getEmail(), saved.getName(), temporaryPassword));
        }
        return saved;
    }

    /**
     * 사용자 수정. actorId 는 수정하는 관리자.
     * <ul>
     *   <li>본인의 인사관리자 권한은 뺄 수 없다(실수로 자기 관리 권한을 잃지 않게). 팀장 권한·맡을 부서는 본인도 바꿀 수 있다
     *       (2026-11-23 UI 테스트 피드백, 전에는 본인 권한 전체를 막았다)</li>
     *   <li>시스템 관리자 계정은 시스템 관리자만 고친다({@link #requireSystemAdminForSystemAccount})</li>
     * </ul>
     */
    @Transactional
    public EmployeeResponse update(Long actorId, Long id, EmployeeRequests.Update req) {
        Employee employee = getEntity(id);
        requireSystemAdminForSystemAccount(employee);
        requireHireDateNotFuture(req.hireDate());
        // 관리 전용 계정은 이름·부서·직위·연락처·입사일만 고친다. 아이디(admin)와 권한은 그대로
        boolean system = employee.isSystemAccount();
        Set<Role> current = EnumSet.noneOf(Role.class);
        current.addAll(employee.getRoles());
        if (system && req.roles() != null && !current.equals(withoutEmployee(req.roles()))) {
            throw new BusinessException(ErrorCode.SYSTEM_ACCOUNT_ROLE_IMMUTABLE);
        }
        if (!system && (req.email() == null || req.email().isBlank())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "이메일을 입력해 주세요.");
        }
        Set<Role> roles = system ? current : resolveRoles(req.roles());
        if (id.equals(actorId) && !companyWide(roles).equals(companyWide(current))) {
            throw new BusinessException(ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED);
        }
        if (!system) {
            validateEmailUnique(req.email(), id);
        }
        // 퇴사자의 번호를 고칠 때도 본다(전화번호는 재직·퇴사와 상관없이 사람마다 다르다)
        validatePhoneUniqueIfChanged(employee, req.phone());
        // 관리 전용 계정은 팀장 줄을 두지 않는다(소속 부서 하나만)
        List<Department> departments = system
                ? resolveDepartments(req.departmentIds(), false)
                : memberDepartments(req.departmentIds(), roles);
        if (!system) {
            requireActiveForNewLead(employee, roles.contains(Role.TEAM_LEAD) ? departments : List.of());
            // 바꾸기 전에 막는다: 다른 팀장이 있는 부서를 고르면 아무것도 저장하지 않는다
            TeamLeadAssigner.checkSingleLead(employee, roles.contains(Role.TEAM_LEAD) ? departments : List.of(),
                    req.replacesLeads());
        }

        if (!system) {
            if (!req.email().equals(employee.getEmail())) {
                passwordResetService.revokeUnused(employee.getId()); // 예전 주소로 간 재설정 링크는 무효
            }
            employee.changeEmail(req.email());
        }
        employee.updateProfile(req.name(), PhoneNumbers.normalize(req.phone()));
        employee.assignPosition(resolvePosition(req.positionId()));
        employee.changeHireDate(req.hireDate());
        employee.assignDepartment(primaryDepartment(departments));
        if (!system) {
            applyRoles(employee, roles, departments, req.replacesLeads());
        }
        // 휴직 기간은 싣지 않는다(저장 중에 다른 조회를 끼우지 않게). 화면은 저장 뒤 목록을 다시 읽는다
        return EmployeeResponse.from(employee);
    }

    /**
     * 부서 수정 창의 팀장 지정(2026-10-26 사용자 결정). 사용자 관리에서 그 사람의 맡을 부서에 이 부서를 더하거나 빼는 것과
     * 같아서 결재·소속 규칙이 같다({@link TeamLeadAssigner#assign}).
     * <ul>
     *   <li>employeeId 가 null 이면 공석: 지금 팀장의 맡을 부서에서 이 부서를 뺀다. 맡은 부서가 없어지면 사원이 되고 소속은
     *       이 부서에 그대로, 다른 부서도 맡고 있으면 대표 소속이 남은 맡은 부서로 옮긴다</li>
     *   <li>재직자 누구나 고를 수 있다(다른 부서 사람도). 팀장 권한이 없던 사람은 팀장 권한이 생기고 소속이 이 부서로 바뀐다</li>
     *   <li>다른 팀장이 있으면 replace(화면에서 교체를 확인받은 요청)일 때만 교체한다</li>
     *   <li>본인을 고르거나 본인이 맡은 부서를 공석으로 두는 것도 된다(팀장 권한이 생기거나 없어져도). 사용자 관리에서 본인의
     *       팀장 권한·맡을 부서를 바꿀 수 있는 것과 같다(2026-11-23 UI 테스트 피드백). 이 지정은 인사관리자 권한을 건드리지 않는다</li>
     * </ul>
     */
    @Transactional
    public void assignDepartmentLead(Long departmentId, Long employeeId, boolean replace) {
        Department department = departmentRepository.findById(departmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND));
        Employee current = department.getLead();
        if (employeeId == null) {
            if (current == null) {
                return;
            }
            List<Department> remaining = current.getLedDepartments().stream()
                    .filter(d -> !d.getId().equals(department.getId()))
                    .toList();
            if (!remaining.isEmpty() && current.getDepartment() != null
                    && current.getDepartment().getId().equals(department.getId())) {
                current.assignDepartment(primaryDepartment(remaining));
            }
            leadAssigner.assign(current, remaining, false);
            return;
        }
        Employee next = getEntity(employeeId);
        if (current != null && current.getId().equals(next.getId())) {
            return;
        }
        if (!next.isActive()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, RESIGNED_LEAD_MESSAGE);
        }
        if (next.isSystemAccount()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "관리 전용 계정은 팀장으로 지정할 수 없습니다.");
        }
        TeamLeadAssigner.checkSingleLead(next, List.of(department), replace);
        // 팀장 권한이 없던 사람은 맡을 부서가 이 부서 하나(소속도 이 부서), 팀장이면 맡던 부서에 더한다
        List<Department> wanted = new ArrayList<>(next.getLedDepartments());
        wanted.add(department);
        next.assignDepartment(primaryDepartment(wanted));
        leadAssigner.assign(next, wanted, replace);
    }

    /** 퇴사 처리. actorId 는 처리하는 관리자: 본인은 퇴사 처리할 수 없다. */
    @Transactional
    public void resign(Long actorId, Long id, LocalDate resignedDate) {
        Employee employee = getEntity(id);
        if (employee.isSystemAccount()) {
            throw new BusinessException(ErrorCode.SYSTEM_ACCOUNT_CANNOT_RESIGN);
        }
        if (id.equals(actorId)) {
            throw new BusinessException(ErrorCode.SELF_RESIGN_NOT_ALLOWED);
        }
        employee.resign(resignedDate != null ? resignedDate : LocalDate.now(clock));
        // 맡던 부서의 팀장 자리는 비운다(새 팀장은 사용자 관리에서 지정). 퇴사자에게는 대표 소속 부서만 남는다
        leadAssigner.vacateAll(employee);
        // 퇴사자의 로그인 세션 즉시 폐기 (이후 요청은 AccountStateFilter 에서도 차단됨)
        sessionTerminator.terminateAll(employee.getId());
    }

    /**
     * 퇴사 복원. 퇴사 때 팀장 자리를 비웠으므로 팀장이던 사람도 대표 소속 부서의 팀원으로 돌아온다(팀장은 다시 지정).
     * <p>복원은 재직자를 한 명 늘리므로 사용자 등록({@link #create})과 같이 라이선스 최대 사용자 수를 검사한다
     * (2026-11-17 사용자 결정, 전에는 퇴사·복원을 되풀이해 정원을 넘길 수 있었다). 이미 재직 중이면(관리 전용 계정은 늘 재직)
     * 인원이 바뀌지 않으므로 검사하지 않는다.</p>
     * <p>커밋 뒤 지금 기간 연차를 바로 맞춘다(매일 부여 작업과 같은 계산). 엑셀로 퇴사자 등록한 사람은 부여 기록이 없어,
     * 전에는 다음 날 부여 작업까지 잔여가 비어 보였다(2026-11-24 최종 점검 L4).</p>
     * <p>아직 첫 비밀번호를 바꾸지 않은 계정이면 관리자 초기화와 같은 재설정 링크 메일도 보낸다({@link PasswordResetService#issue}).
     * 엑셀의 퇴사 줄로 등록한 사람은 임시 비밀번호 해시만 있고 메일을 받은 적이 없어, 복원해도 로그인할 길이 없었다
     * (비밀번호 찾기는 이런 계정에 "임시 비밀번호로 먼저 로그인" 안내만 보낸다, 2026-11-24 최종 점검 L1). 토큰은 복원과 같은
     * 트랜잭션에 저장하고 메일은 커밋 뒤 따로 보내므로, 메일이 실패해도 복원은 그대로다(실패는 메일 발송 쪽 로그에 남는다).
     * 이미 비밀번호를 바꾼 사람은 예전 비밀번호로 로그인하면 되므로 보내지 않는다.</p>
     */
    @Transactional
    public void reactivate(Long id) {
        Employee employee = getEntity(id);
        if (employee.isActive()) {
            return;
        }
        if (!employee.isSystemAccount()) {
            // 동시 등록·복원 직렬화 → 라이선스 최대 사용자 수 초과(TOCTOU) 방지. 관리 전용 계정은 인원에 세지 않는다
            employeeRepository.lockForUserCreation();
            licenseService.checkUserQuota(employeeRepository.countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE));
        }
        if (phoneUsedByOther(employee.getPhone(), id)) {
            throw new BusinessException(ErrorCode.PHONE_DUPLICATED, REACTIVATE_PHONE_DUPLICATED);
        }
        employee.reactivate();
        if (!employee.isSystemAccount()) {
            eventPublisher.publishEvent(new EmployeeReactivatedEvent(id));
            if (employee.isPasswordChangeRequired()) {
                passwordResetService.issue(employee);
            }
        }
    }

    /** 관리자 초기화: 비밀번호를 바꾸지 않고 본인에게 재설정 링크 메일만 보낸다. */
    @Transactional
    public void sendPasswordResetMail(Long id) {
        Employee employee = getEntity(id);
        requireSystemAdminForSystemAccount(employee);
        if (employee.isSystemAccount()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "관리 전용 계정은 이메일이 없어 재설정 메일을 보낼 수 없습니다. 로그인해서 비밀번호를 바꿔 주세요.");
        }
        passwordResetService.issue(employee);
    }

    /**
     * 본인 비밀번호 변경. 성공하면 변경 요구 해제(세션 처리는 호출부에서).
     * <p>일부러 {@code @Transactional} 이 아니다(2026-11-10 점검 M2). 비밀번호 비교·해시 계산(BCrypt)은 일부러 느린 계산이라,
     * 트랜잭션 안에서 하면 그동안 DB 연결을 쥔다. 로그인한 사원 한 명이 맞는 비밀번호로 같은 요청을 한꺼번에 많이 보내면
     * 연결 풀(운영 20개)이 바닥나 다른 사람의 요청이 밀렸다. 로그인(AuthService.login)과 같은 이유다. 조회와 저장은 각자 짧은
     * 트랜잭션이고, 저장은 그 사이 비밀번호가 바뀌지 않았을 때만 한다({@link EmployeeRepository#changeOwnPassword}).
     */
    public void changeMyPassword(Long employeeId, String currentPassword, String newPassword) {
        // 같은 값은 무거운 계산 없이 먼저 돌려보낸다(현재 비밀번호가 맞는지는 알려 주지 않는다)
        if (newPassword.equals(currentPassword)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "현재 비밀번호와 다른 비밀번호를 입력하세요.");
        }
        Employee employee = getEntity(employeeId);
        verifyCurrentPassword(employee, currentPassword);
        PasswordPolicy.check(newPassword, employee.getEmail());
        String newHash = passwordEncoder.encode(newPassword);
        // 비교한 뒤 다른 곳(다른 기기의 변경·관리자 초기화)에서 비밀번호가 바뀌었으면 저장하지 않는다
        if (employeeRepository.changeOwnPassword(employeeId, employee.getPasswordHash(), newHash) == 0) {
            throw new BusinessException(ErrorCode.CURRENT_PASSWORD_MISMATCH);
        }
        employee.setOwnPassword(newHash);
    }

    /**
     * 로그인한 본인의 현재 비밀번호 확인. 틀리면 CURRENT_PASSWORD_MISMATCH, 여러 번 틀려 막혔으면 TOO_MANY_LOGIN_ATTEMPTS.
     * 시도 제한({@link #PASSWORD_MAX_ATTEMPTS}번 틀리면 {@link #PASSWORD_LOCK})을 함께 센다. 내 비밀번호 변경과
     * 처음 관리 계정 변경(InitialAccountService, 2026-11-12)이 같은 횟수를 쓴다. 트랜잭션 없이 부른다(BCrypt 동안 DB 연결을 쥐지 않게).
     */
    public void verifyCurrentPassword(Employee employee, String currentPassword) {
        Long employeeId = employee.getId();
        Instant now = clock.instant();
        PasswordAttempt attempt = passwordAttempts.get(employeeId);
        if (attempt != null && attempt.lockedUntil() != null && now.isBefore(attempt.lockedUntil())) {
            long minutes = Math.max(1, (Duration.between(now, attempt.lockedUntil()).toSeconds() + 59) / 60);
            throw new BusinessException(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS,
                    "현재 비밀번호를 여러 번 잘못 입력해 일시적으로 제한되었습니다. " + minutes + "분 후 다시 시도하세요.");
        }
        if (!passwordEncoder.matches(currentPassword, employee.getPasswordHash())) {
            passwordAttempts.compute(employeeId, (id, prev) -> {
                int count = (prev == null || prev.lockedUntil() != null ? 0 : prev.count()) + 1;
                return new PasswordAttempt(count, count >= PASSWORD_MAX_ATTEMPTS ? now.plus(PASSWORD_LOCK) : null);
            });
            throw new BusinessException(ErrorCode.CURRENT_PASSWORD_MISMATCH);
        }
        passwordAttempts.remove(employeeId);
    }

    /**
     * 내 비밀번호 변경의 현재 비밀번호 확인 시도 제한(인메모리): 5번 틀리면 10분 동안 막는다(2026-11-10 사용자 요청으로 로그인 차단과 같게 15분에서 줄임).
     * 로그인된 세션을 가로챈 사람이 현재 비밀번호를 끝없이 맞혀 보지 못하게. 맞히면 초기화.
     */
    static final int PASSWORD_MAX_ATTEMPTS = 5;
    static final Duration PASSWORD_LOCK = Duration.ofMinutes(10);

    private record PasswordAttempt(int count, Instant lockedUntil) {
    }

    private final Map<Long, PasswordAttempt> passwordAttempts = new ConcurrentHashMap<>();

    @Transactional
    public EmployeeResponse updateMyProfile(Long employeeId, EmployeeRequests.UpdateMyProfile req) {
        Employee employee = getEntity(employeeId);
        // 직급은 바꾸지 않는다(인사관리자만 부여, 2026-10-27 사용자 결정)
        validatePhoneUniqueIfChanged(employee, req.phone());
        employee.updateProfile(req.name(), PhoneNumbers.normalize(req.phone()));
        return EmployeeResponse.from(employee);
    }

    /** 직급 id → 직급(비우면 없음). 목록에 없으면 400 */
    private Position resolvePosition(Long positionId) {
        if (positionId == null) {
            return null;
        }
        return positionRepository.findById(positionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_INPUT,
                        "직급을 찾을 수 없습니다. 시스템 관리 › 직급에서 확인해 주세요."));
    }

    @Transactional(readOnly = true)
    public Employee getEntity(Long id) {
        return employeeRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    /** 직원 id → 퇴사일(퇴사자만, 사용자 엑셀 내보내기의 퇴사일 칸). 퇴사일은 암호문 칸이라 엔티티로 읽는다 */
    @Transactional(readOnly = true)
    public java.util.Map<Long, LocalDate> resignedDates(java.util.Collection<Long> ids) {
        java.util.Map<Long, LocalDate> dates = new java.util.HashMap<>();
        if (ids.isEmpty()) {
            return dates;
        }
        employeeRepository.findAllById(ids).stream()
                .filter(e -> e.getResignedDate() != null)
                .forEach(e -> dates.put(e.getId(), e.getResignedDate()));
        return dates;
    }

    /** 검색어를 자바에서 맞춰 볼 전체 직원의 이름·이메일·전화번호(복호화된 값, 이름 등은 DB 에 암호문으로 있다) */
    @Transactional(readOnly = true)
    public java.util.List<EmployeeText> searchTexts() {
        return employeeRepository.findAllTexts();
    }

    @Transactional(readOnly = true)
    public java.util.List<Long> allEmployeeIds() {
        return employeeRepository.findAllIds();
    }

    /** 재직 중인 인사관리자·시스템 관리자 ID(전사 결재자). 결재 팀장이 없는 직원의 휴가 결재 알림 수신자. */
    @Transactional(readOnly = true)
    public java.util.List<Long> activeAdminIds() {
        return employeeRepository.findIdsByAnyRoleAndStatus(
                EnumSet.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN), EmployeeStatus.ACTIVE);
    }

    /**
     * 부서(하위 부서 제외)에 소속된 재직 직원 ID(퇴사자·관리 전용 계정 제외). 맡은 부서의 팀장도 그 부서 소속으로 든다.
     * 팀 최소 보류 인원 계산용
     */
    @Transactional(readOnly = true)
    public java.util.Set<Long> activeStaffIds(Long departmentId) {
        return new java.util.HashSet<>(employeeRepository.findActiveStaffIds(departmentId));
    }

    @Transactional(readOnly = true)
    public java.util.Set<Long> employeeIdsInDepartments(java.util.Collection<Long> departmentIds) {
        return new java.util.HashSet<>(employeeRepository.findIdsByDepartmentIdIn(departmentIds));
    }

    // --- helpers ---

    /**
     * 저장할 소속 부서. 팀장을 겸하지 않는 인사관리자는 고른 부서와 상관없이 최상위 부서(회사)다(2026-10-26 사용자 결정:
     * 인사관리자는 회사 전체 소속. 팀장을 겸하면 맡은 팀이 소속). 그 밖은 {@link #resolveDepartments}.
     */
    private List<Department> memberDepartments(List<Long> departmentIds, Set<Role> roles) {
        if (isHrOnly(roles)) {
            return List.of(rootDepartment());
        }
        return resolveDepartments(departmentIds, roles.contains(Role.TEAM_LEAD));
    }

    /** 팀장을 겸하지 않는 인사관리자 */
    private static boolean isHrOnly(Set<Role> roles) {
        return roles.contains(Role.HR_ADMIN) && !roles.contains(Role.TEAM_LEAD);
    }

    /**
     * 소속 부서(고른 순서, 중복 제거). 팀장은 맡을 부서를 하나 이상, 그 밖은 하나까지 고른다
     * (여러 팀 동시 소속은 팀장만, 2026-10-23 사용자 결정).
     */
    private List<Department> resolveDepartments(List<Long> departmentIds, boolean teamLead) {
        List<Department> departments = new ArrayList<>();
        for (Long departmentId : new LinkedHashSet<>(departmentIds != null ? departmentIds : List.<Long>of())) {
            if (departmentId == null) {
                continue;
            }
            departments.add(departmentRepository.findById(departmentId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND)));
        }
        if (teamLead && departments.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "팀장의 담당 부서를 하나 이상 골라 주세요.");
        }
        if (!teamLead && departments.size() > 1) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "소속 부서는 하나만 고를 수 있습니다. 여러 팀에 함께 소속되는 것은 팀장만 됩니다.");
        }
        return departments;
    }

    /**
     * 대표 소속({@code employees.department_id}): 고른 부서 중 최상위에 가장 가까운 부서(같으면 먼저 고른 것).
     * 여러 팀을 맡는 사람은 상위 부서 사람이 아래 팀을 맡는 경우라(2026-10-23 사용자 확인) 본인 휴가 결재는 그 위로 올라간다.
     */
    static Department primaryDepartment(List<Department> departments) {
        return departments.stream()
                .min(Comparator.comparingInt((Department d) -> d.selfAndAncestors().size()))
                .orElse(null);
    }

    /**
     * 권한 줄을 맞춘다: 팀장이면 고른 부서마다 팀장 줄, 인사관리자는 최상위 부서의 줄(2026-10-23 사용자 결정).
     * replaceLeads 면 다른 팀장이 있는 부서는 그 팀장과 교체한다({@link TeamLeadAssigner#assign}).
     */
    private void applyRoles(Employee employee, Set<Role> roles, List<Department> departments, boolean replaceLeads) {
        // 최상위 부서는 회사 전체 권한 줄을 새로 만들 때만 찾는다(그대로 두는 수정은 부서 구조와 상관없이 된다)
        boolean adding = roles.stream().anyMatch(r -> r.isCompanyWide() && !employee.holds(r));
        employee.changeCompanyRoles(roles, adding ? rootDepartment() : null);
        leadAssigner.assign(employee, roles.contains(Role.TEAM_LEAD) ? departments : List.of(), replaceLeads);
    }

    /** 최상위 부서(상위가 없는 부서, 여럿이면 화면 순서로 첫 번째). 인사관리자·시스템 관리자 줄의 부서. */
    private Department rootDepartment() {
        return departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc().stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND,
                        "최상위 부서가 없습니다. 부서 관리에서 최상위 부서를 먼저 만들어 주세요."));
    }

    /** 고른 권한(사원은 줄이 없어 뺀다). 시스템 관리자는 관리 전용 계정만 가진다. */
    private static Set<Role> resolveRoles(List<Role> roles) {
        Set<Role> resolved = withoutEmployee(roles);
        if (resolved.contains(Role.SYSTEM_ADMIN)) {
            throw new BusinessException(ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        }
        return resolved;
    }

    /** 회사 전체 권한(인사관리자·시스템 관리자)만. 본인 수정에서 바뀌면 안 되는 부분이다 */
    private static Set<Role> companyWide(Set<Role> roles) {
        Set<Role> set = EnumSet.noneOf(Role.class);
        roles.stream().filter(Role::isCompanyWide).forEach(set::add);
        return set;
    }

    /**
     * 시스템 관리자 계정(관리 전용 계정이나 시스템 관리자 권한을 가진 사람)은 시스템 관리자만 고친다. 인사관리자가 그 계정의
     * 이름·부서·연락처를 바꾸거나 재설정 메일을 보내면 403(2026-11-23 UI 테스트 피드백). 로그인한 사람의 권한은 세션의 권한으로 본다.
     */
    private static void requireSystemAdminForSystemAccount(Employee target) {
        if (!target.isSystemAccount() && !target.holds(Role.SYSTEM_ADMIN)) {
            return;
        }
        boolean actorIsSystemAdmin = SecurityUtils.currentPrincipal().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SYSTEM_ADMIN"));
        if (!actorIsSystemAdmin) {
            throw new BusinessException(ErrorCode.SYSTEM_ACCOUNT_EDIT_FORBIDDEN);
        }
    }

    private static Set<Role> withoutEmployee(List<Role> roles) {
        Set<Role> set = EnumSet.noneOf(Role.class);
        if (roles != null) {
            roles.stream().filter(r -> r != null && r != Role.EMPLOYEE).forEach(set::add);
        }
        return set;
    }

    /**
     * 입사일은 오늘까지만 받는다(등록·수정·엑셀 등록 모두 이 검사를 거친다). 미래 입사일로 만든 계정도 바로 재직이라
     * 입사 전에 로그인해 휴가 신청(당겨쓰기 포함) 같은 기능을 쓸 수 있었다(2026-11-10 사용자 발견·결정: 상한은 오늘).
     */
    private void requireHireDateNotFuture(LocalDate hireDate) {
        if (hireDate != null && hireDate.isAfter(LocalDate.now(clock))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, HIRE_DATE_IN_FUTURE);
        }
    }

    static final String HIRE_DATE_IN_FUTURE = "입사일은 오늘 날짜까지만 입력할 수 있습니다.";

    static final String RESIGNED_LEAD_MESSAGE = "퇴사자를 팀장으로 지정할 수 없습니다.";

    /**
     * 퇴사자는 지금 맡지 않은 부서의 팀장이 될 수 없다(2026-11-23 정적 점검 L9). 부서 수정 창의 팀장 지정
     * ({@link #assignDepartmentLead})과 같은 문구로 사용자 수정에서도 막는다. 전에는 퇴사자 수정 창에서 팀장 권한·맡을 부서를
     * 넣으면 지금 팀장이 밀려나고, 복원 때 조용히 팀장으로 돌아왔다.
     * <p>맡던 부서를 그대로 두거나 빼는 저장(이름만 고치는 경우 등)은 막지 않는다. 퇴사 때 팀장 자리는 비워지므로 보통 빈 목록이다.</p>
     */
    private static void requireActiveForNewLead(Employee employee, List<Department> wantedLed) {
        if (employee.isActive()) {
            return;
        }
        List<Department> ledNow = employee.getLedDepartments();
        boolean gainsDepartment = wantedLed.stream().anyMatch(d -> ledNow.stream()
                .noneMatch(led -> led == d || (led.getId() != null && led.getId().equals(d.getId()))));
        if (gainsDepartment) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, RESIGNED_LEAD_MESSAGE);
        }
    }

    /** 이메일은 대소문자만 다른 것도 같은 주소로 본다(Hong@… 와 hong@… 를 따로 등록하지 않게). */
    private void validateEmailUnique(String email, Long selfId) {
        if (email == null) {
            return;
        }
        if (employeeRepository.findAllByEmailIgnoreCase(email.trim()).stream()
                .anyMatch(existing -> !existing.getId().equals(selfId))) {
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED);
        }
    }

    /**
     * 전화번호는 모든 사용자(재직·퇴사, 관리 전용 계정 포함)끼리 겹치지 않는다(UI 테스트 S03-03 사용자 요청: 같은 번호를 둘이
     * 쓸 수 없다. 처음에는 재직자끼리만 막았는데, 퇴사자가 쓰던 번호도 막기로 했다). 숫자만 뽑아 비교하므로 하이픈 위치만 다른
     * 번호도 같은 번호다. 빈 번호는 보지 않는다. 전화번호는 암호문 칸이라 모든 사용자의 번호를 불러와 자바에서 비교한다.
     * 다른 사람의 이름은 알려 주지 않는다.
     */
    private void validatePhoneUnique(String phone, Long selfId) {
        if (phoneUsedByOther(phone, selfId)) {
            throw new BusinessException(ErrorCode.PHONE_DUPLICATED);
        }
    }

    /**
     * 수정·내 정보 수정: 번호가 바뀔 때만 검사한다. 예전부터 다른 사용자와 같은 번호였던 사람이 이름 같은 다른 칸만 고칠 때
     * 막히지 않게 한다(하이픈 위치만 바뀐 것도 같은 번호로 본다).
     * 새 번호로 바꿀 때는 등록·복원과 같은 잠금을 먼저 잡는다: 전화번호는 암호문 칸이라 DB 유일 제약을 둘 수 없어,
     * 잠금 없이 "읽고 비교하고 저장"하면 같은 새 번호로 동시에 저장한 두 요청이 모두 통과한다. 잠금은 커밋·롤백 때 풀린다.
     */
    private void validatePhoneUniqueIfChanged(Employee employee, String newPhone) {
        String newDigits = PhoneNumbers.digits(newPhone);
        if (newDigits.equals(PhoneNumbers.digits(employee.getPhone()))) {
            return;
        }
        if (!newDigits.isEmpty()) {
            employeeRepository.lockForUserCreation();
        }
        validatePhoneUnique(newPhone, employee.getId());
    }

    /** selfId 를 뺀 모든 사용자(재직·퇴사) 중에 숫자가 같은 번호를 쓰는 사람이 있는지. 빈 번호는 늘 false */
    private boolean phoneUsedByOther(String phone, Long selfId) {
        String digits = PhoneNumbers.digits(phone);
        if (digits.isEmpty()) {
            return false;
        }
        return employeeRepository.findAllTexts().stream()
                .anyMatch(t -> !t.id().equals(selfId) && digits.equals(PhoneNumbers.digits(t.phone())));
    }

    /**
     * 복원 때 문구. 이 규칙 전에 저장된 겹친 번호(예전에는 퇴사자 번호를 막지 않았다)가 남아 있으면 복원에서 걸린다.
     */
    static final String REACTIVATE_PHONE_DUPLICATED =
            "이 사용자의 전화번호를 이미 다른 사용자가 쓰고 있습니다. 사용자 수정에서 전화번호를 바꾸거나 비운 뒤 복원해 주세요.";

    /** 신규 사용자 생성 이벤트 (연차 초기 부여 트리거). */
    public record EmployeeCreatedEvent(Long employeeId) {
    }

    /** 퇴사자 복원 이벤트 (지금 기간 연차를 바로 맞춘다). */
    public record EmployeeReactivatedEvent(Long employeeId) {
    }
}
