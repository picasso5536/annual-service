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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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

@ExtendWith(MockitoExtension.class)
@DisplayName("연차 자동 부여 스케줄러")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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

    @BeforeEach
    void setUp() {
        scheduler = new LeaveAccrualScheduler(leaveGrantService, promotionService, policyService, recorder);
        기록은_작업만_실행();
    }

    /** 실행 기록은 DB 대신 작업만 그대로 실행한다. */
    @SuppressWarnings("unchecked")
    private void 기록은_작업만_실행() {
        lenient().doAnswer(inv -> ((Supplier<String>) inv.getArgument(1)).get())
                .when(recorder).run(anyString(), any());
    }

    private static Scheduled schedule(String methodName) throws NoSuchMethodException {
        return LeaveAccrualScheduler.class.getMethod(methodName).getAnnotation(Scheduled.class);
    }

    private static ZonedDateTime seoul(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, SEOUL);
    }

    private static ZonedDateTime next(String methodName, ZonedDateTime from) throws NoSuchMethodException {
        return CronExpression.parse(schedule(methodName).cron()).next(from);
    }

    @Test
    void 촉진_자동_발송은_서울_시간대_기준으로_실행된다() throws Exception {
        assertThat(schedule("promotion").zone()).isEqualTo("Asia/Seoul");
    }

    // --- 연차 부여·재계산: 정책 시각으로 TaskScheduler 에 등록(2026-10-21, 예전에는 @Scheduled 01:00 고정) ---

    @Nested
    @DisplayName("연차 부여 예약")
    class 연차_부여_예약 {

        private final TaskScheduler taskScheduler = mock(TaskScheduler.class);
        private final ScheduledFuture<?> future = mock(ScheduledFuture.class);
        private final MaintenanceMode maintenance = new MaintenanceMode();
        private final LeavePolicy 정책 = LeavePolicy.createDefault();
        private LeaveAccrualScheduler 예약;

        @BeforeEach
        void 정책_시각으로_예약한다() {
            lenient().doAnswer(i -> future).when(taskScheduler).schedule(any(Runnable.class), any(CronTrigger.class));
            lenient().when(policyService.getActivePolicy()).thenReturn(정책);
            예약 = new LeaveAccrualScheduler(leaveGrantService, promotionService, policyService, recorder,
                    taskScheduler, maintenance);
        }

        /** 등록한 규칙으로 본 from(한국 시각) 다음 실행 시각 */
        private ZonedDateTime 다음_실행(ZonedDateTime from) {
            Instant next = 예약.trigger().nextExecution(new SimpleTriggerContext(Clock.fixed(from.toInstant(), SEOUL)));
            return next.atZone(SEOUL);
        }

        @Test
        void 시작하면_정책의_기본_시각인_매일_한국_시각_01시로_예약한다() {
            예약.onReady();

            verify(taskScheduler).schedule(any(Runnable.class), any(CronTrigger.class));
            assertThat(다음_실행(seoul(2026, 3, 5, 0, 59))).isEqualTo(seoul(2026, 3, 5, 1, 0));
            assertThat(다음_실행(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 6, 1, 0));
        }

        @Test
        void 정책_시각을_바꾸면_기존_예약을_취소하고_새_시각으로_바로_다시_예약한다() {
            예약.onReady();

            정책.changeGrantRunTime(LocalTime.of(3, 30));
            예약.onGrantRunTimeChanged(new PolicyService.GrantRunTimeChanged(LocalTime.of(3, 30)));

            verify(future).cancel(false);
            verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(CronTrigger.class));
            assertThat(다음_실행(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 5, 3, 30));
            assertThat(다음_실행(seoul(2026, 3, 5, 3, 30))).isEqualTo(seoul(2026, 3, 6, 3, 30));
        }

        @Test
        void 하루의_처음과_끝도_예약할_수_있다() {
            정책.changeGrantRunTime(LocalTime.of(23, 59));
            예약.onReady();
            assertThat(다음_실행(seoul(2026, 12, 31, 23, 58))).isEqualTo(seoul(2026, 12, 31, 23, 59));

            정책.changeGrantRunTime(LocalTime.MIDNIGHT);
            예약.reschedule();
            assertThat(다음_실행(seoul(2026, 12, 31, 23, 59))).isEqualTo(seoul(2027, 1, 1, 0, 0));
        }

        @Test
        void 복원이_끝나면_되돌아간_정책_시각으로_다시_예약한다() {
            예약.onReady();
            정책.changeGrantRunTime(LocalTime.of(5, 0)); // 백업 속 정책

            예약.afterRestore();

            verify(future).cancel(false);
            assertThat(다음_실행(seoul(2026, 3, 5, 1, 0))).isEqualTo(seoul(2026, 3, 5, 5, 0));
        }

        @Test
        void 예약_시각에_점검_중이면_건너뛰고_복원이_끝난_뒤_자동화_탭에_건너뜀을_남긴다() {
            maintenance.begin();

            예약.runScheduled();

            verifyNoInteractions(leaveGrantService);
            verify(recorder, never()).run(anyString(), any());
            verify(recorder, never()).skipped(anyString(), anyString()); // 복원하는 동안에는 DB 에 쓰지 않는다

            maintenance.end();

            verify(recorder).skipped(JobRunRecorder.LEAVE_GRANT, MaintenanceSchedulingAspect.SKIPPED);
        }

        @Test
        void 예약_시각에_점검_중이_아니면_부여_재계산을_하고_실패해도_예약_스레드로_던지지_않는다() {
            when(leaveGrantService.grantCurrentPeriods()).thenThrow(new IllegalStateException("DB 끊김"));

            예약.runScheduled(); // 실패는 자동화 탭에 남고 다음 날 같은 시각에 다시 한다

            verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
            verify(leaveGrantService).grantCurrentPeriods();
        }

        @Test
        void 정책_시각_변경은_저장이_커밋된_뒤에_다시_예약한다() throws Exception {
            TransactionalEventListener listener = LeaveAccrualScheduler.class
                    .getMethod("onGrantRunTimeChanged", PolicyService.GrantRunTimeChanged.class)
                    .getAnnotation(TransactionalEventListener.class);

            assertThat(listener).isNotNull();
            assertThat(listener.fallbackExecution()).isTrue();
        }

        @Test
        void 고정_시각_예약은_남아_있지_않다() throws Exception {
            // 예전 @Scheduled(01:00)이 남아 있으면 정책 시각과 따로 한 번 더 돈다
            assertThat(LeaveAccrualScheduler.class.getMethod("dailyRecompute").getAnnotation(Scheduled.class)).isNull();
        }
    }

    @Test
    void 촉진_자동_발송은_매일_9시에_실행된다() throws Exception {
        assertThat(next("promotion", seoul(2026, 3, 5, 8, 59))).isEqualTo(seoul(2026, 3, 5, 9, 0));
        assertThat(next("promotion", seoul(2026, 3, 5, 9, 0))).isEqualTo(seoul(2026, 3, 6, 9, 0));
    }

    @Test
    void 기본_재계산_시각은_같은_날_공휴일_동기화보다_늦다() throws Exception {
        // 시각을 공휴일 동기화보다 앞으로 바꾸면 그날 새로 받은 공휴일은 다음 날 재계산에 반영된다(막지 않음)
        ZonedDateTime newYear = seoul(2027, 1, 1, 0, 0);
        Scheduled holidaySync = HolidaySyncScheduler.class.getMethod("dailySync").getAnnotation(Scheduled.class);

        ZonedDateTime holidaySyncAt = CronExpression.parse(holidaySync.cron()).next(newYear);
        ZonedDateTime recomputeAt = CronExpression.parse(
                LeaveAccrualScheduler.grantCron(LeavePolicy.DEFAULT_GRANT_RUN_TIME)).next(newYear);

        assertThat(recomputeAt.toLocalDate()).isEqualTo(holidaySyncAt.toLocalDate());
        assertThat(recomputeAt).isAfter(holidaySyncAt);
    }

    @Test
    void 재계산은_직원별_지금_연차_기간_부여를_호출한다() {
        scheduler.dailyRecompute();

        verify(leaveGrantService, times(1)).grantCurrentPeriods();
        verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
        verifyNoMoreInteractions(leaveGrantService);
        verifyNoInteractions(promotionService, policyService);
    }

    @Test
    void 촉진_자동_발송이_켜져_있으면_자동_발송을_실행하고_기록한다() {
        when(policyService.getActivePolicy()).thenReturn(policy);
        when(policy.isPromotionEnabled()).thenReturn(true);
        when(promotionService.autoSend()).thenReturn(new LeavePromotionService.AutoResult(2, 1, 3));

        scheduler.promotion();

        verify(promotionService, times(1)).autoSend();
        verify(recorder).run(eq(JobRunRecorder.PROMOTION_AUTO), any());
        verifyNoInteractions(leaveGrantService);
    }

    @Test
    void 촉진_자동_발송이_꺼져_있으면_보내지_않고_건너뜀으로_기록한다() {
        when(policyService.getActivePolicy()).thenReturn(policy);
        when(policy.isPromotionEnabled()).thenReturn(false);

        scheduler.promotion();

        verifyNoInteractions(promotionService, leaveGrantService);
        verify(recorder).skipped(JobRunRecorder.PROMOTION_AUTO, "자동 발송이 꺼져 있어 보내지 않음");
    }

    @Test
    void 복원이_끝나면_실행_중_기록을_정리하고_바로_연차를_부여_재계산한다() {
        when(leaveGrantService.grantCurrentPeriods()).thenReturn(20);

        scheduler.afterRestore();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(recorder, leaveGrantService);
        order.verify(recorder).markInterrupted(any());
        order.verify(recorder).run(eq(JobRunRecorder.LEAVE_GRANT), any());
        order.verify(leaveGrantService).grantCurrentPeriods();
    }

    @Test
    void 복원_뒤_재계산이_실패해도_예외를_던지지_않는다() {
        when(leaveGrantService.grantCurrentPeriods()).thenThrow(new IllegalStateException("DB 끊김"));

        scheduler.afterRestore(); // 복원 결과는 그대로, 실패는 자동화 탭에 남고 다음 01:00 에 다시 한다

        verify(leaveGrantService).grantCurrentPeriods();
    }

    @Test
    void 복원이_끝나면_부여하도록_복원_완료_이벤트를_듣는다() throws Exception {
        org.springframework.context.event.EventListener listener = LeaveAccrualScheduler.class
                .getMethod("afterRestore").getAnnotation(org.springframework.context.event.EventListener.class);

        assertThat(listener.value()).containsExactly(com.company.leave.backup.RestoreService.Restored.class);
    }
}
