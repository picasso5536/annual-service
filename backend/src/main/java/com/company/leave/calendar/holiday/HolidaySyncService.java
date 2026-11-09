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
 * 공휴일 API → holidays 테이블 동기화.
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
            int thisYear = LocalDate.now(clock).getYear();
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
