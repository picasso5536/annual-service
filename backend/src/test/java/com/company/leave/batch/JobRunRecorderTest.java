package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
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
 *
 * <p>이 기록이 정책 › 자동화 탭의 "마지막 실행 결과"다(docs/policy/policy-overview.md 10장, docs/developer/developer-guide.md 자동 작업 항목).
 * 출처: 실패 문구는 우리가 쓴 안내만 그대로, 나머지는 일반 문구(보안 점검 L23, 76e08ae), 작업이 끝나면 실시간 신호(e46ef3b),
 * 연차 부여·공휴일 동기화는 복원과 동시에 돌지 않음(2026-10-21 오류 분석 H4), 끝나지 않은 "실행 중" 기록을 "중단됨"으로 정리(오류 분석 L5),
 * 자동 실행 결과는 이벤트 로그에도 남김(2026-11-06 사용자 요청, 수동 실행은 요청 기록과 겹치지 않게 빼기).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("자동 작업 실행 기록")
class JobRunRecorderTest {

    @Mock private JdbcTemplate jdbc;

    private JobRunRecorder recorder;

    // 공통 준비: 실시간 신호·점검 모드 없이 기록만 하는 기본 기록기
    @BeforeEach
    void setUp() {
        recorder = new JobRunRecorder(jdbc, null, null);
    }

    // 자동화 탭은 실행 중에도 "실행 중"을 보여 주고, 끝나면 같은 시작 시각의 행을 성공·요약으로 덮어쓴다.
    @Test
    @DisplayName("실행하면 시작을 남기고 끝나면 성공과 결과 요약을 남긴다")
    void recordsStartThenSuccessWithSummary() {
        // when: 연차 부여 작업이 "재직자 20명 부여·재계산"으로 끝남
        recorder.run("leave-grant", () -> "재직자 20명 부여·재계산");

        // then: 첫 저장은 "실행 중"(끝난 시각·성공 여부 없음), 둘째 저장은 끝난 시각·성공·요약, 시작 시각은 같음
        List<Object[]> saves = savedArgs(2);
        assertThat(saves.get(0)[0]).isEqualTo("leave-grant");
        assertThat(saves.get(0)[2]).isNull(); // 아직 끝나지 않음
        assertThat(saves.get(0)[3]).isNull();
        assertThat(saves.get(0)[4]).isEqualTo("실행 중");
        assertThat(saves.get(1)[2]).isInstanceOf(Timestamp.class);
        assertThat(saves.get(1)[3]).isEqualTo(true);
        assertThat(saves.get(1)[4]).isEqualTo("재직자 20명 부여·재계산");
        assertThat(saves.get(1)[1]).isEqualTo(saves.get(0)[1]); // 같은 시작 시각
    }

    // 밤사이 작업이 데이터를 바꾸면 열린 화면이 새로고침 없이 바뀌어야 한다(e46ef3b). 실행하지 않은 건너뜀은 신호를 보내지 않는다.
    @Test
    @DisplayName("작업이 끝나면 성공이든 실패든 열린 화면에 실시간 신호를 보낸다")
    void broadcastsRealtimeSignalAfterSuccessOrFailure() {
        // given: 실시간 신호를 보내는 기록기
        RealtimeHub realtime = mock(RealtimeHub.class);
        JobRunRecorder withRealtime = new JobRunRecorder(jdbc, realtime, null);

        // when: 성공 한 번, 실패 한 번, 건너뜀 한 번
        withRealtime.run("leave-grant", () -> "재직자 20명 부여·재계산");
        assertThatThrownBy(() -> withRealtime.run("holiday-sync", () -> {
            throw new IllegalStateException("API 장애");
        }));
        withRealtime.skipped("promotion-auto", "자동 발송이 꺼져 있어 보내지 않음");

        // then: 신호는 성공·실패 두 번만
        verify(realtime, times(2)).broadcast(null);
    }

    // 실패도 자동화 탭에 남아야 하고, 호출한 쪽(수동 실행 화면)이 실패를 알 수 있게 예외는 그대로 다시 던진다.
    @Test
    @DisplayName("작업이 실패하면 실패로 남기고 예외는 그대로 던진다")
    void recordsFailureAndRethrows() {
        // given: 우리가 쓴 안내 문구의 부분 실패("18명 부여, 2명 실패", 직원은 번호로)
        BusinessException failure = new BusinessException(ErrorCode.INTERNAL_ERROR, "연차 부여: 18명 부여, 2명 실패(직원 #12, 직원 #34)");

        // when & then: 작업이 그 예외로 실패하면 같은 예외가 그대로 나옴
        assertThatThrownBy(() -> recorder.run("leave-grant", () -> {
            throw failure;
        })).isSameAs(failure);

        // then: 실패로 기록되고 문구는 "실패: " + 안내 문구 그대로
        List<Object[]> saves = savedArgs(2);
        assertThat(saves.get(1)[3]).isEqualTo(false);
        assertThat(saves.get(1)[4]).isEqualTo("실패: 연차 부여: 18명 부여, 2명 실패(직원 #12, 직원 #34)");
    }

    // --- 실패 문구: 예상 못 한 오류 원문은 화면·DB 에 남기지 않는다(보안 점검 L23) ---

    // L23: DB 오류 원문(SQL·제약 이름)이 자동화 탭에 그대로 보였다. 화면·DB 에는 일반 문구만, 원문은 서버 로그에 스택과 함께.
    @Test
    @DisplayName("예상하지 못한 예외는 일반 문구로 남기고 원문은 서버 로그에 스택과 함께 남긴다")
    void unexpectedExceptionRecordsGenericMessageAndLogsStack() {
        // given: 제약 이름이 담긴 DB 오류, 이 클래스의 로그를 받아 볼 수 있게 함
        RuntimeException failure = new org.springframework.dao.DataIntegrityViolationException(
                "could not execute statement [ERROR: duplicate key value violates unique constraint \"leave_balances_pkey\"]");
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(JobRunRecorder.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
                new ch.qos.logback.core.read.ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            // when & then: 작업이 그 오류로 실패하면 같은 예외가 그대로 나옴
            assertThatThrownBy(() -> recorder.run("leave-grant", () -> {
                throw failure;
            })).isSameAs(failure);
        } finally {
            logger.detachAppender(logs);
        }

        // then: 기록 문구는 "실패: 예상하지 못한 오류…"이고 제약 이름·ERROR 가 없음, 서버 로그에는 ERROR 로 작업 이름과 원문 예외
        String saved = (String) savedArgs(2).get(1)[4];
        assertThat(saved).isEqualTo("실패: " + JobRunRecorder.UNEXPECTED_FAILURE)
                .doesNotContain("leave_balances_pkey").doesNotContain("ERROR");
        assertThat(logs.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.ERROR);
            assertThat(event.getFormattedMessage()).contains("leave-grant");
            assertThat(event.getThrowableProxy().getMessage()).contains("leave_balances_pkey");
        });
    }

    // L23 기준: BusinessException 은 사용자용 한국어 문구라 그대로, NPE·경로가 든 예외 등 그 밖은 모두 일반 문구.
    @Test
    @DisplayName("우리가 쓴 사용자용 문구는 그대로 두고 그 밖의 예외는 모두 일반 문구다")
    void keepsOwnUserMessagesAndGeneralizesOthers() {
        // when & then: 공휴일 동기화 안내 문구는 그대로, 클래스 이름이 든 NPE와 백업 파일 경로가 든 예외는 일반 문구
        assertThat(JobRunRecorder.failureMessage(new BusinessException(ErrorCode.HOLIDAY_SYNC_FAILED,
                "올해·내년 중 받지 못한 해가 있습니다(2026년만 성공).")))
                .isEqualTo("올해·내년 중 받지 못한 해가 있습니다(2026년만 성공).");
        assertThat(JobRunRecorder.failureMessage(new NullPointerException("Cannot invoke \"com.company.leave.X.y()\"")))
                .isEqualTo(JobRunRecorder.UNEXPECTED_FAILURE);
        assertThat(JobRunRecorder.failureMessage(new IllegalStateException("C:\\app\\backups\\x.dump")))
                .isEqualTo(JobRunRecorder.UNEXPECTED_FAILURE);
    }

    // 꺼져 있어 돌지 않은 작업도 자동화 탭에 사유가 보여야 한다. 성공도 실패도 아니라 성공 여부는 비운다.
    @Test
    @DisplayName("건너뛰면 성공 여부를 비우고 사유를 남긴다")
    void skipLeavesSuccessEmptyAndRecordsReason() {
        // when: 촉진 자동 발송이 꺼져 있어 건너뜀
        recorder.skipped("promotion-auto", "자동 발송이 꺼져 있어 보내지 않음");

        // then: 시작·끝 시각이 같고 성공 여부 없음, 사유 그대로
        Object[] save = savedArgs(1).get(0);
        assertThat(save[0]).isEqualTo("promotion-auto");
        assertThat(save[2]).isEqualTo(save[1]); // 시작과 끝이 같은 시각
        assertThat(save[3]).isNull();
        assertThat(save[4]).isEqualTo("자동 발송이 꺼져 있어 보내지 않음");
    }

    // 기록은 부가 기능이다: 기록 테이블에 쓰지 못해도 연차 부여 같은 작업 자체는 끝까지 돌아야 한다.
    @Test
    @DisplayName("기록 저장에 실패해도 작업은 끝까지 실행된다")
    void jobRunsToEndEvenIfRecordSaveFails() {
        // given: 기록 저장이 항상 DB 오류로 실패
        when(jdbc.update(anyString(), any(), any(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("DB 연결 끊김"));
        AtomicBoolean ran = new AtomicBoolean();

        // when: 작업 실행
        recorder.run("leave-grant", () -> {
            ran.set(true);
            return "완료";
        });

        // then: 작업은 실행됨(예외 없이 끝남)
        assertThat(ran).isTrue();
    }

    // 기록 문구 칸의 길이를 넘지 않게 500자까지만 저장한다.
    @Test
    @DisplayName("긴 결과 문구는 500자로 자른다")
    void truncatesLongResultTo500Chars() {
        // when: 600자 사유로 건너뜀 기록
        recorder.skipped("holiday-sync", "가".repeat(600));

        // then: 500자만 저장
        assertThat((String) savedArgs(1).get(0)[4]).hasSize(500);
    }

    // 자동화 탭이 읽는 작업별 마지막 실행 결과: 끝나지 않은 실행은 끝난 시각·성공 여부가 없음으로 읽혀야 한다.
    @Test
    @DisplayName("마지막 실행 결과를 작업별로 읽는다")
    void readsLatestRunPerJob() throws Exception {
        // given: DB 에 공휴일 동기화가 "실행 중"(끝난 시각·성공 여부 없음)으로 남아 있음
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

        // when: 마지막 실행 결과 읽기
        Map<String, JobRunRecorder.Run> runs = recorder.lastRuns();

        // then: 공휴일 동기화 한 건, 시작 시각·"실행 중" 그대로, 끝난 시각·성공 여부는 null
        assertThat(runs).containsOnlyKeys("holiday-sync");
        JobRunRecorder.Run run = runs.get("holiday-sync");
        assertThat(run.startedAt()).isEqualTo(start);
        assertThat(run.finishedAt()).isNull();
        assertThat(run.success()).isNull();
        assertThat(run.message()).isEqualTo("실행 중");
    }

    // --- 복원과 동시에 돌지 않기(오류 분석 H4), 끝나지 않은 기록 정리(L5) ---

    // 오류 분석 H4: 복원(스키마를 지우고 다시 만듦)과 연차 데이터를 바꾸는 작업이 겹치면 데이터가 어긋난다. 복원 중에는 시작하지 않는다.
    @Test
    @DisplayName("복원 중에는 연차 부여와 공휴일 동기화를 시작하지 않고 기록도 쓰지 않는다")
    void duringRestoreSkipsGrantAndHolidaySyncWithoutRecord() {
        // given: 복원이 시작된 점검 모드
        com.company.leave.backup.MaintenanceMode maintenance = new com.company.leave.backup.MaintenanceMode();
        JobRunRecorder guarded = new JobRunRecorder(jdbc, null, maintenance);
        maintenance.begin();
        AtomicBoolean ran = new AtomicBoolean();

        // when & then: 연차 부여·공휴일 동기화 모두 점검 중(MAINTENANCE) 오류로 시작하지 않음
        for (String job : List.of(JobRunRecorder.LEAVE_GRANT, JobRunRecorder.HOLIDAY_SYNC)) {
            assertThatThrownBy(() -> guarded.run(job, () -> {
                ran.set(true);
                return "완료";
            })).isInstanceOfSatisfying(BusinessException.class, ex ->
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.MAINTENANCE));
        }

        // then: 작업 본문은 돌지 않았고 기록도 쓰지 않음(복원 중 DB 에 쓰면 복원 내용과 부딪힘)
        assertThat(ran).isFalse();
        verify(jdbc, org.mockito.Mockito.never()).update(anyString(), any(), any(), any(), any(), any());
    }

    // 복원과 겹쳐도 되는 작업(촉진 발송 등 연차 데이터를 바꾸지 않는 것)까지 막으면 안 된다.
    @Test
    @DisplayName("연차 데이터를 바꾸지 않는 작업은 복원과 상관없이 실행한다")
    void jobsNotChangingLeaveDataRunDuringRestore() {
        // given: 복원이 시작된 점검 모드
        com.company.leave.backup.MaintenanceMode maintenance = new com.company.leave.backup.MaintenanceMode();
        JobRunRecorder guarded = new JobRunRecorder(jdbc, null, maintenance);
        maintenance.begin();

        // when: 촉진 자동 발송 실행
        guarded.run(JobRunRecorder.PROMOTION_AUTO, () -> "3명 발송");

        // then: 그대로 실행돼 "3명 발송"이 기록됨
        assertThat(savedArgs(2).get(1)[4]).isEqualTo("3명 발송");
    }

    // 오류 분석 H4 반대 방향: 연차 부여가 이미 돌고 있으면 복원은 그 작업이 끝날 때까지 기다린다.
    @Test
    @DisplayName("연차 부여가 도는 동안에는 복원이 기다리고 끝나면 진행할 수 있다")
    void restoreWaitsForRunningGrantThenProceeds() throws Exception {
        // given: 연차 부여가 시작돼 끝나지 않은 채 멈춰 있음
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
        // when: 그동안 복원 시작
        maintenance.begin(); // 복원 시작

        // then: 0.3초 안에는 작업이 끝나지 않아 복원이 기다림
        assertThat(maintenance.awaitJobsIdle(java.time.Duration.ofMillis(300))).isFalse();

        // when: 연차 부여가 끝남
        release.countDown();
        job.join();
        // then: 복원이 이어서 진행할 수 있음
        assertThat(maintenance.awaitJobsIdle(java.time.Duration.ofSeconds(5))).isTrue();
    }

    // 오류 분석 L5: 서버가 작업 도중 꺼지거나 백업 속 "실행 중"으로 복원하면 자동화 탭에 "실행 중"이 계속 남았다.
    @Test
    @DisplayName("끝나지 않은 실행 기록은 주어진 시각 전에 시작한 것만 중단됨으로 바꾼다")
    void marksOnlyUnfinishedRunsStartedBeforeCutoffAsInterrupted() {
        // given: 기준 시각, 끝나지 않은 기록 2건이 바뀐다고 가정
        Instant before = Instant.parse("2026-10-21T01:00:00Z");
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(2);

        // when & then: 정리하면 2건
        assertThat(recorder.markInterrupted(before)).isEqualTo(2);

        // then: 끝나지 않았고 기준 시각 전에 시작한 기록만 실패(중단됨 문구)로 바꾸는 조건
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(sql.capture(), args.capture(), args.capture(), args.capture());
        assertThat(sql.getValue()).contains("finished_at is null", "started_at < ?", "success = false");
        assertThat(args.getAllValues().get(1)).isEqualTo(JobRunRecorder.INTERRUPTED);
        assertThat(args.getAllValues().get(2)).isEqualTo(Timestamp.from(before));
    }

    // 오류 분석 L5: 서버가 뜰 때 그 서버가 뜨기 전에 시작해 끝나지 않은 기록을 정리한다.
    // 기준 시각은 기동 완료 이벤트를 받은 때가 아니라 기록기를 만든 때(서버가 뜬 때)다: 그 뒤 시작한 실행은 건드리지 않는다.
    @Test
    @DisplayName("서버가 뜨면 그 전에 시작해 끝나지 않은 기록을 정리한다")
    void startupCleansUpUnfinishedEarlierRuns() throws InterruptedException {
        // given: 기록기를 만든 때(서버가 뜬 때)를 앞뒤 시각으로 잡고, 기동 완료 이벤트는 조금 뒤에 온다
        Instant beforeCreate = Instant.now();
        JobRunRecorder newServer = new JobRunRecorder(jdbc, null, null);
        Instant afterCreate = Instant.now();
        Thread.sleep(20);

        // when: 서버 기동 완료
        newServer.onStartup();

        // then: 끝나지 않았고(finished_at is null) 서버가 뜬 때보다 먼저 시작한(started_at < ?) 기록만 "중단됨"(실패)으로 바꾼다
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(org.mockito.ArgumentMatchers.argThat((String sql) ->
                        sql.contains("finished_at is null") && sql.contains("started_at < ?")),
                argCaptor.capture(), argCaptor.capture(), argCaptor.capture());
        assertThat(argCaptor.getAllValues().get(1)).isEqualTo(JobRunRecorder.INTERRUPTED);
        // then: 기준 시각은 기록기를 만든 때(기동 완료 이벤트를 받은 때가 아님)
        Instant baseline = ((Timestamp) argCaptor.getAllValues().get(2)).toInstant();
        assertThat(baseline).isBetween(beforeCreate, afterCreate);
    }

    // 정리는 기동·복원 뒤에 덧붙는 일이라 DB 오류가 나도 기동이나 복원을 실패시키면 안 된다.
    @Test
    @DisplayName("중단된 기록 정리에 실패해도 예외를 던지지 않는다")
    void interruptedCleanupFailureDoesNotThrow() {
        // given: 정리 갱신이 DB 오류로 실패
        when(jdbc.update(anyString(), any(), any(), any())).thenThrow(new DataAccessResourceFailureException("DB 끊김"));

        // when & then: 예외 없이 0건
        assertThat(recorder.markInterrupted(Instant.now())).isZero();
    }

    // 기록 테이블을 읽지 못해도(복원 직후 등) 자동화 탭이 500 으로 깨지지 않고 빈 결과를 보여 준다.
    @Test
    @DisplayName("실행 기록을 읽지 못하면 빈 결과를 돌려준다")
    void returnsEmptyWhenRunsCannotBeRead() {
        // given: 조회가 DB 오류로 실패
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenThrow(new DataAccessResourceFailureException("테이블 없음"));

        // when & then: 빈 결과
        assertThat(recorder.lastRuns()).isEmpty();
    }

    /** jdbc.update 에 넘긴 값들(sql 제외)을 호출 순서대로. */
    // --- 이벤트 로그: 자동 실행은 남기고, 관리자 버튼 실행은 요청 기록과 겹치지 않게 뺀다(2026-11-06) ---

    // 밤사이 예약 작업이 돌았는지 이벤트 로그에서 볼 수 없었다. 성공·실패·건너뜀 모두 SYSTEM 이 남긴 한 줄이 된다.
    @Test
    @DisplayName("자동 실행의 성공·실패·건너뜀은 이벤트 로그에 SYSTEM 이 남긴 예약 작업 실행으로 남는다")
    void automaticRunsAreRecordedInEventLog() {
        // given: 이벤트 로그에 쓰는 기록기
        AuditService audit = mock(AuditService.class);
        JobRunRecorder audited = new JobRunRecorder(jdbc, null, null, audit);

        // when: 연차 부여 성공, 공휴일 동기화 실패, 촉진 자동 발송 건너뜀
        audited.run(JobRunRecorder.LEAVE_GRANT, () -> "재직자 20명 부여·재계산");
        assertThatThrownBy(() -> audited.run(JobRunRecorder.HOLIDAY_SYNC, () -> {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "공휴일 API 응답이 없습니다.");
        }));
        audited.skipped(JobRunRecorder.PROMOTION_AUTO, "자동 발송이 꺼져 있어 보내지 않음");

        // then: 작업 이름과 결과 문구가 상세에 들어가고, 실패만 실패로 남음(건너뜀은 실패가 아님)
        verify(audit).record(null, "SYSTEM", "job_run", "jobs", "leave-grant",
                "연차 부여·소멸 · 성공: 재직자 20명 부여·재계산", true);
        verify(audit).record(null, "SYSTEM", "job_run", "jobs", "holiday-sync",
                "공휴일 동기화 · 실패: 공휴일 API 응답이 없습니다.", false);
        verify(audit).record(null, "SYSTEM", "job_run", "jobs", "promotion-auto",
                "연차 촉진 자동 발송 · 건너뜀: 자동 발송이 꺼져 있어 보내지 않음", true);
    }

    // 관리자가 "지금 실행"을 누르면 그 요청이 이미 이벤트 로그에 남는다. 같은 일이 두 줄로 보이지 않게 한다.
    @Test
    @DisplayName("관리자 버튼으로 돌린 실행은 자동화 탭에만 남고 이벤트 로그에는 따로 남기지 않는다")
    void manualRunIsNotRecordedTwiceInEventLog() {
        // given: 이벤트 로그에 쓰는 기록기
        AuditService audit = mock(AuditService.class);
        JobRunRecorder audited = new JobRunRecorder(jdbc, null, null, audit);

        // when: 연차 부여를 수동으로 실행
        audited.runManual(JobRunRecorder.LEAVE_GRANT, () -> "관리자 수동 실행: 재직자 20명 부여·재계산");

        // then: 자동화 탭 기록(시작·끝 두 번)은 그대로, 이벤트 로그에는 쓰지 않음
        assertThat(savedArgs(2).get(1)[4]).isEqualTo("관리자 수동 실행: 재직자 20명 부여·재계산");
        verifyNoInteractions(audit);
    }

    private List<Object[]> savedArgs(int times) {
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
