package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.policy.domain.SpecialLeaveRule;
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
 * 경조사·공가 규정 관리(PolicyRulesService): 경조사·공가 휴가를 신청할 때 고르는 규정(본인 결혼 5일, 생일 0.5일 등).
 * <p>규칙 출처: docs/policy/policy-overview.md 4장 "경조사·공가 규정"(일수는 0.5일 또는 1일 단위, 0.5일 규정은 오전·오후 반차로 신청(8d012ad),
 * 규정마다 연간 사용 횟수, 비우면 제한 없음(746c5b8)). 정책 › 포상 · 경조사 · 공가 탭이 이 서비스를 쓴다.
 * <p>장기근속 포상은 PolicyRulesServiceLongServiceAwardTest, 블랙아웃은 PolicyRulesServiceBlackoutTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("경조사 규정")
class PolicyRulesServiceCondolenceRuleTest {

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

    // 경조사 휴가는 종일 단위라 0.5일(반차) 외의 소수·0·음수는 그대로 신청할 수 없는 규정이 된다.
    @Test
    @DisplayName("일수는 반일이나 하루 단위만 받는다")
    void acceptsOnlyHalfOrWholeDays() {
        // given: 저장소는 받은 규정을 그대로 저장
        when(specials.save(any(SpecialLeaveRule.class))).thenAnswer(inv -> inv.getArgument(0));

        // when & then: 생일 0.5일·본인 결혼 5.0일은 저장(5.0 은 5), 0.25·1.5·0·-1 은 각각 입력 오류
        assertThat(service.createSpecial(new PolicyRuleDtos.SpecialRuleRequest("생일", new BigDecimal("0.5"),
                "CONDOLENCE", null)).days()).isEqualByComparingTo("0.5");
        assertThat(service.createSpecial(new PolicyRuleDtos.SpecialRuleRequest("본인 결혼", new BigDecimal("5.0"),
                "CONDOLENCE", null)).days()).isEqualByComparingTo("5");
        for (String days : new String[] {"0.25", "1.5", "0", "-1"}) {
            assertThatThrownBy(() -> service.createSpecial(new PolicyRuleDtos.SpecialRuleRequest("잘못", new BigDecimal(days),
                    "CONDOLENCE", null)))
                    .as(days)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).contains("0.5일(반차) 또는 1일 단위");
                    });
        }
    }

    // 등록만 막고 수정을 열어 두면 우회된다. 거부되면 기존 일수도 그대로여야 한다.
    @Test
    @DisplayName("고칠 때도 일수는 반일이나 하루 단위만 받는다")
    void updateAlsoAcceptsOnlyHalfOrWholeDays() {
        // given: 3번 규정 = 생일 0.5일
        SpecialLeaveRule rule = new SpecialLeaveRule("생일", new BigDecimal("0.5"), "CONDOLENCE", 1);
        when(specials.findById(3L)).thenReturn(Optional.of(rule));

        // when & then: 0.25일로 수정 → 입력 오류
        assertThatThrownBy(() -> service.updateSpecial(3L,
                new PolicyRuleDtos.SpecialRuleRequest("생일", new BigDecimal("0.25"), "CONDOLENCE", 1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        // then: 규정 일수는 0.5일 그대로
        assertThat(rule.getDays()).isEqualByComparingTo("0.5");
    }

    // 정렬순서는 선택 입력이다. 비워서 등록해도 null 이 아니라 맨 앞(0)으로 들어간다.
    @Test
    @DisplayName("정렬순서를 주지 않으면 0으로 만든다")
    void defaultsSortOrderToZero() {
        // given: 저장소는 받은 규정을 그대로 저장
        when(specials.save(any(SpecialLeaveRule.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 정렬순서 없이 "본인 결혼" 5일(경조사 종류) 등록
        PolicyRuleDtos.SpecialRule created = service.createSpecial(
                new PolicyRuleDtos.SpecialRuleRequest("본인 결혼", new BigDecimal("5"), "CONDOLENCE", null));

        // then: 입력값 그대로, 정렬순서는 0
        assertThat(created.name()).isEqualTo("본인 결혼");
        assertThat(created.days()).isEqualByComparingTo("5");
        assertThat(created.leaveTypeCode()).isEqualTo("CONDOLENCE");
        assertThat(created.sortOrder()).isZero();
    }

    // 수정이 이름·일수·휴가 종류·정렬순서를 모두 새 값으로 바꾸는지 본다.
    @Test
    @DisplayName("규정을 고치면 이름과 일수와 휴가 종류와 정렬순서가 바뀐다")
    void updateChangesNameDaysLeaveTypeAndSortOrder() {
        // given: 3번 규정 = 본인 결혼 5일, 경조사(CONDOLENCE), 순서 0
        SpecialLeaveRule rule = new SpecialLeaveRule("본인 결혼", new BigDecimal("5"), "CONDOLENCE", 0);
        when(specials.findById(3L)).thenReturn(Optional.of(rule));

        // when: 자녀 결혼 1일, 공가(OFFICIAL), 순서 2로 수정
        PolicyRuleDtos.SpecialRule updated = service.updateSpecial(3L,
                new PolicyRuleDtos.SpecialRuleRequest("자녀 결혼", new BigDecimal("1"), "OFFICIAL", 2));

        // then: 이름·일수·휴가 종류·순서가 새 값이고 저장된 규정도 바뀜
        assertThat(updated.name()).isEqualTo("자녀 결혼");
        assertThat(updated.days()).isEqualByComparingTo("1");
        assertThat(updated.leaveTypeCode()).isEqualTo("OFFICIAL");
        assertThat(updated.sortOrder()).isEqualTo(2);
        assertThat(rule.getLeaveTypeCode()).isEqualTo("OFFICIAL");
    }

    // 예전에는 순서를 빼고 고치면 0으로 초기화돼 목록 순서가 바뀌었다. 연간 횟수(생일 반차 연 1회)는 비우면 제한 없음.
    @Test
    @DisplayName("정렬순서를 보내지 않고 고치면 지금 순서를 그대로 두고 연간 횟수를 바꾼다")
    void updateWithoutSortOrderKeepsOrderAndChangesAnnualLimit() {
        // given: 9번 규정 = 생일 0.5일, 순서 7, 연간 횟수 없음
        SpecialLeaveRule rule = new SpecialLeaveRule("생일", new BigDecimal("0.5"), "CONDOLENCE", 7);
        when(specials.findById(9L)).thenReturn(Optional.of(rule));

        // when: 순서 없이 연간 1회로 수정
        PolicyRuleDtos.SpecialRule updated = service.updateSpecial(9L,
                new PolicyRuleDtos.SpecialRuleRequest("생일", new BigDecimal("0.5"), "CONDOLENCE", null, 1));

        // then: 순서 7 그대로, 연간 1회
        assertThat(updated.sortOrder()).isEqualTo(7);
        assertThat(updated.annualLimit()).isEqualTo(1);

        // when & then: 연간 횟수를 비워 다시 수정 → 제한 없음(null)
        PolicyRuleDtos.SpecialRule cleared = service.updateSpecial(9L,
                new PolicyRuleDtos.SpecialRuleRequest("생일", new BigDecimal("0.5"), "CONDOLENCE", null, null));
        assertThat(cleared.annualLimit()).as("비우면 제한 없음").isNull();
    }

    // 이미 지워진 규정을 고치면 "없음"(404)이어야 한다.
    @Test
    @DisplayName("없는 규정은 고칠 수 없다")
    void cannotUpdateMissingRegulation() {
        // given: 99번 규정 없음
        when(specials.findById(99L)).thenReturn(Optional.empty());

        // when & then: 수정 → NOT_FOUND
        assertThatThrownBy(() -> service.updateSpecial(99L,
                new PolicyRuleDtos.SpecialRuleRequest("자녀 결혼", new BigDecimal("1"), null, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    // 고른 번호의 규정만 지운다.
    @Test
    @DisplayName("삭제하면 그 규정을 지운다")
    void deleteRemovesRegulation() {
        // when: 3번 규정 삭제
        service.deleteSpecial(3L);

        // then: 3번만 지움
        verify(specials).deleteById(3L);
    }
}
