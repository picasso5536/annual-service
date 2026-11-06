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
 * 규칙: API 키가 있고 올해 공휴일이 하나도 없을 때만 올해·내년을 받는다. 결과는 00:10 작업처럼 자동화 탭에 남기고(BUG-L6),
 * 실패해도 기동은 계속한다(다음 00:10 에 다시 시도).
 * 근거: docs/developer/developer-guide.md 9장(공휴일 동기화 › 앱 시작 때).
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

    // 키 없는 개발·테스트 환경에서 매 기동마다 실패 기록이 쌓이거나 DB 를 건드리면 안 된다
    @Test
    @DisplayName("키가 없으면 공휴일 테이블도 보지 않고 건너뛴다")
    void skipsWithoutKeyAndDoesNotReadHolidayTable() {
        // given: API 키 없음
        when(syncService.isConfigured()).thenReturn(false);

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 공휴일 표 조회도, 실행 기록도, 동기화도 없다
        verifyNoInteractions(holidayRepository, jdbc);
        verify(syncService, never()).syncCurrentAndNextYear();
    }

    // 재기동할 때마다 API 를 부르면 호출 한도를 쓰고 기동이 느려진다. 올해 공휴일이 있으면 00:10 작업에 맡긴다
    @Test
    @DisplayName("올해 공휴일이 이미 있으면 동기화하지 않는다")
    void skipsSyncWhenThisYearHolidaysExist() {
        // given: 키 있음, 올해 신정이 이미 저장돼 있다
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31)))
                .thenReturn(List.of(new Holiday(LocalDate.of(thisYear, 1, 1), "신정")));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 동기화도 실행 기록도 없다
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
        when(syncService.syncCurrentAndNextYear()).thenReturn(List.of(result(thisYear), result(thisYear + 1)));

        // when: 기동 작업을 돌린다
        startupSync.run(new DefaultApplicationArguments());

        // then: 올해 1/1~12/31 을 확인하고 두 해를 동기화했으며, 자동화 탭에 "기동 시 동기화: …" 성공으로 남았다
        verify(holidayRepository).findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31));
        verify(syncService).syncCurrentAndNextYear();
        assertThat(lastRecord()).isEqualTo(new Object[] {true,
                "기동 시 동기화: " + thisYear + "년 추가 0·변경 0 / " + (thisYear + 1) + "년 추가 0·변경 0"});
    }

    // 외부 API 가 죽어 있어도 서버는 떠야 한다. 대신 실패를 자동화 탭에 남기고, 두 해 실패 문구가 깨지지 않아야 한다(BUG-L6)
    @Test
    @DisplayName("두 해 모두 받지 못해도 기동은 계속하고 실패로 남긴다")
    void startupContinuesAndRecordsFailureWhenBothYearsFail() {
        // given: 키 있음, 공휴일 표가 비어 있음, 동기화는 한 해도 받지 못했다(빈 결과)
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncCurrentAndNextYear()).thenReturn(List.of());

        // when & then: 기동 작업이 예외 없이 끝난다
        assertThatCode(() -> startupSync.run(new DefaultApplicationArguments())).doesNotThrowAnyException();

        // then: 자동화 탭에는 실패와 "올해·내년 공휴일을 모두 받지 못했습니다…" 문구가 남는다
        assertThat(lastRecord()).isEqualTo(new Object[] {false,
                "실패: 올해·내년 공휴일을 모두 받지 못했습니다. 자세한 내용은 서버 로그를 확인하세요."});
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
