package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 로그인 연속 실패 차단: 접속한 PC(IP) 기준으로 5번 실패하면(2026-10-22 사용자 요청으로 10번에서 줄임) 10분(2026-11-09 사용자 요청으로 15분에서 줄임) 동안 그 IP의 로그인 시도를 막는다.
 * 시도는 비밀번호 비교 전에 실패로 먼저 세고(tryAcquire), 성공하면 그 아이디로 센 횟수만 지운다.
 * 시간이 지나면 풀린다. 계정은 잠그지 않는다.
 * 근거: docs/developer/developer-reference.html 6-5장(로그인 시도 제한). SEC-M1·SEC-L6(동시 요청으로 한도를 넘기던 문제,
 * 막힌 동안 감사 기록은 한 번만), 2026-10-13 점검의 "자기 계정 성공으로 횟수 초기화" 우회 차단(커밋 d4a7e34).
 */
@DisplayName("로그인 연속 실패 차단(IP 기준)")
class LoginAttemptServiceTest {

    // 공통 준비: 시험할 PC(IP)와 그 PC에서 입력하는 기본 아이디
    private static final String IP = "10.0.0.7";
    private static final String ID = "kim@company.com";

    /** 테스트에서 시간을 앞으로 돌리는 시계 */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-10-12T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MovableClock clock = new MovableClock();
    private LoginAttemptService service;

    // 공통 준비: 테스트마다 기록이 빈 새 서비스(움직일 수 있는 시계 사용)
    @BeforeEach
    void setUp() {
        service = new LoginAttemptService(clock);
    }

    // 기록이 없는 IP 를 막힌 것으로 보거나 조회에서 예외가 나면 아무도 로그인하지 못한다.
    @Test
    @DisplayName("처음에는 막혀 있지 않다")
    void notBlockedInitially() {
        // when & then: 아무 시도도 없던 IP 는 막혀 있지 않고 남은 차단 시간도 없다
        assertThat(service.isBlocked(IP)).isFalse();
        assertThat(service.lockRemaining(IP)).isEmpty();
    }

    // 한도 경계(4번은 통과, 5번째에 차단)와 차단 시간 10분을 함께 확인한다.
    @Test
    @DisplayName("네 번 실패까지는 괜찮고 다섯 번째에 10분 막힌다")
    void fourFailuresAreFineAndFifthBlocksFor10Minutes() {
        // given: 같은 IP 에서 4번 틀린다
        failTimes(4, IP);

        // then: 아직 막히지 않는다
        assertThat(service.isBlocked(IP)).isFalse();

        // when: 5번째 시도
        service.tryAcquire(IP, ID);

        // then: 막히고, 남은 시간이 9분 초과 10분 이하다
        assertThat(service.isBlocked(IP)).isTrue();
        assertThat(service.lockRemaining(IP)).hasValueSatisfying(d ->
                assertThat(d).isGreaterThan(Duration.ofMinutes(9)).isLessThanOrEqualTo(Duration.ofMinutes(10)));
    }

    // 계정이 아니라 PC 기준이라, 옆자리 PC 가 막혀도 내 PC 는 로그인할 수 있어야 한다.
    @Test
    @DisplayName("다른 PC의 실패는 서로 영향이 없다")
    void failuresFromDifferentPcsAreIndependent() {
        // given: 다른 IP 가 5번 틀려 막힌다
        failTimes(5, "10.0.0.8");

        // when & then: 이 IP 는 막히지 않는다
        assertThat(service.isBlocked(IP)).isFalse();
    }

    // 본인이 몇 번 틀리다 결국 맞힌 경우, 그 틀린 횟수가 남아 다음 실수 때 바로 막히면 안 된다.
    @Test
    @DisplayName("성공하면 그 아이디로 틀린 횟수를 지운다")
    void successClearsFailuresForThatId() {
        // given: 같은 아이디로 4번 틀린다
        failTimes(4, IP);

        // when: 그 아이디로 로그인에 성공한 뒤 다시 4번 틀린다
        service.loginSucceeded(IP, ID);
        failTimes(4, IP);

        // then: 앞의 4번이 지워져 4번째일 뿐이라 막히지 않는다
        assertThat(service.isBlocked(IP)).isFalse();
    }

    // 예전 우회: 남의 아이디(admin)로 한도 직전까지 틀리고 자기 계정으로 로그인해 횟수를 지우는 것을 되풀이하면 무한히 맞혀 볼 수 있었다.
    @Test
    @DisplayName("다른 아이디로 틀린 횟수는 자기 계정으로 로그인해도 남는다")
    void failuresForOtherIdsRemainAfterOwnLogin() {
        // given: admin 으로 4번 틀린다
        failTimes(4, IP, "admin");

        // when: 자기 계정으로 로그인에 성공한 뒤 다시 admin 으로 시도한다
        service.loginSucceeded(IP, ID); // 남의 비밀번호를 4번 틀린 뒤 자기 계정으로 로그인
        service.tryAcquire(IP, "admin");

        // then: admin 4번이 남아 있어 5번째로 막힌다
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // IP 합계에서 성공한 아이디의 몫만 정확히 빼는지(전부 지우거나 하나도 안 지우지 않는지) 확인한다.
    @Test
    @DisplayName("여러 아이디가 섞여 있으면 성공한 아이디의 몫만 빠진다")
    void mixedIdsRemoveOnlySucceededIdsShare() {
        // given: admin 2번, 자기 아이디 2번 틀린다(합 4)
        failTimes(2, IP, "admin");
        failTimes(2, IP);

        // when: 자기 아이디로 성공한 뒤 admin 으로 2번 더 틀린다
        service.loginSucceeded(IP, ID);
        failTimes(2, IP, "admin"); // 남은 2 + 2 = 4

        // then: 4번이라 아직 안 막히고, 한 번 더 틀리면 5번으로 막힌다
        assertThat(service.isBlocked(IP)).isFalse();
        service.tryAcquire(IP, "admin");
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // 대소문자·공백만 다르게 입력한 같은 아이디를 다른 아이디로 세면, 성공해도 틀린 횟수가 지워지지 않는다.
    @Test
    @DisplayName("아이디는 앞뒤 공백과 대소문자를 무시하고 센다")
    void countsIdIgnoringSurroundingSpacesAndCase() {
        // given: 공백·대문자가 섞인 같은 아이디로 4번 틀린다
        failTimes(4, IP, " Kim@Company.com");

        // when: 소문자 아이디로 성공한 뒤 한 번 더 시도한다
        service.loginSucceeded(IP, "kim@company.com");
        service.tryAcquire(IP, ID);

        // then: 4번이 같은 아이디 몫으로 지워져 막히지 않는다
        assertThat(service.isBlocked(IP)).isFalse();
    }

    // 비교 전에 먼저 세는 방식이라 5번째 시도는 일단 차단 상태가 된다. 그 시도가 맞았다면 되돌려 풀어야 한다.
    @Test
    @DisplayName("다섯 번째 시도가 맞으면 막히지 않는다")
    void correctFifthAttemptIsNotBlocked() {
        // given: 4번 틀린 뒤 5번째 시도를 센다
        failTimes(4, IP);
        service.tryAcquire(IP, ID); // 5번째: 비교 전에 세므로 일단 막힘

        // when: 그 시도가 맞아 성공 처리한다
        service.loginSucceeded(IP, ID); // 맞았으니 되돌림

        // then: 차단이 풀린다
        assertThat(service.isBlocked(IP)).isFalse();
    }

    // 이미 막힌 상태를 자기 계정 성공으로 푸는 것도 우회 경로라 막아야 한다.
    @Test
    @DisplayName("다른 아이디로 막힌 것은 자기 계정 성공으로 풀리지 않는다")
    void blockFromOtherIdsIsNotLiftedByOwnSuccess() {
        // given: admin 으로 5번 틀려 막힌다
        failTimes(5, IP, "admin");

        // when: 다른 아이디로 성공 처리를 부른다
        service.loginSucceeded(IP, ID);

        // then: 여전히 막혀 있다
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // 막힌 동안 요청마다 감사 기록을 남기면 이벤트 로그를 채우고 DB 를 쓰게 만든다(SEC-M1). 처음 한 번만 기록하게 한다.
    @Test
    @DisplayName("막힌 동안의 시도는 세지 않고 처음 한 번만 기록하라고 알린다")
    void attemptsWhileBlockedAreNotCountedAndOnlyFirstIsAudited() {
        // given: 5번 틀려 막힌다
        failTimes(5, IP);

        // when: 막힌 동안 두 번 더 시도한다
        Optional<LoginAttemptService.Block> first = service.tryAcquire(IP, ID);
        Optional<LoginAttemptService.Block> second = service.tryAcquire(IP, "other");

        // then: 첫 번째만 "처음 막힘"(기록 대상)이고 남은 시간이 함께 오며, 두 번째는 기록 대상이 아니다
        assertThat(first).hasValueSatisfying(b -> {
            assertThat(b.firstInLock()).isTrue();
            assertThat(b.remaining()).isGreaterThan(Duration.ofMinutes(9));
        });
        assertThat(second).hasValueSatisfying(b -> assertThat(b.firstInLock()).isFalse());
    }

    // "이미 알렸음" 표시가 다음 차단 기간까지 남으면 두 번째 차단은 이벤트 로그에 전혀 남지 않는다.
    @Test
    @DisplayName("차단이 풀린 뒤 다시 막히면 다시 처음 한 번 알린다")
    void reblockAfterUnblockAuditsFirstAttemptAgain() {
        // given: 막힌 뒤 한 번 알림을 받고, 10분이 지나 풀린다
        failTimes(5, IP);
        service.tryAcquire(IP, ID);
        clock.advance(Duration.ofMinutes(10).plusSeconds(1));

        // when: 다시 5번 틀려 새로 막힌다
        failTimes(5, IP);

        // when & then: 새 차단 기간의 첫 막힌 요청은 다시 기록 대상이다
        assertThat(service.tryAcquire(IP, ID)).hasValueSatisfying(b -> assertThat(b.firstInLock()).isTrue());
    }

    // 예전에는 비교 뒤에 세어 동시에 보낸 요청이 모두 "아직 안 막힘"을 보고 한도를 넘게 들어왔다(SEC-L6).
    @Test
    @DisplayName("한꺼번에 보내도 다섯 번까지만 받는다")
    void concurrentAttemptsAcceptOnlyFive() throws Exception {
        // given: 50개 스레드가 출발 신호를 기다리며 같은 IP·아이디로 시도한다
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    start.await();
                    if (service.tryAcquire(IP, ID).isEmpty()) {
                        accepted.incrementAndGet();
                    }
                    return null;
                });
            }
            // when: 동시에 출발시킨다
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // then: 받아들인 시도는 정확히 5번이다
        assertThat(accepted).hasValue(LoginAttemptService.MAX_ATTEMPTS);
    }

    // 정상 로그인만 하는 사람마다 빈 기록이 쌓이면 메모리가 늘어난다. 틀린 적 없으면 기록을 만들지 않아야 한다.
    @Test
    @DisplayName("틀린 적이 없는 IP의 성공은 아무 일도 하지 않는다")
    void successFromIpWithoutFailuresDoesNothing() {
        // when: 시도 기록이 없는 IP 에서 성공 처리를 부른다
        service.loginSucceeded(IP, ID);

        // then: 막히지 않고 내부 기록도 비어 있다
        assertThat(service.isBlocked(IP)).isFalse();
        assertThat((Map<?, ?>) ReflectionTestUtils.getField(service, "attempts")).isEmpty();
    }

    // 프록시가 넘겨준 IP 에 공백이 섞이면 같은 PC 가 다른 키로 나뉘어 한도를 두 배로 쓸 수 있다.
    @Test
    @DisplayName("IP 앞뒤 공백은 무시한다")
    void ignoresSurroundingSpacesInIp() {
        // given: 앞 공백이 붙은 IP 로 3번, 뒤 공백이 붙은 같은 IP 로 2번 틀린다
        failTimes(3, " 10.0.0.7");
        failTimes(2, "10.0.0.7 ");

        // when & then: 합쳐서 5번으로 세어 막힌다
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // 차단 10분이 지나면 풀려야 하고, 예전 5번이 남아 있으면 풀리자마자 첫 시도에 다시 막힌다.
    @Test
    @DisplayName("시간이 지나면 풀리고 실패 기록도 지워진다")
    void unblocksAndClearsFailuresAfterTimeout() {
        // given: 5번 틀려 막힌 뒤 10분 1초가 지난다
        failTimes(5, IP);
        clock.advance(Duration.ofMinutes(10).plusSeconds(1)); // 차단 시간이 막 지남

        // then: 풀린다
        assertThat(service.isBlocked(IP)).isFalse();

        // when & then: 다음 시도는 1번째로 세어 막히지 않는다
        service.tryAcquire(IP, ID); // 지워졌으므로 다시 1번째
        assertThat(service.isBlocked(IP)).isFalse();
    }

    // 몇 주에 걸친 가끔의 실수가 쌓여 갑자기 막히지 않게, 10분(차단 시간과 같음) 동안 조용하면 실패 횟수를 잊는다.
    @Test
    @DisplayName("마지막 실패 뒤 10분 동안 더 틀리지 않으면 실패 횟수를 잊는다")
    void forgetsFailuresAfter10MinutesWithoutNewFailure() {
        // given: 4번 틀리고 11분이 지난다
        failTimes(4, IP);
        clock.advance(Duration.ofMinutes(11));

        // when: 다시 시도한다
        service.tryAcquire(IP, ID); // 예전 4번은 잊고 1번째

        // then: 1번째라 안 막히고, 3번 더(4번째)도 안 막히며, 5번째에 막힌다
        assertThat(service.isBlocked(IP)).isFalse();
        failTimes(3, IP);
        assertThat(service.isBlocked(IP)).isFalse();
        service.tryAcquire(IP, ID);
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // "잊는 기준"이 첫 실패가 아니라 마지막 실패부터 10분인지 확인한다. 10분보다 짧은 간격으로 천천히 맞혀 보는 것을 막는다.
    @Test
    @DisplayName("짧은 간격으로 계속 틀리면 잊지 않고 센다")
    void keepsCountingFailuresAtShortIntervals() {
        // given & when: 9분 간격으로 5번 틀린다
        for (int i = 0; i < 5; i++) {
            service.tryAcquire(IP, ID);
            clock.advance(Duration.ofMinutes(9));
        }

        // then: 9분 간격이면 매번 이어서 세므로 5번째에 막히고, 그 뒤 9분이 지나도 아직 막혀 있다
        assertThat(service.isBlocked(IP)).isTrue();
    }

    // IP 를 바꿔 가며 보내 기록을 무한히 늘리는 메모리 공격을 막는다. 임계치를 넘으면 잊어도 되는 기록을 지운다.
    @Test
    @DisplayName("기록이 많이 쌓이면 잊어도 되는 기록을 정리한다")
    void prunesForgettableEntriesWhenManyAccumulate() {
        // given: 서로 다른 IP 로 정리 임계치만큼 기록을 쌓고 11분이 지난다(모두 잊어도 되는 기록)
        for (int i = 0; i < LoginAttemptService.CLEANUP_THRESHOLD; i++) {
            service.tryAcquire("10.1." + (i / 250) + "." + (i % 250), ID);
        }
        clock.advance(Duration.ofMinutes(11));

        // when: 새 시도가 들어온다
        service.tryAcquire(IP, ID);

        // then: 오래된 기록은 정리되고 이번 IP 기록 하나만 남는다
        Map<?, ?> attempts = (Map<?, ?>) ReflectionTestUtils.getField(service, "attempts");
        assertThat(attempts).hasSize(1);
    }

    // 접속 IP 를 알 수 없는 요청이 NullPointerException 으로 500 을 내거나 제한을 건너뛰면 안 된다.
    @Test
    @DisplayName("IP가 없어도 예외 없이 센다")
    void countsWithoutExceptionWhenIpMissing() {
        // given: IP 없이 5번 틀린다
        failTimes(5, null);

        // when & then: IP 없음도 하나의 키로 세어 막힌다
        assertThat(service.isBlocked(null)).isTrue();
    }

    // 로그인 실패 안내의 "(2 / 5)"는 이 값이다. 아이디가 달라도 같은 IP 면 합친 횟수여야 차단까지 남은 횟수가 맞다.
    @Test
    @DisplayName("실패 횟수는 같은 IP의 모든 아이디를 합쳐 알려 준다")
    void failureCountSumsAllIdsOfSameIp() {
        // given: 기본 아이디로 1번, admin 으로 1번 틀린다
        failTimes(1, IP);
        failTimes(1, IP, "admin");

        // when & then: 이 IP 는 2번, 시도가 없던 IP 는 0번
        assertThat(service.failures(IP)).isEqualTo(2);
        assertThat(service.failures("10.0.0.9")).isZero();
    }

    // 기본 아이디로 주어진 횟수만큼 시도(틀린 것으로 셈)한다
    private void failTimes(int times, String ip) {
        failTimes(times, ip, ID);
    }

    // 주어진 아이디로 주어진 횟수만큼 시도(틀린 것으로 셈)한다
    private void failTimes(int times, String ip, String loginId) {
        for (int i = 0; i < times; i++) {
            service.tryAcquire(ip, loginId);
        }
    }

}
