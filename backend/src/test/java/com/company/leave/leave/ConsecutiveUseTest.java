package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 연속 사용 한도에서 이어진 휴가를 합치는 계산({@link ConsecutiveUse}).
 * 기준: 2027-05-03(월) ~ 2027-05-14(금) 두 주, 공휴일은 테스트마다 정한다.
 *
 * <p>지키는 규칙: docs/decisions/2026-10-27-consecutive-limit-sick-no-forfeit.md (2026-10-27 사용자 결정),
 * policy-overview 5장 "사용 통제"
 * <ul>
 *   <li>이어짐은 영업일 기준: 사이에 주말·공휴일만 있으면 이어지고, 주말·공휴일은 일수에 넣지 않는다</li>
 *   <li>반차·시간차는 그날 몫(0.5, 시간 ÷ 8)만 세고 이어 준다</li>
 *   <li>차감하지 않는 휴가(경조사·병가·공가)는 이어 주되 세지 않는다</li>
 *   <li>휴가 없는 근무일이 하루라도 있으면 끊긴다</li>
 * </ul>
 */
@DisplayName("연속 사용 한도: 이어진 휴가 합치기")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ConsecutiveUseTest {

    private static final LocalDate 월 = LocalDate.of(2027, 5, 3);
    private static final LocalDate 화 = 월.plusDays(1);
    private static final LocalDate 수 = 월.plusDays(2);
    private static final LocalDate 목 = 월.plusDays(3);
    private static final LocalDate 금 = 월.plusDays(4);
    private static final LocalDate 다음_월 = 월.plusWeeks(1);
    private static final LocalDate 다음_화 = 화.plusWeeks(1);
    private static final LocalDate 다음_수 = 수.plusWeeks(1);
    private static final LocalDate 창_시작 = 월.minusDays(30);
    private static final LocalDate 창_끝 = 월.plusDays(40);

    private final WorkdayCalculator workdays = new WorkdayCalculator();

    private ConsecutiveUse 계산(Set<LocalDate> holidays) {
        return new ConsecutiveUse(d -> workdays.isWorkday(d, holidays));
    }

    // 사용자 예: 한도 5일에서 수~금 + 다음 월~화 = 5일. 주말은 잇기만 하고 세지 않아야 5가 된다.
    @Test
    void 주말을_사이에_둔_두_휴가는_이어지고_주말은_세지_않는다() {
        // given: 수~금 연차
        ConsecutiveUse use = 계산(Set.of()).add(수, 금, DayPortion.FULL, new BigDecimal("3"), true);

        // when: 다음 월~화 연차를 더해 이어진 범위를 본다
        ConsecutiveUse.Run run = use.add(다음_월, 다음_화, DayPortion.FULL, new BigDecimal("2"), true)
                .around(다음_월, 다음_화, 창_시작, 창_끝);

        // then: 수 ~ 다음 화, 5일
        assertThat(run.first()).isEqualTo(수);
        assertThat(run.last()).isEqualTo(다음_화);
        assertThat(run.days()).isEqualByComparingTo("5");
        assertThat(run.reachedEdge()).isFalse();
    }

    // 공휴일도 주말처럼 잇기만 한다: 월요일이 공휴일이면 금요일 휴가와 화요일 휴가가 이어진다.
    @Test
    void 사이의_공휴일은_이어_주고_일수에는_넣지_않는다() {
        // given: 다음 월요일이 공휴일, 목~금 연차
        ConsecutiveUse use = 계산(Set.of(다음_월)).add(목, 금, DayPortion.FULL, new BigDecimal("2"), true);

        // when: 다음 화~수 연차를 더한다
        ConsecutiveUse.Run run = use.add(다음_화, 다음_수, DayPortion.FULL, new BigDecimal("2"), true)
                .around(다음_화, 다음_수, 창_시작, 창_끝);

        // then: 목 ~ 다음 수, 4일(주말·공휴일 제외)
        assertThat(run.first()).isEqualTo(목);
        assertThat(run.days()).isEqualByComparingTo("4");
    }

    // 끊김의 기준: 휴가 없는 근무일이 하루라도 끼면 따로 센다.
    @Test
    void 휴가_없는_근무일이_끼면_끊긴다() {
        // given: 월~화 연차, 수요일은 출근
        ConsecutiveUse use = 계산(Set.of()).add(월, 화, DayPortion.FULL, new BigDecimal("2"), true);

        // when: 목~금 연차를 더한다
        ConsecutiveUse.Run run = use.add(목, 금, DayPortion.FULL, new BigDecimal("2"), true)
                .around(목, 금, 창_시작, 창_끝);

        // then: 목 ~ 금, 2일만
        assertThat(run.first()).isEqualTo(목);
        assertThat(run.days()).isEqualByComparingTo("2");
    }

    // 반차·시간차는 그날 몫만 센다. 반차 날도 휴가가 있는 날이라 앞뒤를 이어 준다.
    @Test
    void 반차와_시간차는_그날_몫만_세고_이어_준다() {
        // given: 월 오전 반차(0.5), 화~수 연차, 목 2시간 시간차(0.25)
        ConsecutiveUse use = 계산(Set.of())
                .add(월, 월, DayPortion.HALF, new BigDecimal("0.5"), true)
                .add(목, 목, DayPortion.HOURLY, new BigDecimal("0.25"), true);

        // when: 화~수 연차를 더한다
        ConsecutiveUse.Run run = use.add(화, 수, DayPortion.FULL, new BigDecimal("2"), true)
                .around(화, 수, 창_시작, 창_끝);

        // then: 월 ~ 목, 0.5 + 2 + 0.25 = 2.75일
        assertThat(run.first()).isEqualTo(월);
        assertThat(run.last()).isEqualTo(목);
        assertThat(run.days()).isEqualByComparingTo("2.75");
    }

    // 2026-10-27 결정: 경조사·병가·공가는 사이에 끼면 이어 주되, 한도 일수에는 넣지 않는다.
    @Test
    void 차감하지_않는_휴가는_이어_주되_세지_않는다() {
        // given: 월~화 연차, 수 경조사(차감 안 함)
        ConsecutiveUse use = 계산(Set.of())
                .add(월, 화, DayPortion.FULL, new BigDecimal("2"), true)
                .add(수, 수, DayPortion.FULL, BigDecimal.ONE, false);

        // when: 목~금 연차를 더한다
        ConsecutiveUse.Run run = use.add(목, 금, DayPortion.FULL, new BigDecimal("2"), true)
                .around(목, 금, 창_시작, 창_끝);

        // then: 월 ~ 금으로 이어지고, 경조사 하루를 뺀 4일
        assertThat(run.first()).isEqualTo(월);
        assertThat(run.last()).isEqualTo(금);
        assertThat(run.days()).isEqualByComparingTo("4");
    }

    // 읽어 온 범위(창) 끝까지 휴가가 이어지면 그 너머를 모르므로, 더 넓게 다시 보라고 알려야 한다.
    @Test
    void 창_끝까지_이어지면_더_넓게_보라고_알린다() {
        // given: 월~다음 수 내내 연차
        ConsecutiveUse use = 계산(Set.of()).add(월, 다음_수, DayPortion.FULL, new BigDecimal("8"), true);

        // when: 창을 화 ~ 다음 화로 좁혀 본다
        ConsecutiveUse.Run run = use.around(수, 목, 화, 다음_화);

        // then: 창 끝에 닿았다
        assertThat(run.reachedEdge()).isTrue();
    }
}
