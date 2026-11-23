package com.company.leave.batch;

import com.company.leave.audit.AuditLogPartitions;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 이벤트 로그 연도 칸 준비(V39 연도별 파티셔닝, docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계).
 * audit_logs 는 DEFAULT 칸이 없어, 그해 칸이 없으면 기록이 저장되지 않는다. 그래서 올해·내년 칸을 미리 만든다
 * ({@link AuditLogPartitions#ensure}).
 * <ul>
 *   <li>매일 00:20(서울): 공휴일 동기화(00:10)와 연차 부여 기본 시각(01:00) 사이. 1월 1일 0시에는 그해 칸이 이미 1년 전에
 *       "내년 칸"으로 만들어져 있으므로 00:20 에 돌아도 빈틈이 없다. 결과는 자동화 탭(JobRunRecorder)에 남는다</li>
 *   <li>서버 시작: 다른 시작 작업보다 먼저(@Order(1)) 한 번 본다. 없는 칸이 있을 때만 만들고 자동화 탭에 남긴다
 *       (매번 남기면 시작할 때마다 이벤트 로그에 한 줄씩 쌓인다). 실패해도 서버는 뜬다(매일 00:20 에 다시 시도)</li>
 *   <li>복원 중에는 돌지 않는다: 매일 작업은 MaintenanceSchedulingAspect 가 건너뛰고, 표 구조를 바꾸는 일이라
 *       데이터 작업({@link JobRunRecorder#DATA_JOBS})에 넣어 복원이 끝나기를 기다리게 했다. 복원 직후에는 RestoreService 가
 *       직접 칸을 만든다</li>
 * </ul>
 */
@Order(1)
@Component
@RequiredArgsConstructor
public class AuditPartitionScheduler implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AuditPartitionScheduler.class);

    static final String PARTITION_CRON = "0 20 0 * * *";

    private final AuditLogPartitions partitions;
    private final JobRunRecorder recorder;

    /** 매일 00:20 - 올해·내년 이벤트 로그 칸이 없으면 만든다. */
    @Scheduled(cron = PARTITION_CRON, zone = "Asia/Seoul")
    public void dailyPrepare() {
        recorder.run(JobRunRecorder.AUDIT_PARTITION, () -> partitions.ensure().summary());
    }

    /** 서버 시작 - 없는 칸이 있을 때만 만든다. */
    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Integer> missing = partitions.missingYears();
            if (missing.isEmpty()) {
                return;
            }
            recorder.run(JobRunRecorder.AUDIT_PARTITION, () -> "서버 시작 시: " + partitions.ensure().summary());
        } catch (RuntimeException ex) {
            // 자동화 탭에 실패로 남았다(칸 목록을 읽지 못했으면 서버 로그에만). 서버는 계속 뜬다
            log.warn("서버 시작 시 이벤트 로그 칸 준비 실패(매일 00:20 에 다시 시도): {}", ex.getMessage());
        }
    }
}
