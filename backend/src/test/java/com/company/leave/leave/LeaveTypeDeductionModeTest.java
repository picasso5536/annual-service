package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveTypeDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.leave.repository.LeaveTypeRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 종류의 연차 차감 방식(DEDUCT 연차처럼 차감 / EXHAUST_FIRST 연차 먼저 소진 / NONE 연차와 무관).
 * 예전 두 스위치(연차에서 차감, 잔여 연차 소진 후 사용)는 선택지 하나로 합쳤다. DB 의 두 열은 V37(2026-11-16)에서 지웠고,
 * 두 스위치를 받는 생성자만 테스트·기존 호출부 호환용으로 남았다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 4장 "연차와의 관계"·"경조사·공가 규정", 커밋 baedca7(차감 방식 하나로),
 * 340140a(금지 기간 허용을 차감 방식과 분리), f2c4249(진행 중 휴가가 있으면 차감 방식·단위 변경 금지),
 * 17bebfb(동료에게 종류 숨기기, 2026-10-14 보안 점검 L15), 병가는 종일만(policy-overview.md "병가",
 * 2026-10-28 사용자 결정: 회사 규칙상 시간 단위 병가 불가).
 */
@DisplayName("휴가 종류 차감 방식")
class LeaveTypeDeductionModeTest {

    /** 예전 두 스위치 값 → 새 차감 방식 변환(V2 마이그레이션과 기존 생성자가 같은 규칙을 쓴다). */
    @Nested
    @DisplayName("예전 두 스위치에서 변환")
    class Conversion {

        // 두 스위치를 함께 켠 모순 상태까지 포함해 네 조합 모두 하나의 방식으로 정해져야 한다.
        @ParameterizedTest(name = "차감 {0}, 소진 후 사용 {1} → {2}")
        @DisplayName("표대로 바뀐다")
        @CsvSource({
                "true,  false, DEDUCT",
                "false, true,  EXHAUST_FIRST",
                "false, false, NONE",
                "true,  true,  DEDUCT"   // 모순 상태는 차감 우선(V2 마이그레이션과 같은 규칙)
        })
        void convertsPerTable(boolean deduct, boolean exhausted, AnnualDeductionMode expected) {
            // when & then: 두 스위치 조합이 표의 차감 방식으로 바뀜
            assertThat(AnnualDeductionMode.of(deduct, exhausted)).isEqualTo(expected);
        }

        // 기존 호출부가 쓰는 "두 스위치 생성자"로 만든 종류도 같은 변환을 거쳐야 한다.
        @Test
        @DisplayName("예전 스위치로 만든 종류도 같은 규칙을 따른다")
        void legacySwitchConstructorFollowsSameRule() {
            // when & then: 차감만 → DEDUCT, 소진만 → EXHAUST_FIRST, 둘 다 끔 → NONE
            assertThat(leaveType(true, false).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(leaveType(false, true).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.EXHAUST_FIRST);
            assertThat(leaveType(false, false).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.NONE);
        }
    }

    /** 차감 방식에서 계산하는 판단값(isDeductFromAnnual·isRequiresAnnualExhausted). */
    @Nested
    @DisplayName("차감 방식별 판단")
    class DerivedFlags {

        // 연차·반차·시간차의 기본 방식: 쓴 만큼 연차에서 빼고, 남은 연차 조건은 없다.
        @Test
        @DisplayName("연차처럼 차감은 차감 대상이고 소진 조건은 없다")
        void deductIsDeductibleWithoutExhaustCondition() {
            // given: DEDUCT 종류
            LeaveType type = leaveType(AnnualDeductionMode.DEDUCT);

            // then: 차감 대상, 소진 조건 없음
            assertThat(type.isDeductFromAnnual()).isTrue();
            assertThat(type.isRequiresAnnualExhausted()).isFalse();
        }

        // 병가의 기본 방식: 남은 연차가 1일 미만일 때만 신청하고, 연차에서 빼지는 않는다.
        @Test
        @DisplayName("연차 먼저 소진은 차감하지 않고 소진 조건이 있다")
        void exhaustFirstDoesNotDeductAndRequiresExhaustion() {
            // given: EXHAUST_FIRST 종류
            LeaveType type = leaveType(AnnualDeductionMode.EXHAUST_FIRST);

            // then: 차감 안 함, 소진 조건 있음
            assertThat(type.isDeductFromAnnual()).isFalse();
            assertThat(type.isRequiresAnnualExhausted()).isTrue();
        }

        // 경조사의 기본 방식: 연차와 상관없이 신청하고 차감하지 않는다.
        @Test
        @DisplayName("연차와 무관은 차감도 소진 조건도 없다")
        void noneHasNeitherDeductionNorExhaustCondition() {
            // given: NONE 종류
            LeaveType type = leaveType(AnnualDeductionMode.NONE);

            // then: 차감 안 함, 소진 조건 없음
            assertThat(type.isDeductFromAnnual()).isFalse();
            assertThat(type.isRequiresAnnualExhausted()).isFalse();
        }

        // 판단값은 저장된 방식에서 그때그때 계산한다. 수정 뒤 예전 값이 남으면 차감·소진 판단이 어긋난다.
        @Test
        @DisplayName("차감 방식을 고치면 판단값도 같이 바뀐다")
        void changingModeAlsoUpdatesDerivedFlags() {
            // given: 연차 먼저 소진인 종류
            LeaveType type = leaveType(AnnualDeductionMode.EXHAUST_FIRST);

            // when: 병가를 연차처럼 차감으로 수정
            type.update("병가", BigDecimal.ONE, false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#ef4444", 5, true);

            // then: 방식·판단값이 모두 DEDUCT 기준으로 바뀜
            assertThat(type.getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(type.isDeductFromAnnual()).isTrue();
            assertThat(type.isRequiresAnnualExhausted()).isFalse();
        }

        // 값이 비어 있으면 기본값(연차처럼 차감)으로 본다. null 로 저장돼 판단이 깨지지 않게 한다.
        @Test
        @DisplayName("차감 방식이 비어 있으면 연차처럼 차감으로 본다")
        void nullModeIsTreatedAsDeduct() {
            // when & then: 차감 방식 null 로 만든 종류는 DEDUCT
            assertThat(leaveType(null).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
        }
    }

    /** 정책 › 휴가 종류 화면의 생성·수정(LeaveTypeService). 저장소와 정책은 가짜로 둔다. */
    @Nested
    @ExtendWith(MockitoExtension.class)
    @DisplayName("관리 화면에서 생성·수정")
    class CreateAndUpdate {

        @Mock private LeaveTypeRepository repository;
        @Mock private PolicyService policyService;
        @Mock private SpecialLeaveRuleRepository specialRules;
        @Mock private LeavePolicy policy;
        @Mock private LeaveRequestRepository noOpenRequests;

        // 준비: 진행 중인 휴가가 없는 서비스(가짜 휴가 신청 저장소는 0건), 경조사 규정은 없음
        private LeaveTypeService service() {
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            lenient().when(specialRules.findByLeaveTypeCodeOrderBySortOrderAscIdAsc(any())).thenReturn(List.of());
            return new LeaveTypeService(repository, policyService, specialRules, noOpenRequests);
        }

        // 관리자가 병가 규정을 "연차 먼저 소진"에서 "연차처럼 차감"으로 바꾸는 경우: 응답과 엔티티 모두 새 방식이어야 한다.
        // 진행 중 휴가가 있으면 차감 방식을 못 바꾸는 제한(아래 테스트)은 그런 휴가가 있을 때만이다.
        // 여기서는 noOpenRequests 가 0건을 돌려주므로 바꿀 수 있어야 한다.
        @Test
        @DisplayName("병가를 연차처럼 차감으로 바꾸면 차감 대상이 된다")
        void sickLeaveChangedToDeductBecomesDeductible() {
            // given: 연차 먼저 소진인 병가(6번)
            LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
            when(repository.findById(6L)).thenReturn(Optional.of(sick));

            // when: 연차처럼 차감, 하루 1일 차감으로 수정
            LeaveTypeDtos.Response response = service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ONE,
                    false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, "#ef4444", 5, true));

            // then: 응답은 DEDUCT·차감 대상·소진 조건 없음, 저장될 엔티티도 차감 대상
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(response.deductFromAnnual()).isTrue();
            assertThat(response.requiresAnnualExhausted()).isFalse();
            assertThat(sick.isDeductFromAnnual()).isTrue();
        }

        // 커밋 f2c4249: 결재 대기·승인·취소 요청 중이고 아직 안 끝난 휴가가 있는데 규칙을 바꾸면
        // 그 휴가의 일수·취소 환원이 새 규칙으로 다시 해석돼 연차가 어긋난다. 이름·색은 바꿔도 된다.
        @Test
        @DisplayName("진행 중이거나 앞으로 쓸 휴가가 있으면 차감 방식과 단위를 바꿀 수 없다")
        void cannotChangeModeOrPortionWithOngoingOrUpcomingLeave() {
            // given: 연차(1번) 종류로 오늘 이후까지 걸친 진행 중 휴가 2건
            LeaveRequestRepository requests = org.mockito.Mockito.mock(LeaveRequestRepository.class);
            LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.DEDUCT, "#4f46e5", 1);
            ReflectionTestUtils.setField(annual, "id", 1L);
            when(repository.findById(1L)).thenReturn(Optional.of(annual));
            when(requests.countByLeaveTypeIdAndStatusInAndEndDateGreaterThanEqual(eq(1L), any(), eq(LocalDate.now())))
                    .thenReturn(2L);
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            LeaveTypeService service = new LeaveTypeService(repository, policyService, specialRules, requests);

            // when & then: 차감 방식을 연차와 무관으로 바꾸면 409, "2건"과 "차감 방식"을 안내
            assertThatThrownBy(() -> service.update(1L, new LeaveTypeDtos.Update("연차", BigDecimal.ONE, true,
                    DayPortion.FULL, AnnualDeductionMode.NONE, null, "#4f46e5", 1, true)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(ex.getMessage()).contains("2건").contains("차감 방식");
                    });
            // when & then: 단위를 종일 → 반차로 바꾸면 "단위"를 안내하며 거부, 차감 방식은 그대로 DEDUCT
            assertThatThrownBy(() -> service.update(1L, new LeaveTypeDtos.Update("연차", BigDecimal.ONE, true,
                    DayPortion.HALF, AnnualDeductionMode.DEDUCT, null, "#4f46e5", 1, true)))
                    .hasMessageContaining("단위");
            assertThat(annual.getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);

            // when & then: 이름·색만 바꾸는 것은 된다
            service.update(1L, new LeaveTypeDtos.Update("연차휴가", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.DEDUCT, null, "#000000", 1, true));
            assertThat(annual.getName()).isEqualTo("연차휴가");
        }

        // 예전 문장은 이름 뒤에 "'으로", 바꿀 항목 뒤에 "을"을 붙여 "'연차'으로", "단위을"처럼 틀린 조사가 나왔다.
        // 종류 이름은 관리자가 정하므로 조사를 이름에 붙이지 않는 문장이어야 받침이 있든 없든 맞다.
        @Test
        @DisplayName("진행 중 휴가 때문에 막는 안내는 종류 이름과 바꿀 항목에 맞는 조사를 쓴다")
        void openRequestMessageUsesParticlesThatFitAnyTypeName() {
            // given: 받침 없는 '연차'와 받침 있는 '대체휴일' 종류, 둘 다 오늘 이후까지 걸친 진행 중 휴가 1건
            LeaveRequestRepository requests = org.mockito.Mockito.mock(LeaveRequestRepository.class);
            LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.DEDUCT, "#4f46e5", 1);
            LeaveType substitute = new LeaveType("SUBSTITUTE", "대체휴일", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.NONE, "#22c55e", 9);
            ReflectionTestUtils.setField(annual, "id", 1L);
            ReflectionTestUtils.setField(substitute, "id", 9L);
            when(repository.findById(1L)).thenReturn(Optional.of(annual));
            when(repository.findById(9L)).thenReturn(Optional.of(substitute));
            when(requests.countByLeaveTypeIdAndStatusInAndEndDateGreaterThanEqual(any(), any(), any())).thenReturn(1L);
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            LeaveTypeService service = new LeaveTypeService(repository, policyService, specialRules, requests);

            // when & then: 연차의 단위를 반차로 바꾸려 하면 "단위를"로 안내
            assertThatThrownBy(() -> service.update(1L, new LeaveTypeDtos.Update("연차", BigDecimal.ONE, true,
                    DayPortion.HALF, AnnualDeductionMode.DEDUCT, null, "#4f46e5", 1, true)))
                    .hasMessage("'연차' 휴가 종류로 진행 중이거나 앞으로 쓸 휴가가 1건 있어 단위를 바꿀 수 없습니다. "
                            + "새 휴가 종류를 만들어 쓰고 이 종류는 비활성화하세요.");
            // when & then: 대체휴일의 차감 방식을 바꾸려 하면 "차감 방식을"로 안내
            assertThatThrownBy(() -> service.update(9L, new LeaveTypeDtos.Update("대체휴일", BigDecimal.ONE, true,
                    DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, "#22c55e", 9, true)))
                    .hasMessage("'대체휴일' 휴가 종류로 진행 중이거나 앞으로 쓸 휴가가 1건 있어 차감 방식을 바꿀 수 없습니다. "
                            + "새 휴가 종류를 만들어 쓰고 이 종류는 비활성화하세요.");
        }

        // 새 종류를 만들 때 고른 차감 방식이 응답에 그대로 나오고, 연차와 무관이면 금지 기간에도 신청할 수 있다(V29).
        @Test
        @DisplayName("새 종류를 연차와 무관으로 만든다")
        void createsNewTypeWithNoneMode() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 연차와 무관인 '리프레시' 생성
            LeaveTypeDtos.Response response = service().create(new LeaveTypeDtos.Create("REFRESH", "리프레시",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.NONE, null, "#22c55e", 7));

            // then: NONE·차감 안 함·소진 조건 없음·금지 기간 허용
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.NONE);
            assertThat(response.deductFromAnnual()).isFalse();
            assertThat(response.requiresAnnualExhausted()).isFalse();
            assertThat(response.allowedDuringBlackout()).isTrue();
        }

        // 2026-10-26 사용자 결정(V29): 금지 기간 허용은 따로 정하지 않고 차감 방식으로 정해진다. 연차처럼 차감하거나
        // 연차를 먼저 소진하는(병가) 종류는 금지 기간에 신청할 수 없다.
        @Test
        @DisplayName("연차와 무관이 아니면 금지 기간에 신청할 수 없다")
        void nonNoneTypesCannotBeRequestedDuringBlackout() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 연차처럼 차감하는 '보상휴가', 연차 먼저 소진하는 '병가2' 생성
            LeaveTypeDtos.Response deductType = service().create(new LeaveTypeDtos.Create("COMP", "보상휴가",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, "#22c55e", 7));
            LeaveTypeDtos.Response exhaustType = service().create(new LeaveTypeDtos.Create("SICK2", "병가2",
                    BigDecimal.ZERO, false, DayPortion.FULL, AnnualDeductionMode.EXHAUST_FIRST, null, "#ef4444", 8));

            // then: 둘 다 금지 기간에 신청 불가
            assertThat(deductType.allowedDuringBlackout()).isFalse();
            assertThat(exhaustType.allowedDuringBlackout()).isFalse();
        }

        // V29: 차감 방식을 바꾸면 금지 기간 신청 가능 여부도 함께 바뀐다(따로 남는 스위치가 없다).
        @Test
        @DisplayName("연차와 무관에서 연차처럼 차감으로 바꾸면 금지 기간에 신청할 수 없게 된다")
        void changingNoneToDeductBlocksRequestsDuringBlackout() {
            // given: 연차와 무관인 공가(7번), 지금은 금지 기간에도 신청 가능
            LeaveType publicDuty = new LeaveType("OFFICIAL", "공가", BigDecimal.ZERO, true, DayPortion.FULL,
                    AnnualDeductionMode.NONE, "#8b5cf6", 6);
            when(repository.findById(7L)).thenReturn(Optional.of(publicDuty));
            assertThat(publicDuty.isAllowedDuringBlackout()).isTrue();

            // when: 차감 방식을 연차처럼 차감으로 바꾼다
            LeaveTypeDtos.Response response = service().update(7L, new LeaveTypeDtos.Update("공가", BigDecimal.ONE,
                    true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, "#8b5cf6", 6, true));

            // then: 방식은 DEDUCT, 금지 기간 신청 불가
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(response.allowedDuringBlackout()).isFalse();
        }

        // 보안 점검 L15(17bebfb): 새로 만든 민감 종류(난임치료)도 동료에게 종류를 숨길 수 있어야 한다. 기본은 공개.
        @Test
        @DisplayName("새 종류를 동료에게 숨기기로 만들 수 있고 안 보내면 숨기지 않는다")
        void newTypeCanBeHiddenFromCoworkersAndDefaultsToVisible() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 숨기기 켠 '난임치료', 값 없이 '리프레시' 생성
            LeaveTypeDtos.Response hiddenType = service().create(new LeaveTypeDtos.Create("FERTILITY", "난임치료",
                    BigDecimal.ZERO, true, DayPortion.FULL, AnnualDeductionMode.NONE, true, "#ec4899", 8));
            LeaveTypeDtos.Response visibleType = service().create(new LeaveTypeDtos.Create("REFRESH", "리프레시",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.NONE, null, "#22c55e", 9));

            // then: 난임치료는 숨김, 리프레시는 공개
            assertThat(hiddenType.hiddenFromCoworkers()).isTrue();
            assertThat(visibleType.hiddenFromCoworkers()).isFalse();
        }

        // L15: 수정 화면에서 값이 안 오면 병가의 숨김이 풀리면 안 되고, 끄면 꺼져야 한다.
        @Test
        @DisplayName("숨기기는 안 보내면 그대로이고 끄면 꺼진다")
        void hiddenFlagKeptWhenOmittedAndClearedWhenOff() {
            // given: 숨기기가 켜진 병가
            LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5).hideFromCoworkers(true);
            when(repository.findById(6L)).thenReturn(Optional.of(sick));

            // when & then: 숨기기 값 없이 수정 → 그대로 숨김
            service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, null, "#ef4444", 5, true));
            assertThat(sick.isHiddenFromCoworkers()).isTrue();

            // when & then: 숨기기 false 로 수정 → 공개
            service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, false, "#ef4444", 5, true));
            assertThat(sick.isHiddenFromCoworkers()).isFalse();
        }

        // 2026-10-28 사용자 결정(회사 규칙 "시간 단위 병가 불가"): 수정 창에서 병가를 반차·시간차로 바꾸면
        // 반나절·몇 시간 병가를 신청할 수 있게 되므로 서버에서 막는다. 화면이 막아도 API 로 직접 보낼 수 있다.
        @ParameterizedTest(name = "단위 {0}")
        @DisplayName("병가는 반차나 시간차로 바꿀 수 없다")
        @CsvSource({"HALF", "HOURLY"})
        void sickLeaveCannotBeChangedToHalfOrHourly(DayPortion portion) {
            // given: 종일인 병가(6번)
            LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
            when(repository.findById(6L)).thenReturn(Optional.of(sick));

            // when & then: 단위를 반차·시간차로 수정하면 400 과 "종일" 안내, 병가는 종일 그대로
            assertThatThrownBy(() -> service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ZERO, false,
                    portion, AnnualDeductionMode.EXHAUST_FIRST, null, "#ef4444", 5, true)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                        assertThat(ex.getMessage()).contains("병가는 종일로만");
                    });
            assertThat(sick.getPortion()).isEqualTo(DayPortion.FULL);
        }

        // 막는 것은 단위뿐이다. 종일로 보내거나 단위를 안 보내면(종일로 저장) 이름·색 같은 다른 수정은 그대로 된다.
        @Test
        @DisplayName("병가도 종일이거나 단위를 안 보내면 수정할 수 있다")
        void sickLeaveCanBeUpdatedWhenFullDayOrPortionOmitted() {
            // given: 종일인 병가(6번)
            LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
            when(repository.findById(6L)).thenReturn(Optional.of(sick));

            // when: 종일로 이름을 바꾸고, 다음엔 단위 없이 색을 바꾼다
            service().update(6L, new LeaveTypeDtos.Update("병가휴가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, null, "#ef4444", 5, true));
            service().update(6L, new LeaveTypeDtos.Update("병가휴가", BigDecimal.ZERO, false, null,
                    AnnualDeductionMode.EXHAUST_FIRST, null, "#000000", 5, true));

            // then: 두 수정 모두 반영되고 단위는 종일
            assertThat(sick.getName()).isEqualTo("병가휴가");
            assertThat(sick.getColorHex()).isEqualTo("#000000");
            assertThat(sick.getPortion()).isEqualTo(DayPortion.FULL);
        }

        // 병가 종류를 지웠다가 다시 만드는 경우에도 같은 규칙이어야 한다. 병가가 아닌 종류는 반차로 만들 수 있다.
        @Test
        @DisplayName("병가 코드로 새로 만들 때도 종일만 되고 다른 종류는 반차도 된다")
        void newSickCodeTypeIsFullDayOnlyWhileOthersAllowHalf() {
            // given: 저장하면 받은 종류를 그대로 돌려줌, 아직 병가 코드는 없음
            lenient().when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when & then: SICK 코드를 시간차로 만들면 400, 저장하지 않음
            assertThatThrownBy(() -> service().create(new LeaveTypeDtos.Create("SICK", "병가",
                    BigDecimal.ZERO, false, DayPortion.HOURLY, AnnualDeductionMode.EXHAUST_FIRST, null, "#ef4444", 5)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
            org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).save(any());

            // when: 병가가 아닌 '보상반차'는 반차로 생성
            LeaveTypeDtos.Response halfDay = service().create(new LeaveTypeDtos.Create("COMP_HALF", "보상반차",
                    new BigDecimal("0.5"), true, DayPortion.HALF, AnnualDeductionMode.DEDUCT, null, "#22c55e", 9));

            // then: 반차 종류로 만들어짐
            assertThat(halfDay.portion()).isEqualTo(DayPortion.HALF);
        }
    }

    // 준비: 예전 두 스위치 생성자로 만든 종일 종류
    private static LeaveType leaveType(boolean deductFromAnnual, boolean requiresAnnualExhausted) {
        return new LeaveType("T", "종류", BigDecimal.ONE, true, DayPortion.FULL, deductFromAnnual,
                requiresAnnualExhausted, "#000000", 1);
    }

    // 준비: 차감 방식을 직접 주는 생성자로 만든 종일 종류
    private static LeaveType leaveType(AnnualDeductionMode mode) {
        return new LeaveType("T", "종류", BigDecimal.ONE, true, DayPortion.FULL, mode, "#000000", 1);
    }
}
