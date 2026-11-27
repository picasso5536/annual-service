package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditRequestLine;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 휴가 취소: 결재 대기 철회, 승인 휴가의 취소 요청과 그 승인·반려, 인사관리자의 강제 취소(사유 필수, 잔액·소멸분 되돌림).
 * 시작한 휴가는 본인이 취소할 수 없고, 자가 승인할 수 있는 사람(인사관리자 등)의 본인 취소는 바로 확정된다.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * <p>근거: docs/policy/policy-overview.md 7장 "취소". 자가 승인할 수 있는 사람의 본인 취소는 바로 확정(5c1059e, 2026-10-21).
 * 강제 취소·취소 확정은 바로 앞 연차 기간 시작일 이후 휴가만(2026-11-17 점검 M2).
 * 강제 취소는 "강제 취소" 기록 한 줄만 남긴다: 그 기록이 저장됐을 때(record 가 true)만 같은 요청의 "휴가 취소" 줄을
 * 생략하도록 표시하고(AuditRequestLine, 자가 승인과 같은 방식), 본인 취소는 표시하지 않는다.
 */
@DisplayName("휴가 취소·강제 취소")
class LeaveRequestServiceCancelTest extends LeaveDecisionFixture {

    // 담당 팀장은 팀원의 취소 요청도 결재한다(승인하면 취소, 반려하면 승인 상태로 복귀). 다른 팀 팀장은 못 한다.
    @Test
    @DisplayName("팀장은 팀원의 취소 요청을 승인하거나 반려한다")
    void leadApprovesOrRejectsMemberCancelRequest() {
        // given: 파트원의 30일·40일 뒤 승인 휴가 두 건이 각각 취소 요청 중
        LeaveRequest approveTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        approveTarget.requestCancel("일정 변경");
        LeaveRequest rejectTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(40));
        rejectTarget.requestCancel("일정 변경");

        // when: 파트장이 하나는 취소 승인, 하나는 취소 반려
        service.approveCancellation(approveTarget.getId(), partLead.getId());
        service.rejectCancellation(rejectTarget.getId(), partLead.getId(), "인력 부족");

        // then: 승인 건은 취소, 반려 건은 원래대로 승인 상태
        assertThat(approveTarget.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(rejectTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        // when & then: 영업팀장은 파트원의 취소 요청을 승인할 권한이 없다
        assertNoApprovalPermission(() -> service.approveCancellation(pendingCancelRequest(partMember).getId(), salesLead.getId()));
    }

    // 취소 요청이 없는 승인 휴가에 "취소 승인"이 오면(오래된 화면, 이미 반려된 취소 요청 등) 휴가를 취소하고 연차를 돌려주면 안 된다.
    @Test
    @DisplayName("취소 요청이 없는 승인 휴가는 취소 승인할 수 없고 연차도 돌려주지 않는다")
    void cannotApproveCancellationOfLeaveWithoutCancelRequest() {
        // given: 파트장이 승인해 1일 차감된 휴가(취소 요청 없음)
        LeaveRequest request = pendingRequest(partMember);
        service.approve(request.getId(), partLead.getId());

        // when & then: 파트장이 취소 승인하면 "취소 요청 상태가 아닙니다."
        assertThatThrownBy(() -> service.approveCancellation(request.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("취소 요청 상태가 아닙니다.");
                });
        // then: 승인 그대로, 차감 1일 유지
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
    }

    // 시작 전 승인 휴가를 본인이 취소하면 결재 팀장에게 취소 요청이 가고, 다른 사람이 확정하면 그 팀장에게 결과 안내가 간다.
    @Test
    @DisplayName("승인된 휴가의 취소 요청은 결재 팀장에게 가고 확정되면 팀장에게 안내가 간다")
    void cancelRequestGoesToApproverLeadWhoIsNotifiedOnConfirm() {
        // given: 파트원의 30일 뒤 승인 휴가(플랫폼파트 취소 자동 승인은 꺼짐)
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when: 파트원이 취소
        service.cancel(request.getId(), partMember.getId(), "일정 변경");
        // then: 파트장에게 취소 요청 알림
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(), anyString());

        // when: 인사관리자가 취소 요청을 승인
        service.approveCancellation(request.getId(), hrAdmin.getId());
        // then: 취소되고 파트장에게 취소 안내
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 담당 팀장이 직접 처리했으면 그 팀장에게 "팀원 휴가 취소" 안내를 또 보내지 않는다.
    @Test
    @DisplayName("담당 팀장이 직접 취소 요청을 승인하면 자기에게 팀원 취소 안내를 보내지 않는다")
    void leadApprovingCancelDoesNotNotifyThemselves() {
        // given: 파트원의 승인 휴가가 취소 요청 중
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        request.requestCancel("일정 변경");

        // when: 파트장이 취소 요청을 승인
        service.approveCancellation(request.getId(), partLead.getId());

        // then: 취소, 파트원에게 취소 승인 알림, 파트장 본인에게 취소 안내는 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(13L), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(), anyString());
        verify(notificationService, never())
                .notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 결재 대기 중 본인 철회는 바로 취소되고, 결재하려던 팀장에게 철회 알림이 간다.
    @Test
    @DisplayName("결재 대기 중 본인이 취소하면 결재 팀장에게 알린다")
    void notifiesApproverLeadWhenOwnerCancelsPendingRequest() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 파트원이 사유 없이 철회
        service.cancel(request.getId(), partMember.getId(), null);

        // then: 취소되고 파트장에게 철회(LEAVE_WITHDRAWN) 알림
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(7L), eq("LEAVE_WITHDRAWN"), anyString(), anyString(), anyString());
    }

    // 강제 취소(7장): 인사관리자는 이미 시작한 휴가도 사유와 함께 취소하며, 차감분과 병가 소멸분까지 되돌린다.
    @Test
    @DisplayName("인사관리자는 이미 시작한 승인 휴가도 사유와 함께 강제 취소하고 잔액과 소멸분을 되돌린다")
    void hrForceCancelsStartedLeaveWithReasonAndRestoresBalanceAndForfeit() {
        // given: 파트원의 사흘 전 승인 휴가, 1일 사용 + 0.5일 소멸 기록
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(3));
        balance.addUsed(BigDecimal.ONE);
        balance.forfeit(new BigDecimal("0.5"));
        request.recordForfeit(new BigDecimal("0.5"));

        // when: 인사관리자가 "근태 정정" 사유로 취소
        service.cancel(request.getId(), hrAdmin.getId(), "근태 정정");

        // then: 취소, 사유 저장, 사용·소멸 모두 0으로 환원, 캘린더 삭제, 신청자·팀장 알림, 감사 로그 force_cancel
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.getCancelReason()).isEqualTo("근태 정정");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        assertThat(balance.getExpired()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(request.getId());
        verify(notificationService).notify(eq(13L), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
        verify(auditService).record(eq("force_cancel"), eq("leave-requests"), anyString(), contains("근태 정정"), eq(true));
    }

    // 점검 M2: 바로 앞 기간보다 오래된 휴가를 취소해 잔액을 되돌려도 지금 잔여에는 반영되지 않는다. 그래서 강제 취소와 취소 확정 모두 막는다.
    // 입사일 없는 직원은 달력 연도 기간이라 바로 앞 기간 첫날은 작년 1월 1일: 그날은 되고 하루 전은 막는다.
    @Test
    @DisplayName("바로 앞 연차 기간보다 오래된 휴가는 강제 취소도 취소 확정도 할 수 없다")
    void rejectsCancellingLeaveBeforePreviousPeriod() {
        // given: 작년 1월 1일(바로 앞 기간 첫날)과 그 전날의 승인 휴가, 그 전날 휴가 하나는 취소 요청 중
        LocalDate previousPeriodStart = LocalDate.of(LocalDate.now(TestClock.CLOCK).getYear() - 1, 1, 1);
        LeaveRequest firstAllowed = approvedLeave(partMember, previousPeriodStart);
        LeaveRequest tooOld = approvedLeave(partMember, previousPeriodStart.minusDays(1));
        LeaveRequest tooOldCancelRequested = approvedLeave(partMember, previousPeriodStart.minusDays(1));
        tooOldCancelRequested.requestCancel("변경");

        // when & then: 그 전날 휴가는 강제 취소·취소 확정 모두 바로 앞 기간 시작일 안내로 거부, 상태 그대로
        assertThatThrownBy(() -> service.cancel(tooOld.getId(), hrAdmin.getId(), "근태 정정"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                        .isEqualTo(LeaveRequestService.beforePreviousPeriodMessage(previousPeriodStart)));
        assertThatThrownBy(() -> service.approveCancellation(tooOldCancelRequested.getId(), hrAdmin.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
        assertThat(tooOld.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(tooOldCancelRequested.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);

        // when: 바로 앞 기간 첫날 휴가 강제 취소
        service.cancel(firstAllowed.getId(), hrAdmin.getId(), "근태 정정");

        // then: 취소된다
        assertThat(firstAllowed.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
    }

    // 강제 취소는 사유가 꼭 있어야 한다(null·공백 모두 거부).
    @Test
    @DisplayName("강제 취소는 사유가 없으면 거부한다")
    void rejectsForceCancelWithoutReason() {
        // given: 파트원의 열흘 전 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(10));

        // when & then: 사유 없이(null, 공백) 강제 취소하면 입력 오류
        for (String reason : new String[] {null, " "}) {
            assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), reason))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        }
        // then: 승인 상태 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 인사관리자 본인 휴가를 내 휴가에서 취소하면 "본인" 규칙을 따른다(bc366c1): 이미 시작했으면 취소할 수 없다.
    // 강제 취소 창(force)에서 보낸 것만 강제 취소다(아래 테스트, 2026-10-27).
    @Test
    @DisplayName("인사관리자도 본인의 시작된 휴가는 사원처럼 취소할 수 없다")
    void hrCannotCancelOwnStartedLeaveLikeEmployee() {
        // given: 인사관리자 본인의 어제 시작한 승인 휴가
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).minusDays(1));

        // when & then: 본인 취소는 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), "출근함"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
        // then: 승인 그대로, 강제 취소 감사 로그 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
    }

    // 2026-10-21(5c1059e): 자가 승인할 수 있는 사람의 본인 취소는 취소 요청 없이 바로 확정(취소 자동 승인). 강제 취소로 처리되면 안 된다.
    @Test
    @DisplayName("인사관리자 본인의 승인 휴가 취소는 강제 취소가 아니라 본인 결재로 바로 확정된다")
    void hrOwnApprovedLeaveCancelIsSelfApprovedNotForceCancel() {
        // given: 인사관리자 본인의 30일 뒤 승인 휴가
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when: 본인이 취소
        service.cancel(request.getId(), hrAdmin.getId(), "일정 변경");

        // then: 바로 취소(자동 표시), 강제 취소 알림·감사 로그 없이 취소 자동 승인 감사 로그만
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.isAutoApproved()).isTrue();
        verify(notificationService, never())
                .notify(anyLong(), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(), anyString());
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
        verify(auditService).record(eq("auto_approve_cancel"), eq("leave-requests"), anyString(), anyString(),
                eq(true));
    }

    // 2026-10-27 사용자 요청: 인사관리자가 휴가 목록에서 자기 연차를 강제 취소하지 못했다. 강제 취소 창(force)이면
    // 다른 직원 휴가와 같이 시작 전후 상관없이 사유와 함께 강제 취소한다.
    @Test
    @DisplayName("인사관리자는 강제 취소 창에서 본인의 이미 시작한 휴가도 강제 취소한다")
    void hrForceCancelsOwnStartedLeaveFromForceCancelDialog() {
        // given: 인사관리자 본인의 어제 시작한 승인 휴가, 1일 사용
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).minusDays(1));
        balance.addUsed(BigDecimal.ONE);

        // when: 강제 취소 창에서 "근태 정정" 사유로 취소
        service.cancel(request.getId(), hrAdmin.getId(), "근태 정정", true);

        // then: 취소, 사유 저장, 사용 환원, 캘린더 삭제, 감사 로그 force_cancel
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.getCancelReason()).isEqualTo("근태 정정");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(request.getId());
        verify(auditService).record(eq("force_cancel"), eq("leave-requests"), anyString(), contains("근태 정정"), eq(true));
    }

    // 강제 취소 표시는 관리자에게만 뜻이 있다. 사원이 보내도 본인 규칙(시작한 휴가는 취소 불가) 그대로다.
    @Test
    @DisplayName("사원이 강제 취소 표시를 보내도 본인 규칙대로 시작한 휴가는 취소할 수 없다")
    void employeeForceFlagStillCannotCancelStartedLeave() {
        // given: 파트원 본인의 어제 시작한 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(1));

        // when & then: force 를 붙여 보내도 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), partMember.getId(), "출근함", true))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
        // then: 승인 그대로, 강제 취소 감사 로그 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
    }

    // 이미 취소 요청 중인 본인 휴가를 다시 취소하면 상태 충돌로 알려 준다(중복 요청 방지).
    @Test
    @DisplayName("인사관리자 본인의 취소 요청을 다시 취소하면 이미 요청 상태라고 알린다")
    void hrCancellingOwnCancelRequestAgainReportsAlreadyRequested() {
        // given: 인사관리자 본인의 50일 뒤 휴가가 취소 요청 중(본인 결재 자동 처리 전에 남아 있던 건)
        LeaveRequest request = pendingCancelRequest(hrAdmin);

        // when & then: 다시 취소하면 CONFLICT
        assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
        // then: 취소 요청 상태 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
    }

    // 7장: 직원은 시작한 휴가(시작일이 오늘인 것 포함)를 취소할 수 없다.
    @Test
    @DisplayName("일반 직원은 시작된 휴가를 취소할 수 없다")
    void employeeCannotCancelStartedLeave() {
        // given: 파트원의 오늘 시작하는 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK));

        // when & then: 본인 취소는 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), partMember.getId(), "변경"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
    }

    // 강제 취소는 인사관리자 권한이다. 팀장은 팀원의 승인 휴가를 직접 취소할 수 없다(취소 요청 결재만 한다).
    @Test
    @DisplayName("팀장은 다른 직원의 승인 휴가를 직접 취소할 수 없다")
    void leadCannotCancelOthersApprovedLeave() {
        // given: 파트원의 30일 뒤 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when & then: 파트장이 취소하면 권한 없음
        assertThatThrownBy(() -> service.cancel(request.getId(), partLead.getId(), "변경"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        // then: 승인 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 사용자 테스트(S07-10): 강제 취소가 이벤트 로그에 "휴가 취소" 줄과 "강제 취소" 줄 두 줄로 남았다.
    // 강제 취소 줄을 남긴 요청에는 표시를 붙여, 요청 줄이 따로 남지 않게 한다.
    @Test
    @DisplayName("강제 취소는 강제 취소 줄을 남기고 같은 요청의 일반 요청 줄은 빼도록 표시한다")
    void forceCancelMarksRequestLineAsReplaced() {
        // given: 인사관리자가 보낸 요청 안, 파트원의 30일 뒤 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
        MockHttpServletRequest http = new MockHttpServletRequest("POST", "/api/leave-requests/1/cancel");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));

        try {
            // when: 인사관리자가 "근태 정정" 사유로 강제 취소
            service.cancel(request.getId(), hrAdmin.getId(), "근태 정정");

            // then: force_cancel 줄이 남고 요청에 "요청 줄 대신함" 표시가 붙는다
            verify(auditService).record(eq("force_cancel"), eq("leave-requests"), anyString(), contains("근태 정정"),
                    eq(true));
            assertThat(AuditRequestLine.isReplaced(http)).isTrue();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    // 이번 변경은 강제 취소만이다. 본인 취소(자동 확정 포함)는 지금처럼 요청 줄이 남아야 한다.
    // 기록 저장을 "성공"으로 꾸며야 의미가 있다: 저장이 실패하면 표시가 원래 붙지 않아, 본인 취소 경로가 실수로 표시를
    // 요청해도 이 테스트가 통과해 버린다(최종 점검 2026-11-27 B-L3).
    @Test
    @DisplayName("본인 취소는 요청 줄을 빼도록 표시하지 않는다")
    void ownerCancelDoesNotMarkRequestLine() {
        // given: 인사관리자 본인의 30일 뒤 승인 휴가(본인 결재라 바로 확정), 기록 저장은 성공, 본인이 보낸 요청 안
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).plusDays(30));
        // 지금 본인 취소는 기록을 따로 남기지 않아 이 준비가 쓰이지 않을 수 있다(그래도 실패로 보지 않게 lenient)
        lenient().when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean()))
                .thenReturn(true);
        MockHttpServletRequest http = new MockHttpServletRequest("POST", "/api/leave-requests/1/cancel");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));

        try {
            // when: 본인이 취소
            service.cancel(request.getId(), hrAdmin.getId(), "일정 변경");

            // then: 취소는 확정되지만 표시는 없다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(AuditRequestLine.isReplaced(http)).isFalse();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
