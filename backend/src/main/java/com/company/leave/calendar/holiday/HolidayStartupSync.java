package com.company.leave.calendar.holiday;

import com.company.leave.batch.HolidaySyncScheduler;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;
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
 * 올해를 받지 못했거나 키가 없으면 올해 고정 양력 공휴일 중 빠진 날짜를 넣는다({@link HolidaySyncService#syncWithFallback}, 2026-11-12.
 * 예전에는 키가 없을 때만 LeaveDataInitializer 가 2026년 공휴일을 하드코딩으로 넣어, 키가 있는데 망이 막히면 0건이었다).
 * 키가 없으면 올해 공휴일이 있어도 고정 공휴일 8일 중 빠진 날짜가 있을 때 돈다(설날만 미리 넣어 둔 폐쇄망, 점검 M3).
 * 키가 있고 올해 공휴일이 이미 있으면 기동 때마다 API 를 부르지 않고 00:10 작업에 맡긴다(예전 동작 유지).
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
        Set<LocalDate> existing = holidayRepository.findByDateBetweenOrderByDateAsc(
                        LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)).stream()
                .map(Holiday::getDate)
                .collect(Collectors.toSet());
        if (!existing.isEmpty()) {
            // 키가 있으면 기동 때마다 API 를 부르지 않는다(00:10 작업이 받고, 실패하면 그때 고정 공휴일을 채운다).
            // 키가 없으면 API 를 부르지 않으니 고정 공휴일이 빠졌을 때 바로 채운다(2026-11-12 점검 M3)
            if (syncService.isConfigured() || !HolidaySyncService.missingFixedDates(year, existing)) {
                return;
            }
        }
        log.info("올해({}) {} 기동 시 공휴일 동기화를 실행합니다({}).", year,
                existing.isEmpty() ? "공휴일이 없어" : "고정 양력 공휴일 중 빠진 날짜가 있어",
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
