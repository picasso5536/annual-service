package com.company.leave.leave.accrual;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 근속 가산 연차(정책: N년마다 +M일, 최대 일수)와 장기근속 포상(근속 N년이 되는 기간에 한 번).
 * 연차 기간은 입사일 기준이고, 근속 연수는 기간 시작일(입사 기념일)에 센다. 2월 29일 입사자는 평년 2월 28일이 기념일.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 2장(부여 표, 포상은 상한과 별개), 포상을 부여 일수에 다시 넣은 커밋 3b9d2c3.
 * 포상 규칙 조회({@code ServiceAwardLookup})는 근속 연수 → 포상 일수 맵으로 대신한다.
 */
@DisplayName("근속 가산·장기근속 포상")
class SeniorityAndServiceAwardTest {

    private final LeaveAccrualCalculator accrual = new LeaveAccrualCalculator();

    /** 기본 15일, step 년마다 +increment 일, 최대 max 일(입사일 기준). */
    private static LeavePolicy policy(int step, String increment, String max) {
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.HIRE_DATE, 1, 1,
                BigDecimal.valueOf(15), step, new BigDecimal(increment), new BigDecimal(max),
                true, 11,
                false, true, false, 0, 0, 0,
                true));
        return p;
    }

    // 준비: "근속 N년 → 포상 일수" 맵을 포상 규칙으로 쓰는 기간 계산기(맵에 없는 근속은 포상 0)
    private LeavePeriodCalculator calculator(Map<Integer, String> awardRules) {
        return new LeavePeriodCalculator(accrual, new WorkdayCalculator(),
                years -> new BigDecimal(awardRules.getOrDefault(years, "0")));
    }

    /** 근속 가산: 2010-03-02 입사자, 포상 규칙 없음. 정책 화면에서 바꾼 주기·가산량·상한이 그대로 반영되는지 본다. */
    @Nested
    @DisplayName("근속 가산")
    class SeniorityBonus {

        private final LocalDate hireDate = LocalDate.of(2010, 3, 2);
        private final LeavePeriodCalculator periods = calculator(Map.of());

        // 가산식 기본 + 가산량 × (근속-1)/주기 에서 단계가 바뀌는 근속(3→4년, 6→7년) 경계를 본다.
        @Test
        @DisplayName("세 해마다 2일씩 더한다")
        void addsTwoDaysEveryThreeYears() {
            // given: 3년마다 2일, 상한 30일
            LeavePolicy p = policy(3, "2", "30");
            // when & then: 기간 시작일 근속: 1~3년 15일, 4~6년 17일, 7~9년 19일
            assertThat(periods.entitlement(hireDate, 2011, p)).isEqualByComparingTo("15"); // 1년
            assertThat(periods.entitlement(hireDate, 2013, p)).isEqualByComparingTo("15"); // 3년
            assertThat(periods.entitlement(hireDate, 2014, p)).isEqualByComparingTo("17"); // 4년
            assertThat(periods.entitlement(hireDate, 2016, p)).isEqualByComparingTo("17"); // 6년
            assertThat(periods.entitlement(hireDate, 2017, p)).isEqualByComparingTo("19"); // 7년
        }

        // 상한(최대 일수)을 기본 25일이 아닌 값으로 바꿔도 그 값에서 멈추는지 본다.
        @Test
        @DisplayName("최대 일수를 넘지 않는다")
        void doesNotExceedMaxDays() {
            // given: 1년마다 1일, 상한 20일
            LeavePolicy p = policy(1, "1", "20");
            // when & then: 5년 19일, 6년 20일, 16년도 20일
            assertThat(periods.entitlement(hireDate, 2015, p)).isEqualByComparingTo("19"); // 5년: 15 + 4
            assertThat(periods.entitlement(hireDate, 2016, p)).isEqualByComparingTo("20"); // 6년: 15 + 5
            assertThat(periods.entitlement(hireDate, 2026, p)).isEqualByComparingTo("20"); // 16년: 상한
        }

        // 근속은 오늘이 아니라 기간 시작일에 세므로, 기념일 전날 날짜는 앞 기간(앞 근속)에 속한다.
        @Test
        @DisplayName("기념일 전날까지는 앞 기간의 근속으로 센다")
        void usesPreviousSeniorityUntilDayBeforeAnniversary() {
            // given: 2년마다 1일, 상한 25일
            LeavePolicy p = policy(2, "1", "25");
            // when & then: 2026-03-01 은 2025 기간(근속 15년, 22일), 2026-03-02 부터 2026 기간(근속 16년, 22일 → 17년부터 23일)
            assertThat(periods.yearOf(hireDate, LocalDate.of(2026, 3, 1), p)).isEqualTo(2025);
            assertThat(periods.yearOf(hireDate, LocalDate.of(2026, 3, 2), p)).isEqualTo(2026);
            assertThat(periods.entitlement(hireDate, 2025, p)).isEqualByComparingTo("22");
            assertThat(periods.entitlement(hireDate, 2026, p)).isEqualByComparingTo("22");
            assertThat(periods.entitlement(hireDate, 2027, p)).isEqualByComparingTo("23");
        }

        // 가산량은 소수(0.5일)도 허용되므로 정수로 반올림하지 않고 더해야 한다.
        @Test
        @DisplayName("소수 가산도 그대로 더한다")
        void addsFractionalBonusAsIs() {
            // given: 2년마다 0.5일, 상한 25일
            LeavePolicy p = policy(2, "0.5", "25");
            // when & then: 5·6년 16일, 7년 16.5일
            assertThat(periods.entitlement(hireDate, 2015, p)).isEqualByComparingTo("16"); // 5년: 15 + 0.5*2
            assertThat(periods.entitlement(hireDate, 2016, p)).isEqualByComparingTo("16"); // 6년: (6-1)/2 = 2단계
            assertThat(periods.entitlement(hireDate, 2017, p)).isEqualByComparingTo("16.5"); // 7년: 3단계
        }
    }

    /** 2016-02-29 입사자: 평년 기념일(2/28)에 근속이 늘어야 가산·포상이 하루 늦거나 빠지지 않는다. */
    @Nested
    @DisplayName("2월 29일 입사자")
    class LeapDayHire {

        private final LocalDate hireDate = LocalDate.of(2016, 2, 29);
        private final LeavePolicy p = policy(2, "1", "25");

        // Period.between 을 쓰던 시절 평년 2/28 에 근속이 1년 모자라 10년 포상이 빠질 수 있던 경계다.
        @Test
        @DisplayName("평년 2월 28일에 근속이 한 해 늘어 가산과 포상이 그날부터 적용된다")
        void seniorityGrowsOnFeb28InCommonYearWithBonusAndAward() {
            // given: 근속 10년에 5일 포상 규칙
            LeavePeriodCalculator periods = calculator(Map.of(10, "5"));
            // when & then: 2026-02-28(평년)에 근속 10년: 15 + (10-1)/2 = 19, 포상 5 → 24
            assertThat(periods.startOf(hireDate, 2026, p)).isEqualTo(LocalDate.of(2026, 2, 28));
            assertThat(LeaveAccrualCalculator.completedYears(hireDate, LocalDate.of(2026, 2, 28))).isEqualTo(10);
            assertThat(periods.serviceAward(hireDate, 2026, p)).isEqualByComparingTo("5");
            assertThat(periods.entitlement(hireDate, 2026, p)).isEqualByComparingTo("24");
            assertThat(periods.entitlement(hireDate, 2025, p)).isEqualByComparingTo("19"); // 9년, 포상 없음
        }
    }

    /** 장기근속 포상: 2016-07-01 입사자, 근속 5년 3일·10년 5일 규칙. */
    @Nested
    @DisplayName("장기근속 포상")
    class LongServiceAward {

        private final LocalDate hireDate = LocalDate.of(2016, 7, 1);
        private final LeavePolicy p = policy(2, "1", "25");
        private final LeavePeriodCalculator periods = calculator(Map.of(5, "3", 10, "5"));

        // 포상은 "N년 이상 매년"이 아니라 근속 N년이 되는 그 기간에 한 번만 준다(policy-overview 2장).
        @Test
        @DisplayName("근속 N년이 되는 기간에만 한 번 더한다")
        void addsOnceOnlyInPeriodReachingNYears() {
            // when & then: 4·6년 기간은 0, 5년 기간 3일, 10년 기간 5일
            assertThat(periods.serviceAward(hireDate, 2020, p)).isZero();               // 4년
            assertThat(periods.serviceAward(hireDate, 2021, p)).isEqualByComparingTo("3"); // 5년
            assertThat(periods.serviceAward(hireDate, 2022, p)).isZero();               // 6년
            assertThat(periods.serviceAward(hireDate, 2026, p)).isEqualByComparingTo("5"); // 10년
            // 부여 일수 = 근속 연차 + 포상: 5년 17 + 3, 10년 19 + 5
            assertThat(periods.entitlement(hireDate, 2021, p)).isEqualByComparingTo("20");
            assertThat(periods.entitlement(hireDate, 2026, p)).isEqualByComparingTo("24");
        }

        // 포상은 상한을 적용한 뒤에 더하므로 부여 일수가 상한을 넘을 수 있다(policy-overview 2장 "상한과 별개").
        @Test
        @DisplayName("포상은 최대 일수와 별개로 더한다")
        void awardIsAddedBeyondMaxDays() {
            // given: 1년마다 1일, 상한 16일
            LeavePolicy cappedPolicy = policy(1, "1", "16");
            // when & then: 근속 10년 기간 = 상한 16 + 포상 5 = 21일
            assertThat(periods.entitlement(hireDate, 2026, cappedPolicy)).isEqualByComparingTo("21"); // 상한 16 + 포상 5
        }

        // 입사 첫 기간(근속 0년)에는 규칙이 있어도 포상하지 않는다. 근속 1년 규칙은 둘째 기간에 적용된다.
        @Test
        @DisplayName("입사 첫 기간에는 포상이 없다")
        void noAwardInFirstPeriod() {
            // given: 근속 0년 9일·1년 2일이라는 극단적인 규칙
            LeavePeriodCalculator firstYearAwardCalculator = calculator(Map.of(0, "9", 1, "2"));
            // when & then: 2016 첫 기간 0, 2017 기간(근속 1년) 2일
            assertThat(firstYearAwardCalculator.serviceAward(hireDate, 2016, p)).isZero();
            assertThat(firstYearAwardCalculator.serviceAward(hireDate, 2017, p)).isEqualByComparingTo("2"); // 근속 1년 규칙은 적용
        }

        // 기본 포상 규칙은 삭제됐다(3b9d2c3). 관리자가 등록하지 않으면 포상 없이 근속 연차만 준다.
        @Test
        @DisplayName("규칙이 없으면 포상은 0이다")
        void awardIsZeroWithoutRules() {
            // given: 포상 규칙 조회가 없는 계산기
            LeavePeriodCalculator noAwardCalculator = new LeavePeriodCalculator(accrual, new WorkdayCalculator());
            // when & then: 근속 5년 기간 포상 0, 부여 17일
            assertThat(noAwardCalculator.serviceAward(hireDate, 2021, p)).isZero();
            assertThat(noAwardCalculator.entitlement(hireDate, 2021, p)).isEqualByComparingTo("17");
        }
    }
}
