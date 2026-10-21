package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.dto.PolicyDtos;
import com.company.leave.policy.repository.LeavePolicyRepository;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 연차 정책 조회·저장: 활성 정책이 없으면 기본 정책을 만들고, 연차 정책 저장은 자동화 설정(촉진 자동 발송)을 건드리지 않으며,
 * 자동화 설정의 잘못된 값은 입력 오류로 돌려준다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 정책 서비스")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PolicyServiceTest {

    @Mock private LeavePolicyRepository policyRepository;
    @Mock private ApplicationEventPublisher events;
    @InjectMocks private PolicyService service;

    @Test
    void 활성_정책이_있으면_그대로_돌려준다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        assertThat(service.getActivePolicy()).isSameAs(policy);
        verify(policyRepository, never()).save(any());
    }

    @Test
    void 활성_정책이_없으면_기본_정책을_만들어_저장한다() {
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.empty());
        when(policyRepository.save(any(LeavePolicy.class))).thenAnswer(inv -> inv.getArgument(0));

        LeavePolicy policy = service.getActivePolicy();

        verify(policyRepository).save(policy);
        assertThat(policy.getGrantBasis()).isEqualTo(GrantBasis.HIRE_DATE);
        assertThat(policy.getBaseAnnualDays()).isEqualByComparingTo("15");
    }

    @Test
    void 연차_정책을_저장해도_촉진_자동_발송_설정은_바뀌지_않는다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        policy.applyAutomation(true, List.of(3));
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        PolicyDtos.Response r = service.update(new PolicyDtos.UpdateRequest(GrantBasis.FISCAL_YEAR, 4, 1,
                new BigDecimal("16"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, true, true, true,
                2, 3, 5, false));

        assertThat(r.grantBasis()).isEqualTo(GrantBasis.FISCAL_YEAR);
        assertThat(r.baseAnnualDays()).isEqualByComparingTo("16");
        assertThat(r.allowNegative()).isTrue();
        assertThat(r.nextPeriodReservationEnabled()).isFalse();
        assertThat(r.promotionEnabled()).isTrue();
        assertThat(r.promotionMonths()).containsExactly(3);
    }

    @Test
    void 회계연도_시작일이_그_달에_없는_날이면_저장하지_않는다() {
        assertThatThrownBy(() -> service.update(new PolicyDtos.UpdateRequest(GrantBasis.FISCAL_YEAR, 2, 30,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("회계연도 시작일: 2월은 28일까지 있습니다.");
        assertThatThrownBy(() -> service.update(new PolicyDtos.UpdateRequest(GrantBasis.FISCAL_YEAR, 4, 31,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, null)))
                .hasMessage("회계연도 시작일: 4월은 30일까지 있습니다.");
    }

    @Test
    void 다음_기간_예약_값을_보내지_않으면_켜진_것으로_본다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        PolicyDtos.Response r = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, null));

        assertThat(r.nextPeriodReservationEnabled()).isTrue();
    }

    @Test
    void 금지_기간_처리_방식은_기본이_승인된_휴가만_유지이고_보내면_바꾸며_보내지_않으면_그대로다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(policy.getBlackoutConflictMode()).isEqualTo(BlackoutConflictMode.KEEP_APPROVED);

        PolicyDtos.Response changed = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, true, BlackoutConflictMode.CANCEL_ALL));
        PolicyDtos.Response kept = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, true));

        assertThat(changed.blackoutConflictMode()).isEqualTo(BlackoutConflictMode.CANCEL_ALL);
        assertThat(kept.blackoutConflictMode()).isEqualTo(BlackoutConflictMode.CANCEL_ALL);
    }

    @Test
    void 연차_부여_실행_시각은_기본이_01시이고_바꾸면_저장하고_다시_예약하라고_알린다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(service.get().grantRunTime()).isEqualTo("01:00");

        PolicyDtos.Response r = service.update(요청("03:30"));

        assertThat(r.grantRunTime()).isEqualTo("03:30");
        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(3, 30));
        verify(events).publishEvent(new PolicyService.GrantRunTimeChanged(LocalTime.of(3, 30)));
    }

    @Test
    void 연차_부여_실행_시각을_보내지_않거나_같으면_그대로_두고_다시_예약하지_않는다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        service.update(요청(null));
        service.update(요청("01:00"));

        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(1, 0));
        verify(events, never()).publishEvent(any());
    }

    @Test
    void 연차_부여_실행_시각이_00시부터_23시_59분_사이가_아니면_저장하지_않는다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        lenient().when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        for (String bad : new String[] {"24:00", "23:60", "3:30", "03:30:00", "", "새벽 3시", "-1:00"}) {
            assertThatThrownBy(() -> service.update(요청(bad)))
                    .as(bad)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo("연차 부여·소멸 실행 시각은 00:00~23:59 사이에서 골라 주세요.");
                    });
        }
        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(1, 0));
        verify(events, never()).publishEvent(any());
    }

    @Test
    void 연차_부여_실행_시각은_하루의_처음과_끝도_고를_수_있다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        assertThat(service.update(요청("00:00")).grantRunTime()).isEqualTo("00:00");
        assertThat(service.update(요청("23:59")).grantRunTime()).isEqualTo("23:59");
    }

    @Test
    void 당겨쓰기_상한은_기본_5일이고_보내면_바꾸며_보내지_않으면_그대로다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(service.get().negativeLimitDays()).isEqualByComparingTo("5");

        assertThat(service.update(상한(new BigDecimal("3.5"))).negativeLimitDays()).isEqualByComparingTo("3.5");
        assertThat(service.update(상한(null)).negativeLimitDays()).isEqualByComparingTo("3.5");
        assertThat(service.update(상한(new BigDecimal("0.5"))).negativeLimitDays()).isEqualByComparingTo("0.5");
        assertThat(service.update(상한(new BigDecimal("25"))).negativeLimitDays()).isEqualByComparingTo("25");
    }

    @Test
    void 당겨쓰기_상한이_0_5일_단위_0_5에서_25일_사이가_아니면_저장하지_않는다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        for (String bad : new String[] {"0", "0.4", "25.5", "1.25", "-1", "100"}) {
            assertThatThrownBy(() -> service.update(상한(new BigDecimal(bad))))
                    .as(bad)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓰기 상한은 0.5일 단위로 0.5~25일 사이에서 정해 주세요.");
                    });
        }
        assertThat(policy.getNegativeLimitDays()).isEqualByComparingTo("5");
    }

    private static PolicyDtos.UpdateRequest 상한(BigDecimal negativeLimitDays) {
        return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, new BigDecimal("15"), 2, BigDecimal.ONE,
                new BigDecimal("25"), true, 11, true, true, false, 0, 0, 0, true, null, null, negativeLimitDays);
    }

    private static PolicyDtos.UpdateRequest 요청(String grantRunTime) {
        return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, new BigDecimal("15"), 2, BigDecimal.ONE,
                new BigDecimal("25"), true, 11, false, true, false, 0, 0, 0, true, null, grantRunTime);
    }

    @Test
    void 자동화_설정을_저장한다() {
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        service.updateAutomation(true, List.of(2, 6));

        assertThat(policy.isPromotionEnabled()).isTrue();
        assertThat(policy.getPromotionMonths()).containsExactly(6, 2);
    }

    @Test
    void 자동화_설정이_잘못되면_입력_오류로_돌려준다() {
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(LeavePolicy.createDefault()));

        assertThatThrownBy(() -> service.updateAutomation(true, List.of(9)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("1~6개월");
                });
    }
}
