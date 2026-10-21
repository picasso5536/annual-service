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
import com.company.leave.leave.dto.LeaveBalanceResponse;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 기간별 잔액 조회: 기간 시작·끝, 다음 기간 예약분(지금 기간에만), 이력에서 다음 기간 숨김,
 * 직원별 지금 기간 잔액 모으기(대시보드·보고서·촉진).
 * 직원은 3년 10일 전에 입사해 지금 기간이 열흘 전에 시작됐다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 기간별 잔액 조회")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveBalanceServiceTest {

    private static final LocalDate 입사 = LocalDate.now().minusYears(3).minusDays(10);
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator());

    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PolicyService policyService;

    private LeaveBalanceService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new TreeMap<>();
    private Employee 직원;
    private int 지금_기간;

    @BeforeEach
    void setUp() {
        service = new LeaveBalanceService(balanceRepository, requestRepository, employeeRepository, policyService,
                PERIODS);
        직원 = 직원(10L, "홍길동", 입사);
        지금_기간 = PERIODS.currentYear(입사, policy);

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(직원));
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(balanceRepository.findByEmployeeIdAndYear(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
        lenient().when(balanceRepository.save(org.mockito.ArgumentMatchers.any(LeaveBalance.class)))
                .thenAnswer(inv -> {
                    LeaveBalance b = inv.getArgument(0);
                    balances.put(b.getYear(), b);
                    return b;
                });
        lenient().when(balanceRepository.findByEmployeeIdOrderByYearDesc(10L))
                .thenAnswer(inv -> balances.values().stream()
                        .sorted(Comparator.comparingInt(LeaveBalance::getYear).reversed()).toList());
    }

    @Test
    void 지금_기간_잔액에_기간_시작_끝과_다음_기간_예약분을_담는다() {
        잔액(지금_기간, "16", "3");
        잔액(지금_기간 + 1, "0", "2");
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간)).thenReturn(new BigDecimal("1"));
        when(requestRepository.sumPendingDeductedDays(10L, 지금_기간 + 1)).thenReturn(new BigDecimal("0.5"));

        LeaveBalanceResponse r = service.getResponse(10L, 지금_기간);

        LeavePeriodCalculator.Period period = PERIODS.period(입사, 지금_기간, policy);
        assertThat(r.periodStart()).isEqualTo(period.start());
        assertThat(r.periodEnd()).isEqualTo(period.end());
        assertThat(r.remaining()).isEqualByComparingTo("13");
        assertThat(r.pending()).isEqualByComparingTo("1");
        assertThat(r.nextPeriodReserved()).isEqualByComparingTo("2.5");
    }

    @Test
    void 지난_기간_잔액에는_다음_기간_예약분을_채우지_않는다() {
        잔액(지금_기간 - 1, "15", "15");
        잔액(지금_기간, "16", "3");

        LeaveBalanceResponse r = service.getResponse(10L, 지금_기간 - 1);

        assertThat(r.nextPeriodReserved()).isZero();
    }

    @Test
    @DisplayName("잔액 행이 없으면 만들지 않고 0으로 보여 준다(조회만으로 행이 생기지 않게)")
    void 잔액이_없어도_행을_만들지_않고_0으로_돌려준다() {
        LeaveBalanceResponse r = service.getResponse(10L, 지금_기간);

        assertThat(r.year()).isEqualTo(지금_기간);
        assertThat(r.granted()).isZero();
        assertThat(r.remaining()).isZero();
        assertThat(balances).isEmpty();
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 입사한_첫_기간부터_다음_기간까지는_볼_수_있다() {
        int 첫_기간 = PERIODS.firstYear(입사, policy);

        assertThat(service.getResponse(10L, 첫_기간).year()).isEqualTo(첫_기간);
        assertThat(service.getResponse(10L, 지금_기간 + 1).year()).isEqualTo(지금_기간 + 1);
    }

    @Test
    @DisplayName("입사 전 기간이나 다음 기간 뒤는 잔액을 볼 수 없고 행도 만들지 않는다")
    void 범위_밖_연도는_거부한다() {
        int 첫_기간 = PERIODS.firstYear(입사, policy);

        for (int year : new int[] {첫_기간 - 1, 지금_기간 + 2, 999999, 1, -5, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            assertThatThrownBy(() -> service.getResponse(10L, year))
                    .as("%d년", year)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo(
                                "연차 잔액은 " + 첫_기간 + "년 기간부터 " + (지금_기간 + 1) + "년 기간까지 볼 수 있습니다.");
                    });
        }
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 이력에는_입사_전_기간의_빈_행이_보이지_않는다() {
        잔액(1, "0", "0"); // 예전에 연도 검사 없이 조회해 생긴 행
        잔액(지금_기간, "16", "3");

        assertThat(service.listResponses(10L)).extracting(LeaveBalanceResponse::year).containsExactly(지금_기간);
    }

    @Test
    void 이력은_지난_기간과_지금_기간만_최신순으로_보여주고_다음_기간은_숨긴다() {
        잔액(지금_기간 - 1, "15", "15");
        잔액(지금_기간, "16", "3");
        잔액(지금_기간 + 1, "0", "2");

        List<LeaveBalanceResponse> list = service.listResponses(10L);

        assertThat(list).extracting(LeaveBalanceResponse::year).containsExactly(지금_기간, 지금_기간 - 1);
        assertThat(list.get(0).nextPeriodReserved()).isEqualByComparingTo("2");
        assertThat(list.get(1).nextPeriodReserved()).isZero();
    }

    @Test
    void 지금_기간은_직원의_입사_기념일로_정한다() {
        assertThat(service.currentYear(10L)).isEqualTo(입사.getYear() + 3);
    }

    @Test
    void 직원을_찾을_수_없으면_달력_연도로_본다() {
        when(employeeRepository.findById(99L)).thenReturn(Optional.empty());

        assertThat(service.currentYear(99L)).isEqualTo(LocalDate.now().getYear());
    }

    @Test
    void 기준일에_직원마다_쓰고_있던_기간의_잔액을_모은다() {
        LocalDate today = LocalDate.now();
        Employee 다른_직원 = 직원(20L, "김철수", today.minusYears(2).plusDays(10)); // 기념일이 열흘 뒤
        Employee 잔액_없음 = 직원(30L, "이영희", today.minusYears(5));
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(List.of(직원, 다른_직원, 잔액_없음));
        int 다른_기간 = PERIODS.yearOf(다른_직원.getHireDate(), today, policy);
        LeaveBalance 내_잔액 = new LeaveBalance(10L, 지금_기간);
        LeaveBalance 다른_잔액 = new LeaveBalance(20L, 다른_기간);
        LeaveBalance 다른_직원의_다른_해 = new LeaveBalance(20L, 지금_기간 == 다른_기간 ? 다른_기간 + 1 : 지금_기간);
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(내_잔액, 다른_잔액, 다른_직원의_다른_해));

        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(today, true, true);

        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동", "김철수");
        assertThat(result.get(0).balance()).isSameAs(내_잔액);
        assertThat(result.get(1).balance()).isSameAs(다른_잔액);
        assertThat(result.get(1).period()).isEqualTo(PERIODS.period(다른_직원.getHireDate(), 다른_기간, policy));
    }

    @Test
    void 리포트용으로_관리_전용_계정을_빼면_퇴사자_포함_나머지_직원을_본다() {
        Employee 관리자 = 직원(1L, "관리자", 직원.getHireDate());
        ReflectionTestUtils.setField(관리자, "systemAccount", true);
        when(employeeRepository.findAll()).thenReturn(List.of(직원, 관리자));
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(new LeaveBalance(10L, 지금_기간), new LeaveBalance(1L, 지금_기간)));

        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(LocalDate.now(), false, false);

        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동");
        verify(employeeRepository, never()).findByStatus(eq(EmployeeStatus.ACTIVE));
    }

    @Test
    void 리포트가_아니면_관리_전용_계정도_함께_본다() {
        Employee 관리자 = 직원(1L, "관리자", 직원.getHireDate());
        ReflectionTestUtils.setField(관리자, "systemAccount", true);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(직원, 관리자));
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(new LeaveBalance(10L, 지금_기간), new LeaveBalance(1L, 지금_기간)));

        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(LocalDate.now(), true, true);

        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동", "관리자");
    }

    @Test
    void 직원이_없으면_잔액을_조회하지_않고_빈_목록이다() {
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of());

        assertThat(service.balancesAsOf(LocalDate.now(), true, true)).isEmpty();
        verify(balanceRepository, never()).findByYearIn(org.mockito.ArgumentMatchers.anyCollection());
    }

    @Test
    void 잔액을_찾기만_하고_없으면_만들지_않는다() {
        assertThat(service.find(10L, 지금_기간 + 1)).isEmpty();
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 기간_정리로_소멸된_몫은_병가_승인으로_소멸시킨_몫을_뺀_값이다() {
        LeaveBalance 지난기간 = 잔액(지금_기간 - 1, "15", "10");
        지난기간.forfeit(BigDecimal.ONE); // 병가 승인으로 소멸
        지난기간.expire(new BigDecimal("3")); // 기간이 끝나 소멸
        when(requestRepository.sumForfeitedDays(10L, 지금_기간 - 1)).thenReturn(BigDecimal.ONE);

        assertThat(service.settledExpired(지난기간)).isEqualByComparingTo("3");
    }

    @Test
    void 소멸된_연차가_없으면_조회하지_않고_0이다() {
        assertThat(service.settledExpired(잔액(지금_기간 - 1, "15", "15"))).isZero();
        verify(requestRepository, never()).sumForfeitedDays(anyLong(), anyInt());
    }

    // --- helpers ---

    private static Employee 직원(Long id, String name, LocalDate hireDate) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name)
                .hireDate(hireDate).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private LeaveBalance 잔액(int year, String granted, String used) {
        LeaveBalance b = new LeaveBalance(10L, year);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        balances.put(year, b);
        return b;
    }
}
