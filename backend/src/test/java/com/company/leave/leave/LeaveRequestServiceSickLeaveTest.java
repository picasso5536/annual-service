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
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.policy.domain.GrantBasis;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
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
 * 2026-11-12 사용자 결정(Fable 점검 2026-11-12 M4): 병가는 연차 기산일을 걸쳐 신청·승인할 수 없다. 기산일부터는 새 연차가
 * 생기므로 그 날짜는 연차로 따로 신청한다.
 * Fable 점검 2026-11-12 L11: 기산일에 매일 부여 작업이 돌기 전(새 기간 부여 0)이면 곧 부여될 연차(예상)로 조건을 본다.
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

    // 병가가 연차 기산일을 걸치지 못하는지(Fable 점검 2026-11-12 M4). "잔여 1일 미만"은 시작일 기간만 보므로,
    // 걸치게 두면 기산일부터 새 연차가 생겨도 병가로 쓰게 된다
    @Nested
    @DisplayName("병가와 연차 기산일")
    class PeriodBoundary {

        // 2020-03-14 입사(입사일 기준): 지금 기간은 2026-03-14 ~ 2027-03-13, 2027-03-14 부터 새 기간
        static final LocalDate HIRE = LocalDate.of(2020, 3, 14);
        static final LocalDate MON_BEFORE_ANNIVERSARY = LocalDate.of(2027, 3, 8);

        // 점검에서 찾은 예: 잔여 0.5일에서 3-08 ~ 3-31 병가가 통과해 3-14 부터 생기는 연차를 쓰지 않고 병가로 쉬었다
        @Test
        @DisplayName("입사일 기준에서 기산일을 걸친 병가는 신청할 수 없고 기산일을 알려 준다")
        void rejectsSickLeaveCrossingHireAnniversary() {
            // given: 2020-03-14 입사, 입사일 기준, 잔여 0.5일
            employee.changeHireDate(HIRE);
            setRemaining(0.5);

            // when & then: 3-08 ~ 3-31 병가는 기간 오류로 거부되고 기산일 2027-03-14 와 연차로 신청하라는 안내가 나온다
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(sick.getId(),
                    MON_BEFORE_ANNIVERSARY, LocalDate.of(2027, 3, 31), "사유", null, null, null, null)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).contains("2027-03-14").contains("연차로 신청");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 경계: 기산일 전날(3-13)까지는 지금 기간 안이라 그대로 신청된다. 하루 차이로 막히지 않아야 한다
        @Test
        @DisplayName("기산일 전날에 끝나는 병가는 신청할 수 있다")
        void allowsSickLeaveEndingDayBeforeAnniversary() {
            // given: 2020-03-14 입사, 입사일 기준, 잔여 0.5일
            employee.changeHireDate(HIRE);
            setRemaining(0.5);

            // when: 3-08 ~ 3-13 병가 신청
            LeaveRequestDtos.Response response = service.create(EMP, new LeaveRequestDtos.Create(sick.getId(),
                    MON_BEFORE_ANNIVERSARY, LocalDate.of(2027, 3, 13), "사유", null, null, null, null));

            // then: 결재 대기로 저장되고 지금 기간(2026)에 속한다
            LeaveRequest request = saved.get(response.id());
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request.getAppliedYear()).isEqualTo(2026);
        }

        // 회계연도 기준이면 기산일은 회계연도 시작일(1월 1일)이다. 연말에 시작해 새해로 넘어가는 병가도 같은 규칙으로 막는다
        @Test
        @DisplayName("회계연도 기준에서 1월 1일을 걸친 병가는 신청할 수 없다")
        void rejectsSickLeaveCrossingFiscalYearStart() {
            // given: 회계연도 기준(1월 1일 시작), 잔여 0.5일
            when(policy.getGrantBasis()).thenReturn(GrantBasis.FISCAL_YEAR);
            when(policy.getFiscalStartMonth()).thenReturn(1);
            when(policy.getFiscalStartDay()).thenReturn(1);
            setRemaining(0.5);

            // when & then: 2026-12-28 ~ 2027-01-05 병가는 거부되고 기산일 2027-01-01 을 알려 준다
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(sick.getId(),
                    LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 5), "사유", null, null, null, null)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).contains("2027-01-01");
                    });
        }

        // 이 검사가 생기기 전에 들어온 결재 대기 병가가 기산일을 걸치면, 승인 때 다시 보아 막는다
        @Test
        @DisplayName("예전에 들어온 기산일을 걸친 결재 대기 병가는 승인할 수 없다")
        void rejectsApprovalOfOldPendingSickLeaveCrossingAnniversary() {
            // given: 2020-03-14 입사, 잔여 0.5일, 예전에 저장된 3-08 ~ 3-31 병가 결재 대기(지금 기간 2026)
            employee.changeHireDate(HIRE);
            setRemaining(0.5);
            LeaveRequest old = new LeaveRequest(employee, sick, MON_BEFORE_ANNIVERSARY, LocalDate.of(2027, 3, 31),
                    new BigDecimal("18"), BigDecimal.ZERO, 2026, "사유");
            requestRepository.save(old);

            // when & then: 승인은 기간 오류로 거부되고 결재자가 읽도록 "신청자"를 주어로 쓴다
            assertThatThrownBy(() -> service.approve(old.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).contains("신청자").contains("2027-03-14");
                    });
            // then: 결재 대기 그대로
            assertThat(old.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    // 기산일 0시부터 매일 부여 작업(정책의 부여 시각, 기본 01:00)이 돌기 전까지는 새 기간이 아직 부여되지 않아 잔여가 0으로
    // 보인다. 그 사이에 병가를 내면 곧 생길 연차를 두고 병가로 쉬게 되므로 예상 부여 일수로 본다(Fable 점검 2026-11-12 L11)
    @Nested
    @DisplayName("기산일 부여 전 병가")
    class BeforeGrant {

        // 2025-10-21 입사(입사일 기준): 오늘(2026-10-21)이 1년 되는 기산일, 새 기간 2026 에 15일이 부여될 예정
        static final LocalDate HIRED_YEAR_AGO = LocalDate.of(2025, 10, 21);

        /** 기본 정책 값(기본 15일, 2년마다 1일, 상한 25일)으로 예상 부여를 계산하게 한다 */
        void standardAccrual() {
            lenient().when(policy.getBaseAnnualDays()).thenReturn(BigDecimal.valueOf(15));
            lenient().when(policy.getSeniorityStepYears()).thenReturn(2);
            lenient().when(policy.getSeniorityIncrementDays()).thenReturn(BigDecimal.ONE);
            lenient().when(policy.getMaxAnnualDays()).thenReturn(BigDecimal.valueOf(25));
        }

        // 점검에서 찾은 예: 기산일 00:30 에는 새 기간 잔액 행이 없거나 부여 0이라 "1일 미만"을 통과했다
        @Test
        @DisplayName("기산일에 부여 작업 전이면 곧 부여될 연차로 보아 병가를 신청할 수 없고 미리보기도 같다")
        void rejectsSickLeaveOnAnniversaryBeforeGrant() {
            // given: 오늘이 기산일, 새 기간 잔액은 아직 부여 0(부여 작업 전)
            employee.changeHireDate(HIRED_YEAR_AGO);
            standardAccrual();
            setRemaining(0);

            // when & then: 병가 신청은 "연차 미소진"으로 거부되고 곧 부여될 15일을 알려 준다
            assertThatThrownBy(() -> request(sick, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED);
                        assertThat(ex.getMessage()).contains("15일");
                    });
            verify(requestRepository, never()).save(any());
            // when & then: 신청 창 미리보기도 같은 판단(불가, 같은 문구)
            LeaveRequestDtos.Eligibility preview = service.eligibility(EMP, sick.getId(), TUE);
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).contains("15일");
        }

        // 부여 작업이 돈 뒤에는 저장된 잔액 그대로 본다: 새 기간 연차를 거의 다 썼으면 병가를 쓸 수 있다
        @Test
        @DisplayName("기산일에 부여된 뒤 잔여가 1일 미만이면 병가를 신청할 수 있다")
        void allowsSickLeaveAfterGrantWhenRemainingBelowOneDay() {
            // given: 오늘이 기산일, 부여 15일 중 14.5일을 이미 씀(잔여 0.5일)
            employee.changeHireDate(HIRED_YEAR_AGO);
            standardAccrual();
            balance.setGranted(BigDecimal.valueOf(15));
            balance.addUsed(new BigDecimal("14.5"));

            // when: 병가 신청
            LeaveRequest request = request(sick, null);

            // then: 결재 대기로 저장된다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 부여 작업은 앞 기간에 당겨쓴 연차를 새 기간에서 갚는다. 예상치도 같은 셈이어야 다 갚고 남는 것이 없는 사람이 막히지 않는다
        @Test
        @DisplayName("부여 전이라도 앞 기간에 당겨쓴 연차를 갚고 남는 것이 1일 미만이면 병가를 신청할 수 있다")
        void allowsSickLeaveBeforeGrantWhenBorrowedLeaveUsesUpNewPeriod() {
            // given: 오늘이 기산일(부여 전), 앞 기간(2025)에 15일을 당겨씀(잔여 −15일)
            employee.changeHireDate(HIRED_YEAR_AGO);
            standardAccrual();
            setRemaining(0);
            LeaveBalance previous = new LeaveBalance(EMP, 2025);
            previous.addUsed(BigDecimal.valueOf(15));
            lenient().when(balanceService.find(EMP, 2025)).thenReturn(Optional.of(previous));

            // when: 병가 신청
            LeaveRequest request = request(sick, null);

            // then: 예상 15일 − 갚을 15일 = 0일이라 결재 대기로 저장된다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 부여가 끝난 기간 중간에는 예전처럼 저장된 잔액을 본다(예상 부여 17일로 다시 셈하지 않는다)
        @Test
        @DisplayName("기간 중간에는 저장된 잔액으로 보아 잔여 1일 미만이면 병가를 신청할 수 있다")
        void midPeriodUsesStoredBalance() {
            // given: 2020-03-14 입사(지금 기간 2026-03-14 ~ 2027-03-13, 예상 부여 17일), 저장된 잔여 0.5일
            employee.changeHireDate(LocalDate.of(2020, 3, 14));
            standardAccrual();
            setRemaining(0.5);

            // when: 지금 기간 안의 날짜(2026-11-03, 화)에 병가 신청
            LocalDate day = LocalDate.of(2026, 11, 3);
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), day, day, "사유", null, null, null, null));

            // then: 결재 대기로 저장되고 지금 기간(2026)에 속한다
            LeaveRequest request = saved.get(response.id());
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request.getAppliedYear()).isEqualTo(2026);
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
