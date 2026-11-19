package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 연차 부여 배치와 입사일 기준 기간. 입사 기념일이 지나 새 기간이 시작되면 지난 기간에 남은 연차는 모두 소멸하고
 * (이월 없음, 2026-10-20 결정), 당겨쓴 연차(마이너스)만 새 기간에서 갚는다.
 * 직원은 4년 10일 전에 입사해 지금 기간이 열흘 전에 시작됐다(근속 4년 → 16일).
 * "오늘"은 서비스·기간 계산기·테스트 모두 같은 고정 시계({@link TestClock#CLOCK}, 2026-10-21 한국 시각)로 센다.
 * 예전에는 테스트가 시스템 시간대의 LocalDate.now() 로, 서비스는 한국 시계로 세어 자정 무렵·연말에 경계가 어긋날 수 있었다.
 *
 * <p>지키는 규칙(출처):
 * - 기간·부여 일수: docs/policy/policy-overview.md 1장(기산일)·2장(부여).
 * - 지난 기간 소멸, 결재 대기 몫 남기기: 3장(소멸), docs/decisions/2026-10-20-no-carryover.md, 보안 점검 L4(docs/decisions/2026-10-14-security-review.md).
 * - 당겨쓴 연차 갚기: 3장, docs/decisions/2026-10-13-negative-leave-repayment.md.
 * - 직원별 커밋과 부분 실패 알림, 부여끼리 겹치면 409: 2026-10-21 오류 분석 M5(같은 잔액 행을 함께 고치다 500 이 났다).
 * - 부여 연도 범위(전 직원 2000년~올해, 개별은 입사 첫 기간부터): 보안 점검 L21.
 * - "오늘"과 "올해"는 주입한 시계의 한국 날짜로 정한다(afe97f3 Clock 주입).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 부여와 입사일 기준 기간")
class LeaveGrantServicePeriodTest {

    // 서비스와 테스트가 함께 쓰는 고정 "오늘"(2026-10-21 수)
    private static final LocalDate today = LocalDate.now(TestClock.CLOCK);
    // 4년 10일 전 입사(2022-10-11): 지금 기간은 열흘 전 입사 기념일에 시작했고 근속 4년이라 16일
    private static final LocalDate joinDate = today.minusYears(4).minusDays(10);
    private static final LeavePeriodCalculator PERIODS = periodCalculatorAt(TestClock.CLOCK);

    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private PlatformTransactionManager transactionManager;

    private LeaveGrantService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new TreeMap<>();
    private Employee testEmployee;
    private int currentPeriod;

    // 공통 준비: 기본 정책(입사일 기준), 재직 직원 홍길동(id 10) 한 명, 결재 대기 0일, 잔액은 연도별로 메모리에 보관
    @BeforeEach
    void setUp() {
        service = new LeaveGrantService(employeeRepository, balanceRepository, balanceService, PERIODS,
                policyService, requestRepository, transactionManager, TestClock.CLOCK);
        testEmployee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").hireDate(joinDate).build();
        ReflectionTestUtils.setField(testEmployee, "id", 10L);
        currentPeriod = PERIODS.currentYear(joinDate, policy);

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(testEmployee));
        lenient().when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(List.of(testEmployee));
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt()))
                .thenAnswer(inv -> balanceOf(inv.<Integer>getArgument(1)));
        lenient().when(balanceRepository.findByEmployeeIdAndYear(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
        lenient().when(balanceRepository.findByEmployeeIdOrderByYearDesc(anyLong()))
                .thenAnswer(inv -> balances.values().stream()
                        .sorted(Comparator.comparingInt(LeaveBalance::getYear).reversed()).toList());
    }

    // 매일 배치의 기본: 입사 기념일로 근속을 세어 지금 기간 일수를 정한다(1년 15일, 3년부터 2년마다 1일 추가).
    @Test
    @DisplayName("매일 배치는 지금 기간을 입사 기념일 기준 근속으로 부여한다")
    void dailyBatchGrantsCurrentPeriodByServiceYearsFromHireAnniversary() {
        // when: 매일 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 지금 기간은 입사 연도 + 4, 근속 4년이라 16일 부여
        assertThat(currentPeriod).isEqualTo(joinDate.getYear() + 4);
        assertThat(balanceOf(currentPeriod).getGranted()).isEqualByComparingTo("16");
    }

    // 이월 없음의 기본 경우: 지난 기간 잔여는 새 기간으로 넘어가지 않고 소멸한다.
    @Test
    @DisplayName("기념일이 지나 새 기간이 시작되면 지난 기간 잔여가 소멸한다")
    void previousRemainderExpiresWhenNewPeriodStartsAfterAnniversary() {
        // given: 지난 기간 16일 중 10일 사용(잔여 6일)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "10");

        // when: 새 기간이 열흘 전에 시작한 상태에서 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 잔여 6일 모두 소멸, 지금 기간 이월은 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("6");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
    }

    // 경계: 기산일 당일(오늘이 입사 기념일)에 바로 지난 기간이 정리돼야 한다(이월 제거 L4 때 추가).
    @Test
    @DisplayName("기산일 당일에 새 기간이 시작되면 지난 기간에 남은 연차가 모두 소멸한다")
    void allPreviousRemainderExpiresWhenNewPeriodStartsOnStartDate() {
        // given: 오늘이 입사 4주년, 지난 기간 15일 중 9일 사용(잔여 6일)
        setHireDate(today.minusYears(4)); // 오늘이 입사 기념일
        int newPeriod = PERIODS.currentYear(testEmployee.getHireDate(), policy);
        LeaveBalance previousBalance = balanceWithUsed(newPeriod - 1, "15", "9");

        // when: 기산일 당일 부여 배치
        service.grantCurrentPeriods();

        // then: 6일 소멸, 새 기간은 이월 없이 새로 부여한 일수 그대로
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("6");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(balanceOf(newPeriod).getCarriedOver()).isZero();
        assertThat(balanceOf(newPeriod).remaining()).isEqualByComparingTo(balanceOf(newPeriod).getGranted());
    }

    // 경계의 반대쪽: 기산일 전날은 아직 지금 기간이라 다음 기간을 만들거나 지금 잔여를 소멸하면 안 된다.
    @Test
    @DisplayName("기산일 전날에는 지금 기간에 남은 연차가 소멸하지 않는다")
    void currentRemainderDoesNotExpireOnDayBeforeStartDate() {
        // given: 내일이 입사 기념일, 지금 기간 9일 사용
        setHireDate(today.plusDays(1).minusYears(4)); // 내일이 입사 기념일
        int period = PERIODS.currentYear(testEmployee.getHireDate(), policy);
        LeaveBalance currentBalance = balanceWithUsed(period, "15", "9");

        // when: 기산일 전날 부여 배치
        service.grantCurrentPeriods();

        // then: 다음 기간 잔액 행이 생기지 않고, 지금 기간 잔여는 소멸 없이 (부여 − 9일)
        assertThat(balances).doesNotContainKey(period + 1);
        assertThat(currentBalance.getExpired()).isZero();
        assertThat(currentBalance.remaining()).isEqualByComparingTo(currentBalance.getGranted().subtract(new BigDecimal("9")));
    }

    // 일반 포상(2026-10-23 사용자 결정 6): 더한 기간의 기산일까지 쓸 수 있고, 기간이 끝나면 남은 연차와 함께 소멸한다(이월 없음).
    @Test
    @DisplayName("기산일 당일에 지난 기간에 더한 포상도 남은 연차와 함께 소멸한다")
    void previousAwardExpiresWithRemainderOnStartDate() {
        // given: 오늘이 입사 4주년, 지난 기간 부여 15일·포상 2일 중 9일 사용(잔여 8일)
        setHireDate(today.minusYears(4));
        int newPeriod = PERIODS.currentYear(testEmployee.getHireDate(), policy);
        LeaveBalance previousBalance = balanceWithUsed(newPeriod - 1, "15", "9");
        previousBalance.addAwarded(new BigDecimal("2"));

        // when: 기산일 당일 부여 배치
        service.grantCurrentPeriods();

        // then: 포상까지 8일 모두 소멸, 새 기간으로 넘어가지 않음, 매일 부여가 포상 기록(awarded)은 덮어쓰지 않음
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("8");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(previousBalance.getAwarded()).isEqualByComparingTo("2");
        assertThat(balanceOf(newPeriod).getCarriedOver()).isZero();
    }

    // 경계의 반대쪽: 기산일 전날까지는 포상을 쓸 수 있다. 매일 부여가 granted 를 다시 계산해도 포상은 그대로 남는다.
    @Test
    @DisplayName("기산일 전날에는 지금 기간에 더한 포상이 소멸하지 않고 매일 부여가 덮어쓰지 않는다")
    void currentAwardNeitherExpiresNorIsOverwrittenByDailyGrantBeforeStartDate() {
        // given: 내일이 입사 기념일, 지금 기간에 포상 3일
        setHireDate(today.plusDays(1).minusYears(4));
        int period = PERIODS.currentYear(testEmployee.getHireDate(), policy);
        LeaveBalance currentBalance = balanceWithUsed(period, "15", "0");
        currentBalance.addAwarded(new BigDecimal("3"));

        // when: 기산일 전날 부여 배치(지금 기간 부여 일수를 다시 계산)
        service.grantCurrentPeriods();

        // then: 소멸 없음, 포상 3일 그대로, 잔여 = 부여 + 3
        assertThat(currentBalance.getExpired()).isZero();
        assertThat(currentBalance.getAwarded()).isEqualByComparingTo("3");
        assertThat(currentBalance.remaining()).isEqualByComparingTo(currentBalance.getGranted().add(new BigDecimal("3")));
    }

    // 회계연도 기준도 같은 소멸 규칙: 오늘(고정 10-21)을 회계 시작일로 두어 시작일 당일 경계를 본다.
    @Test
    @DisplayName("회계연도 기준에서도 회계 시작일이 지나면 지난 기간에 남은 연차가 모두 소멸한다")
    void fiscalYearBasisAlsoExpiresPreviousRemainderAfterFiscalStart() {
        // given: 회계연도 기준, 오늘이 회계 시작일, 지난 회계연도 15일 중 12일 사용(잔여 3일)
        ReflectionTestUtils.setField(policy, "grantBasis", com.company.leave.policy.domain.GrantBasis.FISCAL_YEAR);
        ReflectionTestUtils.setField(policy, "fiscalStartMonth", today.getMonthValue());
        ReflectionTestUtils.setField(policy, "fiscalStartDay", today.getDayOfMonth()); // 오늘 새 회계연도 시작
        int fiscalPeriod = PERIODS.currentYear(joinDate, policy);
        assertThat(fiscalPeriod).isEqualTo(today.getYear());
        LeaveBalance previousBalance = balanceWithUsed(fiscalPeriod - 1, "15", "12");

        // when: 회계 시작일 당일 부여 배치
        service.grantCurrentPeriods();

        // then: 잔여 3일 소멸, 이월 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("3");
        assertThat(balanceOf(fiscalPeriod).getCarriedOver()).isZero();
    }

    // 배치는 매일 다시 돈다: 이미 소멸한 몫은 잔여에 없으니 두 번 소멸하면 안 된다.
    @Test
    @DisplayName("배치를 다시 돌려도 소멸이 두 번 되지 않는다")
    void rerunningBatchDoesNotExpireTwice() {
        // given: 지난 기간 16일 중 9일 사용(잔여 7일)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "9");

        // when: 같은 날 배치를 두 번 실행
        service.grantCurrentPeriods();
        service.grantCurrentPeriods();

        // then: 소멸은 7일 한 번뿐, 잔여 0, 이월 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("7");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
    }

    // 이월 기능을 없앤 뒤(보안 점검 L4) 예전 데이터 정리: 남아 있던 양수 이월은 0으로 되돌리고 그 몫은 지난 기간에서 소멸.
    @Test
    @DisplayName("예전에 이월을 허용하던 때 넘어온 양수 이월은 0으로 정리되고 지난 기간에 남겨 둔 몫은 소멸한다")
    void legacyPositiveCarryOverResetsToZeroAndPreviousKeptShareExpires() {
        // given: 예전 규칙으로 이월 5일이 넘어와 있던 상태 — 지난 기간 잔여 5(= 지금 기간 carriedOver 5), 나머지 2일은 이미 소멸
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "9");
        previousBalance.expire(new BigDecimal("2"));
        balanceOf(currentPeriod).setCarriedOver(new BigDecimal("5"));

        // when: 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 이월 0으로 정리돼 지금 기간은 16일, 지난 기간 잔여 5일도 소멸해 소멸 합계 7일
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("16");
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("7");
        assertThat(previousBalance.remaining()).isZero();
    }

    // 서버가 오래 꺼져 있었거나 취소로 연차가 돌아온 경우: 바로 전 기간보다 더 오래된 기간의 잔여도 남기지 않는다.
    @Test
    @DisplayName("그보다 오래된 기간에 남은 연차도 소멸한다")
    void remainderOfOlderPeriodsAlsoExpires() {
        // given: 세 기간 전 15일 중 3일 사용(잔여 12일)
        LeaveBalance oldBalance = balanceWithUsed(currentPeriod - 3, "15", "3");

        // when: 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 12일 모두 소멸
        assertThat(oldBalance.getExpired()).isEqualByComparingTo("12");
    }

    // 기산일 뒤 지난 기간 휴가가 취소되면 연차가 돌아와 잔여가 생긴다. 다음 배치에서 소멸해야 한다(정책 3장).
    @Test
    @DisplayName("지난 휴가가 취소돼 돌아온 연차는 다음 배치에서 다시 소멸한다")
    void leaveRestoredByCancellingPastLeaveExpiresAgainOnNextBatch() {
        // given: 지난 기간 16일을 다 쓰고 배치가 한 번 돈 상태(소멸할 것 없음)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "16");
        service.grantCurrentPeriods();

        // when: 지난 기간 휴가 2일이 취소된 뒤 다음 배치 실행
        previousBalance.restoreUsed(new BigDecimal("2")); // 지난 기간 휴가 취소
        service.grantCurrentPeriods();

        // then: 돌아온 2일은 소멸, 새 기간으로 이월되지 않음
        assertThat(previousBalance.remaining()).isZero();
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("2");
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
    }

    // 한 번 소멸한 뒤에 취소로 돌아온 연차도 이월되지 않고 소멸에 더해진다.
    @Test
    @DisplayName("남은 연차를 소멸한 뒤 지난 기간 휴가가 취소돼 돌아온 연차도 이월되지 않고 소멸한다")
    void leaveRestoredAfterExpiryIsNotCarriedOverButExpires() {
        // given: 지난 기간 16일 중 13일 사용, 첫 배치에서 남은 3일 소멸
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "13");
        service.grantCurrentPeriods();
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("3");

        // when: 기념일 전 휴가 4일이 기산일 뒤에 취소되고 다음 배치 실행
        previousBalance.restoreUsed(new BigDecimal("4")); // 기념일 전 휴가가 기산일 뒤에 취소돼 4일이 돌아옴
        service.grantCurrentPeriods();

        // then: 소멸 3 + 4 = 7일, 지난 기간 잔여 0, 새 기간은 16일 그대로
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("7");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("16");
    }

    // 기산일 전 날짜로 결재 대기 중인 신청은 기산일 뒤 승인될 수 있어 그 몫은 소멸하지 않고 남겨 둔다(정책 3장).
    @Test
    @DisplayName("기념일 전 날짜로 결재 대기 중인 신청의 몫은 소멸하지 않고 남겨 둔다")
    void keepsShareOfPendingRequestDatedBeforeAnniversary() {
        // given: 지난 기간 16일 중 13일 사용(잔여 3일), 그 기간 날짜 1일이 결재 대기인 채 새 기간 시작(예: 3/13 신청, 3/14 기산일)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "13");
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod - 1)).thenReturn(new BigDecimal("1"));

        // when: 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 잔여 3일 중 결재 대기 1일을 뺀 2일만 소멸, 1일은 남김
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("2");
        assertThat(previousBalance.remaining()).isEqualByComparingTo("1"); // 기산일 뒤에 승인돼도 잔여가 있다
    }

    // 남겨 둔 결재 대기 몫은 반려되면 남길 이유가 없으니 다음 배치에서 소멸한다.
    @Test
    @DisplayName("결재 대기가 반려되면 남겨 둔 몫은 다음 배치에서 소멸한다")
    void keptShareExpiresOnNextBatchWhenPendingIsRejected() {
        // given: 잔여 3일 중 결재 대기 1일을 남기고 첫 배치(2일 소멸)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "13");
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod - 1)).thenReturn(new BigDecimal("1"));
        service.grantCurrentPeriods();

        // when: 그 신청이 반려돼 결재 대기 0일이 된 뒤 다음 배치
        when(requestRepository.sumPendingDeductedDays(eq(10L), eq(currentPeriod - 1))).thenReturn(BigDecimal.ZERO);
        service.grantCurrentPeriods();

        // then: 남겨 둔 1일도 소멸해 합계 3일, 잔여 0
        assertThat(previousBalance.remaining()).isZero();
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("3");
    }

    // 남겨 둔 몫이 기산일 뒤에 승인되면 지난 기간에서 쓰이고, 새 기간으로 넘어가거나 두 번 소멸하지 않는다.
    @Test
    @DisplayName("결재 대기 몫은 남겼다가 기산일 뒤에 승인되면 그대로 쓰이고 새 기간으로 넘어가지 않는다")
    void keptPendingShareIsUsedWhenApprovedAfterStartDateAndNotCarriedOver() {
        // given: 지난 기간 16일 중 9일 사용(잔여 7일), 그중 1일이 결재 대기
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "9");
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod - 1)).thenReturn(new BigDecimal("1"));

        // when: 첫 배치
        service.grantCurrentPeriods();
        // then: 7일 중 6일 소멸, 대기 몫 1일 남김, 이월 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("6"); // 7 중 결재 대기 1 제외 6 소멸
        assertThat(previousBalance.remaining()).isEqualByComparingTo("1");
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();

        // when: 기산일 뒤 그 1일이 승인돼 사용으로 잡히고 다음 배치
        previousBalance.addUsed(new BigDecimal("1")); // 기산일 뒤에 승인
        when(requestRepository.sumPendingDeductedDays(eq(10L), eq(currentPeriod - 1))).thenReturn(BigDecimal.ZERO);
        service.grantCurrentPeriods();

        // then: 소멸은 6일 그대로, 잔여 0, 이월 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("6");
        assertThat(previousBalance.remaining()).isZero();
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
    }

    // --- 당겨쓴 연차(마이너스 잔여) 갚기 ---

    // 마이너스 갚기 기본: 지난 기간 -2일은 새 기간 이월에 -2로 넣어 갚는다(2026-10-13 마이너스 연차 갚기 결정).
    @Test
    @DisplayName("기념일에 지난 기간에 당겨쓴 연차는 새 기간 이월에 음수로 넘어가 잔여가 줄어든다")
    void borrowedLeaveCarriesOverAsNegativeAndReducesNewRemainder() {
        // given: 지난 기간 16일 부여에 18일 사용(잔여 -2일)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "18"); // -2

        // when: 새 기간 부여 배치
        service.grantCurrentPeriods();

        // then: 지금 기간 이월 -2, 잔여 16 - 2 = 14일, 지난 기간 기록은 -2 그대로이고 소멸 없음
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-2");
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("14");
        assertThat(previousBalance.remaining()).as("지난 기간 기록은 그대로").isEqualByComparingTo("-2");
        assertThat(previousBalance.getExpired()).isZero();
    }

    // 지난 기간 음수 기록은 그대로 두고 이월을 매번 덮어쓰므로, 매일 다시 돌아도 두 번 빠지면 안 된다.
    @Test
    @DisplayName("배치를 여러 번 돌려도 당겨쓴 연차는 한 번만 빠진다")
    void borrowedLeaveIsDeductedOnlyOnceAcrossRepeatedBatches() {
        // given: 지난 기간 2일 당겨씀
        balanceWithUsed(currentPeriod - 1, "16", "18");

        // when: 배치를 두 번 실행
        service.grantCurrentPeriods();
        service.grantCurrentPeriods();

        // then: 이월 -2, 잔여 14일(한 번만 뺌)
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-2");
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("14");
    }

    // 마이너스 허용 정책을 나중에 꺼도 이미 당겨쓴 연차는 항상 갚는다(정책 3장).
    @Test
    @DisplayName("마이너스 연차 허용을 꺼도 이미 당겨쓴 연차는 갚는다")
    void repaysBorrowedLeaveEvenWhenNegativeLeaveIsDisabled() {
        // given: 마이너스 연차 허용 끔, 지난 기간 2일 당겨씀
        ReflectionTestUtils.setField(policy, "allowNegative", false);
        balanceWithUsed(currentPeriod - 1, "16", "18");

        // when: 부여 배치
        service.grantCurrentPeriods();

        // then: 그래도 이월 -2로 갚음
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-2");
    }

    // 이월 -2를 넘긴 뒤 지난 기간 휴가가 취소돼 잔여가 양수가 되면, 갚기를 거두고 남는 양수 몫은 소멸한다.
    @Test
    @DisplayName("기산일 뒤 지난 기간 휴가가 취소돼 잔여가 양수가 되면 갚을 것이 없어지고 남은 몫은 소멸한다")
    void cancelAfterStartDateMakingRemainderPositiveClearsRepaymentAndExpiresRest() {
        // given: 지난 기간 -2일, 첫 배치에서 이월 -2로 넘어감
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "18"); // -2
        service.grantCurrentPeriods();
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-2");

        // when: 지난 기간 3일 휴가 취소(잔여 +1) 뒤 다음 배치
        previousBalance.restoreUsed(new BigDecimal("3")); // 3일 휴가 취소 → 지난 기간 잔여 +1
        service.grantCurrentPeriods();

        // then: 이월 0, 새 기간 16일 그대로, 지난 기간 +1일은 소멸
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("16");
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("1");
        assertThat(previousBalance.remaining()).isZero();
    }

    // 경계: 취소로 지난 기간 잔여가 딱 0이 되면 갚을 것도 소멸할 것도 없다.
    @Test
    @DisplayName("지난 기간 휴가가 취소돼 잔여가 0이 되면 이월도 0으로 돌아간다")
    void carryOverReturnsToZeroWhenCancelMakesPreviousRemainderZero() {
        // given: 지난 기간 -2일, 첫 배치에서 이월 -2
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "18");
        service.grantCurrentPeriods();

        // when: 지난 기간 2일 휴가 취소(잔여 0) 뒤 다음 배치
        previousBalance.restoreUsed(new BigDecimal("2"));
        service.grantCurrentPeriods();

        // then: 이월 0, 새 기간 16일 그대로
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
        assertThat(balanceOf(currentPeriod).remaining()).isEqualByComparingTo("16");
    }

    // 갚을지는 승인된 사용만으로 정한다: 결재 대기는 승인된 뒤 다음 배치에서 반영(정책 3장).
    @Test
    @DisplayName("결재 대기는 갚을 몫에 넣지 않고 승인된 뒤 다음 배치에서 갚는다")
    void pendingIsNotRepaidUntilApprovedAndNextBatchRuns() {
        // given: 지난 기간 잔여 1일 + 결재 대기 3일 — 승인된 것만 보면 아직 갚을 것이 없다(대기 몫은 남겨 둔다)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "15");
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod - 1)).thenReturn(new BigDecimal("3"));
        // when: 첫 배치
        service.grantCurrentPeriods();
        // then: 이월 0, 잔여 1일은 결재 대기 몫이라 소멸하지 않음
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isZero();
        assertThat(previousBalance.remaining()).isEqualByComparingTo("1");

        // when: 기산일 뒤 대기 3일이 승인돼 잔여 -2가 된 뒤 다음 배치
        previousBalance.addUsed(new BigDecimal("3")); // 기산일 뒤에 승인 → 잔여 -2(음수면 결재 대기는 보지 않는다)
        service.grantCurrentPeriods();

        // then: 이제 -2를 새 기간 이월로 갚음
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-2");
    }

    // 지난 기간이 이미 그 전 빚(이월 -2)을 갚던 중이면, 새로 더 당겨쓴 만큼만 다음 기간으로 넘긴다.
    @Test
    @DisplayName("이월받은 연차를 다 쓰고 더 당겨쓰면 그만큼만 다음 기간에서 갚는다")
    void repaysOnlyBorrowedBeyondCarriedOverInNextPeriod() {
        // given: 지난 기간도 그 전에 당겨쓴 2일을 갚은 상태(이월 -2)에서 16일 부여·15일 사용 → 잔여 -1(다시 1일을 당겨씀)
        LeaveBalance previousBalance = balanceWithUsed(currentPeriod - 1, "16", "15");
        previousBalance.setCarriedOver(new BigDecimal("-2"));

        // when: 새 기간 부여 배치
        service.grantCurrentPeriods();

        // then: 지금 기간 이월은 -1(이미 갚은 2일을 또 빼지 않음)
        assertThat(previousBalance.remaining()).isEqualByComparingTo("-1");
        assertThat(balanceOf(currentPeriod).getCarriedOver()).isEqualByComparingTo("-1");
    }

    // 회계연도 기준에서도 회계 시작일을 넘을 때 당겨쓴 연차가 같은 방식으로 넘어간다.
    // 시계를 회계 시작일 전날 밤과 시작일 0시에 맞춰 경계 양쪽을 본다.
    @Test
    @DisplayName("회계연도 기준에서도 회계 시작일 경계에서 당겨쓴 연차가 넘어간다")
    void fiscalYearBasisAlsoCarriesBorrowedLeaveAcrossFiscalStart() {
        // given: 회계연도 기준(기본 시작일 1월 1일), 2026 회계연도 16일 부여(배치가 다시 계산해도 같은 값)에 18일 사용(잔여 -2일)
        ReflectionTestUtils.setField(policy, "grantBasis", com.company.leave.policy.domain.GrantBasis.FISCAL_YEAR);
        balanceWithUsed(2026, "16", "18");
        // given: 회계 시작일 전날 23:59(2026-12-31)와 시작일 0시(2027-01-01), 둘 다 한국 시각
        Clock eveClock = Clock.fixed(Instant.parse("2026-12-31T14:59:00Z"), ZoneId.of("Asia/Seoul"));
        Clock startMidnightClock = Clock.fixed(Instant.parse("2026-12-31T15:00:00Z"), ZoneId.of("Asia/Seoul"));
        assertThat(periodCalculatorAt(eveClock).currentYear(joinDate, policy)).isEqualTo(2026);
        assertThat(periodCalculatorAt(startMidnightClock).currentYear(joinDate, policy)).isEqualTo(2027);

        // when: 전날 밤 부여 배치
        grantServiceAt(eveClock).grantCurrentPeriods();
        // then: 아직 2026 회계연도라 2027 잔액 행이 없고 당겨쓴 -2일은 2026 잔여 그대로(16일 다시 부여)
        assertThat(balances).doesNotContainKey(2027);
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("16");
        assertThat(balanceOf(2026).remaining()).isEqualByComparingTo("-2");

        // when: 회계 시작일 0시 부여 배치
        grantServiceAt(startMidnightClock).grantCurrentPeriods();

        // then: 2027 회계연도 이월 -2(새 회계연도에서 갚는다)
        assertThat(balanceOf(2027).getCarriedOver()).isEqualByComparingTo("-2");
    }

    // 매일 배치는 직원마다 따로 커밋한다: 한 명의 실패(잔액 충돌 등)가 다른 직원 부여를 되돌리지 않고 실패자를 알린다.
    // 문구는 자동화 실행 기록(암호화하지 않는 표)과 서버 로그에 남으므로 이름 대신 직원 번호를 쓴다(2026-10-30).
    @Test
    @DisplayName("한 명이 실패해도 다른 직원은 부여되고 실패를 알린다")
    void grantsOthersAndReportsFailureWhenOneEmployeeFails() {
        // given: 김실패(id 11)는 잔액을 읽다 오류가 나고 홍길동은 정상
        Employee otherEmployee = Employee.builder().email("other@company.com").passwordHash("h").name("김실패").hireDate(joinDate).build();
        ReflectionTestUtils.setField(otherEmployee, "id", 11L);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(otherEmployee, testEmployee));
        when(balanceService.getOrCreate(eq(11L), anyInt())).thenThrow(new IllegalStateException("잔액 충돌"));

        // when & then: 배치는 끝까지 돈 뒤 "1명 부여, 1명 실패(직원 #11)" 부분 실패로 알림(이름은 응답용 목록에만)
        assertThatThrownBy(() -> service.grantCurrentPeriods())
                .isInstanceOfSatisfying(LeaveGrantService.PartialFailure.class, ex -> {
                    assertThat(ex.granted()).isEqualTo(1);
                    assertThat(ex.failed()).containsExactly("김실패");
                })
                .hasMessage("연차 부여: 1명 부여, 1명 실패(직원 #11)");

        // then: 홍길동은 16일 정상 부여
        assertThat(balanceOf(currentPeriod).getGranted()).isEqualByComparingTo("16");
    }

    // 관리자의 연도 지정 전 직원 부여도 매일 배치처럼 직원별로 커밋하고 실패자를 알린다(오류 분석 M5: 화면에는 200 + 실패 목록).
    @Test
    @DisplayName("연도를 정한 전 직원 부여도 한 명이 실패하면 나머지는 부여하고 실패한 직원을 알린다")
    void yearGrantForAllAlsoGrantsOthersAndReportsFailedEmployee() {
        // given: 김실패(id 11)는 잔액을 읽다 오류가 나고 홍길동은 정상
        Employee otherEmployee = Employee.builder().email("other@company.com").passwordHash("h").name("김실패").hireDate(joinDate).build();
        ReflectionTestUtils.setField(otherEmployee, "id", 11L);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(otherEmployee, testEmployee));
        when(balanceService.getOrCreate(eq(11L), anyInt())).thenThrow(new IllegalStateException("잔액 충돌"));

        // when & then: 지금 기간 연도로 전 직원 부여 → 1명 부여, 김실패 실패
        assertThatThrownBy(() -> service.grantAll(currentPeriod))
                .isInstanceOfSatisfying(LeaveGrantService.PartialFailure.class, ex -> {
                    assertThat(ex.granted()).isEqualTo(1);
                    assertThat(ex.failed()).containsExactly("김실패");
                });

        // then: 홍길동은 16일 정상 부여
        assertThat(balanceOf(currentPeriod).getGranted()).isEqualByComparingTo("16");
    }

    // 오류 분석 M5: 부여가 겹쳐 같은 잔액 행을 함께 고치다 500 이 났다. 수동 실행은 기다리지 않고 바로 409 로 안내한다.
    @Test
    @DisplayName("부여가 돌고 있으면 수동 실행은 기다리지 않고 409로 안내한다")
    void manualRunReturns409WithoutWaitingWhileGrantRuns() throws Exception {
        CompletableFuture<Throwable> otherRunnerError = new CompletableFuture<>();

        // when: 한 관리자의 수동 실행이 도는 동안 다른 관리자(다른 스레드)가 같은 연도 전 직원 부여를 실행
        service.exclusive(() -> {
            Thread t = new Thread(() -> {
                try {
                    service.exclusive(() -> service.grantAll(currentPeriod));
                    otherRunnerError.complete(null);
                } catch (RuntimeException ex) {
                    otherRunnerError.complete(ex);
                }
            });
            t.start();
            return otherRunnerError.join();
        });

        // then: 뒤의 실행은 409 "이미 실행 중" 안내를 받고, 잔액은 하나도 바뀌지 않음
        assertThat(otherRunnerError.get()).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(ex.getErrorCode().status().value()).isEqualTo(409);
            assertThat(ex.getMessage()).isEqualTo(LeaveGrantService.ALREADY_RUNNING);
        });
        assertThat(balances).as("겹친 실행은 아무것도 고치지 않는다").isEmpty();
    }

    // 오류 분석 M5: 매일 배치는 수동 실행과 겹쳐도 포기하지 않고 끝날 때까지 기다린 뒤 부여한다(같은 일이라 결과가 같다).
    @Test
    @DisplayName("매일 배치는 수동 실행이 끝날 때까지 기다렸다가 부여한다")
    void dailyBatchWaitsForManualRunToFinishBeforeGranting() throws Exception {
        CompletableFuture<Integer> batchFuture = new CompletableFuture<>();

        // when: 수동 실행이 도는 동안 매일 배치 시작 — 0.3초 안에는 끝나지 않음(기다리는 중)
        service.exclusive(() -> {
            new Thread(() -> batchFuture.complete(service.grantCurrentPeriods())).start();
            assertThatThrownBy(() -> batchFuture.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            return 0;
        });

        // then: 수동 실행이 끝나자 배치가 이어 돌아 1명 부여
        assertThat(batchFuture.get(5, TimeUnit.SECONDS)).isEqualTo(1);
    }

    // 아직 시작 전인 기간을 미리 부여하면 지금 기간 잔여가 소멸돼 버리므로, 전 직원 부여는 그런 직원을 건너뛴다.
    @Test
    @DisplayName("아직 시작하지 않은 기간은 일괄 부여하지 않는다")
    void bulkGrantSkipsPeriodsNotYetStarted() {
        // given: 입사 기념일이 내일이라 올해 시작하는 기간이 아직 시작 전(전 직원 부여는 올해까지만 받는다), 지금 기간 3일 사용
        setHireDate(today.plusDays(1).minusYears(4));
        int period = PERIODS.currentYear(testEmployee.getHireDate(), policy);
        // 내일 시작하는 기간(지금 + 1)은 올해라 전 직원 부여의 연도 범위 안: 아래 0명은 범위 오류가 아니라 "시작 전"이라서다
        assertThat(period + 1).isEqualTo(today.getYear());
        LeaveBalance currentBalance = balanceWithUsed(period, "16", "3");

        // when & then: 내일 시작하는 기간으로 전 직원 부여 → 대상 0명
        assertThat(service.grantAll(period + 1)).isZero();

        // then: 다음 기간 잔액 행이 생기지 않고 지금 기간 잔여도 소멸하지 않음
        assertThat(balances).doesNotContainKey(period + 1);
        assertThat(currentBalance.getExpired()).isZero();
    }

    // 2026-11-19 점검 L5: 전 직원 부여는 입사일의 달력 연도로 대상을 걸러, 회계 시작이 1월이 아니면 연초 입사자의 첫 기간
    // (입사 연도 - 1 에 시작한 회계연도)을 다시 돌릴 때 그 직원이 실패 목록에도 없이 빠졌다. 직원별 부여와 같은 기준이어야 한다.
    @Test
    @DisplayName("회계연도 기준 전 직원 부여는 연초 입사자의 첫 기간을 포함하고 그 뒤 입사자는 뺀다")
    void bulkGrantUsesFirstFiscalPeriodForEarlyYearHire() {
        // given: 회계 시작 4월 1일(오늘 2026-10-21), 2026-02-01 입사자(첫 기간 = 2025 회계연도)와 2026-05-01 입사자(첫 기간 = 2026)
        ReflectionTestUtils.setField(policy, "grantBasis", com.company.leave.policy.domain.GrantBasis.FISCAL_YEAR);
        ReflectionTestUtils.setField(policy, "fiscalStartMonth", 4);
        ReflectionTestUtils.setField(policy, "fiscalStartDay", 1);
        setHireDate(LocalDate.of(2026, 2, 1));
        Employee mayHire = Employee.builder().email("may@company.com").passwordHash("h").name("오월입사")
                .hireDate(LocalDate.of(2026, 5, 1)).build();
        ReflectionTestUtils.setField(mayHire, "id", 11L);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(testEmployee, mayHire));
        assertThat(PERIODS.firstYear(testEmployee.getHireDate(), policy)).isEqualTo(2025);

        // when: 2025 회계연도로 전 직원 부여를 다시 돌린다
        int granted = service.grantAll(2025);

        // then: 2월 입사자만 대상이고(1명), 5월 입사자는 입사 전 기간이라 빠진다
        assertThat(granted).isEqualTo(1);
        assertThat(balances).containsKey(2025);
        verify(balanceService, never()).getOrCreate(eq(11L), anyInt());
    }

    // 보안 점검 L21: 연도 범위 검사가 없어 엉뚱한 연도로 부여할 수 있었다. 2000년~올해만 받는다.
    @Test
    @DisplayName("전 직원 부여는 2000년 앞이나 올해 뒤 연도를 받지 않고 잔액 행도 만들지 않는다")
    void grantAllRejectsYearOutOfRange() {
        int thisYear = today.getYear();

        // when & then: 1999년·1년·음수·내년·아주 큰 연도는 모두 입력 오류(400)와 범위 안내
        for (int year : new int[] {1999, 1, -5, thisYear + 1, 999999}) {
            assertThatThrownBy(() -> service.grantAll(year))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo("연차 부여 연도는 2000년부터 올해(" + thisYear + "년)까지 입력해 주세요.");
                    });
        }
        // then: 잔액 행은 하나도 만들어지지 않음
        assertThat(balances).isEmpty();
    }

    // 서버 시계가 UTC 여도 "올해"는 한국 날짜로 정한다: 한국 1월 1일 0시 30분이면 새해 기간을 부여할 수 있어야 한다.
    @Test
    @DisplayName("전 직원 부여의 올해는 넣은 시계의 한국 날짜로 정한다")
    void grantAllUsesKoreanDateOfInjectedClockForCurrentYear() {
        // given: 시계는 2027-01-01 00:30 한국 시각(UTC 로는 아직 2026-12-31), 2020-01-01 입사자
        Clock newYearDawnClock = Clock.fixed(Instant.parse("2026-12-31T15:30:00Z"), ZoneId.of("Asia/Seoul"));
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                com.company.leave.leave.accrual.ServiceAwardLookup.NONE, newYearDawnClock);
        LeaveGrantService newYearService = new LeaveGrantService(employeeRepository, balanceRepository, balanceService, periods,
                policyService, requestRepository, transactionManager, newYearDawnClock);
        setHireDate(LocalDate.of(2020, 1, 1)); // 2027년 기간이 한국 날짜로 오늘 시작

        // when & then: 2027년 부여는 되고 근속 7년이라 18일, 2028년은 "올해(2027년)" 범위 밖이라 거절
        assertThat(newYearService.grantAll(2027)).isEqualTo(1);
        assertThat(balanceOf(2027).getGranted()).as("근속 7년").isEqualByComparingTo("18");
        assertThatThrownBy(() -> newYearService.grantAll(2028))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("올해(2027년)"));
    }

    // 보안 점검 L21: 개별 부여에 입사 전 연도(1년·2010년 등)를 넣으면 빈 잔액 행이 생겼다. 입사한 첫 기간부터만 받는다.
    @Test
    @DisplayName("특정 직원도 입사 전 기간은 부여하지 않는다(예전에는 1년·2010년 같은 빈 잔액 행이 생겼다)")
    void cannotGrantEmployeePeriodBeforeHire() {
        // given: 이 직원의 첫 연차 기간(입사 연도)
        int firstPeriod = PERIODS.firstYear(joinDate, policy);

        // when & then: 첫 기간 전 연도·1년·음수는 입력 오류와 "N년 기간부터" 안내
        for (int year : new int[] {firstPeriod - 1, 1, -5}) {
            assertThatThrownBy(() -> service.grantForEmployee(10L, year))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo(
                                "입사 전 연차 기간은 부여할 수 없습니다. " + firstPeriod + "년 기간부터 부여할 수 있습니다.");
                    });
        }
        // then: 거절된 요청은 잔액 행을 만들지 않음
        assertThat(balances).isEmpty();

        // when: 첫 기간은 부여된다
        service.grantForEmployee(10L, firstPeriod); // 첫 기간은 된다
        // then: 첫 기간 잔액 행이 생김
        assertThat(balances).containsKey(firstPeriod);
    }

    // 개별 부여도 아직 시작 전인 다음 기간은 막는다: 미리 부여하면 지금 기간 잔여가 소멸돼 버린다.
    @Test
    @DisplayName("특정 직원도 아직 시작하지 않은 기간은 부여할 수 없다")
    void cannotGrantEmployeePeriodNotYetStarted() {
        // given: 지금 기간 16일 중 3일 사용
        balanceWithUsed(currentPeriod, "16", "3");

        // when & then: 다음 기간 부여 요청은 거절
        assertThatThrownBy(() -> service.grantForEmployee(10L, currentPeriod + 1))
                .isInstanceOf(BusinessException.class);

        // then: 지금 기간 잔여는 소멸되지 않음
        assertThat(balanceOf(currentPeriod).getExpired()).isZero();
    }

    // 다음 기간 휴가가 미리 승인돼 사용이 먼저 잡힌 경우: 그 기간이 시작돼 부여해도 사용 기록은 그대로여야 한다.
    @Test
    @DisplayName("미리 예약된 사용분은 그 기간이 시작돼 부여돼도 그대로 남는다")
    void preBookedUsageRemainsWhenPeriodStartsAndIsGranted() {
        // given: 기산일 전에 미리 승인된 이번 기간 휴가 2일(부여는 아직 0)
        balanceWithUsed(currentPeriod, "0", "2"); // 기산일 전에 미리 승인된 이번 기간 휴가

        // when: 기간이 시작돼 부여 배치 실행
        service.grantCurrentPeriods();

        // then: 16일 부여, 사용 2일 그대로
        assertThat(balanceOf(currentPeriod).getGranted()).isEqualByComparingTo("16");
        assertThat(balanceOf(currentPeriod).getUsed()).isEqualByComparingTo("2");
    }

    // 주어진 시계로 "오늘"을 세는 기간 계산기
    private static LeavePeriodCalculator periodCalculatorAt(Clock clock) {
        return new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                com.company.leave.leave.accrual.ServiceAwardLookup.NONE, clock);
    }

    // 기간 계산기와 서비스가 같은 시계를 쓰는 부여 서비스(경계 시각을 따로 잡는 테스트용)
    private LeaveGrantService grantServiceAt(Clock clock) {
        return new LeaveGrantService(employeeRepository, balanceRepository, balanceService, periodCalculatorAt(clock),
                policyService, requestRepository, transactionManager, clock);
    }

    // 테스트마다 입사일을 바꿔 기산일 당일·전날 같은 경계를 만든다
    private void setHireDate(LocalDate hireDate) {
        ReflectionTestUtils.setField(testEmployee, "hireDate", hireDate);
    }

    // 그 연도 잔액(없으면 빈 잔액을 만들어 둔다)
    private LeaveBalance balanceOf(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }

    // 그 연도에 부여 일수와 승인된 사용 일수를 넣은 잔액
    private LeaveBalance balanceWithUsed(int year, String granted, String used) {
        LeaveBalance b = balanceOf(year);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        return b;
    }
}
