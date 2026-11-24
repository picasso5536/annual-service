package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.mail.LeaveMail;
import com.company.leave.policy.domain.BlackoutConflictMode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 사용 금지 기간을 새로 정하거나 늘릴 때 겹치는 기존 휴가 처리: 정책에 따라 결재 대기는 자동 반려, 승인 휴가는 유지하거나
 * 자동 취소(연차 되돌림). 이미 시작한 승인 휴가와 금지 기간에도 쓸 수 있는 종류는 건드리지 않고, 결재 대기는 이미 시작했어도
 * 반려한다(2026-11-23 정적 점검 L12). 미리보기는 같은 계산이지만 저장하지 않는다. 금지 기간 밖에 남는 근무일 안내는 오늘부터의
 * 날짜면 다시 신청, 지난 날짜면 인사관리자 등록 요청이다(2026-11-24 최종 점검 L3).
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * <p>근거: docs/policy/policy-overview.md 5장 "금지 기간을 새로 정할 때 이미 있는 휴가", 2bbe221·19f9243.
 */
@DisplayName("연차 사용 금지 기간 등록 시 기존 휴가 처리")
class LeaveRequestServiceBlackoutRegistrationTest extends LeaveDecisionFixture {

    /** 금지 기간 2027-05-03(월) ~ 05-07(금). TUE(05-04)가 안에 있다 */
    private static final LocalDate MON = LocalDate.of(2027, 5, 3);
    private static final LocalDate FRI = LocalDate.of(2027, 5, 7);
    private final List<LeaveRequestService.DateRange> fullRange = List.of(new LeaveRequestService.DateRange(MON, FRI));

    // 금지 기간(05-03~05-07)과 겹치는 휴가로 조회될 신청들을 정한다
    private void overlappingLeaves(LeaveRequest... found) {
        when(requestRepository.findByStatusInOverlapping(any(), eq(MON), eq(FRI))).thenReturn(List.of(found));
    }

    // 발행된 이벤트 중 휴가 메일만 모은다
    private List<LeaveMail> sentMails() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
    }

    // 기본 방식(승인된 휴가만 유지): 결재 대기는 자동 반려, 승인 휴가는 그대로 두고 유지 명단에 넣는다.
    @Test
    @DisplayName("승인된 휴가만 유지 정책이면 결재 대기는 자동 반려하고 승인은 그대로 둔다")
    void keepApprovedPolicyAutoRejectsPendingAndKeepsApproved() {
        // given: 05-04 파트원의 결재 대기와 개발팀원의 승인 휴가가 금지 기간과 겹침
        LeaveRequest pending = pendingRequest(partMember);
        LeaveRequest approvedItem = approvedLeave(devMember, TUE);
        overlappingLeaves(pending, approvedItem);

        // when: 인사관리자가 "릴리스" 금지 기간(05-03~05-07)을 승인 유지 방식으로 저장
        LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

        // then: 결재 대기는 금지 기간 사유로 반려(처리자는 저장한 인사관리자), 승인 휴가는 유지
        assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        assertThat(pending.getRejectReason()).isEqualTo("연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)");
        assertThat(pending.getApprover()).as("처리자는 금지 기간을 등록한 관리자").isSameAs(hrAdmin);
        assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(plan.kept()).containsExactly(approvedItem);
        // 당사자에게 반려 메일·알림, 감사 로그
        assertThat(sentMails()).singleElement().satisfies(m -> {
            assertThat(m.to()).containsExactly("e13@company.com");
            assertThat(m.text()).contains("반려 사유: 연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)\n")
                    // 휴가가 모두 금지 기간 안이라 다시 신청할 날이 없다: 문의 안내만
                    .contains("휴가 신청을 반려했습니다.\n자세한 내용은 관리자에게 문의하세요.")
                    .doesNotContain("다시 신청");
        });
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(), anyString(), anyString());
        verify(auditService).record(eq("blackout_reject"), eq("leave-requests"), eq(String.valueOf(pending.getId())),
                anyString(), eq(true));
    }

    // "모두 취소" 방식: 승인·취소 요청 중 휴가도 자동 취소해 연차를 돌려주고, 자동 취소 메일은 담당 팀장을 참조로 건다.
    @Test
    @DisplayName("모두 취소 정책이면 승인과 취소 요청 중인 휴가도 자동 취소하고 연차를 돌려주며 담당 팀장을 참조로 건다")
    void cancelAllPolicyCancelsApprovedAndCancelRequestedWithRefundAndLeadCc() {
        // given: 05-04 파트원의 승인 휴가, 개발팀원의 취소 요청 중 휴가, 두 건으로 2일 사용
        LeaveRequest approvedItem = approvedLeave(partMember, TUE);
        LeaveRequest cancelRequested = approvedLeave(devMember, TUE);
        cancelRequested.requestCancel("변경");
        balance.addUsed(new BigDecimal("2"));
        overlappingLeaves(approvedItem, cancelRequested);

        // when: 모두 취소 방식으로 저장
        LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

        // then: 두 건 취소, 2일 환원, 캘린더 삭제, 강제 취소 안내 메일(참조 파트장)·알림, 감사 로그 두 건
        assertThat(plan.cancel()).containsExactly(approvedItem, cancelRequested);
        assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(cancelRequested.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(approvedItem.getCancelReason()).startsWith("연차 사용 금지 기간 지정 (릴리스");
        assertThat(balance.getUsed()).as("두 건의 차감 환원").isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(approvedItem.getId());
        assertThat(sentMails()).filteredOn(m -> m.to().contains("e13@company.com")).singleElement()
                .satisfies(m -> {
                    assertThat(m.cc()).containsExactly("e7@company.com");
                    assertThat(m.text()).contains("취소 사유: 연차 사용 금지 기간 지정 (릴리스")
                            .contains("연차 사용 금지 기간(2027-05-03 ~ 2027-05-07) 등록으로 인해 연차 사용이 강제로 취소되었습니다.")
                            .contains("차감된 연차는 복원되었습니다.\n자세한 내용은 관리자에게 문의하세요.")
                            .doesNotContain("문제가 있을 시 담당자에게");
                });
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(),
                anyString());
        verify(auditService, Mockito.times(2)).record(eq("blackout_cancel"), eq("leave-requests"), anyString(),
                anyString(), eq(true));
    }

    // 19f9243: 이미 시작했거나 지난 승인 휴가는 금지 기간에 들어가도 취소하지 않는다(이미 쓴 연차를 되돌리지 않음).
    // 정적 점검 L12(2026-11-23): 결재 대기는 그 이유가 맞지 않는다. 남겨 두면 승인도 막히고 반려 알림도 없어 신청자가 모른다.
    @Test
    @DisplayName("이미 시작했거나 지난 승인 휴가는 모두 취소 정책이어도 그대로 두고 이미 시작한 결재 대기는 반려한다")
    void cancelAllPolicyKeepsStartedApprovedButRejectsStartedPending() {
        // given: 지난주~다음주 금지 기간. 사흘 전 승인 휴가, 어제 시작한 결재 대기, 이틀 뒤 승인 휴가
        LocalDate lastWeek = LocalDate.now(TestClock.CLOCK).minusDays(7);
        LocalDate nextWeek = LocalDate.now(TestClock.CLOCK).plusDays(7);
        List<LeaveRequestService.DateRange> pastIncluded = List.of(new LeaveRequestService.DateRange(lastWeek, nextWeek));
        LeaveRequest pastApproved = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(3));
        LeaveRequest pastPending = pendingRequest(devMember);
        ReflectionTestUtils.setField(pastPending, "startDate", LocalDate.now(TestClock.CLOCK).minusDays(1));
        ReflectionTestUtils.setField(pastPending, "endDate", LocalDate.now(TestClock.CLOCK).plusDays(1)); // 이미 시작함
        LeaveRequest upcoming = approvedLeave(devMember, LocalDate.now(TestClock.CLOCK).plusDays(2));
        when(requestRepository.findByStatusInOverlapping(any(), eq(lastWeek), eq(nextWeek)))
                .thenReturn(List.of(pastApproved, pastPending, upcoming));

        // when: 모두 취소 방식으로 저장
        LeaveRequestService.BlackoutPlan plan = service.applyBlackout("점검", lastWeek, nextWeek, pastIncluded,
                BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

        // then: 지난 승인 휴가만 그대로(유지 명단), 이틀 뒤 휴가는 취소
        assertThat(plan.kept()).containsExactly(pastApproved);
        assertThat(plan.cancel()).containsExactly(upcoming);
        assertThat(pastApproved.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(upcoming.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        // then: 어제 시작한 결재 대기는 다른 자동 반려와 같은 사유로 반려되고 신청자에게 반려 알림이 간다
        assertThat(plan.reject()).containsExactly(pastPending);
        assertThat(pastPending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        assertThat(pastPending.getRejectReason()).isEqualTo("연차 사용 금지 기간 지정 (점검, " + lastWeek + " ~ " + nextWeek + ")");
        verify(notificationService).notify(eq(devMember.getId()), eq("LEAVE_REJECTED"), anyString(), anyString(),
                anyString());
    }

    // L12 의 미리보기 쪽: 저장 전 창이 보여 주는 "자동 반려 N건"과 실제 처리가 같아야 한다(같은 계산을 쓴다).
    @Test
    @DisplayName("이미 시작한 결재 대기는 미리보기에서도 자동 반려로 나온다")
    void previewListsStartedPendingAsReject() {
        // given: 어제 시작해 내일 끝나는 결재 대기, 지난주~다음주 금지 기간
        LocalDate lastWeek = LocalDate.now(TestClock.CLOCK).minusDays(7);
        LocalDate nextWeek = LocalDate.now(TestClock.CLOCK).plusDays(7);
        LeaveRequest startedPending = pendingRequest(devMember);
        ReflectionTestUtils.setField(startedPending, "startDate", LocalDate.now(TestClock.CLOCK).minusDays(1));
        ReflectionTestUtils.setField(startedPending, "endDate", LocalDate.now(TestClock.CLOCK).plusDays(1));
        when(requestRepository.findByStatusInOverlapping(any(), eq(lastWeek), eq(nextWeek)))
                .thenReturn(List.of(startedPending));

        // when: 승인 유지 방식으로 미리보기
        LeaveRequestService.BlackoutPlan plan = service.planBlackout(lastWeek, nextWeek,
                List.of(new LeaveRequestService.DateRange(lastWeek, nextWeek)), BlackoutConflictMode.KEEP_APPROVED);

        // then: 반려 목록에 있고 유지 목록에는 없으며, 미리보기라 상태는 그대로
        assertThat(plan.reject()).containsExactly(startedPending);
        assertThat(plan.kept()).isEmpty();
        assertThat(startedPending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 금지 기간 허용 종류(경조사 등)는 처리 대상에도 유지 명단에도 넣지 않는다.
    @Test
    @DisplayName("금지 기간에도 신청할 수 있는 종류는 처리하지 않고 목록에도 넣지 않는다")
    void blackoutExemptTypesAreNeitherProcessedNorListed() {
        // given: 05-04 경조사(금지 기간 허용) 결재 대기
        LeaveType condolence = new LeaveType("CONDOLENCE", "경조사", BigDecimal.ZERO, true,
                com.company.leave.leave.domain.DayPortion.FULL,
                com.company.leave.leave.domain.AnnualDeductionMode.NONE, "#000", 4);
        LeaveRequest condolencePending = new LeaveRequest(partMember, condolence, TUE, TUE, BigDecimal.ONE, BigDecimal.ZERO, 2027, "결혼");
        overlappingLeaves(condolencePending);

        // when: 모두 취소 방식으로 저장
        LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

        // then: 결재 대기 그대로, 반려·유지 명단 모두 비어 있음
        assertThat(condolencePending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(plan.reject()).isEmpty();
        assertThat(plan.kept()).isEmpty();
    }

    // 기간을 늘려 수정하면 새로 늘어난 날짜와 겹치는 휴가만 처리하고, 원래 기간 휴가는 유지 명단(경고)으로만 보여 준다.
    @Test
    @DisplayName("늘려 수정할 때는 새로 늘어난 날짜와 겹치는 휴가만 처리하고 원래 기간 휴가는 유지 목록으로 둔다")
    void extendingProcessesOnlyNewlyOverlappedLeaveAndKeepsOriginalRange() {
        // given: 원래 기간(05-03~05-05)의 결재 대기·승인 휴가, 새로 늘어난 05-07의 승인 휴가
        LeaveRequest originalPending = pendingRequest(partMember); // 05-04
        LeaveRequest originalApproved = approvedLeave(devMember, TUE);
        LeaveRequest extendedDayApproved = approvedLeave(generalAffairsMember, FRI);
        overlappingLeaves(originalPending, originalApproved, extendedDayApproved);
        // 원래 05-03 ~ 05-05 → 05-03 ~ 05-07: 새로 늘어난 날짜는 05-06 ~ 05-07
        List<LeaveRequestService.DateRange> extendedRanges =
                List.of(new LeaveRequestService.DateRange(LocalDate.of(2027, 5, 6), FRI));

        // when: 모두 취소 방식, 처리할 날짜는 늘어난 05-06~05-07만
        LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, extendedRanges,
                BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

        // then: 늘어난 날의 승인 휴가만 취소, 원래 기간 휴가는 그대로 유지 명단
        assertThat(plan.cancel()).containsExactly(extendedDayApproved);
        assertThat(plan.reject()).isEmpty();
        assertThat(plan.kept()).containsExactly(originalPending, originalApproved);
        assertThat(originalApproved.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(originalPending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 일부만 겹쳐도 신청 건 전체를 반려하고, 겹치지 않는 근무일이 있으면 다시 신청하라는 안내를 사유가 아닌 안내 문장으로 준다(4ffecce).
    @Test
    @DisplayName("일부만 겹쳐도 신청 건 전체를 처리하고 겹치지 않는 근무일이 있으면 메일 안내 문장에서 다시 신청하라고 한다")
    void partialOverlapProcessesWholeRequestAndMailSuggestsReapplying() {
        // given: 04-29(목) ~ 05-04(화) 결재 대기. 금지 기간 밖 근무일은 04-29, 04-30 (05-01·02 주말)
        LeaveRequest spanningPending = pendingRequest(partMember);
        ReflectionTestUtils.setField(spanningPending, "startDate", LocalDate.of(2027, 4, 29));
        overlappingLeaves(spanningPending);

        // when: 승인 유지 방식으로 저장
        service.applyBlackout("릴리스", MON, FRI, fullRange, BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

        // then: 신청 건 전체가 반려된다
        assertThat(spanningPending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        // 사유에는 금지 기간만, 다시 신청 안내는 메일·알림의 안내 문장으로
        assertThat(spanningPending.getRejectReason()).isEqualTo("연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)");
        assertThat(sentMails()).singleElement().satisfies(m -> assertThat(m.text())
                .contains("휴가 신청을 반려했습니다.\n금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다."
                        + " (자세한 내용은 관리자에게 문의하세요)")
                .contains("반려 사유: 연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)\n"));
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(),
                org.mockito.ArgumentMatchers.contains("금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다."), anyString());
    }

    // 최종 점검 L3(2026-11-24)의 재현 그대로: 금지 기간 밖에 남는 근무일이 모두 지난 날이면 직원은 신청할 수 없다
    // (지난 날짜는 인사 직접 등록). 전에는 지난 날도 세어 "다시 신청"을 안내했다.
    @Test
    @DisplayName("금지 기간 밖에 지난 근무일만 남으면 다시 신청 대신 인사관리자에게 등록을 요청하라고 안내한다")
    void onlyPastWorkdaysOutsideBlackoutGuideToHrInsteadOfReapplying() {
        // given: 오늘 2026-11-24(화), 11-20(금) ~ 11-25(수) 결재 대기, 금지 기간 11-24 ~ 11-26.
        //        밖에 남는 근무일은 11-20·11-23 뿐이고 둘 다 지난 날(11-21·22 주말)
        today(LocalDate.of(2026, 11, 24));
        LocalDate start = LocalDate.of(2026, 11, 24);
        LocalDate end = LocalDate.of(2026, 11, 26);
        LeaveRequest pending = pendingRequest(partMember);
        ReflectionTestUtils.setField(pending, "startDate", LocalDate.of(2026, 11, 20));
        ReflectionTestUtils.setField(pending, "endDate", LocalDate.of(2026, 11, 25));
        when(requestRepository.findByStatusInOverlapping(any(), eq(start), eq(end))).thenReturn(List.of(pending));

        // when: 승인 유지 방식으로 저장
        service.applyBlackout("결산", start, end, List.of(new LeaveRequestService.DateRange(start, end)),
                BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

        // then: 반려되고, 메일·알림 안내 문장은 인사관리자 등록 요청이며 "다시 신청"은 없다
        assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        assertThat(sentMails()).singleElement().satisfies(m -> assertThat(m.text())
                .contains("휴가 신청을 반려했습니다.\n금지 기간과 겹치지 않는 지난 날짜는 인사관리자에게 등록을 요청해 주시기 바랍니다.")
                .doesNotContain("다시 신청"));
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(),
                contains("금지 기간과 겹치지 않는 지난 날짜는 인사관리자에게 등록을 요청해 주시기 바랍니다."), anyString());
    }

    // 같은 L3: 금지 기간 밖에 지난 근무일과 오늘부터의 근무일이 함께 남으면 두 갈래를 모두 알려야 한다.
    // 오늘은 "오늘부터" 쪽이다(직원은 오늘 날짜부터 신청할 수 있다).
    @Test
    @DisplayName("금지 기간 밖에 지난 근무일과 오늘부터의 근무일이 함께 남으면 다시 신청과 인사관리자 등록을 함께 안내한다")
    void pastAndFutureWorkdaysOutsideBlackoutGuideBoth() {
        // given: 오늘 2026-11-24(화), 11-23(월) ~ 11-27(금) 결재 대기, 금지 기간 11-24 ~ 11-26.
        //        밖에 남는 근무일은 11-23(지난 날)과 11-27(앞날)
        today(LocalDate.of(2026, 11, 24));
        LocalDate start = LocalDate.of(2026, 11, 24);
        LocalDate end = LocalDate.of(2026, 11, 26);
        LeaveRequest pending = pendingRequest(partMember);
        ReflectionTestUtils.setField(pending, "startDate", LocalDate.of(2026, 11, 23));
        ReflectionTestUtils.setField(pending, "endDate", LocalDate.of(2026, 11, 27));
        when(requestRepository.findByStatusInOverlapping(any(), eq(start), eq(end))).thenReturn(List.of(pending));

        // when: 승인 유지 방식으로 저장
        service.applyBlackout("결산", start, end, List.of(new LeaveRequestService.DateRange(start, end)),
                BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

        // then: 안내 문장 하나에 오늘부터는 다시 신청, 지난 날짜는 인사관리자 등록 요청
        assertThat(sentMails()).singleElement().satisfies(m -> assertThat(m.text())
                .contains("휴가 신청을 반려했습니다.\n금지 기간과 겹치지 않는 날 중 오늘부터의 날짜는 다시 신청하고,"
                        + " 지난 날짜는 인사관리자에게 등록을 요청해 주시기 바랍니다."));
    }

    // 서비스의 "오늘"을 바꾼다(공통 준비의 고정 시계는 2026-10-21). 서울 09:00
    private void today(LocalDate date) {
        ReflectionTestUtils.setField(service, "clock",
                java.time.Clock.fixed(date.atTime(9, 0).atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant(),
                        java.time.ZoneId.of("Asia/Seoul")));
    }

    // 저장 전 미리보기(명단·건수)는 실제 저장과 같은 계산을 쓰되 아무것도 바꾸거나 알리지 않아야 한다.
    @Test
    @DisplayName("미리보기는 같은 계산으로 나누기만 하고 저장하거나 알리지 않는다")
    void previewSplitsWithSameLogicWithoutSavingOrNotifying() {
        // given: 05-04 결재 대기
        LeaveRequest pending = pendingRequest(partMember);
        overlappingLeaves(pending);

        // when: 승인 유지 방식으로 미리보기 계산
        LeaveRequestService.BlackoutPlan plan = service.planBlackout(MON, FRI, fullRange, BlackoutConflictMode.KEEP_APPROVED);

        // then: 반려 명단에 들어가지만 상태는 결재 대기 그대로, 알림·감사 로그 없음
        assertThat(plan.reject()).containsExactly(pending);
        assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        verifyNoInteractions(notificationService, auditService);
    }
}
