package com.company.leave.calendar.holiday;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.HolidayImpactService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공휴일 API → holidays 테이블 동기화. API 를 쓸 수 없으면 자동 동기화가 고정 양력 공휴일로 대신한다({@link #syncWithFallback}).
 * <ol>
 *   <li>1~12월을 모두 먼저 받는다. 한 달이라도 실패하면 DB 를 전혀 건드리지 않는다(부분 저장 금지)</li>
 *   <li>같은 날짜의 여러 공휴일은 이름을 합쳐 한 행으로(holiday_date UNIQUE)</li>
 *   <li>한 트랜잭션에서 추가·이름 변경. API 에 없는 기존 날짜는 지우지 않고 경고만</li>
 *   <li>새로 추가된 날짜로 기존 휴가 재계산(HolidayImpactService, 같은 트랜잭션)</li>
 * </ol>
 */
@Service
public class HolidaySyncService {

    private static final Logger log = LoggerFactory.getLogger(HolidaySyncService.class);
    /** holidays.name 컬럼 길이. */
    static final int NAME_MAX_LENGTH = 60;
    static final String ALREADY_RUNNING =
            "공휴일 동기화가 이미 실행 중입니다(매일 00:10 작업이나 다른 관리자의 실행). 끝난 뒤 다시 실행해 주세요.";

    private final HolidayApiClient apiClient;
    private final HolidayRepository holidayRepository;
    private final HolidayImpactService impactService;
    private final TransactionTemplate transactionTemplate;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;
    /** 동기화가 한 번에 하나만 돌게(자동·기동 시는 기다리고, 수동은 {@link #syncManually} 로 409) */
    private final ReentrantLock syncLock = new ReentrantLock();

    @Autowired
    public HolidaySyncService(HolidayApiClient apiClient,
                              HolidayRepository holidayRepository,
                              HolidayImpactService impactService,
                              PlatformTransactionManager transactionManager) {
        this(apiClient, holidayRepository, impactService, transactionManager, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public HolidaySyncService(HolidayApiClient apiClient,
                              HolidayRepository holidayRepository,
                              HolidayImpactService impactService,
                              PlatformTransactionManager transactionManager,
                              Clock clock) {
        this.apiClient = apiClient;
        this.holidayRepository = holidayRepository;
        this.impactService = impactService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public record NamedDate(LocalDate date, String name) {
    }

    public record Renamed(LocalDate date, String before, String after) {
    }

    /** 동기화 결과 요약. */
    public record SyncResult(int year,
                             List<NamedDate> added,
                             List<Renamed> renamed,
                             List<NamedDate> missingInApi,
                             int adjustedRequests,
                             BigDecimal restoredDays) {
    }

    public boolean isConfigured() {
        return apiClient.isConfigured();
    }

    /**
     * 해당 연도 동기화. API 실패 시 HolidayApiException(DB 변경 없음).
     * 다른 동기화(00:10 작업·기동 시·다른 관리자)가 돌고 있으면 끝날 때까지 기다린다.
     */
    public SyncResult sync(int year) {
        if (!apiClient.isConfigured()) {
            throw new HolidayApiException("공휴일 API 키(app.holiday-api.service-key)가 설정되지 않았습니다.");
        }
        syncLock.lock();
        try {
            Map<LocalDate, String> fromApi = fetchYear(year); // 트랜잭션 밖: 전부 성공해야 다음 단계
            SyncResult result = transactionTemplate.execute(status -> apply(year, fromApi));
            log.info("공휴일 동기화 완료 {}년: 추가 {}건, 이름 변경 {}건, API에 없는 기존 날짜 {}건, 휴가 조정 {}건(환원 {}일)",
                    year, result.added().size(), result.renamed().size(), result.missingInApi().size(),
                    result.adjustedRequests(), result.restoredDays().stripTrailingZeros().toPlainString());
            return result;
        } finally {
            syncLock.unlock();
        }
    }

    /**
     * 관리자 수동 동기화. 이미 동기화가 돌고 있으면 기다리지 않고 409 로 안내한다(오류 분석 L6: 00:10 작업과 겹치면
     * 같은 날짜를 함께 넣다 충돌하고, 새 공휴일이 걸친 휴가 조정이 엇갈렸다). 서버가 한 대라 메모리 잠금으로 충분하다.
     */
    public SyncResult syncManually(int year) {
        if (!syncLock.tryLock()) {
            throw new BusinessException(ErrorCode.CONFLICT, ALREADY_RUNNING);
        }
        try {
            return sync(year);
        } finally {
            syncLock.unlock();
        }
    }

    /** 올해와 내년을 차례로 동기화. 한 해가 실패해도 다른 해는 진행하고, 실패는 로그로 남긴다. 두 해를 한 번에 잠근다. */
    public List<SyncResult> syncCurrentAndNextYear() {
        syncLock.lock();
        try {
            return syncYears(currentYear());
        } finally {
            syncLock.unlock();
        }
    }

    private List<SyncResult> syncYears(int thisYear) {
        List<SyncResult> results = new ArrayList<>();
        for (int year : new int[] {thisYear, thisYear + 1}) {
            try {
                results.add(sync(year));
            } catch (RuntimeException ex) {
                // 원인(API 연결 오류 원문 등)까지 서버 로그에만. 자동화 탭에는 받지 못한 해만 보인다
                log.warn("공휴일 동기화 실패 {}년: {}", year, ex.getMessage(), ex);
            }
        }
        return results;
    }

    /** 오늘(서울 시각) 기준 올해. */
    public int currentYear() {
        return LocalDate.now(clock).getYear();
    }

    /**
     * 그해의 고정 양력 공휴일({@link FixedHolidays}) 중 아직 저장되지 않은 날짜가 있는지.
     * 다른 공휴일(설날 등)이 있는지와는 상관없다(2026-11-12 점검 M3).
     */
    public boolean isMissingFixedHolidays(int year) {
        return missingFixedDates(year, existingDates(year));
    }

    /** 이미 저장된 날짜 목록에 그해 고정 양력 공휴일이 하나라도 빠졌는지. 기동 시 동기화가 이미 읽은 목록으로 판단할 때 쓴다. */
    public static boolean missingFixedDates(int year, Set<LocalDate> existing) {
        return !existing.containsAll(FixedHolidays.of(year).keySet());
    }

    private Set<LocalDate> existingDates(int year) {
        return holidayRepository
                .findByDateBetweenOrderByDateAsc(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)).stream()
                .map(Holiday::getDate)
                .collect(Collectors.toSet());
    }

    /**
     * 자동 동기화(매일 00:10, 기동 시) 결과.
     *
     * @param year          동기화 시점의 올해
     * @param apiConfigured 공휴일 API 키가 있었는지
     * @param apiResults    API 로 받은 해의 결과(받지 못한 해는 빠진다. 키가 없으면 빈 목록)
     * @param fixed         올해를 API 로 받지 못해 고정 양력 공휴일 중 빠진 날짜를 넣은 결과. 넣은 날짜가 없으면(모두 이미 있었거나
     *                      API 로 받았으면) null
     */
    public record AutoSyncResult(int year, boolean apiConfigured, List<SyncResult> apiResults, SyncResult fixed) {
    }

    /**
     * 자동 동기화: 키가 있으면 올해·내년을 API 로 받고({@link #syncCurrentAndNextYear} 와 같다), 올해를 받지 못했거나
     * 키가 없으면 날짜가 고정된 양력 공휴일({@link FixedHolidays}) 8일 중 빠진 날짜만 채운다(폐쇄망 대비,
     * docs/decisions/2026-11-12-holiday-airgap-fallback.md). 올해 다른 공휴일(미리 넣은 설날 등)이 있어도 채운다:
     * 예전에는 "올해 공휴일 0건"일 때만 넣어, 설날만 넣어 둔 해는 신정·광복절 등이 근무일로 계산됐다(2026-11-12 점검 M3).
     * 이미 있는 날짜는 다시 넣거나 이름을 바꾸지 않는다. 고정 공휴일을 넣은 해도 나중에 API 가 되면 다음 동기화가
     * 빠진 날(설·추석·대체공휴일 등)을 더하고 이름을 API 값으로 바꾼다({@link #apply}).
     */
    public AutoSyncResult syncWithFallback() {
        syncLock.lock();
        try {
            int thisYear = currentYear();
            boolean configured = apiClient.isConfigured();
            List<SyncResult> apiResults = configured ? syncYears(thisYear) : List.of();
            boolean thisYearFromApi = apiResults.stream().anyMatch(r -> r.year() == thisYear);
            SyncResult fixed = thisYearFromApi ? null : insertFixedHolidays(thisYear);
            return new AutoSyncResult(thisYear, configured, apiResults,
                    fixed == null || fixed.added().isEmpty() ? null : fixed);
        } finally {
            syncLock.unlock();
        }
    }

    /**
     * 그해의 고정 양력 공휴일 중 아직 없는 날짜만 넣고, 새 날짜가 걸친 휴가를 다시 계산한다(API 동기화와 같은 방식).
     * 이미 있는 날짜는 이름도 바꾸지 않는다.
     */
    SyncResult insertFixedHolidays(int year) {
        syncLock.lock();
        try {
            SyncResult result = transactionTemplate.execute(status -> {
                Set<LocalDate> existing = existingDates(year);
                Map<LocalDate, String> added = new TreeMap<>();
                FixedHolidays.of(year).forEach((date, name) -> {
                    if (!existing.contains(date)) {
                        holidayRepository.save(new Holiday(date, name));
                        added.put(date, name);
                    }
                });
                if (added.isEmpty()) {
                    return new SyncResult(year, List.of(), List.of(), List.of(), 0, BigDecimal.ZERO);
                }
                HolidayImpactService.ImpactSummary impact = impactService.applyNewHolidays(added);
                return new SyncResult(year,
                        added.entrySet().stream().map(e -> new NamedDate(e.getKey(), e.getValue())).toList(),
                        List.of(), List.of(), impact.adjustedRequests(), impact.restoredDays());
            });
            if (!result.added().isEmpty()) {
                log.warn("공휴일 API 를 쓸 수 없어 {}년 고정 양력 공휴일 중 빠진 {}건을 넣었습니다(음력·대체공휴일 없음). 휴가 조정 {}건",
                        year, result.added().size(), result.adjustedRequests());
            }
            return result;
        } finally {
            syncLock.unlock();
        }
    }

    /** 12개월 조회 → 날짜별 이름 합치기(isHoliday=Y 만). */
    Map<LocalDate, String> fetchYear(int year) {
        Map<LocalDate, Set<String>> byDate = new TreeMap<>();
        for (int month = 1; month <= 12; month++) {
            for (HolidayApiClient.HolidayItem item : apiClient.fetchMonth(year, month)) {
                if (item.holiday() && item.date().getYear() == year) {
                    byDate.computeIfAbsent(item.date(), d -> new LinkedHashSet<>()).add(item.name());
                }
            }
        }
        Map<LocalDate, String> merged = new TreeMap<>();
        byDate.forEach((date, names) -> merged.put(date, truncate(String.join(", ", names))));
        return merged;
    }

    private SyncResult apply(int year, Map<LocalDate, String> fromApi) {
        Map<LocalDate, Holiday> existing = holidayRepository
                .findByDateBetweenOrderByDateAsc(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)).stream()
                .collect(Collectors.toMap(Holiday::getDate, Function.identity()));

        Map<LocalDate, String> added = new TreeMap<>();
        List<Renamed> renamed = new ArrayList<>();
        fromApi.forEach((date, name) -> {
            Holiday holiday = existing.get(date);
            if (holiday == null) {
                holidayRepository.save(new Holiday(date, name));
                added.put(date, name);
            } else if (!holiday.getName().equals(name)) {
                renamed.add(new Renamed(date, holiday.getName(), name));
                holiday.rename(name);
            }
        });
        List<NamedDate> missing = existing.values().stream()
                .filter(h -> !fromApi.containsKey(h.getDate()))
                .map(h -> new NamedDate(h.getDate(), h.getName()))
                .toList();
        if (!missing.isEmpty()) {
            log.warn("공휴일 API 응답에 없는 기존 날짜(삭제하지 않음) {}년: {}", year, missing);
        }

        HolidayImpactService.ImpactSummary impact = impactService.applyNewHolidays(added);
        return new SyncResult(year,
                added.entrySet().stream().map(e -> new NamedDate(e.getKey(), e.getValue())).toList(),
                renamed, missing, impact.adjustedRequests(), impact.restoredDays());
    }

    private static String truncate(String name) {
        return name.length() <= NAME_MAX_LENGTH ? name : name.substring(0, NAME_MAX_LENGTH);
    }
}
