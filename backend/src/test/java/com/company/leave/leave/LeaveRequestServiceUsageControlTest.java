package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용 통제: 연차 사용 금지 기간·최소 사전 신청일·최대 연속 사용일·팀 최소 보류 인원과, 거기서 빠지는 종류(경조사·공가 등).
 * 공통 준비({@link LeaveApplyFixture}): 직원 홍길동(10)·인사관리자(1), 휴가 종류 8개(연차·반차·시간차·경조사·병가·공가),
 * 기준일 2027-05-04(화), 공휴일 없음, 일수 계산은 실제 WorkdayCalculator.
 * <p>근거: docs/policy/policy-overview.md 5장 "사용 통제"(d7b19f8, 340140a, d6affa4, 4916d84, d673c0c).
 * 팀 최소 보류 인원의 휴직자(확정된 휴직 기간은 쉬는 사람)와 동시 소속(팀장은 맡은 부서마다 셈)은 2026-11-19 사용자 지적.
 */
@DisplayName("연차 사용 금지 기간과 사용 통제")
class LeaveRequestServiceUsageControlTest extends LeaveApplyFixture {

    // 340140a: 금지 기간 허용은 종류마다 정한다. 경조사·공가는 되고, 병가와 연차는 막힌다.
    @Test
    @DisplayName("금지 기간에 경조사와 공가는 신청되고 병가와 연차는 막힌다")
    void blackoutAllowsCondolenceAndOfficialButBlocksSickAndAnnual() {
        // given: 모든 날이 금지 기간, 잔여 0일
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        setRemaining(0);

        // when & then: 경조사·공가는 결재 대기로 저장, 병가·연차는 금지 기간으로 거부
        assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(request(publicDuty, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertBlockedByBlackout(sick);
        assertBlockedByBlackout(annual);
    }

    // 미리보기도 실제 신청과 같은 금지 기간 판단을 낸다.
    @Test
    @DisplayName("금지 기간 미리보기도 실제 신청과 같다")
    void blackoutPreviewMatchesSubmit() {
        // given: 모든 날이 금지 기간, 잔여 0일
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        setRemaining(0);

        // when: 병가·공가 미리보기
        LeaveRequestDtos.Eligibility sickPreview = service.eligibility(EMP, sick.getId(), TUE, TUE, null, null);
        LeaveRequestDtos.Eligibility publicDutyPreview = service.eligibility(EMP, publicDuty.getId(), TUE, TUE, null, null);

        // then: 병가는 금지 기간 사유로 불가, 공가는 가능
        assertThat(sickPreview.allowed()).isFalse();
        assertThat(sickPreview.reason()).isEqualTo(ErrorCode.LEAVE_BLACKOUT.defaultMessage());
        assertThat(publicDutyPreview.allowed()).isTrue();
    }

    // 2026-10-26 사용자 결정(V29): 금지 기간 허용은 차감 방식에 합쳤다. 공가를 연차 차감으로 바꾸면 금지 기간에 막힌다.
    @Test
    @DisplayName("공가를 연차처럼 차감으로 바꾸면 금지 기간에는 막힌다")
    void officialSetToDeductIsBlockedInBlackout() {
        // given: 모든 날이 금지 기간, 잔여 5일, 공가를 연차 1일 차감 방식으로 수정
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        setRemaining(5);
        publicDuty.update("공가", BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#000", 1, true);

        // when & then: 연차와 무관이 아니게 됐으니 금지 기간 신청 불가
        assertThatThrownBy(() -> request(publicDuty, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.LEAVE_BLACKOUT);
    }

    // 반대로 병가를 연차 차감 방식으로 바꾸면 차감은 되지만 금지 기간 불허는 그대로다.
    @Test
    @DisplayName("병가를 연차처럼 차감으로 바꾸면 차감되고 금지 기간에는 여전히 막힌다")
    void sickSetToDeductIsDeductedAndStillBlockedInBlackout() {
        // given: 잔여 5일, 병가를 연차 1일 차감 방식으로 수정
        setRemaining(5);
        sick.update("병가", BigDecimal.ONE, false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#000", 1, true);

        // when & then: 금지 기간인 날에는 병가가 막힌다
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        assertBlockedByBlackout(sick);

        // when & then: 금지 기간이 아니면 신청되고 1일 차감
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(false);
        assertThat(request(sick, null).getDeductedDays()).isEqualByComparingTo("1");
    }

    // 연차와 무관한 경조사는 마이너스 불허·잔여 0이어도 신청되고 차감하지 않는다(같은 조건의 연차는 잔여 부족).
    @Test
    @DisplayName("연차와 무관한 경조사는 잔여 연차가 없어도 신청되고 차감하지 않는다")
    void nonDeductCondolenceAppliesWithoutRemainingAndNoDeduction() {
        // given: 마이너스 연차 불허, 잔여 0일
        when(policy.isAllowNegative()).thenReturn(false);
        setRemaining(0);

        // when: 경조사 신청
        LeaveRequest request = request(condolence, null);

        // then: 결재 대기, 차감 0. 같은 조건의 연차는 잔여 부족으로 거부
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
        assertThatThrownBy(() -> request(annual, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE));
    }

    // 이 종류의 05-04 신청이 금지 기간 오류로 거부되는지 확인
    private void assertBlockedByBlackout(LeaveType type) {
        assertThatThrownBy(() -> request(type, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT));
    }

    // d7b19f8: 최소 사전 신청일은 일반 연차 차감 종류에만 건다. 병가·공가에는 적용하지 않는다.
    @Test
    @DisplayName("최소 사전 신청 기한은 병가와 공가에도 적용하지 않는다")
    void minAdvanceNoticeDoesNotApplyToSickOrOfficial() {
        // given: 최소 사전 신청 10000일, 잔여 0일
        lenient().when(policy.getMinAdvanceDays()).thenReturn(10_000);
        setRemaining(0);

        // when & then: 05-04 병가·공가 모두 결재 대기로 저장
        assertThat(request(sick, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(request(publicDuty, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 최소 사전 신청일은 경조사에도 적용하지 않는다(같은 조건의 연차는 막혀 대조된다).
    @Test
    @DisplayName("최소 사전 신청 기한은 경조사에 적용하지 않는다")
    void minAdvanceNoticeDoesNotApplyToCondolence() {
        // given: 최소 사전 신청 10000일
        when(policy.getMinAdvanceDays()).thenReturn(10_000);

        // when & then: 경조사는 저장되고 연차는 사전 신청 기한 오류
        assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThatThrownBy(() -> request(annual, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MIN_ADVANCE));
    }

    // 최대 연속 사용일은 경조사에 적용하지 않는다(같은 조건의 연차 3일은 막힌다).
    @Test
    @DisplayName("최대 연속 사용일은 경조사에 적용하지 않는다")
    void maxConsecutiveDaysDoesNotApplyToCondolence() {
        // given: 최대 연속 사용 1일
        when(policy.getMaxConsecutiveDays()).thenReturn(1);

        // when & then: 경조사 3일은 신청되고 연차 3일은 연속 사용 한도 오류
        LeaveRequestDtos.Response ok = service.create(EMP,
                new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE.plusDays(2), "사유"));
        assertThat(ok.days()).isEqualByComparingTo("3");
        assertThatThrownBy(() -> service.create(EMP,
                new LeaveRequestDtos.Create(annual.getId(), TUE.plusDays(7), TUE.plusDays(9), "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE));
    }

    // d6affa4·4916d84: 팀 최소 보류 인원은 신청을 막지 않고 결재 때 경고만 한다.
    @Test
    @DisplayName("팀 최소 보류 인원보다 적게 남아도 연차와 경조사 모두 신청은 막지 않는다")
    void belowTeamMinStaffDoesNotBlockAnnualOrCondolenceApply() {
        // given: 개발팀 3명, 최소 보류 3명, 동료 한 명이 같은 날 승인 휴가
        stubSameDepartmentColleagueLeave(3, 3, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED));

        // when & then: 연차·경조사 모두 결재 대기로 저장된다
        assertThat(request(annual, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 결재함 경고: 부서 재직 인원에서 그날 쉬는 사람(승인·결재 대기·이 신청)을 빼 남는 인원을 세고 내역을 문구로 보여 준다.
    @Test
    @DisplayName("결재함 경고는 부서 재직 인원에서 결재 대기와 승인 휴가를 함께 빼서 남는 인원을 센다")
    void approvalWarningCountsStaffMinusPendingAndApprovedLeave() {
        // given: 5명 중 동료 2명(승인·결재 대기)과 이 신청이 쉬면 2명이 남아 최소 보류 인원 3명보다 적다
        stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED),
                colleagueLeave(12L, TUE, TUE, LeaveRequestStatus.PENDING));
        LeaveRequest request = request(annual, null);

        // when & then: 결재함 경고에 05-04 남는 인원 2명과 부재 내역(승인 1·결재 대기 1·이 신청)
        assertThat(approvalWarning(request)).isEqualTo(TUE.getMonthValue() + "/" + TUE.getDayOfMonth()
                + " 개발팀 남는 인원 2명(전체 5명 · 부재 3명: 승인 1명 · 결재 대기 1명 · 이 신청)으로"
                + " 최소 보류 인원(3명)보다 적습니다. 승인 여부를 판단해 주세요.");
    }

    // 경계: 남는 인원이 최소 보류 인원과 같으면 경고하지 않는다.
    @Test
    @DisplayName("남는 인원이 최소 보류 인원 이상이면 결재함 경고가 없다")
    void noApprovalWarningWhenRemainingStaffMeetsMinimum() {
        // given: 5명 중 2명(동료·이 신청)이 쉬어도 3명이 남는다(최소 보류 3명)
        stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.PENDING));

        // when & then: 경조사 신청의 결재함 경고는 없다
        assertThat(approvalWarning(request(condolence, null))).isNull();
    }

    // 날마다 따로 센다: 신청 기간 안이어도 다른 날 쉬는 동료를 같은 날로 합치지 않는다.
    @Test
    @DisplayName("다른 날 쉬는 동료는 같은 날로 세지 않는다")
    void colleagueOffOnOtherDayIsNotCounted() {
        // given: 화·수 신청, 동료 한 명은 화요일만, 다른 한 명은 수요일만 → 날마다 2명(이 신청 포함)만 쉬어 5명 중 3명이 남는다
        stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED),
                colleagueLeave(12L, TUE.plusDays(1), TUE.plusDays(1), LeaveRequestStatus.PENDING));
        LeaveRequestDtos.Response r = service.create(EMP,
                new LeaveRequestDtos.Create(annual.getId(), TUE, TUE.plusDays(1), "사유"));

        // when & then: 결재함 경고 없음
        assertThat(approvalWarning(saved.get(r.id()))).isNull();
    }

    // d673c0c: 공휴일은 근무일이 아니므로 그날 쉬는 사람이 많아도 부재로 세지 않는다.
    @Test
    @DisplayName("공휴일은 부재로 세지 않는다")
    void holidayIsNotCountedAsAbsence() {
        // given: 화~목 신청인데 수요일이 공휴일, 그 수요일에 동료 2명이 쉰다(4명, 최소 보류 3명)
        java.time.LocalDate wed = TUE.plusDays(1);
        stubSameDepartmentColleagueLeave(3, 4, colleagueLeave(11L, wed, wed, LeaveRequestStatus.APPROVED),
                colleagueLeave(12L, wed, wed, LeaveRequestStatus.PENDING));
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new com.company.leave.calendar.domain.Holiday(wed, "임시공휴일")));
        LeaveRequestDtos.Response r = service.create(EMP,
                new LeaveRequestDtos.Create(annual.getId(), TUE, TUE.plusDays(2), "사유"));

        // when & then: 근무일(화·목)에는 3명이 남아 경고 없음
        assertThat(approvalWarning(saved.get(r.id()))).isNull();
    }

    // 다른 부서 사람의 휴가는 이 부서 남는 인원에 영향이 없고, 반려·취소된 휴가는 겹침 조회 조건(상태)에서 빠진다.
    @Test
    @DisplayName("다른 부서와 반려 취소된 휴가는 세지 않는다")
    void otherDepartmentAndRejectedOrCancelledLeaveAreNotCounted() {
        // given: 개발팀 2명·최소 보류 1명, 같은 날 영업팀 직원의 휴가가 겹침 조회에 섞여 들어옴
        Employee otherDeptEmployee = Employee.builder().email("other@company.com").passwordHash("h").name("타부서")
                .department(new com.company.leave.department.domain.Department("영업팀", null, 0)).build();
        ReflectionTestUtils.setField(otherDeptEmployee.getDepartment(), "id", 9L);
        ReflectionTestUtils.setField(otherDeptEmployee, "id", 21L);
        LeaveRequest otherDeptLeave = new LeaveRequest(otherDeptEmployee, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
        stubSameDepartmentColleagueLeave(1, 2, otherDeptLeave);

        // when & then: 개발팀은 이 신청만 빠져 1명이 남아 경고 없음(타부서 휴가까지 셌다면 0명이 남아 경고)
        assertThat(approvalWarning(request(annual, null))).isNull();
        // then: 겹치는 휴가는 결재 대기·승인·취소 요청 중 상태로만 찾는다(반려·취소된 휴가는 조회에 들어오지 않는다)
        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<LeaveRequestStatus>> statuses =
                ArgumentCaptor.forClass(java.util.Collection.class);
        verify(requestRepository, atLeastOnce()).findByStatusInOverlapping(statuses.capture(), any(), any());
        assertThat(statuses.getAllValues()).allSatisfy(s -> assertThat(s)
                .containsExactlyInAnyOrder(LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED,
                        LeaveRequestStatus.CANCEL_REQUESTED)
                .doesNotContain(LeaveRequestStatus.REJECTED, LeaveRequestStatus.CANCELLED));
    }

    // 부서 인원이 최소 보류 인원과 같으면 한 명만 쉬어도 경고한다.
    @Test
    @DisplayName("부서 인원이 최소 보류 인원보다 적으면 혼자 쉬어도 경고한다")
    void warnsEvenAloneWhenDepartmentSmallerThanMinimum() {
        // given: 개발팀 2명, 최소 보류 2명, 다른 휴가 없음
        stubSameDepartmentColleagueLeave(2, 2);

        // when & then: 경고에 남는 인원 1명과 최소 보류 인원(2명)
        assertThat(approvalWarning(request(annual, null)))
                .contains("개발팀 남는 인원 1명(전체 2명 · 부재 1명: 승인 0명 · 결재 대기 0명 · 이 신청)")
                .contains("최소 보류 인원(2명)");
    }

    // 관리 전용 계정은 재직 인원에 들어가지 않으므로 그 휴가도 부재로 빼지 않는다.
    @Test
    @DisplayName("관리 전용 계정의 휴가는 남는 인원을 줄이지 않는다")
    void adminOnlyAccountLeaveDoesNotReduceRemainingStaff() {
        // given: 재직 인원 3명(관리 전용 계정은 인원에 없음), 최소 보류 2명. 관리 전용 계정이 같은 날 쉬어도 2명이 남는다
        LeaveRequest adminLeave = colleagueLeave(15L, TUE, TUE, LeaveRequestStatus.APPROVED);
        ReflectionTestUtils.setField(adminLeave.getEmployee(), "systemAccount", true);
        stubSameDepartmentColleagueLeave(2, 3, adminLeave);

        // when & then: 결재함 경고 없음
        assertThat(approvalWarning(request(annual, null))).isNull();
    }

    // 여러 날 신청이면 가장 적게 남는 날을 골라 경고한다.
    @Test
    @DisplayName("가장 적게 남는 날을 알려 준다")
    void reportsDayWithFewestRemainingStaff() {
        // given: 화·수 신청. 화요일은 동료 1명, 수요일은 동료 2명이 쉰다 → 4명 중 수요일에 1명만 남는다
        java.time.LocalDate wed = TUE.plusDays(1);
        stubSameDepartmentColleagueLeave(3, 4, colleagueLeave(11L, TUE, wed, LeaveRequestStatus.APPROVED),
                colleagueLeave(12L, wed, wed, LeaveRequestStatus.PENDING));
        LeaveRequestDtos.Response r = service.create(EMP,
                new LeaveRequestDtos.Create(annual.getId(), TUE, wed, "사유"));

        // when & then: 경고는 수요일 기준(남는 인원 1명, 부재 3명)
        assertThat(approvalWarning(saved.get(r.id())))
                .startsWith(wed.getMonthValue() + "/" + wed.getDayOfMonth() + " 개발팀 남는 인원 1명(전체 4명 · 부재 3명");
    }

    // 2026-11-19 사용자 지적: 확정된 휴직 기간인 사람은 그날 쉬는 사람이다(예전에는 남는 인원으로 셌다). 날마다 따로 센다.
    @Test
    @DisplayName("확정된 휴직 기간인 동료는 그날 쉬는 사람으로 세고 휴직으로 따로 보여 준다")
    void colleagueOnApprovedAbsenceCountsAsAwayThatDay() {
        // given: 화·수 신청, 개발팀 5명·최소 보류 3명. 동료 12는 화·수 결재 대기 휴가, 동료 11은 수요일부터 확정 휴직
        java.time.LocalDate wed = TUE.plusDays(1);
        LeaveRequest pendingLeave = colleagueLeave(12L, TUE, wed, LeaveRequestStatus.PENDING);
        stubSameDepartmentColleagueLeave(3, 5, pendingLeave);
        lenient().when(employeeService.activeStaffIds(3L)).thenReturn(Set.of(EMP, 11L, 12L, 101L, 102L));
        stubApprovedAbsence(colleague(11L), wed, wed.plusMonths(6));
        LeaveRequestDtos.Response r = service.create(EMP,
                new LeaveRequestDtos.Create(annual.getId(), TUE, wed, "사유"));

        // when & then: 화요일은 3명이 남지만 수요일은 휴직자까지 빠져 2명이 남는다(휴직자는 "휴직 1명"으로 따로 표시, 2026-11-19 사용자 요청)
        assertThat(approvalWarning(saved.get(r.id()))).isEqualTo(wed.getMonthValue() + "/" + wed.getDayOfMonth()
                + " 개발팀 남는 인원 2명(전체 5명 · 부재 3명: 승인 0명 · 결재 대기 1명 · 휴직 1명 · 이 신청)으로"
                + " 최소 보류 인원(3명)보다 적습니다. 승인 여부를 판단해 주세요.");
    }

    // 휴직 기간에 휴가 기록도 남아 있으면 같은 사람을 두 번 빼지 않는다.
    @Test
    @DisplayName("휴직과 휴가가 겹친 동료는 한 번만 센다")
    void colleagueOnAbsenceAndLeaveIsCountedOnce() {
        // given: 개발팀 4명·최소 보류 2명. 동료 11은 화요일 승인 휴가가 있고 같은 날 확정 휴직 기간이기도 하다
        LeaveRequest leave = colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED);
        stubSameDepartmentColleagueLeave(2, 4, leave);
        stubApprovedAbsence(leave.getEmployee(), TUE, TUE.plusMonths(3));

        // when & then: 동료 11과 이 신청 2명만 빠져 2명이 남아 경고 없음(두 번 셌다면 1명이 남아 경고)
        assertThat(approvalWarning(request(annual, null))).isNull();
    }

    // CLAUDE.md "팀장은 맡은 부서 전부에 소속": 여러 부서를 맡은 팀장의 신청은 맡은 부서마다 따로 센다(예전에는 대표 소속 부서만).
    @Test
    @DisplayName("여러 부서를 맡은 팀장의 신청은 맡은 부서마다 따로 세어 가장 적게 남는 부서를 알려 준다")
    void multiTeamLeadApplicantIsCheckedInEveryLedDepartment() {
        // given: 신청자는 개발팀 소속이면서 디자인팀 팀장. 개발팀 5명은 다른 휴가 없음, 디자인팀 3명은 동료 31이 화요일 승인 휴가(최소 보류 2명)
        Department designTeam = team("디자인팀", 4L);
        Employee designMate = colleague(31L);
        ReflectionTestUtils.setField(designMate, "department", designTeam);
        LeaveRequest designLeave = new LeaveRequest(designMate, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
        designLeave.approve(designMate, TestClock.CLOCK.instant());
        stubSameDepartmentColleagueLeave(2, 5, designLeave);
        employee.addTeamLead(designTeam);
        lenient().when(employeeService.activeStaffIds(4L)).thenReturn(Set.of(EMP, 31L, 32L));

        // when & then: 개발팀은 4명이 남아 괜찮지만 디자인팀은 1명이 남아 디자인팀 기준으로 경고
        assertThat(approvalWarning(request(annual, null)))
                .startsWith(TUE.getMonthValue() + "/" + TUE.getDayOfMonth()
                        + " 디자인팀 남는 인원 1명(전체 3명 · 부재 2명: 승인 1명 · 결재 대기 0명 · 이 신청)");
    }

    // 대표 소속이 다른 부서인 팀장도 맡은 부서의 인원이고, 그 사람의 휴가는 맡은 부서의 남는 인원을 줄인다.
    @Test
    @DisplayName("대표 소속이 다른 부서인 팀장의 휴가도 맡은 부서에서 쉬는 사람으로 센다")
    void leadFromOtherPrimaryDepartmentCountsInLedDepartment() {
        // given: 개발팀 3명(신청자·팀장·직원 1명)·최소 보류 2명. 팀장 11은 대표 소속이 영업팀이고 화요일 결재 대기 휴가
        Employee lead = colleague(11L);
        ReflectionTestUtils.setField(lead, "department", team("영업팀", 9L));
        lead.addTeamLead(devTeam);
        LeaveRequest leadLeave = new LeaveRequest(lead, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
        stubSameDepartmentColleagueLeave(2, 3, leadLeave);

        // when & then: 팀장과 이 신청이 빠져 개발팀에 1명이 남아 경고(대표 소속만 봤다면 2명이 남아 경고 없음)
        assertThat(approvalWarning(request(annual, null)))
                .contains("개발팀 남는 인원 1명(전체 3명 · 부재 2명: 승인 0명 · 결재 대기 1명 · 이 신청)");
    }

    private final Department devTeam = team("개발팀", 3L);

    // 팀 최소 보류 인원 계산에 쓰는 부서(개발팀은 id 3)
    private static Department team(String name, long id) {
        Department team = new Department(name, null, 0);
        ReflectionTestUtils.setField(team, "id", id);
        return team;
    }

    /**
     * 신청자를 개발팀에 넣고, 팀 최소 보류 인원과 개발팀 재직 인원, 겹치는 다른 사람의 휴가(대기·승인·취소 요청 중 조회 결과)를 정한다.
     */
    private void stubSameDepartmentColleagueLeave(int minStaff, long headcount, LeaveRequest... leaves) {
        ReflectionTestUtils.setField(employee, "department", devTeam);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of(leaves));
        lenient().when(policy.getMinTeamStaff()).thenReturn(minStaff);
        lenient().when(employeeService.activeStaffIds(3L)).thenReturn(devTeamStaff(headcount, leaves));
    }

    // 개발팀 소속 재직 직원 ID: 신청자, 개발팀 소속(팀장 동시 소속 포함)이고 관리 전용 계정이 아닌 휴가 주인, 나머지는 휴가 없는 직원으로 채워 headcount 명
    private Set<Long> devTeamStaff(long headcount, LeaveRequest... leaves) {
        Set<Long> staff = new LinkedHashSet<>();
        staff.add(EMP);
        for (LeaveRequest leave : leaves) {
            Employee owner = leave.getEmployee();
            if (owner.getMemberDepartmentIds().contains(3L) && !owner.isSystemAccount()) {
                staff.add(owner.getId());
            }
        }
        for (long id = 101; staff.size() < headcount; id++) {
            staff.add(id);
        }
        return staff;
    }

    // 이 직원의 확정된 휴직을 신청 기간 겹침 조회 결과로 정한다
    private void stubApprovedAbsence(Employee who, java.time.LocalDate start, java.time.LocalDate end) {
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 1);
        LeaveOfAbsence absence = LeaveOfAbsence.register(who, childcare, start, end, null, who,
                TestClock.CLOCK.instant());
        lenient().when(absenceRepository.findApprovedBetween(any(), any())).thenReturn(List.of(absence));
    }

    // 개발팀 동료(휴가 없음)
    private Employee colleague(long id) {
        Employee mate = Employee.builder().email("mate" + id + "@company.com").passwordHash("h").name("동료" + id)
                .department(devTeam).build();
        ReflectionTestUtils.setField(mate, "id", id);
        return mate;
    }

    // 개발팀 동료의 휴가(APPROVED 면 승인 처리, 아니면 결재 대기)
    private LeaveRequest colleagueLeave(long id, java.time.LocalDate start, java.time.LocalDate end,
                               LeaveRequestStatus status) {
        Employee mate = colleague(id);
        LeaveRequest leave = new LeaveRequest(mate, annual, start, end, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
        if (status == LeaveRequestStatus.APPROVED) {
            leave.approve(mate, TestClock.CLOCK.instant());
        }
        return leave;
    }

    // 이 신청 하나가 든 인사관리자 결재함을 열어 결재 경고 문구를 읽는다
    private String approvalWarning(LeaveRequest request) {
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(request));
        return service.pendingForApprover(ADMIN).getFirst().approvalWarning();
    }
}
