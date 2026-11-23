package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditLogPartitions;
import com.company.leave.backup.BackupSchedule;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/**
 * 이벤트 로그 연도 칸 준비 작업({@code AuditPartitionScheduler}, V39 연도별 파티셔닝): 매일 00:20(서울)과 서버 시작 때
 * 올해·내년 칸이 없으면 만든다. DEFAULT 칸이 없어 칸이 빠지면 그해 기록이 저장되지 않는다.
 * 자동 작업은 JobRunRecorder 로 기록하고 자동화 탭에 보여야 한다(CLAUDE.md "Scheduled jobs").
 * 근거: docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("이벤트 로그 연도 칸 준비 작업")
class AuditPartitionSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Mock
    private AuditLogPartitions partitions;
    @Mock
    private JobRunRecorder recorder;

    private AuditPartitionScheduler scheduler;
    /** 실행 기록에 남은 결과 문구 */
    private final AtomicReference<String> recorded = new AtomicReference<>();

    // 공통 준비: 실행 기록은 DB 대신 작업 본문만 돌리고 결과 문구를 받아 둔다
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        scheduler = new AuditPartitionScheduler(partitions, recorder);
        lenient().doAnswer(inv -> {
            recorded.set(((Supplier<String>) inv.getArgument(1)).get());
            return null;
        }).when(recorder).run(anyString(), any());
    }

    // 1월 1일 0시에는 그해 칸이 1년 전에 "내년 칸"으로 이미 있으므로 00:20 이어도 된다. 서버 시계가 UTC 여도 서울 기준이어야 한다.
    @Test
    @DisplayName("매일 서울 시각 00시 20분에 돈다")
    void runsDailyAt0020Seoul() throws NoSuchMethodException {
        // given: dailyPrepare 에 붙은 예약 설정
        Scheduled scheduled = AuditPartitionScheduler.class.getMethod("dailyPrepare").getAnnotation(Scheduled.class);
        CronExpression cron = CronExpression.parse(scheduled.cron());

        // when & then: 시간대는 서울, 12월 31일 23:59 → 1월 1일 00:20, 00:20 직후 → 다음 날 00:20
        assertThat(scheduled.zone()).isEqualTo("Asia/Seoul");
        assertThat(cron.next(seoul(2026, 12, 31, 23, 59))).isEqualTo(seoul(2027, 1, 1, 0, 20));
        assertThat(cron.next(seoul(2027, 1, 1, 0, 20))).isEqualTo(seoul(2027, 1, 2, 0, 20));
    }

    // 매일 작업은 결과를 자동화 탭(이 작업 줄)에 남긴다. 문구에는 연도만 들어간다.
    @Test
    @DisplayName("매일 작업은 칸 준비 결과를 실행 기록에 남긴다")
    void dailyRecordsResult() {
        // given: 2027년 칸을 새로 만들고 2026년 칸은 있었다
        when(partitions.ensure()).thenReturn(new AuditLogPartitions.Result(List.of(2027), List.of(2026)));

        // when: 예약 시각에 작업 실행
        scheduler.dailyPrepare();

        // then: 이 작업 이름으로 "2027년 칸 만듦, 2026년 칸 있음"
        verify(recorder).run(eq(JobRunRecorder.AUDIT_PARTITION), any());
        assertThat(recorded.get()).isEqualTo("2027년 칸 만듦, 2026년 칸 있음");
    }

    // 시작할 때마다 기록하면 이벤트 로그에 "예약 작업 실행"이 재시작 횟수만큼 쌓인다. 할 일이 있을 때만 남긴다.
    @Test
    @DisplayName("서버 시작 때 빠진 칸이 없으면 아무것도 만들거나 남기지 않는다")
    void startupDoesNothingWhenNoneMissing() {
        // given: 올해·내년 칸이 모두 있음
        when(partitions.missingYears()).thenReturn(List.of());

        // when: 서버 시작
        scheduler.run(null);

        // then: 칸 만들기·실행 기록 없음
        verify(partitions, never()).ensure();
        verify(recorder, never()).run(anyString(), any());
    }

    // 서버가 연말에 오래 꺼져 있었으면 시작 때 새해 칸이 없다. 그때는 바로 만들고 자동화 탭에 남긴다.
    @Test
    @DisplayName("서버 시작 때 빠진 칸이 있으면 만들고 실행 기록에 남긴다")
    void startupCreatesMissingAndRecords() {
        // given: 내년(2027) 칸이 없음
        when(partitions.missingYears()).thenReturn(List.of(2027));
        when(partitions.ensure()).thenReturn(new AuditLogPartitions.Result(List.of(2027), List.of(2026)));

        // when: 서버 시작
        scheduler.run(null);

        // then: "서버 시작 시: 2027년 칸 만듦, 2026년 칸 있음"
        verify(recorder).run(eq(JobRunRecorder.AUDIT_PARTITION), any());
        assertThat(recorded.get()).isEqualTo("서버 시작 시: 2027년 칸 만듦, 2026년 칸 있음");
    }

    // 칸 준비가 실패했다고 서버가 뜨지 않으면 화면 전체를 못 쓴다. 매일 00:20 에 다시 시도한다.
    @Test
    @DisplayName("서버 시작 때 칸 확인이 실패해도 서버는 계속 뜬다")
    void startupFailureDoesNotStopBoot() {
        // given: 칸 목록을 읽다가 DB 오류
        when(partitions.missingYears()).thenThrow(new DataAccessResourceFailureException("연결 끊김"));

        // when & then: 예외 없이 끝난다
        assertThatCode(() -> scheduler.run(null)).doesNotThrowAnyException();
    }

    // 다른 시작 작업(기본 데이터·공휴일 동기화)이 이벤트 로그를 남길 수 있으므로 칸 준비가 가장 먼저다.
    // 연차 부여·자동 백업 시각을 00:20 으로 고르면 겹친다고 안내해야 한다(막지는 않음).
    @Test
    @DisplayName("시작 작업 중 가장 먼저 돌고 00시 20분은 겹침 안내의 고정 작업에 들어 있다")
    void runsFirstAtStartupAndListedAsFixedJob() {
        // when & then: @Order(1), 고정 작업 목록에 00:20 이 이 작업 이름으로, 복원 중 건너뜀·데이터 작업 목록에도 있음
        assertThat(AuditPartitionScheduler.class.getAnnotation(Order.class).value()).isEqualTo(1);
        assertThat(BackupSchedule.FIXED_JOBS).containsEntry(LocalTime.of(0, 20), "이벤트 로그 연도 칸 준비(매일 00:20)");
        assertThat(JobRunRecorder.DATA_JOBS).contains(JobRunRecorder.AUDIT_PARTITION);
        assertThat(JobRunRecorder.JOB_NAMES).containsEntry(JobRunRecorder.AUDIT_PARTITION, "이벤트 로그 연도 칸 준비");
    }

    private static ZonedDateTime seoul(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, SEOUL);
    }
}
