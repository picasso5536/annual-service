package com.company.leave.calendar.holiday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.leave.HolidayImpactService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 공휴일 API 를 쓸 수 없을 때의 대체 흐름(HolidaySyncService#syncWithFallback)을 검증한다. 매일 00:10 작업과 기동 시 동기화가 쓴다.
 * 규칙: 키가 있으면 API 를 먼저 시도하고, 올해를 받지 못했거나 키가 없으면 날짜가 고정된 양력 공휴일
 * 8일(신정·삼일절·어린이날·현충일·광복절·개천절·한글날·크리스마스) 중 빠진 날짜를 채운다. 올해 다른 공휴일(설날 등)이
 * 있어도 채운다(2026-11-12 점검 M3). 음력·대체공휴일·임시공휴일은 넣지 않는다.
 * 연도는 실행 시점의 서울 날짜로 정하고, 이미 있는 날짜는 다시 넣거나 이름을 바꾸지 않는다. 넣은 날짜가 없으면 "넣지 않음"(null)으로 돌려준다.
 * 대체값을 넣은 해도 나중에 API 가 되면 빠진 공휴일이 더해진다.
 * 근거: docs/decisions/2026-11-12-holiday-airgap-fallback.md, docs/operations/DEPLOY.md 10-3(폐쇄망 공휴일),
 * docs/decisions/2026-11-12-fable-review.md M3(review 브랜치).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 API 대체(고정 양력 공휴일)")
class HolidaySyncFallbackTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Mock
    private HolidayApiClient apiClient;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private HolidayImpactService impactService;
    @Mock
    private PlatformTransactionManager transactionManager;

    /** holidays 표 대역(저장한 행이 다음 조회에 보이고, 조회는 날짜 범위로 거른다). */
    private final List<Holiday> table = new ArrayList<>();

    // 저장소는 위 목록(table)에 읽고 쓰며, 휴가 재계산은 조정 0건을 돌려준다
    @BeforeEach
    void setUp() {
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(0);
            LocalDate to = inv.getArgument(1);
            return table.stream().filter(h -> !h.getDate().isBefore(from) && !h.getDate().isAfter(to)).toList();
        });
        lenient().when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> {
            table.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        lenient().when(impactService.applyNewHolidays(anyMap()))
                .thenReturn(new HolidayImpactService.ImpactSummary(0, BigDecimal.ZERO));
    }

    /** 서울 시각 기준 고정 시계로 만든 동기화 서비스. */
    private HolidaySyncService serviceAt(int year, int month, int day, int hour, int minute) {
        Clock clock = Clock.fixed(ZonedDateTime.of(year, month, day, hour, minute, 0, 0, SEOUL).toInstant(), SEOUL);
        return new HolidaySyncService(apiClient, holidayRepository, impactService, transactionManager, clock);
    }

    // 폐쇄망 핵심 사례: 키가 있어 예전 하드코딩 시드가 들어가지 않았고, API 도 막혀 공휴일이 0개 → 공휴일을 근무일로 쳐서 연차가 더 빠졌다
    @Test
    @DisplayName("키가 있는데 API 가 실패하면 올해 고정 공휴일 8건을 넣는다")
    void insertsEightFixedHolidaysWhenApiFailsWithKey() {
        // given: 2026-11-12, 키 있음, API 는 연결하지 못함, 공휴일 표가 비어 있음
        HolidaySyncService service = serviceAt(2026, 11, 12, 9, 0);
        when(apiClient.isConfigured()).thenReturn(true);
        when(apiClient.fetchMonth(anyInt(), anyInt())).thenThrow(new HolidayApiException("연결하지 못함"));

        // when: 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: API 로 받은 해는 없고, 2026년 고정 공휴일 8건이 이름과 함께 들어갔다
        assertThat(result.apiResults()).isEmpty();
        assertThat(result.fixed().added()).hasSize(8);
        assertThat(table).extracting(Holiday::getDate, Holiday::getName).containsExactly(
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 1, 1), "신정"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 3, 1), "삼일절"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 5, 5), "어린이날"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 6, 6), "현충일"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 8, 15), "광복절"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 10, 3), "개천절"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 10, 9), "한글날"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 12, 25), "크리스마스"));
    }

    // 키 없는 로컬 개발·폐쇄망 설치도 같은 흐름을 탄다. 키가 없으면 API 를 부르지 않는다
    @Test
    @DisplayName("키가 없으면 API 를 부르지 않고 고정 공휴일 8건을 넣는다")
    void insertsFixedHolidaysWithoutCallingApiWhenNoKey() {
        // given: 2026-11-12, 키 없음, 공휴일 표가 비어 있음
        HolidaySyncService service = serviceAt(2026, 11, 12, 9, 0);
        when(apiClient.isConfigured()).thenReturn(false);

        // when: 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: API 호출 없이 8건, 결과는 "키 없음"으로 표시된다
        verify(apiClient, never()).fetchMonth(anyInt(), anyInt());
        assertThat(result.apiConfigured()).isFalse();
        assertThat(table).hasSize(8);
    }

    // 2026-11-12 점검 M3: 배포 문서대로 설날만 psql 로 미리 넣어 두면, 예전에는 "올해 공휴일 있음"으로 고정값을 건너뛰어
    // 신정·광복절 등에 낸 연차가 1일씩 차감됐다. 설날은 그대로 두고 고정 8일을 채워야 한다
    @Test
    @DisplayName("설날만 있는 해에 API 가 실패하면 고정 공휴일 8건을 채우고 설날은 그대로 둔다")
    void fillsFixedHolidaysWhenOnlyLunarNewYearExistsAndApiFails() {
        // given: 2026-11-12, 키 있음, API 실패, 운영자가 미리 넣은 2026년 설날만 있음
        HolidaySyncService service = serviceAt(2026, 11, 12, 9, 0);
        table.add(new Holiday(LocalDate.of(2026, 2, 17), "설날"));
        when(apiClient.isConfigured()).thenReturn(true);
        when(apiClient.fetchMonth(anyInt(), anyInt())).thenThrow(new HolidayApiException("연결하지 못함"));

        // when: 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: 고정 공휴일 8건이 새로 들어갔고, 설날은 이름 그대로 남아 모두 9건이다
        assertThat(result.fixed().added()).hasSize(8);
        assertThat(table).hasSize(9);
        assertThat(table).filteredOn(h -> h.getDate().equals(LocalDate.of(2026, 2, 17)))
                .extracting(Holiday::getName).containsExactly("설날");
    }

    // 고정 8일이 다 있으면 넣을 것이 없다. 이때 "0건 넣음"으로 보이면 매일 대체값을 넣은 것처럼 읽힌다
    @Test
    @DisplayName("고정 공휴일 8일이 모두 있으면 API 가 실패해도 아무것도 넣지 않고 넣지 않은 것으로 돌려준다")
    void insertsNothingWhenAllFixedHolidaysExist() {
        // given: 2026-11-12, 키 있음, API 실패, 2026년 고정 공휴일 8일이 이미 있음
        HolidaySyncService service = serviceAt(2026, 11, 12, 9, 0);
        FixedHolidays.of(2026).forEach((date, name) -> table.add(new Holiday(date, name)));
        when(apiClient.isConfigured()).thenReturn(true);
        when(apiClient.fetchMonth(anyInt(), anyInt())).thenThrow(new HolidayApiException("연결하지 못함"));

        // when: 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: 고정 공휴일 결과는 없음(null), 표는 8건 그대로, 휴가 재계산도 부르지 않았다
        assertThat(result.fixed()).isNull();
        assertThat(table).hasSize(8);
        verify(impactService, never()).applyNewHolidays(anyMap());
        assertThat(service.isMissingFixedHolidays(2026)).isFalse();
    }

    // 키 없는 폐쇄망에서 일부 날짜만 있는 경우(예: 신정·크리스마스만 손으로 넣음). 빠진 6일만 넣고 있는 날짜는 건드리지 않는다
    @Test
    @DisplayName("키가 없고 고정 공휴일이 일부만 있으면 빠진 날짜만 넣는다")
    void fillsOnlyMissingFixedHolidaysWithoutKey() {
        // given: 2027-03-01, 키 없음, 2027년 신정("1월1일")·크리스마스("기독탄신일")와 설날만 있음
        HolidaySyncService service = serviceAt(2027, 3, 1, 9, 0);
        table.add(new Holiday(LocalDate.of(2027, 1, 1), "1월1일"));
        table.add(new Holiday(LocalDate.of(2027, 2, 7), "설날"));
        table.add(new Holiday(LocalDate.of(2027, 12, 25), "기독탄신일"));
        when(apiClient.isConfigured()).thenReturn(false);
        assertThat(service.isMissingFixedHolidays(2027)).isTrue();

        // when: 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: 빠진 6일만 들어갔고, 원래 있던 세 행은 이름 그대로다. 이제 빠진 고정 공휴일은 없다
        assertThat(result.fixed().added()).extracting(HolidaySyncService.NamedDate::date)
                .hasSize(6)
                .doesNotContain(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 25));
        assertThat(table).hasSize(9);
        assertThat(table).filteredOn(h -> h.getDate().getMonthValue() == 1 || h.getDate().getMonthValue() == 12)
                .extracting(Holiday::getName).containsExactlyInAnyOrder("1월1일", "기독탄신일");
        assertThat(service.isMissingFixedHolidays(2027)).isFalse();
    }

    // 연도 경계: 1월 1일 00:10(서울)은 UTC 로 아직 12월 31일이다. 서버 시간대로 계산하면 지난해를 채우고 새해는 비어 있다
    @Test
    @DisplayName("새해 1월 1일 00:10 에는 그해 고정 공휴일을 넣는다")
    void insertsNewYearFixedHolidaysAtJanuaryFirst0010() {
        // given: 시계는 2027-01-01 00:10(서울), 키 없음, 2026년 공휴일만 있음
        HolidaySyncService service = serviceAt(2027, 1, 1, 0, 10);
        table.add(new Holiday(LocalDate.of(2026, 12, 25), "크리스마스"));
        when(apiClient.isConfigured()).thenReturn(false);

        // when: 00:10 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: 2027년 기준으로 8건이 들어갔다(신정 2027-01-01 ~ 크리스마스 2027-12-25)
        assertThat(result.year()).isEqualTo(2027);
        assertThat(result.fixed().added()).extracting(HolidaySyncService.NamedDate::date)
                .hasSize(8)
                .allMatch(d -> d.getYear() == 2027)
                .contains(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 25));
    }

    // 같은 날짜를 두 번 넣으면 holiday_date UNIQUE 에 걸려 전체가 실패한다. 있는 날짜는 이름도 바꾸지 않는다
    @Test
    @DisplayName("고정 공휴일 중 이미 있는 날짜는 다시 넣지 않고 이름도 바꾸지 않는다")
    void skipsExistingDatesWhenInsertingFixedHolidays() {
        // given: 2027년 1월 1일("1월1일", API 이름)과 12월 25일("기독탄신일")이 이미 있음
        HolidaySyncService service = serviceAt(2027, 3, 1, 9, 0);
        table.add(new Holiday(LocalDate.of(2027, 1, 1), "1월1일"));
        table.add(new Holiday(LocalDate.of(2027, 12, 25), "기독탄신일"));

        // when: 2027년 고정 공휴일 넣기
        HolidaySyncService.SyncResult result = service.insertFixedHolidays(2027);

        // then: 나머지 6건만 추가, 기존 두 행은 이름 그대로, 휴가 재계산에는 새 6건만 넘긴다
        assertThat(result.added()).hasSize(6);
        assertThat(table).hasSize(8);
        assertThat(table).filteredOn(h -> h.getDate().equals(LocalDate.of(2027, 1, 1)))
                .extracting(Holiday::getName).containsExactly("1월1일");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<LocalDate, String>> passed = ArgumentCaptor.forClass(Map.class);
        verify(impactService).applyNewHolidays(passed.capture());
        assertThat(passed.getValue()).hasSize(6).doesNotContainKeys(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 25));
    }

    // 대체값은 임시방편이다. 나중에 API 가 되면 빠졌던 설날 등이 더해지고 이름은 API 값으로 바뀌어야 한다
    @Test
    @DisplayName("고정 공휴일을 넣은 해도 나중에 API 가 되면 빠진 공휴일이 더해진다")
    void laterApiSyncAddsMissingHolidaysToFallbackYear() {
        // given: 2027년은 키 없이 고정 공휴일 8건만 들어가 있음
        HolidaySyncService service = serviceAt(2027, 1, 1, 0, 10);
        when(apiClient.isConfigured()).thenReturn(false);
        service.syncWithFallback();
        // given: 이제 API 가 된다. 2월에 설날, 1월에 신정(API 이름 "1월1일")
        when(apiClient.isConfigured()).thenReturn(true);
        lenient().when(apiClient.fetchMonth(anyInt(), anyInt())).thenReturn(List.of());
        when(apiClient.fetchMonth(2027, 1)).thenReturn(List.of(
                new HolidayApiClient.HolidayItem(LocalDate.of(2027, 1, 1), "1월1일", true)));
        when(apiClient.fetchMonth(2027, 2)).thenReturn(List.of(
                new HolidayApiClient.HolidayItem(LocalDate.of(2027, 2, 7), "설날", true)));

        // when: 다음 날 00:10 자동 동기화
        HolidaySyncService.AutoSyncResult result = service.syncWithFallback();

        // then: 2027년을 API 로 받아 설날이 추가되고 신정 이름이 바뀌었으며, 대체값은 다시 넣지 않았다
        HolidaySyncService.SyncResult year2027 = result.apiResults().get(0);
        assertThat(year2027.added()).extracting(HolidaySyncService.NamedDate::date)
                .containsExactly(LocalDate.of(2027, 2, 7));
        assertThat(year2027.renamed()).extracting(HolidaySyncService.Renamed::after).containsExactly("1월1일");
        assertThat(result.fixed()).isNull();
        assertThat(table).filteredOn(h -> h.getDate().getYear() == 2027).hasSize(9);
    }
}
