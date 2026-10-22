package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.domain.PasswordResetToken;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AccountMailEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 비밀번호 재설정(1회용 링크, PasswordResetService) 규칙을 지키는 테스트.
 * 토큰은 SecureRandom 32바이트를 Base64URL 로 만들어 메일로 보내고 DB 에는 SHA-256 해시만 저장한다. 30분 유효, 한 번만 쓸 수 있고,
 * 새로 발급하면 이전 미사용 토큰은 지운다. 요청만으로는 비밀번호를 바꾸지 않으며, 링크로 바꾸면 그 사람의 모든 세션을 끊는다.
 * 근거: docs/developer/developer-guide.md 5장(비밀번호 재설정), 3장(강제 로그아웃).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("비밀번호 재설정")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PasswordResetServiceTest {

    // 공통 준비: 고정 시각(만료 계산 기준), 재설정 대상 직원의 이메일·ID
    private static final Instant NOW = Instant.parse("2027-01-04T01:00:00Z");
    private static final String EMAIL = "user@company.com";
    private static final long EMPLOYEE_ID = 7L;

    @Mock
    private PasswordResetTokenRepository tokenRepository;
    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private SessionTerminator sessionTerminator;
    @Mock
    private ResetRequestLimiter requestLimiter;
    @Mock
    private AuditService auditService;

    private PasswordResetService service;

    // 공통 준비: 시계를 NOW 로 고정하고 트랜잭션 없이 바로 실행하는 서비스
    @BeforeEach
    void setUp() {
        service = new PasswordResetService(tokenRepository, employeeRepository, passwordEncoder, eventPublisher,
                sessionTerminator, requestLimiter, auditService, Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction());
    }

    // --- 토큰 발급 ---

    // 예전 링크가 살아 있으면 여러 장의 링크가 유효해진다. 또 DB 가 새도 링크를 만들 수 없게 원문이 아닌 해시만 둬야 한다.
    @Test
    void 발급하면_이전_미사용_토큰을_지우고_새_토큰의_해시만_저장한다() {
        // given: 재직 직원
        Employee employee = 직원(EmployeeStatus.ACTIVE);

        // when: 토큰을 발급한다
        service.issue(employee);

        // then: 이전 미사용 토큰을 먼저 지우고 그다음 새 토큰을 저장한다
        InOrder order = inOrder(tokenRepository);
        order.verify(tokenRepository).deleteUnusedByEmployeeId(EMPLOYEE_ID);
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        order.verify(tokenRepository).save(saved.capture());

        // then: 저장된 값은 메일로 보낸 원문의 SHA-256 hex(64자)이고 원문과 다르다
        String rawToken = 발송된_토큰();
        assertThat(saved.getValue().getTokenHash())
                .hasSize(64)
                .matches("[0-9a-f]{64}")
                .isEqualTo(PasswordResetService.sha256Hex(rawToken))
                .isNotEqualTo(rawToken);
        assertThat(saved.getValue().getEmployeeId()).isEqualTo(EMPLOYEE_ID);
    }

    // 메일 문구가 안내하는 유효 시간(30분)과 실제 만료 시각이 같아야 한다.
    @Test
    void 발급한_토큰은_30분_동안_유효하다() {
        // when: 토큰을 발급한다
        service.issue(직원(EmployeeStatus.ACTIVE));

        // then: 만료 시각이 발급 시각 + 30분이다
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenRepository).save(saved.capture());
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
    }

    // 32바이트 무작위 값은 짐작할 수 없는 길이이고, URL 에 그대로 넣을 수 있는 문자(패딩 없음)여야 링크가 깨지지 않는다.
    @Test
    void 토큰은_32바이트_Base64URL_원문으로_메일에_실린다() {
        // when: 토큰을 발급한다
        service.issue(직원(EmployeeStatus.ACTIVE));

        // then: 메일에 실린 원문이 Base64URL 문자 43자(32바이트, 패딩 없음)다
        assertThat(발송된_토큰()).matches("[A-Za-z0-9_-]{43}");
    }

    // --- 본인 요청 ---

    // 정상 경로: 한도 안의 재직 직원이면 토큰 저장과 메일 발송이 모두 일어난다.
    @Test
    void 재직_중인_등록_계정이면_재설정_메일을_보낸다() {
        // given: 한도 안이고, 그 이메일의 재직 직원이 있다
        when(requestLimiter.tryAcquire(EMAIL)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(직원(EmployeeStatus.ACTIVE)));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL);

        // then: 토큰을 저장하고 재설정 메일 이벤트를 낸다
        verify(tokenRepository).save(any(PasswordResetToken.class));
        verify(eventPublisher).publishEvent(any(AccountMailEvents.PasswordReset.class));
    }

    // 남이 내 이메일로 비밀번호 찾기를 눌러도 내 비밀번호가 바뀌거나 로그인이 끊기면 안 된다(링크만 보낸다).
    @Test
    void 요청만으로는_기존_비밀번호를_바꾸지_않는다() {
        // given: 한도 안의 재직 직원과 지금 비밀번호 해시
        when(requestLimiter.tryAcquire(EMAIL)).thenReturn(true);
        Employee employee = 직원(EmployeeStatus.ACTIVE);
        String before = employee.getPasswordHash();
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL);

        // then: 비밀번호는 그대로이고 암호화·세션 종료도 일어나지 않는다
        assertThat(employee.getPasswordHash()).isEqualTo(before);
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 없는 이메일에 오류를 내면 응답 차이로 "등록된 이메일"을 알아낼 수 있으므로 조용히 끝나야 한다.
    @Test
    void 등록되지_않은_이메일이면_예외_없이_아무것도_하지_않는다() {
        // given: 한도 안이지만 그 이메일의 직원이 없다
        when(requestLimiter.tryAcquire(EMAIL)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL);

        // then: 토큰도 메일도 없다(예외 없음)
        verify(tokenRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    // 퇴사자가 재설정 링크로 다시 계정을 쓰게 되면 안 된다.
    @Test
    void 퇴사자면_메일을_보내지_않는다() {
        // given: 한도 안이지만 그 이메일의 직원이 퇴사 상태다
        when(requestLimiter.tryAcquire(EMAIL)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(직원(EmployeeStatus.RESIGNED)));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL);

        // then: 토큰도 메일도 없다
        verify(tokenRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    // 한도를 넘은 요청이 DB 를 쓰면 반복 요청만으로 DB 부하를 줄 수 있다. 한도 초과는 DB 를 건드리지 않고 조용히 끝난다.
    @Test
    void 횟수_제한을_넘으면_계정을_조회하지도_않는다() {
        // given: 요청 횟수 한도를 넘었다
        when(requestLimiter.tryAcquire(EMAIL)).thenReturn(false);

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL);

        // then: 직원 조회·토큰 저장·메일 모두 없다
        verifyNoInteractions(employeeRepository, tokenRepository, eventPublisher);
    }

    // --- 링크로 재설정 ---

    // 재설정에 성공하면 관리자 초기화로 걸린 "비밀번호 변경 필요"도 풀리고, 비밀번호를 훔쳐 쓰던 다른 기기 로그인도 끊겨야 한다.
    @Test
    void 유효한_토큰이면_비밀번호를_바꾸고_변경_요구를_풀고_모든_세션을_끊는다() {
        // given: 비밀번호 변경이 요구된 재직 직원, 아직 1분 남은 토큰, 사용 처리 성공(1행)
        Employee employee = 직원(EmployeeStatus.ACTIVE);
        employee.requirePasswordChange();
        PasswordResetToken token = 토큰(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("raw"))).thenReturn(Optional.of(token));
        when(tokenRepository.markUsed(token.getId(), NOW)).thenReturn(1);
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee));
        when(passwordEncoder.encode("newPassword1!")).thenReturn("new-hash");

        // when: 링크의 원문 토큰과 새 비밀번호로 재설정한다
        service.confirm("raw", "newPassword1!");

        // then: 새 해시로 바뀌고, 변경 요구가 풀리고, 그 직원의 모든 세션이 끊긴다
        assertThat(employee.getPasswordHash()).isEqualTo("new-hash");
        assertThat(employee.isPasswordChangeRequired()).isFalse();
        verify(sessionTerminator).terminateAll(EMPLOYEE_ID);
    }

    // 만료 경계: 1초라도 지난 토큰은 거부하고, 사용 처리(markUsed)까지 가지 않아야 한다.
    @Test
    void 만료된_토큰은_거부한다() {
        // given: 1초 전에 만료된 토큰
        PasswordResetToken token = 토큰(NOW.minusSeconds(1));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        // when & then: 재설정이 거부되고 토큰 사용 처리도 하지 않는다
        재설정이_거부되는지_확인("raw");
        verify(tokenRepository, never()).markUsed(anyLong(), any());
    }

    // 메일함에 남은 링크를 다른 사람이 나중에 다시 써서 비밀번호를 바꾸지 못하게 한다(1회용).
    @Test
    void 이미_사용한_토큰은_두_번째_사용을_거부한다() {
        // given: 만료 전이지만 10초 전에 이미 사용된 토큰
        PasswordResetToken token = 토큰(NOW.plusSeconds(60));
        ReflectionTestUtils.setField(token, "usedAt", NOW.minusSeconds(10));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        // when & then: 재설정이 거부된다
        재설정이_거부되는지_확인("raw");
    }

    // 두 요청이 동시에 "아직 안 씀"을 읽어도, DB 의 조건부 사용 처리(markUsed)가 0행이면 늦은 쪽은 실패해야 한다.
    @Test
    void 동시에_두_번_제출되면_먼저_사용된_쪽만_성공한다() {
        // given: 읽을 때는 유효했지만 다른 요청이 먼저 써서 사용 처리 결과가 0행이다
        PasswordResetToken token = 토큰(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(직원(EmployeeStatus.ACTIVE)));
        when(tokenRepository.markUsed(eq(token.getId()), eq(NOW))).thenReturn(0); // 다른 요청이 먼저 사용

        // when & then: 이 요청은 거부되고 비밀번호도 바뀌지 않는다
        재설정이_거부되는지_확인("raw");
    }

    // 규칙에 걸렸다고 링크를 써 버리면 사용자가 메일을 다시 요청해야 한다. 같은 링크로 다시 시도할 수 있게 남겨 둔다.
    @Test
    void 새_비밀번호가_규칙에_맞지_않으면_바꾸지_않고_링크도_쓰지_않은_채로_둔다() {
        // given: 재직 직원과 유효한 토큰
        Employee employee = 직원(EmployeeStatus.ACTIVE);
        PasswordResetToken token = 토큰(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee));

        // when & then: 소문자만 8자인 새 비밀번호는 INVALID_INPUT("2종류 이상")으로 거부된다
        assertThatThrownBy(() -> service.confirm("raw", "abcdefgh"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("2종류 이상");
                });
        // then: 토큰은 쓰지 않은 채로 남고, 비밀번호·세션도 그대로다
        verify(tokenRepository, never()).markUsed(anyLong(), any());
        verifyNoInteractions(passwordEncoder, sessionTerminator);
        assertThat(employee.getPasswordHash()).isEqualTo("old-hash");
    }

    // 지어낸 토큰이나 이전 발급으로 지워진 토큰은 NullPointerException 이 아니라 "링크가 유효하지 않음"으로 끝나야 한다.
    @Test
    void 없는_토큰은_거부한다() {
        // given: 해시로 찾은 토큰이 없다
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.empty());

        // when & then: 재설정이 거부된다
        재설정이_거부되는지_확인("unknown");
    }

    // --- 화면을 열 때 링크 확인 ---

    // 재설정 화면은 열자마자 이 확인을 부른다. 쓸 수 있는 링크면 입력 화면을 그대로 보여 줘야 한다(아무것도 바꾸지 않음).
    @Test
    void 쓸_수_있는_링크면_확인을_통과하고_아무것도_바꾸지_않는다() {
        // given: 아직 1분 남은 토큰, 재직 직원
        PasswordResetToken token = 토큰(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("raw"))).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(직원(EmployeeStatus.ACTIVE)));

        // when: 링크를 확인한다
        service.check("raw");

        // then: 토큰을 쓰지 않고 비밀번호·세션도 건드리지 않는다
        verify(tokenRepository, never()).markUsed(anyLong(), any());
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 2026-10-22 사용자 테스트: 새로 요청해 무효가 된 예전 링크도 입력 화면이 열려, 저장을 눌러서야 만료를 알았다.
    // 만료·사용됨·없는 링크는 화면을 열 때 바로 거부해야 한다.
    @Test
    void 만료됐거나_사용됐거나_없는_링크는_확인에서_거부한다() {
        // given: 1초 전에 만료된 토큰, 이미 사용한 토큰, 없는 토큰(새 요청으로 지워진 예전 링크)
        PasswordResetToken 만료 = 토큰(NOW.minusSeconds(1));
        PasswordResetToken 사용됨 = 토큰(NOW.plusSeconds(60));
        ReflectionTestUtils.setField(사용됨, "usedAt", NOW.minusSeconds(10));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("expired"))).thenReturn(Optional.of(만료));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("used"))).thenReturn(Optional.of(사용됨));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("old"))).thenReturn(Optional.empty());

        // when & then: 셋 다 PASSWORD_RESET_TOKEN_INVALID
        for (String raw : new String[] {"expired", "used", "old"}) {
            assertThatThrownBy(() -> service.check(raw)).as(raw)
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
        }
    }

    // 퇴사한 사람의 링크로는 비밀번호를 바꿀 수 없으니(confirm 과 같은 기준) 화면도 열어 주지 않는다.
    @Test
    void 퇴사자의_링크는_확인에서_거부한다() {
        // given: 유효 기간 안의 토큰이지만 직원이 퇴사했다
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(토큰(NOW.plusSeconds(60))));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(직원(EmployeeStatus.RESIGNED)));

        // when & then: PASSWORD_RESET_TOKEN_INVALID
        assertThatThrownBy(() -> service.check("raw"))
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
    }

    // --- 테스트 도구 ---

    // 재설정이 PASSWORD_RESET_TOKEN_INVALID 로 거부되고, 비밀번호 암호화·세션 종료가 전혀 일어나지 않았는지 확인한다
    private void 재설정이_거부되는지_확인(String rawToken) {
        assertThatThrownBy(() -> service.confirm(rawToken, "newPassword1!"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 재설정 메일 이벤트가 그 직원 이메일로 나갔는지 확인하고, 메일에 실린 원문 토큰을 꺼낸다
    private String 발송된_토큰() {
        ArgumentCaptor<AccountMailEvents.PasswordReset> event =
                ArgumentCaptor.forClass(AccountMailEvents.PasswordReset.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().email()).isEqualTo(EMAIL);
        return event.getValue().resetToken();
    }

    // 주어진 재직 상태의 직원(ID 7, 비밀번호 해시 "old-hash")을 만든다
    private Employee 직원(EmployeeStatus status) {
        Employee employee = Employee.builder()
                .email(EMAIL)
                .passwordHash("old-hash")
                .name("홍길동")
                .status(status)
                .build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        return employee;
    }

    // 10분 전에 발급되어 주어진 시각에 만료되는, 아직 쓰지 않은 그 직원의 토큰(ID 100)을 만든다
    private PasswordResetToken 토큰(Instant expiresAt) {
        PasswordResetToken token = new PasswordResetToken(EMPLOYEE_ID, "hash", NOW.minusSeconds(600), expiresAt);
        ReflectionTestUtils.setField(token, "id", 100L);
        return token;
    }
}
