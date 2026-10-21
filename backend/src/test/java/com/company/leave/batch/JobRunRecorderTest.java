package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.realtime.RealtimeHub;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 자동 작업 실행 기록(scheduled_job_runs): 시작·성공·실패·건너뜀 기록, 기록 실패가 작업을 막지 않음, 긴 문구 자르기,
 * 마지막 실행 결과 읽기. JdbcTemplate 은 가짜(mock)로 두고 보낸 값을 확인한다.
 * update 인자: (sql, job, started_at, finished_at, success, message).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("자동 작업 실행 기록")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class JobRunRecorderTest {

    @Mock private JdbcTemplate jdbc;

    private JobRunRecorder recorder;

    @BeforeEach
    void setUp() {
        recorder = new JobRunRecorder(jdbc);
    }

    @Test
    void 실행하면_시작을_남기고_끝나면_성공과_결과_요약을_남긴다() {
        recorder.run("leave-grant", () -> "재직자 20명 부여·재계산");

        List<Object[]> saves = 저장_인자(2);
        assertThat(saves.get(0)[0]).isEqualTo("leave-grant");
        assertThat(saves.get(0)[2]).isNull(); // 아직 끝나지 않음
        assertThat(saves.get(0)[3]).isNull();
        assertThat(saves.get(0)[4]).isEqualTo("실행 중");
        assertThat(saves.get(1)[2]).isInstanceOf(Timestamp.class);
        assertThat(saves.get(1)[3]).isEqualTo(true);
        assertThat(saves.get(1)[4]).isEqualTo("재직자 20명 부여·재계산");
        assertThat(saves.get(1)[1]).isEqualTo(saves.get(0)[1]); // 같은 시작 시각
    }

    @Test
    void 작업이_끝나면_성공이든_실패든_열린_화면에_실시간_신호를_보낸다() {
        RealtimeHub realtime = mock(RealtimeHub.class);
        JobRunRecorder withRealtime = new JobRunRecorder(jdbc, realtime);

        withRealtime.run("leave-grant", () -> "재직자 20명 부여·재계산");
        assertThatThrownBy(() -> withRealtime.run("holiday-sync", () -> {
            throw new IllegalStateException("API 장애");
        }));
        withRealtime.skipped("promotion-auto", "자동 발송이 꺼져 있어 보내지 않음");

        verify(realtime, times(2)).broadcast(null);
    }

    @Test
    void 작업이_실패하면_실패로_남기고_예외는_그대로_던진다() {
        BusinessException failure = new BusinessException(ErrorCode.INTERNAL_ERROR, "연차 부여: 18명 부여, 2명 실패(홍길동, 김철수)");

        assertThatThrownBy(() -> recorder.run("leave-grant", () -> {
            throw failure;
        })).isSameAs(failure);

        List<Object[]> saves = 저장_인자(2);
        assertThat(saves.get(1)[3]).isEqualTo(false);
        assertThat(saves.get(1)[4]).isEqualTo("실패: 연차 부여: 18명 부여, 2명 실패(홍길동, 김철수)");
    }

    // --- 실패 문구: 예상 못 한 오류 원문은 화면·DB 에 남기지 않는다(보안 점검 L23) ---

    @Test
    void 예상하지_못한_예외는_일반_문구로_남기고_원문은_서버_로그에_스택과_함께_남긴다() {
        RuntimeException failure = new org.springframework.dao.DataIntegrityViolationException(
                "could not execute statement [ERROR: duplicate key value violates unique constraint \"leave_balances_pkey\"]");
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(JobRunRecorder.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            assertThatThrownBy(() -> recorder.run("leave-grant", () -> {
                throw failure;
            })).isSameAs(failure);
        } finally {
            logger.detachAppender(logs);
        }

        String saved = (String) 저장_인자(2).get(1)[4];
        assertThat(saved).isEqualTo("실패: " + JobRunRecorder.UNEXPECTED_FAILURE)
                .doesNotContain("leave_balances_pkey").doesNotContain("ERROR");
        assertThat(logs.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.ERROR);
            assertThat(event.getFormattedMessage()).contains("leave-grant");
            assertThat(event.getThrowableProxy().getMessage()).contains("leave_balances_pkey");
        });
    }

    @Test
    void 우리가_쓴_사용자용_문구는_그대로_두고_그_밖의_예외는_모두_일반_문구다() {
        assertThat(JobRunRecorder.failureMessage(new BusinessException(ErrorCode.HOLIDAY_SYNC_FAILED,
                "올해·내년 중 받지 못한 해가 있습니다(2026년만 성공).")))
                .isEqualTo("올해·내년 중 받지 못한 해가 있습니다(2026년만 성공).");
        assertThat(JobRunRecorder.failureMessage(new NullPointerException("Cannot invoke \"com.company.leave.X.y()\"")))
                .isEqualTo(JobRunRecorder.UNEXPECTED_FAILURE);
        assertThat(JobRunRecorder.failureMessage(new IllegalStateException("C:\\app\\backups\\x.dump")))
                .isEqualTo(JobRunRecorder.UNEXPECTED_FAILURE);
    }

    @Test
    void 건너뛰면_성공_여부를_비우고_사유를_남긴다() {
        recorder.skipped("promotion-auto", "자동 발송이 꺼져 있어 보내지 않음");

        Object[] save = 저장_인자(1).get(0);
        assertThat(save[0]).isEqualTo("promotion-auto");
        assertThat(save[2]).isEqualTo(save[1]); // 시작과 끝이 같은 시각
        assertThat(save[3]).isNull();
        assertThat(save[4]).isEqualTo("자동 발송이 꺼져 있어 보내지 않음");
    }

    @Test
    void 기록_저장에_실패해도_작업은_끝까지_실행된다() {
        when(jdbc.update(anyString(), any(), any(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("DB 연결 끊김"));
        AtomicBoolean ran = new AtomicBoolean();

        recorder.run("leave-grant", () -> {
            ran.set(true);
            return "완료";
        });

        assertThat(ran).isTrue();
    }

    @Test
    void 긴_결과_문구는_500자로_자른다() {
        recorder.skipped("holiday-sync", "가".repeat(600));

        assertThat((String) 저장_인자(1).get(0)[4]).hasSize(500);
    }

    @Test
    void 마지막_실행_결과를_작업별로_읽는다() throws Exception {
        ResultSet rs = org.mockito.Mockito.mock(ResultSet.class);
        Instant start = Instant.parse("2026-10-02T00:10:00Z");
        when(rs.getString("job")).thenReturn("holiday-sync");
        when(rs.getTimestamp("started_at")).thenReturn(Timestamp.from(start));
        when(rs.getTimestamp("finished_at")).thenReturn(null);
        when(rs.getObject("success")).thenReturn(null);
        when(rs.getString("message")).thenReturn("실행 중");
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });

        Map<String, JobRunRecorder.Run> runs = recorder.lastRuns();

        assertThat(runs).containsOnlyKeys("holiday-sync");
        JobRunRecorder.Run run = runs.get("holiday-sync");
        assertThat(run.startedAt()).isEqualTo(start);
        assertThat(run.finishedAt()).isNull();
        assertThat(run.success()).isNull();
        assertThat(run.message()).isEqualTo("실행 중");
    }

    // --- 복원과 동시에 돌지 않기(오류 분석 H4), 끝나지 않은 기록 정리(L5) ---

    @Test
    void 복원_중에는_연차_부여와_공휴일_동기화를_시작하지_않고_기록도_쓰지_않는다() {
        com.company.leave.backup.MaintenanceMode maintenance = new com.company.leave.backup.MaintenanceMode();
        JobRunRecorder guarded = new JobRunRecorder(jdbc, null, maintenance);
        maintenance.begin();
        AtomicBoolean ran = new AtomicBoolean();

        for (String job : List.of(JobRunRecorder.LEAVE_GRANT, JobRunRecorder.HOLIDAY_SYNC)) {
            assertThatThrownBy(() -> guarded.run(job, () -> {
                ran.set(true);
                return "완료";
            })).isInstanceOfSatisfying(BusinessException.class, ex ->
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.MAINTENANCE));
        }

        assertThat(ran).isFalse();
        verify(jdbc, org.mockito.Mockito.never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void 연차_데이터를_바꾸지_않는_작업은_복원과_상관없이_실행한다() {
        com.company.leave.backup.MaintenanceMode maintenance = new com.company.leave.backup.MaintenanceMode();
        JobRunRecorder guarded = new JobRunRecorder(jdbc, null, maintenance);
        maintenance.begin();

        guarded.run(JobRunRecorder.PROMOTION_AUTO, () -> "3명 발송");

        assertThat(저장_인자(2).get(1)[4]).isEqualTo("3명 발송");
    }

    @Test
    void 연차_부여가_도는_동안에는_복원이_기다리고_끝나면_진행할_수_있다() throws Exception {
        com.company.leave.backup.MaintenanceMode maintenance = new com.company.leave.backup.MaintenanceMode();
        JobRunRecorder guarded = new JobRunRecorder(jdbc, null, maintenance);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread job = Thread.ofVirtual().start(() -> guarded.run(JobRunRecorder.LEAVE_GRANT, () -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "완료";
        }));
        started.await();
        maintenance.begin(); // 복원 시작

        assertThat(maintenance.awaitJobsIdle(java.time.Duration.ofMillis(300))).isFalse();

        release.countDown();
        job.join();
        assertThat(maintenance.awaitJobsIdle(java.time.Duration.ofSeconds(5))).isTrue();
    }

    @Test
    void 끝나지_않은_실행_기록은_주어진_시각_전에_시작한_것만_중단됨으로_바꾼다() {
        Instant before = Instant.parse("2026-10-21T01:00:00Z");
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(2);

        assertThat(recorder.markInterrupted(before)).isEqualTo(2);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(sql.capture(), args.capture(), args.capture(), args.capture());
        assertThat(sql.getValue()).contains("finished_at is null", "started_at < ?", "success = false");
        assertThat(args.getAllValues().get(1)).isEqualTo(JobRunRecorder.INTERRUPTED);
        assertThat(args.getAllValues().get(2)).isEqualTo(Timestamp.from(before));
    }

    @Test
    void 서버가_뜨면_그_전에_시작해_끝나지_않은_기록을_정리한다() {
        recorder.onStartup();

        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("finished_at is null"), any(), any(), any());
    }

    @Test
    void 중단된_기록_정리에_실패해도_예외를_던지지_않는다() {
        when(jdbc.update(anyString(), any(), any(), any())).thenThrow(new DataAccessResourceFailureException("DB 끊김"));

        assertThat(recorder.markInterrupted(Instant.now())).isZero();
    }

    @Test
    void 실행_기록을_읽지_못하면_빈_결과를_돌려준다() {
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenThrow(new DataAccessResourceFailureException("테이블 없음"));

        assertThat(recorder.lastRuns()).isEmpty();
    }

    /** jdbc.update 에 넘긴 값들(sql 제외)을 호출 순서대로. */
    private List<Object[]> 저장_인자(int times) {
        ArgumentCaptor<Object> job = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> started = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> finished = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> success = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(jdbc, times(times)).update(anyString(), job.capture(), started.capture(), finished.capture(),
                success.capture(), message.capture());
        List<Object[]> result = new java.util.ArrayList<>();
        for (int i = 0; i < times; i++) {
            result.add(new Object[] {job.getAllValues().get(i), started.getAllValues().get(i),
                    finished.getAllValues().get(i), success.getAllValues().get(i), message.getAllValues().get(i)});
        }
        return result;
    }
}
