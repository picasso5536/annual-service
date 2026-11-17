package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.auth.password.PasswordResetTokenRepository;
import com.company.leave.backup.BackupSchedule;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/**
 * 비밀번호 재설정 링크 정리 작업({@code ResetTokenCleanupScheduler}, 2026-11-16 사용자 결정): 매일 04:30(서울) 이미 썼거나
 * 만료된 토큰만 지운다. 무엇을 지우는지는 DELETE 문이 지우는 순간의 시각으로 정한다
 * ({@code PasswordResetTokenRepository.deleteUsedOrExpired}, 규칙 자체는 {@code PasswordResetTokenTest}).
 * 자동 작업은 JobRunRecorder 로 기록하고 자동화 탭에 보여야 한다(CLAUDE.md "Scheduled jobs").
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("비밀번호 재설정 링크 정리 작업")
class ResetTokenCleanupSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Instant NOW = Instant.parse("2026-11-16T19:30:00Z"); // 서울 2026-11-17 04:30

    @Mock
    private PasswordResetTokenRepository tokens;
    @Mock
    private JobRunRecorder recorder;

    private ResetTokenCleanupScheduler scheduler;
    /** 실행 기록에 남은 결과 문구 */
    private final AtomicReference<String> recorded = new AtomicReference<>();

    // 공통 준비: 고정 시계로 만든 작업, 실행 기록은 DB 대신 작업 본문만 돌리고 결과 문구를 받아 둔다
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        scheduler = new ResetTokenCleanupScheduler(tokens, recorder, Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().doAnswer(inv -> {
            recorded.set(((Supplier<String>) inv.getArgument(1)).get());
            return null;
        }).when(recorder).run(anyString(), any());
    }

    // 서버 시계가 UTC 여도 서울 04:30 에 돌아야 다른 자동 작업(00:10·01:00·02:00·09:00)과 겹치지 않는다.
    @Test
    @DisplayName("매일 서울 시각 04시 30분에 돈다")
    void runsDailyAt0430Seoul() throws NoSuchMethodException {
        // given: dailyCleanup 에 붙은 예약 설정
        Scheduled scheduled = ResetTokenCleanupScheduler.class.getMethod("dailyCleanup").getAnnotation(Scheduled.class);
        CronExpression cron = CronExpression.parse(scheduled.cron());

        // when & then: 시간대는 서울, 04:29 → 같은 날 04:30, 04:30 직후 → 다음 날 04:30
        assertThat(scheduled.zone()).isEqualTo("Asia/Seoul");
        assertThat(cron.next(seoul(2026, 11, 17, 4, 29))).isEqualTo(seoul(2026, 11, 17, 4, 30));
        assertThat(cron.next(seoul(2026, 11, 17, 4, 30))).isEqualTo(seoul(2026, 11, 18, 4, 30));
    }

    // 지울지 말지는 DB 가 지우는 순간 판단한다. 작업은 지금 시각을 넘기고, 남기는 문구에는 개수만 적는다(직원 정보 없음).
    @Test
    @DisplayName("지금 시각으로 지우고 지운 개수만 실행 기록에 남긴다")
    void deletesWithCurrentTimeAndRecordsOnlyCount() {
        // given: 썼거나 만료된 토큰이 3건 지워진다
        when(tokens.deleteUsedOrExpired(NOW)).thenReturn(3);

        // when: 예약 시각에 작업 실행
        scheduler.dailyCleanup();

        // then: 지금 시각을 넘겨 지우고, 자동화 탭의 이 작업 줄에 "3건 삭제"만 남는다
        verify(tokens).deleteUsedOrExpired(NOW);
        verify(recorder).run(eq(JobRunRecorder.RESET_TOKEN_CLEANUP), any());
        assertThat(recorded.get()).isEqualTo("사용했거나 만료된 링크 3건 삭제");
        assertThat(recorded.get()).doesNotContain("직원 #").doesNotContain("@");
    }

    // 연차 부여·자동 백업 시각을 04:30 으로 고르면 이 작업과 겹친다고 안내해야 한다(막지는 않음).
    @Test
    @DisplayName("04시 30분은 다른 자동 작업 겹침 안내의 고정 작업에 들어 있다")
    void listedAsFixedJobForOverlapWarnings() {
        // when & then: 겹침 안내가 보는 고정 작업 목록에 04:30 이 이 작업 이름으로 있다
        assertThat(BackupSchedule.FIXED_JOBS).containsEntry(LocalTime.of(4, 30), "비밀번호 재설정 링크 정리(매일 04:30)");
    }

    private static ZonedDateTime seoul(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, SEOUL);
    }
}
