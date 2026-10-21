package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 * 예전 두 스위치(연차에서 차감, 잔여 연차 소진 후 사용)는 선택지 하나로 합쳤고, DB 의 두 열은 새 값에 맞춰 같이 저장한다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 4장 "연차와의 관계"·"경조사·공가 규정", 커밋 baedca7(차감 방식 하나로),
 * 340140a(금지 기간 허용을 차감 방식과 분리), f2c4249(진행 중 휴가가 있으면 차감 방식·단위 변경 금지),
 * 17bebfb(동료에게 종류 숨기기, 2026-10-14 보안 점검 L15).
 */
@DisplayName("휴가 종류 차감 방식")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveTypeDeductionModeTest {

    /** 예전 두 스위치 값 → 새 차감 방식 변환(V2 마이그레이션과 기존 생성자가 같은 규칙을 쓴다). */
    @Nested
    @DisplayName("예전 두 스위치에서 변환")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 변환 {

        // 두 스위치를 함께 켠 모순 상태까지 포함해 네 조합 모두 하나의 방식으로 정해져야 한다.
        @ParameterizedTest(name = "차감 {0}, 소진 후 사용 {1} → {2}")
        @CsvSource({
                "true,  false, DEDUCT",
                "false, true,  EXHAUST_FIRST",
                "false, false, NONE",
                "true,  true,  DEDUCT"   // 모순 상태는 차감 우선(V2 마이그레이션과 같은 규칙)
        })
        void 표대로_바뀐다(boolean deduct, boolean exhausted, AnnualDeductionMode expected) {
            // when & then: 두 스위치 조합이 표의 차감 방식으로 바뀜
            assertThat(AnnualDeductionMode.of(deduct, exhausted)).isEqualTo(expected);
        }

        // 기존 호출부가 쓰는 "두 스위치 생성자"로 만든 종류도 같은 변환을 거쳐야 한다.
        @Test
        void 예전_스위치로_만든_종류도_같은_규칙을_따른다() {
            // when & then: 차감만 → DEDUCT, 소진만 → EXHAUST_FIRST, 둘 다 끔 → NONE
            assertThat(종류(true, false).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(종류(false, true).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.EXHAUST_FIRST);
            assertThat(종류(false, false).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.NONE);
        }
    }

    /** 차감 방식에서 계산하는 판단값(isDeductFromAnnual·isRequiresAnnualExhausted)과, 되돌릴 때를 위해 DB 에 남긴 예전 두 열. */
    @Nested
    @DisplayName("차감 방식별 판단과 예전 열")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 판단 {

        // 연차·반차·시간차의 기본 방식: 쓴 만큼 연차에서 빼고, 남은 연차 조건은 없다.
        @Test
        void 연차처럼_차감은_차감_대상이고_소진_조건은_없다() {
            // given: DEDUCT 종류
            LeaveType type = 종류(AnnualDeductionMode.DEDUCT);

            // then: 차감 대상, 소진 조건 없음, 예전 열도 (true, false)
            assertThat(type.isDeductFromAnnual()).isTrue();
            assertThat(type.isRequiresAnnualExhausted()).isFalse();
            예전_열(type, true, false);
        }

        // 병가의 기본 방식: 남은 연차가 1일 미만일 때만 신청하고, 연차에서 빼지는 않는다.
        @Test
        void 연차_먼저_소진은_차감하지_않고_소진_조건이_있다() {
            // given: EXHAUST_FIRST 종류
            LeaveType type = 종류(AnnualDeductionMode.EXHAUST_FIRST);

            // then: 차감 안 함, 소진 조건 있음, 예전 열도 (false, true)
            assertThat(type.isDeductFromAnnual()).isFalse();
            assertThat(type.isRequiresAnnualExhausted()).isTrue();
            예전_열(type, false, true);
        }

        // 경조사의 기본 방식: 연차와 상관없이 신청하고 차감하지 않는다.
        @Test
        void 연차와_무관은_차감도_소진_조건도_없다() {
            // given: NONE 종류
            LeaveType type = 종류(AnnualDeductionMode.NONE);

            // then: 차감 안 함, 소진 조건 없음, 예전 열도 (false, false)
            assertThat(type.isDeductFromAnnual()).isFalse();
            assertThat(type.isRequiresAnnualExhausted()).isFalse();
            예전_열(type, false, false);
        }

        // 수정 때 예전 열을 갱신하지 않으면 DB 의 두 열이 새 값과 어긋난다.
        @Test
        void 차감_방식을_고치면_예전_열도_같이_바뀐다() {
            // given: 연차 먼저 소진인 종류
            LeaveType type = 종류(AnnualDeductionMode.EXHAUST_FIRST);

            // when: 병가를 연차처럼 차감으로 수정
            type.update("병가", BigDecimal.ONE, false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#ef4444", 5, true);

            // then: 방식·판단값·예전 열이 모두 DEDUCT 기준으로 바뀜
            assertThat(type.getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(type.isDeductFromAnnual()).isTrue();
            예전_열(type, true, false);
        }

        // 값이 비어 있으면 기본값(연차처럼 차감)으로 본다. null 로 저장돼 판단이 깨지지 않게 한다.
        @Test
        void 차감_방식이_비어_있으면_연차처럼_차감으로_본다() {
            // when & then: 차감 방식 null 로 만든 종류는 DEDUCT
            assertThat(종류(null).getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
        }

        // 확인 도우미: 엔티티의 예전 두 열(deductFromAnnual, requiresAnnualExhausted)에 저장될 값
        private void 예전_열(LeaveType type, boolean deductFromAnnual, boolean requiresAnnualExhausted) {
            assertThat(ReflectionTestUtils.getField(type, "deductFromAnnual")).isEqualTo(deductFromAnnual);
            assertThat(ReflectionTestUtils.getField(type, "requiresAnnualExhausted")).isEqualTo(requiresAnnualExhausted);
        }
    }

    /** 정책 › 휴가 종류 화면의 생성·수정(LeaveTypeService). 저장소와 정책은 가짜로 둔다. */
    @Nested
    @ExtendWith(MockitoExtension.class)
    @DisplayName("관리 화면에서 생성·수정")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 생성_수정 {

        @Mock private LeaveTypeRepository repository;
        @Mock private PolicyService policyService;
        @Mock private SpecialLeaveRuleRepository specialRules;
        @Mock private LeavePolicy policy;

        // 준비: 휴가 신청 저장소 없이 만든 서비스(진행 중 휴가 검사는 건너뜀), 경조사 규정은 없음
        private LeaveTypeService service() {
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            lenient().when(specialRules.findByLeaveTypeCodeOrderBySortOrderAscIdAsc(any())).thenReturn(List.of());
            return new LeaveTypeService(repository, policyService, specialRules);
        }

        // 관리자가 병가 규정을 "연차 먼저 소진"에서 "연차처럼 차감"으로 바꾸는 경우: 응답과 엔티티 모두 새 방식이어야 한다.
        @Test
        void 병가를_연차처럼_차감으로_바꾸면_차감_대상이_된다() {
            // given: 연차 먼저 소진인 병가(6번)
            LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
            when(repository.findById(6L)).thenReturn(Optional.of(병가));

            // when: 연차처럼 차감, 하루 1일 차감으로 수정
            LeaveTypeDtos.Response response = service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ONE,
                    false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, null, "#ef4444", 5, true));

            // then: 응답은 DEDUCT·차감 대상·소진 조건 없음, 저장될 엔티티도 차감 대상
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(response.deductFromAnnual()).isTrue();
            assertThat(response.requiresAnnualExhausted()).isFalse();
            assertThat(병가.isDeductFromAnnual()).isTrue();
        }

        // 커밋 f2c4249: 결재 대기·승인·취소 요청 중이고 아직 안 끝난 휴가가 있는데 규칙을 바꾸면
        // 그 휴가의 일수·취소 환원이 새 규칙으로 다시 해석돼 연차가 어긋난다. 이름·색은 바꿔도 된다.
        @Test
        void 진행_중이거나_앞으로_쓸_휴가가_있으면_차감_방식과_단위를_바꿀_수_없다() {
            // given: 연차(1번) 종류로 오늘 이후까지 걸친 진행 중 휴가 2건
            LeaveRequestRepository requests = org.mockito.Mockito.mock(LeaveRequestRepository.class);
            LeaveType 연차 = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.DEDUCT, "#4f46e5", 1);
            ReflectionTestUtils.setField(연차, "id", 1L);
            when(repository.findById(1L)).thenReturn(Optional.of(연차));
            when(requests.countByLeaveTypeIdAndStatusInAndEndDateGreaterThanEqual(eq(1L), any(), eq(LocalDate.now())))
                    .thenReturn(2L);
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            LeaveTypeService service = new LeaveTypeService(repository, policyService, specialRules, requests);

            // when & then: 차감 방식을 연차와 무관으로 바꾸면 409, "2건"과 "차감 방식"을 안내
            assertThatThrownBy(() -> service.update(1L, new LeaveTypeDtos.Update("연차", BigDecimal.ONE, true,
                    DayPortion.FULL, AnnualDeductionMode.NONE, null, null, "#4f46e5", 1, true)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(ex.getMessage()).contains("2건").contains("차감 방식");
                    });
            // when & then: 단위를 종일 → 반차로 바꾸면 "단위"를 안내하며 거부, 차감 방식은 그대로 DEDUCT
            assertThatThrownBy(() -> service.update(1L, new LeaveTypeDtos.Update("연차", BigDecimal.ONE, true,
                    DayPortion.HALF, AnnualDeductionMode.DEDUCT, null, null, "#4f46e5", 1, true)))
                    .hasMessageContaining("단위");
            assertThat(연차.getAnnualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);

            // when & then: 이름·색만 바꾸는 것은 된다
            service.update(1L, new LeaveTypeDtos.Update("연차휴가", BigDecimal.ONE, true, DayPortion.FULL,
                    AnnualDeductionMode.DEDUCT, null, null, "#000000", 1, true));
            assertThat(연차.getName()).isEqualTo("연차휴가");
        }

        // 위 제한은 진행 중 휴가가 있을 때만이다. 없으면 차감 방식을 바꿀 수 있어야 한다.
        @Test
        void 진행_중인_휴가가_없으면_차감_방식을_바꿀_수_있다() {
            // given: 진행 중 휴가 0건인 병가(6번, 연차 먼저 소진)
            LeaveRequestRepository requests = org.mockito.Mockito.mock(LeaveRequestRepository.class);
            LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
            ReflectionTestUtils.setField(병가, "id", 6L);
            when(repository.findById(6L)).thenReturn(Optional.of(병가));
            when(requests.countByLeaveTypeIdAndStatusInAndEndDateGreaterThanEqual(anyLong(), any(), any())).thenReturn(0L);
            lenient().when(policyService.getActivePolicy()).thenReturn(policy);
            lenient().when(specialRules.findByLeaveTypeCodeOrderBySortOrderAscIdAsc(any())).thenReturn(List.of());

            // when: 연차처럼 차감으로 수정
            new LeaveTypeService(repository, policyService, specialRules, requests).update(6L,
                    new LeaveTypeDtos.Update("병가", BigDecimal.ONE, false, DayPortion.FULL, AnnualDeductionMode.DEDUCT,
                            null, null, "#ef4444", 5, true));

            // then: 병가가 차감 대상이 됨
            assertThat(병가.isDeductFromAnnual()).isTrue();
        }

        // 새 종류를 만들 때 고른 차감 방식이 응답에 그대로 나오고, 금지 기간 허용도 따로 저장된다.
        @Test
        void 새_종류를_연차와_무관으로_만든다() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 연차와 무관, 금지 기간 허용인 '리프레시' 생성
            LeaveTypeDtos.Response response = service().create(new LeaveTypeDtos.Create("REFRESH", "리프레시",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.NONE, true, null, "#22c55e", 7));

            // then: NONE·차감 안 함·소진 조건 없음·금지 기간 허용
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.NONE);
            assertThat(response.deductFromAnnual()).isFalse();
            assertThat(response.requiresAnnualExhausted()).isFalse();
            assertThat(response.allowedDuringBlackout()).isTrue();
        }

        // 커밋 340140a: 금지 기간 허용은 차감 방식과 별개이고, 생성 때 값이 없으면 안전한 쪽(불가)이 기본이다.
        @Test
        void 금지_기간_허용을_안_보내고_만들면_금지_기간에_신청할_수_없다() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 금지 기간 허용 값 없이 생성
            LeaveTypeDtos.Response response = service().create(new LeaveTypeDtos.Create("REFRESH", "리프레시",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.NONE, null, null, "#22c55e", 7));

            // then: 금지 기간에 신청 불가
            assertThat(response.allowedDuringBlackout()).isFalse();
        }

        // 커밋 340140a 이전에는 차감 방식을 바꾸면 금지 기간 예외도 같이 바뀌었다. 수정 때 값이 없으면 지금 값을 유지한다.
        @Test
        void 차감_방식을_바꿔도_금지_기간_허용은_보내지_않으면_그대로다() {
            // given: 금지 기간 허용이 켜진 공가(7번, 연차 먼저 소진)
            LeaveType 공가 = new LeaveType("OFFICIAL", "공가", BigDecimal.ZERO, true, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#8b5cf6", 6).allowDuringBlackout(true);
            when(repository.findById(7L)).thenReturn(Optional.of(공가));

            // when: 차감 방식만 연차처럼 차감으로 바꾸고 금지 기간 허용은 보내지 않음
            LeaveTypeDtos.Response response = service().update(7L, new LeaveTypeDtos.Update("공가", BigDecimal.ONE,
                    true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, null, null, "#8b5cf6", 6, true));

            // then: 방식은 DEDUCT, 금지 기간 허용은 그대로 켜짐
            assertThat(response.annualDeductionMode()).isEqualTo(AnnualDeductionMode.DEDUCT);
            assertThat(response.allowedDuringBlackout()).isTrue();
        }

        // 명시적으로 false 를 보내면 그대로 반영해야 한다(null 과 false 를 구분).
        @Test
        void 금지_기간_허용을_끄면_꺼진다() {
            // given: 금지 기간 허용이 켜진 공가
            LeaveType 공가 = new LeaveType("OFFICIAL", "공가", BigDecimal.ZERO, true, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#8b5cf6", 6).allowDuringBlackout(true);
            when(repository.findById(7L)).thenReturn(Optional.of(공가));

            // when: 금지 기간 허용 false 로 수정
            service().update(7L, new LeaveTypeDtos.Update("공가", BigDecimal.ZERO, true, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, false, null, "#8b5cf6", 6, true));

            // then: 꺼짐
            assertThat(공가.isAllowedDuringBlackout()).isFalse();
        }

        // 보안 점검 L15(17bebfb): 새로 만든 민감 종류(난임치료)도 동료에게 종류를 숨길 수 있어야 한다. 기본은 공개.
        @Test
        void 새_종류를_동료에게_숨기기로_만들_수_있고_안_보내면_숨기지_않는다() {
            // given: 저장하면 받은 종류를 그대로 돌려줌
            when(repository.save(any(LeaveType.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 숨기기 켠 '난임치료', 값 없이 '리프레시' 생성
            LeaveTypeDtos.Response 숨김 = service().create(new LeaveTypeDtos.Create("FERTILITY", "난임치료",
                    BigDecimal.ZERO, true, DayPortion.FULL, AnnualDeductionMode.NONE, null, true, "#ec4899", 8));
            LeaveTypeDtos.Response 공개 = service().create(new LeaveTypeDtos.Create("REFRESH", "리프레시",
                    BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.NONE, null, null, "#22c55e", 9));

            // then: 난임치료는 숨김, 리프레시는 공개
            assertThat(숨김.hiddenFromCoworkers()).isTrue();
            assertThat(공개.hiddenFromCoworkers()).isFalse();
        }

        // L15: 수정 화면에서 값이 안 오면 병가의 숨김이 풀리면 안 되고, 끄면 꺼져야 한다.
        @Test
        void 숨기기는_안_보내면_그대로이고_끄면_꺼진다() {
            // given: 숨기기가 켜진 병가
            LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5).hideFromCoworkers(true);
            when(repository.findById(6L)).thenReturn(Optional.of(병가));

            // when & then: 숨기기 값 없이 수정 → 그대로 숨김
            service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, null, null, "#ef4444", 5, true));
            assertThat(병가.isHiddenFromCoworkers()).isTrue();

            // when & then: 숨기기 false 로 수정 → 공개
            service().update(6L, new LeaveTypeDtos.Update("병가", BigDecimal.ZERO, false, DayPortion.FULL,
                    AnnualDeductionMode.EXHAUST_FIRST, null, false, "#ef4444", 5, true));
            assertThat(병가.isHiddenFromCoworkers()).isFalse();
        }
    }

    // 준비: 예전 두 스위치 생성자로 만든 종일 종류
    private static LeaveType 종류(boolean deductFromAnnual, boolean requiresAnnualExhausted) {
        return new LeaveType("T", "종류", BigDecimal.ONE, true, DayPortion.FULL, deductFromAnnual,
                requiresAnnualExhausted, "#000000", 1);
    }

    // 준비: 차감 방식을 직접 주는 생성자로 만든 종일 종류
    private static LeaveType 종류(AnnualDeductionMode mode) {
        return new LeaveType("T", "종류", BigDecimal.ONE, true, DayPortion.FULL, mode, "#000000", 1);
    }
}
