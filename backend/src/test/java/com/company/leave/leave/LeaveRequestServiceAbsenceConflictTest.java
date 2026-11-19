package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveRequestService.AbsenceConflicts;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.mail.LeaveMail;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직이 확정되거나 연장될 때 겹치는 휴가 처리(LeaveRequestService.planAbsenceConflicts·resolveAbsenceConflicts).
 * <ul>
 *   <li>휴직 기간과 하루라도 겹치는 그 직원의 휴가는 신청 건 전체를 처리한다: 결재 대기는 날짜와 상관없이 반려,
 *       오늘이나 그 뒤에 시작하는 승인·취소 요청 중은 강제 취소하고 연차를 기간별로 돌려준다(금지 기간 처리와 같은 방식,
 *       기산일을 걸친 휴가는 두 기간 모두)</li>
 *   <li>오늘 전에 시작한 승인·취소 요청 중 휴가는 이미 쉰 날이라 그대로 두고 "그대로 두는 휴가(이미 지난 휴가)"로 보여 준다.
 *       오늘 전에 시작해 아직 이어지는 휴가도 그대로 둔다(신청 건을 나눌 수 없다). 2026-11-19 사용자 결정</li>
 *   <li>자동 반려·취소 사유에는 휴직 종류 이름이 들어간다("육아휴직 기간(…)과 겹쳐 자동 취소되었습니다."). 앱 알림
 *       ("육아휴직 기간(…) 확정으로 자동 취소")과 메일 첫 문장("육아휴직 기간(…)이 확정되어 …")도 같다. 이름이 비면
 *       "휴직"(2026-11-19 사용자 결정)</li>
 *   <li>맞닿은 휴가(휴직 다음 날)와 다른 직원의 휴가는 건드리지 않는다</li>
 *   <li>미리보기는 같은 계산이고 아무것도 바꾸거나 알리지 않는다</li>
 * </ul>
 * 근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 7, docs/policy/policy-overview.md 5장(금지 기간 처리).
 * <p>고정 오늘은 2026-10-21(수, {@link TestClock}). 조직은 {@link LeaveDecisionFixture}.
 */
@DisplayName("휴직 확정 시 겹치는 휴가 처리")
class LeaveRequestServiceAbsenceConflictTest extends LeaveDecisionFixture {

    /** 휴직 2026-11-02(월) ~ 2026-11-30(월) */
    private static final LocalDate ABSENCE_START = LocalDate.of(2026, 11, 2);
    private static final LocalDate ABSENCE_END = LocalDate.of(2026, 11, 30);
    private static final String CHILDCARE = "육아휴직";
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);

    // 겹침 조회를 저장소 쿼리와 같은 규칙으로 흉내 낸다: 그 직원, 결재 대기·승인·취소 요청 중, 하루라도 겹침(맞닿음 제외)
    @BeforeEach
    void overlapQueryOverRequests() {
        lenient().when(requestRepository.findActiveOverlapping(anyLong(), any(), any())).thenAnswer(inv -> {
            Long employeeId = inv.getArgument(0);
            LocalDate start = inv.getArgument(1);
            LocalDate end = inv.getArgument(2);
            return requests.values().stream()
                    .filter(r -> r.getEmployee().getId().equals(employeeId)
                            && (r.getStatus() == LeaveRequestStatus.PENDING || r.getStatus() == LeaveRequestStatus.APPROVED
                                || r.getStatus() == LeaveRequestStatus.CANCEL_REQUESTED)
                            && !r.getStartDate().isAfter(end) && !r.getEndDate().isBefore(start))
                    .toList();
        });
    }

    // 결정 7 의 기본 동작: 결재 대기는 반려, 앞으로의 승인·취소 요청 중은 취소하고 연차를 돌려준다. 휴직 다음 날 휴가와
    // 다른 직원 휴가는 겹치지 않으므로 그대로여야 한다. 처리자는 승인한 결재자, 사유에는 휴직 종류와 기간이 들어간다.
    @Test
    @DisplayName("겹치는 결재 대기는 반려하고 앞으로의 승인과 취소 요청 중은 취소해 연차를 돌려주며 맞닿은 휴가와 남의 휴가는 둔다")
    void rejectsPendingCancelsApprovedAndLeavesAdjacentAndOthersAlone() {
        // given: 파트원의 11-10 결재 대기, 11-11 승인, 11-12 취소 요청 중(세 건 차감 2일 반영), 휴직 다음 날 12-01 승인
        LeaveRequest pending = leaveOn(partMember, LocalDate.of(2026, 11, 10));
        LeaveRequest approvedItem = approvedLeave(partMember, LocalDate.of(2026, 11, 11));
        LeaveRequest cancelRequested = approvedLeave(partMember, LocalDate.of(2026, 11, 12));
        cancelRequested.requestCancel("일정 변경");
        LeaveRequest adjacent = approvedLeave(partMember, LocalDate.of(2026, 12, 1));
        // given: 같은 날 다른 직원(개발팀원)의 승인 휴가
        LeaveRequest others = approvedLeave(devMember, LocalDate.of(2026, 11, 11));
        balance.addUsed(new BigDecimal("2"));

        // when: 파트장이 승인한 육아휴직(11-02 ~ 11-30)으로 처리
        AbsenceConflicts result = service.resolveAbsenceConflicts(partMember, ABSENCE_START, ABSENCE_END,
                ABSENCE_START, ABSENCE_END, CHILDCARE, partLead);

        // then: 결재 대기 반려(처리자 파트장, 사유에 휴직 종류와 기간)
        assertThat(result.reject()).containsExactly(pending);
        assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        assertThat(pending.getApprover()).isSameAs(partLead);
        assertThat(pending.getRejectReason()).isEqualTo("육아휴직 기간(2026-11-02 ~ 2026-11-30)과 겹쳐 자동 반려되었습니다.");
        // then: 승인·취소 요청 중 두 건 취소, 2일 환원, 캘린더 삭제, 그대로 두는 휴가 없음
        assertThat(result.cancel()).containsExactly(approvedItem, cancelRequested);
        assertThat(result.kept()).isEmpty();
        assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(cancelRequested.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(approvedItem.getCancelReason()).isEqualTo("육아휴직 기간(2026-11-02 ~ 2026-11-30)과 겹쳐 자동 취소되었습니다.");
        assertThat(balance.getUsed()).as("두 건의 차감 환원").isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(approvedItem.getId());
        // then: 맞닿은 휴가·다른 직원 휴가는 그대로
        assertThat(adjacent.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(others.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        // then: 당사자에게 반려·취소 알림(문장에 휴직 종류와 기간), 건마다 이벤트 로그(상세에 휴직 종류와 기간)
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(),
                contains("육아휴직 기간(2026-11-02 ~ 2026-11-30) 확정으로 자동 반려"), anyString());
        verify(notificationService, Mockito.times(2)).notify(eq(partMember.getId()), eq("LEAVE_FORCE_CANCELLED"),
                anyString(), contains("육아휴직 기간(2026-11-02 ~ 2026-11-30) 확정으로 자동 취소 · 연차는 돌려받았습니다."),
                anyString());
        verify(auditService).record(eq("absence_reject"), eq("leave-requests"), eq(String.valueOf(pending.getId())),
                contains("/ 육아휴직 2026-11-02 ~ 2026-11-30"), eq(true));
        verify(auditService, Mockito.times(2)).record(eq("absence_cancel"), eq("leave-requests"), anyString(),
                contains("/ 육아휴직 2026-11-02 ~ 2026-11-30"), eq(true));
    }

    // 기산일을 걸친 휴가는 두 기간에서 나눠 뺐다(LeaveCharges). 취소할 때 한쪽만 돌려주면 다음 기간 잔여가 틀린다.
    @Test
    @DisplayName("기산일을 걸친 승인 휴가는 두 연차 기간 모두에 돌려준다")
    void cancelledLeaveSpanningPeriodsRestoresBothPeriods() {
        // given: 2026-12-30 ~ 2027-01-04 연차 3일(2026 기간 2일, 2027 기간 1일) 승인, 두 기간 잔액에 반영
        LeaveRequest spanning = new LeaveRequest(partMember, annual, LocalDate.of(2026, 12, 30),
                LocalDate.of(2027, 1, 4), new BigDecimal("3"), new BigDecimal("3"), 2026, "연말");
        spanning.assignPeriods(2026, BigDecimal.ONE);
        save(spanning);
        spanning.approve(hrAdmin, TestClock.CLOCK.instant());
        LeaveBalance in2026 = new LeaveBalance(partMember.getId(), 2026);
        LeaveBalance in2027 = new LeaveBalance(partMember.getId(), 2027);
        in2026.addUsed(new BigDecimal("2"));
        in2027.addUsed(BigDecimal.ONE);
        when(balanceService.getOrCreate(partMember.getId(), 2026)).thenReturn(in2026);
        when(balanceService.getOrCreate(partMember.getId(), 2027)).thenReturn(in2027);

        // when: 2026-12-28 ~ 2027-01-08 휴직을 인사관리자가 등록
        service.resolveAbsenceConflicts(partMember, LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 8),
                LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 8), CHILDCARE, hrAdmin);

        // then: 취소, 2026 기간 2일·2027 기간 1일 모두 환원
        assertThat(spanning.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(in2026.getUsed()).isEqualByComparingTo("0");
        assertThat(in2027.getUsed()).isEqualByComparingTo("0");
    }

    // 지난 휴직 강제 등록(결정 4, 2026-11-19 사용자 결정): 오늘 전에 시작한 승인 휴가는 이미 쉰 날이라 기록 그대로 두고,
    // 오늘 시작하는 휴가는 아직 쓰지 않았으니 취소한다(오늘이 경계). 결재 대기는 잔여와 상관없어 지난 날짜라도 반려한다.
    @Test
    @DisplayName("지난 휴직 등록 때 어제 시작한 승인 휴가는 그대로 두고 오늘 휴가는 취소하며 지난 결재 대기는 반려한다")
    void pastRegisterKeepsLeaveStartedBeforeTodayAndCancelsTodayOnward() {
        // given: 어제(10-20) 승인 휴가, 오늘(10-21) 승인 휴가(두 건 차감 2일 반영), 10-05 결재 대기
        LeaveRequest yesterday = approvedLeave(partMember, TODAY.minusDays(1));
        LeaveRequest today = approvedLeave(partMember, TODAY);
        LeaveRequest oldPending = leaveOn(partMember, LocalDate.of(2026, 10, 5));
        balance.addUsed(new BigDecimal("2"));

        // when: 10-01 ~ 10-31 육아휴직을 인사관리자가 지난 날짜로 등록
        AbsenceConflicts result = service.resolveAbsenceConflicts(partMember, LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), CHILDCARE, hrAdmin);

        // then: 어제 휴가는 승인 그대로, 그대로 두는 휴가 목록에 들어가고 알림·이벤트 로그·캘린더 삭제 없음
        assertThat(result.kept()).containsExactly(yesterday);
        assertThat(yesterday.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(calendarEventRepository, never()).deleteByLeaveRequestId(yesterday.getId());
        verify(auditService, never()).record(anyString(), anyString(), eq(String.valueOf(yesterday.getId())),
                anyString(), eq(true));
        // then: 오늘 휴가는 취소되고 1일만 환원(어제 몫 1일은 사용 그대로)
        assertThat(result.cancel()).containsExactly(today);
        assertThat(today.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(today.getCancelReason()).isEqualTo("육아휴직 기간(2026-10-01 ~ 2026-10-31)과 겹쳐 자동 취소되었습니다.");
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        // then: 지난 결재 대기는 반려
        assertThat(result.reject()).containsExactly(oldPending);
        assertThat(oldPending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
    }

    // 오늘 전에 시작해 아직 이어지는 휴가는 일부를 이미 썼고 신청 건은 나눌 수 없다. 남은 날이 휴직과 겹쳐도 그대로 둔다
    // (2026-11-19 사용자 결정). 연장으로 늘어난 날과 겹칠 때가 대표적이다.
    @Test
    @DisplayName("오늘 전에 시작해 아직 이어지는 승인 휴가는 늘어난 휴직과 겹쳐도 그대로 둔다")
    void runningLeaveStartedBeforeTodayIsKept() {
        // given: 10-19(월) ~ 10-23(금) 연차 5일 승인, 차감 5일 반영
        LeaveRequest running = new LeaveRequest(partMember, annual, LocalDate.of(2026, 10, 19),
                LocalDate.of(2026, 10, 23), new BigDecimal("5"), new BigDecimal("5"), 2027, "가을 휴가");
        save(running);
        running.approve(hrAdmin, TestClock.CLOCK.instant());
        balance.addUsed(new BigDecimal("5"));

        // when: 10-01 ~ 10-21 휴직을 10-31 까지 연장해 늘어난 10-22 ~ 10-31 만 처리
        AbsenceConflicts result = service.resolveAbsenceConflicts(partMember, LocalDate.of(2026, 10, 22),
                LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), CHILDCARE, hrAdmin);

        // then: 승인 그대로, 그대로 두는 휴가로만 보이고 차감 5일도 그대로
        assertThat(result.kept()).containsExactly(running);
        assertThat(result.isEmpty()).isTrue();
        assertThat(running.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(balance.getUsed()).isEqualByComparingTo("5");
        verifyNoInteractions(notificationService, auditService);
    }

    // 팀장 공석 설정의 자동 승인은 처리자가 없다(null). 처리자가 없어도 멈추지 않고 처리하며, 메일에는 처리자 줄을 넣지 않는다.
    // 결과 메일에는 담당 팀장(파트장)을 참조로 걸고, 취소 사유 줄에 휴직 종류가 들어간다.
    @Test
    @DisplayName("처리자가 없는 자동 승인이어도 처리하고 메일에는 처리자 줄 없이 담당 팀장을 참조로 건다")
    void resolvesWithoutActorForVacantTopAutoApproval() {
        // given: 파트원의 11-11 승인 휴가
        LeaveRequest approvedItem = approvedLeave(partMember, LocalDate.of(2026, 11, 11));

        // when: 처리자 없이 처리
        service.resolveAbsenceConflicts(partMember, ABSENCE_START, ABSENCE_END, ABSENCE_START, ABSENCE_END,
                CHILDCARE, null);

        // then: 취소, 메일은 파트원에게(파트장 참조), 처리자 줄 없음, 첫 문장과 사유 모두 휴직 종류 이름
        assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(sentMails()).filteredOn(m -> m.to().contains("e13@company.com")).singleElement()
                .satisfies(m -> {
                    assertThat(m.cc()).containsExactly("e7@company.com");
                    assertThat(m.text())
                            .contains("육아휴직 기간(2026-11-02 ~ 2026-11-30)이 확정되어 겹치는 휴가가 자동으로 취소되었습니다.")
                            .contains("육아휴직 기간(2026-11-02 ~ 2026-11-30)과 겹쳐 자동 취소되었습니다.")
                            .contains("차감된 연차는 복원되었습니다.")
                            .doesNotContain("처리자");
                });
        // then: 담당 팀장(파트장) 알림에도 휴직 종류 이름
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(),
                contains("육아휴직 기간(2026-11-02 ~ 2026-11-30) 확정으로 자동 취소"), anyString());
    }

    // 휴직 기록에 종류 이름이 비어 있으면(예전 기록 등) 사유·알림·메일 첫 문장 모두 "휴직"으로 쓴다. 한 곳만 빈 이름을
    // 그대로 쓰면 " 기간(…)"처럼 앞이 빈 문장이 나간다(2026-11-19 사용자 결정).
    @Test
    @DisplayName("휴직 종류 이름이 비어 있으면 사유와 알림과 메일 첫 문장을 휴직으로 쓴다")
    void blankTypeNameFallsBackToAbsenceInReasonNotificationAndMail() {
        // given: 파트원의 11-10 결재 대기, 11-11 승인
        LeaveRequest pending = leaveOn(partMember, LocalDate.of(2026, 11, 10));
        LeaveRequest approvedItem = approvedLeave(partMember, LocalDate.of(2026, 11, 11));

        // when: 종류 이름이 공백인 휴직을 파트장이 승인해 처리
        service.resolveAbsenceConflicts(partMember, ABSENCE_START, ABSENCE_END, ABSENCE_START, ABSENCE_END,
                " ", partLead);

        // then: 사유는 "휴직 기간(…)"
        assertThat(pending.getRejectReason()).isEqualTo("휴직 기간(2026-11-02 ~ 2026-11-30)과 겹쳐 자동 반려되었습니다.");
        assertThat(approvedItem.getCancelReason()).isEqualTo("휴직 기간(2026-11-02 ~ 2026-11-30)과 겹쳐 자동 취소되었습니다.");
        // then: 당사자 알림도 "휴직 기간(…) 확정으로 …"
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(),
                contains(" · 휴직 기간(2026-11-02 ~ 2026-11-30) 확정으로 자동 반려"), anyString());
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_FORCE_CANCELLED"), anyString(),
                contains(" · 휴직 기간(2026-11-02 ~ 2026-11-30) 확정으로 자동 취소"), anyString());
        // then: 메일 첫 문장도 "휴직 기간(…)이 확정되어 …"
        assertThat(sentMails()).filteredOn(m -> m.to().contains("e13@company.com")).extracting(LeaveMail::text)
                .anySatisfy(text -> assertThat(text)
                        .contains("휴직 기간(2026-11-02 ~ 2026-11-30)이 확정되어 겹치는 휴가 신청이 자동으로 반려되었습니다."))
                .anySatisfy(text -> assertThat(text)
                        .contains("휴직 기간(2026-11-02 ~ 2026-11-30)이 확정되어 겹치는 휴가가 자동으로 취소되었습니다."));
    }

    // 미리보기와 실제 처리는 같은 계산이어야 한다(창에 보인 건수와 실제 처리 건수가 다르면 안 된다). 그대로 두는 휴가도
    // 같아야 한다. 미리보기는 아무것도 바꾸거나 알리지 않는다.
    @Test
    @DisplayName("미리보기는 실제 처리와 같은 목록이고 저장하거나 알리지 않는다")
    void previewMatchesResolutionWithoutSideEffects() {
        // given: 어제 승인(그대로 둘 휴가), 11-10 결재 대기, 11-11 승인
        LeaveRequest yesterday = approvedLeave(partMember, TODAY.minusDays(1));
        LeaveRequest pending = leaveOn(partMember, LocalDate.of(2026, 11, 10));
        LeaveRequest approvedItem = approvedLeave(partMember, LocalDate.of(2026, 11, 11));
        LocalDate from = LocalDate.of(2026, 10, 1);

        // when: 10-01 ~ 11-30 미리보기
        AbsenceConflicts preview = service.planAbsenceConflicts(partMember, from, ABSENCE_END);

        // then: 상태 그대로, 알림·이벤트 로그·캘린더 삭제 없음
        assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verifyNoInteractions(notificationService, auditService);
        verify(calendarEventRepository, never()).deleteByLeaveRequestId(any());

        // when: 실제 처리
        AbsenceConflicts done = service.resolveAbsenceConflicts(partMember, from, ABSENCE_END,
                from, ABSENCE_END, CHILDCARE, partLead);

        // then: 미리보기와 같은 목록(반려 1, 취소 1, 그대로 1)
        assertThat(done.reject()).isEqualTo(preview.reject()).containsExactly(pending);
        assertThat(done.cancel()).isEqualTo(preview.cancel()).containsExactly(approvedItem);
        assertThat(done.kept()).isEqualTo(preview.kept()).containsExactly(yesterday);
    }

    // 그날 하루짜리 연차 결재 대기
    private LeaveRequest leaveOn(Employee employee, LocalDate day) {
        LeaveRequest request = pendingRequest(employee);
        ReflectionTestUtils.setField(request, "startDate", day);
        ReflectionTestUtils.setField(request, "endDate", day);
        return request;
    }

    // 직접 만든 신청에 id 를 주고 메모리 목록에 넣는다
    private void save(LeaveRequest request) {
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
    }

    // 발행된 이벤트 중 휴가 메일만 모은다
    private List<LeaveMail> sentMails() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
    }
}
