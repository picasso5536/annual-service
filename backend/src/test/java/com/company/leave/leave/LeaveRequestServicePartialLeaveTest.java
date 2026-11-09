package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 부분 휴가(반차·시간차): 같은 날 조합(오전+오후 반차 허용, 같은 쪽 반차 금지, 시각이 겹치지 않는 반차+시간차 허용, 합계 1일),
 * 취소 요청 중인 날, 시간차 단위, 정책에서 켜기·끄기.
 * 공통 준비({@link LeaveApplyFixture}): 직원 홍길동(10)·인사관리자(1), 휴가 종류 8개(연차·반차·시간차·경조사·병가·공가),
 * 기준일 2027-05-04(화), 공휴일 없음, 일수 계산은 실제 WorkdayCalculator.
 * <p>근거: docs/policy/policy-overview.md 5장 "기본"(388d8fc, 866e7b3, 7cac51f), 4장 "단위"(fc29fae, 0a3a6e2).
 * 2026-10-23 사용자 결정: 반차는 오전+오전·오후+오후만 막고, 시간차는 시작 시각을 골라 반차 시각과 겹치지 않으면 함께 쓴다.
 * 2026-10-26 사용자 결정(유연근무제): 근무 시간을 없애 반차는 정오로만 나누고(오전 = 12:00 전), 시간차는 시작 + 시간 수.
 */
@DisplayName("부분 휴가")
class LeaveRequestServicePartialLeaveTest extends LeaveApplyFixture {

    // 388d8fc: 취소 요청 중인 휴가와 같은 날 새 신청이 되던 버그. 취소가 반려되면 원래 휴가가 되살아나므로 막는다.
    @Test
    @DisplayName("취소 요청 중인 휴가와 같은 날에는 다시 신청할 수 없다")
    void rejectsApplyOnSameDayAsCancelRequestedLeave() {
        // given: 05-04 승인된 연차를 취소 요청하는 중
        LeaveRequest cancelRequested = new LeaveRequest(employee, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "기존");
        cancelRequested.approve(employee, TestClock.CLOCK.instant());
        cancelRequested.requestCancel("일정 변경");
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(cancelRequested));

        // when & then: 같은 날 연차 신청은 "취소 요청 중인 휴가와 날짜가 겹칩니다"로 거부
        assertThatThrownBy(() -> request(annual, null))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP);
                    assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다");
                });
        // then: 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 866e7b3: 취소 요청 중인 날은 종류와 상관없이 막는다. 시간차도 막고 미리보기도 같은 사유를 보인다.
    @Test
    @DisplayName("취소 요청 중인 연차와 같은 날 시간차도 신청할 수 없다")
    void rejectsHourlyOnSameDayAsCancelRequestedAnnual() {
        // given: 05-04 연차가 취소 요청 중
        existingCancelRequested(annual, BigDecimal.ONE);

        // when & then: 시간차 2시간 신청은 거부
        assertThatThrownBy(() -> request(hourly, 2))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
        // when: 같은 날 시간차 미리보기
        LeaveRequestDtos.Eligibility preview = service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null);
        // then: 불가, 같은 사유
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다");
    }

    // 취소 요청 중인 날에는 병가·공가(연차와 무관한 종류)도 신청할 수 없다.
    @Test
    @DisplayName("취소 요청 중인 연차와 같은 날 병가 공가도 신청할 수 없다")
    void rejectsSickOrOfficialOnSameDayAsCancelRequestedAnnual() {
        // given: 잔여 0일, 05-04 연차가 취소 요청 중
        setRemaining(0);
        existingCancelRequested(annual, BigDecimal.ONE);

        // when & then: 병가·공가 모두 같은 사유로 거부
        for (LeaveType type : List.of(sick, publicDuty)) {
            assertThatThrownBy(() -> request(type, null))
                    .as(type.getName())
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
        }
    }

    // 취소 요청 중인 것이 반차여도 오전·오후 조합을 따지지 않고 그날 반차·시간차를 모두 막는다.
    @Test
    @DisplayName("취소 요청 중인 반차가 있는 날에는 반차 시간차도 신청할 수 없다")
    void rejectsHalfDayOrHourlyOnDayWithCancelRequestedHalfDay() {
        // given: 05-04 오전 반차가 취소 요청 중
        existingCancelRequested(morningHalf, new BigDecimal("0.5"));

        // when & then: 반차·시간차 신청 모두 같은 사유로 거부
        assertThatThrownBy(() -> request(morningHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
        assertThatThrownBy(() -> request(hourly, 1))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
        // then: 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 7cac51f + 2026-10-23: 같은 날 반차는 오전+오후만 되고 같은 쪽 두 번은 막는다. 시간차는 오전 반차(12:00 전, 2026-10-26)와
    // 겹치면 막고 오후 시각이면 된다. 종일 휴가는 함께 쓸 수 없다.
    @Test
    @DisplayName("승인된 오전 반차가 있는 날은 오후 반차와 오후 시각의 시간차만 신청할 수 있다")
    void allowsOnlyPmHalfOrPmHourlyOnDayWithApprovedAmHalf() {
        // given: 05-04 승인된 오전 반차
        LeaveRequest approved = new LeaveRequest(employee, morningHalf, TUE, TUE, new BigDecimal("0.5"),
                new BigDecimal("0.5"), 2027, "기존");
        approved.approve(employee, TestClock.CLOCK.instant());
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(approved));

        // when & then: 오후 반차·15시 시간차는 신청되고, 오전 반차·10시 시간차·종일 연차는 거부
        assertThat(request(afternoonHalf, null).getDays()).isEqualByComparingTo("0.5");
        assertThat(hourlyRequest(2, LocalTime.of(15, 0)).timeRange()).isEqualTo("15:00~17:00");
        assertThatThrownBy(() -> request(morningHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("같은 날 오전 반차가 이미 있습니다"));
        assertThatThrownBy(() -> hourlyRequest(1, LocalTime.of(10, 0)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                        .isEqualTo("같은 날 오전 반차(12:00 전)와 시간차(10:00~11:00)의 시각이 겹칩니다."));
        assertThatThrownBy(() -> request(annual, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
    }

    // 경계(2026-10-26): 오전 반차는 12:00 전이라 12:00 에 시작하는 시간차는 겹치지 않고, 12:00 을 걸치는 시간차는 겹친다.
    @Test
    @DisplayName("오전 반차가 있는 날은 12시부터 시작하는 시간차만 함께 쓸 수 있다")
    void allowsOnlyHourlyFromNoonOnDayWithAmHalf() {
        // given: 05-04 오전 반차 결재 대기
        existingRequest(morningHalf, "0.5");

        // when: 12:00 부터 1시간
        LeaveRequest request = hourlyRequest(1, LocalTime.of(12, 0));

        // then: 12:00~13:00 으로 신청된다
        assertThat(request.getStartTime()).isEqualTo(LocalTime.of(12, 0));
        assertThat(request.getEndTime()).isEqualTo(LocalTime.of(13, 0));
        // when & then: 11:00 부터 2시간(11:00~13:00)은 정오를 걸쳐 거부
        assertThatThrownBy(() -> hourlyRequest(2, LocalTime.of(11, 0)))
                .hasMessage("같은 날 오전 반차(12:00 전)와 시간차(11:00~13:00)의 시각이 겹칩니다.");
    }

    // 시각이 있는 시간차(15:00~17:00)가 있으면 오후 반차(12:00부터)는 겹치고 오전 반차는 된다.
    @Test
    @DisplayName("오후 시각의 시간차가 있는 날에는 오전 반차만 신청할 수 있다")
    void allowsOnlyAmHalfOnDayWithPmHourly() {
        // given: 05-04 15:00~17:00 시간차 결재 대기
        existingHourly(LocalTime.of(15, 0), LocalTime.of(17, 0));

        // when & then: 오전 반차는 되고 오후 반차는 시각이 겹쳐 거부
        assertThat(request(morningHalf, null).getDays()).isEqualByComparingTo("0.5");
        assertThatThrownBy(() -> request(afternoonHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("오후 반차(12:00부터)와 시간차(15:00~17:00)"));
    }

    // 시간차끼리는 합계 1일 안이어도 시각이 겹치면 막는다(같은 시간에 두 번 쉬는 것은 없으므로).
    @Test
    @DisplayName("시간차끼리 시각이 겹치면 거부한다")
    void rejectsOverlappingHourlyWindows() {
        // given: 05-04 10:00~12:00 시간차 결재 대기
        existingHourly(LocalTime.of(10, 0), LocalTime.of(12, 0));

        // when & then: 11:00 부터 1시간은 거부, 15:00 부터 1시간은 된다
        assertThatThrownBy(() -> hourlyRequest(1, LocalTime.of(11, 0)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("같은 날 10:00~12:00 시간차와 시각이 겹칩니다."));
        assertThat(hourlyRequest(1, LocalTime.of(15, 0)).timeRange()).isEqualTo("15:00~16:00");
    }

    // 2026-10-26 유연근무제: 점심시간을 따로 셈하지 않는다. 11:00 부터 2시간은 11:00~13:00 이다(예전에는 14:00).
    @Test
    @DisplayName("시간차는 점심시간과 상관없이 시작부터 시간 수만큼이다")
    void hourlyWindowIsStartPlusHoursIgnoringLunch() {
        // when: 11:00 부터 2시간
        LeaveRequest request = hourlyRequest(2, LocalTime.of(11, 0));

        // then: 11:00~13:00, 차감은 2시간(0.25일)
        assertThat(request.timeRange()).isEqualTo("11:00~13:00");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0.25");
    }

    // 출퇴근 시각이 사람마다 달라 이른 시각·늦은 시각도 된다. 막는 것은 자정을 넘기는 것과 시각을 고르지 않은 것뿐이다.
    // 미리보기는 시각을 고르기 전이라 시각 검사를 건너뛴다.
    @Test
    @DisplayName("시간차는 자정을 넘지 않으면 아무 시각에나 시작할 수 있다")
    void hourlyCanStartAnytimeIfNotCrossingMidnight() {
        // when & then: 07:00 부터 1시간, 20:00 부터 3시간(23:00 끝)은 된다
        assertThat(hourlyRequest(1, LocalTime.of(7, 0)).timeRange()).isEqualTo("07:00~08:00");
        assertThat(hourlyRequest(3, LocalTime.of(20, 0)).timeRange()).isEqualTo("20:00~23:00");
        // when & then: 22:00 부터 2시간(00:00 끝, 자정 넘김), 시각 없음은 거부
        assertThatThrownBy(() -> hourlyRequest(2, LocalTime.of(22, 0)))
                .hasMessage("시간차가 자정을 넘습니다. 시작 시각이나 시간을 줄여 주세요.");
        assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(hourly.getId(), TUE, TUE, "사유",
                1, null, null, null))).hasMessage("시간차는 시작 시각을 골라 주세요.");
        // when & then: 시각 없는 미리보기는 되고, 시각을 주면 끝 시각을 알려 준다
        assertThat(service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null).allowed()).isTrue();
        assertThat(service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null, null, LocalTime.of(11, 0)).timeRange())
                .isEqualTo("11:00~13:00");
    }

    // 시각이 없는 예전 시간차는 오전·오후 어느 쪽과 겹치는지 알 수 없어 반차와 함께 쓸 수 없다(예전 규칙 유지).
    @Test
    @DisplayName("시각이 없는 예전 시간차가 있는 날에는 반차를 신청할 수 없다")
    void rejectsHalfDayOnDayWithLegacyHourlyWithoutTimes() {
        // given: 05-04 시간차 2시간(0.25일) 결재 대기
        existingRequest(hourly, "0.25");

        // when & then: 오후 반차 신청은 거부
        assertThatThrownBy(() -> request(afternoonHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("시간차가 있어 반차를 신청할 수 없습니다"));
    }

    // 관리자가 새로 만든 반차처럼 오전·오후를 알 수 없는 반차는 어느 반차와도 함께 쓸 수 없다.
    @Test
    @DisplayName("오전 오후를 알 수 없는 반차는 어느 반차와도 함께 쓸 수 없다")
    void halfDayWithUnknownPortionCannotCombineWithAnyHalfDay() {
        // given: 05-04 오전·오후 구분이 없는 "반차(기타)" 결재 대기
        existingRequest(otherHalf, "0.5");

        // when & then: 오전 반차·오후 반차 모두 거부
        assertThatThrownBy(() -> request(morningHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("같은 날 반차가 이미 있습니다"));
        assertThatThrownBy(() -> request(afternoonHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
    }

    // 시간차는 1시간 = 0.125일: 2시간이면 0.25일(옛 반반차를 대신한다, 0a3a6e2).
    @Test
    @DisplayName("시간차 2시간은 0.25일을 차감한다")
    void twoHourHourlyDeductsQuarterDay() {
        // when: 시간차 2시간 신청
        LeaveRequest request = request(hourly, 2);

        // then: 0.25일 신청, 0.25일 차감
        assertThat(request.getDays()).isEqualByComparingTo("0.25");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0.25");
    }

    // 시간 수만큼 0.125일씩 뺀다: 3시간이면 0.375일.
    @Test
    @DisplayName("시간차는 시간 수만큼 0.125일씩 차감한다")
    void hourlyDeductsEighthDayPerHour() {
        // when: 시간차 3시간 신청
        LeaveRequest request = request(hourly, 3);

        // then: 0.375일 신청, 0.375일 차감
        assertThat(request.getDays()).isEqualByComparingTo("0.375");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0.375");
    }

    // 시간차는 한 건에 1~3시간이다(4시간부터는 반차). 시간을 안 고르거나 4시간이면 거부한다.
    @Test
    @DisplayName("시간차는 1에서 3시간만 신청할 수 있다")
    void hourlyAllowsOnlyOneToThreeHours() {
        // when & then: 시간 없이 낸 신청과 4시간 신청은 거부
        assertThatThrownBy(() -> request(hourly, null)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("1~3시간");
        assertThatThrownBy(() -> request(hourly, 4)).isInstanceOf(BusinessException.class);
    }

    // 정책에서 끈 단위(반차)는 신청할 수 없다.
    @Test
    @DisplayName("정책에서 끈 단위는 신청할 수 없다")
    void rejectsUnitDisabledInPolicy() {
        // given: 정책에서 반차를 끔
        when(policy.allows(DayPortion.HALF)).thenReturn(false);

        // when & then: 오전 반차 신청은 꺼진 종류 오류로 거부
        assertThatThrownBy(() -> request(morningHalf, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_TYPE_DISABLED));
    }

    // 반차·시간차 같은 부분 휴가는 하루만 신청할 수 있다.
    @Test
    @DisplayName("부분 휴가는 하루만 신청할 수 있다")
    void partialLeaveAllowsSingleDayOnly() {
        // when & then: 05-04~05-05 이틀짜리 반차 신청은 기간 오류
        assertThatThrownBy(() -> service.create(EMP,
                new LeaveRequestDtos.Create(morningHalf.getId(), TUE, TUE.plusDays(1), "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
    }

    // 시간차끼리는 같은 날 합계 1일까지 된다(경계: 정확히 1일은 허용).
    @Test
    @DisplayName("같은 날 시간차는 합계 1일까지 함께 신청할 수 있다")
    void allowsSameDayHourlyUpToOneDayTotal() {
        // given: 05-04 시간차 3시간 두 건(0.75일) 결재 대기
        existingRequest(hourly, "0.375");
        existingRequest(hourly, "0.375");

        // when: 2시간 더 신청(합계 1일)
        LeaveRequest request = request(hourly, 2); // 0.375 + 0.375 + 0.25 = 1.0

        // then: 0.25일로 신청된다
        assertThat(request.getDays()).isEqualByComparingTo("0.25");
    }

    // 경계 바로 위: 시간차 합계가 1일을 넘으면(1.125일) 막고, 이미 있는 0.75일을 알려 준다.
    @Test
    @DisplayName("같은 날 시간차 합계가 1일을 넘으면 거부한다")
    void rejectsSameDayHourlyOverOneDayTotal() {
        // given: 05-04 시간차 3시간 두 건(0.75일) 결재 대기
        existingRequest(hourly, "0.375");
        existingRequest(hourly, "0.375");

        // when & then: 3시간 더(합계 1.125일)는 겹침으로 거부
        assertThatThrownBy(() -> request(hourly, 3)) // 1.125일
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP);
                    assertThat(ex.getMessage()).contains("0.75일");
                });
    }

    // 종일 휴가가 있는 날에는 어떤 부분 휴가도 더할 수 없다.
    @Test
    @DisplayName("종일 휴가가 있는 날에는 부분 휴가를 신청할 수 없다")
    void rejectsPartialLeaveOnDayWithFullDayLeave() {
        // given: 05-04 종일 연차 결재 대기
        existingRequest(annual, "1");

        // when & then: 시간차 1시간도 거부
        assertThatThrownBy(() -> request(hourly, 1))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
    }

    // 반대로 부분 휴가가 있는 날에는 종일 휴가를 신청할 수 없다.
    @Test
    @DisplayName("부분 휴가가 있는 날에는 종일 휴가를 신청할 수 없다")
    void rejectsFullDayLeaveOnDayWithPartialLeave() {
        // given: 05-04 시간차 2시간 결재 대기
        existingRequest(hourly, "0.25");

        // when & then: 종일 연차는 거부
        assertThatThrownBy(() -> request(annual, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
    }
}
