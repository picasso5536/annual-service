package com.company.leave.employee;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordPolicy;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.mail.AccountMailEvents;
import com.company.leave.security.SecurityUtils;
import com.company.leave.security.UserPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final LicenseService licenseService;
    private final SessionTerminator sessionTerminator;
    private final TemporaryPasswordGenerator temporaryPasswordGenerator;
    private final PasswordResetService passwordResetService;
    private final DepartmentLeadSync leadSync;

    public EmployeeService(EmployeeRepository employeeRepository,
                           DepartmentRepository departmentRepository,
                           PasswordEncoder passwordEncoder,
                           ApplicationEventPublisher eventPublisher,
                           LicenseService licenseService,
                           SessionTerminator sessionTerminator,
                           TemporaryPasswordGenerator temporaryPasswordGenerator,
                           PasswordResetService passwordResetService,
                           DepartmentLeadSync leadSync) {
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.passwordEncoder = passwordEncoder;
        this.eventPublisher = eventPublisher;
        this.licenseService = licenseService;
        this.sessionTerminator = sessionTerminator;
        this.temporaryPasswordGenerator = temporaryPasswordGenerator;
        this.passwordResetService = passwordResetService;
        this.leadSync = leadSync;
    }

    @Transactional(readOnly = true)
    public Page<EmployeeResponse> search(EmployeeSearchCondition condition, Pageable pageable) {
        Set<Long> scope = currentScopeDeptIds();
        if (scope != null) {                       // 비관리자(팀장): 담당 부서로 제한
            condition = condition.withAllowedDepartmentIds(scope);
        }
        return employeeRepository.search(condition, pageable).map(EmployeeResponse::from);
    }

    @Transactional(readOnly = true)
    public EmployeeResponse get(Long id) {
        Employee employee = getEntity(id);
        Set<Long> scope = currentScopeDeptIds();
        if (scope != null
                && (employee.getDepartmentId() == null || !scope.contains(employee.getDepartmentId()))) {
            throw new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND); // 팀 범위 밖 → 없는 것으로 처리
        }
        return EmployeeResponse.from(employee);
    }

    /**
     * 현재 사용자의 조회 허용 부서 집합.
     * 관리자(SUPER/HR) → null(제한 없음). 그 외(팀장 등) → 리드하는 부서(하위 포함) 집합(없으면 빈 집합).
     */
    private Set<Long> currentScopeDeptIds() {
        UserPrincipal p = SecurityUtils.currentPrincipal();
        boolean admin = p.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_SYSTEM_ADMIN") || a.getAuthority().equals("ROLE_HR_ADMIN"));
        if (admin) {
            return null;
        }
        Set<Long> ids = new HashSet<>();
        for (Department led : departmentRepository.findByLeadId(p.getId())) {
            ids.addAll(departmentRepository.findSubtreeIds(led.getId()));
        }
        return ids;
    }

    @Transactional
    public EmployeeResponse create(EmployeeRequests.Create req) {
        Role role = resolveRole(req.role());
        // 동시 생성 직렬화 → 라이선스 최대 사용자 수 초과(TOCTOU) 방지
        employeeRepository.lockForUserCreation();
        licenseService.checkUserQuota(employeeRepository.countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE));
        validateEmailUnique(req.email(), null);

        // 초기 비밀번호는 서버가 생성해 메일로만 전달(관리자는 값을 알 수 없음) → 첫 로그인 시 변경 강제
        String temporaryPassword = temporaryPasswordGenerator.generate();

        Department department = resolveDepartment(req.departmentId());
        DepartmentLeadSync.checkSingleLead(null, role, department, false);

        Employee employee = Employee.builder()
                .email(req.email())
                .passwordHash(passwordEncoder.encode(temporaryPassword))
                .name(req.name())
                .department(department)
                .position(req.position())
                .phone(req.phone())
                .hireDate(req.hireDate())
                .role(role)
                .build();
        employee.requirePasswordChange();
        Employee saved = employeeRepository.save(employee);
        leadSync.afterSave(saved, null, false); // 팀장이면 부서장이 빈 소속 부서의 부서장으로

        // 연차 엔진에 신규 입사자 알림 → 초기 연차 부여 (Phase 3)
        eventPublisher.publishEvent(new EmployeeCreatedEvent(saved.getId()));
        // 계정 생성 메일(임시 비밀번호) — 커밋 후 발송
        eventPublisher.publishEvent(new AccountMailEvents.AccountCreated(
                saved.getEmail(), saved.getName(), temporaryPassword));
        return EmployeeResponse.from(saved);
    }

    /**
     * 사용자 수정. actorId 는 수정하는 관리자: 본인의 권한은 바꿀 수 없다(실수로 자기 관리 권한을 잃지 않게).
     */
    @Transactional
    public EmployeeResponse update(Long actorId, Long id, EmployeeRequests.Update req) {
        Employee employee = getEntity(id);
        // 관리 전용 계정은 이름·부서·직위·연락처·입사일만 고친다. 아이디(admin)와 권한은 그대로
        boolean system = employee.isSystemAccount();
        if (system && req.role() != null && req.role() != employee.getRole()) {
            throw new BusinessException(ErrorCode.SYSTEM_ACCOUNT_ROLE_IMMUTABLE);
        }
        if (!system && (req.email() == null || req.email().isBlank())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "이메일을 입력해 주세요.");
        }
        Role role = system ? employee.getRole() : resolveRole(req.role());
        if (id.equals(actorId) && role != employee.getRole()) {
            throw new BusinessException(ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED);
        }
        if (!system) {
            validateEmailUnique(req.email(), id);
        }
        Long previousDepartmentId = employee.getDepartmentId();
        boolean wasTeamLead = DepartmentLeadSync.isActiveTeamLead(employee);
        Department department = resolveDepartment(req.departmentId());
        boolean alreadyLeadHere = wasTeamLead && employee.getRole() == Role.TEAM_LEAD
                && Objects.equals(previousDepartmentId, req.departmentId());
        DepartmentLeadSync.checkSingleLead(id, role, department, alreadyLeadHere);

        if (!system) {
            if (!req.email().equals(employee.getEmail())) {
                passwordResetService.revokeUnused(employee.getId()); // 예전 주소로 간 재설정 링크는 무효
            }
            employee.changeEmail(req.email());
        }
        employee.updateProfile(req.name(), req.position(), req.phone());
        employee.changeHireDate(req.hireDate());
        employee.assignDepartment(department);
        if (!system) {
            employee.changeRole(role);
        }
        leadSync.afterSave(employee, previousDepartmentId, wasTeamLead);
        return EmployeeResponse.from(employee);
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
        boolean wasTeamLead = DepartmentLeadSync.isActiveTeamLead(employee);
        employee.resign(resignedDate != null ? resignedDate : LocalDate.now());
        leadSync.afterSave(employee, employee.getDepartmentId(), wasTeamLead); // 맡던 부서는 다른 팀장으로
        // 퇴사자의 로그인 세션 즉시 폐기 (이후 요청은 AccountStateFilter 에서도 차단됨)
        sessionTerminator.terminateAll(employee.getId());
    }

    @Transactional
    public void reactivate(Long id) {
        Employee employee = getEntity(id);
        // 퇴사한 동안 그 부서에 다른 팀장이 생겼으면 팀장으로는 돌아올 수 없다(권한을 바꾼 뒤 복원)
        DepartmentLeadSync.checkSingleLead(id, employee.getRole(), employee.getDepartment(), false);
        employee.reactivate();
        leadSync.afterSave(employee, employee.getDepartmentId(), false);
    }

    /** 관리자 초기화: 비밀번호를 바꾸지 않고 본인에게 재설정 링크 메일만 보낸다. */
    @Transactional
    public void sendPasswordResetMail(Long id) {
        Employee employee = getEntity(id);
        if (employee.isSystemAccount()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "관리 전용 계정은 이메일이 없어 재설정 메일을 보낼 수 없습니다. 로그인해서 비밀번호를 바꿔 주세요.");
        }
        passwordResetService.issue(employee);
    }

    /** 본인 비밀번호 변경. 성공하면 변경 요구 해제(세션 처리는 호출부에서). */
    @Transactional
    public void changeMyPassword(Long employeeId, String currentPassword, String newPassword) {
        Employee employee = getEntity(employeeId);
        Instant now = Instant.now();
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
        // 화면에서도 막지만 API 를 직접 불러 같은 값으로 "변경"해 첫 로그인 변경 요구를 풀지 못하게
        if (newPassword.equals(currentPassword)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "현재 비밀번호와 다른 비밀번호를 입력하세요.");
        }
        PasswordPolicy.check(newPassword, employee.getEmail());
        employee.setOwnPassword(passwordEncoder.encode(newPassword));
    }

    /**
     * 내 비밀번호 변경의 현재 비밀번호 확인 시도 제한(인메모리): 5번 틀리면 15분 동안 막는다.
     * 로그인된 세션을 가로챈 사람이 현재 비밀번호를 끝없이 맞혀 보지 못하게. 맞히면 초기화.
     */
    static final int PASSWORD_MAX_ATTEMPTS = 5;
    static final Duration PASSWORD_LOCK = Duration.ofMinutes(15);

    private record PasswordAttempt(int count, Instant lockedUntil) {
    }

    private final Map<Long, PasswordAttempt> passwordAttempts = new ConcurrentHashMap<>();

    @Transactional
    public EmployeeResponse updateMyProfile(Long employeeId, EmployeeRequests.UpdateMyProfile req) {
        Employee employee = getEntity(employeeId);
        employee.updateProfile(req.name(), req.position(), req.phone());
        return EmployeeResponse.from(employee);
    }

    @Transactional(readOnly = true)
    public Employee getEntity(Long id) {
        return employeeRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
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

    /** 부서(하위 부서 제외)의 재직 인원(퇴사자·관리 전용 계정 제외). 팀 최소 보류 인원 계산용 */
    @Transactional(readOnly = true)
    public long activeStaffCount(Long departmentId) {
        return employeeRepository.countActiveStaff(departmentId);
    }

    @Transactional(readOnly = true)
    public java.util.Set<Long> employeeIdsInDepartments(java.util.Collection<Long> departmentIds) {
        return new java.util.HashSet<>(employeeRepository.findIdsByDepartmentIdIn(departmentIds));
    }

    // --- helpers ---

    private Department resolveDepartment(Long departmentId) {
        if (departmentId == null) {
            return null;
        }
        return departmentRepository.findById(departmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND));
    }

    private Role resolveRole(Role role) {
        if (role == Role.SYSTEM_ADMIN) {
            throw new BusinessException(ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        }
        return role != null ? role : Role.EMPLOYEE;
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

    /** 신규 사용자 생성 이벤트 (연차 초기 부여 트리거). */
    public record EmployeeCreatedEvent(Long employeeId) {
    }
}
