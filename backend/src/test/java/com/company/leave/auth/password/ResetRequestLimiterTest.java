package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 비밀번호 찾기(재설정 메일 요청) 횟수 제한(ResetRequestLimiter)을 지키는 테스트.
 * 이메일당 1시간에 3번, 접속 IP 당 1시간에 20번까지만 허용한다. 한 사람이 직원 메일함에 재설정 메일을 퍼붓거나
 * 여러 직원 이메일을 돌아가며 넣는 것을 막는다. 허용된 요청만 횟수에 들어간다.
 * 근거: docs/security/SECURITY.md(재설정 링크 항목), 커밋 08997bc(IP 제한 추가).
 */
@DisplayName("비밀번호 재설정 요청 횟수 제한")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ResetRequestLimiterTest {

    private static final String EMAIL = "user@company.com";

    // 공통 준비: 시간을 마음대로 앞으로 돌릴 수 있는 시계와 그 시계를 쓰는 제한기
    private final 조정_가능한_시계 clock = new 조정_가능한_시계(Instant.parse("2027-01-04T00:00:00Z"));
    private final ResetRequestLimiter limiter = new ResetRequestLimiter(clock);

    // 한도 경계(3번째 허용, 4번째 거부)가 하나 밀리지 않았는지 본다.
    @Test
    void 같은_이메일은_한_시간에_3번까지_허용하고_4번째는_거부한다() {
        // when & then: 같은 이메일로 세 번은 허용된다
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();

        // when & then: 네 번째는 거부된다
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();
    }

    // 창은 "첫 요청부터 1시간"이다. 59분에는 아직 막히고 정확히 60분이 되면 풀리는 경계를 확인한다.
    @Test
    void 첫_요청에서_한_시간이_지나면_다시_허용한다() {
        // given: 같은 이메일로 한도(3번)를 채운다
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire(EMAIL);
        }

        // when & then: 59분 뒤에는 아직 거부된다
        clock.advance(Duration.ofMinutes(59));
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();

        // when & then: 1분 더 지나 1시간이 되면 다시 허용된다
        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire(EMAIL)).isTrue();
    }

    // 대소문자나 공백만 바꿔 같은 사람에게 계속 메일을 보내는 우회를 막는다.
    @Test
    void 대소문자와_앞뒤_공백이_달라도_같은_이메일로_센다() {
        // given: 같은 주소를 대소문자·공백만 달리해 세 번 요청한다
        limiter.tryAcquire("User@Company.com");
        limiter.tryAcquire(" user@company.com ");
        limiter.tryAcquire("USER@COMPANY.COM");

        // when & then: 원래 모양으로 요청해도 이미 3번으로 세어 거부된다
        assertThat(limiter.tryAcquire(EMAIL)).isFalse();
    }

    // 이메일만 바꿔 가며 여러 직원에게 재설정 메일을 퍼붓는 것을 IP 한도가 막는다.
    @Test
    void 같은_IP_에서는_이메일을_바꿔도_한_시간에_20번까지만_허용한다() {
        // given: 한 IP 에서 서로 다른 이메일로 IP 한도(20번)를 채운다
        for (int i = 0; i < ResetRequestLimiter.MAX_REQUESTS_PER_IP; i++) {
            assertThat(limiter.tryAcquire("user" + i + "@company.com", "10.0.0.9")).isTrue();
        }

        // when & then: 같은 IP 는 새 이메일이어도 거부되고, 다른 IP 는 따로 세어 허용된다
        assertThat(limiter.tryAcquire("another@company.com", "10.0.0.9")).isFalse();
        assertThat(limiter.tryAcquire("another@company.com", "10.0.0.10")).as("다른 IP 는 따로").isTrue();
        // when & then: 1시간이 지나면 그 IP 도 다시 허용된다
        clock.advance(java.time.Duration.ofHours(1).plusSeconds(1));
        assertThat(limiter.tryAcquire("late@company.com", "10.0.0.9")).isTrue();
    }

    // 거부된 요청까지 IP 횟수에 넣으면, 한 이메일만 반복해 눌러도 같은 사무실 IP 전체가 막힌다.
    @Test
    void 이메일_한도에_걸린_요청은_IP_횟수에도_세지_않는다() {
        // given: 한 이메일로 3번 허용받은 뒤, 같은 이메일로 5번 더 보내 모두 거부된다
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire(EMAIL, "10.0.0.9");
        }
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.tryAcquire(EMAIL, "10.0.0.9")).isFalse();
        }

        // when & then: 그 IP 는 허용된 3번만 쓴 것이라 다른 이메일로 남은 17번이 모두 허용된다
        for (int i = 0; i < ResetRequestLimiter.MAX_REQUESTS_PER_IP - 3; i++) {
            assertThat(limiter.tryAcquire("u" + i + "@company.com", "10.0.0.9")).isTrue();
        }
    }

    // 한 사람이 한도에 걸려도 다른 직원의 비밀번호 찾기는 영향을 받지 않아야 한다.
    @Test
    void 다른_이메일은_따로_센다() {
        // given: 한 이메일로 한도를 채운다
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire(EMAIL);
        }

        // when & then: 다른 이메일은 허용된다
        assertThat(limiter.tryAcquire("other@company.com")).isTrue();
    }

    /** 테스트에서 시간을 앞으로 돌릴 수 있는 시계. */
    static final class 조정_가능한_시계 extends Clock {

        private Instant now;

        조정_가능한_시계(Instant now) {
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
