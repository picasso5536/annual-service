package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 병가: 신청 조건(잔여 연차 1일 미만 + 결재 대기 연차 신청 없음), 승인 때 조건 다시 보기, 남은 연차는 소멸하지 않음,
 * 신청 창의 신청 가능 여부 안내.
 * 공통 준비({@link LeaveApplyFixture}): 직원 홍길동(10)·인사관리자(1), 휴가 종류 8개(연차·반차·시간차·경조사·병가·공가),
 * 기준일 2027-05-04(화), 공휴일 없음, 일수 계산은 실제 WorkdayCalculator.
 * <p>근거: docs/policy/policy-overview.md 5장 "병가 (연차 소진 완료 후 사용)", 4장 "연차와의 관계"(2e020cd).
 * 2026-10-27 사용자 결정: 남은 1일 미만 연차는 승인 때 소멸시키지 않고 그대로 둔다(예전 소멸분은 취소 때 되돌림).
 */
@DisplayName("병가 신청과 승인")
class LeaveRequestServiceSickLeaveTest extends LeaveApplyFixture {

    // 병가를 신청할 수 있는 조건(잔여 1일 미만 + 결재 대기 연차 없음)
    @Nested
    @DisplayName("병가 신청 조건")
    class ApplyConditions {

        // 병가는 연차를 다 쓴 뒤(잔여 1일 미만)에만 쓴다. 남은 일수를 문구로 알려 준다.
        @Test
        @DisplayName("잔여 연차가 1일 이상이면 병가를 신청할 수 없다")
        void rejectsSickLeaveWhenAnnualRemainingIsOneDayOrMore() {
            // given: 잔여 연차 3일
            setRemaining(3);

            // when & then: 병가 신청은 "연차 미소진"으로 거부되고 남은 3일을 알려 준다
            assertThatThrownBy(() -> request(sick, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED);
                        assertThat(ex.getMessage()).contains("3일");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 병가의 두 번째 조건: 결재 대기 중인 연차 신청이 있으면 잔여가 1일 미만이어도 병가를 신청할 수 없다.
        @Test
        @DisplayName("잔여가 1일 미만이어도 대기 중인 연차 신청이 있으면 신청할 수 없다")
        void rejectsSickLeaveWhenAnnualRequestPendingEvenBelowOneDay() {
            // given: 잔여 0.5일, 결재 대기 중인 연차 차감 신청이 있음
            setRemaining(0.5);
            when(requestRepository.existsPendingDeducting(EMP, 2027)).thenReturn(true);

            // when & then: 병가 신청은 거부
            assertThatThrownBy(() -> request(sick, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_PENDING_ANNUAL_EXISTS));
        }

        // 2026-10-27 사용자 결정: 남은 연차가 1일 미만이면 소멸 안내 확인 없이 바로 신청된다(예전에는 확인 필수).
        @Test
        @DisplayName("잔여가 1일 미만이면 확인 없이 신청되고 잔액은 그대로다")
        void appliesSickLeaveBelowOneDayWithoutConfirmAndKeepsBalance() {
            // given: 잔여 0.5일
            setRemaining(0.5);

            // when: 병가 신청
            LeaveRequest request = request(sick, null);

            // then: 결재 대기, 잔여 0.5일 그대로, 소멸 기록 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
        }

        // 1일 미만의 경계: 잔여가 딱 1일이면 아직 연차를 다 쓰지 않은 것이라 병가를 쓸 수 없다.
        @Test
        @DisplayName("잔여가 딱 1일이면 병가를 신청할 수 없다")
        void rejectsSickLeaveWhenRemainingIsExactlyOneDay() {
            // given: 잔여 1일
            setRemaining(1);

            // when & then: "연차 미소진"으로 거부
            assertThatThrownBy(() -> request(sick, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED));
        }

        // 잔여 0이어도 병가는 그대로 신청된다.
        @Test
        @DisplayName("잔여가 0이면 신청할 수 있다")
        void allowsSickLeaveWhenRemainingIsZero() {
            // given: 잔여 0일
            setRemaining(0);

            // when & then: 병가가 결재 대기로 저장된다
            assertThat(request(sick, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 당겨쓰기로 잔여가 마이너스여도 "1일 미만"이라 병가를 쓸 수 있다(2026-11-11 사용자 확인). 병가는 연차를 깎지 않으니
        // 마이너스가 더 깊어지거나 당겨쓰기 한도에 걸리면 안 된다. 그래서 한도(1일)를 이미 넘은 −2일에서도 잔액 검사 없이 신청된다.
        @Test
        @DisplayName("당겨쓰기로 잔여가 −2일이어도 병가를 신청할 수 있고 잔여는 −2일 그대로다")
        void allowsSickLeaveWhenRemainingIsNegative() {
            // given: 당겨쓰기 켜짐·한도 1일, 부여 15일에 17일을 써서 잔여 −2일(이미 한도를 넘음).
            //        병가는 잔액 검사를 하지 않아 한도를 읽지 않을 수 있으므로 lenient 로 둔다
            lenient().when(policy.getNegativeLimitDays()).thenReturn(BigDecimal.ONE);
            balance.setGranted(new BigDecimal("15"));
            balance.addUsed(new BigDecimal("17"));

            // when: 병가 신청
            LeaveRequest request = request(sick, null);

            // then: 결재 대기, 잔여 −2일 그대로
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.remaining()).isEqualByComparingTo("-2");
        }
    }

    // 병가 승인 때 남은 연차를 그대로 두는지, 승인 때 조건 다시 보기, 예전 소멸분 되돌리기
    @Nested
    @DisplayName("병가 승인")
    class ApprovalAndForfeit {

        // 2026-10-27 사용자 결정: 병가가 승인되어도 남은 1일 미만 연차(0.5일)는 소멸하지 않고 그대로 남는다.
        // 예전에는 승인과 함께 소멸시키고 알림·메일로 안내했다.
        @Test
        @DisplayName("승인되어도 남은 연차는 소멸하지 않고 그대로 남는다")
        void approvalDoesNotForfeitRemainingAnnualLeave() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인, 소멸 기록 0, 잔여 0.5일 그대로(소멸 0), 소멸 알림 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            verify(notificationService, never()).notify(any(), eq("LEAVE_FORFEITED"), any(), any(), any());
        }

        // 자동 승인처럼 다른 길로 승인돼도 같은 규칙이어야 한다: 인사관리자 직접 등록도 남은 연차를 그대로 둔다.
        @Test
        @DisplayName("인사관리자가 직접 등록해도 남은 연차는 그대로다")
        void hrRegistrationKeepsRemainingAnnualLeave() {
            // given: 잔여 0.5일
            setRemaining(0.5);

            // when: 인사관리자가 병가를 직접 등록(바로 승인)
            LeaveRequestDtos.Response response = service.register(ADMIN,
                    new LeaveRequestDtos.Register(EMP, sick.getId(), TUE, TUE, "사유", null, null));

            // then: 승인, 소멸 기록 0, 잔여 0.5일 그대로
            LeaveRequest request = saved.get(response.id());
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
        }

        // 병가 조건은 승인 때 다시 본다: 신청 뒤 결재 대기 연차 신청이 생겼으면 승인할 수 없다.
        @Test
        @DisplayName("신청 후 대기 중인 연차 신청이 생기면 승인할 수 없다")
        void rejectsApprovalWhenAnnualRequestBecamePending() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기, 그 뒤 결재 대기 연차 신청이 생김
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            when(requestRepository.existsPendingDeducting(EMP, 2027)).thenReturn(true);

            // when & then: 승인은 거부되고 문구는 결재자가 읽도록 "신청자"를 주어로 쓴다
            assertThatThrownBy(() -> service.approve(request.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_PENDING_ANNUAL_EXISTS);
                        assertThat(ex.getMessage()).contains("신청자");
                    });
            // then: 결재 대기 그대로, 잔액 변화 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
        }

        // 신청 뒤 잔여가 1일 이상으로 늘었으면(예: 월별 발생) 병가 조건이 깨져 승인할 수 없다.
        @Test
        @DisplayName("신청 후 잔여가 1일 이상으로 늘면 승인할 수 없다")
        void rejectsApprovalWhenRemainingGrewToOneDayOrMore() {
            // given: 잔여 0.5일일 때 낸 병가, 그 뒤 잔여가 1.5일로 늘어남
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            setRemaining(1.5); // 예: 월별 적치로 연차가 새로 생김

            // when & then: 승인은 "연차 미소진"으로 거부
            assertThatThrownBy(() -> service.approve(request.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED));
        }

        // 반려된 병가는 잔액을 건드리지 않는다.
        @Test
        @DisplayName("반려되면 잔액은 그대로다")
        void rejectionKeepsBalance() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);

            // when: 인사관리자가 반려
            service.reject(request.getId(), ADMIN, "서류 미비");

            // then: 잔여 0.5일 그대로
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
        }

        // 예전 규칙(2026-10-27 전)으로 승인 때 소멸시킨 기록이 남은 병가: 취소하면 그 연차를 돌려주고,
        // 소멸 기록을 0으로 지워 다시 돌려주지 않게 한다.
        @Test
        @DisplayName("예전에 소멸시킨 병가가 취소되면 소멸된 연차를 한 번만 되돌린다")
        void cancellingOldForfeitingSickLeaveRestoresForfeitOnlyOnce() {
            // given: 잔여 0.5일에서 승인된 병가에 예전 규칙의 0.5일 소멸 기록
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            service.approve(request.getId(), ADMIN);
            balance.forfeit(new BigDecimal("0.5"));
            request.recordForfeit(new BigDecimal("0.5"));

            // when: 인사관리자가 취소
            service.cancel(request.getId(), ADMIN, "일정 변경");

            // then: 취소, 잔여 0.5일 복구(소멸 0), 소멸 기록 0
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");

            // when & then: 같은 병가를 한 번 더 취소하면 "취소할 수 없는 상태"로 거부
            assertThatThrownBy(() -> service.cancel(request.getId(), ADMIN, "중복 클릭"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING));
            // then: 두 번째 시도는 소멸분을 또 돌려주지 않아 잔여 0.5일 그대로(1일로 늘지 않는다)
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
        }
    }

    // 신청 창 미리보기가 병가 가능 여부·불가 사유·꺼진 단위를 알려 주는지
    @Nested
    @DisplayName("신청 가능 여부 조회")
    class Eligibility {

        // 잔여 1일 미만이면 미리보기도 병가 신청 가능으로 알려 준다(실제 신청과 같은 판단).
        @Test
        @DisplayName("잔여가 1일 미만이면 병가를 신청할 수 있다고 알려준다")
        void reportsSickLeaveEligibleWhenRemainingBelowOneDay() {
            // given: 잔여 0.5일
            setRemaining(0.5);

            // when: 병가 미리보기
            LeaveRequestDtos.Eligibility result = service.eligibility(EMP, sick.getId(), TUE);

            // then: 신청 가능, 잔여 0.5일
            assertThat(result.allowed()).isTrue();
            assertThat(result.remainingDays()).isEqualByComparingTo("0.5");
        }

        // 병가가 불가하면 미리보기에서 사유와 남은 일수를 알려 준다.
        @Test
        @DisplayName("잔여가 남아 있으면 불가 사유를 알려준다")
        void reportsIneligibleReasonWhenRemainingLeft() {
            // given: 잔여 3일
            setRemaining(3);

            // when: 병가 미리보기
            LeaveRequestDtos.Eligibility result = service.eligibility(EMP, sick.getId(), TUE);

            // then: 불가, 사유와 남은 일수 3일
            assertThat(result.allowed()).isFalse();
            assertThat(result.reason()).contains("3일");
            assertThat(result.remainingDays()).isEqualByComparingTo("3");
        }

        // 정책에서 끈 단위(시간차)는 미리보기에서도 불가로 나와야 한다.
        @Test
        @DisplayName("정책에서 꺼진 종류는 불가로 알려준다")
        void reportsTypeDisabledInPolicyAsIneligible() {
            // given: 정책에서 시간차를 끔
            when(policy.allows(DayPortion.HOURLY)).thenReturn(false);

            // when & then: 시간차 미리보기는 불가
            assertThat(service.eligibility(EMP, hourly.getId(), TUE).allowed()).isFalse();
        }
    }
}
