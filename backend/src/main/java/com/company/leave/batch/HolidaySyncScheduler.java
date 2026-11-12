package com.company.leave.batch;

import com.company.leave.calendar.holiday.HolidaySyncService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 공휴일 자동 동기화. 임시공휴일은 연중 수시로 지정되므로 매일 00:10 에 올해·내년을 다시 받는다
 * (1회 24건 호출, 개발 계정 일 10,000건 제한과 무관). API 를 쓸 수 없으면 올해 고정 양력 공휴일로 대신한다(2026-11-12).
 */
@Component
@RequiredArgsConstructor
public class HolidaySyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(HolidaySyncScheduler.class);

    static final String SYNC_CRON = "0 10 0 * * *";
    /** 키가 없고 올해 고정 공휴일이 모두 있을 때 자동화 탭에 남기는 문구 */
    static final String SKIPPED_NO_KEY = "공휴일 API 키가 없어 건너뜀(올해 고정 공휴일은 모두 있음)";

    private final HolidaySyncService syncService;
    private final JobRunRecorder recorder;

    /**
     * 매일 00:10 - 올해·내년 공휴일 동기화. 올해를 API 로 받지 못했거나(폐쇄망) 키가 없으면 고정 양력 공휴일 중 빠진 날짜를
     * 채운다({@link HolidaySyncService#syncWithFallback}). 그래서 새해 1월 1일 00:10 에 그해 공휴일이 생긴다.
     * 키가 없을 때는 올해 고정 공휴일 8일이 모두 있으면 할 일이 없어 "건너뜀"으로만 남긴다. 다른 공휴일(설날 등)만 있는 해는
     * 건너뛰지 않는다(2026-11-12 점검 M3: 예전에는 공휴일이 한 건이라도 있으면 건너뛰었다).
     */
    @Scheduled(cron = SYNC_CRON, zone = "Asia/Seoul")
    public void dailySync() {
        if (!syncService.isConfigured() && !syncService.isMissingFixedHolidays(syncService.currentYear())) {
            log.warn("[스케줄러] 공휴일 API 키가 없고 올해 고정 공휴일이 모두 있어 동기화를 건너뜁니다(app.holiday-api.service-key).");
            recorder.skipped(JobRunRecorder.HOLIDAY_SYNC, SKIPPED_NO_KEY);
            return;
        }
        log.info("[스케줄러] 공휴일 동기화 시작");
        long startedAt = System.currentTimeMillis();
        try {
            recorder.run(JobRunRecorder.HOLIDAY_SYNC, () -> summary(syncService.syncWithFallback()));
        } finally {
            log.info("[스케줄러] 공휴일 동기화 종료 ({}ms)", System.currentTimeMillis() - startedAt);
        }
    }

    /**
     * 자동 동기화 결과 문구. 고정 공휴일을 한 건도 넣지 않았으면 {@link #summary(List)} 와 같다(키가 없으면 "건너뜀" 안내).
     * 넣었으면(빠진 날짜만 넣으므로 8건보다 적을 수 있다): 키가 없을 때는 성공
     * "공휴일 API 키 없음 → 2027년 고정 공휴일 8건 넣음(…)", API 가 실패했을 때는
     * API 를 받지 못한 것이라 기존 기록 방식대로 실패로 남기되 넣은 건수를 문구에 적는다.
     * 기동 시 동기화({@code HolidayStartupSync})도 같은 문구를 쓴다.
     */
    public static String summary(HolidaySyncService.AutoSyncResult result) {
        HolidaySyncService.SyncResult fixed = result.fixed();
        if (fixed == null) {
            if (!result.apiConfigured()) {
                return "공휴일 API 키가 없고 " + result.year() + "년 고정 공휴일이 이미 모두 있어 건너뜀";
            }
            return summary(result.apiResults());
        }
        String fixedText = result.year() + "년 고정 공휴일 " + fixed.added().size() + "건 넣음"
                + "(설·추석 등 음력 공휴일과 대체공휴일은 빠짐"
                + (fixed.adjustedRequests() > 0 ? ", 휴가 조정 " + fixed.adjustedRequests() + "건" : "") + ")";
        if (!result.apiConfigured()) {
            return "공휴일 API 키 없음 → " + fixedText;
        }
        int nextYear = result.year() + 1;
        String next = result.apiResults().stream().filter(r -> r.year() == nextYear).findFirst()
                .map(r -> " / " + yearText(r) + (r.adjustedRequests() > 0 ? ", 휴가 조정 " + r.adjustedRequests() + "건" : ""))
                .orElse(" / " + nextYear + "년도 받지 못함");
        throw new BusinessException(ErrorCode.HOLIDAY_SYNC_FAILED,
                "공휴일 API 실패 → " + fixedText + next + ". 자세한 내용은 서버 로그를 확인하세요.");
    }

    private static String yearText(HolidaySyncService.SyncResult r) {
        return r.year() + "년 추가 " + r.added().size() + "·변경 " + r.renamed().size();
    }

    /**
     * "2026년 추가 0·변경 0 / 2027년 추가 3·변경 0, 휴가 조정 1건". 받지 못한 해가 있으면 실패로 남긴다.
     * 기동 시 동기화({@code HolidayStartupSync})도 같은 문구를 쓴다.
     */
    public static String summary(List<HolidaySyncService.SyncResult> results) {
        if (results.isEmpty()) {
            // 예전에는 "(만 성공)"처럼 빈 목록으로 문장이 깨졌다(오류 분석 L6)
            throw new BusinessException(ErrorCode.HOLIDAY_SYNC_FAILED,
                    "올해·내년 공휴일을 모두 받지 못했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        }
        if (results.size() < 2) {
            // 우리가 쓴 안내라 자동화 탭에 그대로 보인다(JobRunRecorder#failureMessage). 해마다의 원인은 서버 로그에
            throw new BusinessException(ErrorCode.HOLIDAY_SYNC_FAILED, "올해·내년 중 받지 못한 해가 있습니다("
                    + results.stream().map(r -> r.year() + "년").collect(Collectors.joining(", ")) + "만 성공). "
                    + "자세한 내용은 서버 로그를 확인하세요.");
        }
        String years = results.stream()
                .map(HolidaySyncScheduler::yearText)
                .collect(Collectors.joining(" / "));
        int adjusted = results.stream().mapToInt(HolidaySyncService.SyncResult::adjustedRequests).sum();
        return years + (adjusted > 0 ? ", 휴가 조정 " + adjusted + "건" : "");
    }
}
