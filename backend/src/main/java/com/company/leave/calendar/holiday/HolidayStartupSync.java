package com.company.leave.calendar.holiday;

import com.company.leave.batch.HolidaySyncScheduler;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.calendar.repository.HolidayRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 기동 시 1회: 올해 공휴일이 한 건도 없으면 00:10 작업과 같은 흐름으로 채운다. 키가 있으면 올해·내년을 API 로 받고,
 * 올해를 받지 못했거나 키가 없으면 올해 고정 양력 공휴일을 넣는다({@link HolidaySyncService#syncWithFallback}, 2026-11-12.
 * 예전에는 키가 없을 때만 LeaveDataInitializer 가 2026년 공휴일을 하드코딩으로 넣어, 키가 있는데 망이 막히면 0건이었다).
 * 실행 결과는 00:10 작업과 같이 자동화 탭(공휴일 동기화)에 남긴다(오류 분석 L6: 예전에는 기록이 없었다).
 * 실패해도 기동은 계속한다(매일 00:10 스케줄이 다시 시도).
 * 기본 데이터 생성(LeaveDataInitializer, @Order(2)) 이후에 실행.
 */
@Order(3)
@Component
@RequiredArgsConstructor
public class HolidayStartupSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(HolidayStartupSync.class);

    private final HolidaySyncService syncService;
    private final HolidayRepository holidayRepository;
    private final JobRunRecorder recorder;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;

    @Autowired
    public HolidayStartupSync(HolidaySyncService syncService, HolidayRepository holidayRepository,
                              JobRunRecorder recorder) {
        this(syncService, holidayRepository, recorder, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    @Override
    public void run(ApplicationArguments args) {
        int year = LocalDate.now(clock).getYear();
        if (!holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)).isEmpty()) {
            return;
        }
        log.info("올해({}) 공휴일이 없어 기동 시 공휴일 동기화를 실행합니다({}).", year,
                syncService.isConfigured() ? "API 를 먼저 시도" : "API 키 없음 → 고정 양력 공휴일");
        try {
            recorder.run(JobRunRecorder.HOLIDAY_SYNC,
                    () -> "기동 시 동기화: " + HolidaySyncScheduler.summary(syncService.syncWithFallback()));
        } catch (RuntimeException ex) {
            // 자동화 탭에 실패로 남았다. 기동은 계속한다
            log.warn("기동 시 공휴일 동기화 실패(매일 00:10 에 다시 시도): {}", ex.getMessage());
        }
    }
}
