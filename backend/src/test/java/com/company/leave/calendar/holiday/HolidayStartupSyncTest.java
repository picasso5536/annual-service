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

import com.company.leave.batch.JobRunRecorder;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
@DisplayName("기동 시 공휴일 동기화")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class HolidayStartupSyncTest {

    @Mock
    private HolidaySyncService syncService;
    @Mock
    private HolidayRepository holidayRepository;

    /** 실행 기록은 진짜(쓰는 SQL 만 모의 객체로 받는다) */
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private HolidayStartupSync startupSync;
    private final int thisYear = LocalDate.now().getYear();

    @BeforeEach
    void setUp() {
        startupSync = new HolidayStartupSync(syncService, holidayRepository, new JobRunRecorder(jdbc));
    }

    @Test
    void 키가_없으면_공휴일_테이블도_보지_않고_건너뛴다() {
        when(syncService.isConfigured()).thenReturn(false);

        startupSync.run(new DefaultApplicationArguments());

        verifyNoInteractions(holidayRepository, jdbc);
        verify(syncService, never()).syncCurrentAndNextYear();
    }

    @Test
    void 올해_공휴일이_이미_있으면_동기화하지_않는다() {
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31)))
                .thenReturn(List.of(new Holiday(LocalDate.of(thisYear, 1, 1), "신정")));

        startupSync.run(new DefaultApplicationArguments());

        verify(syncService, never()).syncCurrentAndNextYear();
        verifyNoInteractions(jdbc);
    }

    @Test
    void 키가_있고_올해_공휴일이_하나도_없으면_올해와_내년을_동기화하고_자동화_탭에_남긴다() {
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncCurrentAndNextYear()).thenReturn(List.of(결과(thisYear), 결과(thisYear + 1)));

        startupSync.run(new DefaultApplicationArguments());

        verify(holidayRepository).findByDateBetweenOrderByDateAsc(
                LocalDate.of(thisYear, 1, 1), LocalDate.of(thisYear, 12, 31));
        verify(syncService).syncCurrentAndNextYear();
        assertThat(마지막_기록()).isEqualTo(new Object[] {true,
                "기동 시 동기화: " + thisYear + "년 추가 0·변경 0 / " + (thisYear + 1) + "년 추가 0·변경 0"});
    }

    @Test
    void 두_해_모두_받지_못해도_기동은_계속하고_실패로_남긴다() {
        when(syncService.isConfigured()).thenReturn(true);
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        when(syncService.syncCurrentAndNextYear()).thenReturn(List.of());

        assertThatCode(() -> startupSync.run(new DefaultApplicationArguments())).doesNotThrowAnyException();

        assertThat(마지막_기록()).isEqualTo(new Object[] {false,
                "실패: 올해·내년 공휴일을 모두 받지 못했습니다. 자세한 내용은 서버 로그를 확인하세요."});
    }

    /** 마지막으로 저장한 실행 기록의 성공 여부·문구 */
    private Object[] 마지막_기록() {
        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).update(any(String.class), eq(JobRunRecorder.HOLIDAY_SYNC),
                any(Timestamp.class), args.capture(), args.capture(), args.capture());
        List<Object> all = args.getAllValues();
        return new Object[] {all.get(all.size() - 2), all.get(all.size() - 1)};
    }

    private static HolidaySyncService.SyncResult 결과(int year) {
        return new HolidaySyncService.SyncResult(year, List.of(), List.of(), List.of(), 0, BigDecimal.ZERO);
    }
}
