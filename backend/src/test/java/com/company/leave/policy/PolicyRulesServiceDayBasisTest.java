package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.domain.SpecialRuleDayBasis;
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
 * 경조사 규정 저장의 일수 기준(근무일·달력일). 정책 › 경조사 규정 편집이 이 서비스를 쓴다.
 *
 * <p>규칙 출처: 2026-10-23 사용자 승인, docs/policy/policy-overview.md 4장 "경조사·공가 규정".
 * 기존 규정과 기준을 고르지 않은 규정은 근무일 기준(V22 기본값).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("경조사 규정 저장: 일수 기준")
class PolicyRulesServiceDayBasisTest {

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

    // 고른 기준이 저장되고 목록 응답에도 실려 화면이 마우스 올림 안내를 띄울 수 있다.
    @Test
    @DisplayName("달력일 기준을 골라 추가하면 그대로 저장된다")
    void createWithCalendarDayBasisSavesIt() {
        // given: 저장은 받은 규정을 그대로 돌려준다
        when(specials.save(any(SpecialLeaveRule.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 부모상 5일을 달력일 기준으로 추가
        PolicyRuleDtos.SpecialRule created = service.createSpecial(new PolicyRuleDtos.SpecialRuleRequest(
                "부모상", new BigDecimal("5"), "CONDOLENCE", 1, null, SpecialRuleDayBasis.CALENDAR_DAYS));

        // then: 달력일 기준
        assertThat(created.dayBasis()).isEqualTo(SpecialRuleDayBasis.CALENDAR_DAYS);
    }

    // 예전 화면·요청처럼 기준을 보내지 않으면 지금까지와 같은 근무일 기준이다.
    @Test
    @DisplayName("기준을 보내지 않고 추가하면 근무일 기준이다")
    void createWithoutBasisDefaultsToWorkday() {
        // given: 저장은 받은 규정을 그대로 돌려준다
        when(specials.save(any(SpecialLeaveRule.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 기준 없이 본인 결혼 5일 추가
        PolicyRuleDtos.SpecialRule created = service.createSpecial(
                new PolicyRuleDtos.SpecialRuleRequest("본인 결혼", new BigDecimal("5"), "CONDOLENCE", 1));

        // then: 근무일 기준
        assertThat(created.dayBasis()).isEqualTo(SpecialRuleDayBasis.WORKDAYS);
    }

    // 수정에서 기준을 바꿀 수 있다.
    @Test
    @DisplayName("수정에서 달력일 기준으로 바꿀 수 있다")
    void updateCanSwitchToCalendarDayBasis() {
        // given: 근무일 기준 부모상 규정(3)
        SpecialLeaveRule rule = new SpecialLeaveRule("부모상", new BigDecimal("5"), "CONDOLENCE", 1);
        when(specials.findById(3L)).thenReturn(Optional.of(rule));

        // when: 달력일 기준으로 수정
        service.updateSpecial(3L, new PolicyRuleDtos.SpecialRuleRequest("부모상", new BigDecimal("5"), "CONDOLENCE", 1,
                null, SpecialRuleDayBasis.CALENDAR_DAYS));

        // then: 달력일 기준
        assertThat(rule.getDayBasis()).isEqualTo(SpecialRuleDayBasis.CALENDAR_DAYS);
    }

    // 순서처럼, 기준을 보내지 않은 수정은 지금 기준을 지운 것으로 보지 않는다(예전 요청이 달력일 규정을 근무일로 되돌리지 않게).
    @Test
    @DisplayName("기준을 보내지 않은 수정은 지금 기준을 그대로 둔다")
    void updateWithoutBasisKeepsCurrentBasis() {
        // given: 달력일 기준 부모상 규정(3)
        SpecialLeaveRule rule = new SpecialLeaveRule("부모상", new BigDecimal("5"), "CONDOLENCE", 1, null,
                SpecialRuleDayBasis.CALENDAR_DAYS);
        when(specials.findById(3L)).thenReturn(Optional.of(rule));

        // when: 기준 없이 일수만 7일로 수정
        service.updateSpecial(3L, new PolicyRuleDtos.SpecialRuleRequest("부모상", new BigDecimal("7"), "CONDOLENCE", 1));

        // then: 7일, 달력일 기준 그대로
        assertThat(rule.getDays()).isEqualByComparingTo("7");
        assertThat(rule.getDayBasis()).isEqualTo(SpecialRuleDayBasis.CALENDAR_DAYS);
    }
}
