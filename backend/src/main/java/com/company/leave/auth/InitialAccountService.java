package com.company.leave.auth;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.InitialAccountRequest;
import com.company.leave.auth.password.PasswordPolicy;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 처음 관리 계정의 첫 로그인 변경 = 아이디와 비밀번호를 한 번에 바꾸고 모든 로그인을 끝내는 방식이다(2026-11-12 선임 지시).
 * <p>처음 설치하면 마이그레이션 V1 이 관리 전용 계정(아이디 admin, 비밀번호 admin1234!)을 만든다. 누구나 아는 값이라
 * 아이디가 아직 admin 인 동안({@link Employee#isLoginIdChangeRequired()})은 AccountStateFilter 가 이 변경 말고 다른 API 를 막는다.
 * <ul>
 *   <li>새 아이디: 비어 있지 않음, {@value #MAX_LOGIN_ID_LENGTH}자 이하, admin 이 들어간 아이디 금지(대소문자 무시, sysAdmin·admin2 도),
 *       {@code @} 금지(메일 주소로 쓰이지 않게), 다른 사용자와 겹치지 않음
 *       (email_hash 로 찾는 {@link EmployeeRepository#findByEmail}). 앞뒤 공백은 지워 저장한다</li>
 *   <li>새 비밀번호: 일반 사용자와 같은 규칙({@link PasswordPolicy}, 아이디 포함 검사는 새 아이디로)에 더해 admin 이 들어가면
 *       안 된다(대소문자 무시, 이 변경에만 적용). 지금 비밀번호와 달라야 한다</li>
 *   <li>지금 비밀번호 확인과 시도 제한은 내 비밀번호 변경과 같다({@link EmployeeService#verifyCurrentPassword})</li>
 *   <li>바꾸면 그 사람의 모든 세션을 끝낸다. 화면은 로그인 화면으로 가고 새 아이디로 다시 로그인한다</li>
 * </ul>
 * 일부러 {@code @Transactional} 이 아니다(보안 점검 M1·2026-11-10 M2): 비밀번호 비교·해시(BCrypt) 동안 DB 연결을 쥐지 않고,
 * 저장만 짧은 트랜잭션에서 비밀번호가 그 사이 바뀌지 않았을 때 한다({@link EmployeeRepository#changeOwnPassword}).
 * /api/auth/** 는 AuditAspect 가 건너뛰므로 이벤트 로그는 여기서 직접 남긴다(동작 이름 "초기 계정 설정"). 옛 아이디(admin)와
 * 가린 새 아이디(앞 두 글자 + "***", {@link #maskLoginId})만 남기고 비밀번호는 남기지 않는다.
 * 실패 기록에는 입력한 새 아이디를 넣지 않는다(아이디 칸에 비밀번호를 잘못 넣었을 수 있다).
 */
@Service
public class InitialAccountService {

    /** 이벤트 로그 동작 코드(AuditLabels: "초기 계정 설정") */
    public static final String AUDIT_ACTION = "initial_account";
    /** 새 아이디 최대 길이(예전 employees.email VARCHAR(255), 로그인 요청 LoginRequest 와 같다) */
    static final int MAX_LOGIN_ID_LENGTH = 255;

    private final EmployeeRepository employeeRepository;
    private final EmployeeService employeeService;
    private final PasswordEncoder passwordEncoder;
    private final PasswordResetService passwordResetService;
    private final SessionTerminator sessionTerminator;
    private final AuditService auditService;
    /** 저장만 감싸는 짧은 트랜잭션 */
    private final TransactionOperations tx;
    private final CsrfLogoutHandler csrfLogoutHandler;
    private final SecurityContextLogoutHandler securityContextLogoutHandler = new SecurityContextLogoutHandler();

    @Autowired
    public InitialAccountService(EmployeeRepository employeeRepository, EmployeeService employeeService,
                                 PasswordEncoder passwordEncoder, PasswordResetService passwordResetService,
                                 SessionTerminator sessionTerminator, AuditService auditService,
                                 PlatformTransactionManager transactionManager, CsrfTokenRepository csrfTokenRepository) {
        this(employeeRepository, employeeService, passwordEncoder, passwordResetService, sessionTerminator,
                auditService, new TransactionTemplate(transactionManager), csrfTokenRepository);
    }

    /** 테스트용: 트랜잭션을 직접 넣는다 */
    InitialAccountService(EmployeeRepository employeeRepository, EmployeeService employeeService,
                          PasswordEncoder passwordEncoder, PasswordResetService passwordResetService,
                          SessionTerminator sessionTerminator, AuditService auditService,
                          TransactionOperations tx, CsrfTokenRepository csrfTokenRepository) {
        this.employeeRepository = employeeRepository;
        this.employeeService = employeeService;
        this.passwordEncoder = passwordEncoder;
        this.passwordResetService = passwordResetService;
        this.sessionTerminator = sessionTerminator;
        this.auditService = auditService;
        this.tx = tx;
        this.csrfLogoutHandler = new CsrfLogoutHandler(csrfTokenRepository);
    }

    /**
     * 아이디·비밀번호를 바꾸고 그 사람의 모든 세션(이 브라우저 포함)을 끝낸다. 실패하면 아무것도 바뀌지 않는다.
     *
     * @param employeeId 로그인한 사람(관리 전용 계정)
     */
    public void change(Long employeeId, InitialAccountRequest req,
                       HttpServletRequest request, HttpServletResponse response) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
        // 저장하면 같은 엔티티의 아이디가 새 값으로 바뀔 수 있어(같은 영속성 컨텍스트) 기록할 옛 아이디를 먼저 잡아 둔다
        String oldLoginId = employee.getEmail();
        String newLoginId;
        try {
            newLoginId = save(employee, req);
        } catch (BusinessException ex) {
            auditService.record(employeeId, employee.getName(), AUDIT_ACTION, "auth", String.valueOf(employeeId),
                    "초기 계정 설정 실패 · " + ex.getMessage(), false);
            throw ex;
        }
        auditService.record(employeeId, employee.getName(), AUDIT_ACTION, "auth", String.valueOf(employeeId),
                "초기 계정 설정: 아이디 " + oldLoginId + " → " + maskLoginId(newLoginId)
                        + " · 모든 기기 로그아웃", true);
        endAllSessions(employeeId, request, response);
    }

    /** 검사하고 저장한다. 저장한 새 아이디를 돌려준다 */
    private String save(Employee employee, InitialAccountRequest req) {
        if (!employee.isLoginIdChangeRequired()) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "아이디를 처음 바꿔야 하는 관리 전용 계정만 쓸 수 있습니다.");
        }
        String newLoginId = checkedLoginId(req.newLoginId());
        String currentPassword = req.currentPassword() == null ? "" : req.currentPassword();
        String newPassword = req.newPassword() == null ? "" : req.newPassword();
        // 같은 값은 무거운 계산 없이 먼저 돌려보낸다(지금 비밀번호가 맞는지는 알려 주지 않는다)
        if (newPassword.equals(currentPassword)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "현재 비밀번호와 다른 비밀번호를 입력하세요.");
        }
        employeeService.verifyCurrentPassword(employee, currentPassword);
        PasswordPolicy.check(newPassword, newLoginId);
        requireNoInitialIdInPassword(newPassword);
        requireUnused(newLoginId, employee.getId());
        String newHash = passwordEncoder.encode(newPassword);
        try {
            tx.executeWithoutResult(status -> {
                // 비교한 뒤 다른 곳(다른 탭의 같은 변경)에서 비밀번호가 바뀌었으면 저장하지 않는다. 이 UPDATE 가 줄을 잠근다
                if (employeeRepository.changeOwnPassword(employee.getId(), employee.getPasswordHash(), newHash) == 0) {
                    throw new BusinessException(ErrorCode.CURRENT_PASSWORD_MISMATCH);
                }
                Employee fresh = employeeRepository.findById(employee.getId())
                        .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
                requireUnused(newLoginId, fresh.getId());
                // 이메일 칸(로그인 아이디)을 바꾸면 저장 직전에 엔티티 리스너가 email_hash 도 새 아이디로 다시 만든다
                fresh.changeEmail(newLoginId);
                // 예전 아이디로 발급된 비밀번호 재설정 링크가 있으면 무효로 한다(사용자 관리의 이메일 변경과 같다)
                passwordResetService.revokeUnused(fresh.getId());
            });
        } catch (DataIntegrityViolationException ex) {
            // 검사와 저장 사이에 다른 사람이 같은 아이디를 가져간 경우(email_hash 중복 금지)
            throw duplicated();
        }
        return newLoginId;
    }

    /** 새 아이디 검사. 앞뒤 공백을 지운 값을 돌려준다 */
    static String checkedLoginId(String typed) {
        String id = typed == null ? "" : typed.trim();
        if (id.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "새 아이디를 입력하세요.");
        }
        if (id.length() > MAX_LOGIN_ID_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "아이디가 너무 깁니다. " + MAX_LOGIN_ID_LENGTH + "자까지 쓸 수 있습니다.");
        }
        // admin 이 들어간 아이디(sysAdmin, admin2 등)는 짐작하기 쉬워 막는다(2026-11-23 UI 테스트 피드백)
        if (containsInitialId(id)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "아이디에는 " + Employee.INITIAL_SYSTEM_LOGIN_ID + " 을 넣을 수 없습니다. 다른 아이디를 입력하세요.");
        }
        // @ 가 있으면 메일 주소로 보여 알림·비밀번호 메일이 그 주소로 가므로 막는다(2026-11-12 사용자 결정)
        if (id.indexOf('@') >= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "아이디에는 @ 를 쓸 수 없습니다.");
        }
        return id;
    }

    /**
     * 새 비밀번호에 admin 이 들어가면 거절한다(대소문자 무시, 2026-11-23 UI 테스트 피드백). 처음 비밀번호(admin1234!)처럼
     * 짐작하기 쉬운 값을 막으려는 이 변경만의 규칙이라 {@link PasswordPolicy}(모든 사용자 공통)에는 넣지 않는다.
     */
    static void requireNoInitialIdInPassword(String newPassword) {
        if (containsInitialId(newPassword)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "비밀번호에는 " + Employee.INITIAL_SYSTEM_LOGIN_ID + " 을 넣을 수 없습니다. 다른 비밀번호를 입력하세요.");
        }
    }

    /** admin 이 들어 있는지(대소문자 무시) */
    private static boolean containsInitialId(String value) {
        return value.toLowerCase(Locale.ROOT).contains(Employee.INITIAL_SYSTEM_LOGIN_ID);
    }

    /**
     * 이벤트 로그에 남길 새 아이디: 앞 두 글자 + "***"("sysop" → "sy***"). 이벤트 로그를 보는 사람에게 관리 계정의
     * 로그인 아이디를 다 알려 주지 않으려고 가린다(2026-11-23 UI 테스트 피드백).
     */
    static String maskLoginId(String loginId) {
        return loginId.codePoints().limit(2)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append) + "***";
    }

    /** 다른 사용자가 쓰는 아이디(대소문자 무시, email_hash)면 거절 */
    private void requireUnused(String loginId, Long selfId) {
        if (employeeRepository.findByEmail(loginId).filter(other -> !other.getId().equals(selfId)).isPresent()) {
            throw duplicated();
        }
    }

    private static BusinessException duplicated() {
        return new BusinessException(ErrorCode.EMAIL_DUPLICATED, "이미 사용 중인 아이디입니다. 다른 아이디를 입력하세요.");
    }

    /** 로그아웃과 같게: 그 사람의 모든 세션을 지우고(열린 화면에 실시간 알림), 이 브라우저의 CSRF 토큰·보안 정보도 지운다 */
    private void endAllSessions(Long employeeId, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        sessionTerminator.terminateAll(employeeId);
        csrfLogoutHandler.logout(request, response, authentication);
        securityContextLogoutHandler.logout(request, response, authentication);
    }
}
