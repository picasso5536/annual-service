package com.company.leave.batch;

import com.company.leave.backup.MaintenanceMode;
import com.company.leave.backup.MaintenanceSchedulingAspect;
import com.company.leave.backup.RestoreService;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.leave.LeavePromotionService;
import com.company.leave.policy.PolicyService;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 연차 자동 작업 스케줄러. 실행 결과는 {@link JobRunRecorder} 로 남겨 자동화 탭에서 보여 준다.
 *
 * <ul>
 *   <li>매일 정책에서 정한 시각(기본 01:00): 직원별 지금 연차 기간 부여·재계산, 입사 기념일이 지나면 지난 기간 잔여 소멸·당겨쓴 연차 갚기</li>
 *   <li>매일 09:00: 연차 촉진 자동 발송(정책에서 켰을 때)</li>
 *   <li>복원이 끝난 직후: 부여·재계산 한 번</li>
 * </ul>
 * 부여·재계산 시각은 정책 › 연차 정책 탭에서 시·분으로 정한다(2026-10-21). 고정 cron(@Scheduled) 대신 자동 백업처럼
 * {@link TaskScheduler} 에 등록하고, 앱이 시작될 때·정책 시각을 저장할 때·복원이 끝났을 때 다시 등록한다(재시작 불필요).
 */
@Component
public class LeaveAccrualScheduler {

    static final String PROMOTION_CRON = "0 0 9 * * *";
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static final Logger log = LoggerFactory.getLogger(LeaveAccrualScheduler.class);

    private final LeaveGrantService leaveGrantService;
    private final LeavePromotionService promotionService;
    private final PolicyService policyService;
    private final JobRunRecorder recorder;
    /** 없으면(단위·통합 테스트) 예약하지 않는다 */
    private final TaskScheduler taskScheduler;
    /** 없으면(테스트) 점검 중인지 보지 않는다 */
    private final MaintenanceMode maintenance;

    private ScheduledFuture<?> future;
    private CronTrigger trigger;

    public LeaveAccrualScheduler(LeaveGrantService leaveGrantService,
                                 LeavePromotionService promotionService,
                                 PolicyService policyService,
                                 JobRunRecorder recorder) {
        this(leaveGrantService, promotionService, policyService, recorder, null, null);
    }

    @Autowired
    public LeaveAccrualScheduler(LeaveGrantService leaveGrantService,
                                 LeavePromotionService promotionService,
                                 PolicyService policyService,
                                 JobRunRecorder recorder,
                                 TaskScheduler taskScheduler,
                                 MaintenanceMode maintenance) {
        this.leaveGrantService = leaveGrantService;
        this.promotionService = promotionService;
        this.policyService = policyService;
        this.recorder = recorder;
        this.taskScheduler = taskScheduler;
        this.maintenance = maintenance;
    }

    /** "매일 HH:mm" 을 cron 6칸으로(초 분 시 일 월 요일). */
    static String grantCron(LocalTime time) {
        return "0 " + time.getMinute() + " " + time.getHour() + " * * *";
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reschedule();
    }

    /** 정책 시각 저장이 커밋된 뒤 다시 등록. */
    @TransactionalEventListener(fallbackExecution = true)
    public void onGrantRunTimeChanged(PolicyService.GrantRunTimeChanged event) {
        reschedule();
    }

    /** 지금 정책의 시각으로 다시 등록한다. 진행 중인 부여는 끝까지 둔다. */
    public synchronized void reschedule() {
        if (taskScheduler == null) {
            return;
        }
        if (future != null) {
            future.cancel(false);
            future = null;
            trigger = null;
        }
        LocalTime time = policyService.getActivePolicy().getGrantRunTime();
        trigger = new CronTrigger(grantCron(time), SEOUL);
        future = taskScheduler.schedule(this::runScheduled, trigger);
        log.info("[연차 부여] 예약: 매일 {}", time);
    }

    /** 지금 등록된 실행 규칙(등록 전이면 null). */
    synchronized CronTrigger trigger() {
        return trigger;
    }

    /**
     * 예약 시각에 실행. 데이터 복원(점검) 중이면 건너뛰고, 복원이 끝난 뒤 자동화 탭에 "건너뜀"을 남긴다.
     * TaskScheduler 에 직접 등록해 @Scheduled 에 걸리는 MaintenanceSchedulingAspect 가 적용되지 않으므로 여기서 본다.
     * 복원 중 DB 에 쓰면 복원 내용과 부딪히므로 기록은 끝난 뒤로 미룬다(복원 직후 재계산이 곧 결과를 덮어쓴다).
     */
    void runScheduled() {
        if (maintenance != null && maintenance.isActive()) {
            log.warn("[점검 중] 복원 중이라 연차 부여·재계산을 건너뜁니다");
            maintenance.runAfterEnd(() -> recorder.skipped(JobRunRecorder.LEAVE_GRANT, MaintenanceSchedulingAspect.SKIPPED));
            return;
        }
        try {
            dailyRecompute();
        } catch (RuntimeException ex) {
            // 실패는 자동화 탭에 남았다. 예약 스레드로 다시 던지지 않는다
            log.warn("[연차 부여] 실패: {}", ex.getMessage());
        }
    }

    /**
     * 직원마다 지금 연차 기간 부여·재계산(매일 정책 시각). 입사 기념일(회계연도 기준이면 회계연도 시작일)이 지나
     * 새 기간이 시작된 직원은 이때 지난 기간 잔여가 소멸된다(당겨쓴 연차는 새 기간에서 갚는다). 그래서 1월 1일 일괄 부여는 따로 없다.
     */
    public void dailyRecompute() {
        log.info("[스케줄러] 직원별 지금 연차 기간 부여·재계산 시작");
        recorder.run(JobRunRecorder.LEAVE_GRANT,
                () -> "재직자 " + leaveGrantService.grantCurrentPeriods() + "명 부여·재계산");
    }

    /**
     * 복원이 끝나면 바로 한 번 부여·재계산하고(2026-10-21 오류 분석 H4), 정책 표도 되돌아갔으니 실행 시각을 다시 등록한다.
     * 복원하는 동안 예약 시각이 지나면 그날 작업을 건너뛰고, 며칠 전 백업이면 그 사이 기산일이 지난 직원의 소멸·새 부여가
     * 빠진 채로 돌아온다. 같은 날 여러 번 돌려도 결과가 같은 작업이라 오늘 기준으로 다시 맞춘다.
     * 그 전에 백업에 들어 있던 "실행 중" 기록을 "중단됨"으로 정리한다(L5). 실패해도 복원 결과는 그대로 둔다(자동화 탭에 실패로 남음).
     */
    @EventListener(RestoreService.Restored.class)
    public void afterRestore() {
        reschedule();
        recorder.markInterrupted(Instant.now());
        try {
            recorder.run(JobRunRecorder.LEAVE_GRANT,
                    () -> "복원 뒤 재계산: 재직자 " + leaveGrantService.grantCurrentPeriods() + "명 부여·재계산");
        } catch (RuntimeException ex) {
            log.warn("[복원] 복원 뒤 연차 부여·재계산 실패(다음 예약 시각에 다시 함): {}", ex.getMessage());
        }
    }

    /**
     * 매일 09:00 - 연차 촉진 자동 발송(정책에서 켰을 때만). 발송 시기(사용 기한 N개월 전)에 들어온 직원에게
     * 알림·메일을 보낸다. 같은 시기에 이미 보낸 직원(수동 포함)은 건너뛴다({@link LeavePromotionService#autoSend}).
     */
    @Scheduled(cron = PROMOTION_CRON, zone = "Asia/Seoul")
    public void promotion() {
        if (!policyService.getActivePolicy().isPromotionEnabled()) {
            recorder.skipped(JobRunRecorder.PROMOTION_AUTO, "자동 발송이 꺼져 있어 보내지 않음");
            return;
        }
        log.info("[스케줄러] 연차 촉진 자동 발송 시작");
        recorder.run(JobRunRecorder.PROMOTION_AUTO, () -> {
            LeavePromotionService.AutoResult r = promotionService.autoSend();
            return r.sent() + "명 발송(메일 " + r.mailed() + "명)"
                    + (r.alreadySent() > 0 ? ", 같은 시기에 이미 보내 건너뜀 " + r.alreadySent() + "명" : "");
        });
    }
}
