package com.company.leave.auth;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.audit.AuditLabels;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.LoginRequest;
import com.company.leave.auth.dto.MeResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AccountStatusException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final EmployeeRepository employeeRepository;
    private final AuditService auditService;
    private final LoginAttemptService loginAttemptService;
    private final SecurityContextRepository securityContextRepository;
    private final SessionTerminator sessionTerminator;
    private final PasswordEncoder passwordEncoder;
    /** 응답 시간 맞추기용 비교 대상(아무 비밀번호와도 맞지 않음). {@link #equalizeTiming} */
    private final String timingHash;
    private final SecurityContextHolderStrategy contextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();
    /** 커스텀 JSON 로그인은 Spring 기본 로그인 필터를 거치지 않으므로 세션 고정 방지·CSRF 토큰 교체를 직접 적용. */
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextLogoutHandler securityContextLogoutHandler = new SecurityContextLogoutHandler();
    private final CsrfLogoutHandler csrfLogoutHandler;
    /** 자동 로그아웃 시간 = 서버 세션 미사용 만료(spring.session.timeout). 화면에 알려 같은 시간으로 로그아웃하게 한다 */
    private final Duration idleTimeout;
    static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofMinutes(10);
    /** 로그인 성공 뒤 내 정보(부서 이름 등 지연 로딩)를 읽는 짧은 읽기 전용 트랜잭션. {@link #login} 참고 */
    private final TransactionOperations readOnlyTx;
    /** 오늘 휴직 중인지(휴직 중이면 비밀번호가 맞아도 들어가지 못한다, 휴직 결정 7) */
    private final AbsenceStatusLookup absenceLookup;

    /** 테스트용: 자동 로그아웃 시간은 기본값, 휴직 없음 */
    public AuthService(AuthenticationManager authenticationManager,
                       EmployeeRepository employeeRepository,
                       AuditService auditService,
                       LoginAttemptService loginAttemptService,
                       SecurityContextRepository securityContextRepository,
                       CsrfTokenRepository csrfTokenRepository,
                       SessionTerminator sessionTerminator,
                       PasswordEncoder passwordEncoder) {
        this(authenticationManager, employeeRepository, auditService, loginAttemptService, securityContextRepository,
                csrfTokenRepository, sessionTerminator, passwordEncoder, AbsenceStatusLookup.none());
    }

    /** 테스트용: 자동 로그아웃 시간은 기본값, 트랜잭션 없음 */
    AuthService(AuthenticationManager authenticationManager,
                EmployeeRepository employeeRepository,
                AuditService auditService,
                LoginAttemptService loginAttemptService,
                SecurityContextRepository securityContextRepository,
                CsrfTokenRepository csrfTokenRepository,
                SessionTerminator sessionTerminator,
                PasswordEncoder passwordEncoder,
                AbsenceStatusLookup absenceLookup) {
        this(authenticationManager, employeeRepository, auditService, loginAttemptService, securityContextRepository,
                csrfTokenRepository, sessionTerminator, passwordEncoder, DEFAULT_IDLE_TIMEOUT,
                TransactionOperations.withoutTransaction(), absenceLookup);
    }

    @Autowired
    public AuthService(AuthenticationManager authenticationManager,
                       EmployeeRepository employeeRepository,
                       AuditService auditService,
                       LoginAttemptService loginAttemptService,
                       SecurityContextRepository securityContextRepository,
                       CsrfTokenRepository csrfTokenRepository,
                       SessionTerminator sessionTerminator,
                       PasswordEncoder passwordEncoder,
                       @Value("${spring.session.timeout:10m}") Duration idleTimeout,
                       PlatformTransactionManager transactionManager,
                       AbsenceStatusLookup absenceLookup) {
        this(authenticationManager, employeeRepository, auditService, loginAttemptService, securityContextRepository,
                csrfTokenRepository, sessionTerminator, passwordEncoder, idleTimeout, readOnly(transactionManager),
                absenceLookup);
    }

    private static TransactionOperations readOnly(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    AuthService(AuthenticationManager authenticationManager,
                EmployeeRepository employeeRepository,
                AuditService auditService,
                LoginAttemptService loginAttemptService,
                SecurityContextRepository securityContextRepository,
                CsrfTokenRepository csrfTokenRepository,
                SessionTerminator sessionTerminator,
                PasswordEncoder passwordEncoder,
                Duration idleTimeout,
                TransactionOperations readOnlyTx,
                AbsenceStatusLookup absenceLookup) {
        this.idleTimeout = idleTimeout;
        this.readOnlyTx = readOnlyTx;
        this.absenceLookup = absenceLookup;
        this.authenticationManager = authenticationManager;
        this.employeeRepository = employeeRepository;
        this.auditService = auditService;
        this.loginAttemptService = loginAttemptService;
        this.securityContextRepository = securityContextRepository;
        this.sessionTerminator = sessionTerminator;
        this.passwordEncoder = passwordEncoder;
        this.timingHash = passwordEncoder.encode(UUID.randomUUID().toString());
        this.sessionAuthenticationStrategy = new CompositeSessionAuthenticationStrategy(List.of(
                new ChangeSessionIdAuthenticationStrategy(),
                new CsrfAuthenticationStrategy(csrfTokenRepository)));
        this.csrfLogoutHandler = new CsrfLogoutHandler(csrfTokenRepository);
    }

    /**
     * 로그인. 전체를 트랜잭션으로 묶지 않는다: 묶으면 비밀번호 비교(BCrypt) 동안 DB 연결을 쥐고, 그 안에서
     * 감사 기록(REQUIRES_NEW)이 연결을 하나 더 기다려, 틀린 로그인을 동시에 많이 보내는 것만으로 연결 풀이
     * 바닥나 앱 전체가 멈췄다. 이제 조회·기록은 각자 짧은 트랜잭션으로 하고 한 번에 연결 하나만 쓴다.
     */
    public MeResponse login(LoginRequest request, HttpServletRequest httpRequest,
                            HttpServletResponse httpResponse) {
        // 브루트포스 방어: 같은 PC(IP)에서 연속 실패가 많으면 그 IP의 로그인 시도를 잠시 막는다.
        // 비밀번호를 비교하기 전에 실패로 먼저 센다(한꺼번에 보내도 5번까지만). 맞으면 아래에서 되돌린다
        String clientIp = httpRequest.getRemoteAddr();
        java.util.Optional<LoginAttemptService.Block> blocked = loginAttemptService.tryAcquire(clientIp, request.email());
        if (blocked.isPresent()) {
            // 막힌 동안의 요청은 DB 를 쓰지 않는다. 감사 기록은 IP·차단 기간마다 처음 한 번만
            if (blocked.get().firstInLock()) {
                LoginLog who = loginIdForLog(request.email());
                auditService.record(null, who.actor(), "LOGIN", "auth", who.accountId(),
                        "로그인 차단(시도 과다): " + who.label() + " · IP " + clientIp, false);
            }
            // 차단 중 안내. 남은 시간은 보이지 않는다(2026-11-09 사용자 결정: 차단 시간은 안내서에 적는다)
            throw new BusinessException(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS, blockedMessage());
        }
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));
        } catch (AuthenticationException ex) {
            equalizeTiming(ex, request.password());
            LoginLog who = loginIdForLog(request.email());
            auditService.record(null, who.actor(), "LOGIN", "auth", who.accountId(),
                    "로그인 실패: " + who.label() + " · IP " + clientIp, false);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, failureMessage(clientIp));
        }
        // 부서 이름(지연 로딩)까지 읽어야 해서 짧은 읽기 전용 트랜잭션 안에서(open-in-view 꺼짐)
        SignIn signIn = readOnlyTx.execute(status -> {
            Employee employee = employeeRepository.findByEmail(request.email())
                    .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));
            if (!employee.isActive()) {
                throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
            }
            // 휴직 중(확정된 휴직 기간 안)이면 비밀번호가 맞아도 들어가지 못한다(휴직 결정 7). 비밀번호를 확인한 뒤에만 보므로
            // 틀린 비밀번호에는 휴직 사실이 드러나지 않는다
            String absenceBlock = absenceLookup.currentAbsence(employee.getId())
                    .map(AbsenceStatusLookup::blockedMessage).orElse(null);
            return new SignIn(MeResponse.from(employee, idleTimeout), absenceBlock);
        });
        MeResponse me = signIn.me();
        if (signIn.absenceBlock() != null) {
            // 퇴사(비활성) 계정 거부처럼 실패 횟수는 되돌리지 않는다(tryAcquire 에서 이미 한 번 셌다). 세션도 만들지 않는다.
            // 기록은 비밀번호가 맞은 그 직원으로 남기고, 휴직 기간은 넣지 않는다
            LoginLog who = loginIdForLog(request.email());
            auditService.record(me.id(), who.actor(), AuditLabels.LOGIN_ABSENCE_BLOCKED, "auth", who.accountId(),
                    "로그인 거부(휴직 중): " + who.label() + " · IP " + clientIp, false);
            throw new BusinessException(ErrorCode.ABSENCE_LOGIN_BLOCKED, signIn.absenceBlock());
        }
        loginAttemptService.loginSucceeded(clientIp, request.email());
        auditService.record(me.id(), me.name(), "LOGIN", "auth", null, "로그인 성공", true);
        establishSession(authentication, me.id(), httpRequest, httpResponse);
        return me;
    }

    /** 비밀번호 확인 뒤 읽은 내 정보와, 휴직 중이면 그 안내(아니면 null) */
    private record SignIn(MeResponse me, String absenceBlock) {
    }

    /**
     * 틀린 로그인 안내에 이 PC 의 실패 횟수를 붙인다: "… (2 / 5)". 이번이 마지막(5번째)이라 막혔으면 차단 중 안내와
     * 같은 문장을 보인다(2026-10-22 사용자 요청, 2026-11-09 시간 표시 뺌).
     * 횟수는 IP 합계라 없는 아이디·퇴사자로 틀려도 똑같이 늘어, 계정이 있는지 알려 주지 않는다.
     */
    private String failureMessage(String clientIp) {
        int max = LoginAttemptService.MAX_ATTEMPTS;
        int failures = Math.min(loginAttemptService.failures(clientIp), max);
        if (failures >= max) {
            return blockedMessage();
        }
        return ErrorCode.INVALID_CREDENTIALS.defaultMessage() + " (" + failures + " / " + max + ")";
    }

    /** 로그인이 막혔다는 안내(2026-11-09 사용자가 정한 문장). 차단 시간은 보이지 않는다. */
    static String blockedMessage() {
        return "로그인 시도가 너무 많습니다. 나중에 다시 시도해주세요.";
    }

    /**
     * 퇴사 등 비활성 계정은 Spring 이 비밀번호를 비교하기 전에 실패시켜 응답이 눈에 띄게 빠르다. 그대로 두면
     * 응답 시간만으로 "있었던 계정"을 가려낼 수 있으므로 같은 비용의 비교를 한 번 해서 다른 실패와 시간을 맞춘다.
     */
    private void equalizeTiming(AuthenticationException ex, String password) {
        if (ex instanceof AccountStatusException) {
            passwordEncoder.matches(password == null ? "" : password, timingHash);
        }
    }

    /**
     * 로그인 실패·차단 기록의 사용자 칸(actor)과 내용에 넣을 이름(label).
     * @param actor 사용자 칸: 있는 계정이면 "이름 (아이디)", 없는 아이디면 가린 값
     * @param label 내용 문구: 있는 계정이면 "이름 계정", 없는 아이디면 가린 값
     * @param accountId 대상 ID 칸: 있는 계정이면 그 직원 ID, 없는 아이디면 null. 사용자 칸이 암호문이라(V33·V34)
     *                  이벤트 로그에서 그 직원 이름으로 찾을 때 이 칸으로 찾는다
     */
    record LoginLog(String actor, String label, String accountId) {
    }

    /** 이메일 도메인으로 그대로 남길 수 있는 글자만으로 된 도메인(점으로 나뉜 영문·숫자·하이픈). */
    private static final java.util.regex.Pattern DOMAIN = java.util.regex.Pattern.compile("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");

    /** 기록에 넣지 않을 글자: 제어 문자(줄바꿈·탭 등), 보이지 않는 서식 문자(방향 바꾸기·폭 없는 문자), 줄·문단 구분자. */
    private static final java.util.regex.Pattern UNPRINTABLE = java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    /**
     * 로그인 실패 기록에 남길 이름. 실제로 누가 입력했는지 모르므로 그 직원이 한 것으로 연결하지 않고(actorId 없음)
     * "어느 계정에 대한 시도인지"만 이름과 아이디로 보여 준다. 그 계정의 직원 ID 는 대상 ID 칸(entity_id)에 남겨
     * 이벤트 로그에서 그 직원 이름으로 찾을 수 있게 한다(2026-10-30, 암호화 뒤 사용자 칸 글자 검색이 없어져서).
     * <ul>
     *   <li>없는 아이디는 앞 두 글자만 남기고 가린다: 아이디 칸에 비밀번호를 잘못 넣은 경우 평문 비밀번호가 이벤트 로그에
     *       남지 않게. @ 뒤도 기본은 "***"로 가린다("Spring@2026!" → "Sp***@***", 보안 점검 L8). 직원 이메일에 실제로 쓰는
     *       도메인이면 그대로 둔다("no***@company.com"): 오타로 실패한 직원 시도인지 알아보기 쉽게</li>
     *   <li>줄바꿈 같은 제어 문자는 지운다: 로그인 아이디는 형식 검사가 없어(관리 계정 "admin") 무엇이든 들어오므로
     *       이벤트 로그 한 줄을 여러 줄처럼 꾸미지 못하게</li>
     * </ul>
     */
    LoginLog loginIdForLog(String typed) {
        String id = typed == null ? "" : typed.trim();
        if (!id.isEmpty()) {
            java.util.Optional<Employee> account = employeeRepository.findByEmail(id);
            if (account.isPresent()) {
                String name = printable(account.get().getName());
                String actor = name + " (" + printable(id) + ")";
                // audit_logs.actor_name 은 100자
                return new LoginLog(actor.length() > 100 ? actor.substring(0, 100) : actor, name + " 계정",
                        String.valueOf(account.get().getId()));
            }
        }
        String visible = printable(id);
        int at = visible.indexOf('@');
        String local = at >= 0 ? visible.substring(0, at) : visible;
        String masked = local.codePoints().limit(2)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append) + "***";
        String hidden = at >= 0 ? masked + "@" + domainForLog(visible.substring(at + 1))
                : masked + " (존재하지 않는 아이디)";
        return new LoginLog(hidden, hidden, null);
    }

    /** 없는 아이디의 @ 뒤: 직원 이메일에 쓰는 도메인이면 그대로, 아니면 "***". */
    private String domainForLog(String domain) {
        // 길이를 먼저 본다: 반복 그룹 정규식은 아주 긴 입력에서 스택을 깊게 쓰므로 100자 넘는 값은 정규식에 넣지 않는다
        if (domain.length() <= 100 && DOMAIN.matcher(domain).matches()
                && employeeRepository.existsByEmailEndingWithIgnoreCase("@" + domain)) {
            return domain;
        }
        return "***";
    }

    private static String printable(String value) {
        return UNPRINTABLE.matcher(value).replaceAll("");
    }

    /**
     * 로그아웃: 이 브라우저뿐 아니라 그 사람의 모든 기기·브라우저 로그인을 끊는다.
     * 다른 기기의 열린 화면은 실시간 신호로 바로 로그인 화면으로 간다.
     */
    public void logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        Authentication authentication = contextHolderStrategy.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal principal) {
            sessionTerminator.terminateAll(principal.getId());
            auditService.record(principal.getId(), principal.getName(), "LOGOUT", "auth", null,
                    "로그아웃(모든 기기)", true);
        }
        csrfLogoutHandler.logout(httpRequest, httpResponse, authentication);
        securityContextLogoutHandler.logout(httpRequest, httpResponse, authentication);
    }

    /**
     * 자동 로그아웃(화면에서 클릭·키보드·스크롤 입력 없이 idleTimeout 이 지남): 이 브라우저의 세션만 끝낸다.
     * 자리를 비운 PC 때문에 다른 기기(휴대폰 등)에서 쓰던 로그인까지 끊지 않는다.
     * 이 세션으로 연 실시간 연결도 닫는다(보안 점검 L10: 전에는 최대 30분 남았다).
     */
    public void idleLogout(HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        Authentication authentication = contextHolderStrategy.getContext().getAuthentication();
        UserPrincipal principal = authentication != null && authentication.getPrincipal() instanceof UserPrincipal p
                ? p : null;
        // 세션을 지우기 전에 ID 를 기억해 둔다
        HttpSession session = httpRequest.getSession(false);
        String sessionId = session != null ? session.getId() : null;
        if (principal != null) {
            auditService.record(principal.getId(), principal.getName(), "LOGOUT", "auth", null,
                    "자동 로그아웃(" + idleTimeout.toMinutes() + "분 동안 사용 없음)", true);
        }
        csrfLogoutHandler.logout(httpRequest, httpResponse, authentication);
        securityContextLogoutHandler.logout(httpRequest, httpResponse, authentication);
        if (principal != null && sessionId != null) {
            sessionTerminator.sessionEnded(principal.getId(), sessionId);
        }
    }

    @Transactional(readOnly = true)
    public MeResponse me(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.EMPLOYEE_NOT_FOUND));
        return MeResponse.from(employee, idleTimeout);
    }

    /**
     * 인증 결과를 세션에 저장한다.
     * 1) 기존 세션은 버리고 새로 만든다(세션 고정 방지, 이전 사람의 속성이 넘어오지 않게) + CSRF 토큰 폐기
     * 2) SecurityContext 를 세션에 명시 저장(Spring Security 6+ 는 자동 저장하지 않음)
     * 3) 사용자별 세션 조회용 인덱스를 직원 ID 로 기록(이메일은 변경될 수 있음)
     */
    private void establishSession(Authentication authentication, Long employeeId,
                                  HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        // 같은 브라우저에 남아 있던 세션(먼저 로그인한 사람 등)은 버리고 새로 만든다: 앞사람의 세션 속성이
        // 새 로그인에 넘어오지 않게
        HttpSession previous = httpRequest.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);
        SecurityContext context = contextHolderStrategy.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolderStrategy.setContext(context);
        securityContextRepository.saveContext(context, httpRequest, httpResponse);
        httpRequest.getSession().setAttribute(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME,
                SessionTerminator.principalName(employeeId));
    }
}
