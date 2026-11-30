package com.company.leave.calendar.holiday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.HolidayImpactService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 공휴일 API → holidays 표 동기화(HolidaySyncService)를 검증한다.
 * 규칙: 12개월을 모두 받아야 저장한다(부분 저장 금지), 같은 날 공휴일은 이름을 합쳐 한 행, API 에 없는 기존 날짜는 지우지 않는다,
 * 새로 추가된 날짜만 휴가 재계산에 넘겨 같은 동기화를 여러 번 돌려도 두 번 환원되지 않는다, 동기화는 한 번에 하나만(수동은 409, BUG-L6).
 * 근거: docs/developer/developer-reference.html 8-14장(공휴일 동기화), HolidaySyncService 클래스 주석.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 동기화")
class HolidaySyncServiceTest {

    private static final int YEAR = 2025;

    @Mock
    private HolidayApiClient apiClient;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private HolidayImpactService impactService;
    @Mock
    private PlatformTransactionManager transactionManager;

    /** holidays 테이블 대역(저장한 행이 다음 조회에 보이도록). */
    private final List<Holiday> table = new ArrayList<>();
    private HolidaySyncService service;

    // 키는 설정됨, 2025년 모든 달은 기본으로 빈 응답, 저장소는 위 목록(table)에 읽고 쓰며, 휴가 재계산은 조정 0건을 돌려준다
    @BeforeEach
    void setUp() {
        service = new HolidaySyncService(apiClient, holidayRepository, impactService, transactionManager);
        lenient().when(apiClient.isConfigured()).thenReturn(true);
        lenient().when(apiClient.fetchMonth(eq(YEAR), anyInt())).thenReturn(List.of());
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenAnswer(inv -> List.copyOf(table));
        lenient().when(holidayRepository.save(any(Holiday.class))).thenAnswer(inv -> {
            table.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        lenient().when(impactService.applyNewHolidays(anyMap()))
                .thenReturn(new HolidayImpactService.ImpactSummary(0, BigDecimal.ZERO));
    }

    // holiday_date 는 UNIQUE 라 같은 날 두 행을 넣으면 동기화 전체가 실패한다(2025-05-05 어린이날·부처님오신날이 실제 사례)
    @Test
    @DisplayName("같은 날짜의 공휴일 두 개는 이름을 합쳐 한 행으로 저장한다")
    void mergesTwoHolidaysOnSameDateIntoOneRow() {
        // given: 5월 응답에 같은 날짜 공휴일 두 건
        when(apiClient.fetchMonth(YEAR, 5)).thenReturn(List.of(
                item(LocalDate.of(2025, 5, 5), "어린이날"),
                item(LocalDate.of(2025, 5, 5), "부처님오신날")));

        // when: 2025년을 동기화한다
        HolidaySyncService.SyncResult result = service.sync(YEAR);

        // then: 한 행 "어린이날, 부처님오신날"로 저장되고 추가 한 건으로 센다
        assertThat(table).singleElement().satisfies(h -> {
            assertThat(h.getDate()).isEqualTo(LocalDate.of(2025, 5, 5));
            assertThat(h.getName()).isEqualTo("어린이날, 부처님오신날");
        });
        assertThat(result.added()).hasSize(1);
    }

    // 일부 달만 저장되면 나머지 달 공휴일이 빠진 채 휴가가 계산된다. 받기는 트랜잭션 밖에서 모두 끝나야 한다
    @Test
    @DisplayName("열두 달 중 한 달이라도 실패하면 DB를 건드리지 않는다")
    void leavesDbUntouchedWhenAnyMonthFails() {
        // given: 1월은 성공, 7월 호출은 실패
        when(apiClient.fetchMonth(YEAR, 1)).thenReturn(List.of(item(LocalDate.of(2025, 1, 1), "신정")));
        when(apiClient.fetchMonth(YEAR, 7)).thenThrow(new HolidayApiException("7월 호출 실패"));

        // when & then: 공휴일 API 예외가 그대로 나온다
        assertThatThrownBy(() -> service.sync(YEAR)).isInstanceOf(HolidayApiException.class);

        // then: 저장도, 휴가 재계산도, 트랜잭션 시작도 없다
        verify(holidayRepository, never()).save(any());
        verifyNoInteractions(impactService, transactionManager);
    }

    /** 매일 00:10 에 같은 해를 다시 받는다. 이미 넣은 날짜를 또 "새 공휴일"로 보면 같은 휴가를 두 번 환원한다(개발 문서 9장). */
    @Test
    @DisplayName("두 번 연속 실행하면 두 번째는 추가가 없고 휴가 재계산 대상도 없다")
    void secondConsecutiveRunAddsNothingAndRecalculatesNothing() {
        // given: 3월에 공휴일 두 건
        when(apiClient.fetchMonth(YEAR, 3)).thenReturn(List.of(
                item(LocalDate.of(2025, 3, 1), "삼일절"), item(LocalDate.of(2025, 3, 3), "대체공휴일(삼일절)")));

        // when: 같은 해를 두 번 연속 동기화한다
        HolidaySyncService.SyncResult first = service.sync(YEAR);
        HolidaySyncService.SyncResult second = service.sync(YEAR);

        // then: 첫 번째만 두 건 추가, 표에는 두 행뿐, 두 번째 휴가 재계산에는 빈 목록을 넘겼다
        assertThat(first.added()).hasSize(2);
        assertThat(second.added()).isEmpty();
        assertThat(table).hasSize(2);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<LocalDate, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(impactService, org.mockito.Mockito.times(2)).applyNewHolidays(captor.capture());
        assertThat(captor.getAllValues().get(1)).isEmpty();
    }

    // 이미 있던 신정까지 넘기면 신정에 걸친 휴가를 다시 환원해 잔액이 늘어난다
    @Test
    @DisplayName("새로 추가된 날짜만 휴가 재계산에 넘긴다")
    void recalculatesLeaveOnlyForNewlyAddedDates() {
        // given: 신정은 이미 저장돼 있고, API 에는 신정과 새 임시공휴일(6/3)이 있다
        table.add(new Holiday(LocalDate.of(2025, 1, 1), "신정"));
        when(apiClient.fetchMonth(YEAR, 1)).thenReturn(List.of(item(LocalDate.of(2025, 1, 1), "신정")));
        when(apiClient.fetchMonth(YEAR, 6)).thenReturn(List.of(item(LocalDate.of(2025, 6, 3), "임시공휴일")));

        // when: 동기화한다
        service.sync(YEAR);

        // then: 휴가 재계산에는 6/3 임시공휴일만 넘긴다
        verify(impactService).applyNewHolidays(Map.of(LocalDate.of(2025, 6, 3), "임시공휴일"));
    }

    // 이름만 바뀐 날은 쉬는 날이 늘지 않았으니 휴가 재계산 대상(추가)이 아니다
    @Test
    @DisplayName("이름이 바뀐 날짜는 이름만 갱신한다")
    void updatesOnlyNameForRenamedDate() {
        // given: 3/3 이 "삼일절 대체공휴일"로 저장돼 있고, API 는 "대체공휴일(삼일절)"로 준다
        table.add(new Holiday(LocalDate.of(2025, 3, 3), "삼일절 대체공휴일"));
        when(apiClient.fetchMonth(YEAR, 3)).thenReturn(List.of(item(LocalDate.of(2025, 3, 3), "대체공휴일(삼일절)")));

        // when: 동기화한다
        HolidaySyncService.SyncResult result = service.sync(YEAR);

        // then: 행은 하나 그대로 이름만 바뀌고, 결과에는 이름 변경(이전 이름)으로 남으며 추가는 없다
        assertThat(table).singleElement().extracting(Holiday::getName).isEqualTo("대체공휴일(삼일절)");
        assertThat(result.renamed()).singleElement()
                .extracting(HolidaySyncService.Renamed::before).isEqualTo("삼일절 대체공휴일");
        assertThat(result.added()).isEmpty();
    }

    // 회사가 따로 넣은 휴일(창립기념일 등)이 API 에 없다고 지워지면 그날 휴가 일수가 다시 늘어난다
    @Test
    @DisplayName("API 응답에 없는 기존 날짜는 지우지 않고 결과에만 알린다")
    void reportsButKeepsExistingDatesMissingFromApi() {
        // given: API 에 없는 "회사 창립기념일"(12/31)이 저장돼 있고, API 는 모든 달 빈 응답
        table.add(new Holiday(LocalDate.of(2025, 12, 31), "회사 창립기념일"));

        // when: 동기화한다
        HolidaySyncService.SyncResult result = service.sync(YEAR);

        // then: 행은 남아 있고 결과의 "API 에 없는 날짜"로만 알린다
        assertThat(table).hasSize(1);
        assertThat(result.missingInApi()).extracting(HolidaySyncService.NamedDate::name)
                .containsExactly("회사 창립기념일");
    }

    // 쉬지 않는 기념일(제헌절)을 넣으면 그날 휴가가 0일로 계산되고, 다른 해 날짜는 그 해 동기화에서 다룬다
    @Test
    @DisplayName("공휴일이 아닌 특일과 다른 해 날짜는 저장하지 않는다")
    void skipsNonHolidaySpecialDaysAndOtherYears() {
        // given: 7월 응답에 공휴일 아닌 제헌절과 2026년 날짜가 섞여 있다
        when(apiClient.fetchMonth(YEAR, 7)).thenReturn(List.of(
                new HolidayApiClient.HolidayItem(LocalDate.of(2025, 7, 17), "제헌절", false),
                item(LocalDate.of(2026, 1, 1), "다른 해")));

        // when: 2025년을 동기화한다
        service.sync(YEAR);

        // then: 아무것도 저장하지 않는다
        assertThat(table).isEmpty();
    }

    // 키 없이 부르면 의미 없는 호출 12번이 모두 실패한다. 미리 막고 이유를 알린다
    @Test
    @DisplayName("키가 없으면 API를 부르지 않고 예외를 던진다")
    void throwsWithoutCallingApiWhenKeyMissing() {
        // given: 키 미설정
        when(apiClient.isConfigured()).thenReturn(false);

        // when & then: 공휴일 API 예외
        assertThatThrownBy(() -> service.sync(YEAR)).isInstanceOf(HolidayApiException.class);

        // then: API 는 한 번도 부르지 않았다
        verify(apiClient, never()).fetchMonth(anyInt(), anyInt());
    }

    // holidays.name 은 60자 컬럼이라 넘치면 저장이 실패해 동기화 전체가 되돌아간다
    @Test
    @DisplayName("합친 이름이 60자를 넘으면 컬럼 길이에 맞춰 자른다")
    void truncatesMergedNameOver60Chars() {
        // given: 같은 날 40자 이름 두 개(합치면 82자)
        when(apiClient.fetchMonth(YEAR, 9)).thenReturn(List.of(
                item(LocalDate.of(2025, 9, 1), "가".repeat(40)),
                item(LocalDate.of(2025, 9, 1), "나".repeat(40))));

        // when: 동기화한다
        service.sync(YEAR);

        // then: 앞에서부터 60자로 잘라 저장한다
        assertThat(table).singleElement().extracting(Holiday::getName).asString()
                .hasSize(HolidaySyncService.NAME_MAX_LENGTH)
                .startsWith("가".repeat(40) + ", ");
    }

    // API 가 같은 항목을 중복으로 줄 때 "개천절, 개천절"처럼 보이면 안 된다
    @Test
    @DisplayName("같은 날짜에 같은 이름이 두 번 오면 한 번만 쓴다")
    void writesDuplicateNameOnSameDateOnce() {
        // given: 같은 날짜·같은 이름 두 건
        when(apiClient.fetchMonth(YEAR, 10)).thenReturn(List.of(
                item(LocalDate.of(2025, 10, 3), "개천절"), item(LocalDate.of(2025, 10, 3), "개천절")));

        // when: 동기화한다
        service.sync(YEAR);

        // then: "개천절" 한 번만
        assertThat(table).singleElement().extracting(Holiday::getName).isEqualTo("개천절");
    }

    // 수동 동기화 화면과 자동화 탭은 결과의 연도·추가 목록·조정된 휴가 수·환원 일수를 보여 준다
    @Test
    @DisplayName("결과에 연도와 휴가 조정 요약을 담는다")
    void resultIncludesYearAndLeaveAdjustmentSummary() {
        // given: 새 대체공휴일 한 건, 휴가 재계산은 휴가 3건 조정·2.5일 환원
        when(apiClient.fetchMonth(YEAR, 5)).thenReturn(List.of(item(LocalDate.of(2025, 5, 6), "대체공휴일")));
        when(impactService.applyNewHolidays(anyMap()))
                .thenReturn(new HolidayImpactService.ImpactSummary(3, new BigDecimal("2.5")));

        // when: 동기화한다
        HolidaySyncService.SyncResult result = service.sync(YEAR);

        // then: 연도·추가 목록·조정 3건·환원 2.5일이 결과에 담긴다
        assertThat(result.year()).isEqualTo(YEAR);
        assertThat(result.added()).containsExactly(
                new HolidaySyncService.NamedDate(LocalDate.of(2025, 5, 6), "대체공휴일"));
        assertThat(result.adjustedRequests()).isEqualTo(3);
        assertThat(result.restoredDays()).isEqualByComparingTo("2.5");
    }

    // 00:10 작업은 올해·내년을 함께 받는다. 한 해 실패로 다른 해까지 못 받으면 연말에 내년 공휴일이 비어 있게 된다
    @Test
    @DisplayName("올해 동기화가 실패해도 내년 동기화는 진행한다")
    void syncsNextYearEvenIfThisYearFails() {
        // given: 올해 호출은 모두 실패, 내년 호출은 빈 응답
        int thisYear = LocalDate.now().getYear();
        when(apiClient.fetchMonth(eq(thisYear), anyInt())).thenThrow(new HolidayApiException("올해 실패"));
        when(apiClient.fetchMonth(eq(thisYear + 1), anyInt())).thenReturn(List.of());

        // when: 올해·내년 동기화
        List<HolidaySyncService.SyncResult> results = service.syncCurrentAndNextYear();

        // then: 결과에는 내년만 있고, 내년 12월까지 받았다
        assertThat(results).extracting(HolidaySyncService.SyncResult::year).containsExactly(thisYear + 1);
        verify(apiClient).fetchMonth(thisYear + 1, 12);
    }

    /**
     * 수동 동기화가 00:10 작업과 겹치면 같은 날짜를 함께 넣다 충돌하고 휴가 조정이 엇갈렸다(BUG-L6).
     * 수동은 기다리지 않고 409 로 알려야 관리자 화면이 멈추지 않는다. 실제로 다른 스레드에서 동기화를 붙잡아 둔다.
     */
    @Test
    @DisplayName("동기화가 돌고 있으면 수동 동기화는 기다리지 않고 409로 안내한다")
    void manualSyncReturns409WithoutWaitingWhenSyncRunning() throws Exception {
        // given: 00:10 작업이 API 를 받는 도중(1월 응답을 기다리게 해 둔다)
        CountDownLatch downloading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(apiClient.fetchMonth(YEAR, 1)).thenAnswer(inv -> {
            downloading.countDown();
            release.await(5, TimeUnit.SECONDS);
            return List.of();
        });
        CompletableFuture<HolidaySyncService.SyncResult> autoSync = CompletableFuture.supplyAsync(() -> service.sync(YEAR));
        assertThat(downloading.await(5, TimeUnit.SECONDS)).isTrue();

        // when & then: 그 사이 수동 동기화는 CONFLICT(409)와 "이미 실행 중" 문구
        assertThatThrownBy(() -> service.syncManually(YEAR))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo(HolidaySyncService.ALREADY_RUNNING);
                });

        // then: 붙잡아 둔 자동 동기화는 풀어 주면 정상으로 끝난다
        release.countDown();
        assertThat(autoSync.get(5, TimeUnit.SECONDS).year()).isEqualTo(YEAR);
        verify(apiClient).fetchMonth(YEAR, 1); // 수동 동기화는 API 를 부르지 않았다
    }

    // 잠금을 잡은 수동 동기화가 안에서 sync 를 부를 때 같은 잠금에 스스로 막히지 않는지(재진입) 본다
    @Test
    @DisplayName("아무것도 돌고 있지 않으면 수동 동기화는 바로 한다")
    void manualSyncRunsImmediatelyWhenIdle() {
        // given: 6월에 새 임시공휴일
        when(apiClient.fetchMonth(YEAR, 6)).thenReturn(List.of(item(LocalDate.of(2025, 6, 3), "임시공휴일")));

        // when & then: 수동 동기화가 바로 끝나 한 건 추가
        assertThat(service.syncManually(YEAR).added()).hasSize(1);
    }

    // 공휴일(isHoliday=Y)인 API 항목 하나
    private static HolidayApiClient.HolidayItem item(LocalDate date, String name) {
        return new HolidayApiClient.HolidayItem(date, name, true);
    }
}
