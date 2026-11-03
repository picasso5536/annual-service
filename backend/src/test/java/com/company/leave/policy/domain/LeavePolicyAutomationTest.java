package com.company.leave.policy.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연차 촉진 자동 발송 설정({@code LeavePolicy.applyAutomation}, 정책 › 자동화 탭).
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 9장 "연차 사용 촉진" — 자동 발송은 새로 설치하면 켜짐,
 * 발송 시기는 사용 기한 1~6개월 전 중에서 고르고 기본은 6개월 전·2개월 전(근로기준법 1차·2차 촉진 시기).
 * 잘못된 값이 섞인 입력은 저장 전에 거절해야 한다(보안 점검 L2: null 이 섞이면 500 이 났다).
 */
@DisplayName("연차 촉진 자동 발송 설정")
class LeavePolicyAutomationTest {

    // 새로 설치한 회사도 따로 설정하지 않으면 법정 1차·2차 촉진 시기에 자동으로 안내가 나가야 한다(740a97e).
    @Test
    @DisplayName("기본은 켜져 있고 발송 시기는 6개월 전과 2개월 전이다")
    void defaultIsOnWithSixAndTwoMonthWindows() {
        // given: 새로 설치할 때 만드는 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();

        // then: 자동 발송 켜짐, 시기는 사용 기한 6개월 전·2개월 전
        assertThat(policy.isPromotionEnabled()).isTrue();
        assertThat(policy.getPromotionMonths()).containsExactly(6, 2);
    }

    // 화면에서 고른 순서·중복과 상관없이 같은 시기가 두 번 발송되지 않게 저장한다.
    @Test
    @DisplayName("발송 시기는 겹치지 않게 큰 값부터 저장한다")
    void windowsAreDedupedAndStoredDescending() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();

        // when: 1·3·3·6개월 전을 순서 없이, 3을 두 번 골라 저장
        policy.applyAutomation(true, List.of(1, 3, 3, 6));

        // then: 중복을 빼고 먼 시기부터 6·3·1개월 전
        assertThat(policy.isPromotionEnabled()).isTrue();
        assertThat(policy.getPromotionMonths()).containsExactly(6, 3, 1);
    }

    // 범위 밖(0·7개월)이나 빈 목록은 거절하고, 거절되면 기존 설정이 그대로 남아야 한다.
    @Test
    @DisplayName("발송 시기는 1개월에서 6개월 전 사이이고 하나 이상이어야 한다")
    void windowsMustBeOneToSixMonthsAndNotEmpty() {
        // given: 기본 정책(6·2개월 전)
        LeavePolicy policy = LeavePolicy.createDefault();

        // when & then: 7개월 전·0개월 전은 범위 밖, 빈 목록은 자동 발송을 끄는 경우에도 거절
        assertThatThrownBy(() -> policy.applyAutomation(true, List.of(7))).hasMessageContaining("1~6개월");
        assertThatThrownBy(() -> policy.applyAutomation(true, List.of(0))).hasMessageContaining("1~6개월");
        assertThatThrownBy(() -> policy.applyAutomation(false, List.of())).hasMessageContaining("하나 이상");
        // then: 실패한 저장은 기존 발송 시기를 바꾸지 않음
        assertThat(policy.getPromotionMonths()).containsExactly(6, 2);
    }
}
