package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.policy.domain.SpecialLeaveRule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 경조사·공가: 연차와 무관하게 신청되고 차감하지 않는다(공가는 병가가 아니라 경조사와 같은 취급, 예비군·민방위 규정).
 * 규정 선택 필수, 근무일 기준 규정 일수, 반일(0.5일) 규정은 오전·오후 반차, 연간 사용 횟수(승인 때 다시 셈).
 * 공통 준비({@link LeaveApplyFixture}): 직원 홍길동(10)·인사관리자(1), 휴가 종류 8개(연차·반차·시간차·경조사·병가·공가),
 * 기준일 2027-05-04(화), 공휴일 없음, 일수 계산은 실제 WorkdayCalculator.
 * <p>근거: docs/policy/policy-overview.md 4장 "경조사·공가 규정"(8756bdd, 8d012ad, 746c5b8, 23c6e1f).
 * 승인 때 횟수 다시 세기는 보안 점검 L5(docs/decisions/2026-10-14-security-review.md, 887884d).
 */
@DisplayName("경조사·공가 신청과 규정")
class LeaveRequestServiceCondolenceTest extends LeaveApplyFixture {

    // 경조사·공가는 연차와 무관(차감 방식 "연차와 무관"): 남은 연차와 상관없이 신청되고 차감하지 않는다.
    // 공가는 병가가 아니라 경조사와 같은 취급이다(예비군·민방위 등 규정을 골라 신청, 23c6e1f).
    @Nested
    @DisplayName("경조사·공가 신청")
    class CondolenceAndOfficialApply {

        // 공가는 연차와 무관(23c6e1f): 병가와 달리 잔여가 있어도 신청되고 차감하지 않는다.
        @Test
        @DisplayName("공가는 연차와 무관해 잔여 연차가 있어도 신청되고 차감하지 않는다")
        void officialLeaveIsAppliedWithoutDeductionEvenWithAnnualRemaining() {
            // given: 잔여 10일
            setRemaining(10);

            // when: 공가 신청(규정 없음)
            LeaveRequest request = request(publicDuty, null);

            // then: 결재 대기, 차감 0, 잔여 10일 그대로
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("10");
        }

        // 공가에 규정(예비군 등)이 있으면 경조사처럼 규정을 골라야 하고, 골라도 연차는 차감하지 않는다.
        @Test
        @DisplayName("공가에 규정이 있으면 예비군처럼 규정을 골라야 하고 연차는 그대로다")
        void officialLeaveWithRulesRequiresRuleAndKeepsAnnualBalance() {
            // given: 잔여 10일, 공가 규정 "예비군 1일"
            setRemaining(10);
            SpecialLeaveRule reserveForces = new SpecialLeaveRule("예비군", BigDecimal.ONE, "OFFICIAL", 1, null);
            ReflectionTestUtils.setField(reserveForces, "id", 31L);
            when(leaveTypeService.specialRulesOf(publicDuty)).thenReturn(List.of(reserveForces));

            // when & then: 규정 없이 신청하면 규정 선택 오류
            assertThatThrownBy(() -> request(publicDuty, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("공가는 사유(규정)를 선택해야");
                    });
            // when: 예비군 규정을 골라 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(publicDuty.getId(), TUE, TUE, "예비군 훈련", null, 31L));
            LeaveRequest request = saved.get(response.id());

            // then: 규정 이름 기록, 차감 0, 잔여 10일 그대로
            assertThat(request.getSpecialRuleName()).isEqualTo("예비군");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("10");
        }

        // 연차 소진 조건은 병가만의 것이다. 연차와 무관한 다른 종류(경조사)는 잔여와 상관없다.
        @Test
        @DisplayName("경조사는 잔여 연차가 있어도 병가 조건 없이 신청된다")
        void allowsOtherNonDeductLeaveRegardlessOfRemaining() {
            // given: 잔여 10일
            setRemaining(10);

            // when & then: 경조사 신청이 결재 대기로 저장된다
            assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    // 경조사·공가 규정: 규정 선택 필수, 근무일 기준 규정 일수, 반일(0.5일) 규정은 오전·오후 반차, 연간 사용 횟수.
    // 공가도 같은 규정 방식을 쓴다(예비군·민방위). 여기서는 경조사 규정을 예로 든다
    @Nested
    @DisplayName("경조사·공가 규정")
    class CondolenceRules {

        // 2027-05-04(화) ~ 05-10(월): 달력 7일, 근무일 5일(주말 제외)
        private static final LocalDate MON_NEXT = LocalDate.of(2027, 5, 10);
        private final SpecialLeaveRule ownWedding = rule(1L, "본인 결혼", "5.0");
        private final SpecialLeaveRule childWedding = rule(2L, "자녀 결혼", "1.0");
        private final SpecialLeaveRule birthday = rule(3L, "생일", "0.5");
        /** 연 1회만 쓸 수 있는 생일 반차 규정 */
        private final SpecialLeaveRule birthdayOncePerYear = rule(4L, "생일 반차", "0.5", 1);
        private static final LocalDate JAN_1 = LocalDate.of(2027, 1, 1);
        private static final LocalDate DEC_31 = LocalDate.of(2027, 12, 31);

        // 경조사 종류에 규정 네 개(본인 결혼 5일, 자녀 결혼 1일, 생일 0.5일, 연 1회 생일 반차)를 연결
        @BeforeEach
        void linkRules() {
            lenient().when(leaveTypeService.specialRulesOf(condolence))
                    .thenReturn(List.of(ownWedding, childWedding, birthday, birthdayOncePerYear));
        }

        // 746c5b8: 연간 횟수를 다 쓴 규정은 직원 신청과 미리보기 모두에서 같은 이유로 막는다.
        @Test
        @DisplayName("연간 사용 횟수를 채운 규정은 신청과 미리보기에서 막는다")
        void blocksRuleAtAnnualLimitInApplyAndPreview() {
            // given: 생일 반차(연 1회)를 2027년에 이미 1회 씀
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), any(), eq(JAN_1), eq(DEC_31))).thenReturn(1L);

            // when & then: 05-04 생일 오전 반차 신청은 횟수 초과로 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일",
                    null, 4L, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT);
                        assertThat(ex.getMessage()).contains("1년(1~12월)에 1회까지").contains("2027년에 이미 1회");
                    });
            // when: 같은 조건의 미리보기
            LeaveRequestDtos.Eligibility preview = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, 4L,
                    HalfDayPart.AM);
            // then: 불가, 저장된 신청 없음
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).contains("1회까지");
            assertThat(saved).isEmpty();
        }

        // 횟수는 휴가 시작일이 속한 해(1~12월)의 결재 대기·승인·취소 요청 중 신청을 센다(반려·취소된 건은 빼고).
        @Test
        @DisplayName("연간 사용 횟수는 그해 1월부터 12월에 시작한 대기 승인 취소 요청 중인 신청을 센다")
        void annualLimitCountsPendingApprovedCancelRequestedStartingThatYear() {
            // when: 05-04 생일 오전 반차 신청
            service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, 4L,
                    HalfDayPart.AM));

            // then: 2027-01-01~12-31 범위를 대기·승인·취소 요청 중 상태로 세고, 횟수가 남아 저장된다
            @SuppressWarnings("unchecked")
            org.mockito.ArgumentCaptor<java.util.Collection<LeaveRequestStatus>> statuses =
                    org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requestRepository).countSpecialRuleUses(eq(EMP), eq(4L), statuses.capture(), eq(JAN_1), eq(DEC_31));
            assertThat(statuses.getValue()).containsExactlyInAnyOrder(
                    LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(saved).hasSize(1);
        }

        // 인사관리자 직접 등록은 횟수를 넘어도 막지 않고 확인 창을 거친다(8장). 확인 전에는 저장하지 않는다.
        @Test
        @DisplayName("인사관리자 직접 등록은 횟수를 넘어도 막지 않고 경고를 확인한 뒤에만 등록한다")
        void hrRegistrationOverLimitRequiresWarningConfirmation() {
            // given: 생일 반차를 2027년에 이미 1회 씀
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), any(), eq(JAN_1), eq(DEC_31))).thenReturn(1L);

            // when & then: 확인 없이 등록하면 확인 필요 오류
            assertThatThrownBy(() -> service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE,
                    "생일", null, 4L, HalfDayPart.PM, null)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED);
                        assertThat(ex.getMessage()).contains("홍길동님은 2027년에 이미 1회 신청했습니다");
                    });
            // then: 저장되지 않음
            assertThat(saved).isEmpty();

            // when: 확인하고 다시 등록
            service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE, "생일", null, 4L,
                    HalfDayPart.PM, true));
            // then: 생일 반차 규정으로 저장된다
            assertThat(saved.values()).singleElement()
                    .satisfies(r -> assertThat(r.getSpecialRuleId()).isEqualTo(4L));
        }

        // 횟수 제한이 없는 규정은 셀 필요가 없으니 횟수 조회를 하지 않는다.
        @Test
        @DisplayName("횟수 제한이 없는 규정은 사용 횟수를 세지 않는다")
        void ruleWithoutLimitDoesNotCountUsage() {
            // when: 자녀 결혼(횟수 제한 없음) 신청
            applyCondolence(TUE, TUE, childWedding.getId());

            // then: 횟수 조회 없음
            verify(requestRepository, never()).countSpecialRuleUses(any(), any(), any(), any(), any());
        }

        // 보안 점검 L5(887884d): 결재 대기를 여러 건 쌓아 승인받으면 횟수를 넘던 우회를 막으려고 승인 때 다시 센다.
        @Test
        @DisplayName("승인할 때 그해 승인된 같은 규정이 횟수만큼 있으면 인사관리자도 승인할 수 없다")
        void approvalRecountsApprovedUsageAndBlocksAtLimit() {
            // given: 생일 반차 결재 대기, 그해 같은 규정이 이미 1회 승인됨
            LeaveRequest second = applyBirthdayHalfDay();
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), eq(APPROVED_STATUSES), eq(JAN_1), eq(DEC_31)))
                    .thenReturn(1L);

            // when & then: 인사관리자 승인도 횟수 초과로 거부
            assertThatThrownBy(() -> service.approve(second.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT);
                        assertThat(ex.getMessage()).isEqualTo("생일 반차은(는) 1년(1~12월)에 1회까지 쓸 수 있습니다. "
                                + "홍길동님은 2027년에 이미 1회 승인되어 이 신청은 승인할 수 없습니다.");
                    });
            // then: 결재 대기 그대로, 캘린더 일정 없음
            assertThat(second.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            verify(calendarEventRepository, never()).save(any());
        }

        // 승인 때 다시 셀 때는 승인·취소 요청 중만 센다. 결재 대기끼리는 먼저 승인하는 건이 그 횟수를 쓴다.
        @Test
        @DisplayName("승인 때는 승인·취소 요청 중만 세어, 결재 대기끼리는 먼저 승인하는 건이 쓴다")
        void approvalDoesNotCountPendingRequests() {
            // given: 생일 반차 결재 대기(그해 승인된 같은 규정 없음)
            LeaveRequest request = applyBirthdayHalfDay();

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인되고, 승인·취소 요청 중 상태로만 세었다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            verify(requestRepository).countSpecialRuleUses(eq(EMP), eq(4L), eq(APPROVED_STATUSES), eq(JAN_1), eq(DEC_31));
        }

        // 횟수 제한 없는 규정은 승인 때도 세지 않는다.
        @Test
        @DisplayName("횟수 제한이 없는 규정은 승인할 때도 세지 않는다")
        void ruleWithoutLimitIsNotCountedOnApproval() {
            // given: 자녀 결혼 결재 대기
            LeaveRequest request = applyCondolence(TUE, TUE, childWedding.getId());

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인, 횟수 조회 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            verify(requestRepository, never()).countSpecialRuleUses(any(), any(), any(), any(), any());
        }

        // 승인 때 다시 세는 상태: 승인·취소 요청 중
        private static final java.util.Set<LeaveRequestStatus> APPROVED_STATUSES =
                java.util.EnumSet.of(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

        /** 신청 때는 횟수가 남아 결재 대기로 저장된 생일 반차(연 1회) */
        private LeaveRequest applyBirthdayHalfDay() {
            LeaveRequestDtos.Response response = service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE,
                    TUE, "생일", null, birthdayOncePerYear.getId(), HalfDayPart.AM));
            return saved.get(response.id());
        }

        // 8d012ad: 1일 미만 규정(생일 0.5일)은 오전·오후를 골라 반차로 신청되고, 경조사라 연차는 차감하지 않는다.
        @Test
        @DisplayName("반일 규정은 오전 오후를 고르면 반차로 신청된다")
        void halfDayRuleWithPortionIsAppliedAsHalfDay() {
            // when: 생일 규정을 오전으로 골라 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, birthday.getId(), HalfDayPart.AM));
            LeaveRequest request = saved.get(response.id());

            // then: 0.5일 오전 반차, 차감 0, 응답에도 반차·오전
            assertThat(request.getDays()).isEqualByComparingTo("0.5");
            assertThat(request.getHalfDayPart()).isEqualTo(HalfDayPart.AM);
            assertThat(request.getPortion()).isEqualTo(DayPortion.HALF);
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(response.portion()).isEqualTo(DayPortion.HALF);
            assertThat(response.halfDayPart()).isEqualTo(HalfDayPart.AM);
        }

        // 반일 규정은 반차로만 쓰므로 오전·오후를 안 고르면 거부한다.
        @Test
        @DisplayName("반일 규정은 오전 오후를 고르지 않으면 거부한다")
        void rejectsHalfDayRuleWithoutPortion() {
            // when & then: 오전·오후 없이 생일 규정 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, birthday.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("반차(0.5일)로만").contains("오전·오후");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 반일 규정 반차도 반차라 하루만 된다.
        @Test
        @DisplayName("반일 규정 반차는 하루만 신청할 수 있다")
        void halfDayRuleAllowsSingleDayOnly() {
            // when & then: 05-04~05-05 생일 오후 반차는 기간 오류
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE,
                    TUE.plusDays(1), "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).contains("반차는 하루만");
                    });
        }

        // 오전·오후 선택은 1일 미만 규정에만 쓴다. 하루 이상 규정에 보내면 거부한다.
        @Test
        @DisplayName("하루 이상 규정에는 오전 오후를 고를 수 없다")
        void rejectsPortionForRuleOfOneDayOrMore() {
            // when & then: 자녀 결혼(1일)에 오후를 고르면 규정 오류
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "사유", null, childWedding.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("1일 미만 규정에서만");
                    });
        }

        // 오전·오후 선택은 반일 규정 전용이다. 연차나 원래 반차 종류(오전·오후가 종류로 정해짐)에는 고를 수 없다.
        @Test
        @DisplayName("규정이 없는 종류나 반차 종류에는 오전 오후를 고를 수 없다")
        void rejectsPortionForTypeWithoutRulesOrHalfDayType() {
            // when & then: 연차·오전 반차에 오전을 고르면 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(annual.getId(), TUE, TUE,
                    "사유", null, null, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전·오후를 따로 고를 수 없습니다"));
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(morningHalf.getId(), TUE, TUE,
                    "사유", null, null, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전·오후를 따로 고를 수 없습니다"));
        }

        // 반일 규정 반차는 반차 규칙을 따른다: 같은 날 다른 쪽 반차와 합쳐 하루까지 된다.
        @Test
        @DisplayName("반일 규정 반차는 같은 날 다른 반차와 합쳐 하루까지 신청된다")
        void halfDayRuleCombinesWithOtherHalfDayUpToOneDay() {
            // given: 05-04 오전 반차 결재 대기
            existingRequest(morningHalf, "0.5");

            // when: 생일 규정 오후 반차 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, birthday.getId(), HalfDayPart.PM));

            // then: 0.5일로 신청된다
            assertThat(response.days()).isEqualByComparingTo("0.5");
        }

        // 반일 규정 반차도 같은 날 종일 휴가와는 겹칠 수 없다.
        @Test
        @DisplayName("반일 규정 반차는 같은 날 종일 휴가와 겹칠 수 없다")
        void halfDayRuleCannotOverlapFullDayLeave() {
            // given: 05-04 종일 연차 결재 대기
            existingRequest(annual, "1");

            // when & then: 생일 오후 반차는 겹침으로 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }

        // 생일 반차(경조사)도 오전·오후가 있는 반차로 쳐서 같은 날 조합 규칙을 그대로 적용한다.
        @Test
        @DisplayName("생일 오전 반차가 있는 날은 오후 반차만 되고 오전 반차와 시간차는 안 된다")
        void birthdayAmHalfAllowsOnlyPmHalfNotAmHalfOrHourly() {
            // given: 05-04 생일 오전 반차
            LeaveRequest birthdayHalf = new LeaveRequest(employee, condolence, TUE, TUE, new BigDecimal("0.5"),
                    BigDecimal.ZERO, 2027, "생일");
            birthdayHalf.markHalfDay(HalfDayPart.AM);
            when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(birthdayHalf));

            // when & then: 오후 반차는 되고, 오전 반차·오전 시각(09:00) 시간차는 거부
            assertThat(request(afternoonHalf, null).getDays()).isEqualByComparingTo("0.5");
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 오전 반차가 이미 있습니다"));
            assertThatThrownBy(() -> request(hourly, 1))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전 반차(12:00 전)와 시간차(09:00~10:00)의 시각이 겹칩니다"));
        }

        // 반대 방향: 일반 오후 반차가 있는 날 생일 반차는 오전만 된다.
        @Test
        @DisplayName("오후 반차가 있는 날 생일 반차는 오전만 된다")
        void birthdayHalfDayIsAmOnlyOnDayWithPmHalf() {
            // given: 05-04 오후 반차 결재 대기
            existingRequest(afternoonHalf, "0.5");

            // when & then: 생일 오후 반차는 거부, 생일 오전 반차는 신청된다
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 오후 반차가 이미 있습니다"));
            assertThat(service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.AM)).days()).isEqualByComparingTo("0.5");
        }

        // plan() 한 경로: 반일 규정 미리보기도 실제 신청과 같은 판단을 내린다.
        @Test
        @DisplayName("반일 규정 미리보기도 실제 신청과 같다")
        void halfDayRulePreviewMatchesSubmit() {
            // when: 생일 규정을 오전으로 고른 미리보기와 오전·오후 없이 한 미리보기
            LeaveRequestDtos.Eligibility morning = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, birthday.getId(),
                    HalfDayPart.AM);
            LeaveRequestDtos.Eligibility unselected = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, birthday.getId(),
                    null);

            // then: 오전은 가능(차감 0), 미선택은 반차로만 된다는 사유로 불가
            assertThat(morning.allowed()).isTrue();
            assertThat(morning.deduction()).isEqualByComparingTo("0");
            assertThat(unselected.allowed()).isFalse();
            assertThat(unselected.reason()).contains("반차(0.5일)로만");
        }

        // 인사관리자가 반일 규정을 등록해도 캘린더 제목과 메일에 규정·오전/오후 반차가 드러나야 한다(8b1330c, d27ed71).
        @Test
        @DisplayName("인사관리자가 반일 규정을 등록하면 캘린더에 오전 오후 반차로 표시된다")
        void hrRegisteredHalfDayRuleShowsAsAmPmHalfOnCalendar() {
            // when: 인사관리자가 홍길동의 생일 규정 오후 반차를 등록
            service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE, "생일", null,
                    birthday.getId(), HalfDayPart.PM));

            // then: 캘린더 제목 "홍길동 - 경조사 휴가(생일) 오후 반차", 0.5일로 저장
            org.mockito.ArgumentCaptor<com.company.leave.calendar.domain.CalendarEvent> event =
                    org.mockito.ArgumentCaptor.forClass(com.company.leave.calendar.domain.CalendarEvent.class);
            verify(calendarEventRepository).save(event.capture());
            assertThat(event.getValue().getTitle()).isEqualTo("홍길동 - 경조사 휴가(생일) 오후 반차");
            assertThat(saved.values()).singleElement()
                    .satisfies(r -> assertThat(r.getDays()).isEqualByComparingTo("0.5"));

            // 등록 메일: 대상자는 휴가 주인, 휴가 구분은 "종류 (규정)"
            org.mockito.ArgumentCaptor<Object> events = org.mockito.ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(events.capture());
            assertThat(events.getAllValues()).filteredOn(com.company.leave.mail.LeaveMail.class::isInstance)
                    .singleElement()
                    .satisfies(m -> assertThat(((com.company.leave.mail.LeaveMail) m).text())
                            .contains("대상자: 홍길동")
                            .contains("휴가 구분: 경조사 휴가 (생일)")
                            .contains("휴가 기간: 2027-05-04 (0.5일, 오후 반차)"));
        }

        // 규정이 있는 종류(경조사)는 규정 선택이 필수다(8756bdd).
        @Test
        @DisplayName("규정이 있는 종류는 규정을 고르지 않으면 신청할 수 없다")
        void rejectsTypeWithRulesWhenNoRuleChosen() {
            // when & then: 규정 없이 낸 경조사 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("사유(규정)를 선택");
                    });
        }

        // 그 종류에 속하지 않는 규정 id 는 받지 않는다.
        @Test
        @DisplayName("해당 종류의 규정이 아니면 신청할 수 없다")
        void rejectsRuleOfAnotherType() {
            // when & then: 경조사에 없는 규정(99) 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, 99L))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID));
        }

        // 규정 일수는 근무일로 센다: 화~다음 주 월(달력 7일)은 주말을 빼면 5일이라 본인 결혼(5일) 안이다.
        @Test
        @DisplayName("주말을 뺀 근무일이 규정 일수 이내면 신청되고 규정을 기록한다")
        void appliesWithinRuleWorkdaysAndRecordsRule() {
            // when: 05-04~05-10 본인 결혼 규정으로 신청
            LeaveRequest request = applyCondolence(TUE, MON_NEXT, ownWedding.getId());

            // then: 5일, 규정 id·이름·일수 기록, 차감 0
            assertThat(request.getDays()).isEqualByComparingTo("5");
            assertThat(request.getSpecialRuleId()).isEqualTo(1L);
            assertThat(request.getSpecialRuleName()).isEqualTo("본인 결혼");
            assertThat(request.getSpecialRuleDays()).isEqualByComparingTo("5");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
        }

        // 경계 바로 위: 근무일 6일이면 규정 5일을 넘어 거부한다.
        @Test
        @DisplayName("근무일이 규정 일수를 넘으면 거부한다")
        void rejectsWorkdaysOverRuleDays() {
            // when & then: 05-04~05-11(근무일 6일)은 규정 초과 오류, 최대 5일·신청 6일 안내
            assertThatThrownBy(() -> applyCondolence(TUE, MON_NEXT.plusDays(1), ownWedding.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_EXCEEDED);
                        assertThat(ex.getMessage()).contains("최대 5일").contains("신청 6일");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 횟수 제한이 없는 규정은 같은 규정을 여러 번 쓸 수 있다.
        @Test
        @DisplayName("같은 규정을 여러 번 신청할 수 있다")
        void allowsSameRuleMultipleTimes() {
            // when: 자녀 결혼 규정으로 두 번 신청
            applyCondolence(TUE, TUE, childWedding.getId());
            applyCondolence(TUE.plusDays(7), TUE.plusDays(7), childWedding.getId());

            // then: 두 건 모두 자녀 결혼으로 저장
            assertThat(saved.values()).hasSize(2)
                    .allSatisfy(r -> assertThat(r.getSpecialRuleName()).isEqualTo("자녀 결혼"));
        }

        // 규정이 없는 종류(연차)에 규정 id 를 보내면 거부한다.
        @Test
        @DisplayName("규정이 없는 종류에 규정을 보내면 거부한다")
        void rejectsRuleForTypeWithoutRules() {
            // when & then: 연차에 본인 결혼 규정을 붙이면 규정 오류
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE, TUE, "사유", null, ownWedding.getId())))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID));
        }

        // 경조사를 지정한 규정으로 신청하고 저장된 신청을 돌려준다
        private LeaveRequest applyCondolence(LocalDate start, LocalDate end, Long ruleId) {
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), start, end, "사유", null, ruleId));
            return saved.get(response.id());
        }

        // 횟수 제한 없는 경조사 규정
        private static SpecialLeaveRule rule(long id, String name, String days) {
            return rule(id, name, days, null);
        }

        // 경조사 규정(annualLimit 이 null 이면 연간 횟수 제한 없음)
        private static SpecialLeaveRule rule(long id, String name, String days, Integer annualLimit) {
            SpecialLeaveRule rule = new SpecialLeaveRule(name, new BigDecimal(days), "CONDOLENCE", (int) id, annualLimit);
            ReflectionTestUtils.setField(rule, "id", id);
            return rule;
        }
    }
}
