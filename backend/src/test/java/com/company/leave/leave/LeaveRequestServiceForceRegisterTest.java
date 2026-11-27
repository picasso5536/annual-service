package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.dto.LeaveRequestDtos;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 인사관리자 강제 등록: 지난 날짜도 바로 승인 상태로 넣는다. 금지 기간·사전 신청 기한은 보지 않지만 주말·공휴일과
 * 입사일보다 앞선 시작일은 막는다(입사일 하한은 2026-11-10 사용자 결정).
 * 팀장은 못 하고 시스템 관리자는 한다. 본인 휴가 강제 등록은 이벤트 로그에 따로 남긴다.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * <p>근거: docs/policy/policy-overview.md 8장 "인사관리자 직접 처리", docs/decisions/2026-10-28-security-review.md L7.
 */
@DisplayName("휴가 강제 등록")
class LeaveRequestServiceForceRegisterTest extends LeaveDecisionFixture {

    // 8장 강제 등록: 지난 날짜도 바로 승인 상태로 넣고 차감·캘린더·알림을 승인과 같게 처리한다.
    @Test
    @DisplayName("인사관리자는 지난 날짜의 휴가를 바로 승인 상태로 등록한다")
    void hrRegistersPastLeaveDirectlyAsApproved() {
        // when: 인사관리자가 파트원의 지난 화요일(2026-09-01) 연차를 등록
        LeaveRequestDtos.Response response = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: 승인 상태, 처리자는 인사관리자, 1일 차감, 캘린더 일정, 파트원에게 등록 알림·파트장에게 승인 안내
        LeaveRequest request = requests.get(response.id());
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(hrAdmin);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        verify(calendarEventRepository).save(any());
        verify(notificationService).notify(eq(13L), eq("LEAVE_REGISTERED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(7L), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
    }

    // 직접 등록한 휴가는 뒤이은 취소·강제 취소 메일도 "등록 사유"로 써야 하므로 행에 표시를 남긴다(V40, 2026-11-27 사용자 결정).
    // 직원이 낸 신청에는 표시가 없어야 한다(자동 승인돼도 직원 신청이다).
    @Test
    @DisplayName("직접 등록한 휴가에만 직접 등록 표시가 남는다")
    void onlyDirectRegistrationMarksLeave() {
        // when: 인사관리자가 파트원의 지난 화요일을 등록하고, 파트원 본인은 다음 주를 신청
        LeaveRequestDtos.Response registered = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));
        LeaveRequestDtos.Response submitted = service.create(partMember.getId(), createForm());

        // then: 등록한 휴가만 표시가 있다
        assertThat(requests.get(registered.id()).isDirectRegistered()).isTrue();
        assertThat(requests.get(submitted.id()).isDirectRegistered()).isFalse();
    }

    // 강제 등록은 사용 통제(금지 기간·최소 사전 신청일)를 적용하지 않는다. 같은 조건의 직원 신청은 두 통제에 각각 막혀 대조가 된다.
    @Test
    @DisplayName("강제 등록은 블랙아웃과 사전 신청 기한을 적용하지 않는다")
    void forceRegisterIgnoresBlackoutAndAdvanceNotice() {
        // given: 모든 날이 금지 기간, 최소 사전 신청 14일(오늘 2026-10-21 기준 11-04 전은 기한 안)
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        when(policy.getMinAdvanceDays()).thenReturn(14);

        // when: 인사관리자가 지난 화요일을 강제 등록(금지 기간이자 기한 안이지만 예외 없이 통과해야 한다)
        LeaveRequestDtos.Response registered = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));
        // then: 바로 승인 상태로 등록된다
        assertThat(registered.status()).isEqualTo(LeaveRequestStatus.APPROVED);

        // when & then: 같은 조건에서 직원 본인 신청은 금지 기간으로 막힌다
        assertThatThrownBy(() -> service.create(partMember.getId(), createForm()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT));

        // given: 금지 기간을 없애 사전 신청 기한만 남김
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(false);
        LocalDate twoDaysLater = LocalDate.now(TestClock.CLOCK).plusDays(2); // 2026-10-23(금), 14일 기한 안
        // when & then: 직원 본인이 이틀 뒤를 신청하면 최소 사전 신청 기한으로 막힌다
        assertThatThrownBy(() -> service.create(partMember.getId(), new LeaveRequestDtos.Create(1L, twoDaysLater, twoDaysLater, "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MIN_ADVANCE));
    }

    // 강제 등록도 근무일만 넣는다(주말·공휴일은 차감할 날이 없다).
    @Test
    @DisplayName("강제 등록도 주말이나 공휴일에는 할 수 없다")
    void forceRegisterRejectsWeekendOrHoliday() {
        // when & then: 토요일(2026-09-05) 등록은 기간 오류
        assertThatThrownBy(() -> service.register(hrAdmin.getId(), registerForm(partMember, PAST_SAT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
        // then: 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 2026-11-10 사용자 결정: 강제 등록이 건너뛰는 것은 회사 사용 통제뿐이고, 입사 전은 회사에 없던 날이라 막는다.
    // 넣으면 받은 적 없는 날이 첫 연차 기간에서 깎인다. 하루짜리뿐 아니라 시작일만 입사일 앞에 걸친 기간도 막아야 한다.
    @Test
    @DisplayName("강제 등록도 시작일이 입사일보다 앞이면 할 수 없다")
    void forceRegisterRejectsStartBeforeHireDate() {
        // given: 파트원 입사일 2026-09-02(수)
        partMember.changeHireDate(LocalDate.of(2026, 9, 2));
        String expected = "입사일(2026-09-02) 전 날짜에는 휴가를 넣을 수 없습니다.";

        // when & then: 입사 전날(09-01) 하루 등록은 기간 오류
        assertThatThrownBy(() -> service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                    assertThat(ex.getMessage()).isEqualTo(expected);
                });
        // when & then: 입사 전날~입사일(09-01~09-02)처럼 시작일만 앞에 걸친 기간도 같은 안내로 막힌다
        assertThatThrownBy(() -> service.register(hrAdmin.getId(), new LeaveRequestDtos.Register(
                partMember.getId(), 1L, PAST_TUE, PAST_TUE.plusDays(1), "병원", null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage()).isEqualTo(expected));
        // then: 아무것도 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 경계: 입사일 당일은 회사에 있던 날이라 등록된다. 하루 차이로 막으면 입사 첫날 휴가를 넣을 수 없다.
    @Test
    @DisplayName("입사일 당일은 강제 등록할 수 있다")
    void forceRegisterAllowsHireDateItself() {
        // given: 파트원 입사일 2026-09-01(화)
        partMember.changeHireDate(PAST_TUE);

        // when: 인사관리자가 입사일 당일 연차를 강제 등록
        LeaveRequestDtos.Response response = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: 승인 상태로 등록된다
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 강제 등록은 인사관리자·시스템 관리자만 할 수 있다.
    @Test
    @DisplayName("팀장은 강제 등록을 할 수 없고 시스템 관리자는 할 수 있다")
    void leadCannotForceRegisterButSystemAdminCan() {
        // when & then: 파트장 등록은 권한 없음
        assertThatThrownBy(() -> service.register(partLead.getId(), registerForm(partMember, PAST_TUE)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // when: 시스템 관리자가 등록
        LeaveRequestDtos.Response response = service.register(systemAdmin.getId(), registerForm(partMember, PAST_TUE));
        // then: 승인 상태로 등록된다
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 보안 점검 2026-10-28 L7: 인사관리자가 본인 휴가를 강제 등록하면 금지 기간·사전 신청·연속 한도를 건너뛴다.
    // 막지는 않되(사용자 결정) 포상 본인 지급(self_grant)처럼 이벤트 로그에 본인 등록을 따로 남겨 나중에 찾을 수 있게 한다.
    @Test
    @DisplayName("인사관리자가 본인 휴가를 강제 등록하면 본인 등록으로 이벤트 로그에 남는다")
    void hrForceRegisteringOwnLeaveIsLoggedAsSelfRegistration() {
        // when: 인사관리자가 자기 지난 화요일 연차를 강제 등록
        LeaveRequestDtos.Response response = service.register(hrAdmin.getId(), registerForm(hrAdmin, PAST_TUE));

        // then: 등록은 지금처럼 승인 상태로 되고, 이벤트 로그에 "self_register"(본인 휴가 강제 등록)가 남는다
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService).record(eq("self_register"), eq("leave-requests"), eq(String.valueOf(response.id())),
                contains("본인 휴가 강제 등록"), eq(true));
    }

    // L7 의 반대쪽: 다른 직원을 등록하는 평소의 강제 등록에는 본인 표시를 남기지 않는다(엉뚱한 기록이 섞이지 않게).
    @Test
    @DisplayName("다른 직원의 휴가를 강제 등록하면 본인 등록 기록은 남지 않는다")
    void forceRegisteringOthersLeaveIsNotLoggedAsSelfRegistration() {
        // when: 인사관리자가 파트원의 지난 화요일 연차를 강제 등록
        service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: self_register 기록이 없다
        verify(auditService, never()).record(eq("self_register"), anyString(), anyString(), anyString(),
                anyBoolean());
    }

    // 관리 전용 계정(admin)도 새 기능 테스트용으로 휴가를 신청하고 등록 대상이 될 수 있다(d0fb939).
    @Test
    @DisplayName("관리 전용 계정도 테스트용으로 휴가를 신청하고 등록 대상이 될 수 있다")
    void adminAccountCanApplyAndBeForceRegisteredForTesting() {
        // when: admin 본인 신청, 인사관리자가 admin 의 지난 화요일 휴가를 등록
        LeaveRequestDtos.Response requested = service.create(systemAdmin.getId(), createForm());
        LeaveRequestDtos.Response registered = service.register(hrAdmin.getId(), registerForm(systemAdmin, PAST_TUE));

        // then: 관리 전용 계정도 자가 승인할 수 있어 본인 신청은 바로 자동 승인된다(2026-10-21)
        assertThat(requested.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(registered.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        // then: 앞날 근무일(2027-05-11 화) 미리보기도 막히지 않는다(관리 전용 계정이라는 불가 사유가 없다)
        LocalDate nextTuesday = TUE.plusWeeks(1);
        LeaveRequestDtos.Eligibility preview = service.eligibility(systemAdmin.getId(), 1L, nextTuesday, nextTuesday, null, null);
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.reason()).isNull();
    }
}
