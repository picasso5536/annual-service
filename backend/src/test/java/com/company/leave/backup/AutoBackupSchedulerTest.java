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
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;

/**
 * 자동 백업 스케줄: 설정을 바꾸면 예약이 바로 바뀌고, 꺼지면 예약을 지우고, 실패하면 알린다.
 *
 * <p>자동 백업 시각은 코드가 아니라 {@code backup_settings} 표에 있어 {@code TaskScheduler} 에 직접 등록한다.
 * 앱 시작·설정 저장·복원 뒤에 다시 등록하므로 재시작이 필요 없다. 실패 안내에는 도구 출력·DB 주소를 싣지 않는다
 * (SEC-L13). 복원 중에는 건너뛰고, 복원이 끝난 뒤에 "건너뜀"을 남긴다(BUG-L6).
 * 근거: docs/developer/developer-guide.md 7장·8장.
 */
@DisplayName("자동 백업 스케줄")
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

    /** 기본 설정(매일 02:00, 켜짐)이 저장된 상태, 기본 정책, 가짜 TaskScheduler 로 실제 설정 서비스와 스케줄러를 묶는다. */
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

    /** 고정 시각(2026-10-08 12:00 서울) 기준으로 예약된 cron 의 다음 실행 시각을 구한다. */
    private static LocalDateTime nextRun(CronTrigger trigger) {
        Instant now = CLOCK.instant();
        SimpleTriggerContext ctx = new SimpleTriggerContext(Clock.fixed(now, SEOUL));
        return LocalDateTime.ofInstant(trigger.nextExecution(ctx), SEOUL);
    }

    /** 보관 기간 6개월인 설정 저장 요청을 만든다. */
    private static SettingsRequest request(boolean enabled, String cron) {
        return new SettingsRequest(enabled, cron, 6);
    }

    // 설정을 한 번도 저장하지 않은 새 설치에서도 자동 백업이 돌아야 한다.
    @Test
    @DisplayName("시작하면 기본 설정인 매일 02시로 예약한다")
    void schedulesDefaultDailyTwoAmOnStart() {
        // when: 앱 시작(ApplicationReady)
        scheduler.onReady();

        // then: 지금(10월 8일 12:00) 다음 02:00 인 10월 9일 02:00 에 돈다
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 9, 2, 0));
    }

    // 옛 예약을 취소하지 않으면 예전 시각과 새 시각에 두 번 백업한다. 재시작 없이 바로 바뀌어야 한다.
    @Test
    @DisplayName("설정을 바꾸면 기존 예약을 취소하고 다음 실행 시각이 바로 바뀐다")
    void changingSettingsCancelsOldScheduleAndUpdatesNextRun() {
        // given: 기본 02:00 으로 예약된 상태
        scheduler.onReady();

        // when: 매일 12:03 으로 저장
        BackupDtos.Settings saved = settingsService.update(request(true, "0 3 12 * * *"));

        // then: 옛 예약 취소 후 새로 예약, 다음 실행은 오늘 12:03, 응답에도 같은 시각과 설명
        verify(future).cancel(false);
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 8, 12, 3));
        assertThat(saved.nextRunAt()).isEqualTo(LocalDateTime.of(2026, 10, 8, 12, 3));
        assertThat(saved.scheduleLabel()).isEqualTo("매일 12:03");
    }

    // "0/5" 는 지금부터 5시간 뒤가 아니라 0시 기준 5시간 간격(0·5·10·15·20시)이라 틀리기 쉽다.
    @Test
    @DisplayName("N시간마다로 바꾸면 다음 정각 간격으로 바뀐다")
    void everyNHoursSchedulesOnNextHourInterval() {
        // given: 기본 예약 상태
        scheduler.onReady();

        // when: 5시간마다로 저장
        settingsService.update(request(true, "0 0 0/5 * * *"));

        // then: 12:00 다음 간격인 15:00
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 8, 15, 0));
    }

    // 꺼도 옛 예약이 남아 있으면 백업이 계속 돈다.
    @Test
    @DisplayName("끄면 예약을 취소하고 다시 등록하지 않는다")
    void disablingCancelsScheduleWithoutRescheduling() {
        // given: 기본 예약 상태
        scheduler.onReady();

        // when: 자동 백업 끔
        BackupDtos.Settings saved = settingsService.update(request(false, "0 0 2 * * *"));

        // then: 예약 취소, 시작 때 한 번 외에 새 예약 없음, 다음 실행 시각도 없음
        verify(future).cancel(false);
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(scheduler.trigger()).isNull();
        assertThat(saved.nextRunAt()).isNull();
    }

    // 보관 정리는 AUTO 백업만 지우므로, 자동 실행이 AUTO 로 만들지 않으면 파일이 끝없이 쌓인다.
    @Test
    @DisplayName("자동 백업은 auto 종류로 만들고 실행 기록을 남긴다")
    @SuppressWarnings("unchecked")
    void autoBackupCreatesAutoKindAndRecordsRun() {
        // given: 백업 성공, 실행 기록기는 받은 작업을 그대로 실행, 보관 정리로 한 개 삭제
        when(backupService.backup(Kind.AUTO)).thenReturn(new BackupFile("annual_leave_20261009_020000_auto.dump",
                LocalDateTime.of(2026, 10, 9, 2, 0), 2048, Kind.AUTO));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        when(backupService.cleanupAuto(6)).thenReturn(List.of("annual_leave_20260301_020000_auto.dump"));

        // when: 예약 시각이 되어 자동 백업 실행
        scheduler.runAuto();

        // then: AUTO 백업 후 설정의 6개월로 보관 정리, 실패 알림 없음
        verify(backupService).backup(Kind.AUTO);
        verify(backupService).cleanupAuto(6);
        verify(messenger, never()).autoBackupFailed(anyString());
    }

    // 자동화 탭에서 무엇이 만들어지고 무엇이 지워졌는지 볼 수 있어야 한다.
    @Test
    @DisplayName("실행 기록 요약에 만든 파일과 지운 파일을 남긴다")
    void runSummaryListsCreatedAndDeletedFiles() {
        // given: 100KB 자동 백업 파일
        BackupFile made = new BackupFile("annual_leave_20261009_020000_auto.dump", LocalDateTime.of(2026, 10, 9, 2, 0),
                100 * 1024, Kind.AUTO);

        // when & then: 지운 것이 없으면 파일 이름과 크기만, 있으면 개수와 이름까지 붙는다
        assertThat(AutoBackupScheduler.summary(made, List.of())).isEqualTo("annual_leave_20261009_020000_auto.dump (100 KB)");
        assertThat(AutoBackupScheduler.summary(made, List.of("a.dump", "b.dump")))
                .isEqualTo("annual_leave_20261009_020000_auto.dump (100 KB) · 보관 정리 2개 삭제: a.dump, b.dump");
    }

    // 새 백업이 없는데 보관 정리로 옛 백업을 지우면 남는 백업이 줄어든다. 실패는 사람이 알아야 한다.
    @Test
    @DisplayName("자동 백업이 실패하면 아무것도 지우지 않고 관리자에게 알린다")
    @SuppressWarnings("unchecked")
    void failedAutoBackupDeletesNothingAndNotifiesAdmins() {
        // given: 우리가 쓴 안내 문구(BusinessException)로 백업 실패
        when(backupService.backup(Kind.AUTO))
                .thenThrow(new BusinessException(ErrorCode.BACKUP_FAILED, "백업에 실패했습니다. pg_dump 종료 코드 1"));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        // when: 자동 백업 실행
        scheduler.runAuto();

        // then: 그 문구 그대로 관리자에게 알리고, 보관 정리는 하지 않는다
        verify(messenger).autoBackupFailed("백업에 실패했습니다. pg_dump 종료 코드 1");
        verify(backupService, never()).cleanupAuto(anyInt());
    }

    // SEC-L13: 예외 원문에는 DB 호스트·사용자 이름이 들어 있어 알림·메일로 내보내면 안 된다.
    @Test
    @DisplayName("예상 못 한 오류는 내용을 알림에 싣지 않고 서버 로그를 보라고만 알린다")
    @SuppressWarnings("unchecked")
    void unexpectedErrorNoticeOnlyPointsToServerLog() {
        // given: DB 주소와 사용자 이름이 담긴 예상 못 한 예외로 백업 실패
        when(backupService.backup(Kind.AUTO))
                .thenThrow(new IllegalStateException("could not connect to server: db.internal:5432 user=leave"));
        doAnswer(i -> ((Supplier<String>) i.getArgument(1)).get())
                .when(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());

        // when: 자동 백업 실행
        scheduler.runAuto();

        // then: 일반 문구로만 알리고 보관 정리는 하지 않는다
        verify(messenger).autoBackupFailed("백업에 실패했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        verify(backupService, never()).cleanupAuto(anyInt());
    }

    // BUG-L6: 예전에는 복원 중에 "건너뜀"을 바로 DB 에 써서 복원 내용과 부딪혔다. 끝난 뒤에 써야 한다.
    @Test
    @DisplayName("복원 중에는 자동 백업을 건너뛰고 복원이 끝난 뒤에 건너뜀을 남긴다")
    void skipsAutoBackupDuringRestoreAndRecordsSkipAfterwards() {
        // given: 복원 중(점검 모드)
        maintenance.begin();

        // when: 예약 시각이 되어 자동 백업 실행
        scheduler.runAuto();

        // then: 백업도 기록도 하지 않다가, 점검이 끝나면 "건너뜀"을 남긴다
        verify(backupService, never()).backup(any());
        verify(recorder, never()).skipped(any(), any()); // 복원하는 동안에는 DB 에 쓰지 않는다
        verify(recorder, never()).run(any(), any());

        maintenance.end();

        verify(recorder).skipped(JobRunRecorder.BACKUP_AUTO, "데이터 복원 중(점검 모드)이라 건너뜀");
    }

    // 위 건너뜀 처리가 평소 실행까지 막지 않는지 확인한다.
    @Test
    @DisplayName("점검 중이 아니면 건너뜀을 남기지 않고 바로 백업한다")
    void backsUpImmediatelyWithoutSkipWhenNotInMaintenance() {
        // when: 점검 중이 아닐 때 자동 백업 실행
        scheduler.runAuto();

        // then: 실행 기록으로 백업이 돌고 "건너뜀"은 없다
        verify(recorder).run(eq(JobRunRecorder.BACKUP_AUTO), any());
        verify(recorder, never()).skipped(any(), any());
    }

    // 복원하면 backup_settings 표도 백업 시점으로 돌아가므로, 메모리의 예약도 그 값으로 맞춰야 한다.
    @Test
    @DisplayName("복원이 끝나면 되돌아간 설정으로 다시 예약한다")
    void reschedulesWithRestoredSettingsAfterRestore() {
        // given: 예약된 상태
        scheduler.onReady();

        // when: 복원 완료
        scheduler.onRestored();

        // then: 옛 예약 취소 후 다시 예약
        verify(future).cancel(false);
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
    }

    // 같은 시각에 돌면 서로 느려질 수 있어 알려 준다. 막지는 않는다(developer-guide 7장).
    @Test
    @DisplayName("다른 작업과 같은 시각이면 경고를 돌려준다")
    void warnsWhenSameTimeAsAnotherJob() {
        // when: 공휴일 동기화와 같은 00:10 으로 저장
        BackupDtos.Settings saved = settingsService.update(request(true, "0 10 0 * * *"));

        // then: 공휴일 동기화와 겹친다는 경고 하나
        assertThat(saved.warnings()).singleElement().asString().contains("공휴일 동기화");
    }

    // 연차 부여 시각은 정책에서 바꿀 수 있어(grant_run_time), 01:00 을 코드에 고정하면 안내가 틀린다.
    @Test
    @DisplayName("연차 부여 시각을 바꾸면 백업 겹침 안내도 바뀐 시각을 따른다")
    void overlapWarningFollowsChangedGrantRunTime() {
        // given & when & then: 기본 정책(01:00)에서 01:00 백업은 연차 부여와 겹친다는 경고
        assertThat(settingsService.update(request(true, "0 0 1 * * *")).warnings())
                .singleElement().asString().contains("연차 부여·소멸(매일 01:00)");

        // when: 정책의 연차 부여 시각을 03:30 으로 바꿈
        policy.changeGrantRunTime(java.time.LocalTime.of(3, 30));

        // then: 01:00 은 더 이상 겹치지 않고, 03:30 미리보기가 겹친다고 안내한다
        assertThat(settingsService.update(request(true, "0 0 1 * * *")).warnings()).isEmpty();
        assertThat(settingsService.preview("0 30 3 * * *").warnings())
                .singleElement().asString().contains("연차 부여·소멸(매일 03:30)");
    }

    // 화면은 저장 응답으로 설명과 다음 실행 시각 5개를 보여 준다(developer-guide 8장).
    @Test
    @DisplayName("저장하면 cron 과 앞으로의 실행 시각 다섯 개를 돌려준다")
    void saveReturnsCronAndNextFiveRunTimes() {
        // when: 매주 월·목 03:30 으로 저장
        BackupDtos.Settings saved = settingsService.update(request(true, "0 30 3 * * MON,THU"));

        // then: cron 그대로, 한글 설명, 첫 실행은 다음 월요일(10월 12일) 03:30 부터 5개
        assertThat(saved.cron()).isEqualTo("0 30 3 * * MON,THU");
        assertThat(saved.scheduleLabel()).isEqualTo("매주 월·목요일 03:30");
        assertThat(saved.nextRuns()).hasSize(5).first().isEqualTo(LocalDateTime.of(2026, 10, 12, 3, 30));
    }

    // 백업은 1시간보다 자주 돌 수 없다(디스크·DB 부하). 거절할 때 기존 예약이 사라지면 안 된다.
    @Test
    @DisplayName("잘못된 cron 이나 너무 잦은 실행은 저장하지 않고 예약도 그대로다")
    void invalidOrTooFrequentCronIsNotSavedAndScheduleUnchanged() {
        // given: 기본 02:00 예약
        scheduler.onReady();

        // when & then: 없는 시각(25시), 10분마다, 5칸 cron 은 모두 "자동 백업 실행 시각: …" 으로 거절
        for (String bad : new String[] {"0 0 25 * * *", "0 */10 * * * *", "0 2 * * *"}) {
            assertThatThrownBy(() -> settingsService.update(request(true, bad)))
                    .as(bad)
                    .isInstanceOfSatisfying(com.company.leave.common.exception.BusinessException.class,
                            ex -> assertThat(ex.getMessage()).startsWith("자동 백업 실행 시각: "));
        }
        // then: 다시 예약하지 않았고 02:00 예약이 그대로다
        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(CronTrigger.class));
        assertThat(nextRun(scheduler.trigger())).isEqualTo(LocalDateTime.of(2026, 10, 9, 2, 0));
    }

    // 화면은 cron 을 고치는 동안 미리보기를 계속 부른다. 미리보기가 저장까지 하면 안 된다.
    @Test
    @DisplayName("미리보기는 저장하지 않고 설명과 다음 실행 시각 또는 문제를 알려준다")
    void previewReturnsDescriptionAndNextRunsOrProblemWithoutSaving() {
        // when: 매월 말일 04:00 과 10분마다를 미리보기
        BackupDtos.SchedulePreview ok = settingsService.preview("0 0 4 L * *");
        BackupDtos.SchedulePreview bad = settingsService.preview("0 */10 * * * *");

        // then: 앞은 설명·10월 31일부터의 실행 시각, 뒤는 "1시간보다 자주" 문제만, 저장된 설정은 02:00 그대로
        assertThat(ok.error()).isNull();
        assertThat(ok.scheduleLabel()).isEqualTo("매월 말일 04:00");
        assertThat(ok.nextRuns()).first().isEqualTo(LocalDateTime.of(2026, 10, 31, 4, 0));
        assertThat(bad.error()).contains("1시간보다 자주");
        assertThat(bad.nextRuns()).isEmpty();
        assertThat(settingsService.get().cron()).isEqualTo("0 0 2 * * *");
    }
}
