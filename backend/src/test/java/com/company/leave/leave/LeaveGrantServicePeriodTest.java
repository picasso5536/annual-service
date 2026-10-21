package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 부여와 입사일 기준 기간")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveGrantServicePeriodTest {

    private static final LocalDate 입사 = LocalDate.now().minusYears(4).minusDays(10);
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator());

    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private PlatformTransactionManager transactionManager;

    private LeaveGrantService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new TreeMap<>();
    private Employee 직원;
    private int 지금_기간;

    @BeforeEach
    void setUp() {
        service = new LeaveGrantService(employeeRepository, balanceRepository, balanceService, PERIODS,
                policyService, requestRepository, transactionManager);
        직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").hireDate(입사).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        지금_기간 = PERIODS.currentYear(입사, policy);

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(직원));
        lenient().when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(List.of(직원));
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt()))
                .thenAnswer(inv -> 잔액(inv.<Integer>getArgument(1)));
        lenient().when(balanceRepository.findByEmployeeIdAndYear(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
        lenient().when(balanceRepository.findByEmployeeIdOrderByYearDesc(anyLong()))
                .thenAnswer(inv -> balances.values().stream()
                        .sorted(Comparator.comparingInt(LeaveBalance::getYear).reversed()).toList());
    }

    @Test
    void 매일_배치는_지금_기간을_입사_기념일_기준_근속으로_부여한다() {
        service.grantCurrentPeriods();

        assertThat(지금_기간).isEqualTo(입사.getYear() + 4);
        assertThat(잔액(지금_기간).getGranted()).isEqualByComparingTo("16");
    }

    @Test
    void 기념일이_지나_새_기간이_시작되면_지난_기간_잔여가_소멸한다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "10");

        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("6");
        assertThat(지난.remaining()).isZero();
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
    }

    @Test
    void 기산일_당일에_새_기간이_시작되면_지난_기간에_남은_연차가_모두_소멸한다() {
        입사일(LocalDate.now().minusYears(4)); // 오늘이 입사 기념일
        int 새_기간 = PERIODS.currentYear(직원.getHireDate(), policy);
        LeaveBalance 지난 = 사용(새_기간 - 1, "15", "9");

        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("6");
        assertThat(지난.remaining()).isZero();
        assertThat(잔액(새_기간).getCarriedOver()).isZero();
        assertThat(잔액(새_기간).remaining()).isEqualByComparingTo(잔액(새_기간).getGranted());
    }

    @Test
    void 기산일_전날에는_지금_기간에_남은_연차가_소멸하지_않는다() {
        입사일(LocalDate.now().plusDays(1).minusYears(4)); // 내일이 입사 기념일
        int 지금 = PERIODS.currentYear(직원.getHireDate(), policy);
        LeaveBalance 지금_잔액 = 사용(지금, "15", "9");

        service.grantCurrentPeriods();

        assertThat(balances).doesNotContainKey(지금 + 1);
        assertThat(지금_잔액.getExpired()).isZero();
        assertThat(지금_잔액.remaining()).isEqualByComparingTo(지금_잔액.getGranted().subtract(new BigDecimal("9")));
    }

    @Test
    void 회계연도_기준에서도_회계_시작일이_지나면_지난_기간에_남은_연차가_모두_소멸한다() {
        LocalDate 오늘 = LocalDate.now();
        Assumptions.assumeFalse(오늘.getMonthValue() == 2 && 오늘.getDayOfMonth() == 29, "2월 29일은 회계 시작일로 둘 수 없다");
        ReflectionTestUtils.setField(policy, "grantBasis", com.company.leave.policy.domain.GrantBasis.FISCAL_YEAR);
        ReflectionTestUtils.setField(policy, "fiscalStartMonth", 오늘.getMonthValue());
        ReflectionTestUtils.setField(policy, "fiscalStartDay", 오늘.getDayOfMonth()); // 오늘 새 회계연도 시작
        int 회계_지금 = PERIODS.currentYear(입사, policy);
        assertThat(회계_지금).isEqualTo(오늘.getYear());
        LeaveBalance 지난 = 사용(회계_지금 - 1, "15", "12");

        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("3");
        assertThat(잔액(회계_지금).getCarriedOver()).isZero();
    }

    @Test
    void 배치를_다시_돌려도_소멸이_두_번_되지_않는다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "9");

        service.grantCurrentPeriods();
        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("7");
        assertThat(지난.remaining()).isZero();
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
    }

    @Test
    void 예전에_이월을_허용하던_때_넘어온_양수_이월은_0으로_정리되고_지난_기간에_남겨_둔_몫은_소멸한다() {
        // 이월 5일이 넘어와 있던 상태: 지난 기간 잔여 5(= 지금 기간 carriedOver 5), 나머지 2일은 이미 소멸
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "9");
        지난.expire(new BigDecimal("2"));
        잔액(지금_기간).setCarriedOver(new BigDecimal("5"));

        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("16");
        assertThat(지난.getExpired()).isEqualByComparingTo("7");
        assertThat(지난.remaining()).isZero();
    }

    @Test
    void 그보다_오래된_기간에_남은_연차도_소멸한다() {
        LeaveBalance 오래된 = 사용(지금_기간 - 3, "15", "3");

        service.grantCurrentPeriods();

        assertThat(오래된.getExpired()).isEqualByComparingTo("12");
    }

    @Test
    void 지난_휴가가_취소돼_돌아온_연차는_다음_배치에서_다시_소멸한다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "16");
        service.grantCurrentPeriods();

        지난.restoreUsed(new BigDecimal("2")); // 지난 기간 휴가 취소
        service.grantCurrentPeriods();

        assertThat(지난.remaining()).isZero();
        assertThat(지난.getExpired()).isEqualByComparingTo("2");
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
    }

    @Test
    void 남은_연차를_소멸한_뒤_지난_기간_휴가가_취소돼_돌아온_연차도_이월되지_않고_소멸한다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "13");
        service.grantCurrentPeriods();
        assertThat(지난.getExpired()).isEqualByComparingTo("3");

        지난.restoreUsed(new BigDecimal("4")); // 기념일 전 휴가가 기산일 뒤에 취소돼 4일이 돌아옴
        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("7");
        assertThat(지난.remaining()).isZero();
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("16");
    }

    @Test
    void 기념일_전_날짜로_결재_대기_중인_신청의_몫은_소멸하지_않고_남겨_둔다() {
        // 3/13 연차를 신청해 결재 대기인 채로 3/14 새 기간이 시작됨
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "13");
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간 - 1)).thenReturn(new BigDecimal("1"));

        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("2");
        assertThat(지난.remaining()).isEqualByComparingTo("1"); // 기산일 뒤에 승인돼도 잔여가 있다
    }

    @Test
    void 결재_대기가_반려되면_남겨_둔_몫은_다음_배치에서_소멸한다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "13");
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간 - 1)).thenReturn(new BigDecimal("1"));
        service.grantCurrentPeriods();

        when(requestRepository.sumPendingDeductedDays(eq(10L), eq(지금_기간 - 1))).thenReturn(BigDecimal.ZERO);
        service.grantCurrentPeriods();

        assertThat(지난.remaining()).isZero();
        assertThat(지난.getExpired()).isEqualByComparingTo("3");
    }

    @Test
    void 결재_대기_몫은_남겼다가_기산일_뒤에_승인되면_그대로_쓰이고_새_기간으로_넘어가지_않는다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "9");
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간 - 1)).thenReturn(new BigDecimal("1"));

        service.grantCurrentPeriods();
        assertThat(지난.getExpired()).isEqualByComparingTo("6"); // 7 중 결재 대기 1 제외 6 소멸
        assertThat(지난.remaining()).isEqualByComparingTo("1");
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();

        지난.addUsed(new BigDecimal("1")); // 기산일 뒤에 승인
        when(requestRepository.sumPendingDeductedDays(eq(10L), eq(지금_기간 - 1))).thenReturn(BigDecimal.ZERO);
        service.grantCurrentPeriods();

        assertThat(지난.getExpired()).isEqualByComparingTo("6");
        assertThat(지난.remaining()).isZero();
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
    }

    // --- 당겨쓴 연차(마이너스 잔여) 갚기 ---

    @Test
    void 기념일에_지난_기간에_당겨쓴_연차는_새_기간_이월에_음수로_넘어가_잔여가_줄어든다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "18"); // -2

        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-2");
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("14");
        assertThat(지난.remaining()).as("지난 기간 기록은 그대로").isEqualByComparingTo("-2");
        assertThat(지난.getExpired()).isZero();
    }

    @Test
    void 배치를_여러_번_돌려도_당겨쓴_연차는_한_번만_빠진다() {
        사용(지금_기간 - 1, "16", "18");

        service.grantCurrentPeriods();
        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-2");
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("14");
    }

    @Test
    void 마이너스_연차_허용을_꺼도_이미_당겨쓴_연차는_갚는다() {
        ReflectionTestUtils.setField(policy, "allowNegative", false);
        사용(지금_기간 - 1, "16", "18");

        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-2");
    }

    @Test
    void 기산일_뒤_지난_기간_휴가가_취소돼_잔여가_양수가_되면_갚을_것이_없어지고_남은_몫은_소멸한다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "18"); // -2
        service.grantCurrentPeriods();
        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-2");

        지난.restoreUsed(new BigDecimal("3")); // 3일 휴가 취소 → 지난 기간 잔여 +1
        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("16");
        assertThat(지난.getExpired()).isEqualByComparingTo("1");
        assertThat(지난.remaining()).isZero();
    }

    @Test
    void 지난_기간_휴가가_취소돼_잔여가_0이_되면_이월도_0으로_돌아간다() {
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "18");
        service.grantCurrentPeriods();

        지난.restoreUsed(new BigDecimal("2"));
        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
        assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("16");
    }

    @Test
    void 결재_대기는_갚을_몫에_넣지_않고_승인된_뒤_다음_배치에서_갚는다() {
        // 잔여 1 + 결재 대기 3: 아직 갚을 것이 없다(대기 몫은 남겨 둔다)
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "15");
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간 - 1)).thenReturn(new BigDecimal("3"));
        service.grantCurrentPeriods();
        assertThat(잔액(지금_기간).getCarriedOver()).isZero();
        assertThat(지난.remaining()).isEqualByComparingTo("1");

        지난.addUsed(new BigDecimal("3")); // 기산일 뒤에 승인 → 잔여 -2(음수면 결재 대기는 보지 않는다)
        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-2");
    }

    @Test
    void 이월받은_연차를_다_쓰고_더_당겨쓰면_그만큼만_다음_기간에서_갚는다() {
        // 지난 기간도 그 전에 당겨쓴 2일을 갚은 상태(이월 -2)에서 다시 1일을 당겨씀 → 지금 기간 이월 -1
        LeaveBalance 지난 = 사용(지금_기간 - 1, "16", "15");
        지난.setCarriedOver(new BigDecimal("-2"));

        service.grantCurrentPeriods();

        assertThat(지난.remaining()).isEqualByComparingTo("-1");
        assertThat(잔액(지금_기간).getCarriedOver()).isEqualByComparingTo("-1");
    }

    @Test
    void 회계연도_기준에서도_회계_시작일_경계에서_당겨쓴_연차가_넘어간다() {
        ReflectionTestUtils.setField(policy, "grantBasis", com.company.leave.policy.domain.GrantBasis.FISCAL_YEAR);
        int 회계_지금 = PERIODS.currentYear(입사, policy);
        사용(회계_지금 - 1, "15", "17");

        service.grantCurrentPeriods();

        assertThat(잔액(회계_지금).getCarriedOver()).isEqualByComparingTo("-2");
    }

    @Test
    void 한_명이_실패해도_다른_직원은_부여되고_실패를_알린다() {
        Employee 다른 = Employee.builder().email("other@company.com").passwordHash("h").name("김실패").hireDate(입사).build();
        ReflectionTestUtils.setField(다른, "id", 11L);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(다른, 직원));
        when(balanceService.getOrCreate(eq(11L), anyInt())).thenThrow(new IllegalStateException("잔액 충돌"));

        assertThatThrownBy(() -> service.grantCurrentPeriods())
                .isInstanceOfSatisfying(LeaveGrantService.PartialFailure.class, ex -> {
                    assertThat(ex.granted()).isEqualTo(1);
                    assertThat(ex.failed()).containsExactly("김실패");
                })
                .hasMessage("연차 부여: 1명 부여, 1명 실패(김실패)");

        assertThat(잔액(지금_기간).getGranted()).isEqualByComparingTo("16");
    }

    @Test
    void 연도를_정한_전_직원_부여도_한_명이_실패하면_나머지는_부여하고_실패한_직원을_알린다() {
        Employee 다른 = Employee.builder().email("other@company.com").passwordHash("h").name("김실패").hireDate(입사).build();
        ReflectionTestUtils.setField(다른, "id", 11L);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(다른, 직원));
        when(balanceService.getOrCreate(eq(11L), anyInt())).thenThrow(new IllegalStateException("잔액 충돌"));

        assertThatThrownBy(() -> service.grantAll(지금_기간))
                .isInstanceOfSatisfying(LeaveGrantService.PartialFailure.class, ex -> {
                    assertThat(ex.granted()).isEqualTo(1);
                    assertThat(ex.failed()).containsExactly("김실패");
                });

        assertThat(잔액(지금_기간).getGranted()).isEqualByComparingTo("16");
    }

    @Test
    void 부여가_돌고_있으면_수동_실행은_기다리지_않고_409로_안내한다() throws Exception {
        CompletableFuture<Throwable> 다른_관리자 = new CompletableFuture<>();

        service.exclusive(() -> {
            Thread t = new Thread(() -> {
                try {
                    service.exclusive(() -> service.grantAll(지금_기간));
                    다른_관리자.complete(null);
                } catch (RuntimeException ex) {
                    다른_관리자.complete(ex);
                }
            });
            t.start();
            return 다른_관리자.join();
        });

        assertThat(다른_관리자.get()).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(ex.getErrorCode().status().value()).isEqualTo(409);
            assertThat(ex.getMessage()).isEqualTo(LeaveGrantService.ALREADY_RUNNING);
        });
        assertThat(balances).as("겹친 실행은 아무것도 고치지 않는다").isEmpty();
    }

    @Test
    void 매일_배치는_수동_실행이_끝날_때까지_기다렸다가_부여한다() throws Exception {
        CompletableFuture<Integer> 배치 = new CompletableFuture<>();

        service.exclusive(() -> {
            new Thread(() -> 배치.complete(service.grantCurrentPeriods())).start();
            assertThatThrownBy(() -> 배치.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            return 0;
        });

        assertThat(배치.get(5, TimeUnit.SECONDS)).isEqualTo(1);
    }

    @Test
    void 아직_시작하지_않은_기간은_일괄_부여하지_않는다() {
        // 입사 기념일이 내일이라 올해 시작하는 기간이 아직 시작 전(전 직원 부여는 올해까지만 받는다)
        입사일(LocalDate.now().plusDays(1).minusYears(4));
        int 지금 = PERIODS.currentYear(직원.getHireDate(), policy);
        Assumptions.assumeTrue(지금 + 1 <= LocalDate.now().getYear(), "12월 31일에는 내일이 다음 해라 건너뜀");
        LeaveBalance 지금_잔액 = 사용(지금, "16", "3");

        assertThat(service.grantAll(지금 + 1)).isZero();

        assertThat(balances).doesNotContainKey(지금 + 1);
        assertThat(지금_잔액.getExpired()).isZero();
    }

    @Test
    @DisplayName("전 직원 부여는 2000년 앞이나 올해 뒤 연도를 받지 않고 잔액 행도 만들지 않는다")
    void 전_직원_부여는_범위_밖_연도를_거부한다() {
        int 올해 = LocalDate.now().getYear();

        for (int year : new int[] {1999, 1, -5, 올해 + 1, 999999}) {
            assertThatThrownBy(() -> service.grantAll(year))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo("연차 부여 연도는 2000년부터 올해(" + 올해 + "년)까지 입력해 주세요.");
                    });
        }
        assertThat(balances).isEmpty();
    }

    @Test
    void 전_직원_부여의_올해는_넣은_시계의_한국_날짜로_정한다() {
        // 2027-01-01 00:30 한국 시각(UTC 로는 아직 2026-12-31)
        Clock 새해_새벽 = Clock.fixed(Instant.parse("2026-12-31T15:30:00Z"), ZoneId.of("Asia/Seoul"));
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                com.company.leave.leave.accrual.ServiceAwardLookup.NONE, 새해_새벽);
        LeaveGrantService 새해 = new LeaveGrantService(employeeRepository, balanceRepository, balanceService, periods,
                policyService, requestRepository, transactionManager, 새해_새벽);
        입사일(LocalDate.of(2020, 1, 1)); // 2027년 기간이 한국 날짜로 오늘 시작

        assertThat(새해.grantAll(2027)).isEqualTo(1);
        assertThat(잔액(2027).getGranted()).as("근속 7년").isEqualByComparingTo("18");
        assertThatThrownBy(() -> 새해.grantAll(2028))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("올해(2027년)"));
    }

    @Test
    @DisplayName("특정 직원도 입사 전 기간은 부여하지 않는다(예전에는 1년·2010년 같은 빈 잔액 행이 생겼다)")
    void 특정_직원도_입사_전_기간은_부여할_수_없다() {
        int 첫_기간 = PERIODS.firstYear(입사, policy);

        for (int year : new int[] {첫_기간 - 1, 1, -5}) {
            assertThatThrownBy(() -> service.grantForEmployee(10L, year))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo(
                                "입사 전 연차 기간은 부여할 수 없습니다. " + 첫_기간 + "년 기간부터 부여할 수 있습니다.");
                    });
        }
        assertThat(balances).isEmpty();

        service.grantForEmployee(10L, 첫_기간); // 첫 기간은 된다
        assertThat(balances).containsKey(첫_기간);
    }

    @Test
    void 특정_직원도_아직_시작하지_않은_기간은_부여할_수_없다() {
        사용(지금_기간, "16", "3");

        assertThatThrownBy(() -> service.grantForEmployee(10L, 지금_기간 + 1))
                .isInstanceOf(BusinessException.class);

        assertThat(잔액(지금_기간).getExpired()).isZero();
    }

    @Test
    void 미리_예약된_사용분은_그_기간이_시작돼_부여돼도_그대로_남는다() {
        사용(지금_기간, "0", "2"); // 기산일 전에 미리 승인된 이번 기간 휴가

        service.grantCurrentPeriods();

        assertThat(잔액(지금_기간).getGranted()).isEqualByComparingTo("16");
        assertThat(잔액(지금_기간).getUsed()).isEqualByComparingTo("2");
    }

    private void 입사일(LocalDate hireDate) {
        ReflectionTestUtils.setField(직원, "hireDate", hireDate);
    }

    private LeaveBalance 잔액(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }

    private LeaveBalance 사용(int year, String granted, String used) {
        LeaveBalance b = 잔액(year);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        return b;
    }
}
