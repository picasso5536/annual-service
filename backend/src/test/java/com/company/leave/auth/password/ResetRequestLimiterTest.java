package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 비밀번호 찾기(재설정 메일 요청) 횟수 제한(ResetRequestLimiter)을 지키는 테스트.
 * 이메일당 30분에 1번(링크 유효 시간과 같다), 접속 IP 당 1시간에 20번까지만 허용한다. 한 사람이 직원 메일함에 재설정
 * 메일을 퍼붓거나 여러 직원 이메일을 돌아가며 넣는 것을 막는다. 허용된 요청만 횟수에 들어간다.
 * 근거: docs/developer/developer-reference.html 6-4(비밀번호 재설정, 요청 제한 줄), 커밋 08997bc(IP 제한 추가), 2026-10-22 1차 기능 테스트 B3
 * (예전 1시간 3번이라 "계속 보내진다"고 보였다).
 */
@DisplayName("비밀번호 재설정 요청 횟수 제한")
class ResetRequestLimiterTest {

    private static final String EMAIL = "user@company.com";

    // 공통 준비: 시간을 마음대로 앞으로 돌릴 수 있는 시계와 그 시계를 쓰는 제한기
    private final AdjustableClock clock = new AdjustableClock(Instant.parse("2027-01-04T00:00:00Z"));
    private final ResetRequestLimiter limiter = new ResetRequestLimiter(clock);

    // 한도 경계(첫 번째 허용, 두 번째 거부)가 하나 밀리지 않았는지 본다.
    @Test
    @DisplayName("같은 이메일은 30분에 1번만 허용하고 두 번째는 거부한다")
    void allowsSameEmailOncePer30Minutes() {
        // when & then: 첫 번째는 허용된다
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();

        // when & then: 바로 다시 보내면 거부된다
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();
    }

    // 창은 "첫 요청부터 30분"(링크가 만료되는 때)이다. 29분에는 아직 막히고 정확히 30분이 되면 풀리는 경계를 확인한다.
    @Test
    @DisplayName("첫 요청에서 30분이 지나면 다시 허용한다")
    void allowsAgainAfter30MinutesFromFirst() {
        // given: 같은 이메일로 한 번 보낸다
        limiter.tryAcquire(EMAIL);

        // when & then: 29분 뒤에는 아직 거부된다
        clock.advance(Duration.ofMinutes(29));
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();

        // when & then: 1분 더 지나 30분이 되면 다시 허용된다
        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();
    }

    // 대소문자나 공백만 바꿔 같은 사람에게 계속 메일을 보내는 우회를 막는다.
    @Test
    @DisplayName("대소문자와 앞뒤 공백이 달라도 같은 이메일로 센다")
    void countsEmailIgnoringCaseAndSurroundingSpaces() {
        // given: 대소문자·공백만 다른 같은 주소로 한 번 요청한다
        limiter.tryAcquire(" User@Company.COM ");

        // when & then: 원래 모양으로 요청해도 이미 1번으로 세어 거부된다
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();
    }

    // 이메일만 바꿔 가며 여러 직원에게 재설정 메일을 퍼붓는 것을 IP 한도가 막는다.
    @Test
    @DisplayName("같은 IP 에서는 이메일을 바꿔도 한 시간에 20번까지만 허용한다")
    void allowsUpTo20PerHourPerIpAcrossEmails() {
        // given: 한 IP 에서 서로 다른 이메일로 IP 한도(20번)를 채운다
        for (int i = 0; i < ResetRequestLimiter.MAX_REQUESTS_PER_IP; i++) {
            assertThat(limiter.tryAcquire("user" + i + "@company.com", "10.0.0.9")).isTrue();
        }

        // when & then: 같은 IP 는 새 이메일이어도 거부되고, 다른 IP 는 따로 세어 허용된다
        assertThat(limiter.tryAcquire("another@company.com", "10.0.0.9")).isFalse();
        assertThat(limiter.tryAcquire("another@company.com", "10.0.0.10")).as("다른 IP 는 따로").isTrue();
        // when & then: 1시간이 지나면 그 IP 도 다시 허용된다
        clock.advance(Duration.ofHours(1).plusSeconds(1));
        assertThat(limiter.tryAcquire("late@company.com", "10.0.0.9")).isTrue();
    }

    // 거부된 요청까지 IP 횟수에 넣으면, 한 이메일만 반복해 눌러도 같은 사무실 IP 전체가 막힌다.
    @Test
    @DisplayName("이메일 한도에 걸린 요청은 IP 횟수에도 세지 않는다")
    void emailLimitedRequestIsNotCountedForIp() {
        // given: 한 이메일로 1번 허용받은 뒤, 같은 이메일로 5번 더 보내 모두 거부된다
        limiter.tryAcquire(EMAIL, "10.0.0.9");
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAcquire(EMAIL, "10.0.0.9")).isFalse();
        }

        // when & then: 그 IP 는 허용된 1번만 쓴 것이라 다른 이메일로 남은 19번이 모두 허용된다
        for (int i = 0; i < ResetRequestLimiter.MAX_REQUESTS_PER_IP - 1; i++) {
            assertThat(limiter.tryAcquire("u" + i + "@company.com", "10.0.0.9")).isTrue();
        }
    }

    // 한 사람이 한도에 걸려도 다른 직원의 비밀번호 찾기는 영향을 받지 않아야 한다.
    @Test
    @DisplayName("다른 이메일은 따로 센다")
    void countsDifferentEmailsSeparately() {
        // given: 한 이메일로 한도를 채운다
        limiter.tryAcquire(EMAIL);

        // when & then: 다른 이메일은 허용된다
        assertThat(limiter.tryAcquire("other@company.com")).isTrue();
    }

    /** 테스트에서 시간을 앞으로 돌릴 수 있는 시계. */
    static final class AdjustableClock extends Clock {

        private Instant now;

        AdjustableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
