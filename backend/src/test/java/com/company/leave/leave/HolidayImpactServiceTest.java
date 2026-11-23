package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 공휴일 추가 시 기존 휴가 자동 재계산·환원. 일수 계산은 실제 WorkdayCalculator(휴가 신청과 같은 규칙)로 한다.
 * 기준: 2027-05-03(월) 대체공휴일(노동절) 추가.
 *
 * <p>지키는 규칙(출처: docs/policy/policy-overview.md 10장 "새 공휴일이 들어오면 … 자동으로 다시 계산", 4장 "차감 일수는 신청 때 저장"):
 * - 공휴일 동기화로 새 공휴일이 생기면 그날에 걸친 대기·승인·취소 요청 휴가의 일수와 차감을 지금 공휴일 기준으로 다시 계산한다.
 * - 근무일이 0이 되면 자동 취소하고 캘린더 일정을 지운다. 잔액 환원은 이미 뺀 건(승인·취소 요청)만, 대기 건은 신청 값만 고친다.
 * - 다시 실행해도 두 번 돌려주지 않는다(처음부터 다시 계산해 덮어쓴다).
 * - 차감은 신청 때 저장한 하루당 차감으로 다시 계산한다(2026-10-21 오류 분석 H3: 승인 뒤 종류 설정을 바꾸면 환원이 뺀 양을 넘었다).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 추가에 따른 휴가 자동 조정")
class HolidayImpactServiceTest {

    // 새로 추가되는 공휴일: 2027-05-03(월). 테스트 휴가는 대부분 이 주 월~수(3일)
    private static final LocalDate MON = LocalDate.of(2027, 5, 3);
    private static final Map<LocalDate, String> newHolidays = Map.of(MON, "대체공휴일(노동절)");

    @Mock
    private LeaveRequestRepository requestRepository;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private LeaveBalanceService balanceService;
    @Mock
    private CalendarEventRepository calendarEventRepository;
    @Mock
    private NotificationService notificationService;
    @Mock
    private AuditService auditService;
    @Mock
    private PolicyService policyService;

    // 휴가 저장소가 돌려줄 신청 목록(테스트마다 채운다)
    private final List<LeaveRequest> requests = new ArrayList<>();
    // 직원 1의 2027년 기간 잔액
    private final LeaveBalance balance = new LeaveBalance(1L, 2027);
    private HolidayImpactService service;

    // 연차·오전 반차·병가 종류(병가는 연차에서 빼지 않는다)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
    private final LeaveType sick = new LeaveType("SICK", "병가", new BigDecimal("0.0"), false, false, false, "#000", 5);

    // 공통 준비: 일수 계산은 실제 계산기, 공휴일 표에는 새 공휴일(월)이 이미 저장돼 있고,
    // 신청 조회는 서비스가 넘긴 상태 목록으로 거른다(서비스가 반려·취소까지 조회하면 그 건도 재계산돼 테스트가 잡는다)
    @BeforeEach
    void setUp() {
        service = new HolidayImpactService(requestRepository, holidayRepository, new WorkdayCalculator(),
                balanceService, calendarEventRepository, notificationService, auditService, policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()));
        lenient().when(policyService.getActivePolicy()).thenReturn(LeavePolicy.createDefault());
        // 새 공휴일은 이미 holidays 에 저장된 상태(같은 트랜잭션)
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new Holiday(MON, "대체공휴일(노동절)")));
        lenient().when(requestRepository.findByStatusInOverlapping(any(), any(), any()))
                .thenAnswer(inv -> requests.stream()
                        .filter(r -> inv.<Collection<LeaveRequestStatus>>getArgument(0).contains(r.getStatus())).toList());
        lenient().when(balanceService.getOrCreate(1L, 2027)).thenReturn(balance);
    }

    // 기본 경우: 승인된 연차 중 하루가 공휴일이 되면 그 하루만큼 줄이고 잔액에 돌려주며 직원에게 알린다.
    @Test
    @DisplayName("승인된 3일 휴가 중 하루가 공휴일이 되면 2일로 줄고 1일을 돌려주고 알린다")
    void shrinksApproved3DayLeaveTo2AndRefundsOneDayWithNotice() {
        // given: 월~수 3일 승인된 연차(3일 차감)
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("3"));

        // when: 월요일이 공휴일로 추가됨
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(newHolidays);

        // then: 일수·차감 2일, 승인 상태 그대로, 사용 2일(1일 환원), 내 휴가 화면으로 가는 알림 한 번
        assertThat(request.getDays()).isEqualByComparingTo("2");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("2");
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
        assertThat(summary.adjustedRequests()).isEqualTo(1);
        assertThat(summary.restoredDays()).isEqualByComparingTo("1");
        verify(notificationService, times(1)).notify(eq(1L), eq("LEAVE_HOLIDAY_ADJUSTED"), anyString(),
                anyString(), eq("/my-leaves"));
    }

    // 근무일이 0이 되면 휴가 자체가 의미 없으니 자동 취소하고 전액 돌려주며 캘린더 일정도 지운다.
    @Test
    @DisplayName("승인된 1일 휴가가 공휴일이 되면 자동 취소하고 전액 돌려주고 캘린더 일정을 지운다")
    void autoCancelsApprovedOneDayLeaveWithFullRefundAndEventDeletion() {
        // given: 월요일 하루 승인된 연차
        LeaveRequest request = approvedLeave(annual, MON, MON, "1", "1");
        balance.addUsed(new BigDecimal("1"));

        // when: 월요일이 공휴일로 추가됨
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(newHolidays);

        // then: "공휴일 지정으로 자동 취소", 사용 0일(1일 환원), 캘린더 일정 삭제
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.getCancelReason()).isEqualTo("공휴일 지정으로 자동 취소");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        assertThat(summary.restoredDays()).isEqualByComparingTo("1");
        verify(calendarEventRepository).deleteByLeaveRequestId(request.getId());
    }

    // 반차도 그날이 공휴일이면 근무일이 없어 자동 취소되고 반일만큼 돌려준다.
    @Test
    @DisplayName("반차 날짜가 공휴일이 되면 자동 취소하고 반차만큼 돌려준다")
    void autoCancelsHalfDayOnNewHolidayAndRefundsHalf() {
        // given: 월요일 오전 반차 승인(0.5일 차감)
        LeaveRequest request = approvedLeave(morningHalf, MON, MON, "0.5", "0.5");
        balance.addUsed(new BigDecimal("0.5"));

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 자동 취소, 사용 0일
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
    }

    // 대기 건은 아직 잔액에서 빠지지 않았으니 신청 값만 고치고 잔액은 건드리면 안 된다(빼지도 않은 것을 돌려주게 됨).
    @Test
    @DisplayName("대기 중인 휴가는 신청 값만 바꾸고 잔액은 건드리지 않는다")
    void pendingLeaveUpdatesRequestOnlyNotBalance() {
        // given: 월~수 3일 결재 대기, 잔액에는 다른 승인 건으로 쓴 5일
        LeaveRequest request = leaveRequest(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("5")); // 다른 승인 건으로 쓴 잔액

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 대기 그대로, 일수·차감 2일로 고침, 사용 5일 그대로, 잔액 조회조차 하지 않음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(request.getDays()).isEqualByComparingTo("2");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("2");
        assertThat(balance.getUsed()).isEqualByComparingTo("5");
        verify(balanceService, never()).getOrCreate(any(), any(Integer.class));
    }

    // 연차에서 빼지 않는 종류(병가)는 일수만 고치고 연차 잔액은 그대로다.
    @Test
    @DisplayName("연차를 차감하지 않는 유형은 일수만 바꾸고 잔액은 그대로다")
    void nonDeductTypeUpdatesDaysOnlyNotBalance() {
        // given: 월~수 3일 승인된 병가(차감 0), 다른 건으로 쓴 연차 4일
        LeaveRequest request = approvedLeave(sick, MON, MON.plusDays(2), "3", "0");
        balance.addUsed(new BigDecimal("4"));

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 일수 2일, 차감 0, 연차 사용 4일 그대로
        assertThat(request.getDays()).isEqualByComparingTo("2");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
        assertThat(balance.getUsed()).isEqualByComparingTo("4");
    }

    // 공휴일 동기화는 매일 돌고 수동으로도 돌릴 수 있다: 같은 공휴일로 다시 돌아도 두 번 돌려주면 안 된다.
    @Test
    @DisplayName("같은 동기화를 다시 실행해도 두 번 돌려주지 않는다")
    void rerunningSameSyncDoesNotRefundTwice() {
        // given: 월~수 3일 승인된 연차
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("3"));

        // when: 같은 새 공휴일로 두 번 실행
        service.applyNewHolidays(newHolidays);
        HolidayImpactService.ImpactSummary second = service.applyNewHolidays(newHolidays);

        // then: 두 번째 실행은 조정 0건·환원 0일, 일수 2일·사용 2일 그대로, 알림도 한 번뿐
        assertThat(second.adjustedRequests()).isZero();
        assertThat(second.restoredDays()).isEqualByComparingTo("0");
        assertThat(request.getDays()).isEqualByComparingTo("2");
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
        verify(notificationService, times(1)).notify(any(), anyString(), anyString(), anyString(), anyString());
    }

    // 자동 취소된 휴가는 조회 대상 상태(대기·승인·취소 요청)에서 빠지므로 다시 돌아도 또 돌려주지 않는다.
    @Test
    @DisplayName("자동 취소된 휴가는 다시 실행해도 또 돌려주지 않는다")
    void autoCancelledLeaveIsNotRefundedAgainOnRerun() {
        // given: 월요일 하루 승인된 연차
        approvedLeave(annual, MON, MON, "1", "1");
        balance.addUsed(new BigDecimal("1"));

        // when: 같은 새 공휴일로 두 번 실행(첫 번째에 자동 취소)
        service.applyNewHolidays(newHolidays);
        HolidayImpactService.ImpactSummary second = service.applyNewHolidays(newHolidays);

        // then: 두 번째는 조정 0건, 사용 0일 그대로(음수가 되지 않음)
        assertThat(second.adjustedRequests()).isZero();
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
    }

    // 새 공휴일 날짜가 기간에 없는 휴가는 바꾸지 않는다.
    @Test
    @DisplayName("새 공휴일이 기간에 없는 휴가는 건드리지 않는다")
    void ignoresLeaveWithoutNewHolidayInPeriod() {
        // given: 화~수 2일 승인된 연차
        LeaveRequest request = approvedLeave(annual, MON.plusDays(1), MON.plusDays(2), "2", "2");
        balance.addUsed(new BigDecimal("2"));

        // when: 월요일이 공휴일로 추가됨
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(newHolidays);

        // then: 조정 0건, 2일·사용 2일 그대로
        assertThat(summary.adjustedRequests()).isZero();
        assertThat(request.getDays()).isEqualByComparingTo("2");
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
    }

    // 자동 조정은 사람이 한 일이 아니므로 이벤트 로그에 "SYSTEM" 이름으로 건마다 남긴다.
    @Test
    @DisplayName("조정된 건마다 시스템 이름으로 감사 로그를 남긴다")
    void auditsEachAdjustmentAsSystem() {
        // given: 월~수 3일 승인된 연차
        approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("3"));

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 행위자 없음, 이름 SYSTEM, HOLIDAY_ADJUST 감사 기록 한 건
        verify(auditService).record(eq(null), eq("SYSTEM"), eq("HOLIDAY_ADJUST"), eq("leave_request"),
                eq(null), anyString(), eq(true));
    }

    // 병가 승인 때 남은 연차(1일 미만)를 소멸시킨 기록이 있으면, 자동 취소 때 그 소멸도 되돌려야 한다(정책 4장·7장).
    @Test
    @DisplayName("병가가 공휴일로 자동 취소되면 승인 때 소멸시킨 연차도 되돌린다")
    void autoCancelledSickLeaveRestoresForfeitedAnnualLeave() {
        // given: 월요일 하루 승인된 병가, 승인 때 연차 0.5일을 소멸시킨 기록
        LeaveRequest request = approvedLeave(sick, MON, MON, "1", "0");
        balance.forfeit(new BigDecimal("0.5"));
        request.recordForfeit(new BigDecimal("0.5"));

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 자동 취소, 잔액의 소멸 0일로 되돌림, 휴가의 소멸 기록도 0
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(balance.getExpired()).isEqualByComparingTo("0");
        assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
    }

    // 시간차는 다시 계산할 때 저장된 일수에서 시간 수(0.375일 → 3시간)를 되살려 계산한다(시간 수 없이 계산하면 예외).
    // 시간차는 하루짜리라 그날이 공휴일 표에 들면 자동 취소로 가므로, 아래 반차 경조사 테스트처럼 새 공휴일로 들어왔지만
    // 공휴일 표에는 없어 근무일로 남은 날로 다시 계산 경로를 태운다.
    @Test
    @DisplayName("시간차는 다시 계산해도 시간 수를 유지한다")
    void hourlyLeaveKeepsHoursOnRecalculation() {
        // given: 화요일 3시간 승인된 시간차(0.375일 차감)
        LeaveType hourly = new LeaveType("HOURLY", "시간차", new BigDecimal("0.125"), true,
                com.company.leave.leave.domain.DayPortion.HOURLY, true, false, "#000", 3);
        LeaveRequest request = approvedLeave(hourly, MON.plusDays(1), MON.plusDays(1), "0.375", "0.375");
        balance.addUsed(new BigDecimal("0.375"));

        // when: 화요일이 새 공휴일로 들어왔지만 공휴일 표에는 없어 근무일로 남은 채 다시 계산 — 3시간(0.375일) 그대로여야 한다
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(Map.of(MON.plusDays(1), "임시"));

        // then: 조정 0건, 일수·차감 0.375일 그대로, 잔액 사용 그대로, 알림 없음
        assertThat(summary.adjustedRequests()).isZero();
        assertThat(request.getDays()).isEqualByComparingTo("0.375");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("0.375");
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(balance.getUsed()).isEqualByComparingTo("0.375");
        verifyNoInteractions(notificationService);
    }

    // 경조사처럼 종일 종류를 반차로 신청한 휴가는 다시 계산할 때 종류(종일)가 아니라 신청 단위(반차)로 계산해야 한다.
    @Test
    @DisplayName("종일 종류를 반차로 신청한 휴가는 다시 계산해도 반일을 유지한다")
    void fullDayTypeAppliedAsHalfKeepsHalfOnRecalculation() {
        // given: 화요일 오전 반차로 신청해 승인된 경조사 휴가(0.5일, 연차 차감 없음)
        LeaveType condolence = new LeaveType("CONDOLENCE", "경조사 휴가", new BigDecimal("0.0"), true, false, false, "#000", 4);
        LeaveRequest request = approvedLeave(condolence, MON.plusDays(1), MON.plusDays(1), "0.5", "0");
        request.markHalfDay(com.company.leave.leave.domain.HalfDayPart.AM);

        // when: 화요일이 새 공휴일로 들어왔지만 공휴일 표에는 없어 근무일로 남은 채 다시 계산 — 0.5일 그대로, 1일로 바뀌지 않아야 한다
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(Map.of(MON.plusDays(1), "임시"));

        // then: 조정 0건, 0.5일 그대로
        assertThat(summary.adjustedRequests()).isZero();
        assertThat(request.getDays()).isEqualByComparingTo("0.5");
    }

    // 취소 요청 중인 휴가는 아직 차감된 상태라 승인 건처럼 줄어든 만큼 돌려준다(취소 요청 상태는 유지).
    @Test
    @DisplayName("취소 요청 중인 휴가도 승인 건처럼 잔액을 돌려준다")
    void cancelRequestedLeaveIsRefundedLikeApproved() {
        // given: 월~수 3일 승인 뒤 취소 요청 중
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        request.requestCancel("개인 사정");
        balance.addUsed(new BigDecimal("3"));

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 취소 요청 상태 그대로, 차감 2일, 사용 2일(1일 환원)
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
        assertThat(request.getDeductedDays()).isEqualByComparingTo("2");
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
    }

    // 한 휴가에 새 공휴일이 여러 날 걸려도 한 번에 다시 계산하고 알림도 한 번만 보낸다.
    @Test
    @DisplayName("한 휴가에 새 공휴일이 여러 날 걸리면 한 번에 모두 반영한다")
    void appliesSeveralNewHolidaysInOneLeaveAtOnce() {
        // given: 월·수가 공휴일(공휴일 표에도 둘 다 저장), 월~금 5일 승인된 연차
        LocalDate wed = MON.plusDays(2);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new Holiday(MON, "대체공휴일(노동절)"), new Holiday(wed, "어린이날")));
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(4), "5", "5");
        balance.addUsed(new BigDecimal("5"));

        // when: 월·수 두 날이 새 공휴일로 들어옴
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(
                Map.of(MON, "대체공휴일(노동절)", wed, "어린이날"));

        // then: 3일로 줄고 사용 3일(2일 환원), 조정 1건, 알림 한 번
        assertThat(request.getDays()).isEqualByComparingTo("3");
        assertThat(balance.getUsed()).isEqualByComparingTo("3");
        assertThat(summary.adjustedRequests()).isEqualTo(1);
        assertThat(summary.restoredDays()).isEqualByComparingTo("2");
        verify(notificationService, times(1)).notify(any(), anyString(), anyString(), anyString(), anyString());
    }

    // 조회는 영향받을 수 있는 상태(대기·승인·취소 요청)만, 새 공휴일 중 가장 이른 날~늦은 날 범위로 한다.
    @Test
    @DisplayName("대기 승인 취소요청 상태만 새 공휴일 기간으로 조회한다")
    void queriesOnlyPendingApprovedCancelRequestedInHolidayRange() {
        // given: 순서 없이 넘긴 새 공휴일 수(어린이날)·월(대체공휴일)
        LocalDate wed = MON.plusDays(2);

        // when: 공휴일 반영 실행
        service.applyNewHolidays(Map.of(wed, "어린이날", MON, "대체공휴일(노동절)"));

        // then: 대기·승인·취소 요청 상태로 월~수 범위만 조회
        verify(requestRepository).findByStatusInOverlapping(
                EnumSet.of(LeaveRequestStatus.PENDING,
                        LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED),
                MON, wed);
    }

    // 새 공휴일이 없으면(동기화 결과 변화 없음) 신청을 조회하거나 알림·감사 기록을 남기지 않는다.
    @Test
    @DisplayName("새 공휴일이 없으면 아무것도 조회하지 않는다")
    void queriesNothingWithoutNewHolidays() {
        // when & then: 빈 목록으로 실행하면 조정 0건, 저장소·알림·감사 모두 손대지 않음
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(Map.of());

        assertThat(summary.adjustedRequests()).isZero();
        verifyNoInteractions(requestRepository, notificationService, auditService);
    }

    // 감사 로그는 별도 트랜잭션이라, 공휴일 저장·조정이 실제로 커밋된 뒤에만 남겨야 한다(롤백되면 남지 않게).
    @Test
    @DisplayName("트랜잭션 안에서는 감사 로그를 커밋 뒤에만 남긴다")
    void auditsOnlyAfterCommitInsideTransaction() {
        // given: 월~수 3일 승인된 연차, 공휴일 동기화 트랜잭션이 열려 있음
        approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("3"));
        TransactionSynchronizationManager.initSynchronization();
        try {
            // when: 트랜잭션 안에서 공휴일 반영 — 아직 감사 기록 없음
            service.applyNewHolidays(newHolidays);
            verifyNoInteractions(auditService);

            // when: 커밋됨
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            // then: 그때 SYSTEM 감사 기록이 남음
            verify(auditService).record(eq(null), eq("SYSTEM"), eq("HOLIDAY_ADJUST"), eq("leave_request"),
                    eq(null), anyString(), eq(true));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // --- 승인 뒤 휴가 종류 설정이 바뀐 경우(2026-10-21 오류 분석 H3) ---

    // 오류 분석 H3: 승인 뒤 종류의 하루당 차감을 바꾸면 재계산이 새 설정으로 차감을 늘려, 나중에 취소할 때 뺀 것보다 많이 돌려줬다.
    @Test
    @DisplayName("승인 뒤 종류의 하루당 차감이 바뀌어도 재계산은 신청 때 차감으로 해서 취소 환원이 뺀 양을 넘지 않는다")
    void recalculatesWithRequestTimeDeductionSoRefundNeverExceedsCharge() {
        // given: 월~금 5일 승인(5일 차감) → 관리자가 일당 차감 1 → 2로 바꿈 → 그 뒤 월요일이 공휴일이 됨
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(4), "5", "5");
        balance.addUsed(new BigDecimal("5"));
        ReflectionTestUtils.setField(annual, "deductDays", new BigDecimal("2.0"));

        // when: 월요일이 공휴일로 추가됨
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(newHolidays);

        // then: 4일·차감 4일(신청 때 하루 1일 기준), 1일 환원, 사용 4일
        assertThat(request.getDays()).isEqualByComparingTo("4");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("4"); // 지금 설정(2)이면 8일이 됐다
        assertThat(summary.restoredDays()).isEqualByComparingTo("1");
        assertThat(balance.getUsed()).isEqualByComparingTo("4");

        // when: 그 휴가를 나중에 취소
        LeaveCharges.restore(balanceService, request); // 나중에 취소

        // then: 사용 0 — 뺀 5일 = 공휴일 환원 1일 + 취소 환원 4일
        assertThat(balance.getUsed()).isZero(); // 뺀 5일 = 공휴일 환원 1일 + 취소 환원 4일
    }

    // 오류 분석 H3: 승인 뒤 종류를 "연차와 무관"으로 바꾸면 재계산 차감이 0이 돼 3일을 모두 돌려줬다. 하루치만 돌려줘야 한다.
    @Test
    @DisplayName("승인 뒤 종류가 연차와 무관으로 바뀌어도 공휴일 재계산은 하루치만 돌려준다")
    void typeChangedToNonDeductAfterApprovalStillRefundsOnlyOneDay() {
        // given: 월~수 3일 승인된 연차(3일 차감), 그 뒤 종류를 연차 차감 안 함으로 바꿈
        LeaveRequest request = approvedLeave(annual, MON, MON.plusDays(2), "3", "3");
        balance.addUsed(new BigDecimal("3"));
        ReflectionTestUtils.setField(annual, "annualDeductionMode",
                com.company.leave.leave.domain.AnnualDeductionMode.NONE);

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 차감 2일, 사용 2일(1일만 환원)
        assertThat(request.getDeductedDays()).isEqualByComparingTo("2"); // 지금 설정(차감 안 함)이면 0이 돼 3일 모두 돌려줬다
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
    }

    // --- 테스트 데이터 ---
    // 직원 1(홍길동)의 2027년 기간 결재 대기 휴가를 만들어 신청 목록에 넣는다
    private LeaveRequest leaveRequest(LeaveType type, LocalDate start, LocalDate end, String days, String deducted) {
        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        LeaveRequest request = new LeaveRequest(employee, type, start, end,
                new BigDecimal(days), new BigDecimal(deducted), 2027, "사유");
        ReflectionTestUtils.setField(request, "id", (long) (requests.size() + 100));
        requests.add(request);
        return request;
    }

    // 위 휴가를 승인 상태로 만든다(잔액 사용은 테스트에서 따로 넣는다)
    private LeaveRequest approvedLeave(LeaveType type, LocalDate start, LocalDate end, String days, String deducted) {
        LeaveRequest request = leaveRequest(type, start, end, days, deducted);
        request.approve(request.getEmployee(), Instant.now());
        return request;
    }
}
