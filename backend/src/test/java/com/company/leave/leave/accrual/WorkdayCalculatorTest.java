package com.company.leave.leave.accrual;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 휴가 일수·차감액 계산. 휴가 신청(LeaveRequestService)과 공휴일 반영 재계산(HolidayImpactService)이 함께 쓴다.
 * 기준 주: 2027-05-03(월) ~ 2027-05-09(일).
 *
 * <p>지키는 규칙(docs/policy/policy-overview.md 4장 "단위"): 종일은 주말·공휴일을 뺀 근무일 수, 반차 0.5일,
 * 시간차 1시간 = 0.125일. 기록 일수(얼마나 쉬었나)와 차감액(연차에서 얼마나 빼나)은 따로 계산한다.
 */
@DisplayName("근무일·차감 계산")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WorkdayCalculatorTest {

    private static final LocalDate MON = LocalDate.of(2027, 5, 3);
    private static final LocalDate WED = LocalDate.of(2027, 5, 5);
    private static final LocalDate SUN = LocalDate.of(2027, 5, 9);

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType 오전반차 = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
    private final LeaveType 병가 = new LeaveType("SICK", "병가", new BigDecimal("0.0"), false, false, false, "#000", 5);

    private final WorkdayCalculator calculator = new WorkdayCalculator();

    // 월~일 한 주에서 토·일은 근무일이 아니다.
    @Test
    void 주말은_근무일이_아니다() {
        // when & then: 월~일 7일 중 근무일 5일
        assertThat(calculator.countWorkdays(MON, SUN, Set.of())).isEqualTo(5);
    }

    // 공휴일 목록에 든 평일도 근무일이 아니다. 공휴일이 아니면 같은 날이 다시 근무일이다.
    @Test
    void 공휴일은_근무일에서_뺀다() {
        // when & then: 월·수가 공휴일이면 근무일 3일, 수요일은 공휴일일 때만 근무일이 아님
        assertThat(calculator.countWorkdays(MON, SUN, Set.of(MON, WED))).isEqualTo(3);
        assertThat(calculator.isWorkday(WED, Set.of(WED))).isFalse();
        assertThat(calculator.isWorkday(WED, Set.of())).isTrue();
    }

    // 종일 휴가는 달력일이 아니라 근무일만 센다(주말·공휴일은 쉬어도 연차가 아니다).
    @Test
    void 종일_휴가_일수는_주말과_공휴일을_뺀_근무일_수다() {
        // when & then: 월~일 연차, 수요일 공휴일 → 4일
        assertThat(calculator.computeLeaveDays(MON, SUN, 연차, Set.of(WED))).isEqualByComparingTo("4");
    }

    // 반차는 단위 일수 0.5일이다. 공휴일에 신청했는지는 이 계산이 아니라 근무일 검사에서 막아야 한다.
    @Test
    void 반차_일수는_날짜와_관계없이_0_5일이다() {
        // when & then: 공휴일인 수요일 오전 반차도 기록 일수는 0.5일
        // 근무일 여부는 countWorkdays/isWorkday 로 따로 판단해야 한다
        assertThat(calculator.computeLeaveDays(WED, WED, 오전반차, Set.of(WED))).isEqualByComparingTo("0.5");
    }

    // 종일 종류의 차감액은 근무일 수 × 그 종류의 하루당 차감(관리자가 1.0 이 아닌 값으로 정할 수 있다).
    @Test
    void 종일_휴가_차감액은_일수_곱하기_유형_차감값이다() {
        // when & then: 연차 3일 → 3일 차감
        assertThat(calculator.deductionFor(연차, new BigDecimal("3"))).isEqualByComparingTo("3");

        // given: 하루당 0.5일만 빼는 종일 종류
        LeaveType 절반_차감 = new LeaveType("HALF_RATE", "절반 차감", new BigDecimal("0.5"), true, false, true, "#000", 9);
        // when & then: 4일 쉬면 2일 차감
        assertThat(calculator.deductionFor(절반_차감, new BigDecimal("4"))).isEqualByComparingTo("2");
    }

    // 반차는 일수를 곱하지 않고 종류의 차감값(0.5일) 그대로 뺀다.
    @Test
    void 반차_차감액은_일수와_관계없이_유형_차감값이다() {
        // when & then: 오전 반차 0.5일 → 0.5일 차감
        assertThat(calculator.deductionFor(오전반차, new BigDecimal("0.5"))).isEqualByComparingTo("0.5");
    }

    // 시간차는 시간 × 0.125일이고, 기록 일수에서 시간 수를 되살릴 수 있어야 한다. 시간 수 없이 계산하면 오류다.
    @Test
    void 시간차는_시간마다_0_125일이고_시간_수가_없으면_계산할_수_없다() {
        // given: 시간당 0.125일 차감하는 시간차 종류
        LeaveType 시간차 = new LeaveType("HOURLY", "시간차", new BigDecimal("0.125"), true, DayPortion.HOURLY,
                true, false, "#000", 3);

        // when: 수요일 3시간
        BigDecimal days = calculator.computeLeaveDays(WED, WED, 시간차, Set.of(), 3);

        // then: 0.375일 기록·0.375일 차감, 다시 3시간으로 환산, 시간 수가 없으면 IllegalArgumentException
        assertThat(days).isEqualByComparingTo("0.375");
        assertThat(calculator.deductionFor(시간차, days)).isEqualByComparingTo("0.375");
        assertThat(WorkdayCalculator.hoursOf(days)).isEqualTo(3);
        assertThatThrownBy(() -> calculator.computeLeaveDays(WED, WED, 시간차, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // 연차와 무관한 종류(여기서는 연차 비차감으로 만든 병가)는 며칠을 쉬어도 연차에서 빼지 않는다.
    @Test
    void 연차를_차감하지_않는_유형은_차감액이_0이다() {
        // when & then: 병가 3일 → 차감 0
        assertThat(calculator.deductionFor(병가, new BigDecimal("3"))).isEqualByComparingTo("0");
    }
}
