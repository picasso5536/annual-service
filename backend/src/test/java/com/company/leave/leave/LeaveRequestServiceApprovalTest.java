package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.dto.LeaveRequestDtos.ApproverKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 승인·반려(단일 결재): 권한 있는 한 명이 승인하면 확정. 누가 승인할 수 있는지, 결재가 누구에게 가는지, 결재함에 무엇이 보이는지.
 * <ul>
 *   <li>팀장: 맡은 부서(하위 포함) 직원의 신청. 본인 신청은 상위 부서 팀장에게 가고, 최상위 부서(부모 없는 부서) 팀장만
 *       자가 승인(보안 점검 2026-10-28 L8: 자가 승인 테스트는 제품개발팀을 최상위 부서로 올려서 본다)</li>
 *   <li>인사관리자·시스템 관리자: 모든 신청(본인 포함)</li>
 * </ul>
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 *
 * <p>지키는 규칙과 근거(docs/policy/policy-overview.md):
 * <ul>
 *   <li>결재 권한·결재 요청 경로·결재함: 6장 "결재". 단일 결재 전환(f15931c), 하위 팀장 자가 승인 차단(1ab353e)</li>
 *   <li>승인 때 다시 하는 검사: 같은 날 두 번 승인(dddd8e3), 오류 분석 L2(취소 요청 중 반차 옆의 반차)·L3(동시 승인 문구)·
 *       L4(금지 기간과 겹친 결재 대기)(d9016c8). 5장 "기본". 승인 때 겹침 문구는 결재자용(최종 점검 2026-11-27 B-L1)</li>
 *   <li>자가 승인은 "자가 승인" 기록 한 줄만 남긴다: 그 기록이 저장됐을 때(record 가 true)만 같은 요청의 "휴가 승인"
 *       줄을 생략하도록 표시한다(AuditRequestLine)</li>
 * </ul>
 * 취소는 LeaveRequestServiceCancelTest, 강제 등록은 LeaveRequestServiceForceRegisterTest, 결재 메일은 LeaveRequestServiceApprovalMailTest.
 */
@DisplayName("휴가 승인·반려")
class LeaveRequestServiceApprovalTest extends LeaveDecisionFixture {

    // 같은 날 종일 연차가 두 건 결재 대기로 들어와 둘 다 승인되고 두 번 차감되던 버그(dddd8e3)를 막는다.
    @Test
    @DisplayName("같은 날 두 번 들어온 신청은 하나만 승인되고 두 번 차감되지 않는다")
    void approvesOnlyOneOfDuplicateSameDayRequestsAndDeductsOnce() {
        // given: 더블클릭·탭 두 개로 파트원의 같은 날(05-04) 종일 연차가 두 건 결재 대기가 됨
        LeaveRequest firstRequest = pendingRequest(partMember);
        LeaveRequest secondRequest = pendingRequest(partMember);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(firstRequest, secondRequest));

        // when: 파트장이 첫 번째 건을 승인
        service.approve(firstRequest.getId(), partLead.getId()); // 다른 건은 아직 결재 대기라 막지 않는다

        // when & then: 두 번째 건은 이미 승인된 휴가와 겹쳐 승인할 수 없다
        assertThatThrownBy(() -> service.approve(secondRequest.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        // then: 두 번째 건은 결재 대기 그대로, 차감은 1일 한 번뿐
        assertThat(secondRequest.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
    }

    // 오류 분석 L2: 승인 때는 취소 요청 중인 휴가를 승인된 휴가로 보고 오전+오후 규칙만 본다(새 신청만 취소 요청 중인 날을 모두 막는다).
    @Test
    @DisplayName("같은 날 오전 반차를 취소 요청하는 동안에도 먼저 낸 오후 반차는 승인된다")
    void approvesEarlierPmHalfDayWhileSameDayAmHalfDayIsCancelRequested() {
        // given: 05-04 승인된 오전 반차를 취소 요청하는 중, 같은 날 오후 반차는 먼저 내 둔 결재 대기
        LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
        LeaveType afternoonHalf = new LeaveType("HALF_PM", "오후 반차", new BigDecimal("0.5"), true, true, true, "#000", 3);
        LeaveRequest morningRequest = oneDayRequest(partMember, morningHalf);
        morningRequest.approve(partLead, TestClock.CLOCK.instant());
        morningRequest.requestCancel("일정 변경");
        LeaveRequest afternoonRequest = oneDayRequest(partMember, afternoonHalf);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(morningRequest, afternoonRequest));

        // when: 파트장이 오후 반차를 승인
        service.approve(afternoonRequest.getId(), partLead.getId());

        // then: 오후 반차는 승인되고 오전 반차는 취소 요청 상태 그대로
        assertThat(afternoonRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(morningRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
    }

    // L2 수정의 반대쪽 경계: 취소 요청 중인 것을 승인된 휴가로 봐도 같은 쪽(오전+오전) 반차면 겹치므로 여전히 막는다.
    @Test
    @DisplayName("취소 요청 중인 같은 쪽 반차가 있으면 승인할 때도 겹침으로 막는다")
    void blocksApprovalWhenSameSideHalfDayIsCancelRequested() {
        // given: 05-04 오전 반차가 승인 후 취소 요청 중, 같은 날 오전 반차 한 건이 또 결재 대기
        LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
        LeaveRequest earlier = oneDayRequest(partMember, morningHalf);
        earlier.approve(partLead, TestClock.CLOCK.instant());
        earlier.requestCancel("일정 변경");
        LeaveRequest later = oneDayRequest(partMember, morningHalf);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(earlier, later));

        // when & then: 나중 오전 반차 승인은 날짜 겹침으로 거부
        assertThatThrownBy(() -> service.approve(later.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        // then: 결재 대기 그대로
        assertThat(later.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 최종 점검 2026-11-27 B-L1: 겹침 검사는 신청과 승인이 같이 쓰는데, 승인 때 결재자에게 "신청해 주세요" 문구가 떴다.
    // 승인 때는 결재자가 할 일(반려)을 알려 주는 문장이어야 한다.
    @Test
    @DisplayName("같은 쪽 반차가 이미 승인된 날의 반차를 승인하면 결재자용 문구로 반려하라고 알린다")
    void approvalOverlapMessageTellsApproverToReject() {
        // given: 05-04 오전 반차가 이미 승인됐고, 같은 날 오전 반차 한 건이 또 결재 대기
        LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
        LeaveRequest approved = oneDayRequest(partMember, morningHalf);
        approved.approve(partLead, TestClock.CLOCK.instant());
        LeaveRequest duplicate = oneDayRequest(partMember, morningHalf);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(approved, duplicate));

        // when & then: 파트장 승인은 결재자용 문구로 거부(신청자용 "신청해 주세요" 문구가 아님)
        assertThatThrownBy(() -> service.approve(duplicate.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP);
                    assertThat(ex.getMessage())
                            .isEqualTo("같은 날 이미 승인된 오전 반차 휴가와 겹쳐 이 휴가를 승인할 수 없습니다. 반려해 주세요.");
                });
        // then: 결재 대기 그대로
        assertThat(duplicate.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 오류 분석 L3: 동시 승인의 늦은 쪽에 잔여 부족 같은 엉뚱한 문구 대신 "이미 처리된 신청"을 알려 준다.
    @Test
    @DisplayName("잠금을 기다리는 동안 다른 결재자가 먼저 처리했으면 이미 처리된 신청이라고 알린다")
    void reportsAlreadyProcessedWhenAnotherApproverWinsLock() {
        // given: 불러온 신청은 아직 결재 대기지만 DB 에서는 이미 승인됨(동시 승인의 늦은 쪽, 오류 분석 L3)
        LeaveRequest request = pendingRequest(partMember);
        when(requestRepository.findCurrentStatus(request.getId())).thenReturn(Optional.of(LeaveRequestStatus.APPROVED));

        // when & then: 인사관리자의 승인은 "이미 처리된 신청입니다. 목록을 새로고침해 주세요."로 거부
        assertThatThrownBy(() -> service.approve(request.getId(), hrAdmin.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING);
                    assertThat(ex.getMessage()).isEqualTo("이미 처리된 신청입니다. 목록을 새로고침해 주세요.");
                });
        // then: 잔액 차감도 캘린더 일정 생성도 없다
        assertThat(balance.getUsed()).as("차감하지 않는다").isEqualByComparingTo("0");
        verify(calendarEventRepository, never()).save(any());
    }

    // 오류 분석 L4: 자동 반려를 피해 남은 금지 기간 속 결재 대기가 승인되던 것을 막는다.
    @Test
    @DisplayName("금지 기간과 겹치는 결재 대기는 승인할 수 없다")
    void cannotApprovePendingRequestOverlappingBlackout() {
        // given: 05-04 결재 대기가 금지 기간과 겹친 채 남아 있음(금지 기간 저장과 같은 때 낸 신청 등, 오류 분석 L4)
        LeaveRequest request = pendingRequest(partMember);
        when(blackoutPeriodRepository.existsOverlap(TUE, TUE)).thenReturn(true);

        // when & then: 파트장 승인은 금지 기간 오류로 거부
        assertThatThrownBy(() -> service.approve(request.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT);
                    assertThat(ex.getMessage()).contains("금지 기간");
                });
        // then: 결재 대기 그대로, 차감 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
    }

    // L4 검사의 예외: 금지 기간 허용 종류(연차와 무관인 경조사 등)는 금지 기간 안이어도 승인할 수 있어야 한다.
    @Test
    @DisplayName("금지 기간에도 쓸 수 있는 종류는 금지 기간 안이어도 승인된다")
    void approvesBlackoutExemptTypeInsideBlackout() {
        // given: 금지 기간에도 쓸 수 있는 경조사 05-04 결재 대기, 그날이 금지 기간
        LeaveType condolence = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 4);
        LeaveRequest request = oneDayRequest(partMember, condolence);
        lenient().when(blackoutPeriodRepository.existsOverlap(TUE, TUE)).thenReturn(true);

        // when: 파트장이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 단일 결재(f15931c): 담당 팀장 한 명의 승인으로 확정되고 그때 차감과 캘린더 등록이 일어난다.
    // 결재자는 직위가 아니라 부서장(팀장 줄)으로 정해지므로 부파트장 같은 직위의 팀원도 같은 경로다.
    @Test
    @DisplayName("팀원 신청은 담당 팀장이 승인하면 바로 확정된다")
    void memberRequestIsFinalWhenOwnLeadApproves() {
        // given: 파트원의 05-04 연차 1일 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 플랫폼파트 부서장(파트장)이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 승인 확정, 처리자는 파트장, 1일 차감, 캘린더 일정 생성
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(partLead);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        verify(calendarEventRepository).save(any());
    }

    // 팀장의 결재 권한은 맡은 부서(하위 포함)에만 있다. 다른 팀 팀장은 승인도 반려도 못 한다.
    @Test
    @DisplayName("다른 팀 팀장은 승인할 수 없다")
    void otherTeamLeadCannotApprove() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when & then: 영업팀장은 승인·반려 모두 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(request.getId(), salesLead.getId()));
        assertNoApprovalPermission(() -> service.reject(request.getId(), salesLead.getId(), "사유"));
        // then: 결재 대기 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 인사관리자는 모든 신청을 결재하고, 2단계 결재가 아니라 그 한 번으로 확정된다.
    @Test
    @DisplayName("인사관리자가 승인해도 바로 확정된다")
    void requestIsFinalWhenHrAdminApproves() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 바로 승인 확정, 처리자는 인사관리자
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(hrAdmin);
    }

    // 팀장은 하위 부서 직원의 신청도 결재한다(개발팀장 → 플랫폼파트원).
    @Test
    @DisplayName("상위 부서 팀장도 하위 부서 팀원의 신청을 승인한다")
    void parentLeadApprovesChildDepartmentMemberRequest() {
        // given: 제품개발팀의 하위 부서인 플랫폼파트 직원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 상위 부서 팀장(개발팀장)이 승인
        service.approve(request.getId(), devLead.getId());

        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 하위 팀장은 본인 신청을 자가 승인할 수 없다(1ab353e). 상위 부서 팀장이나 인사관리자가 결재한다.
    @Test
    @DisplayName("팀장 신청은 본인이 승인할 수 없고 상위 부서 팀장이나 인사관리자가 승인한다")
    void leadCannotApproveOwnRequestButParentLeadOrHrCan() {
        // given: 파트장 본인의 결재 대기 두 건
        LeaveRequest upperLeadTarget = pendingRequest(partLead);
        LeaveRequest hrTarget = pendingRequest(partLead);

        // when & then: 파트장이 본인 신청을 승인하려 하면 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(upperLeadTarget.getId(), partLead.getId()));
        // when: 개발팀장과 인사관리자가 한 건씩 승인
        service.approve(upperLeadTarget.getId(), devLead.getId());
        service.approve(hrTarget.getId(), hrAdmin.getId());

        // then: 두 건 모두 승인
        assertThat(upperLeadTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(hrTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 결재 요청은 위로 올라가며 처음 만나는 부서장에게만 간다: 하위 팀장의 신청 → 개발팀장(인사관리자·본인 아님).
    @Test
    @DisplayName("팀장이 신청하면 상위 부서 팀장에게 결재 요청이 간다")
    void leadRequestGoesToParentDepartmentLead() {
        // when: 파트장이 05-04 연차를 신청
        service.create(partLead.getId(), createForm());

        // then: 결재 요청 알림은 개발팀장(2)에게만, 인사관리자(11)와 본인(7)에게는 가지 않는다
        verify(notificationService).notify(eq(2L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
        verify(notificationService, never()).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
        verify(notificationService, never()).notify(eq(7L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
    }

    // 결재 경로는 바로 위 부서장이 비어 있으면 건너뛰고 그 위 부서장으로 올라가야 한다.
    @Test
    @DisplayName("바로 위 부서에 부서장이 없으면 그 위 부서장이 결재한다")
    void nextAncestorLeadApprovesWhenParentHasNoLead() {
        // given: 플랫폼파트 부서장을 비움
        platformPart.assignLead(null);

        // when & then: 파트원의 결재자는 개발팀장으로 안내된다
        assertThat(service.approvalRoute(partMember.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, devLead.getName()));
        // when: 파트원이 신청
        service.create(partMember.getId(), createForm());
        // then: 결재 요청 알림이 개발팀장에게 간다
        verify(notificationService).notify(eq(2L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
    }

    // 한 사람이 두 부서장을 겸할 때 결재가 자기 자신에게 돌아오지 않고 그 위 부서장으로 가야 한다.
    @Test
    @DisplayName("상위 부서장을 겸하는 팀장의 신청은 그 위 부서장에게 간다")
    void requestOfLeadAlsoLeadingParentGoesToNextAncestorLead() {
        // given: 본사 부서장은 대표, 파트장이 플랫폼파트·제품개발팀 부서장을 겸임
        Employee ceo = employee(30L, headOffice, Role.EMPLOYEE, Role.TEAM_LEAD);
        headOffice.assignLead(ceo);
        productTeam.assignLead(partLead); // 파트장이 플랫폼파트·제품개발팀 부서장 겸임

        // when & then: 파트장 신청의 결재자는 본사 대표
        assertThat(service.approvalRoute(partLead.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, ceo.getName()));
    }

    // 최상위 부서(부모 없는 부서) 팀장만 자가 승인할 수 있고(L8), 그 사실을 감사 로그(self_approve)에 따로 남긴다.
    @Test
    @DisplayName("최상위 부서 팀장은 본인 신청을 자가 승인하고 감사 로그에 남는다")
    void topLeadSelfApprovesOwnRequestAndIsAudited() {
        // given: 제품개발팀을 최상위 부서로 두고, 그 팀장(개발팀장) 본인의 결재 대기, 본인이 보낸 승인 요청 안
        makeTopDepartment(productTeam);
        LeaveRequest request = pendingRequest(devLead);
        when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
        MockHttpServletRequest http =
                new MockHttpServletRequest("POST", "/api/leave-requests/1/approve");
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(http));

        try {
            // when: 본인이 승인
            service.approve(request.getId(), devLead.getId());

            // then: 승인되고 처리자는 본인, 감사 로그에 "자가 승인"
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getApprover()).isSameAs(devLead);
            verify(auditService).record(eq("self_approve"), eq("leave-requests"), eq(String.valueOf(request.getId())),
                    contains("자가 승인"), eq(true));
            // then: 같은 요청의 "휴가 승인" 줄은 남기지 않도록 표시한다(사용자 요청 2026-11-27: 두 줄을 한 줄로)
            assertThat(AuditRequestLine.isReplaced(http)).isTrue();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    // 최상위 팀장은 자가 승인 대상이라 결재함에 본인 신청도 보여야 한다(하위 팀장은 반대, 아래 테스트).
    @Test
    @DisplayName("최상위 부서 팀장의 결재함에는 본인 신청도 보인다")
    void topLeadInboxShowsOwnRequest() {
        // given: 제품개발팀이 최상위 부서, 개발팀장 본인과 개발팀원의 결재 대기, 결재함 범위는 제품개발팀·플랫폼파트 직원
        makeTopDepartment(productTeam);
        LeaveRequest selfRequest = pendingRequest(devLead);
        LeaveRequest memberRequest = pendingRequest(devMember);
        when(employeeService.employeeIdsInDepartments(Set.of(2L, 3L))).thenReturn(Set.of(2L, 6L, 7L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(selfRequest, memberRequest));

        // when: 개발팀장의 결재함 조회
        List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(devLead.getId());

        // then: 두 건 모두 보이고(늦게 들어온 팀원 건이 위), 본인 건에는 본인 신청 표시, 결재 경로는 SELF
        assertThat(inbox).extracting(LeaveRequestDtos.Response::id).containsExactly(memberRequest.getId(), selfRequest.getId());
        assertThat(inbox).extracting(LeaveRequestDtos.Response::ownRequest).containsExactly(false, true);
        assertThat(service.approvalRoute(devLead.getId()).approverKind()).isEqualTo(ApproverKind.SELF);
    }

    // 결재함 정렬(b65c13a): 결재가 들어온 때 최신순. 취소 요청은 처음 신청한 때가 아니라 취소를 요청한 때로 본다.
    @Test
    @DisplayName("결재함은 결재가 들어온 때 최신순이고 취소 요청은 취소를 요청한 때로 본다")
    void inboxIsNewestFirstAndCancelRequestsUseCancelRequestTime() {
        // given: 먼저 신청(아침), 나중 신청(아침+1시간), 열흘 전에 신청했다가 아침+30분에 취소를 요청한 건
        Instant morningTime = Instant.parse("2026-10-13T00:00:00Z");
        LeaveRequest earlierApplication = pendingRequest(partMember);
        ReflectionTestUtils.setField(earlierApplication, "createdAt", morningTime);
        LeaveRequest laterApplication = pendingRequest(devMember);
        ReflectionTestUtils.setField(laterApplication, "createdAt", morningTime.plusSeconds(3600));
        LeaveRequest cancelRequested = pendingRequest(devLead);
        cancelRequested.approve(hrAdmin, morningTime);
        cancelRequested.requestCancel("변경");
        ReflectionTestUtils.setField(cancelRequested, "createdAt", morningTime.minusSeconds(86400 * 10));
        ReflectionTestUtils.setField(cancelRequested, "updatedAt", morningTime.plusSeconds(1800));
        when(employeeService.allEmployeeIds()).thenReturn(List.of(2L, 6L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(earlierApplication, cancelRequested, laterApplication));

        // when: 인사관리자의 결재함 조회
        List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(hrAdmin.getId());

        // then: 나중 신청 → 취소 요청 → 먼저 신청 순, 취소 요청 건이 들어온 때는 취소 요청 시각
        assertThat(inbox).extracting(LeaveRequestDtos.Response::id)
                .containsExactly(laterApplication.getId(), cancelRequested.getId(), earlierApplication.getId());
        assertThat(inbox.get(1).requestedAt()).isEqualTo(morningTime.plusSeconds(1800));
    }

    // 하위 팀장은 본인 신청을 결재할 수 없으므로 결재함에도 본인 신청이 보이면 안 된다.
    @Test
    @DisplayName("하위 팀장의 결재함에는 본인 신청이 보이지 않는다")
    void subLeadInboxHidesOwnRequest() {
        // given: 파트장 본인과 파트원의 결재 대기
        LeaveRequest selfRequest = pendingRequest(partLead);
        LeaveRequest memberRequest = pendingRequest(partMember);
        when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(7L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(selfRequest, memberRequest));

        // when & then: 파트장 결재함에는 파트원 건만 보인다
        assertThat(service.pendingForApprover(partLead.getId())).extracting(LeaveRequestDtos.Response::id)
                .containsExactly(memberRequest.getId());
    }

    // 인사관리자는 본인 신청도 결재할 수 있고, 자가 승인으로 감사 로그에 남는다.
    @Test
    @DisplayName("인사관리자는 본인 신청을 승인할 수 있다")
    void hrAdminCanApproveOwnRequest() {
        // given: 인사관리자 본인의 결재 대기
        LeaveRequest request = pendingRequest(hrAdmin);

        // when: 본인이 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 승인되고 감사 로그 self_approve
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService).record(eq("self_approve"), anyString(), anyString(), anyString(), eq(true));
    }

    // 인사관리자 결재함은 전 직원 대상이며 결재 대기와 취소 요청을 함께 보여 준다.
    @Test
    @DisplayName("인사관리자 결재함에는 전 직원의 대기와 취소 요청이 보인다")
    void hrInboxShowsEveryonesPendingAndCancelRequests() {
        // given: 파트원의 결재 대기와 개발팀장의 취소 요청
        LeaveRequest pending = pendingRequest(partMember);
        LeaveRequest cancelRequested = pendingRequest(devLead);
        cancelRequested.approve(hrAdmin, TestClock.CLOCK.instant());
        cancelRequested.requestCancel("변경");
        // 결재함 조회는 전 직원(2·13번)을 대상으로 결재 대기·취소 요청 상태로 찾을 때만 두 건을 돌려준다
        when(employeeService.allEmployeeIds()).thenReturn(List.of(2L, 13L));
        when(requestRepository.findForApproval(eq(List.of(2L, 13L)),
                eq(EnumSet.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.CANCEL_REQUESTED))))
                .thenReturn(List.of(pending, cancelRequested));

        // when & then: 인사관리자 결재함에 두 건 모두 보인다
        assertThat(service.pendingForApprover(hrAdmin.getId())).extracting(LeaveRequestDtos.Response::id)
                .containsExactlyInAnyOrder(pending.getId(), cancelRequested.getId());
    }

    // 위로 끝까지 부서장이 없으면 결재는 인사관리자에게 가고, 관계없는 팀장은 결재할 수 없다.
    @Test
    @DisplayName("팀장이 없는 부서 직원의 신청은 인사관리자에게 가고 인사관리자만 승인한다")
    void leaderlessDepartmentRequestGoesToHrAndOnlyHrApproves() {
        // when & then: 총무팀원(총무팀·본사 모두 부서장 없음)의 결재 경로는 인사관리자
        assertThat(service.approvalRoute(generalAffairsMember.getId()).approverKind()).isEqualTo(ApproverKind.HR);
        // when: 총무팀원이 신청
        service.create(generalAffairsMember.getId(), createForm());
        // then: 결재 요청 알림이 인사관리자에게 간다
        verify(notificationService).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());

        // given: 총무팀원의 결재 대기
        LeaveRequest request = pendingRequest(generalAffairsMember);
        // when & then: 개발팀장은 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(request.getId(), devLead.getId()));
        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());
        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // SYSTEM_ADMIN(관리 전용 계정)은 결재에서 인사관리자와 같다: 모든 결재가 보이고 승인·반려할 수 있다.
    @Test
    @DisplayName("시스템 관리자는 인사관리자와 같이 모든 신청을 결재한다")
    void systemAdminApprovesAllRequestsLikeHr() {
        // given: 파트원과 파트장의 결재 대기
        LeaveRequest memberItem = pendingRequest(partMember);
        LeaveRequest leadItem = pendingRequest(partLead);
        when(employeeService.allEmployeeIds()).thenReturn(List.of(7L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(memberItem, leadItem));

        // when & then: 시스템 관리자 결재함에 두 건 모두 보인다
        assertThat(service.pendingForApprover(systemAdmin.getId())).hasSize(2);
        // when: 팀원 건은 승인, 팀장 건은 반려
        service.approve(memberItem.getId(), systemAdmin.getId());
        service.reject(leadItem.getId(), systemAdmin.getId(), "사유");

        // then: 각각 승인·반려
        assertThat(memberItem.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(leadItem.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
    }

    // 이미 승인된 신청을 다른 결재자가 또 승인해 두 번 처리(차감)되지 않게 막는다.
    @Test
    @DisplayName("이미 처리된 신청은 다시 승인할 수 없다")
    void cannotApproveAlreadyProcessedRequest() {
        // given: 파트장이 이미 승인한 신청
        LeaveRequest request = pendingRequest(partMember);
        service.approve(request.getId(), partLead.getId());

        // when & then: 인사관리자가 다시 승인하면 "이미 처리된 신청"
        assertThatThrownBy(() -> service.approve(request.getId(), hrAdmin.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING);
                    assertThat(ex.getMessage()).contains("이미 처리된 신청");
                });
    }

    // 결재함을 늦게 연 다른 결재자가 이미 승인된 신청을 반려해 확정된 휴가를 뒤집거나 차감을 되돌리지 않게 막는다.
    // 승인된 휴가를 없애는 길은 취소(취소 요청·강제 취소)뿐이다.
    @Test
    @DisplayName("이미 승인된 신청은 반려할 수 없고 차감도 그대로다")
    void cannotRejectAlreadyApprovedRequest() {
        // given: 파트장이 이미 승인해 1일 차감된 신청
        LeaveRequest request = pendingRequest(partMember);
        service.approve(request.getId(), partLead.getId());

        // when & then: 인사관리자가 반려하면 "이미 처리된 신청"
        assertThatThrownBy(() -> service.reject(request.getId(), hrAdmin.getId(), "인원 부족"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING);
                    assertThat(ex.getMessage()).contains("이미 처리된 신청");
                });
        // then: 승인 그대로, 결재자도 파트장 그대로, 차감 1일 유지
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(partLead);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
    }

    // 결재할 사람이 아무도 없어도 신청은 잃지 않게 저장하고, 신청자에게 경고와 알림으로 알려 준다.
    @Test
    @DisplayName("결재할 사람이 아무도 없으면 신청은 저장되고 경고한다")
    void savesRequestWithWarningWhenNoApproverExists() {
        // given: 재직 중인 인사관리자·시스템 관리자가 없음(총무팀·본사도 부서장 없음)
        when(employeeService.activeAdminIds()).thenReturn(List.of());

        // when: 총무팀원이 신청
        LeaveRequestDtos.Response response = service.create(generalAffairsMember.getId(), createForm());

        // then: 결재 대기로 저장, 경고 문구, 신청자에게 LEAVE_NO_HR_APPROVER 알림
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(response.requestWarning()).contains("결재할 팀장이나 인사관리자가 없습니다");
        verify(notificationService).notify(eq(14L), eq("LEAVE_NO_HR_APPROVER"), anyString(), anyString(), anyString());
    }

    // 관리 전용 계정이 부서장으로 지정돼 있어도 결재 경로에서는 건너뛴다(사람이 결재하는 계정이 아니므로).
    @Test
    @DisplayName("관리 전용 계정이 부서장이어도 결재 팀장으로 보지 않는다")
    void adminAccountIsNotApproverEvenAsDepartmentLead() {
        // given: 플랫폼파트 부서장을 admin 으로 지정
        platformPart.assignLead(systemAdmin);

        // when & then: 파트원의 결재자는 그 위 개발팀장
        assertThat(service.approvalRoute(partMember.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, devLead.getName()));
    }
}
