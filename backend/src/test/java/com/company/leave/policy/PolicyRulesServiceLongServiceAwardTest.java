package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.policy.domain.ServiceAwardRule;
import com.company.leave.policy.dto.PolicyRuleDtos;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import com.company.leave.policy.repository.ServiceAwardRuleRepository;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 장기근속 포상휴가 규칙 관리(PolicyRulesService): 근속 N년이 되는 기간에 정한 일수를 더 주는 규칙(기본 규칙 없음, 관리자가 등록).
 * <p>규칙 출처: docs/policy/policy-overview.md 2장 "장기근속 포상"(근속 N년마다 규칙 하나). 정책 › 포상 · 경조사 · 공가 탭이 이 서비스를 쓴다.
 * <p>경조사 규정은 PolicyRulesServiceCondolenceRuleTest, 블랙아웃은 PolicyRulesServiceBlackoutTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("장기근속 포상휴가 규칙")
class PolicyRulesServiceLongServiceAwardTest {

    @Mock private ServiceAwardRuleRepository awards;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private PolicyService policyService;
    @Mock private SpecialLeaveRuleRepository specials;
    @Mock private BlackoutPeriodRepository blackouts;
    @Mock private AnnouncementMessenger messenger;

    private PolicyRulesService service;

    // 공통 준비: 저장소를 모두 가짜로 둔 규정 서비스
    @BeforeEach
    void setUp() {
        service = new PolicyRulesService(awards, specials, blackouts, messenger, leaveRequestService, policyService);
    }

    // 새 근속연수 규칙이 입력한 값 그대로 저장되는지 본다.
    @Test
    @DisplayName("등록되지 않은 근속연수면 규칙을 저장한다")
    void savesRuleForNewServiceYears() {
        // given: 5년 규칙 없음
        when(awards.findByYears(5)).thenReturn(Optional.empty());
        when(awards.save(any(ServiceAwardRule.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 5년 근속 3일 포상 등록
        PolicyRuleDtos.AwardRule created =
                service.createAward(new PolicyRuleDtos.AwardRuleRequest(5, new BigDecimal("3"), "5년 근속 포상"));

        // then: 5년·3일·"5년 근속 포상"
        assertThat(created.years()).isEqualTo(5);
        assertThat(created.bonusDays()).isEqualByComparingTo("3");
        assertThat(created.name()).isEqualTo("5년 근속 포상");
    }

    // 같은 근속연수에 규칙이 둘이면 그해 포상이 두 번 더해질 수 있어, 근속연수마다 하나만 둔다.
    @Test
    @DisplayName("이미 있는 근속연수는 다시 등록할 수 없다")
    void cannotRegisterExistingServiceYears() {
        // given: 5년 3일 규칙이 이미 있음
        when(awards.findByYears(5)).thenReturn(Optional.of(new ServiceAwardRule(5, new BigDecimal("3"), null)));

        // when & then: 5년 5일 규칙 등록 → 충돌(409), 저장하지 않음
        assertThatThrownBy(() -> service.createAward(
                new PolicyRuleDtos.AwardRuleRequest(5, new BigDecimal("5"), "중복")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
        verify(awards, never()).save(any());
    }

    // 수정은 근속연수·일수·명칭 세 값을 모두 바꾼다.
    @Test
    @DisplayName("규칙을 고치면 근속연수와 일수와 명칭이 바뀐다")
    void updateChangesServiceYearsDaysAndName() {
        // given: 7번 규칙 = 5년 3일
        ServiceAwardRule rule = new ServiceAwardRule(5, new BigDecimal("3"), "5년 근속 포상");
        when(awards.findById(7L)).thenReturn(Optional.of(rule));

        // when: 10년 5일 "10년 근속 포상"으로 수정
        PolicyRuleDtos.AwardRule updated =
                service.updateAward(7L, new PolicyRuleDtos.AwardRuleRequest(10, new BigDecimal("5"), "10년 근속 포상"));

        // then: 세 값 모두 새 값
        assertThat(updated.years()).isEqualTo(10);
        assertThat(updated.bonusDays()).isEqualByComparingTo("5");
        assertThat(updated.name()).isEqualTo("10년 근속 포상");
    }

    // 다른 관리자가 먼저 지운 규칙을 고치면 500 이 아니라 "없음"(404)이어야 한다.
    @Test
    @DisplayName("없는 규칙은 고칠 수 없다")
    void cannotUpdateMissingRule() {
        // given: 99번 규칙 없음
        when(awards.findById(99L)).thenReturn(Optional.empty());

        // when & then: 수정 → NOT_FOUND
        assertThatThrownBy(() -> service.updateAward(99L,
                new PolicyRuleDtos.AwardRuleRequest(10, new BigDecimal("5"), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    // 고른 번호의 규칙만 지운다.
    @Test
    @DisplayName("삭제하면 그 규칙을 지운다")
    void deleteRemovesRule() {
        // when: 7번 규칙 삭제
        service.deleteAward(7L);

        // then: 7번만 지움
        verify(awards).deleteById(7L);
    }
}
