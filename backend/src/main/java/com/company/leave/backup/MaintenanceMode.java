package com.company.leave.backup;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.time.Duration;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 점검 모드(복원 중). 켜져 있으면 API 요청은 503({@link MaintenanceFilter}), 자동 작업은 건너뛴다
 * ({@link MaintenanceSchedulingAspect}, 자동 백업). 처리 중인 API 요청 수를 세어 복원 전에 끝나기를 기다린다.
 * 연차 데이터를 바꾸는 자동 작업(연차 부여·공휴일 동기화)도 세어, 복원과 동시에 돌지 못하게 한다.
 */
@Component
public class MaintenanceMode {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceMode.class);

    private final AtomicBoolean active = new AtomicBoolean();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger runningJobs = new AtomicInteger();
    /** 점검이 끝나면 할 일({@link #runAfterEnd}) */
    private final Queue<Runnable> afterEnd = new ConcurrentLinkedQueue<>();

    public boolean isActive() {
        return active.get();
    }

    /** 점검 시작. 이미 점검 중이면 false. */
    public boolean begin() {
        return active.compareAndSet(false, true);
    }

    public void end() {
        active.set(false);
        runAfterEndTasks();
    }

    /**
     * 점검이 끝나면 한 번 할 일을 맡긴다(점검 중에 건너뛴 자동 작업을 자동화 탭에 남기기 등). 복원하는 동안 DB 에 쓰면
     * 복원 내용과 부딪히므로 끝난 뒤로 미룬다. 점검 중이 아니면(그 사이 끝났으면) 바로 한다. 실패는 로그만 남긴다.
     */
    public void runAfterEnd(Runnable task) {
        afterEnd.add(task);
        if (!active.get()) {
            runAfterEndTasks();
        }
    }

    private void runAfterEndTasks() {
        Runnable task;
        while ((task = afterEnd.poll()) != null) {
            try {
                task.run();
            } catch (RuntimeException ex) {
                log.warn("점검이 끝난 뒤 할 일 실패: {}", ex.getMessage());
            }
        }
    }

    /**
     * 연차 데이터를 바꾸는 자동 작업(연차 부여·공휴일 동기화) 시작. 점검(복원) 중이면 시작하지 않고 false.
     * 숫자를 먼저 올린 뒤 점검 여부를 본다: 복원은 점검을 켠 뒤 숫자를 보므로, 둘이 동시에 "괜찮다"고 보는 틈이 없다
     * (2026-10-21 오류 분석 H4). true 를 받았으면 끝날 때 {@link #jobFinished()} 를 부른다.
     */
    public boolean tryStartJob() {
        runningJobs.incrementAndGet();
        if (active.get()) {
            runningJobs.decrementAndGet();
            return false;
        }
        return true;
    }

    public void jobFinished() {
        runningJobs.decrementAndGet();
    }

    /** body 를 연차 데이터 작업으로 실행한다. 복원 중이면 실행하지 않고 점검 안내(503 MAINTENANCE)를 던진다. */
    public <T> T runDataJob(Supplier<T> body) {
        if (!tryStartJob()) {
            throw new BusinessException(ErrorCode.MAINTENANCE);
        }
        try {
            return body.get();
        } finally {
            jobFinished();
        }
    }

    /**
     * 실행 중인 데이터 작업이 모두 끝날 때까지 기다린다(복원 전).
     *
     * @return 제한 시간 안에 끝났으면 true
     */
    public boolean awaitJobsIdle(Duration timeout) throws InterruptedException {
        long end = System.nanoTime() + timeout.toNanos();
        while (runningJobs.get() > 0) {
            if (System.nanoTime() > end) {
                return false;
            }
            Thread.sleep(100);
        }
        return true;
    }

    void requestStarted() {
        inFlight.incrementAndGet();
    }

    void requestFinished() {
        inFlight.decrementAndGet();
    }

    /**
     * 처리 중인 API 요청이 others 개 이하가 될 때까지 기다린다(복원 요청 자신은 1개로 센다).
     *
     * @return 제한 시간 안에 끝났으면 true
     */
    public boolean awaitIdle(int others, Duration timeout) throws InterruptedException {
        long end = System.nanoTime() + timeout.toNanos();
        while (inFlight.get() > others) {
            if (System.nanoTime() > end) {
                return false;
            }
            Thread.sleep(100);
        }
        return true;
    }
}
