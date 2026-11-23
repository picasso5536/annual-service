package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 한 건의 차감·환원을 연차 기간별로 나눠 반영하는지(시작일 기간 몫 + 다음 기간 몫).
 *
 * <p>{@code LeaveCharges} 는 승인·강제 등록·취소·공휴일 재계산이 함께 쓰는 차감 규칙이다.
 * <ul>
 *   <li>기산일을 걸친 휴가는 시작일 기간(applied_year)과 다음 기간(applied_year + 1)에서 나눠 뺀다(policy-overview 1장).</li>
 *   <li>양은 신청 때 저장한 차감액을 쓴다. 승인 뒤 휴가 종류의 차감 방식이 바뀌어도 뺀 만큼만 돌려준다
 *       (commit f2c4249. 승인 검사·공휴일 재계산까지 넓힌 것은 2026-10-21 오류 분석 H3).</li>
 *   <li>이미 정리(소멸)된 지난 기간 날짜를 늦게 등록하면 기간 정리로 소멸시킨 몫에서 먼저 되살려 쓴다.
 *       그러지 않으면 소멸 + 이번 기간 마이너스 상환으로 하루가 두 번 빠진다(2026-10-21 오류 분석 H2, commit 3c14f12).</li>
 * </ul>
 * 잔액은 남은 연차 = 부여 + 포상 + 이월 − 사용 − 소멸 로 계산한다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 차감·환원의 기간별 반영")
class LeaveChargesTest {

    @Mock private LeaveBalanceService balanceService;

    private final Map<Integer, LeaveBalance> balances = new HashMap<>();
    private Employee employee;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType condolence = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 2);

    // 10번 직원. 잔액 조회는 연도별로 메모리 Map 에 잔액 행을 만들어 돌려준다(차감 결과를 직접 확인하려고).
    @BeforeEach
    void setUp() {
        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt()))
                .thenAnswer(inv -> balances.computeIfAbsent(inv.<Integer>getArgument(1), y -> new LeaveBalance(10L, y)));
    }

    // 기산일을 걸친 휴가를 시작일 기간에서 전부 빼면 이번 기간은 과하게, 다음 기간은 덜 빠진다.
    @Test
    @DisplayName("기산일을 걸친 휴가는 시작일 기간과 다음 기간에서 나눠 뺀다")
    void leaveAcrossAnniversarySplitsBetweenStartAndNextPeriod() {
        // given: 2026 기간에 신청한 3일 연차 중 2일이 기산일 뒤(2027 기간) 몫
        LeaveRequest r = leave(annual, "3", 2026, "2");

        // when: 승인 차감
        LeaveCharges.charge(balanceService, r);

        // then: 2026 기간 1일, 2027 기간 2일 사용
        assertThat(balances.get(2026).getUsed()).isEqualByComparingTo("1");
        assertThat(balances.get(2027).getUsed()).isEqualByComparingTo("2");
    }

    // 다음 기간 몫이 0인데 다음 기간 잔액 행을 만들면 아직 부여 전인 빈 행이 생긴다.
    @Test
    @DisplayName("다음 기간 몫이 없으면 다음 기간 잔액은 건드리지 않는다")
    void noNextPeriodShareLeavesNextBalanceUntouched() {
        // given: 2026 기간 안에 끝나는 2일 연차
        LeaveRequest r = leave(annual, "2", 2026, "0");

        // when: 승인 차감
        LeaveCharges.charge(balanceService, r);

        // then: 2026 기간만 2일 사용, 2027 기간 잔액은 조회·생성하지 않음
        assertThat(balances.get(2026).getUsed()).isEqualByComparingTo("2");
        assertThat(balances).doesNotContainKey(2027);
        verify(balanceService, never()).getOrCreate(10L, 2027);
    }

    // 경조사처럼 연차에서 빼지 않는 휴가는 저장된 차감액이 0이므로 잔액을 아예 건드리지 않는다.
    @Test
    @DisplayName("연차를 차감하지 않는 종류는 차감도 환원도 하지 않는다")
    void nonDeductTypeNeitherChargesNorRestores() {
        // given: 차감액 0인 경조사 휴가
        LeaveRequest r = leave(condolence, "0", 2026, "0");

        // when: 승인 차감 뒤 취소 환원
        LeaveCharges.charge(balanceService, r);
        LeaveCharges.restore(balanceService, r);

        // then: 어느 기간의 잔액도 조회·변경하지 않음
        verifyNoInteractions(balanceService);
    }

    // 취소는 승인 때 기간별로 뺀 양을 그대로 각 기간에 돌려줘야 한다(한쪽에 몰아 돌려주면 잔액이 어긋남).
    @Test
    @DisplayName("취소하면 나눠 뺀 만큼 각 기간에 모두 돌려준다")
    void cancelRestoresEachPeriodsSplitShare() {
        // given: 2026 기간 1일 + 2027 기간 2일로 나눠 차감된 승인 휴가
        LeaveRequest r = leave(annual, "3", 2026, "2");
        LeaveCharges.charge(balanceService, r);

        // when: 취소 환원
        LeaveCharges.restore(balanceService, r);

        // then: 두 기간 모두 사용 0으로 돌아감
        assertThat(balances.get(2026).getUsed()).isZero();
        assertThat(balances.get(2027).getUsed()).isZero();
    }

    // 승인 뒤 휴가 기간 안의 날이 공휴일로 지정되면 줄어든 만큼만, 그날이 속한 기간에 돌려준다.
    @Test
    @DisplayName("일부 환원은 주어진 기간별 양만큼만 돌려준다")
    void partialRestoreReturnsOnlyGivenAmountsPerPeriod() {
        // given: 2026 기간 1일 + 2027 기간 2일로 나눠 차감된 승인 휴가
        LeaveRequest r = leave(annual, "3", 2026, "2");
        LeaveCharges.charge(balanceService, r);

        // when: 2027 기간 쪽 하루만 환원(그날이 공휴일로 바뀐 경우)
        LeaveCharges.restore(balanceService, r, BigDecimal.ZERO, BigDecimal.ONE);

        // then: 2026 기간 1일 그대로, 2027 기간 2일 → 1일
        assertThat(balances.get(2026).getUsed()).isEqualByComparingTo("1");
        assertThat(balances.get(2027).getUsed()).isEqualByComparingTo("1");
    }

    // 돌려줄 것이 없는 기간의 잔액 행을 괜히 조회·생성하지 않는다.
    @Test
    @DisplayName("환원할 양이 0이면 그 기간 잔액은 조회하지 않는다")
    void zeroRestoreSkipsBalanceLookup() {
        // given: 기산일을 걸친 승인 휴가
        LeaveRequest r = leave(annual, "3", 2026, "2");

        // when: 2026 기간 1일만 환원, 2027 기간은 0
        LeaveCharges.restore(balanceService, r, BigDecimal.ONE, BigDecimal.ZERO);

        // then: 2026 기간 잔액만 조회하고 2027 기간은 건드리지 않음
        verify(balanceService).getOrCreate(10L, 2026);
        verify(balanceService, never()).getOrCreate(10L, 2027);
    }

    // 예전에는 지금 종류 설정 기준으로 환원해, '연차와 무관'으로 바꾼 뒤 취소하면 연차가 돌아오지 않았다(commit f2c4249).
    @Test
    @DisplayName("승인 뒤 종류의 차감 방식이 연차와 무관으로 바뀌어도 취소하면 뺀 만큼 돌려준다")
    void cancelRestoresChargeEvenIfTypeBecameNonDeductAfterApproval() {
        // given: 연차로 3일(2026 기간 1일 + 2027 기간 2일) 차감된 승인 휴가
        LeaveRequest r = leave(annual, "3", 2026, "2");
        LeaveCharges.charge(balanceService, r);

        // when: 관리자가 연차 종류를 "연차와 무관"으로 바꾼 뒤 취소
        ReflectionTestUtils.setField(annual, "annualDeductionMode",
                com.company.leave.leave.domain.AnnualDeductionMode.NONE); // 관리자가 종류를 바꿈
        LeaveCharges.restore(balanceService, r);

        // then: 저장된 차감액대로 두 기간 모두 돌려받아 사용 0
        assertThat(balances.get(2026).getUsed()).isZero();
        assertThat(balances.get(2027).getUsed()).isZero();
    }

    // 오류 분석 H2: 정리된 지난 기간에 늦게 등록하면 소멸 3일 + 이번 기간 마이너스 상환으로 하루가 두 번 빠졌다.
    @Test
    @DisplayName("정리된 지난 기간에 늦게 등록하면 소멸된 몫에서 먼저 되살려 쓴다")
    void lateLeaveInClosedPeriodRevivesExpiredFirst() {
        // given: 2025 기간 15일 중 12일 사용, 기간이 끝나 3일 소멸. 지금은 2026 기간
        LeaveBalance previousBalance = balance(2025, "15", "12");
        previousBalance.expire(new BigDecimal("3"));
        setCurrentYear(2026);

        // when: 2025 기간에 1일 연차를 늦게 등록(강제 등록 등)
        LeaveCharges.charge(balanceService, leave(annual, "1", 2025, "0"));

        // then: 사용 13일, 소멸 3 → 2일로 하루를 되살려 씀, 남은 연차 0
        assertThat(previousBalance.getUsed()).isEqualByComparingTo("13");
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("2");
        assertThat(previousBalance.remaining()).isZero(); // 마이너스가 아니라 이번 기간에서 갚을 것도 없다
    }

    // 지난 기간에 남은 연차가 있으면 그것을 먼저 쓰고, 모자란 만큼만 소멸분에서 되살린다(필요 이상 되살리지 않음).
    @Test
    @DisplayName("지난 기간에 남겨 둔 연차가 있으면 그것부터 쓰고 모자란 만큼만 되살린다")
    void usesLeftoverInPastPeriodBeforeRevivingExpired() {
        // given: 2025 기간 15일 중 12일 사용, 2일만 소멸시켜 1일이 남아 있음. 지금은 2026 기간
        LeaveBalance previousBalance = balance(2025, "15", "12");
        previousBalance.expire(new BigDecimal("2")); // 결재 대기 1일 몫은 남겨 두고 소멸
        setCurrentYear(2026);

        // when: 2025 기간에 2일 연차 차감
        LeaveCharges.charge(balanceService, leave(annual, "2", 2025, "0"));

        // then: 남은 1일 + 소멸분에서 1일만 되살림(소멸 2 → 1), 남은 연차 0
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("1");
        assertThat(previousBalance.remaining()).isZero();
    }

    // 되살릴 수 있는 것은 소멸된 만큼뿐이다. 그 이상은 마이너스(당겨쓴 연차)로 남아 다음 기간에서 갚는다.
    @Test
    @DisplayName("되살릴 소멸분보다 많이 쓰면 나머지는 마이너스로 남는다")
    void usageBeyondRevivableExpiredGoesNegative() {
        // given: 2025 기간 15일 중 14일 사용, 1일 소멸. 지금은 2026 기간
        LeaveBalance previousBalance = balance(2025, "15", "14");
        previousBalance.expire(BigDecimal.ONE);
        setCurrentYear(2026);

        // when: 2025 기간에 3일 연차 차감
        LeaveCharges.charge(balanceService, leave(annual, "3", 2025, "0"));

        // then: 소멸 1일을 모두 되살리고 나머지 2일은 −2일로 남음
        assertThat(previousBalance.getExpired()).isZero();
        assertThat(previousBalance.remaining()).isEqualByComparingTo("-2");
    }

    // 되살리기는 이미 정리된 지난 기간에만 한다. 지금 기간의 소멸은 되살리지 않는다.
    // 지금 기간 소멸의 예로 2026-10-27 전 병가 기록을 쓴다: 그때는 병가 승인 때 1일 미만 잔여를 소멸시켰다(지금은 소멸 없음).
    @Test
    @DisplayName("지금 기간은 소멸분을 되살리지 않는다")
    void currentPeriodDoesNotReviveExpired() {
        // given: 2026 기간 15일 중 14.5일 사용, 옛 규칙의 병가 승인으로 남은 0.5일 소멸(남은 연차 0). 지금도 2026 기간
        LeaveBalance currentBalance = balance(2026, "15", "14.5");
        currentBalance.forfeit(new BigDecimal("0.5")); // 2026-10-27 전 병가 승인으로 소멸한 기록
        setCurrentYear(2026);

        // when: 2026 기간에 1일 연차 차감
        LeaveCharges.charge(balanceService, leave(annual, "1", 2026, "0"));

        // then: 소멸 0.5일 그대로, 남은 연차 −1일, 되살릴 소멸분은 조회조차 하지 않음
        assertThat(currentBalance.getExpired()).isEqualByComparingTo("0.5");
        assertThat(currentBalance.remaining()).isEqualByComparingTo("-1");
        verify(balanceService, never()).settledExpired(org.mockito.ArgumentMatchers.any());
    }

    // 그 해 기간 잔액 행을 부여·사용 일수로 미리 채운다.
    private LeaveBalance balance(int year, String granted, String used) {
        LeaveBalance b = balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        return b;
    }

    /** 오늘이 속한 기간. 정리된 지난 기간의 소멸분은 병가 소멸 없이 전부 기간 정리로 생긴 것으로 본다. */
    private void setCurrentYear(int year) {
        lenient().when(balanceService.currentYear(10L)).thenReturn(year);
        lenient().when(balanceService.settledExpired(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.<LeaveBalance>getArgument(0).getExpired());
    }

    // 2027-03-12(금)~03-16(화) 휴가. 종류·차감액·시작일 기간·다음 기간 몫만 바꿔 가며 쓴다.
    private LeaveRequest leave(LeaveType type, String deducted, int year, String nextPart) {
        LeaveRequest r = new LeaveRequest(employee, type, LocalDate.of(2027, 3, 12), LocalDate.of(2027, 3, 16),
                new BigDecimal(deducted), new BigDecimal(deducted), year, "사유");
        r.assignPeriods(year, new BigDecimal(nextPart));
        return r;
    }
}
