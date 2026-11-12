package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 퇴사한 직원의 휴가: 결재 대기 중에 퇴사 처리된 직원의 휴가는 승인할 수 없고(반려 안내), 인사관리자도 퇴사자에게 강제 등록할 수
 * 없다. 승인·등록은 연차를 빼고 캘린더에 올리고 참조 메일까지 보내기 때문이다. 반려는 그대로 된다.
 * 포상 승인·지급이 퇴사자를 막는 것과 같은 규칙이다.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 플랫폼파트(파트장) 소속 파트원, 경영지원팀(인사관리자).
 * <p>근거: Fable 점검 2026-11-12 L6, docs/policy/policy-overview.md 8장 "인사관리자 직접 처리".
 */
@DisplayName("퇴사한 직원의 휴가 승인·강제 등록")
class LeaveRequestServiceResignedTest extends LeaveDecisionFixture {

    // L6: 예전에는 퇴사자의 결재 대기 휴가를 승인하면 연차 차감·캘린더 등록·참조 메일이 그대로 나갔다.
    @Test
    @DisplayName("퇴사한 직원의 결재 대기 휴가는 승인할 수 없고 반려하라고 안내한다")
    void approvingResignedEmployeesPendingLeaveIsRejected() {
        // given: 파트원이 연차를 신청해 둔 뒤 퇴사 처리됨
        LeaveRequest request = pendingRequest(partMember);
        partMember.resign(LocalDate.now(TestClock.CLOCK));

        // when & then: 파트장이 승인하면 충돌 오류와 반려 안내
        assertThatThrownBy(() -> service.approve(request.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("퇴사한 직원의 휴가는 승인할 수 없습니다. 반려해 주세요.");
                });
        // then: 결재 대기 그대로, 연차를 빼지 않고 캘린더에도 올리지 않는다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(calendarEventRepository, never()).save(any());
    }

    // L6: 강제 등록은 바로 승인 상태라 승인과 같은 일이 생긴다. 지난 날짜 정리용이어도 퇴사자에게는 넣지 않는다.
    @Test
    @DisplayName("인사관리자도 퇴사한 직원의 휴가는 강제 등록할 수 없다")
    void forceRegisteringForResignedEmployeeIsRejected() {
        // given: 파트원 퇴사
        partMember.resign(LocalDate.now(TestClock.CLOCK));

        // when & then: 인사관리자가 파트원의 지난 화요일 연차를 등록하면 입력 오류
        assertThatThrownBy(() -> service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("퇴사한 직원의 휴가는 등록할 수 없습니다.");
                });
        // then: 아무것도 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 승인을 막았으니 결재 대기를 치울 길은 반려다. 반려까지 막히면 결재함에 영영 남는다.
    @Test
    @DisplayName("퇴사한 직원의 결재 대기 휴가도 반려는 할 수 있다")
    void rejectingResignedEmployeesPendingLeaveStillWorks() {
        // given: 파트원이 연차를 신청해 둔 뒤 퇴사 처리됨
        LeaveRequest request = pendingRequest(partMember);
        partMember.resign(LocalDate.now(TestClock.CLOCK));

        // when: 파트장이 반려
        service.reject(request.getId(), partLead.getId(), "퇴사");

        // then: 반려 상태가 된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
    }
}
