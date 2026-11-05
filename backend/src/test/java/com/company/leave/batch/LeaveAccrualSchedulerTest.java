package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.backup.MaintenanceMode;
import com.company.leave.backup.MaintenanceSchedulingAspect;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.leave.LeavePromotionService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 연차 자동 작업 스케줄러: 매일 연차 부여·재계산(정책 시각, 기본 01:00), 매일 09:00 촉진 자동 발송, 복원 직후 재계산.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 10장(자동으로 도는 작업)·9장(촉진 자동 발송),
 * d616ab0(부여 시각을 연차 정책 탭에서 정함: 고정 @Scheduled 대신 TaskScheduler 에 등록하고 저장·복원 때 다시 등록),
 * 2026-10-21 오류 분석 H4(복원 중에는 부여하지 않고 복원 직후 바로 재계산)·L5(끝나지 않은 실행 기록 정리)·L6(점검 중 건너뜀을 복원 뒤 기록).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 자동 부여 스케줄러")
class LeaveAccrualSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Mock
    private LeaveGrantService leaveGrantService;
    @Mock
    private LeavePromotionService promotionService;
    @Mock
    private PolicyService policyService;
    @Mock
    private LeavePolicy policy;
    @Mock
    private JobRunRecorder recorder;

    private LeaveAccrualScheduler scheduler;

    // 공통 준비: 예약 없이 작업만 부르는 스케줄러, 실행 기록기는 받은 작업을 그대로 실행만 한다
    @BeforeEach
    void setUp() {
        scheduler = new LeaveAccrualScheduler(leaveGrantService, promotionService, policyService, recorder, null, null);
        recorderJustRunsJob();
    }

    /** 실행 기록은 DB 대신 작업만 그대로 실행한다. */
    @SuppressWarnings("unchecked")
    private void recorderJustRunsJob() {
        lenient().doAnswer(inv -> ((Supplier<String>) inv.getArgument(1)).get())
                .when(recorder).run(anyString(), any());
    }

    // 메서드에 붙은 고정 예약(@Scheduled) 정보
    private static Scheduled schedule(String methodName) throws NoSuchMethodException {
        return LeaveAccrualScheduler.class.getMethod(methodName).getAnnotation(Scheduled.class);
    }

    // 한국 시각 날짜·시각
    private static ZonedDateTime seoul(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, SEOUL);
    }

    // 그 메서드의 고정 cron 으로 본 from 다음 실행 시각
    private static ZonedDateTime next(String methodName, ZonedDateTime from) throws NoSuchMethodException {
        return CronExpression.parse(schedule(methodName).cron()).next(from);
    }

    // 촉진 발송 cron 은 서버 시간대가 아니라 한국 시각이어야 09:00 에 간다(서버가 UTC 여도).
    @Test
    @DisplayName("촉진 자동 발송은 서울 시간대 기준으로 실행된다")
    void promotionAutoSendRunsInSeoulTimeZone() throws Exception {
        // when & then: 촉진 발송 예약의 시간대는 Asia/Seoul
        assertThat(schedule("promotion").zone()).isEqualTo("Asia/Seoul");
    }

    // --- 연차 부여·재계산: 정책 시각으로 TaskScheduler 에 등록(2026-10-21, 예전에는 @Scheduled 01:00 고정) ---

    // 연차 부여 예약 묶음: 실제 점검 모드와 기본 정책으로 TaskScheduler 에 등록하는 쪽을 본다
    @Nested
    @DisplayName("연차 부여 예약")
    class AccrualScheduling {

        private final TaskScheduler taskScheduler = mock(TaskScheduler.class);
        private final ScheduledFuture<?> future = mock(ScheduledFuture.class);
        private final MaintenanceMode maintenance = new MaintenanceMode();
        private final LeavePolicy activePolicy = LeavePolicy.createDefault();
        private LeaveAccrualScheduler accrualScheduler;

        // 테스트마다: 예약하면 가짜 예약 핸들을 돌려주고, 정책은 기본값(부여 시각 01:00)
        @BeforeEach
        void setUpDefaultPolicySchedule() {
            lenient().doAnswer(i -> future).when(taskScheduler).schedule(any(Runnable.class), any(CronTrigger.class));
            lenient().when(policyService.getActivePolicy()).thenReturn(activePolicy);
            accrualScheduler = new LeaveAccrualScheduler(leaveGrantService, promotionService, policyService, recorder,
                    taskScheduler, maintenance);
        }

        /** 등록한 규칙으로 본 from(한국 시각) 다음 실행 시각 */
        private ZonedDateTime nextRun(ZonedDateTime from) {
            Instant next = accrualScheduler.trigger().nextExecution(new SimpleTriggerContext(Clock.fixed(from.toInstant(), SEOUL)));
            return next.atZone(SEOUL);
        }

        // 기동 때 정책 시각(기본 01:00)으로 예약한다. 경계: 00:59 면 그날 01:00, 딱 01:00 이면 다음 날 01:00.
        @Test
        @DisplayName("시작하면 정책의 기본 시각인 매일 한국 시각 01시로 예약한다")
        void schedulesDailyAt0100KstByDefaultOnStart() {
            // when: 앱 기동 완료
            accrualScheduler.onReady();

            // then: 한 번 예약, 00:59 다음은 그날 01:00, 01:00 다음은 다음 날 01:00
            verify(taskScheduler).schedule(any(Runnable.class), any(CronTrigger.class));
            assertThat(nextRun(seoul(2026, 3, 5, 0, 59))).isEqualTo(seoul(2026, 3, 5, 1, 0));
            assertThat(nextRun(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 6, 1, 0));
        }

        // 연차 정책 탭에서 시각을 바꾸면 재시작 없이 새 시각으로 돌고, 옛 시각 예약은 남지 않아야 한다(남으면 하루 두 번 돈다).
        @Test
        @DisplayName("정책 시각을 바꾸면 기존 예약을 취소하고 새 시각으로 바로 다시 예약한다")
        void policyTimeChangeCancelsAndReschedulesImmediately() {
            // given: 기본 01:00 으로 예약된 상태
            accrualScheduler.onReady();

            // when: 정책 시각을 03:30 으로 저장
            activePolicy.changeGrantRunTime(LocalTime.of(3, 30));
            accrualScheduler.onGrantRunTimeChanged(new PolicyService.GrantRunTimeChanged(LocalTime.of(3, 30)));

            // then: 옛 예약 취소 뒤 다시 예약, 01:00 다음은 그날 03:30, 03:30 다음은 다음 날 03:30
            verify(future).cancel(false);
            verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
            assertThat(nextRun(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 5, 3, 30));
            assertThat(nextRun(seoul(2026, 3, 5, 3, 30))).isEqualTo(seoul(2026, 3, 6, 3, 30));
        }

        // 시각은 00:00~23:59 중에서 고른다(정책 10장): 끝값 23:59 와 자정(해가 바뀌는 순간 포함)도 맞게 예약돼야 한다.
        @Test
        @DisplayName("하루의 처음과 끝도 예약할 수 있다")
        void canScheduleStartAndEndOfDay() {
            // when & then: 23:59 로 예약하면 12-31 23:58 다음은 그날 23:59
            activePolicy.changeGrantRunTime(LocalTime.of(23, 59));
            accrualScheduler.onReady();
            assertThat(nextRun(seoul(2026, 12, 31, 23, 58))).isEqualTo(seoul(2026, 12, 31, 23, 59));

            // when & then: 자정으로 바꾸면 12-31 23:59 다음은 다음 해 1-1 00:00
            activePolicy.changeGrantRunTime(LocalTime.MIDNIGHT);
            accrualScheduler.reschedule();
            assertThat(nextRun(seoul(2026, 12, 31, 23, 59))).isEqualTo(seoul(2027, 1, 1, 0, 0));
        }

        // 복원하면 정책 표도 백업 시점으로 돌아가므로 백업 속 정책 시각으로 다시 예약해야 한다.
        @Test
        @DisplayName("복원이 끝나면 되돌아간 정책 시각으로 다시 예약한다")
        void reschedulesToRestoredPolicyTimeAfterRestore() {
            // given: 01:00 으로 예약된 뒤 정책이 백업 속 05:00 으로 되돌아감
            accrualScheduler.onReady();
            activePolicy.changeGrantRunTime(LocalTime.of(5, 0)); // 백업 속 정책

            // when: 복원 완료
            accrualScheduler.afterRestore();

            // then: 옛 예약 취소, 다음 실행은 05:00
            verify(future).cancel(false);
            assertThat(nextRun(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 5, 5, 0));
        }

        // 오류 분석 H4·L6: 복원 중에 예약 시각이 오면 부여하지 않고, 기록도 복원이 끝난 뒤에 "건너뜀"으로 남긴다(복원 중 DB 에 쓰면 부딪힌다).
        @Test
        @DisplayName("예약 시각에 점검 중이면 건너뛰고 복원이 끝난 뒤 자동화 탭에 건너뜀을 남긴다")
        void skipsDuringMaintenanceAndRecordsSkipAfterRestore() {
            // given: 복원 중(점검 모드)
            maintenance.begin();

            // when: 예약 시각 도래
            accrualScheduler.runScheduled();

            // then: 부여도, 실행 기록도, 건너뜀 기록도 없음
            verifyNoInteractions(leaveGrantService);
            verify(recorder, never()).run(anyString(), any());
            verify(recorder, never()).skipped(anyString(), anyString()); // 복원하는 동안에는 DB 에 쓰지 않는다

            // when: 복원 끝
            maintenance.end();

            // then: 그제야 자동화 탭에 점검 중이라 건너뛰었다는 기록
            verify(recorder).skipped(JobRunRecorder.LEAVE_GRANT, MaintenanceSchedulingAspect.SKIPPED);
        }

        // 예약 실행이 실패해도 예약 스레드로 예외를 던지지 않는다: 실패는 자동화 탭에 남고 다음 예약 시각에 다시 한다.
        @Test
        @DisplayName("예약 시각에 점검 중이 아니면 부여 재계산을 하고 실패해도 예약 스레드로 던지지 않는다")
        void recalculatesWhenNotInMaintenanceAndSwallowsFailure() {
            // given: 부여가 DB 오류로 실패
            when(leaveGrantService.grantCurrentPeriods()).thenThrow(new IllegalStateException("DB 끊김"));

            // when: 예약 시각 실행(예외 없이 끝나야 함)
            accrualScheduler.runScheduled(); // 실패는 자동화 탭에 남고 다음 날 같은 시각에 다시 한다

            // then: 연차 부여 기록으로 실행했고 부여를 시도함
            verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
            verify(leaveGrantService).grantCurrentPeriods();
        }

        // 정책 저장이 롤백되면 옛 시각을 유지해야 하므로 다시 예약은 커밋 뒤에 한다. 트랜잭션 밖에서 보낸 이벤트도 받는다.
        @Test
        @DisplayName("정책 시각 변경은 저장이 커밋된 뒤에 다시 예약한다")
        void reschedulesPolicyTimeChangeAfterCommit() throws Exception {
            // given: 시각 변경 이벤트를 받는 메서드의 설정
            TransactionalEventListener listener = LeaveAccrualScheduler.class
                    .getMethod("onGrantRunTimeChanged", PolicyService.GrantRunTimeChanged.class)
                    .getAnnotation(TransactionalEventListener.class);

            // then: 커밋 뒤에 받고(@TransactionalEventListener), 트랜잭션이 없을 때도 받음(fallbackExecution)
            assertThat(listener).isNotNull();
            assertThat(listener.fallbackExecution()).isTrue();
        }

        // d616ab0 에서 고정 cron 을 없애고 정책 시각 예약으로 바꿨다: 고정 예약이 되살아나면 안 된다.
        @Test
        @DisplayName("고정 시각 예약은 남아 있지 않다")
        void noFixedTimeScheduleRemains() throws Exception {
            // when & then: 매일 부여 메서드에 고정 예약이 없다(예전 @Scheduled(01:00)이 남아 있으면 정책 시각과 따로 한 번 더 돈다)
            assertThat(LeaveAccrualScheduler.class.getMethod("dailyRecompute").getAnnotation(Scheduled.class)).isNull();
        }
    }

    // 촉진 자동 발송은 매일 09:00(한국 시각, 정책 9장). 경계: 08:59 → 그날 09:00, 09:00 → 다음 날 09:00.
    @Test
    @DisplayName("촉진 자동 발송은 매일 9시에 실행된다")
    void promotionAutoSendRunsDailyAt9() throws Exception {
        // when & then: 08:59 다음은 그날 09:00, 09:00 다음은 다음 날 09:00
        assertThat(next("promotion", seoul(2026, 3, 5, 8, 59))).isEqualTo(seoul(2026, 3, 5, 9, 0));
        assertThat(next("promotion", seoul(2026, 3, 5, 9, 0))).isEqualTo(seoul(2026, 3, 6, 9, 0));
    }

    // 기본 부여 시각(01:00)이 공휴일 동기화(00:10)보다 늦어야 그날 새로 받은 공휴일이 같은 날 재계산에 들어간다.
    @Test
    @DisplayName("기본 재계산 시각은 같은 날 공휴일 동기화보다 늦다")
    void defaultRecalculationIsAfterHolidaySync() throws Exception {
        // 시각을 공휴일 동기화보다 앞으로 바꾸면 그날 새로 받은 공휴일은 다음 날 재계산에 반영된다(막지 않음)
        // given: 새해 첫날 0시 기준, 공휴일 동기화의 고정 예약과 기본 부여 시각
        ZonedDateTime newYear = seoul(2027, 1, 1, 0, 0);
        Scheduled holidaySync = HolidaySyncScheduler.class.getMethod("dailySync").getAnnotation(Scheduled.class);

        // when: 두 작업의 다음 실행 시각
        ZonedDateTime holidaySyncAt = CronExpression.parse(holidaySync.cron()).next(newYear);
        ZonedDateTime recomputeAt = CronExpression.parse(
                LeaveAccrualScheduler.grantCron(LeavePolicy.DEFAULT_GRANT_RUN_TIME)).next(newYear);

        // then: 같은 날이고 부여가 동기화보다 늦음
        assertThat(recomputeAt.toLocalDate()).isEqualTo(holidaySyncAt.toLocalDate());
        assertThat(recomputeAt).isAfter(holidaySyncAt);
    }

    // 매일 작업은 직원마다 지금 기간을 부여하는 것 하나뿐이다(1월 1일 일괄 부여 같은 별도 작업 없음). 정책·촉진은 건드리지 않는다.
    @Test
    @DisplayName("재계산은 직원별 지금 연차 기간 부여를 호출한다")
    void recalculationGrantsCurrentPeriodPerEmployee() {
        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 직원별 지금 기간 부여 한 번, 연차 부여 기록으로 남김, 촉진·정책 조회 없음
        verify(leaveGrantService, times(1)).grantCurrentPeriods();
        verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
        verifyNoMoreInteractions(leaveGrantService);
        verifyNoInteractions(promotionService, policyService);
    }

    // 자동 발송을 켜 두면 09:00 작업이 촉진 자동 발송을 하고 자동화 탭에 기록한다.
    @Test
    @DisplayName("촉진 자동 발송이 켜져 있으면 자동 발송을 실행하고 기록한다")
    void promotionAutoSendRunsAndRecordsWhenEnabled() {
        // given: 정책에서 자동 발송 켬, 결과는 2명 발송(메일 1명)·이미 보내 건너뜀 3명
        when(policyService.getActivePolicy()).thenReturn(policy);
        when(policy.isPromotionEnabled()).thenReturn(true);
        when(promotionService.autoSend()).thenReturn(new LeavePromotionService.AutoResult(2, 1, 3));

        // when: 09:00 촉진 작업
        scheduler.promotion();

        // then: 자동 발송 한 번, 촉진 기록으로 남김, 연차 부여는 건드리지 않음
        verify(promotionService, times(1)).autoSend();
        verify(recorder).run(eq(JobRunRecorder.PROMOTION_AUTO), any());
        verifyNoInteractions(leaveGrantService);
    }

    // 자동 발송을 꺼 두면 보내지 않지만, 자동화 탭에는 왜 안 보냈는지 "건너뜀"으로 남긴다.
    @Test
    @DisplayName("촉진 자동 발송이 꺼져 있으면 보내지 않고 건너뜀으로 기록한다")
    void promotionAutoSendRecordsSkipWhenDisabled() {
        // given: 정책에서 자동 발송 끔
        when(policyService.getActivePolicy()).thenReturn(policy);
        when(policy.isPromotionEnabled()).thenReturn(false);

        // when: 09:00 촉진 작업
        scheduler.promotion();

        // then: 발송 없음, "자동 발송이 꺼져 있어 보내지 않음" 건너뜀 기록
        verifyNoInteractions(promotionService, leaveGrantService);
        verify(recorder).skipped(JobRunRecorder.PROMOTION_AUTO, "자동 발송이 꺼져 있어 보내지 않음");
    }

    // 오류 분석 H4·L5: 며칠 전 백업으로 복원하면 그 사이 기산일이 지난 직원의 소멸·부여가 빠지므로 바로 다시 계산한다.
    // 그 전에 백업 속 "실행 중" 기록부터 "중단됨"으로 정리한다.
    @Test
    @DisplayName("복원이 끝나면 실행 중 기록을 정리하고 바로 연차를 부여 재계산한다")
    void afterRestoreCleansRunningRecordsAndRecalculates() {
        // given: 부여하면 20명
        when(leaveGrantService.grantCurrentPeriods()).thenReturn(20);

        // when: 복원 완료
        scheduler.afterRestore();

        // then: "실행 중" 기록 정리 → 연차 부여 기록으로 실행 → 직원별 부여, 이 순서
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(recorder, leaveGrantService);
        order.verify(recorder).markInterrupted(any());
        order.verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
        order.verify(leaveGrantService).grantCurrentPeriods();
    }

    // 복원 뒤 재계산이 실패해도 복원 자체를 실패로 만들면 안 된다(복원 결과는 그대로, 실패는 자동화 탭에).
    @Test
    @DisplayName("복원 뒤 재계산이 실패해도 예외를 던지지 않는다")
    void recalculationFailureAfterRestoreDoesNotThrow() {
        // given: 부여가 DB 오류로 실패
        when(leaveGrantService.grantCurrentPeriods()).thenThrow(new IllegalStateException("DB 끊김"));

        // when: 복원 완료(예외 없이 끝나야 함)
        scheduler.afterRestore(); // 복원 결과는 그대로, 실패는 자동화 탭에 남고 다음 예약 시각(정책 시각, 기본 01:00)에 다시 한다

        // then: 재계산은 시도함
        verify(leaveGrantService).grantCurrentPeriods();
    }

    // 복원 직후 재계산은 복원 완료 이벤트(RestoreService.Restored)로 일어난다: 이벤트 연결이 빠지면 재계산도 빠진다.
    @Test
    @DisplayName("복원이 끝나면 부여하도록 복원 완료 이벤트를 듣는다")
    void listensToRestoreCompletedEventToGrant() throws Exception {
        // when & then: 복원 완료 이벤트 하나를 듣는다
        org.springframework.context.event.EventListener listener = LeaveAccrualScheduler.class
                .getMethod("afterRestore").getAnnotation(org.springframework.context.event.EventListener.class);

        assertThat(listener.value()).containsExactly(com.company.leave.backup.RestoreService.Restored.class);
    }
}
