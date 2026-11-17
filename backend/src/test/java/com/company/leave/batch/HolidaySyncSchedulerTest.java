package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.holiday.HolidaySyncService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/**
 * 공휴일 자동 동기화 작업({@code HolidaySyncScheduler}): 매일 00:10(서울) 올해·내년 공휴일을 다시 받는다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 10장 "자동으로 도는 작업"(임시공휴일도 반영).
 * 실행 결과는 자동화 탭에 남는다. 받지 못한 해가 있으면 사용자가 읽을 수 있는 문구로 실패를 남기고
 * (보안 점검 L23: 예상 못 한 오류 원문은 화면에 내지 않음), 두 해 모두 실패한 경우 문장이 깨지던 것은
 * 오류 분석 L6(41343fd)에서 고쳤다.
 * API 를 쓸 수 없으면 고정 양력 공휴일 8일 중 빠진 날짜를 채운다(docs/decisions/2026-11-12-holiday-airgap-fallback.md,
 * 점검 M3 로 "올해 공휴일 0건일 때만"에서 바뀜): 키가 없어 넣으면 성공, 키가 있는데 API 가 실패해 넣으면 넣은 건수를 적어
 * 실패로 남긴다. 키가 없고 고정 8일이 모두 있으면 "건너뜀"이다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 동기화 스케줄러")
class HolidaySyncSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Mock
    private HolidaySyncService syncService;
    @Mock
    private JobRunRecorder recorder;

    private HolidaySyncScheduler scheduler;

    // 공통 준비: 스케줄러를 만들고, 실행 기록(JobRunRecorder)은 DB 없이 작업 본문만 돌리게 한다.
    @BeforeEach
    void setUp() {
        scheduler = new HolidaySyncScheduler(syncService, recorder);
        recorderRunsJobDirectly();
    }

    /** 실행 기록은 DB 대신 작업만 그대로 실행한다. */
    @SuppressWarnings("unchecked")
    private void recorderRunsJobDirectly() {
        lenient().doAnswer(inv -> ((Supplier<String>) inv.getArgument(1)).get())
                .when(recorder).run(anyString(), any());
    }

    /** 실제 dailySync 에 붙은 @Scheduled 설정(cron·시간대)을 읽는다. */
    private static Scheduled dailySyncSchedule() throws NoSuchMethodException {
        return HolidaySyncScheduler.class.getMethod("dailySync").getAnnotation(Scheduled.class);
    }

    private static ZonedDateTime seoul(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, SEOUL);
    }

    // 서버가 UTC 로 돌아도 한국 날짜 기준 00:10 에 돌아야 한다(시간대를 빼면 09:10 에 돈다).
    @Test
    @DisplayName("동기화는 서울 시간대 기준으로 실행된다")
    void syncRunsInSeoulTimeZone() throws Exception {
        // when & then: 예약 시간대가 Asia/Seoul
        assertThat(dailySyncSchedule().zone()).isEqualTo("Asia/Seoul");
    }

    // 정책 문서의 "매일 00:10" 이 cron 식과 맞는지, 날짜·연도 경계에서도 하루 한 번인지 본다.
    @Test
    @DisplayName("동기화는 매일 0시 10분에 실행된다")
    void syncRunsDailyAt0010() throws Exception {
        // given: 실제 예약 cron 식
        CronExpression cron = CronExpression.parse(dailySyncSchedule().cron());

        // then: 00:09 → 같은 날 00:10, 00:10 직후 → 다음 날 00:10, 12월 31일 → 다음 해 1월 1일 00:10
        assertThat(cron.next(seoul(2026, 3, 5, 0, 9))).isEqualTo(seoul(2026, 3, 5, 0, 10));
        assertThat(cron.next(seoul(2026, 3, 5, 0, 10))).isEqualTo(seoul(2026, 3, 6, 0, 10));
        assertThat(cron.next(seoul(2026, 12, 31, 0, 10))).isEqualTo(seoul(2027, 1, 1, 0, 10));
    }

    // 공휴일 API 키가 없는 설치에서 올해 고정 공휴일이 모두 있으면 할 일이 없다. 매일 실행으로 쌓이지 않게 "건너뜀"으로만 남긴다.
    @Test
    @DisplayName("키가 없고 올해 고정 공휴일이 모두 있으면 동기화를 호출하지 않는다")
    void skipsSyncWithoutApiKey() {
        // given: 공휴일 API 키 없음, 2026년 고정 공휴일 8일이 모두 있음
        when(syncService.isConfigured()).thenReturn(false);
        when(syncService.currentYear()).thenReturn(2026);
        when(syncService.isMissingFixedHolidays(2026)).thenReturn(false);

        // when: 00:10 자동 동기화
        scheduler.dailySync();

        // then: 동기화(고정 공휴일 포함)하지 않고 자동화 탭에 "건너뜀(올해 고정 공휴일은 모두 있음)"
        verify(syncService, never()).syncWithFallback();
        verify(recorder).skipped(JobRunRecorder.HOLIDAY_SYNC, "공휴일 API 키가 없어 건너뜀(올해 고정 공휴일은 모두 있음)");
    }

    // 키가 없어도 새해 1월 1일 00:10 에는 그해 공휴일이 비어 있다. 건너뛰면 1년 내내 공휴일이 근무일로 계산된다(2026-11-12).
    // 설날만 미리 넣어 둔 해도 고정 공휴일이 빠져 있으니 같다(점검 M3: 예전에는 공휴일이 한 건이라도 있으면 건너뛰었다).
    @Test
    @DisplayName("키가 없어도 올해 고정 공휴일이 빠져 있으면 고정 공휴일을 넣는 동기화를 실행한다")
    void runsFallbackWithoutApiKeyWhenFixedHolidaysAreMissing() {
        // given: 키 없음, 2027년 고정 공휴일이 빠져 있음(설날만 있거나 비어 있음), 대체 흐름이 고정 공휴일 8건을 넣음
        when(syncService.isConfigured()).thenReturn(false);
        when(syncService.currentYear()).thenReturn(2027);
        when(syncService.isMissingFixedHolidays(2027)).thenReturn(true);
        when(syncService.syncWithFallback()).thenReturn(
                new HolidaySyncService.AutoSyncResult(2027, false, List.of(), syncResult(2027, 8)));

        // when: 00:10 자동 동기화
        scheduler.dailySync();

        // then: 건너뜀이 아니라 공휴일 동기화 실행으로 기록된다
        verify(syncService, times(1)).syncWithFallback();
        verify(recorder).run(eq(JobRunRecorder.HOLIDAY_SYNC), any());
        verify(recorder, never()).skipped(anyString(), anyString());
    }

    // 키가 있으면 올해·내년을 한 번에 받고, 그 실행을 공휴일 동기화 작업 기록으로 남긴다.
    @Test
    @DisplayName("키가 설정돼 있으면 올해와 내년 동기화를 한 번 호출한다")
    void syncsThisAndNextYearOnceWithApiKey() {
        // given: 키 있음, 2026년 변화 없음·2027년 3건 추가
        when(syncService.isConfigured()).thenReturn(true);
        when(syncService.syncWithFallback()).thenReturn(new HolidaySyncService.AutoSyncResult(
                2026, true, List.of(syncResult(2026, 0), syncResult(2027, 3)), null));

        // when: 00:10 자동 동기화
        scheduler.dailySync();

        // then: 동기화 한 번, 실행 기록은 공휴일 동기화 작업 이름으로
        verify(syncService, times(1)).syncWithFallback();
        verify(recorder).run(eq(JobRunRecorder.HOLIDAY_SYNC), any());
    }

    // 키 없는 설치에서 고정 공휴일을 넣은 것은 정해진 동작이라 성공으로 남기되, 음력이 빠진 것을 문구로 알린다.
    @Test
    @DisplayName("키 없이 고정 공휴일을 넣으면 넣은 건수와 빠진 공휴일 안내를 성공으로 남긴다")
    void recordsFixedHolidaysWithoutApiKeyAsSuccess() {
        // when & then: 키 없음, 2027년 고정 공휴일 8건 → 성공 문구
        assertThat(HolidaySyncScheduler.summary(
                new HolidaySyncService.AutoSyncResult(2027, false, List.of(), syncResult(2027, 8))))
                .isEqualTo("공휴일 API 키 없음 → 2027년 고정 공휴일 8건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐)");
    }

    // 빠진 날짜만 넣으니 8건이 아닐 수 있다. 넣은 날이 없으면(동시에 다른 동기화가 채움 등) "0건 넣음" 대신 건너뜀으로 보여야 한다.
    @Test
    @DisplayName("키 없이 일부만 넣으면 넣은 건수를, 넣은 날이 없으면 건너뜀을 남긴다")
    void recordsPartialFixedInsertCountAndSkipWhenNothingInserted() {
        // when & then: 키 없음, 빠진 3건만 넣음 → 3건 넣음
        assertThat(HolidaySyncScheduler.summary(
                new HolidaySyncService.AutoSyncResult(2027, false, List.of(), syncResult(2027, 3))))
                .isEqualTo("공휴일 API 키 없음 → 2027년 고정 공휴일 3건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐)");
        // when & then: 키 없음, 넣은 날 없음(결과 null) → 고정 공휴일이 모두 있어 건너뜀
        assertThat(HolidaySyncScheduler.summary(
                new HolidaySyncService.AutoSyncResult(2027, false, List.of(), null)))
                .isEqualTo("공휴일 API 키가 없고 2027년 고정 공휴일이 이미 모두 있어 건너뜀");
    }

    // 키가 있는데 API 가 실패한 것은 고장이다. 고정 공휴일을 넣었더라도 실패로 남겨야 인사 담당자가 음력 공휴일이 빠진 것을 안다.
    @Test
    @DisplayName("API 실패로 고정 공휴일을 넣으면 넣은 건수를 적어 실패로 남긴다")
    void recordsFixedHolidaysAfterApiFailureAsFailure() {
        // when & then: 키 있음, 올해·내년 모두 받지 못함, 2027년 고정 8건 → 사용자용 실패 문구
        assertThatThrownBy(() -> HolidaySyncScheduler.summary(
                new HolidaySyncService.AutoSyncResult(2027, true, List.of(), syncResult(2027, 8))))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessage("공휴일 API 실패 → 2027년 고정 공휴일 8건 넣음(설·추석 등 음력 공휴일과 대체공휴일은 빠짐)"
                        + " / 2028년도 받지 못함. 자세한 내용은 서버 로그를 확인하세요.");
    }

    // 자동화 탭에서 해마다 몇 건이 새로 들어왔는지 보이게 한다(휴가 조정이 0건이면 그 부분은 붙지 않음).
    @Test
    @DisplayName("실행 결과는 해마다 추가 변경 건수로 남긴다")
    void recordsAddedAndChangedCountsPerYear() {
        // when & then: 2026년 0건·2027년 3건 추가 → 해마다 "추가 N·변경 N" 을 " / " 로 이은 문구
        assertThat(HolidaySyncScheduler.summary(List.of(syncResult(2026, 0), syncResult(2027, 3))))
                .isEqualTo("2026년 추가 0·변경 0 / 2027년 추가 3·변경 0");
    }

    // 한 해만 받은 것을 성공으로 남기면 내년 공휴일이 빠진 것을 아무도 모른다. 실패로, 어느 해가 됐는지 알려 준다.
    @Test
    @DisplayName("올해나 내년 중 받지 못한 해가 있으면 사용자용 문구로 실패를 남긴다")
    void recordsUserFacingFailureWhenOneYearFails() {
        // BusinessException 이라 자동화 탭에 이 문구가 그대로 보인다(JobRunRecorder#failureMessage)
        // when & then: 2026년 결과만 있음 → "2026년만 성공" 안내로 실패
        assertThatThrownBy(() -> HolidaySyncScheduler.summary(List.of(syncResult(2026, 0))))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessage("올해·내년 중 받지 못한 해가 있습니다(2026년만 성공). 자세한 내용은 서버 로그를 확인하세요.");
    }

    // 두 해 모두 실패한 경우의 문구 경계: 빈 목록으로 "( 만 성공)" 같은 깨진 문장이 나오면 안 된다.
    @Test
    @DisplayName("두 해 모두 받지 못하면 모두 받지 못했다고 남긴다")
    void recordsBothFailedWhenBothYearsFail() {
        // 예전에는 "(만 성공)"으로 문장이 깨졌다(오류 분석 L6)
        // when & then: 받은 해가 하나도 없음 → "모두 받지 못했습니다" 안내로 실패
        assertThatThrownBy(() -> HolidaySyncScheduler.summary(List.of()))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessage("올해·내년 공휴일을 모두 받지 못했습니다. 자세한 내용은 서버 로그를 확인하세요.");
    }

    /** 한 해의 동기화 결과: 1월 1일부터 added 건의 공휴일이 새로 들어왔고 이름 변경·휴가 조정은 없다. */
    private static HolidaySyncService.SyncResult syncResult(int year, int added) {
        List<HolidaySyncService.NamedDate> dates = IntStream.range(0, added)
                .mapToObj(i -> new HolidaySyncService.NamedDate(LocalDate.of(year, 1, 1 + i), "공휴일")).toList();
        return new HolidaySyncService.SyncResult(year, dates, List.of(), List.of(), 0, BigDecimal.ZERO);
    }

    // 스케줄러가 예외를 삼키면 실행 기록이 실패로 남지 않는다. 그대로 올려 JobRunRecorder 가 실패를 기록하게 한다.
    @Test
    @DisplayName("동기화가 예외를 던지면 삼키지 않고 그대로 전파한다")
    void propagatesSyncException() {
        // given: 키 있음, 공휴일 API 장애
        IllegalStateException failure = new IllegalStateException("API 장애");
        when(syncService.isConfigured()).thenReturn(true);
        when(syncService.syncWithFallback()).thenThrow(failure);

        // when & then: 같은 예외가 그대로 밖으로 나옴
        assertThatThrownBy(() -> scheduler.dailySync()).isSameAs(failure);
    }
}
