package com.company.leave.leave.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 연차를 쓰면 남은 일반 포상부터 차감한다(V31 award_used, 2026-10-27 사용자 요청).
 * 취소로 돌려줄 때는 포상에서 쓴 몫부터 돌려주고, 회수로 포상이 줄면 넘친 사용분은 부여 연차에서 쓴 것이 된다.
 * 포상과 부여 연차는 같은 날 함께 소멸하므로 잔여 합계는 순서와 상관없이 같아야 한다.
 * 근거: docs/policy/policy-overview.md "일반 포상".
 */
@DisplayName("연차 잔액: 포상휴가 먼저 차감")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveBalanceAwardFirstTest {

    // 사용자 요청의 핵심: 포상이 남아 있으면 휴가는 포상에서 먼저 나간다. 포상보다 많이 쓰면 나머지는 부여 연차에서
    @Test
    void 휴가를_쓰면_남은_포상부터_차감한다() {
        // given: 부여 15일, 포상 2일
        LeaveBalance b = 잔액("15", "2");

        // when: 1일, 3일 차례로 사용
        b.addUsed(new BigDecimal("1"));
        BigDecimal 첫_사용_뒤 = b.getAwardUsed();
        b.addUsed(new BigDecimal("3"));

        // then: 첫 1일은 모두 포상, 다음 3일 중 1일만 포상(포상 소진), 잔여 합계는 17 − 4 = 13
        assertThat(첫_사용_뒤).isEqualByComparingTo("1");
        assertThat(b.getAwardUsed()).isEqualByComparingTo("2");
        assertThat(b.awardLeft()).isEqualByComparingTo("0");
        assertThat(b.remaining()).isEqualByComparingTo("13");
    }

    // 포상을 받기 전에 쓴 휴가는 포상과 상관없다: 받은 뒤 바로 "포상 다 씀"이 되면 안 된다
    @Test
    void 포상을_받기_전에_쓴_휴가는_포상에서_빼지_않는다() {
        // given: 부여 15일에서 10일을 먼저 씀
        LeaveBalance b = 잔액("15", "0");
        b.addUsed(new BigDecimal("10"));

        // when: 그 뒤 포상 2일을 받음
        b.addAwarded(new BigDecimal("2"));

        // then: 포상 2일이 그대로 남아 있다
        assertThat(b.getAwardUsed()).isEqualByComparingTo("0");
        assertThat(b.awardLeft()).isEqualByComparingTo("2");
    }

    // 반차·시간차처럼 일수가 쪼개져도 포상에서 나간 몫이 정확해야 한다(포상 0.5일 단위, 시간차 0.125일 단위)
    @Test
    void 반일과_시간_단위도_남은_포상만큼만_포상에서_뺀다() {
        // given: 포상 0.5일
        LeaveBalance b = 잔액("15", "0.5");

        // when: 시간차 0.375일, 반차 0.5일 차례로 사용
        b.addUsed(new BigDecimal("0.375"));
        b.addUsed(new BigDecimal("0.5"));

        // then: 포상에서 0.375 + 0.125 = 0.5일, 나머지 0.375일은 부여 연차에서
        assertThat(b.getAwardUsed()).isEqualByComparingTo("0.5");
        assertThat(b.getUsed()).isEqualByComparingTo("0.875");
    }

    // 취소하면 포상에서 쓴 몫부터 돌려준다(사용자 결정). 돌려준 포상은 다음 휴가에서 다시 먼저 쓰인다
    @Test
    void 취소로_돌려줄_때는_포상에서_쓴_몫부터_돌려준다() {
        // given: 포상 2일, 3일 사용(포상 2 + 부여 1)
        LeaveBalance b = 잔액("15", "2");
        b.addUsed(new BigDecimal("3"));

        // when: 1일 취소
        b.restoreUsed(new BigDecimal("1"));

        // then: 포상에서 쓴 몫 2 → 1, 남은 포상 1일, 잔여 합계 17 − 2 = 15
        assertThat(b.getAwardUsed()).isEqualByComparingTo("1");
        assertThat(b.awardLeft()).isEqualByComparingTo("1");
        assertThat(b.remaining()).isEqualByComparingTo("15");
    }

    // 사용분보다 많이 돌려주는 요청(예전 데이터)에도 포상에서 쓴 몫이 음수가 되면 안 된다
    @Test
    void 쓴_것보다_많이_돌려줘도_포상에서_쓴_몫은_0_아래로_내려가지_않는다() {
        // given: 포상 2일 중 1일 사용
        LeaveBalance b = 잔액("15", "2");
        b.addUsed(new BigDecimal("1"));

        // when: 3일을 돌려줌
        b.restoreUsed(new BigDecimal("3"));

        // then: 사용 0, 포상에서 쓴 몫 0
        assertThat(b.getUsed()).isEqualByComparingTo("0");
        assertThat(b.getAwardUsed()).isEqualByComparingTo("0");
    }

    // 회수로 포상이 줄면 포상에서 쓴 몫도 그 안으로 줄어든다. 넘친 사용분은 부여 연차에서 쓴 것이 되고 잔여 합계 규칙은 그대로
    @Test
    void 포상을_회수하면_포상에서_쓴_몫은_남은_포상_일수를_넘지_않는다() {
        // given: 포상 2일 + 3일(같은 기간 두 건), 4일 사용(모두 포상)
        LeaveBalance b = 잔액("15", "5");
        b.addUsed(new BigDecimal("4"));

        // when: 3일짜리 포상 회수
        b.revokeAwarded(new BigDecimal("3"));

        // then: 포상 2일, 포상에서 쓴 몫 2(나머지 2일은 부여 연차), 잔여 15 + 2 − 4 = 13
        assertThat(b.getAwarded()).isEqualByComparingTo("2");
        assertThat(b.getAwardUsed()).isEqualByComparingTo("2");
        assertThat(b.remaining()).isEqualByComparingTo("13");
    }

    private static LeaveBalance 잔액(String granted, String awarded) {
        LeaveBalance b = new LeaveBalance(1L, 2026);
        b.setGranted(new BigDecimal(granted));
        b.addAwarded(new BigDecimal(awarded));
        return b;
    }
}
