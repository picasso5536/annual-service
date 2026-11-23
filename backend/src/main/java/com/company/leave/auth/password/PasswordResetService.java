package com.company.leave.auth.password;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.domain.PasswordResetToken;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AccountMailEvents;
import com.company.leave.mail.AccountMailTemplates;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 비밀번호 재설정(1회용 링크).
 * <ul>
 *   <li>토큰: SecureRandom 32바이트 → Base64URL. DB 에는 SHA-256 hex 만 저장</li>
 *   <li>유효 30분, 1회용. 새로 발급하면 그 사용자의 이전 미사용 토큰은 무효</li>
 *   <li>요청만으로는 기존 비밀번호를 바꾸지 않는다(링크만 발송)</li>
 *   <li>본인 요청(비밀번호 찾기)인데 아직 첫 비밀번호를 바꾸지 않은 계정({@link Employee#isPasswordChangeRequired()})이면
 *       링크를 만들지 않고 임시 비밀번호로 먼저 로그인하라는 안내 메일을 보낸다(2026-11-23 UI 테스트 피드백).
 *       관리자 초기화({@link #issue})는 그대로 링크를 보낸다</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    static final Duration TOKEN_VALIDITY = Duration.ofMinutes(AccountMailTemplates.RESET_LINK_VALID_MINUTES);
    private static final int TOKEN_BYTES = 32;

    private final PasswordResetTokenRepository tokenRepository;
    private final EmployeeRepository employeeRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final SessionTerminator sessionTerminator;
    private final ResetRequestLimiter requestLimiter;
    private final AuditService auditService;
    private final Clock clock;
    /** 비밀번호 찾기 요청의 토큰 발급만 감싸는 트랜잭션. {@link #requestReset(String, String)} 참고 */
    private final TransactionOperations tx;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public PasswordResetService(PasswordResetTokenRepository tokenRepository,
                                EmployeeRepository employeeRepository,
                                PasswordEncoder passwordEncoder,
                                ApplicationEventPublisher eventPublisher,
                                SessionTerminator sessionTerminator,
                                ResetRequestLimiter requestLimiter,
                                AuditService auditService,
                                PlatformTransactionManager transactionManager) {
        this(tokenRepository, employeeRepository, passwordEncoder, eventPublisher, sessionTerminator,
                requestLimiter, auditService, Clock.systemUTC(), new TransactionTemplate(transactionManager));
    }

    PasswordResetService(PasswordResetTokenRepository tokenRepository,
                         EmployeeRepository employeeRepository,
                         PasswordEncoder passwordEncoder,
                         ApplicationEventPublisher eventPublisher,
                         SessionTerminator sessionTerminator,
                         ResetRequestLimiter requestLimiter,
                         AuditService auditService,
                         Clock clock,
                         TransactionOperations tx) {
        this.tokenRepository = tokenRepository;
        this.employeeRepository = employeeRepository;
        this.passwordEncoder = passwordEncoder;
        this.eventPublisher = eventPublisher;
        this.sessionTerminator = sessionTerminator;
        this.requestLimiter = requestLimiter;
        this.auditService = auditService;
        this.clock = clock;
        this.tx = tx;
    }

    /**
     * 본인 요청(비밀번호 찾기). 등록 여부·제한 초과와 관계없이 호출부는 항상 같은 응답을 준다
     * (계정 존재 여부 노출 방지). 재직 중인 등록 계정이고 횟수 제한 이내일 때만 메일을 보낸다.
     */
    public void requestReset(String email) {
        requestReset(email, null);
    }

    /**
     * 응답은 항상 같다(계정 존재 여부를 알리지 않음). 이메일·IP 한도를 넘으면 조용히 보내지 않는다(DB 도 쓰지 않음).
     * 첫 비밀번호를 바꾸기 전인 계정은 토큰을 만들지 않고 안내 메일만 보낸다({@link AccountMailEvents.FirstPasswordGuide}):
     * 임시 비밀번호로 먼저 로그인하면 되는 사람이라 링크를 줄 까닭이 없다. 한도는 안내 메일에도 똑같이 센다.
     * 토큰 발급({@link #issue}, 같은 객체 호출이라 @Transactional 이 걸리지 않음)만 짧은 트랜잭션으로 감싸고,
     * 감사 기록(REQUIRES_NEW)은 그 트랜잭션이 끝난 뒤 남긴다: 안에서 남기면 한 요청이 DB 연결을 둘 쥔다(로그인과 같은 문제).
     */
    public void requestReset(String email, String clientIp) {
        if (!(clientIp == null ? requestLimiter.tryAcquire(email) : requestLimiter.tryAcquire(email, clientIp))) {
            // 입력한 이메일·IP 는 개인정보라 서버 로그에 쓰지 않는다(2026-10-29 추가 결정 1)
            log.warn("비밀번호 재설정 요청 제한 초과(이메일 30분 {}회 · IP 1시간 {}회)",
                    ResetRequestLimiter.MAX_REQUESTS, ResetRequestLimiter.MAX_REQUESTS_PER_IP);
            return;
        }
        Requested requested = tx.execute(status -> employeeRepository.findByEmail(email.trim())
                .filter(Employee::isActive)
                .map(employee -> {
                    if (employee.isPasswordChangeRequired()) {
                        eventPublisher.publishEvent(
                                new AccountMailEvents.FirstPasswordGuide(employee.getEmail(), employee.getName()));
                        return new Requested(employee, true);
                    }
                    issue(employee);
                    return new Requested(employee, false);
                })
                .orElse(null));
        if (requested != null) {
            auditService.record(requested.employee().getId(), requested.employee().getName(),
                    "PASSWORD_RESET_REQUEST", "auth", null,
                    requested.guideOnly() ? GUIDE_ONLY_AUDIT_DETAIL : "비밀번호 재설정 링크 요청", true);
        }
    }

    /** 첫 비밀번호 변경 전 계정의 비밀번호 찾기 이벤트 로그 상세(링크 요청과 구분) */
    static final String GUIDE_ONLY_AUDIT_DETAIL = "비밀번호 재설정 요청(첫 비밀번호 변경 전: 안내 메일)";

    /** 비밀번호 찾기로 메일을 보낸 직원. guideOnly 면 링크 없이 안내 메일만 보냈다 */
    private record Requested(Employee employee, boolean guideOnly) {
    }

    /** 새 토큰 발급 + 재설정 메일 발송(커밋 후). 관리자 초기화에서도 사용. */
    @Transactional
    public void issue(Employee employee) {
        tokenRepository.deleteUnusedByEmployeeId(employee.getId());
        String rawToken = newRawToken();
        Instant now = clock.instant();
        tokenRepository.save(new PasswordResetToken(
                employee.getId(), sha256Hex(rawToken), now, now.plus(TOKEN_VALIDITY)));
        eventPublisher.publishEvent(
                new AccountMailEvents.PasswordReset(employee.getEmail(), employee.getName(), rawToken));
    }

    /**
     * 아직 쓰지 않은 재설정 링크를 모두 무효로 한다. 이메일이 바뀌면 부르며, 예전 주소로 간 링크로는
     * 더 이상 비밀번호를 바꿀 수 없다(오류 분석 L13).
     */
    @Transactional
    public void revokeUnused(Long employeeId) {
        tokenRepository.deleteUnusedByEmployeeId(employeeId);
    }

    /**
     * 재설정 화면을 열 때 링크가 아직 쓸 수 있는지만 본다(바꾸지 않음). 만료·사용됨·새 요청으로 무효가 된 링크면
     * 비밀번호를 입력하기 전에 바로 "만료" 안내를 띄우기 위해서다(2026-10-22 사용자 요청).
     */
    @Transactional(readOnly = true)
    public void check(String rawToken) {
        Instant now = clock.instant();
        tokenRepository.findByTokenHash(sha256Hex(rawToken))
                .filter(t -> t.isUsable(now))
                .flatMap(t -> employeeRepository.findById(t.getEmployeeId()))
                .filter(Employee::isActive)
                .orElseThrow(() -> new BusinessException(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
    }

    /**
     * 링크로 새 비밀번호 설정. 성공 시 토큰 사용 처리, 변경 요구 해제, 그 사용자의 모든 세션 종료.
     * 변경이 요구된 계정은 지금(임시) 비밀번호와 같은 값을 거부한다({@link #requireDifferentFromTemporary}).
     */
    @Transactional
    public void confirm(String rawToken, String newPassword) {
        Instant now = clock.instant();
        PasswordResetToken token = tokenRepository.findByTokenHash(sha256Hex(rawToken))
                .filter(t -> t.isUsable(now))
                .orElseThrow(() -> new BusinessException(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
        Employee employee = employeeRepository.findById(token.getEmployeeId())
                .filter(Employee::isActive)
                .orElseThrow(() -> new BusinessException(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
        // 규칙에 안 맞으면 링크를 쓰지 않은 채로 둬서 같은 링크로 다시 시도할 수 있게
        PasswordPolicy.check(newPassword, employee.getEmail());
        requireDifferentFromTemporary(employee, newPassword);
        if (tokenRepository.markUsed(token.getId(), now) != 1) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_TOKEN_INVALID); // 동시에 먼저 사용됨
        }
        employee.setOwnPassword(passwordEncoder.encode(newPassword));
        sessionTerminator.terminateAll(employee.getId());
        auditService.record(employee.getId(), employee.getName(), "PASSWORD_RESET", "auth", null,
                "재설정 링크로 비밀번호 변경", true);
    }

    /**
     * "비밀번호 변경 필요" 계정(새 직원·관리자 초기화로 임시 비밀번호를 받은 사람)은 지금 비밀번호와 같은 값으로 바꿀 수 없다.
     * 막지 않으면 메일로 받은 임시 비밀번호를 그대로 다시 넣어 변경 요구만 풀 수 있었다(Fable 점검 2026-11-12 L2).
     * 내 비밀번호 변경·처음 관리 계정 변경과 같은 문구를 쓴다. 변경 요구가 없는 계정은 본인이 정한 비밀번호라 따로 막지 않는다.
     */
    private void requireDifferentFromTemporary(Employee employee, String newPassword) {
        if (employee.isPasswordChangeRequired() && passwordEncoder.matches(newPassword, employee.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "현재 비밀번호와 다른 비밀번호를 입력하세요.");
        }
    }

    private String newRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 사용할 수 없습니다", e);
        }
    }
}
