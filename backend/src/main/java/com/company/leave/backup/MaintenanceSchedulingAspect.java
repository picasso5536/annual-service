package com.company.leave.backup;

import com.company.leave.batch.JobRunRecorder;
import java.util.Map;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 점검 모드(복원 중)에는 @Scheduled 자동 작업(공휴일 동기화·촉진 발송·비밀번호 재설정 링크 정리·이벤트 로그 연도 칸 준비)을 실행하지 않는다. 시각을 설정으로 정하는 작업(연차 부여·소멸,
 * 자동 백업)은 TaskScheduler 에 직접 등록해 이 애스펙트가 걸리지 않으므로 LeaveAccrualScheduler·{@link AutoBackupScheduler} 가 따로 확인한다.
 * 복원이 끝나면 다음 예정 시각에 평소대로 실행된다.
 * 건너뛴 작업은 점검이 끝난 뒤 자동화 탭에 "건너뜀"으로 남긴다(오류 분석 L6: 예전에는 로그에만 남아 화면에는
 * 지난 실행 결과가 그대로 보였다). 복원하는 동안 DB 에 쓰면 복원 내용과 부딪히므로 끝난 뒤로 미룬다.
 */
@Aspect
@Component
public class MaintenanceSchedulingAspect {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceSchedulingAspect.class);

    public static final String SKIPPED = "데이터 복원 중(점검 모드)이라 건너뜀";

    /** 예약 작업 메서드(클래스.메서드) → 자동화 탭의 작업. 새 @Scheduled 작업을 만들면 여기에도 넣는다 */
    static final Map<String, String> JOBS = Map.of(
            "HolidaySyncScheduler.dailySync", JobRunRecorder.HOLIDAY_SYNC,
            "LeaveAccrualScheduler.promotion", JobRunRecorder.PROMOTION_AUTO,
            "ResetTokenCleanupScheduler.dailyCleanup", JobRunRecorder.RESET_TOKEN_CLEANUP,
            "AuditPartitionScheduler.dailyPrepare", JobRunRecorder.AUDIT_PARTITION);

    private final MaintenanceMode maintenance;
    private final JobRunRecorder recorder;

    /** recorder 는 늦게 만든다: 애스펙트는 다른 빈보다 먼저 만들어져, 기록기가 쓰는 빈들을 일찍 끌어오지 않게 */
    public MaintenanceSchedulingAspect(MaintenanceMode maintenance, @Lazy JobRunRecorder recorder) {
        this.maintenance = maintenance;
        this.recorder = recorder;
    }

    @Around("@annotation(org.springframework.scheduling.annotation.Scheduled)")
    public Object skipDuringMaintenance(ProceedingJoinPoint pjp) throws Throwable {
        if (maintenance.isActive()) {
            log.warn("[점검 중] 복원 중이라 자동 작업을 건너뜁니다: {}", pjp.getSignature().toShortString());
            String job = JOBS.get(pjp.getSignature().getDeclaringType().getSimpleName() + "."
                    + pjp.getSignature().getName());
            if (job != null) {
                maintenance.runAfterEnd(() -> recorder.skipped(job, SKIPPED));
            }
            return null;
        }
        return pjp.proceed();
    }
}
