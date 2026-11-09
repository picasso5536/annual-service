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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 연차 정책 조회·저장: 활성 정책이 없으면 기본 정책을 만들고, 연차 정책 저장은 자동화 설정(촉진 자동 발송)을 건드리지 않으며,
 * 앞뒤가 안 맞는 값(없는 날짜, 기본 연차 > 상한 등)과 자동화 설정의 잘못된 값은 입력 오류로 돌려준다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 1~3장(부여·당겨쓰기 상한), 5장(다음 기간 예약·금지 기간 처리 방식),
 * 10장(연차 부여 실행 시각). 관련 변경: 회계연도 시작일에 없는 날 차단(34f5659), 금지 기간 처리 방식(2bbe221),
 * 부여 실행 시각(d616ab0, 기본 01:00), 당겨쓰기 상한(115ac6d, 기본 5일). 값을 보내지 않은 칸은 예전 화면과의
 * 호환을 위해 "그대로 둠"(또는 다음 기간 예약은 "켜짐")으로 본다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 정책 서비스")
class PolicyServiceTest {

    @Mock private LeavePolicyRepository policyRepository;
    @Mock private ApplicationEventPublisher events;
    @InjectMocks private PolicyService service;

    // 정책은 한 행뿐이다. 이미 있으면 조회만 하고 새 행을 만들지 않아야 한다.
    @Test
    @DisplayName("활성 정책이 있으면 그대로 돌려준다")
    void returnsActivePolicyWhenPresent() {
        // given: 활성 정책 행이 있음
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when & then: 그 행을 돌려주고 저장은 하지 않음
        assertThat(service.getActivePolicy()).isSameAs(policy);
        verify(policyRepository, never()).save(any());
    }

    // 새로 설치했거나 정책 행이 없을 때도 연차 계산이 멈추지 않게 기본 정책(입사일 기준, 기본 15일)을 만든다.
    @Test
    @DisplayName("활성 정책이 없으면 기본 정책을 만들어 저장한다")
    void createsAndSavesDefaultPolicyWhenNoneActive() {
        // given: 활성 정책 없음
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.empty());
        when(policyRepository.save(any(LeavePolicy.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 정책 조회
        LeavePolicy policy = service.getActivePolicy();

        // then: 기본 정책을 저장해 돌려줌, 입사일 기준·1년 이상 기본 15일
        verify(policyRepository).save(policy);
        assertThat(policy.getGrantBasis()).isEqualTo(GrantBasis.HIRE_DATE);
        assertThat(policy.getBaseAnnualDays()).isEqualByComparingTo("15");
    }

    // 연차 정책 탭과 자동화 탭은 따로 저장한다. 연차 정책 저장이 촉진 설정을 기본값으로 덮어쓰면 안 된다.
    @Test
    @DisplayName("연차 정책을 저장해도 촉진 자동 발송 설정은 바뀌지 않는다")
    void savingLeavePolicyKeepsPromotionAutoSendSettings() {
        // given: 촉진 자동 발송이 3개월 전 하나로 설정돼 있음
        LeavePolicy policy = LeavePolicy.createDefault();
        policy.applyAutomation(true, List.of(3));
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when: 회계연도(4월 1일) 기준·기본 16일·마이너스 허용·다음 기간 예약 끔으로 연차 정책 저장
        PolicyDtos.Response r = service.update(new PolicyDtos.UpdateRequest(GrantBasis.FISCAL_YEAR, 4, 1,
                new BigDecimal("16"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, true, true, true,
                2, 3, 5, false));

        // then: 연차 정책 값은 새 값으로, 촉진 자동 발송은 켜짐·3개월 전 그대로
        assertThat(r.grantBasis()).isEqualTo(GrantBasis.FISCAL_YEAR);
        assertThat(r.baseAnnualDays()).isEqualByComparingTo("16");
        assertThat(r.allowNegative()).isTrue();
        assertThat(r.nextPeriodReservationEnabled()).isFalse();
        assertThat(r.promotionEnabled()).isTrue();
        assertThat(r.promotionMonths()).containsExactly(3);
    }

    // 2월 30일·4월 31일처럼 없는 날을 기산일로 저장하면 기간 계산이 틀어진다(34f5659). 2월은 평년 기준 28일까지.
    @Test
    @DisplayName("회계연도 시작일이 그 달에 없는 날이면 저장하지 않는다")
    void rejectsFiscalStartDayMissingInMonth() {
        // when & then: 2월 30일 → "2월은 28일까지", 4월 31일 → "4월은 30일까지" 안내로 거부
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

    // 2026-11-06 사용자 요청: 상한 25일에 기본 연차 30일처럼 앞뒤가 안 맞는 값은 저장이 실패해야 한다.
    // 저장되면 1년차부터 상한에 잘려 기본 연차 칸이 뜻을 잃고, 회계연도 첫날 입사자는 상한을 넘겨 받았다.
    @Test
    @DisplayName("기본 연차가 상한보다 크면 저장하지 않는다")
    void rejectsBaseAnnualDaysAboveMax() {
        // given: 기본 정책(기본 연차 15일, 상한 25일)
        LeavePolicy policy = LeavePolicy.createDefault();
        lenient().when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when & then: 기본 30일·상한 25일은 400 입력 오류와 두 값을 적은 안내
        assertThatThrownBy(() -> service.update(withBaseAndMax(new BigDecimal("30"), new BigDecimal("25"))))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
                    assertThat(ex.getMessage()).isEqualTo("기본 연차(30일)는 상한(최대 연차, 25일)보다 클 수 없습니다.");
                });
        // then: 정책은 그대로 기본 15일·상한 25일
        assertThat(policy.getBaseAnnualDays()).isEqualByComparingTo("15");
        assertThat(policy.getMaxAnnualDays()).isEqualByComparingTo("25");
    }

    // 막는 경계가 한 칸 어긋나 "기본 = 상한"(예: 둘 다 25일, 가산 없는 회사)까지 막지 않는지 본다.
    @Test
    @DisplayName("기본 연차가 상한과 같으면 저장한다")
    void savesBaseAnnualDaysEqualToMax() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when: 기본 25일·상한 25일로 저장
        service.update(withBaseAndMax(new BigDecimal("25"), new BigDecimal("25")));

        // then: 그대로 저장된다
        assertThat(policy.getBaseAnnualDays()).isEqualByComparingTo("25");
        assertThat(policy.getMaxAnnualDays()).isEqualByComparingTo("25");
    }

    // 예약 스위치가 없던 예전 화면이 저장해도 다음 기간 신청이 갑자기 막히지 않게, 빠진 값은 켜짐으로 본다.
    @Test
    @DisplayName("다음 기간 예약 값을 보내지 않으면 켜진 것으로 본다")
    void treatsOmittedNextPeriodBookingAsEnabled() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when: 다음 기간 예약 값(null) 없이 저장
        PolicyDtos.Response r = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, null));

        // then: 다음 기간 예약 켜짐
        assertThat(r.nextPeriodReservationEnabled()).isTrue();
    }

    // 기본은 승인된 휴가를 지키는 쪽(정책 문서 5장). 처리 방식을 보내지 않은 저장이 "모두 취소"를 되돌리면 안 된다.
    @Test
    @DisplayName("금지 기간 처리 방식은 기본이 승인된 휴가만 유지이고 보내면 바꾸며 보내지 않으면 그대로다")
    void blackoutModeDefaultsToKeepApprovedAndChangesOnlyWhenSent() {
        // given: 기본 정책 = 승인된 휴가만 유지
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(policy.getBlackoutConflictMode()).isEqualTo(BlackoutConflictMode.KEEP_APPROVED);

        // when: "모두 취소"로 저장한 뒤, 처리 방식 없이 한 번 더 저장
        PolicyDtos.Response changed = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, true, BlackoutConflictMode.CANCEL_ALL));
        PolicyDtos.Response kept = service.update(new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1,
                new BigDecimal("15"), 2, BigDecimal.ONE, new BigDecimal("25"), true, 11, false, true, false,
                0, 0, 0, true));

        // then: 두 번 모두 "모두 취소"
        assertThat(changed.blackoutConflictMode()).isEqualTo(BlackoutConflictMode.CANCEL_ALL);
        assertThat(kept.blackoutConflictMode()).isEqualTo(BlackoutConflictMode.CANCEL_ALL);
    }

    // 부여 작업은 고정 @Scheduled 가 아니라 TaskScheduler 에 동적으로 예약된다. 시각을 바꾸면 다시 예약하라는 이벤트가 나가야 한다.
    @Test
    @DisplayName("연차 부여 실행 시각은 기본이 01시이고 바꾸면 저장하고 다시 예약하라고 알린다")
    void grantRunTimeDefaultsTo0100AndChangeSavesAndReschedules() {
        // given: 기본 정책(부여 01:00)
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(service.get().grantRunTime()).isEqualTo("01:00");

        // when: 03:30 으로 저장
        PolicyDtos.Response r = service.update(withGrantRunTime("03:30"));

        // then: 03:30 으로 저장되고, 다시 예약하라는 GrantRunTimeChanged(03:30) 발행
        assertThat(r.grantRunTime()).isEqualTo("03:30");
        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(3, 30));
        verify(events).publishEvent(new PolicyService.GrantRunTimeChanged(LocalTime.of(3, 30)));
    }

    // 다른 정책 값만 바꾼 저장마다 스케줄을 다시 등록할 필요는 없다.
    @Test
    @DisplayName("연차 부여 실행 시각을 보내지 않거나 같으면 그대로 두고 다시 예약하지 않는다")
    void grantRunTimeOmittedOrSameDoesNotReschedule() {
        // given: 기본 정책(부여 01:00)
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when: 시각 없이 저장, 같은 01:00 으로 저장
        service.update(withGrantRunTime(null));
        service.update(withGrantRunTime("01:00"));

        // then: 01:00 그대로, 다시 예약 이벤트 없음
        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(1, 0));
        verify(events, never()).publishEvent(any());
    }

    // "HH:mm" 두 자리 형식만 받는다. 24:00·23:60·한 자리 시·초 포함·빈 값·글자는 모두 400 이고 아무것도 바뀌지 않아야 한다.
    @Test
    @DisplayName("연차 부여 실행 시각이 00시부터 23시 59분 사이가 아니면 저장하지 않는다")
    void rejectsGrantRunTimeOutside0000To2359() {
        // given: 기본 정책(부여 01:00)
        LeavePolicy policy = LeavePolicy.createDefault();
        lenient().when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when & then: 잘못된 값마다 같은 안내의 입력 오류
        for (String bad : new String[] {"24:00", "23:60", "3:30", "03:30:00", "", "새벽 3시", "-1:00"}) {
            assertThatThrownBy(() -> service.update(withGrantRunTime(bad)))
                    .as(bad)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).isEqualTo("연차 부여·소멸 실행 시각은 00:00~23:59 사이에서 골라 주세요.");
                    });
        }
        // then: 시각은 01:00 그대로, 다시 예약 이벤트 없음
        assertThat(policy.getGrantRunTime()).isEqualTo(LocalTime.of(1, 0));
        verify(events, never()).publishEvent(any());
    }

    // 범위의 양 끝(00:00·23:59)이 거부되지 않는지 경계를 본다.
    @Test
    @DisplayName("연차 부여 실행 시각은 하루의 처음과 끝도 고를 수 있다")
    void grantRunTimeAcceptsStartAndEndOfDay() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when & then: 00:00 과 23:59 모두 저장됨
        assertThat(service.update(withGrantRunTime("00:00")).grantRunTime()).isEqualTo("00:00");
        assertThat(service.update(withGrantRunTime("23:59")).grantRunTime()).isEqualTo("23:59");
    }

    // 정책 문서 3장 "당겨쓰기 상한": 기본 5일, 0.5일 단위 0.5~25일. 값을 보내지 않은 저장은 상한을 바꾸지 않는다.
    @Test
    @DisplayName("당겨쓰기 상한은 기본 5일이고 보내면 바꾸며 보내지 않으면 그대로다")
    void borrowLimitDefaultsTo5DaysAndChangesOnlyWhenSent() {
        // given: 기본 정책(상한 5일)
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));
        assertThat(service.get().negativeLimitDays()).isEqualByComparingTo("5");

        // when & then: 3.5일로 바꿈 → 3.5 / 값 없이 저장 → 3.5 그대로 / 양 끝 0.5일·25일도 저장됨
        assertThat(service.update(withNegativeLimit(new BigDecimal("3.5"))).negativeLimitDays()).isEqualByComparingTo("3.5");
        assertThat(service.update(withNegativeLimit(null)).negativeLimitDays()).isEqualByComparingTo("3.5");
        assertThat(service.update(withNegativeLimit(new BigDecimal("0.5"))).negativeLimitDays()).isEqualByComparingTo("0.5");
        assertThat(service.update(withNegativeLimit(new BigDecimal("25"))).negativeLimitDays()).isEqualByComparingTo("25");
    }

    // "제한 없음"(0)은 없고, 0.5일 단위가 아니거나 범위 밖이면 500 이 아니라 400 안내여야 한다.
    @Test
    @DisplayName("당겨쓰기 상한이 0 5일 단위 0 5에서 25일 사이가 아니면 저장하지 않는다")
    void rejectsBorrowLimitOutsideHalfDayStepsFromHalfTo25() {
        // given: 기본 정책(상한 5일)
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when & then: 0·0.4·25.5·1.25·-1·100 은 모두 400 입력 오류
        for (String bad : new String[] {"0", "0.4", "25.5", "1.25", "-1", "100"}) {
            assertThatThrownBy(() -> service.update(withNegativeLimit(new BigDecimal(bad))))
                    .as(bad)
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓰기 한도는 0.5일 단위로 0.5~25일 사이에서 정해 주세요.");
                    });
        }
        // then: 상한은 5일 그대로
        assertThat(policy.getNegativeLimitDays()).isEqualByComparingTo("5");
    }

    /** 입사일 기준 연차 정책 저장 요청에 기본 연차와 상한(최대 연차)만 바꿔 넣는다. */
    private static PolicyDtos.UpdateRequest withBaseAndMax(BigDecimal baseAnnualDays, BigDecimal maxAnnualDays) {
        return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, baseAnnualDays, 2, BigDecimal.ONE,
                maxAnnualDays, true, 11, false, true, false, 0, 0, 0, null);
    }

    /** 입사일 기준·기본 15일·마이너스 허용인 연차 정책 저장 요청에 당겨쓰기 상한만 바꿔 넣는다. */
    private static PolicyDtos.UpdateRequest withNegativeLimit(BigDecimal negativeLimitDays) {
        return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, new BigDecimal("15"), 2, BigDecimal.ONE,
                new BigDecimal("25"), true, 11, true, true, false, 0, 0, 0, true, null, null, negativeLimitDays);
    }

    /** 입사일 기준·기본 15일인 연차 정책 저장 요청에 부여 실행 시각만 바꿔 넣는다(null = 보내지 않음). */
    private static PolicyDtos.UpdateRequest withGrantRunTime(String grantRunTime) {
        return new PolicyDtos.UpdateRequest(GrantBasis.HIRE_DATE, 1, 1, new BigDecimal("15"), 2, BigDecimal.ONE,
                new BigDecimal("25"), true, 11, false, true, false, 0, 0, 0, true, null, grantRunTime);
    }

    // 자동화 탭 저장이 활성 정책에 반영되고, 발송 시기는 먼 시기부터 정렬돼 저장된다.
    @Test
    @DisplayName("자동화 설정을 저장한다")
    void savesAutomationSettings() {
        // given: 기본 정책
        LeavePolicy policy = LeavePolicy.createDefault();
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(policy));

        // when: 켜짐, 2·6개월 전 순서로 저장
        service.updateAutomation(true, List.of(2, 6));

        // then: 켜짐, 6·2개월 전
        assertThat(policy.isPromotionEnabled()).isTrue();
        assertThat(policy.getPromotionMonths()).containsExactly(6, 2);
    }

    // 도메인의 IllegalArgumentException 을 그대로 두면 500 이 된다. 화면에 보일 400 안내로 바꿔야 한다.
    @Test
    @DisplayName("자동화 설정이 잘못되면 입력 오류로 돌려준다")
    void returnsInputErrorForInvalidAutomationSettings() {
        // given: 기본 정책
        when(policyRepository.findFirstByActiveTrueOrderByIdAsc()).thenReturn(Optional.of(LeavePolicy.createDefault()));

        // when & then: 9개월 전 → INVALID_INPUT, "1~6개월" 안내
        assertThatThrownBy(() -> service.updateAutomation(true, List.of(9)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("1~6개월");
                });
    }
}
