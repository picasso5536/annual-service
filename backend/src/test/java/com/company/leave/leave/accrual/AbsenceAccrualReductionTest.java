package com.company.leave.leave.accrual;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.leave.TestClock;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 휴직 때문에 줄어드는 연차 계산(휴직 결정 8, docs/decisions/2026-11-17-leave-of-absence.md).
 * <ul>
 *   <li>기간이 끝나고 받는 다음 연차 = 연차 × (소정근로일 − 휴직 근로일) ÷ 소정근로일, 소수 셋째 자리 반올림, 0 아래로 가지 않음</li>
 *   <li>소정근로일·휴직 근로일은 주말과 DB 공휴일을 뺀 날. 회계연도 도중 입사한 첫 기간은 입사일부터 센다</li>
 *   <li>기산일을 걸친 휴직은 기간마다 나눠 각각의 다음 기산일에 반영한다</li>
 *   <li>입사 1년 미만 월차: 휴직 근로일이 하루라도 낀 달은 그 달 월차가 없다</li>
 *   <li>정책 상한을 먼저 적용한 연차에 비율을 곱하고, 장기근속 포상은 줄이지 않는다</li>
 *   <li>연차를 차감하는 휴가를 쓴 날은 휴직 근로일로 세지 않는다(2026-11-19 점검 L, 반차·시간차도 하루 전체)</li>
 *   <li>미리보기({@link LeavePeriodCalculator#accrualChanges})는 부여와 같은 계산이다</li>
 * </ul>
 * 고정 오늘은 2026-10-21({@link TestClock}). 휴직 기간은 "비율 차감" 확정 휴직만 넘긴다(고르는 일은 저장소 쿼리가 한다).
 */
@DisplayName("휴직 연차 차감 계산")
class AbsenceAccrualReductionTest {

    // 2025년 기간(2025-03-01 ~ 2026-02-28) 근무일 260일 중 65일(6~8월)을 휴직한 입사자 기준
    private static final LocalDate HIRE_2024_03_01 = LocalDate.of(2024, 3, 1);
    private static final AbsenceSpan SUMMER_2025 = span(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 8, 31));

    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Set<LocalDate> holidays = new HashSet<>();

    // 공휴일은 이 테스트의 holidays 집합에서 읽는 계산기(휴직 목록은 계산 때 직접 넘긴다)
    private LeavePeriodCalculator calculator(ServiceAwardLookup awards) {
        AbsenceAccrualSource source = new AbsenceAccrualSource() {
            @Override
            public List<AbsenceSpan> reducingSpans(Long employeeId) {
                return List.of();
            }

            @Override
            public Set<LocalDate> holidays(LocalDate from, LocalDate to) {
                return holidays.stream().filter(d -> !d.isBefore(from) && !d.isAfter(to))
                        .collect(java.util.stream.Collectors.toSet());
            }
        };
        return new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(), awards, source,
                TestClock.CLOCK);
    }

    private LeavePeriodCalculator calculator() {
        return calculator(ServiceAwardLookup.NONE);
    }

    @Nested
    @DisplayName("다음 기산일 연차 비율 차감")
    class AnnualRatio {

        // 대표 경우: 3개월 휴직이면 다음 연차가 정확히 근무일 비율만큼 준다(결정 8의 계산식).
        @Test
        @DisplayName("입사일 기준 앞 기간에 3개월 휴직하면 다음 기산일 연차가 근무일 비율만큼 준다")
        void reducesNextGrantByWorkdayRatio() {
            // given: 2024-03-01 입사, 2025년 기간 근무일 260일 중 6~8월 휴직 근무일 65일
            // when: 2026년 기간(2026-03-01 기산일) 부여 일수 계산
            BigDecimal granted = calculator().entitlement(HIRE_2024_03_01, 2026, policy, List.of(SUMMER_2025));

            // then: 15 × (260 − 65) ÷ 260 = 11.25
            assertThat(granted).isEqualByComparingTo("11.250");
        }

        // 휴직한 기간이 끝나기 전에 이미 받은 그 기간 연차는 줄이지 않는다(효과는 다음 기산일에만).
        @Test
        @DisplayName("휴직이 속한 기간에 이미 받은 연차는 줄지 않는다")
        void doesNotReduceGrantOfPeriodContainingAbsence() {
            // given: 2025년 기간 안의 휴직
            // when: 휴직이 속한 2025년 기간 자체의 부여 일수
            BigDecimal granted = calculator().entitlement(HIRE_2024_03_01, 2025, policy, List.of(SUMMER_2025));

            // then: 근속 1년 15일 그대로
            assertThat(granted).isEqualByComparingTo("15");
        }

        // 공휴일은 소정근로일에서도, 휴직 근로일에서도 빠진다(주말과 같은 근무일 계산기).
        @Test
        @DisplayName("휴직 기간 안의 공휴일은 휴직 근로일로 세지 않는다")
        void excludesHolidaysInsideAbsence() {
            // given: 휴직 기간 안 공휴일 두 날(2025-06-03 화, 2025-08-15 금)
            holidays.add(LocalDate.of(2025, 6, 3));
            holidays.add(LocalDate.of(2025, 8, 15));

            // when: 2026년 기간 부여 일수
            BigDecimal granted = calculator().entitlement(HIRE_2024_03_01, 2026, policy, List.of(SUMMER_2025));

            // then: 소정근로일 258일, 휴직 근로일 63일 → 15 × 195 ÷ 258 = 11.3372… → 11.337
            assertThat(granted).isEqualByComparingTo("11.337");
        }

        // 기산일을 걸친 휴직은 나눠서 각 기간의 다음 기산일에 반영한다(한 번에 몰아 빼지 않는다).
        @Test
        @DisplayName("기산일을 걸친 휴직은 기간마다 나눠 각각의 다음 연차를 줄인다")
        void splitsAbsenceSpanningPeriodStart() {
            // given: 2026-01-05 ~ 2026-04-30 휴직(2026-03-01 기산일을 걸침)
            List<AbsenceSpan> spans = List.of(span(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 4, 30)));

            // when: 2026년·2027년 기간 부여 일수
            BigDecimal grant2026 = calculator().entitlement(HIRE_2024_03_01, 2026, policy, spans);
            BigDecimal grant2027 = calculator().entitlement(HIRE_2024_03_01, 2027, policy, spans);

            // then: 2026년 = 15 × (260 − 40) ÷ 260 = 12.692, 2027년(근속 3년 16일) = 16 × (260 − 44) ÷ 260 = 13.292
            assertThat(grant2026).isEqualByComparingTo("12.692");
            assertThat(grant2027).isEqualByComparingTo("13.292");
        }

        // 비정상 값: 기간 전체(그보다 긴) 휴직이면 0이지 음수가 아니다.
        @Test
        @DisplayName("앞 기간 전체를 휴직하면 다음 연차는 0이고 음수가 되지 않는다")
        void wholePeriodAbsenceGivesZeroNotNegative() {
            // given: 2025년 기간 전체보다 긴 휴직(2025-01-01 ~ 2026-12-31, 앞뒤 기간까지 걸침)
            List<AbsenceSpan> spans = List.of(span(LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 31)));

            // when: 2026년 기간 부여 일수
            BigDecimal granted = calculator().entitlement(HIRE_2024_03_01, 2026, policy, spans);

            // then: 0
            assertThat(granted).isEqualByComparingTo("0");
            assertThat(granted.signum()).isZero();
        }

        // 상한 25일에 닿은 근속자: 상한을 먼저 적용하고 비율을 곱한다(27 × 0.75 가 아니라 25 × 0.75). 포상은 그대로 더한다.
        @Test
        @DisplayName("상한을 먼저 적용한 연차에 비율을 곱하고 장기근속 포상은 줄이지 않는다")
        void appliesCapBeforeRatioAndKeepsServiceAward() {
            // given: 2000-03-01 입사(2026년 기산일 근속 26년, 규칙상 27일 → 상한 25일), 근속 26년 포상 5일, 6~8월 휴직
            LeavePeriodCalculator withAward = calculator(years -> years == 26 ? BigDecimal.valueOf(5) : BigDecimal.ZERO);

            // when: 2026년 기간 부여 일수
            BigDecimal granted = withAward.entitlement(LocalDate.of(2000, 3, 1), 2026, policy, List.of(SUMMER_2025));

            // then: 25 × 195 ÷ 260 = 18.75 에 포상 5일 = 23.75(27 로 계산하면 25.25)
            assertThat(granted).isEqualByComparingTo("23.75");
        }

        // 회계연도 도중 입사한 첫 기간은 입사일부터가 소정근로일이다(입사 전 날을 근무일로 세면 비율이 덜 준다).
        @Test
        @DisplayName("회계연도 도중 입사한 첫 기간은 입사일부터 소정근로일을 센다")
        void fiscalMidYearHireCountsFromHireDate() {
            // given: 회계연도(1월 1일) 기준, 2025-07-01 입사, 2025-09-01 ~ 09-30 휴직
            LeavePolicy fiscal = fiscalPolicy();
            List<AbsenceSpan> spans = List.of(span(LocalDate.of(2025, 9, 1), LocalDate.of(2025, 9, 30)));

            // when: 2026년 회계연도 부여 일수
            BigDecimal granted = calculator().entitlement(LocalDate.of(2025, 7, 1), 2026, fiscal, spans);

            // then: 입사일부터 근무일 132일 중 휴직 22일 → 15 × 110 ÷ 132 = 12.5
            assertThat(granted).isEqualByComparingTo("12.500");
        }

        // 휴직 없는 직원은 예전 계산과 값·자릿수까지 같아야 한다(다른 기간의 휴직만 있어도 마찬가지).
        @Test
        @DisplayName("앞 기간에 휴직 근로일이 없으면 휴직 없는 계산과 값과 자릿수까지 같다")
        void unchangedWithoutAbsenceWorkdaysInPreviousPeriod() {
            // given: 주말만 낀 휴직(2025-06-07 토 ~ 06-08 일)과 2년 전 기간의 휴직
            List<AbsenceSpan> spans = List.of(span(LocalDate.of(2025, 6, 7), LocalDate.of(2025, 6, 8)),
                    span(LocalDate.of(2024, 5, 1), LocalDate.of(2024, 5, 31)));
            LeavePeriodCalculator calc = calculator();

            // when: 2026년 기간 부여 일수(휴직 있음·없음)
            BigDecimal withSpans = calc.entitlement(HIRE_2024_03_01, 2026, policy, spans);
            BigDecimal without = calc.entitlement(HIRE_2024_03_01, 2026, policy);

            // then: BigDecimal 의 자릿수까지 같다
            assertThat(withSpans).isEqualTo(without);
        }
    }

    @Nested
    @DisplayName("입사 1년 미만 월차")
    class Monthly {

        // 2026-03-02 입사, 오늘(2026-10-21)까지 7개월: 넷째 달은 2026-06-02 ~ 07-01, 그 몫은 07-02 에 생긴다
        private final LocalDate hire = LocalDate.of(2026, 3, 2);

        // 1개월 개근이 월차 조건이라 휴직한 근무일이 하루라도 낀 달은 월차가 없다.
        @Test
        @DisplayName("휴직 근로일이 하루라도 낀 달은 월차가 없고 주말만 낀 달은 월차가 생긴다")
        void skipsMonthWithAbsenceWorkdayButNotWeekendOnly() {
            // given: 2026-06-15(월) 하루 휴직(넷째 달), 2026-07-04 ~ 07-05(토·일) 휴직(다섯째 달)
            AbsenceSpan oneWorkday = span(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 15));
            AbsenceSpan weekendOnly = span(LocalDate.of(2026, 7, 4), LocalDate.of(2026, 7, 5));
            LeavePeriodCalculator calc = calculator();

            // when: 첫 기간(2026년) 부여 일수: 둘 다, 주말 휴직만
            BigDecimal both = calc.entitlement(hire, 2026, policy, List.of(oneWorkday, weekendOnly));
            BigDecimal weekendOnlyGrant = calc.entitlement(hire, 2026, policy, List.of(weekendOnly));

            // then: 7개월 중 넷째 달이 빠져 6일, 주말만 낀 달은 그대로 7일
            assertThat(both).isEqualByComparingTo("6");
            assertThat(weekendOnlyGrant).isEqualByComparingTo("7");
        }

        // 점검 L(2026-11-19): 휴직 근로일이 연차를 쓴 날뿐인 달은 빠진 달이 아니다(그날은 이미 연차로 빠졌다). 연차를 쓰지 않은
        // 휴직 근로일이 하루라도 남으면 그 달은 여전히 빠진다.
        @Test
        @DisplayName("휴직 근로일이 연차를 쓴 날뿐인 달은 월차가 생기고 다른 휴직 근로일이 남으면 빠진다")
        void monthWithOnlyAnnualLeaveDaysIsNotMissed() {
            // given: 2026-06-15(월)에 연차를 쓴 날, 06-15 하루 휴직과 06-15 ~ 06-16 휴직
            Set<LocalDate> leaveDays = Set.of(LocalDate.of(2026, 6, 15));
            List<AbsenceSpan> oneDay = List.of(span(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 15)));
            List<AbsenceSpan> twoDays = List.of(span(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 16)));
            LeavePeriodCalculator calc = calculator();

            // when: 첫 기간(2026년) 부여 일수와 미리보기
            BigDecimal onlyLeaveDay = calc.entitlement(hire, 2026, policy, oneDay, leaveDays);
            BigDecimal withOtherDay = calc.entitlement(hire, 2026, policy, twoDays, leaveDays);
            List<AccrualChange> preview = calc.accrualChanges(hire, policy, List.of(), oneDay,
                    LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 15), leaveDays);

            // then: 연차 쓴 날뿐이면 7개월 모두 7일·미리보기 변화 없음, 06-16 이 남으면 넷째 달이 빠져 6일
            assertThat(onlyLeaveDay).isEqualByComparingTo("7");
            assertThat(preview).isEmpty();
            assertThat(withOtherDay).isEqualByComparingTo("6");
        }

        // 미리보기는 부여와 같은 계산이어야 한다: 빠지는 달의 지급일과, 1년이 되는 기산일 연차의 비율 차감을 함께 보여 준다.
        @Test
        @DisplayName("미리보기는 빠지는 달의 월차 날짜와 1년 뒤 연차 차감을 부여와 같은 값으로 보여 준다")
        void previewMatchesGrantForMonthlyAndFirstAnniversary() {
            // given: 휴직 없음 → 2026-06-15 하루 휴직
            List<AbsenceSpan> after = List.of(span(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 15)));
            LeavePeriodCalculator calc = calculator();

            // when: 미리보기
            List<AccrualChange> changes = calc.accrualChanges(hire, policy, List.of(), after,
                    LocalDate.of(2026, 6, 15), LocalDate.of(2026, 6, 15));

            // then: 2026-07-02 월차 1 → 0, 2027-03-02 연차 15 → 15 × 260 ÷ 261 = 14.943
            assertThat(changes).extracting(AccrualChange::date, AccrualChange::kind)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 7, 2), AccrualChange.Kind.MONTHLY),
                            org.assertj.core.groups.Tuple.tuple(LocalDate.of(2027, 3, 2), AccrualChange.Kind.ANNUAL));
            assertThat(changes.get(0).before()).isEqualByComparingTo("1");
            assertThat(changes.get(0).after()).isEqualByComparingTo("0");
            assertThat(changes.get(1).after()).isEqualByComparingTo("14.943")
                    .isEqualByComparingTo(calc.entitlement(hire, 2027, policy, after));
            assertThat(changes.get(1).change()).isEqualByComparingTo("-0.057");
        }

        // 1월 31일처럼 다음 달에 같은 날이 없는 입사일: 월차가 생기는 날은 월차 수를 세는 방식(Period.between)과 같아야 한다.
        @Test
        @DisplayName("월차가 생기는 날은 말일 입사자도 월차 수 계산과 어긋나지 않는다")
        void monthGrantDateMatchesMonthsCompleted() {
            // given: 말일·윤일 입사자들
            for (LocalDate hireDate : List.of(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 1, 30),
                    LocalDate.of(2026, 3, 31), LocalDate.of(2028, 2, 29), LocalDate.of(2027, 8, 31))) {
                for (int month = 1; month <= 11; month++) {
                    // when: month 번째 달 월차가 생기는 날
                    LocalDate grantDate = AbsenceAccrualReduction.monthGrantDate(hireDate, month);

                    // then: 그날 month 개월, 그 전날은 month − 1 개월
                    assertThat(LeaveAccrualCalculator.monthsCompleted(hireDate, grantDate)).as("%s %d", hireDate, month)
                            .isEqualTo(month);
                    assertThat(LeaveAccrualCalculator.monthsCompleted(hireDate, grantDate.minusDays(1)))
                            .as("%s %d 전날", hireDate, month).isEqualTo(month - 1);
                }
            }
        }
    }

    @Nested
    @DisplayName("긴 휴직 미리보기의 조회 수")
    class LongPreview {

        // 2026-11-20 점검 L1: 긴 휴직(한 건 10년까지, 2026-11-20 사용자 결정(점검 L1): 모두 10년) 미리보기는 기간을 여러 번
        // 돈다. 기간마다 바뀌기 전·뒤 부여를 따로 계산하면서 같은 장기근속 포상·같은 앞 기간 공휴일을 두 번씩 읽으면 조회가
        // 기간 수의 3~4배가 된다. 같은 인자는 한 번만 읽어야 하고, 결과는 부여 계산과 같아야 한다.
        @Test
        @DisplayName("10년 휴직 미리보기는 기간마다 포상·공휴일을 한 번씩만 읽고 부여와 같은 값을 준다")
        void tenYearPreviewReadsEachLookupOnce() {
            // given: 2024-03-01 입사, 확정 2026-03-01 ~ 2027-02-28 휴직을 2036-02-29 까지(10년) 늘리는 미리보기,
            //        근속 10년 포상 3일, 조회 횟수를 센다
            int[] awardCalls = {0};
            int[] holidayCalls = {0};
            ServiceAwardLookup awards = years -> {
                awardCalls[0]++;
                return years == 10 ? BigDecimal.valueOf(3) : BigDecimal.ZERO;
            };
            AbsenceAccrualSource source = new AbsenceAccrualSource() {
                @Override
                public List<AbsenceSpan> reducingSpans(Long employeeId) {
                    return List.of();
                }

                @Override
                public Set<LocalDate> holidays(LocalDate from, LocalDate to) {
                    holidayCalls[0]++;
                    return Set.of();
                }
            };
            LeavePeriodCalculator calc = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    awards, source, TestClock.CLOCK);
            List<AbsenceSpan> before = List.of(span(LocalDate.of(2026, 3, 1), LocalDate.of(2027, 2, 28)));
            List<AbsenceSpan> after = List.of(span(LocalDate.of(2026, 3, 1), LocalDate.of(2036, 2, 29)));

            // when: 미리보기
            List<AccrualChange> changes = calc.accrualChanges(HIRE_2024_03_01, policy, before, after,
                    LocalDate.of(2026, 3, 1), LocalDate.of(2036, 2, 29));

            // then: 기간 10개(2026~2035년)마다 포상 한 번, 앞 기간 공휴일 한 번
            assertThat(awardCalls[0]).isEqualTo(10);
            assertThat(holidayCalls[0]).isEqualTo(10);
            // then: 근속 10년 기간(2034년)은 휴직으로 연차 0 + 포상 3일, 부여 계산과 같은 값
            AccrualChange year2034 = changes.stream().filter(c -> c.periodYear() == 2034).findFirst().orElseThrow();
            assertThat(year2034.after()).isEqualByComparingTo("3")
                    .isEqualByComparingTo(calculator(awards).entitlement(HIRE_2024_03_01, 2034, policy, after));
        }
    }

    // 회계연도(1월 1일 시작) 기준 기본 일수 정책
    private static LeavePolicy fiscalPolicy() {
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.FISCAL_YEAR, 1, 1,
                BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                true, 11,
                false, true, false, 0, 0, 0,
                true));
        return p;
    }

    private static AbsenceSpan span(LocalDate start, LocalDate end) {
        return new AbsenceSpan(null, start, end);
    }
}
