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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 기간별 잔액 조회: 기간 시작·끝, 다음 기간 예약분(지금 기간에만), 이력에서 다음 기간 숨김,
 * 직원별 지금 기간 잔액 모으기(대시보드·보고서·촉진).
 * 직원은 3년 10일 전에 입사해 지금 기간이 열흘 전에 시작됐다.
 *
 * <p>규칙 출처
 * <ul>
 *   <li>조회 연도 범위(입사한 첫 기간 ~ 다음 기간)와 "조회는 잔액 행을 만들지 않는다": 보안 점검 L22(commit 37e8925).</li>
 *   <li>관리 전용 계정(admin)은 리포트 엑셀에서만 빠진다(commit 1949a9c, CLAUDE.md 보안 절).</li>
 *   <li>기간 정리로 소멸된 몫(병가 소멸 제외) 계산: 2026-10-21 오류 분석 H2(commit 3c14f12).</li>
 * </ul>
 * 남은 연차 = 부여 + 이월 − 사용 − 소멸.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 기간별 잔액 조회")
class LeaveBalanceServiceTest {

    private static final LocalDate hiredOn = LocalDate.now().minusYears(3).minusDays(10);
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator());

    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PolicyService policyService;

    private LeaveBalanceService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new TreeMap<>();
    private Employee targetEmployee;
    private int currentPeriod;

    // 기본 정책(입사일 기준). 10번 직원, 결재 대기 0일, 잔액 저장소는 연도별 Map
    @BeforeEach
    void setUp() {
        service = new LeaveBalanceService(balanceRepository, requestRepository, employeeRepository, policyService,
                PERIODS);
        targetEmployee = employee(10L, "홍길동", hiredOn);
        currentPeriod = PERIODS.currentYear(hiredOn, policy);

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(targetEmployee));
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

    // 화면의 지금 기간 카드: 기간 시작·끝, 남은 연차, 결재 대기, 다음 기간에서 빠질 예약분(승인 + 대기)을 함께 보여 준다.
    @Test
    @DisplayName("지금 기간 잔액에 기간 시작 끝과 다음 기간 예약분을 담는다")
    void currentBalanceIncludesPeriodBoundsAndNextPeriodReserved() {
        // given: 지금 기간 16일 중 3일 사용·대기 1일, 다음 기간 승인 2일·대기 0.5일
        balance(currentPeriod, "16", "3");
        balance(currentPeriod + 1, "0", "2");
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod)).thenReturn(new BigDecimal("1"));
        when(requestRepository.sumPendingDeductedDays(10L, currentPeriod + 1)).thenReturn(new BigDecimal("0.5"));

        // when: 지금 기간 잔액 조회
        LeaveBalanceResponse r = service.getResponse(10L, currentPeriod);

        // then: 입사 기념일 기준 기간 시작·끝, 남은 13일, 대기 1일, 다음 기간 예약 2 + 0.5 = 2.5일
        LeavePeriodCalculator.Period period = PERIODS.period(hiredOn, currentPeriod, policy);
        assertThat(r.periodStart()).isEqualTo(period.start());
        assertThat(r.periodEnd()).isEqualTo(period.end());
        assertThat(r.remaining()).isEqualByComparingTo("13");
        assertThat(r.pending()).isEqualByComparingTo("1");
        assertThat(r.nextPeriodReserved()).isEqualByComparingTo("2.5");
    }

    // 다음 기간 예약분은 지금 기간에만 의미가 있다. 지난 기간 카드에 지금 기간 사용분이 예약으로 보이면 안 된다.
    @Test
    @DisplayName("지난 기간 잔액에는 다음 기간 예약분을 채우지 않는다")
    void pastBalanceHasNoNextPeriodReserved() {
        // given: 지난 기간 15일 모두 사용, 지금 기간 16일 중 3일 사용
        balance(currentPeriod - 1, "15", "15");
        balance(currentPeriod, "16", "3");

        // when: 지난 기간 잔액 조회
        LeaveBalanceResponse r = service.getResponse(10L, currentPeriod - 1);

        // then: 다음 기간 예약분 0(지금 기간 사용 3일을 예약으로 치지 않음)
        assertThat(r.nextPeriodReserved()).isZero();
    }

    // 보안 점검 L22: 예전에는 조회만으로 빈 잔액 행이 생겼다. 없으면 0으로만 보여 준다.
    @Test
    @DisplayName("잔액 행이 없으면 만들지 않고 0으로 보여 준다(조회만으로 행이 생기지 않게)")
    void returnsZeroWithoutCreatingRowWhenNoBalance() {
        // when: 잔액 행이 하나도 없는 상태에서 지금 기간 조회
        LeaveBalanceResponse r = service.getResponse(10L, currentPeriod);

        // then: 지금 기간, 부여 0·남은 0, 저장된 행 없음
        assertThat(r.year()).isEqualTo(currentPeriod);
        assertThat(r.granted()).isZero();
        assertThat(r.remaining()).isZero();
        assertThat(balances).isEmpty();
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    // 범위 검사(L22)의 양 끝은 허용: 입사한 첫 기간과 다음 기간
    @Test
    @DisplayName("입사한 첫 기간부터 다음 기간까지는 볼 수 있다")
    void viewableFromFirstPeriodToNextPeriod() {
        // given: 입사한 첫 기간
        int firstPeriod = PERIODS.firstYear(hiredOn, policy);

        // when & then: 첫 기간과 다음 기간 모두 조회됨
        assertThat(service.getResponse(10L, firstPeriod).year()).isEqualTo(firstPeriod);
        assertThat(service.getResponse(10L, currentPeriod + 1).year()).isEqualTo(currentPeriod + 1);
    }

    // 보안 점검 L22: year 에 범위가 없어 아무 연도로 조회할 수 있었다. 경계 바로 밖과 극단값(int 최대·최소)까지 거부한다.
    @Test
    @DisplayName("입사 전 기간이나 다음 기간 뒤는 잔액을 볼 수 없고 행도 만들지 않는다")
    void rejectsYearOutOfRange() {
        // given: 입사한 첫 기간
        int firstPeriod = PERIODS.firstYear(hiredOn, policy);

        // when & then: 첫 기간 − 1, 다음 기간 + 1, 아주 큰·작은 연도 모두 "…년 기간부터 …년 기간까지 볼 수 있습니다."(INVALID_INPUT)
        for (int year : new int[] {firstPeriod - 1, currentPeriod + 2, 999999, 1, -5, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            assertThatThrownBy(() -> service.getResponse(10L, year))
                    .as("%d년", year)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo(
                                "연차 잔액은 " + firstPeriod + "년 기간부터 " + (currentPeriod + 1) + "년 기간까지 볼 수 있습니다.");
                    });
        }
        // then: 거부하면서 행을 만들지도 않음
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    // L22 수정 전에 생긴 입사 전 연도의 빈 행이 DB 에 남아 있어도 이력에는 보이지 않게 거른다.
    @Test
    @DisplayName("이력에는 입사 전 기간의 빈 행이 보이지 않는다")
    void historyHidesEmptyRowsBeforeHire() {
        // given: 1년 기간 빈 행(예전에 만들어진 것)과 지금 기간 행
        balance(1, "0", "0"); // 예전에 연도 검사 없이 조회해 생긴 행
        balance(currentPeriod, "16", "3");

        // when & then: 이력에는 지금 기간만
        assertThat(service.listResponses(10L)).extracting(LeaveBalanceResponse::year).containsExactly(currentPeriod);
    }

    // 다음 기간은 아직 시작 전이라 이력 목록에 따로 두지 않고, 지금 기간 카드의 예약분으로만 보여 준다.
    @Test
    @DisplayName("이력은 지난 기간과 지금 기간만 최신순으로 보여주고 다음 기간은 숨긴다")
    void historyShowsPastAndCurrentNewestFirstAndHidesNext() {
        // given: 지난 기간, 지금 기간, 다음 기간(승인 2일) 행
        balance(currentPeriod - 1, "15", "15");
        balance(currentPeriod, "16", "3");
        balance(currentPeriod + 1, "0", "2");

        // when: 잔액 이력 조회
        List<LeaveBalanceResponse> list = service.listResponses(10L);

        // then: 지금 → 지난 순 두 개, 다음 기간 2일은 지금 기간의 예약분으로만 보이고 지난 기간 예약은 0
        assertThat(list).extracting(LeaveBalanceResponse::year).containsExactly(currentPeriod, currentPeriod - 1);
        assertThat(list.get(0).nextPeriodReserved()).isEqualByComparingTo("2");
        assertThat(list.get(1).nextPeriodReserved()).isZero();
    }

    // 기본 정책은 입사일 기준: 3년 10일 전 입사면 지금 기간은 열흘 전 기념일(입사 연도 + 3)에 시작한 기간이다.
    @Test
    @DisplayName("지금 기간은 직원의 입사 기념일로 정한다")
    void currentPeriodFollowsHireAnniversary() {
        // when & then: 지금 기간 = 입사 연도 + 3
        assertThat(service.currentYear(10L)).isEqualTo(hiredOn.getYear() + 3);
    }

    // 입사일을 알 수 없으면(직원 없음) 달력 연도를 기간으로 본다(예전 동작 유지).
    @Test
    @DisplayName("직원을 찾을 수 없으면 달력 연도로 본다")
    void usesCalendarYearWhenEmployeeNotFound() {
        // given: 99번 직원은 없음
        when(employeeRepository.findById(99L)).thenReturn(Optional.empty());

        // when & then: 올해
        assertThat(service.currentYear(99L)).isEqualTo(LocalDate.now().getYear());
    }

    // 입사일 기준이면 직원마다 기간이 달라 연도 하나로 모을 수 없다. 대시보드·보고서·촉진이 직원별 기간의 잔액을 써야 한다.
    @Test
    @DisplayName("기준일에 직원마다 쓰고 있던 기간의 잔액을 모은다")
    void collectsEachEmployeesActivePeriodBalanceOnDate() {
        // given: 홍길동(지금 기간 잔액 있음), 김철수(기념일이 열흘 뒤라 아직 앞 기간, 다른 해 잔액도 있음),
        //        이영희(잔액 행 없음) 재직자 세 명
        LocalDate today = LocalDate.now();
        Employee otherEmployee = employee(20L, "김철수", today.minusYears(2).plusDays(10)); // 기념일이 열흘 뒤
        Employee noBalanceEmployee = employee(30L, "이영희", today.minusYears(5));
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(List.of(targetEmployee, otherEmployee, noBalanceEmployee));
        int otherPeriod = PERIODS.yearOf(otherEmployee.getHireDate(), today, policy);
        LeaveBalance myBalance = new LeaveBalance(10L, currentPeriod);
        LeaveBalance otherBalance = new LeaveBalance(20L, otherPeriod);
        LeaveBalance otherEmployeeOtherYearBalance = new LeaveBalance(20L, currentPeriod == otherPeriod ? otherPeriod + 1 : currentPeriod);
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(myBalance, otherBalance, otherEmployeeOtherYearBalance));

        // when: 오늘 기준, 재직자만, 관리 전용 계정 포함으로 모음
        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(today, true, true);

        // then: 잔액 행이 있는 두 사람만, 각자 쓰고 있던 기간의 잔액과 기간(김철수는 앞 기간)
        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동", "김철수");
        assertThat(result.get(0).balance()).isSameAs(myBalance);
        assertThat(result.get(1).balance()).isSameAs(otherBalance);
        assertThat(result.get(1).period()).isEqualTo(PERIODS.period(otherEmployee.getHireDate(), otherPeriod, policy));
    }

    // 관리 전용 계정(admin)은 리포트 엑셀에서만 뺀다. 리포트는 재직자만이 아니라 전체 직원 목록에서 모은다.
    @Test
    @DisplayName("리포트용으로 관리 전용 계정을 빼면 퇴사자 포함 나머지 직원을 본다")
    void reportExcludesAdminOnlyAccountButIncludesResigned() {
        // given: 재직 직원, 어제 퇴사한 직원, 관리 전용 계정. 셋 다 지금 기간 잔액 있음
        Employee admin = employee(1L, "관리자", targetEmployee.getHireDate());
        ReflectionTestUtils.setField(admin, "systemAccount", true);
        Employee resigned = employee(30L, "퇴사자", targetEmployee.getHireDate());
        resigned.resign(LocalDate.now().minusDays(1));
        assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
        when(employeeRepository.findAll()).thenReturn(List.of(targetEmployee, resigned, admin));
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(new LeaveBalance(10L, currentPeriod), new LeaveBalance(30L, currentPeriod),
                        new LeaveBalance(1L, currentPeriod)));

        // when: 리포트용(재직자만 아님, 관리 전용 계정 제외)으로 모음
        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(LocalDate.now(), false, false);

        // then: 관리자는 빠지고 홍길동과 퇴사자가 나옴, 재직자 목록 조회는 쓰지 않음(전체 직원 목록 사용)
        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동", "퇴사자");
        verify(employeeRepository, never()).findByStatus(eq(EmployeeStatus.ACTIVE));
    }

    // 대시보드·촉진 등 리포트가 아닌 곳에서는 admin 도 직원처럼 보인다(commit 1949a9c).
    @Test
    @DisplayName("리포트가 아니면 관리 전용 계정도 함께 본다")
    void nonReportIncludesAdminOnlyAccount() {
        // given: 재직자로 직원과 관리 전용 계정, 둘 다 지금 기간 잔액 있음
        Employee admin = employee(1L, "관리자", targetEmployee.getHireDate());
        ReflectionTestUtils.setField(admin, "systemAccount", true);
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(targetEmployee, admin));
        when(balanceRepository.findByYearIn(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(new LeaveBalance(10L, currentPeriod), new LeaveBalance(1L, currentPeriod)));

        // when: 재직자만, 관리 전용 계정 포함으로 모음
        List<LeaveBalanceService.PeriodBalance> result = service.balancesAsOf(LocalDate.now(), true, true);

        // then: 둘 다 나옴
        assertThat(result).extracting(pb -> pb.employee().getName()).containsExactly("홍길동", "관리자");
    }

    // 직원이 없으면 빈 연도 목록으로 잔액을 조회하지 않는다(쓸모없는 쿼리 방지).
    @Test
    @DisplayName("직원이 없으면 잔액을 조회하지 않고 빈 목록이다")
    void noEmployeesReturnsEmptyWithoutQuery() {
        // given: 재직자 없음
        when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of());

        // when & then: 빈 목록, 잔액 조회 없음
        assertThat(service.balancesAsOf(LocalDate.now(), true, true)).isEmpty();
        verify(balanceRepository, never()).findByYearIn(org.mockito.ArgumentMatchers.anyCollection());
    }

    // find 는 조회 전용(아직 시작 전인 다음 기간의 예약 한도 계산 등). getOrCreate 와 달리 행을 만들면 안 된다.
    @Test
    @DisplayName("잔액을 찾기만 하고 없으면 만들지 않는다")
    void findsBalanceWithoutCreatingMissing() {
        // when & then: 다음 기간 행이 없으면 빈 값, 저장 없음
        assertThat(service.find(10L, currentPeriod + 1)).isEmpty();
        verify(balanceRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    // 오류 분석 H2: 늦게 등록한 지난 기간 휴가는 "기간이 끝나 소멸된 몫"에서만 되살린다. 병가 승인으로 소멸시킨 몫은 되살리지 않는다.
    @Test
    @DisplayName("기간 정리로 소멸된 몫은 병가 승인으로 소멸시킨 몫을 뺀 값이다")
    void expiredByCloseExcludesSickLeaveForfeit() {
        // given: 지난 기간 15일 중 10일 사용, 병가 승인으로 1일 소멸, 기간이 끝나 3일 소멸(소멸 합계 4일)
        LeaveBalance previousPeriod = balance(currentPeriod - 1, "15", "10");
        previousPeriod.forfeit(BigDecimal.ONE); // 병가 승인으로 소멸
        previousPeriod.expire(new BigDecimal("3")); // 기간이 끝나 소멸
        when(requestRepository.sumForfeitedDays(10L, currentPeriod - 1)).thenReturn(BigDecimal.ONE);

        // when & then: 되살릴 수 있는 몫 = 4 − 병가 1 = 3일
        assertThat(service.settledExpired(previousPeriod)).isEqualByComparingTo("3");
    }

    // 소멸이 0이면 병가 소멸 합계를 DB 에서 셀 필요가 없다.
    @Test
    @DisplayName("소멸된 연차가 없으면 조회하지 않고 0이다")
    void zeroWithoutQueryWhenNothingExpired() {
        // when & then: 15일 모두 사용·소멸 0인 지난 기간은 0, 병가 소멸 합계 조회 없음
        assertThat(service.settledExpired(balance(currentPeriod - 1, "15", "15"))).isZero();
        verify(requestRepository, never()).sumForfeitedDays(anyLong(), anyInt());
    }

    // --- helpers ---

    private static Employee employee(Long id, String name, LocalDate hireDate) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name)
                .hireDate(hireDate).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 10번 직원의 그 해 기간 잔액 행을 부여·사용 일수로 저장해 둔다
    private LeaveBalance balance(int year, String granted, String used) {
        LeaveBalance b = new LeaveBalance(10L, year);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        balances.put(year, b);
        return b;
    }
}
