package com.company.leave.batch;

import com.company.leave.auth.password.PasswordResetTokenRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 재설정 링크 정리(2026-11-16 사용자 결정). 비밀번호 찾기 메일의 링크(토큰, DB 에는 SHA-256 값만)는 30분 동안만
 * 쓸 수 있는데 지우는 곳이 없어 계속 쌓였다. 매일 04:30(서울)에 이미 썼거나 만료된 토큰만 지운다
 * ({@link PasswordResetTokenRepository#deleteUsedOrExpired}). 아직 쓸 수 있는 토큰은 지우지 않는다.
 * <ul>
 *   <li>04:30: 공휴일 동기화(00:10)·연차 부여 기본 시각(01:00)·자동 백업 기본 시각(02:00)·촉진 발송(09:00)과 겹치지 않고,
 *       비밀번호 찾기를 거의 쓰지 않는 새벽이다. 연차 부여·자동 백업 시각을 04:30 으로 고르면 겹친다고 안내한다
 *       ({@code BackupSchedule.FIXED_JOBS})</li>
 *   <li>복원 중에는 @Scheduled 라 {@code MaintenanceSchedulingAspect} 가 건너뛰고, 끝난 뒤 자동화 탭에 "건너뜀"으로 남긴다.
 *       연차 데이터를 바꾸지 않고 DELETE 한 번(수 밀리초)이라 복원이 기다리는 데이터 작업({@code JobRunRecorder.DATA_JOBS})에는
 *       넣지 않았다</li>
 *   <li>실행 기록 문구에는 지운 개수만 남긴다(직원 번호·이메일 없음)</li>
 * </ul>
 */
@Component
public class ResetTokenCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(ResetTokenCleanupScheduler.class);

    static final String CLEANUP_CRON = "0 30 4 * * *";

    private final PasswordResetTokenRepository tokens;
    private final JobRunRecorder recorder;
    private final Clock clock;

    @Autowired
    public ResetTokenCleanupScheduler(PasswordResetTokenRepository tokens, JobRunRecorder recorder) {
        this(tokens, recorder, Clock.systemUTC());
    }

    ResetTokenCleanupScheduler(PasswordResetTokenRepository tokens, JobRunRecorder recorder, Clock clock) {
        this.tokens = tokens;
        this.recorder = recorder;
        this.clock = clock;
    }

    /** 매일 04:30 - 이미 썼거나 만료된 비밀번호 재설정 토큰 삭제. */
    @Scheduled(cron = CLEANUP_CRON, zone = "Asia/Seoul")
    public void dailyCleanup() {
        recorder.run(JobRunRecorder.RESET_TOKEN_CLEANUP, () -> {
            int deleted = tokens.deleteUsedOrExpired(Instant.now(clock));
            log.info("[스케줄러] 비밀번호 재설정 링크 정리: {}건 삭제", deleted);
            return "사용했거나 만료된 링크 " + deleted + "건 삭제";
        });
    }
}
