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
 * 비밀번호 변경이 요구된 계정은 지금(임시) 비밀번호와 같은 값으로 재설정할 수 없다(Fable 점검 2026-11-12 L2).
 * 근거: docs/developer/developer-reference.html 6-4장(비밀번호 재설정), 6-1장(강제 로그아웃).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("비밀번호 재설정")
class PasswordResetServiceTest {

    // 공통 준비: 고정 시각(만료 계산 기준), 재설정 대상 직원의 이메일·ID, 비밀번호 찾기 요청을 보낸 접속 IP
    // (화면 요청은 늘 IP 와 함께 오므로 이메일·IP 한도를 함께 보는 경로로 시험한다)
    private static final Instant NOW = Instant.parse("2027-01-04T01:00:00Z");
    private static final String EMAIL = "user@company.com";
    private static final String IP = "10.0.0.1";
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
    @DisplayName("발급하면 이전 미사용 토큰을 지우고 새 토큰의 해시만 저장한다")
    void issuingDeletesUnusedTokensAndStoresOnlyNewTokenHash() {
        // given: 재직 직원
        Employee employee = employee(EmployeeStatus.ACTIVE);

        // when: 토큰을 발급한다
        service.issue(employee);

        // then: 이전 미사용 토큰을 먼저 지우고 그다음 새 토큰을 저장한다
        InOrder order = inOrder(tokenRepository);
        order.verify(tokenRepository).deleteUnusedByEmployeeId(EMPLOYEE_ID);
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        order.verify(tokenRepository).save(saved.capture());

        // then: 저장된 값은 메일로 보낸 원문의 SHA-256 hex(64자)이고 원문과 다르다
        String rawToken = sentToken();
        assertThat(saved.getValue().getTokenHash())
                .hasSize(64)
                .matches("[0-9a-f]{64}")
                .isEqualTo(PasswordResetService.sha256Hex(rawToken))
                .isNotEqualTo(rawToken);
        assertThat(saved.getValue().getEmployeeId()).isEqualTo(EMPLOYEE_ID);
    }

    // 메일 문구가 안내하는 유효 시간(30분)과 실제 만료 시각이 같아야 한다.
    @Test
    @DisplayName("발급한 토큰은 30분 동안 유효하다")
    void issuedTokenIsValidFor30Minutes() {
        // when: 토큰을 발급한다
        service.issue(employee(EmployeeStatus.ACTIVE));

        // then: 만료 시각이 발급 시각 + 30분이다
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenRepository).save(saved.capture());
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
    }

    // 32바이트 무작위 값은 짐작할 수 없는 길이이고, URL 에 그대로 넣을 수 있는 문자(패딩 없음)여야 링크가 깨지지 않는다.
    @Test
    @DisplayName("토큰은 32바이트 Base64URL 원문으로 메일에 실린다")
    void mailCarriesRaw32ByteBase64UrlToken() {
        // when: 토큰을 발급한다
        service.issue(employee(EmployeeStatus.ACTIVE));

        // then: 메일에 실린 원문이 Base64URL 문자 43자(32바이트, 패딩 없음)다
        assertThat(sentToken()).matches("[A-Za-z0-9_-]{43}");
    }

    // --- 본인 요청 ---

    // 정상 경로: 한도 안의 재직 직원이면 토큰 저장과 메일 발송이 모두 일어난다.
    @Test
    @DisplayName("재직 중인 등록 계정이면 재설정 메일을 보낸다")
    void sendsResetMailForActiveRegisteredAccount() {
        // given: 한도 안이고, 그 이메일의 재직 직원이 있다
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 토큰을 저장하고 재설정 메일 이벤트를 낸다
        verify(tokenRepository).save(any(PasswordResetToken.class));
        verify(eventPublisher).publishEvent(any(AccountMailEvents.PasswordReset.class));
    }

    // 2026-11-23 UI 테스트 피드백: 첫 비밀번호를 바꾸기 전인 직원은 계정 생성 메일의 임시 비밀번호로 로그인하면 된다.
    // 링크를 주면 그 첫 로그인을 건너뛴다. 토큰은 만들지 않고 안내 메일만 보내며, 이벤트 로그 문구로 링크 요청과 구분한다.
    @Test
    @DisplayName("첫 비밀번호를 바꾸기 전인 계정이면 재설정 링크 대신 안내 메일을 보낸다")
    void sendsGuideMailInsteadOfLinkBeforeFirstPasswordChange() {
        // given: 한도 안이고, 임시 비밀번호를 아직 바꾸지 않은 재직 직원
        Employee employee = employee(EmployeeStatus.ACTIVE);
        employee.requirePasswordChange();
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 토큰은 지우지도 만들지도 않고, 재설정 메일이 아닌 안내 메일 이벤트만 낸다
        verifyNoInteractions(tokenRepository);
        verify(eventPublisher).publishEvent(new AccountMailEvents.FirstPasswordGuide(EMAIL, "홍길동"));
        verify(eventPublisher, never()).publishEvent(any(AccountMailEvents.PasswordReset.class));
        // then: 이벤트 로그는 안내 메일 요청으로 남는다
        verify(auditService).record(EMPLOYEE_ID, "홍길동", "PASSWORD_RESET_REQUEST", "auth", null,
                "비밀번호 재설정 요청(첫 비밀번호 변경 전: 안내 메일)", true);
    }

    // 임시 비밀번호 메일을 잃어버린 직원은 인사관리자에게 재설정 메일을 요청한다. 관리자 초기화(issue)까지 안내로 바뀌면 길이 없어진다.
    @Test
    @DisplayName("관리자 초기화는 첫 비밀번호를 바꾸기 전인 계정에도 재설정 링크를 보낸다")
    void adminIssueStillSendsLinkBeforeFirstPasswordChange() {
        // given: 임시 비밀번호를 아직 바꾸지 않은 재직 직원
        Employee employee = employee(EmployeeStatus.ACTIVE);
        employee.requirePasswordChange();

        // when: 관리자 초기화로 발급한다
        service.issue(employee);

        // then: 토큰을 저장하고 재설정 링크 메일을 낸다
        verify(tokenRepository).save(any(PasswordResetToken.class));
        assertThat(sentToken()).isNotBlank();
    }

    // 남이 내 이메일로 비밀번호 찾기를 눌러도 내 비밀번호가 바뀌거나 로그인이 끊기면 안 된다(링크만 보낸다).
    @Test
    @DisplayName("요청만으로는 기존 비밀번호를 바꾸지 않는다")
    void requestAloneDoesNotChangePassword() {
        // given: 한도 안의 재직 직원과 지금 비밀번호 해시
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(true);
        Employee employee = employee(EmployeeStatus.ACTIVE);
        String before = employee.getPasswordHash();
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 비밀번호는 그대로이고 암호화·세션 종료도 일어나지 않는다
        assertThat(employee.getPasswordHash()).isEqualTo(before);
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 없는 이메일에 오류를 내면 응답 차이로 "등록된 이메일"을 알아낼 수 있으므로 조용히 끝나야 한다.
    @Test
    @DisplayName("등록되지 않은 이메일이면 예외 없이 아무것도 하지 않는다")
    void unknownEmailDoesNothingWithoutError() {
        // given: 한도 안이지만 그 이메일의 직원이 없다
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 토큰도 메일도 없다(예외 없음)
        verify(tokenRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    // 퇴사자가 재설정 링크로 다시 계정을 쓰게 되면 안 된다.
    @Test
    @DisplayName("퇴사자면 메일을 보내지 않는다")
    void doesNotMailResignedEmployee() {
        // given: 한도 안이지만 그 이메일의 직원이 퇴사 상태다
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(true);
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee(EmployeeStatus.RESIGNED)));

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 토큰도 메일도 없다
        verify(tokenRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    // 한도를 넘은 요청이 DB 를 쓰면 반복 요청만으로 DB 부하를 줄 수 있다. 한도 초과는 DB 를 건드리지 않고 조용히 끝난다.
    @Test
    @DisplayName("횟수 제한을 넘으면 계정을 조회하지도 않는다")
    void doesNotLookUpAccountWhenRateLimited() {
        // given: 요청 횟수 한도를 넘었다
        when(requestLimiter.tryAcquire(EMAIL, IP)).thenReturn(false);

        // when: 비밀번호 찾기를 요청한다
        service.requestReset(EMAIL, IP);

        // then: 직원 조회·토큰 저장·메일 모두 없다
        verifyNoInteractions(employeeRepository, tokenRepository, eventPublisher);
    }

    // --- 링크로 재설정 ---

    // 재설정에 성공하면 관리자 초기화로 걸린 "비밀번호 변경 필요"도 풀리고, 비밀번호를 훔쳐 쓰던 다른 기기 로그인도 끊겨야 한다.
    @Test
    @DisplayName("유효한 토큰이면 비밀번호를 바꾸고 변경 요구를 풀고 모든 세션을 끊는다")
    void validTokenChangesPasswordClearsChangeFlagAndEndsSessions() {
        // given: 비밀번호 변경이 요구된 재직 직원, 아직 1분 남은 토큰, 사용 처리 성공(1행)
        Employee employee = employee(EmployeeStatus.ACTIVE);
        employee.requirePasswordChange();
        PasswordResetToken token = token(NOW.plusSeconds(60));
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
    @DisplayName("만료된 토큰은 거부한다")
    void rejectsExpiredToken() {
        // given: 1초 전에 만료된 토큰
        PasswordResetToken token = token(NOW.minusSeconds(1));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        // when & then: 재설정이 거부되고 토큰 사용 처리도 하지 않는다
        assertResetRejected("raw");
        verify(tokenRepository, never()).markUsed(anyLong(), any());
    }

    // 메일함에 남은 링크를 다른 사람이 나중에 다시 써서 비밀번호를 바꾸지 못하게 한다(1회용).
    @Test
    @DisplayName("이미 사용한 토큰은 두 번째 사용을 거부한다")
    void rejectsSecondUseOfUsedToken() {
        // given: 만료 전이지만 10초 전에 이미 사용된 토큰
        PasswordResetToken token = token(NOW.plusSeconds(60));
        ReflectionTestUtils.setField(token, "usedAt", NOW.minusSeconds(10));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        // when & then: 재설정이 거부된다
        assertResetRejected("raw");
    }

    // 두 요청이 동시에 "아직 안 씀"을 읽어도, DB 의 조건부 사용 처리(markUsed)가 0행이면 늦은 쪽은 실패해야 한다.
    @Test
    @DisplayName("동시에 두 번 제출되면 먼저 사용된 쪽만 성공한다")
    void onlyFirstOfTwoConcurrentSubmissionsSucceeds() {
        // given: 읽을 때는 유효했지만 다른 요청이 먼저 써서 사용 처리 결과가 0행이다
        PasswordResetToken token = token(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));
        when(tokenRepository.markUsed(eq(token.getId()), eq(NOW))).thenReturn(0); // 다른 요청이 먼저 사용

        // when & then: 이 요청은 거부되고 비밀번호도 바뀌지 않는다
        assertResetRejected("raw");
    }

    // 규칙에 걸렸다고 링크를 써 버리면 사용자가 메일을 다시 요청해야 한다. 같은 링크로 다시 시도할 수 있게 남겨 둔다.
    @Test
    @DisplayName("새 비밀번호가 규칙에 맞지 않으면 바꾸지 않고 링크도 쓰지 않은 채로 둔다")
    void invalidNewPasswordKeepsPasswordAndLeavesLinkUnused() {
        // given: 재직 직원과 유효한 토큰
        Employee employee = employee(EmployeeStatus.ACTIVE);
        PasswordResetToken token = token(NOW.plusSeconds(60));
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

    // BCrypt 는 72바이트까지만 받는다(넘기면 encode 가 예외). 첫 로그인 변경·내 비밀번호 변경은 EmployeeServicePasswordTest 가
    // 73자를 보지만 재설정 링크 경로에는 없었다(2026-11-11 사용자 질문). 500 이 아니라 길이 안내로 끝나고 링크는 남아야 한다.
    @Test
    @DisplayName("재설정 링크로 73자 비밀번호를 넣으면 길이 안내로 거부하고 링크는 쓰지 않은 채로 둔다")
    void rejectsTooLongNewPasswordAndLeavesLinkUnused() {
        // given: 재직 직원과 유효한 토큰, 4종류를 섞은 73자 새 비밀번호
        Employee employee = employee(EmployeeStatus.ACTIVE);
        PasswordResetToken token = token(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee));
        String tooLong = "Aa1!" + "x".repeat(69);
        assertThat(tooLong).hasSize(73);

        // when & then: "비밀번호가 너무 깁니다. 72자까지 쓸 수 있습니다."
        assertThatThrownBy(() -> service.confirm("raw", tooLong))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("비밀번호가 너무 깁니다. 72자까지 쓸 수 있습니다.");
                });
        // then: 토큰은 쓰지 않은 채로 남고, 비밀번호·세션도 그대로다
        verify(tokenRepository, never()).markUsed(anyLong(), any());
        verifyNoInteractions(passwordEncoder, sessionTerminator);
        assertThat(employee.getPasswordHash()).isEqualTo("old-hash");
    }

    // 새 직원이 메일로 받은 임시 비밀번호를 재설정 링크에 그대로 다시 넣어 "변경 필요"만 풀던 빈틈(Fable 점검 2026-11-12 L2).
    @Test
    @DisplayName("변경이 요구된 계정은 지금 임시 비밀번호와 같은 값으로 재설정할 수 없고 링크는 남는다")
    void rejectsSameAsTemporaryPasswordWhenChangeRequired() {
        // given: 임시 비밀번호를 받아 변경이 요구된 재직 직원, 유효한 토큰, 새 값이 지금 비밀번호와 같다
        Employee employee = employee(EmployeeStatus.ACTIVE);
        employee.requirePasswordChange();
        PasswordResetToken token = token(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee));
        when(passwordEncoder.matches("tempPassw0rd!", "old-hash")).thenReturn(true);

        // when & then: 내 비밀번호 변경과 같은 문구로 거부된다
        assertThatThrownBy(() -> service.confirm("raw", "tempPassw0rd!"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("현재 비밀번호와 다른 비밀번호를 입력하세요.");
                });
        // then: 링크는 쓰지 않은 채로 남고, 비밀번호와 변경 요구도 그대로다
        verify(tokenRepository, never()).markUsed(anyLong(), any());
        assertThat(employee.getPasswordHash()).isEqualTo("old-hash");
        assertThat(employee.isPasswordChangeRequired()).isTrue();
        verifyNoInteractions(sessionTerminator);
    }

    // 지어낸 토큰이나 이전 발급으로 지워진 토큰은 NullPointerException 이 아니라 "링크가 유효하지 않음"으로 끝나야 한다.
    @Test
    @DisplayName("없는 토큰은 거부한다")
    void rejectsUnknownToken() {
        // given: 해시로 찾은 토큰이 없다
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.empty());

        // when & then: 재설정이 거부된다
        assertResetRejected("unknown");
    }

    // --- 화면을 열 때 링크 확인 ---

    // 재설정 화면은 열자마자 이 확인을 부른다. 쓸 수 있는 링크면 입력 화면을 그대로 보여 줘야 한다(아무것도 바꾸지 않음).
    @Test
    @DisplayName("쓸 수 있는 링크면 확인을 통과하고 아무것도 바꾸지 않는다")
    void usableLinkPassesCheckWithoutChanges() {
        // given: 아직 1분 남은 토큰, 재직 직원
        PasswordResetToken token = token(NOW.plusSeconds(60));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("raw"))).thenReturn(Optional.of(token));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee(EmployeeStatus.ACTIVE)));

        // when: 링크를 확인한다
        service.check("raw");

        // then: 토큰을 쓰지 않고 비밀번호·세션도 건드리지 않는다
        verify(tokenRepository, never()).markUsed(anyLong(), any());
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 2026-10-22 사용자 테스트: 새로 요청해 무효가 된 예전 링크도 입력 화면이 열려, 저장을 눌러서야 만료를 알았다.
    // 만료·사용됨·없는 링크는 화면을 열 때 바로 거부해야 한다.
    @Test
    @DisplayName("만료됐거나 사용됐거나 없는 링크는 확인에서 거부한다")
    void checkRejectsExpiredUsedOrUnknownLink() {
        // given: 1초 전에 만료된 토큰, 이미 사용한 토큰, 없는 토큰(새 요청으로 지워진 예전 링크)
        PasswordResetToken expiredToken = token(NOW.minusSeconds(1));
        PasswordResetToken usedToken = token(NOW.plusSeconds(60));
        ReflectionTestUtils.setField(usedToken, "usedAt", NOW.minusSeconds(10));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("expired"))).thenReturn(Optional.of(expiredToken));
        when(tokenRepository.findByTokenHash(PasswordResetService.sha256Hex("used"))).thenReturn(Optional.of(usedToken));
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
    @DisplayName("퇴사자의 링크는 확인에서 거부한다")
    void checkRejectsResignedEmployeeLink() {
        // given: 유효 기간 안의 토큰이지만 직원이 퇴사했다
        when(tokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(token(NOW.plusSeconds(60))));
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee(EmployeeStatus.RESIGNED)));

        // when & then: PASSWORD_RESET_TOKEN_INVALID
        assertThatThrownBy(() -> service.check("raw"))
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
    }

    // --- 테스트 도구 ---

    // 재설정이 PASSWORD_RESET_TOKEN_INVALID 로 거부되고, 비밀번호 암호화·세션 종료가 전혀 일어나지 않았는지 확인한다
    private void assertResetRejected(String rawToken) {
        assertThatThrownBy(() -> service.confirm(rawToken, "newPassword1!"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PASSWORD_RESET_TOKEN_INVALID));
        verifyNoInteractions(passwordEncoder, sessionTerminator);
    }

    // 재설정 메일 이벤트가 그 직원 이메일로 나갔는지 확인하고, 메일에 실린 원문 토큰을 꺼낸다
    private String sentToken() {
        ArgumentCaptor<AccountMailEvents.PasswordReset> event =
                ArgumentCaptor.forClass(AccountMailEvents.PasswordReset.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().email()).isEqualTo(EMAIL);
        return event.getValue().resetToken();
    }

    // 주어진 재직 상태의 직원(ID 7, 비밀번호 해시 "old-hash")을 만든다
    private Employee employee(EmployeeStatus status) {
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
    private PasswordResetToken token(Instant expiresAt) {
        PasswordResetToken token = new PasswordResetToken(EMPLOYEE_ID, "hash", NOW.minusSeconds(600), expiresAt);
        ReflectionTestUtils.setField(token, "id", 100L);
        return token;
    }
}
