package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.backup.BackupDtos.SettingsRequest;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;

/** 자동 백업 스케줄: 설정을 바꾸면 예약이 바로 바뀌고, 꺼지면 예약을 지우고, 실패하면 알린다. */
@DisplayName("자동 백업 스케줄")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AutoBackupSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Clock CLOCK =
            Clock.fixed(LocalDateTime.of(2026, 10, 8, 12, 0).atZone(SEOUL).toInstant(), SEOUL);

    private final BackupSettings stored = BackupSettings.defaults();
    private BackupSettingsRepository repository;
    private TaskScheduler taskScheduler;
    private ScheduledFuture<?> future;
    private BackupService backupService;
    private JobRunRecorder recorder;
    private BackupMessenger messenger;
    private final MaintenanceMode maintenance = new MaintenanceMode();
    private BackupSettingsService settingsService;
    /** 겹침 안내에 쓰는 정책(연차 부여·소멸 시각) */
    private LeavePolicy policy;
    private AutoBackupScheduler scheduler;

    @BeforeEach
    void setUp() {
        repository = mock(BackupSettingsRepository.class);
        when(repository.findById(BackupSettings.SINGLETON_ID)).thenReturn(Optional.of(stored));
        taskScheduler = mock(TaskScheduler.class);
        future = mock(ScheduledFuture.class);
        doAnswer(i -> future).when(taskScheduler).schedule(any(Runnable.class), any(CronTrigger.class));
        backupService = mock(BackupService.class);
        recorder = mock(JobRunRecorder.class);
        messenger = mock(BackupMessenger.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        policy = LeavePolicy.createDefault();
        PolicyService policies = mock(PolicyService.class);
        when(policies.getActivePolicy()).thenAnswer(i -> policy);
        settingsService = new BackupSettingsService(repository, events, policies, CLOCK);
        // 저장이 커밋되면 스케줄러가 다시 등록한다(이벤트 리스너를 직접 연결)
        doAnswer(i -> {
            scheduler.onSettingsChanged((BackupSettingsService.Changed) i.getArgument(0));
            return null;
        }).when(events).publishEvent(any(Object.class));
        scheduler = new AutoBackupScheduler(taskScheduler, settingsService, backupService, recorder, messenger,
                maintenance);
    }

    private static LocalDateTime nextRun(CronTrigger trigger) {
        Instant now = CLOCK.instant();
        SimpleTriggerContext ctx = new SimpleTriggerContext(Clock.fixed(now, SEOUL));
        return LocalDateTime.ofInstant(trigger.nextExecution(ctx), SEOUL);
    }

    private static SettingsRequest request(boolean enabled, String cron) {
        return new SettingsRequest(enabled, cron, 6);
    }

    @Test
    void 시작하면_기본_설정인_매일_02시로_예약한다() {
        scheduler.onReady();

        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 9, 2, 0));
    }

    @Test
    void 설정을_바꾸면_기존_예약을_취소하고_다음_실행_시각이_바로_바뀐다() {
        scheduler.onReady();

        BackupDtos.Settings saved = settingsService.update(request(true, "0 3 12 * * *"));

        verify(future).cancel(false);
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 8, 12, 3));
        assertThat(saved.nextRunAt()).isEqualTo(LocalDateTime.of(2026, 10, 8, 12, 3));
        assertThat(saved.scheduleLabel()).isEqualTo("매일 12:03");
    }

    @Test
    void N시간마다로_바꾸면_다음_정각_간격으로_바뀐다() {
        scheduler.onReady();

        settingsService.update(request(true, "0 0 0/5 * * *"));

        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 8, 15, 0));
    }

    @Test
    void 끄면_예약을_취소하고_다시_등록하지_않는다() {
        scheduler.onReady();

        BackupDtos.Settings saved = settingsService.update(request(false, "0 0 2 * * *"));

        verify(future).cancel(false);
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(scheduler.trigger()).isNull();
        assertThat(saved.nextRunAt()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void 자동_백업은_auto_종류로_만들고_실행_기록을_남긴다() {
        when(backupService.backup(Kind.AUTO)).thenReturn(new BackupFile("annual_leave_20261009_020000_auto.dump",
                LocalDateTime.of(2026, 10, 9, 2, 0), 2048, Kind.AUTO));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        when(backupService.cleanupAuto(6)).thenReturn(List.of("annual_leave_20260301_020000_auto.dump"));

        scheduler.runAuto();

        verify(backupService).backup(Kind.AUTO);
        verify(backupService).cleanupAuto(6);
        verify(messenger, never()).autoBackupFailed(anyString());
    }

    @Test
    void 실행_기록_요약에_만든_파일과_지운_파일을_남긴다() {
        BackupFile made = new BackupFile("annual_leave_20261009_020000_auto.dump", LocalDateTime.of(2026, 10, 9, 2, 0),
                100 * 1024, Kind.AUTO);

        assertThat(AutoBackupScheduler.summary(made, List.of())).isEqualTo("annual_leave_20261009_020000_auto.dump (100 KB)");
        assertThat(AutoBackupScheduler.summary(made, List.of("a.dump", "b.dump")))
                .isEqualTo("annual_leave_20261009_020000_auto.dump (100 KB) · 보관 정리 2개 삭제: a.dump, b.dump");
    }

    @Test
    @SuppressWarnings("unchecked")
    void 자동_백업이_실패하면_아무것도_지우지_않고_관리자에게_알린다() {
        when(backupService.backup(Kind.AUTO))
                .thenThrow(new BusinessException(ErrorCode.BACKUP_FAILED, "백업에 실패했습니다. pg_dump 종료 코드 1"));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        scheduler.runAuto();

        verify(messenger).autoBackupFailed("백업에 실패했습니다. pg_dump 종료 코드 1");
        verify(backupService, never()).cleanupAuto(anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void 예상_못_한_오류는_내용을_알림에_싣지_않고_서버_로그를_보라고만_알린다() {
        when(backupService.backup(Kind.AUTO))
                .thenThrow(new IllegalStateException("could not connect to server: db.internal:5432 user=leave"));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        scheduler.runAuto();

        verify(messenger).autoBackupFailed("백업에 실패했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        verify(backupService, never()).cleanupAuto(anyInt());
    }

    @Test
    void 복원_중에는_자동_백업을_건너뛰고_복원이_끝난_뒤에_건너뜀을_남긴다() {
        maintenance.begin();

        scheduler.runAuto();

        verify(backupService, never()).backup(any());
        verify(recorder, never()).skipped(any(), any()); // 복원하는 동안에는 DB 에 쓰지 않는다
        verify(recorder, never()).run(any(), any());

        maintenance.end();

        verify(recorder).skipped(JobRunRecorder.BACKUP_AUTO, "데이터 복원 중(점검 모드)이라 건너뜀");
    }

    @Test
    void 점검_중이_아니면_건너뜀을_남기지_않고_바로_백업한다() {
        scheduler.runAuto();

        verify(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());
        verify(recorder, never()).skipped(any(), any());
    }

    @Test
    void 복원이_끝나면_되돌아간_설정으로_다시_예약한다() {
        scheduler.onReady();

        scheduler.onRestored();

        verify(future).cancel(false);
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
    }

    @Test
    void 다른_작업과_같은_시각이면_경고를_돌려준다() {
        BackupDtos.Settings saved = settingsService.update(request(true, "0 10 0 * * *"));

        assertThat(saved.warnings()).singleElement().asString().contains("공휴일 동기화");
    }

    @Test
    void 연차_부여_시각을_바꾸면_백업_겹침_안내도_바뀐_시각을_따른다() {
        assertThat(settingsService.update(request(true, "0 0 1 * * *")).warnings())
                .singleElement().asString().contains("연차 부여·소멸(매일 01:00)");

        policy.changeGrantRunTime(java.time.LocalTime.of(3, 30));

        assertThat(settingsService.update(request(true, "0 0 1 * * *")).warnings()).isEmpty();
        assertThat(settingsService.preview("0 30 3 * * *").warnings())
                .singleElement().asString().contains("연차 부여·소멸(매일 03:30)");
    }

    @Test
    void 저장하면_cron_과_앞으로의_실행_시각_다섯_개를_돌려준다() {
        BackupDtos.Settings saved = settingsService.update(request(true, "0 30 3 * * MON,THU"));

        assertThat(saved.cron()).isEqualTo("0 30 3 * * MON,THU");
        assertThat(saved.scheduleLabel()).isEqualTo("매주 월·목요일 03:30");
        assertThat(saved.nextRuns()).hasSize(5).first().isEqualTo(LocalDateTime.of(2026, 10, 12, 3, 30));
    }

    @Test
    void 잘못된_cron_이나_너무_잦은_실행은_저장하지_않고_예약도_그대로다() {
        scheduler.onReady();

        for (String bad : new String[] {"0 0 25 * * *", "0 */10 * * * *", "0 2 * * *"}) {
            assertThatThrownBy(() -> settingsService.update(request(true, bad)))
                    .as(bad)
                    .isInstanceOfSatisfying(com.company.leave.common.exception.BusinessException.class,
                            ex -> assertThat(ex.getMessage()).startsWith("자동 백업 실행 시각: "));
        }
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 9, 2, 0));
    }

    @Test
    void 미리보기는_저장하지_않고_설명과_다음_실행_시각_또는_문제를_알려준다() {
        BackupDtos.SchedulePreview ok = settingsService.preview("0 0 4 L * *");
        BackupDtos.SchedulePreview bad = settingsService.preview("0 */10 * * * *");

        assertThat(ok.error()).isNull();
        assertThat(ok.scheduleLabel()).isEqualTo("매월 말일 04:00");
        assertThat(ok.nextRuns()).first().isEqualTo(LocalDateTime.of(2026, 10, 31, 4, 0));
        assertThat(bad.error()).contains("1시간보다 자주");
        assertThat(bad.nextRuns()).isEmpty();
        assertThat(settingsService.get().cron()).isEqualTo("0 0 2 * * *");
    }
}
