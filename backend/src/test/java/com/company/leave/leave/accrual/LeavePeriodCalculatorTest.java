package com.company.leave.leave.accrual;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.leave.domain.LeaveType;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 연차 기간(회차) 계산. 입사일 기준이면 입사 기념일 ~ 다음 기념일 전날, 회계연도 기준이면 회계연도.
 *
 * <p>{@code LeavePeriodCalculator} 는 잔액({@code leave_balances.year})과 휴가({@code applied_year})가 가리키는
 * "그 해에 시작한 연차 기간"을 정하고, 기간별 부여 일수와 기산일을 걸친 휴가의 다음 기간 몫을 계산한다.
 * 규칙 출처: docs/policy/policy-overview.md 1장(기산일)·2장(부여), 입사일 기준 전환 커밋 bb28537,
 * 회계연도 도중 입사 비례 부여는 오류 분석 H1(3c14f12), 고정 시계 경계 테스트는 afe97f3.
 */
@DisplayName("연차 기간 계산")
class LeavePeriodCalculatorTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    // 공통 준비: 시계 없이(실제 한국 시각) 만든 계산기, 기본 정책(입사일 기준·15일·2년마다 1일·상한 25일·월차 11일)
    private final LeavePeriodCalculator periods =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator());
    private final LeavePolicy hireDate = LeavePolicy.createDefault(); // 기본이 입사일 기준

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
    private final LeaveType condolence = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 3);

    /** 입사일 기준 정책: 2021-07-05 입사자의 기간 경계와 부여 일수. */
    @Nested
    @DisplayName("입사일 기준")
    class HireDateBasis {

        private final LocalDate joinDate = LocalDate.of(2021, 7, 5);

        // 연차 기간은 달력 연도가 아니라 입사 기념일부터 1년이다(policy-overview 1장).
        @Test
        @DisplayName("기간은 입사 기념일부터 다음 기념일 전날까지다")
        void periodRunsFromHireAnniversaryToDayBeforeNext() {
            // when: 2026년에 시작하는 기간
            LeavePeriodCalculator.Period p = periods.period(joinDate, 2026, hireDate);

            // then: 2026-07-05 ~ 2027-07-04
            assertThat(p.start()).isEqualTo(LocalDate.of(2026, 7, 5));
            assertThat(p.end()).isEqualTo(LocalDate.of(2027, 7, 4));
        }

        // 기념일 하루 차이로 어느 기간에서 차감할지가 갈리는 경계. 1월 초는 아직 전년도에 시작한 기간이다.
        @Test
        @DisplayName("기념일 전날은 앞 기간이고 기념일 당일부터 새 기간이다")
        void dayBeforeAnniversaryIsPreviousAndAnniversaryStartsNew() {
            // when & then: 7/4 는 2025년 기간, 7/5 부터 2026년 기간, 1/2 도 2025년 기간
            assertThat(periods.yearOf(joinDate, LocalDate.of(2026, 7, 4), hireDate)).isEqualTo(2025);
            assertThat(periods.yearOf(joinDate, LocalDate.of(2026, 7, 5), hireDate)).isEqualTo(2026);
            assertThat(periods.yearOf(joinDate, LocalDate.of(2026, 1, 2), hireDate)).isEqualTo(2025);
        }

        // 입사 전 날짜를 계산하면 2020년 기간(존재하지 않는 기간)이 나오지 않게 첫 기간으로 묶는다.
        @Test
        @DisplayName("입사 전 날짜는 첫 기간으로 본다")
        void dateBeforeHireBelongsToFirstPeriod() {
            // when & then: 2021-07-05 입사자의 2021-01-04 는 첫 기간(2021)
            assertThat(periods.yearOf(joinDate, LocalDate.of(2021, 1, 4), hireDate)).isEqualTo(2021);
        }

        // 입사일이 비어 있는 데이터가 있어도 계산이 깨지지 않도록 달력 연도로 대신한다.
        @Test
        @DisplayName("입사일이 없으면 달력 연도로 본다")
        void usesCalendarYearWithoutHireDate() {
            // when & then: 3월 날짜는 2026년 기간, 2026년 기간은 12월 31일에 끝남
            assertThat(periods.yearOf(null, LocalDate.of(2026, 3, 2), hireDate)).isEqualTo(2026);
            assertThat(periods.period(null, 2026, hireDate).end()).isEqualTo(LocalDate.of(2026, 12, 31));
        }

        // 1년 미만 첫 기간은 1개월 개근마다 1일(월차), 다음 기간부터는 근속 연차 15일(policy-overview 2장).
        // "오늘"은 고정 시계(2026-10-21 한국 시각)로 정해 자정·월말에 돌려도 결과가 같게 한다.
        @Test
        @DisplayName("첫 기간은 오늘까지 쌓인 월차 다음 기간은 기념일 기준 근속 연차다")
        void firstPeriodIsMonthlyAccruedAndNextIsSeniorityAnnual() {
            // given: 오늘이 2026-10-21 인 계산기, 7개월 전(2026-03-21) 입사
            LeavePeriodCalculator fixed = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    ServiceAwardLookup.NONE, com.company.leave.leave.TestClock.CLOCK);
            LocalDate newHire = LocalDate.of(2026, 3, 21);

            // when & then: 첫 기간은 오늘까지 7개월 → 7일, 다음 기간은 근속 1년 → 15일
            assertThat(fixed.entitlement(newHire, 2026, hireDate)).isEqualByComparingTo("7");
            assertThat(fixed.entitlement(newHire, 2027, hireDate)).isEqualByComparingTo("15");
        }

        // 근속 연수는 오늘이 아니라 기간 시작일(입사 기념일)에 센다(policy-overview 2장).
        @Test
        @DisplayName("근속 가산은 기간 시작일의 근속 연수로 정한다")
        void seniorityBonusUsesYearsAtPeriodStart() {
            // when & then: 2026-07-05 시작 기간: 근속 5년 → 15 + (5-1)/2 = 17
            assertThat(periods.entitlement(joinDate, 2026, hireDate)).isEqualByComparingTo("17");
        }
    }

    /** 2020-02-29 입사자: 평년에는 2월 28일을 기념일로 본다(policy-overview 1장). */
    @Nested
    @DisplayName("2월 29일 입사자")
    class LeapDay {

        private final LocalDate joinDate = LocalDate.of(2020, 2, 29);

        // 평년에는 2월 29일이 없으므로 2월 28일부터 새 기간, 윤년에는 2월 29일부터다.
        @Test
        @DisplayName("평년에는 2월 28일부터 새 기간이다")
        void newPeriodStartsFeb28InCommonYear() {
            // when & then: 2026(평년) 기간은 2/28 시작, 2028(윤년) 기간은 2/29 시작, 2/27 은 앞 기간
            assertThat(periods.startOf(joinDate, 2026, hireDate)).isEqualTo(LocalDate.of(2026, 2, 28));
            assertThat(periods.startOf(joinDate, 2028, hireDate)).isEqualTo(LocalDate.of(2028, 2, 29));
            assertThat(periods.yearOf(joinDate, LocalDate.of(2026, 2, 27), hireDate)).isEqualTo(2025);
            assertThat(periods.yearOf(joinDate, LocalDate.of(2026, 2, 28), hireDate)).isEqualTo(2026);
        }

        // 과거 버그(bb28537에서 수정): Period.between 은 평년 2/28 에 근속을 1년 적게 세어 가산이 하루 모자랐다.
        @Test
        @DisplayName("평년 기념일에 근속 1년을 채운 것으로 본다")
        void commonYearAnniversaryCompletesOneYear() {
            // when & then: 2025-02-28 시작 기간: 근속 5년 → 17일 (Period.between 은 4년으로 계산해 16일이 되던 문제)
            assertThat(LeaveAccrualCalculator.completedYears(joinDate, LocalDate.of(2025, 2, 28))).isEqualTo(5);
            assertThat(periods.entitlement(joinDate, 2025, hireDate)).isEqualByComparingTo("17");
        }
    }

    /** 고정 시계로 "오늘"을 정해 경계 전날·당일의 지금 기간과 부여 일수를 본다(한국 시각 새벽 1시, 매일 작업 시각). */
    @Nested
    @DisplayName("오늘 날짜 경계(고정 시계)")
    class TodayBoundary {

        // 준비: 주어진 날짜의 한국 시각 01:00(매일 부여 작업 기본 시각)에 멈춘 시계를 넣은 계산기
        private LeavePeriodCalculator at(LocalDate today) {
            Instant at = today.atTime(1, 0).atZone(SEOUL).toInstant();
            return new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    ServiceAwardLookup.NONE, Clock.fixed(at, SEOUL));
        }

        // 서버가 UTC 로 돌아도 "오늘"은 한국 날짜여야 한다. 한국 새벽은 UTC 로 전날 저녁이라 틀리기 쉽다.
        @Test
        @DisplayName("시계를 넣으면 오늘이 그 시계의 한국 날짜다")
        void todayIsKoreanDateOfGivenClock() {
            // given: UTC 로는 아직 3월 31일이지만 한국은 4월 1일 새벽
            Clock utcEvening = Clock.fixed(Instant.parse("2027-03-31T15:30:00Z"), SEOUL);
            LeavePeriodCalculator p = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    ServiceAwardLookup.NONE, utcEvening);

            // when & then: 오늘은 4월 1일이고, 4월 1일 시작 회계연도로는 2027년 기간
            assertThat(p.today()).isEqualTo(LocalDate.of(2027, 4, 1));
            assertThat(p.currentYear(LocalDate.of(2020, 9, 1), fiscalPolicy(4, 1))).isEqualTo(2027);
        }

        // 2월 29일 입사자의 지금 기간은 평년 2/28, 윤년 2/29 에 바뀐다. 전날·당일 모두 확인한다.
        @Test
        @DisplayName("입사일이 2월 29일이면 평년 2월 28일 당일부터 지금 기간이 바뀐다")
        void feb29HireSwitchesCurrentPeriodOnFeb28InCommonYear() {
            // given: 2024-02-29 입사
            LocalDate joinDate = LocalDate.of(2024, 2, 29);

            // when & then: 2027(평년) 2/27 은 2026년 기간, 2/28 부터 2027년 기간
            assertThat(at(LocalDate.of(2027, 2, 27)).currentYear(joinDate, hireDate)).isEqualTo(2026);
            assertThat(at(LocalDate.of(2027, 2, 28)).currentYear(joinDate, hireDate)).isEqualTo(2027);
            // 윤년에는 2월 29일이 기념일이라 2월 28일은 아직 앞 기간
            assertThat(at(LocalDate.of(2028, 2, 28)).currentYear(joinDate, hireDate)).isEqualTo(2027);
            assertThat(at(LocalDate.of(2028, 2, 29)).currentYear(joinDate, hireDate)).isEqualTo(2028);
        }

        // 회계연도 기준은 입사일과 상관없이 회계연도 시작일(4/1)에 지금 기간이 바뀐다.
        @Test
        @DisplayName("회계연도 시작일 전날은 앞 기간이고 당일부터 새 기간이다")
        void dayBeforeFiscalStartIsPreviousAndStartDayIsNew() {
            // given: 4월 1일 시작 회계연도, 2020-09-01 입사
            LeavePolicy fiscal = fiscalPolicy(4, 1);
            LocalDate joinDate = LocalDate.of(2020, 9, 1);

            // when & then: 3/31 은 2026년 기간, 4/1 부터 2027년 기간
            assertThat(at(LocalDate.of(2027, 3, 31)).currentYear(joinDate, fiscal)).isEqualTo(2026);
            assertThat(at(LocalDate.of(2027, 4, 1)).currentYear(joinDate, fiscal)).isEqualTo(2027);
        }

        // 1년 미만 월차는 "1개월 개근"이므로 매달 입사일과 같은 날에 하루씩 는다. 기간이 끝나면 기간 끝까지로 고정.
        @Test
        @DisplayName("첫 기간 월차는 매달 입사일과 같은 날에 하나씩 는다")
        void firstPeriodMonthlyLeaveGrowsOnHireDayEachMonth() {
            // given: 2026-01-15 입사
            LocalDate joinDate = LocalDate.of(2026, 1, 15);

            // when & then: 8/14 는 6개월 → 6일, 8/15 에 7개월 → 7일
            assertThat(at(LocalDate.of(2026, 8, 14)).entitlement(joinDate, 2026, hireDate)).isEqualByComparingTo("6");
            assertThat(at(LocalDate.of(2026, 8, 15)).entitlement(joinDate, 2026, hireDate)).isEqualByComparingTo("7");
            // 첫 기간이 끝난 뒤에는 기간 끝(다음 기념일 전날)까지 쌓인 11일
            assertThat(at(LocalDate.of(2027, 3, 1)).entitlement(joinDate, 2026, hireDate)).isEqualByComparingTo("11");
        }
    }

    /** 회계연도 기준 정책: 기간은 회사가 정한 시작일부터 1년(policy-overview 1·2장). */
    @Nested
    @DisplayName("회계연도 기준")
    class FiscalYearBasis {

        // 회계연도 기준이면 입사일과 무관하게 기간 = 회계연도다.
        @Test
        @DisplayName("기간은 회계연도와 같다")
        void periodMatchesFiscalYear() {
            // given: 4월 1일 시작 회계연도
            LeavePolicy fiscal = fiscalPolicy(4, 1);

            // when & then: 2027-03-31 은 2026년 기간, 2027-04-01 은 2027년 기간, 2026년 기간은 2027-03-31 에 끝남
            assertThat(periods.yearOf(LocalDate.of(2020, 9, 1), LocalDate.of(2027, 3, 31), fiscal)).isEqualTo(2026);
            assertThat(periods.yearOf(LocalDate.of(2020, 9, 1), LocalDate.of(2027, 4, 1), fiscal)).isEqualTo(2027);
            assertThat(periods.period(LocalDate.of(2020, 9, 1), 2026, fiscal).end())
                    .isEqualTo(LocalDate.of(2027, 3, 31));
        }

        // 오류 분석 H1(3c14f12): 기간 시작일(입사 전)을 기준으로 계산해 첫 기간 연차가 0일이던 버그의 회귀 테스트.
        @Test
        @DisplayName("회계연도 도중 입사한 첫 기간은 남은 기간에 비례해 부여한다")
        void midFiscalYearHireGetsProratedFirstPeriod() {
            // given: 1월 1일 시작 회계연도, 2026-07-01 입사
            LeavePolicy fiscal = fiscalPolicy(1, 1);
            LocalDate joinDate = LocalDate.of(2026, 7, 1);

            // when & then: 15일 × 184일(7/1~12/31) / 365일 = 7.56 → 7.6. 기간 시작(1/1)을 기준으로 보면 입사 전이라 0이었다
            assertThat(periods.entitlement(joinDate, 2026, fiscal)).isEqualByComparingTo("7.6");
            assertThat(periods.entitlement(joinDate, 2027, fiscal)).isEqualByComparingTo("15");
        }

        // 비례 부여의 경계: 시작일 당일 입사는 "도중 입사"가 아니라 1년 전부를 일한 것으로 본다.
        @Test
        @DisplayName("회계연도 기간 시작일에 입사하면 그 기간은 기본 연차 전부다")
        void hireOnFiscalStartGetsFullBaseLeave() {
            // given: 4월 1일 시작 회계연도
            LeavePolicy fiscal = fiscalPolicy(4, 1);

            // when & then: 2026-04-01 입사자의 2026년 기간은 15일
            assertThat(periods.entitlement(LocalDate.of(2026, 4, 1), 2026, fiscal)).isEqualByComparingTo("15");
        }

        // H1 수정이 입사 전 기간에까지 비례 연차를 주지 않는지 확인한다.
        @Test
        @DisplayName("회계연도 입사 전 기간은 0일이다")
        void fiscalPeriodBeforeHireIsZero() {
            // given: 1월 1일 시작 회계연도
            LeavePolicy fiscal = fiscalPolicy(1, 1);

            // when & then: 2026-07-01 입사자의 2025년 기간은 0일
            assertThat(periods.entitlement(LocalDate.of(2026, 7, 1), 2025, fiscal)).isZero();
        }
    }

    /** 기산일을 걸친 휴가: 기산일 전 날짜는 시작일이 속한 기간에서, 기산일부터의 날짜는 다음 기간에서 뺀다(bb28537). */
    @Nested
    @DisplayName("기산일을 걸친 휴가")
    class CrossingAnniversary {

        // 기념일 2027-03-14(일). 3/11(목)~3/16(화) 근무일은 목·금·월·화 4일
        private final LocalDate joinDate = LocalDate.of(2022, 3, 14);
        private final LocalDate thursday = LocalDate.of(2027, 3, 11);
        private final LocalDate tuesday = LocalDate.of(2027, 3, 16);

        // 다음 기간 몫은 달력일이 아니라 기산일(일요일) 뒤 근무일만 센다.
        @Test
        @DisplayName("기산일부터의 근무일만 다음 기간 몫이다")
        void onlyWorkdaysFromAnniversaryGoToNextPeriod() {
            // when: 2026년 기간에 신청한 3/11(목)~3/16(화) 연차의 다음 기간 몫
            BigDecimal next = periods.nextPeriodDeduction(joinDate, 2026, annual, thursday, tuesday, Set.of(), null, hireDate);

            // then: 기산일 뒤 근무일 2일
            assertThat(next).isEqualByComparingTo("2"); // 월·화
        }

        // 공휴일은 어느 기간에서도 차감하지 않는다.
        @Test
        @DisplayName("기산일 뒤 공휴일은 다음 기간 몫에서도 빠진다")
        void holidaysAfterAnniversaryAreExcludedFromNextPeriodShare() {
            // when: 3/15(월)이 공휴일일 때 같은 휴가의 다음 기간 몫
            BigDecimal next = periods.nextPeriodDeduction(joinDate, 2026, annual, thursday, tuesday,
                    Set.of(LocalDate.of(2027, 3, 15)), null, hireDate);

            // then: 화요일 하루만
            assertThat(next).isEqualByComparingTo("1"); // 화
        }

        // 기산일을 걸치지 않으면 전부 시작일이 속한 기간에서 뺀다.
        @Test
        @DisplayName("기산일 전에 끝나는 휴가는 다음 기간 몫이 없다")
        void leaveEndingBeforeAnniversaryHasNoNextPeriodShare() {
            // when & then: 3/11(목)~3/12(금) 휴가는 다음 기간 몫 0
            assertThat(periods.nextPeriodDeduction(joinDate, 2026, annual, thursday, LocalDate.of(2027, 3, 12),
                    Set.of(), null, hireDate)).isZero();
        }

        // 연차와 무관한 종류(경조사)는 나눌 차감이 없고, 반차는 하루짜리라 기간을 걸칠 수 없다.
        @Test
        @DisplayName("연차를 차감하지 않는 종류와 반차는 나누지 않는다")
        void nonDeductTypesAndHalfDaysAreNotSplit() {
            // when & then: 기산일을 걸친 경조사 목~화는 다음 기간 몫 0
            assertThat(periods.nextPeriodDeduction(joinDate, 2026, condolence, thursday, tuesday, Set.of(), null, hireDate)).isZero();
            // when & then: 기산일 직전 근무일 3/12(금) 오전 반차(2026 기간)와 기산일 뒤 3/16(화) 오전 반차(2027 기간)도 0
            LocalDate friday = LocalDate.of(2027, 3, 12);
            assertThat(periods.nextPeriodDeduction(joinDate, 2026, morningHalf, friday, friday, Set.of(), null, hireDate)).isZero();
            assertThat(periods.nextPeriodDeduction(joinDate, 2027, morningHalf, tuesday, tuesday, Set.of(), null, hireDate)).isZero();
        }
    }

    // 준비: 회계연도 기준(시작 월·일 지정), 15일·2년마다 1일·상한 25일·월차 11일인 정책
    private static LeavePolicy fiscalPolicy(int month, int day) {
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.FISCAL_YEAR, month, day,
                BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                true, 11,
                false, true, false, 0, 0, 0,
                true));
        return p;
    }
}
