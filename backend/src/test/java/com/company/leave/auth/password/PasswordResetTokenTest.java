package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.auth.password.domain.PasswordResetToken;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 비밀번호 재설정 토큰을 매일 정리할 때 무엇을 지우는지({@link PasswordResetToken#isDisposable}, 2026-11-16 사용자 결정):
 * 이미 쓴 토큰과 만료 시각이 지난 토큰만 지우고, 아직 쓸 수 있는 토큰은 남긴다. 실제 삭제는 같은 조건의 DELETE 문
 * ({@code PasswordResetTokenRepository.deleteUsedOrExpired})이 하며, 실제 DB 확인은 {@code PasswordResetRequestIntegrationTest}.
 * 토큰은 발급 뒤 30분 동안 쓸 수 있다.
 */
@DisplayName("비밀번호 재설정 토큰 정리 기준")
class PasswordResetTokenTest {

    private static final Instant NOW = Instant.parse("2026-11-16T19:30:00Z");

    // 쓴 링크는 다시 쓸 수 없다. 만료 전이라도 남겨 둘 이유가 없다.
    @Test
    @DisplayName("이미 쓴 토큰은 만료 전이어도 지운다")
    void usedTokenIsDisposableEvenBeforeExpiry() {
        // given: 10분 전에 발급해 5분 전에 쓴 토큰(만료까지 20분 남음)
        PasswordResetToken token = token(NOW.minusSeconds(600), NOW.plusSeconds(1200));
        ReflectionTestUtils.setField(token, "usedAt", NOW.minusSeconds(300));

        // when & then: 지울 대상이다
        assertThat(token.isDisposable(NOW)).isTrue();
    }

    // 메일을 받고 쓰지 않은 링크가 계속 쌓이던 것이 이번 정리의 이유다.
    @Test
    @DisplayName("쓰지 않았어도 만료된 토큰은 지운다")
    void expiredUnusedTokenIsDisposable() {
        // given: 하루 전에 발급해 30분 뒤 만료된, 쓰지 않은 토큰
        PasswordResetToken token = token(NOW.minusSeconds(86_400), NOW.minusSeconds(86_400 - 1800));

        // when & then: 지울 대상이다
        assertThat(token.isDisposable(NOW)).isTrue();
    }

    // 정리 작업 시각에 막 비밀번호 찾기를 한 사람의 링크가 지워지면 메일의 링크가 바로 쓸모없어진다.
    @Test
    @DisplayName("아직 쓸 수 있는 토큰은 지우지 않는다")
    void validUnusedTokenIsKept() {
        // given: 1분 전에 발급한, 쓰지 않은 토큰(만료까지 29분)
        PasswordResetToken token = token(NOW.minusSeconds(60), NOW.plusSeconds(1740));

        // when & then: 지우지 않고, 여전히 쓸 수 있다
        assertThat(token.isDisposable(NOW)).isFalse();
        assertThat(token.isUsable(NOW)).isTrue();
    }

    // 만료 시각과 같은 순간은 이미 쓸 수 없지만 "지난" 것은 아니다. 다음 날 지우면 되므로 경계에서 지우지 않는다(DELETE 문의 "<" 와 같음).
    @Test
    @DisplayName("만료 시각과 같은 순간에는 아직 지우지 않는다")
    void tokenExpiringExactlyNowIsNotYetDisposable() {
        // given: 정확히 지금 만료되는, 쓰지 않은 토큰
        PasswordResetToken token = token(NOW.minusSeconds(1800), NOW);

        // when & then: 쓸 수는 없지만 이번 정리에서는 남긴다
        assertThat(token.isUsable(NOW)).isFalse();
        assertThat(token.isDisposable(NOW)).isFalse();
    }

    // 준비: 직원 1번에게 발급한 토큰
    private static PasswordResetToken token(Instant createdAt, Instant expiresAt) {
        return new PasswordResetToken(1L, "a".repeat(64), createdAt, expiresAt);
    }
}
