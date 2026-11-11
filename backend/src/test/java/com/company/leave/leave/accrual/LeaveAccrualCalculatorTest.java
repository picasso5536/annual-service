package com.company.leave.leave.accrual;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 연차 부여 일수 계산기({@code LeaveAccrualCalculator}): 근로기준법 제60조 기반 순수 계산.
 *
 * <p>지키는 규칙(docs/policy/policy-overview.md 2장): 1년 미만은 1개월 개근마다 1일(최대 11일),
 * 1년 이상 15일, 3년부터 2년마다 1일 가산, 상한 25일(1년 미만 월차에도 적용, 2026-11-11), 회계연도 기준 도중 입사는 남은 기간 비례.
 * 회계연도 시작일이 그 달에 없는 날이면 말일로 보는 보정은 커밋 34f5659.
 * 기준일(asOf)에 어느 날짜를 넣을지는 {@code LeavePeriodCalculator} 가 정하고, 여기서는 기준일이 주어졌을 때의 일수만 본다.
 */
class LeaveAccrualCalculatorTest {

    private final LeaveAccrualCalculator calc = new LeaveAccrualCalculator();

    // 준비: 기본 정책(입사일 기준, 15일·2년마다 1일·상한 25일·월차 최대 11일)
    private LeavePolicy hireDatePolicy() {
        return LeavePolicy.createDefault(); // 기본이 HIRE_DATE
    }

    // 준비: 같은 일수 규칙에 1월 1일 시작 회계연도 기준
    private LeavePolicy fiscalPolicy() {
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.FISCAL_YEAR, 1, 1,
                BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                true, 11,
                false, true, false, 0, 0, 0,
                true));
        return p;
    }

    // 커밋 34f5659: 4월 31일 같은 없는 날이 저장돼 있으면 LocalDate 생성에서 예외가 나 부여 배치가 멈출 수 있었다.
    @Test
    @DisplayName("회계연도 시작일이 그 달에 없는 날(4월 31일)로 저장돼 있어도 말일로 보고 계산한다")
    void fiscalStartDayMissingInMonthFallsToLastDay() {
        // given: 회계연도 시작일이 4월 31일로 저장된 정책
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.FISCAL_YEAR, 4, 31,
                BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                true, 11,
                false, true, false, 0, 0, 0,
                true));

        // when & then: 시작일은 4월 30일로 보고, 4/29 는 전년 회계연도, 2020-01-01 입사자는 근속 6년 → 17일
        assertThat(calc.currentFiscalStart(LocalDate.of(2026, 5, 10), p)).isEqualTo(LocalDate.of(2026, 4, 30));
        assertThat(calc.currentFiscalStart(LocalDate.of(2026, 4, 29), p)).isEqualTo(LocalDate.of(2025, 4, 30));
        assertThat(calc.annualEntitlement(LocalDate.of(2020, 1, 1), LocalDate.of(2026, 5, 10), p))
                .isEqualByComparingTo("17");
    }

    /** 입사일 기준: 기준일에 채운 근속으로 일수를 정한다. */
    @Nested
    @DisplayName("입사일 기준")
    class HireDateBasis {

        // 1년 미만 월차: 기준일까지 채운 개월 수만큼 주고, 정책의 월차 상한(기본 11일)을 넘지 않는다.
        @Test
        @DisplayName("입사 1년 미만은 개근 개월수만큼(최대 11일) 부여")
        void underOneYear() {
            // given: 2025-01-01 입사
            LocalDate hire = LocalDate.of(2025, 1, 1);
            // when & then: 7/1 기준 6개월 → 6일, 12/1 기준 11개월 → 11일
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 7, 1), hireDatePolicy()))
                    .isEqualByComparingTo("6");
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 12, 1), hireDatePolicy()))
                    .isEqualByComparingTo("11");
            // when & then: 1주년 전날(12/31)이 1년 미만의 마지막 날이고 그때도 11일(12개월째는 곧 1주년이라 15일로 넘어간다)
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 12, 31), hireDatePolicy()))
                    .isEqualByComparingTo("11");

            // given: 월차 상한을 5일로 줄인 정책
            LeavePolicy cap5 = LeavePolicy.createDefault();
            cap5.apply(new LeavePolicy.Settings(
                    GrantBasis.HIRE_DATE, 1, 1,
                    BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                    true, 5,
                    false, true, false, 0, 0, 0,
                    true));
            // when & then: 6개월을 채워도 상한 5일에서 멈춘다
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 7, 1), cap5)).isEqualByComparingTo("5");
        }

        // 근속 1년을 채운 날부터 월차가 아니라 기본 연차 15일이 된다.
        @Test
        @DisplayName("입사 1년 시점은 15일")
        void oneYear() {
            // given: 2025-01-01 입사
            LocalDate hire = LocalDate.of(2025, 1, 1);
            // when & then: 정확히 1년 되는 2026-01-01 기준 15일
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2026, 1, 1), hireDatePolicy()))
                    .isEqualByComparingTo("15");
        }

        // 가산식 15 + (근속-1)/2: 3년 16일, 5년 17일(policy-overview 2장 표).
        @Test
        @DisplayName("3년차 16일, 5년차 17일 (2년마다 1일 가산)")
        void seniorityBonus() {
            // when & then: 2026-01-01 기준 근속 3년 → 16일, 근속 5년 → 17일
            assertThat(calc.annualEntitlement(
                    LocalDate.of(2023, 1, 1), LocalDate.of(2026, 1, 1), hireDatePolicy()))
                    .isEqualByComparingTo("16");
            assertThat(calc.annualEntitlement(
                    LocalDate.of(2021, 1, 1), LocalDate.of(2026, 1, 1), hireDatePolicy()))
                    .isEqualByComparingTo("17");
        }

        // 가산 계산값(26년 → 27일)이 상한 25일을 넘으면 25일로 자른다.
        @Test
        @DisplayName("장기근속은 최대 25일로 제한")
        void cappedAt25() {
            // when & then: 2000-01-01 입사, 2026-01-01 기준 근속 26년 → 25일
            assertThat(calc.annualEntitlement(
                    LocalDate.of(2000, 1, 1), LocalDate.of(2026, 1, 1), hireDatePolicy()))
                    .isEqualByComparingTo("25");
        }

        // 2026-11-11 선임 예시: 가산량을 크게 잡으면 3년차에 15 + 11 = 26일이 계산된다. 상한 25일에서 잘려야 한다.
        @Test
        @DisplayName("가산 일수가 커서 3년차 계산값이 26일이어도 상한 25일로 자른다")
        void largeIncrementIsCappedAtMax() {
            // given: 기본 15일, 2년마다 11일 가산, 상한 25일
            LeavePolicy bigIncrement = policyWith(BigDecimal.valueOf(15), BigDecimal.valueOf(11), BigDecimal.valueOf(25));

            // when & then: 2023-01-01 입사, 2026-01-01 기준 근속 3년 → 계산 26일, 25일로 자름
            assertThat(calc.annualEntitlement(LocalDate.of(2023, 1, 1), LocalDate.of(2026, 1, 1), bigIncrement))
                    .isEqualByComparingTo("25");
        }

        // 2026-11-11 사용자 결정: 1년 미만 월차도 연차 상한을 넘지 않는다. 전에는 상한 0일이어도 월차가 11일까지 쌓였다.
        // 지금은 상한을 15일 아래로 저장할 수 없지만(2026-11-17), 그 전에 저장된 정책 값에도 안전한지 비정상 값으로 본다.
        @Test
        @DisplayName("연차 상한이 0일이면 1년 미만 월차도 0일, 상한 5일이면 월차도 5일까지만 쌓인다")
        void monthlyAccrualIsCappedAtMax() {
            // given: 기본 0일·상한 0일 정책, 상한만 5일인 정책(월차 상한은 둘 다 11일)
            LeavePolicy zeroCap = policyWith(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ZERO);
            LeavePolicy cap5 = policyWith(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.valueOf(5));
            LocalDate hire = LocalDate.of(2025, 1, 1);

            // when & then: 상한 0일 → 8개월을 채워도 0일, 근속 5년도 0일
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 9, 1), zeroCap)).isEqualByComparingTo("0");
            assertThat(calc.annualEntitlement(LocalDate.of(2021, 1, 1), LocalDate.of(2026, 1, 1), zeroCap))
                    .isEqualByComparingTo("0");
            // when & then: 상한 5일 → 8개월을 채워도 5일, 3개월이면 그대로 3일
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 9, 1), cap5)).isEqualByComparingTo("5");
            assertThat(calc.annualEntitlement(hire, LocalDate.of(2025, 4, 1), cap5)).isEqualByComparingTo("3");
        }

        // 준비: 입사일 기준, 2년마다 가산, 월차 켜짐·월차 상한 11일에 기본·가산·상한만 바꾼 정책
        private LeavePolicy policyWith(BigDecimal base, BigDecimal increment, BigDecimal max) {
            LeavePolicy p = LeavePolicy.createDefault();
            p.apply(new LeavePolicy.Settings(
                    GrantBasis.HIRE_DATE, 1, 1,
                    base, 2, increment, max,
                    true, 11,
                    false, true, false, 0, 0, 0,
                    true));
            return p;
        }
    }

    /** 회계연도 기준: 그 회계연도 안에서 입사했는지, 그 전에 입사했는지로 나뉜다. */
    @Nested
    @DisplayName("회계연도 기준")
    class FiscalBasis {

        // 회계연도 도중 입사자는 입사일부터 회계연도 끝까지 일한 비율만큼 기본 연차를 준다(소수 첫째 자리 반올림).
        @Test
        @DisplayName("연도 중 입사자는 잔여 기간 비례 부여")
        void proportionalFirstYear() {
            // given: 1/1 시작 회계연도, 2026-07-01 입사
            LocalDate hire = LocalDate.of(2026, 7, 1);
            // when: 같은 회계연도 안인 7/6 기준
            BigDecimal result = calc.annualEntitlement(hire, LocalDate.of(2026, 7, 6), fiscalPolicy());
            // then: 15 * 184/365 ≈ 7.6
            assertThat(result).isEqualByComparingTo("7.6");
        }

        // 2026-11-06: 지금은 저장에서 막지만, 그 전에 기본 연차 > 상한으로 저장된 정책이 있으면 비례 부여가 상한을 보지 않아
        // 회계연도 첫날 입사자가 기본 연차를 다 받았다(상한 25일인데 30일).
        @Test
        @DisplayName("기본 연차가 상한보다 크게 저장돼 있어도 연도 중 입사자는 상한까지만 받는다")
        void proportionalFirstYearIsCappedAtMax() {
            // given: 1/1 시작 회계연도, 기본 30일·상한 25일로 저장된 정책
            LeavePolicy p = LeavePolicy.createDefault();
            p.apply(new LeavePolicy.Settings(
                    GrantBasis.FISCAL_YEAR, 1, 1,
                    BigDecimal.valueOf(30), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                    true, 11,
                    false, true, false, 0, 0, 0,
                    true));
            // when: 회계연도 첫날(2026-01-01) 입사자의 같은 날 기준 연차
            BigDecimal result = calc.annualEntitlement(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 1), p);
            // then: 30 * 365/365 = 30 이 아니라 상한 25일
            assertThat(result).isEqualByComparingTo("25");
        }

        // 이전 회계연도에 입사했으면 비례가 아니라 회계연도 시작일의 근속(최소 1년)으로 준다.
        @Test
        @DisplayName("회계연도 시작 이전 입사자는 근속 기준 부여")
        void fullYearAfterFirst() {
            // given: 2024-03-01 입사
            LocalDate hire = LocalDate.of(2024, 3, 1);
            // when: 2026-06-01 기준(회계연도 시작 2026-01-01 에 근속 1년)
            BigDecimal result = calc.annualEntitlement(hire, LocalDate.of(2026, 6, 1), fiscalPolicy());
            // then: 기본 연차 15일
            assertThat(result).isEqualByComparingTo("15");
        }
    }
}
