package com.company.leave.calendar.holiday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 서버 기동 때 한 번 도는 공휴일 동기화(HolidayStartupSync)를 검증한다.
 * 규칙: 올해 공휴일이 하나도 없거나, 키가 없는데 올해 고정 양력 공휴일 8일 중 빠진 날짜가 있을 때 돈다(점검 M3, 2026-11-12).
 * 키가 있고 올해 공휴일이 이미 있으면 기동 때마다 API 를 부르지 않는다. 키가 있으면 올해·내년을 API 로 받고, 올해를 받지 못했거나
 * 키가 없으면 올해 고정 양력 공휴일 중 빠진 날짜를 넣는다(2026-11-12). 결과는 00:10 작업처럼 자동화 탭에 남기고(BUG-L6),
 * 실패해도 기동은 계속한다(다음 00:10 에 다시 시도).
 * 근거: docs/developer/developer-reference.html 8-14장(공휴일 동기화 › 기동 시), docs/decisions/2026-11-12-holiday-airgap-fallback.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("기동 시 공휴일 동기화")
class HolidayStartupSyncTest {

    @Mock
    private HolidaySyncService syncService;
    @Mock
    private HolidayRepository holidayRepository;

    /** 실행 기록은 진짜(쓰는 SQL 만 모의 객체로 받는다) */
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private HolidayStartupSync startupSync;
    private final int thisYear = LocalDate.now().getYear();

    // 가짜 동기화 서비스·저장소와, 가짜 JdbcTemplate 에 쓰는 진짜 실행 기록기로 기동 작업을 만든다
    @BeforeEach
    void setUp() {
        startupSync = new HolidayStartupSync(syncService, holidayRepository, new JobRunRecorder(jdbc, null, null, mock(AuditService.class)));
    }

    // 키 없는 개발·테스트 환경에서 매 기동마다 실행 기록이 쌓이면 안 된다. 고정 공휴일 8일이 모두 있으면 할 일이 없다
    @Test
    @DisplayName("키가 없어도 올해 고정 공휴일이 모두 있으면 아무것도 하지 않는다")
    void skipsWithoutKeyWhenAllFixedHolidaysExist() {
        // given: 키 없음, 올해 고정 공휴일 8일과 설날이 이미 저장돼 있다
        when(syncService.isConfigured()).thenReturn(false);
        List<Holiday> saved = new ArrayList<>(FixedHolidays.of(thisYear).entrySet().stream()
                .map(e -> new Holiday(e.getKey(), e.getValue())).toList());
        saved.add(new Holiday(LocalDate.of(thisYear, 2, 10), "설날"));
        when(holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31))).thenReturn(saved);

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 동기화(고정 공휴일 포함)도 실행 기록도 없다
        verify(syncService, never()).syncWithFallback();
        verifyNoInteractions(jdbc);
    }

    // 2026-11-12 점검 M3: 폐쇄망 운영자가 설날만 psql 로 넣어 두면, 예전에는 "올해 공휴일 있음"으로 건너뛰어 신정·광복절 등이
    // 근무일로 계산됐다. 키가 없으면 API 를 부르지 않으니 기동 때 바로 빠진 고정 공휴일을 채운다
    @Test
    @DisplayName("키가 없고 올해 설날만 있으면 기동 때 고정 공휴일을 채운다")
    void fillsFixedHolidaysWithoutKeyWhenOnlyLunarNewYearExists() {
        // given: 키 없음, 올해 설날만 있음, 대체 흐름이 빠진 고정 공휴일 8건을 넣는다
        when(syncService.isConfigured()).thenReturn(false);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31)))
                .thenReturn(List.of(new Holiday(LocalDate.of(thisYear, 2, 10), "설날")));
        when(syncService.syncWithFallback()).thenReturn(
                new HolidaySyncService.AutoSyncResult(thisYear, false, List.of(), fixedResult(thisYear)));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 대체 흐름을 한 번 돌렸고 자동화 탭에 "기동 시 동기화: 공휴일 API 키 없음 → … 8건 넣음" 성공으로 남는다
        verify(syncService).syncWithFallback();
        assertThat(lastRecord()).isEqualTo(new Object[] {true,
                "기동 시 동기화: 공휴일 API 키 없음 → " + thisYear
                        + "년 고정 공휴일 8건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐)"});
    }

    // 재기동할 때마다 API 를 부르면 호출 한도를 쓰고 기동이 느려진다. 키가 있고 올해 공휴일이 있으면 고정 공휴일이 빠져 있어도
    // API 도 고정 공휴일도 00:10 작업에 맡긴다(그때 API 가 실패하면 빠진 고정 공휴일을 채운다)
    @Test
    @DisplayName("키가 있고 올해 공휴일이 이미 있으면 API 동기화도 고정 공휴일도 하지 않는다")
    void skipsSyncWhenThisYearHolidaysExist() {
        // given: 키 있음, 올해 신정만 저장돼 있다(다른 고정 공휴일은 빠져 있음)
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31)))
                .thenReturn(List.of(new Holiday(LocalDate.of(thisYear, 1, 1), "신정")));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: API 동기화·고정 공휴일 모두 없고 실행 기록도 없다
        verify(syncService, never()).syncWithFallback();
        verify(syncService, never()).syncCurrentAndNextYear();
        verifyNoInteractions(jdbc);
    }

    /** 처음 설치한 서버는 공휴일이 비어 있어 휴가 일수가 틀리게 계산된다. 기동 때 바로 받고, 예전에는 없던 자동화 탭 기록을 남긴다(BUG-L6). */
    @Test
    @DisplayName("키가 있고 올해 공휴일이 하나도 없으면 올해와 내년을 동기화하고 자동화 탭에 남긴다")
    void syncsThisAndNextYearWhenNoHolidaysAndRecordsRun() {
        // given: 키 있음, 공휴일 표가 비어 있음, 동기화는 두 해 모두 성공(변경 없음)
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncWithFallback()).thenReturn(new HolidaySyncService.AutoSyncResult(
                thisYear, true, List.of(result(thisYear), result(thisYear + 1)), null));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 올해 1/1~12/31 을 확인하고 두 해를 동기화했으며, 자동화 탭에 "기동 시 동기화: …" 성공으로 남았다
        verify(holidayRepository).findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31));
        verify(syncService).syncWithFallback();
        assertThat(lastRecord()).isEqualTo(new Object[] {true,
                "기동 시 동기화: " + thisYear + "년 추가 0·변경 0 / " + (thisYear + 1) + "년 추가 0·변경 0"});
    }

    // 외부 API 가 죽어 있어도(폐쇄망) 서버는 떠야 한다. 고정 공휴일을 넣었더라도 API 실패는 자동화 탭에 실패로 남긴다(BUG-L6, 2026-11-12)
    @Test
    @DisplayName("두 해 모두 받지 못하면 고정 공휴일을 넣은 뒤 기동은 계속하고 실패로 남긴다")
    void startupContinuesAndRecordsFailureWhenBothYearsFail() {
        // given: 키 있음, 공휴일 표가 비어 있음, API 는 두 해 모두 실패해 올해 고정 공휴일 8건을 넣었다
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncWithFallback()).thenReturn(
                new HolidaySyncService.AutoSyncResult(thisYear, true, List.of(), fixedResult(thisYear)));

        // when & then: 기동 작업이 예외 없이 끝난다
        assertThatCode(() -> startupSync.run(new DefaultApplicationArguments())).doesNotThrowAnyException();

        // then: 자동화 탭에는 실패와 "공휴일 API 실패 → 올해 고정 공휴일 8건 넣음…" 문구가 남는다
        assertThat(lastRecord()).isEqualTo(new Object[] {false,
                "실패: 공휴일 API 실패 → " + thisYear + "년 고정 공휴일 8건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐) / "
                        + (thisYear + 1) + "년도 받지 못함. 자세한 내용은 서버 로그를 확인하세요."});
    }

    // 키 없는 로컬 개발·폐쇄망 설치도 기동하자마자 공휴일이 있어야 휴가 일수가 맞다. 예전 2026년 하드코딩 시드를 대신한다(2026-11-12)
    @Test
    @DisplayName("키가 없고 올해 공휴일이 하나도 없으면 고정 공휴일을 넣고 성공으로 남긴다")
    void insertsFixedHolidaysWithoutKeyAndRecordsSuccess() {
        // given: 키 없음, 공휴일 표가 비어 있음, 대체 흐름이 올해 고정 공휴일 8건을 넣는다
        when(syncService.isConfigured()).thenReturn(false);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncWithFallback()).thenReturn(
                new HolidaySyncService.AutoSyncResult(thisYear, false, List.of(), fixedResult(thisYear)));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 자동화 탭에 "기동 시 동기화: 공휴일 API 키 없음 → 올해 고정 공휴일 8건 넣음…" 성공으로 남는다
        assertThat(lastRecord()).isEqualTo(new Object[] {true,
                "기동 시 동기화: 공휴일 API 키 없음 → " + thisYear
                        + "년 고정 공휴일 8건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐)"});
    }

    // 고정 공휴일 8건을 넣은 한 해의 결과
    private static HolidaySyncService.SyncResult fixedResult(int year) {
        return new HolidaySyncService.SyncResult(year,
                FixedHolidays.of(year).entrySet().stream()
                        .map(e -> new HolidaySyncService.NamedDate(e.getKey(), e.getValue())).toList(),
                List.of(), List.of(), 0, BigDecimal.ZERO);
    }

    /** 마지막으로 저장한 실행 기록의 성공 여부·문구 */
    private Object[] lastRecord() {
        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).update(any(String.class), eq(JobRunRecorder.HOLIDAY_SYNC),
                any(Timestamp.class), args.capture(), args.capture(), args.capture());
        List<Object> all = args.getAllValues();
        return new Object[] {all.get(all.size() - 2), all.get(all.size() - 1)};
    }

    // 변경이 하나도 없는 한 해 동기화 결과
    private static HolidaySyncService.SyncResult result(int year) {
        return new HolidaySyncService.SyncResult(year, List.of(), List.of(), List.of(), 0, BigDecimal.ZERO);
    }
}
