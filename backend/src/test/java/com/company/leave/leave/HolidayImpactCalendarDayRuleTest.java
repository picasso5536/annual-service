package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.SpecialRuleDayBasis;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 공휴일이 새로 생겨도 달력일 기준 경조사 규정으로 낸 휴가는 다시 계산하지 않는다.
 * 기준: 2027-05-03(월)~05-07(금) 경조사, 월요일이 대체공휴일로 추가된다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 4장 "경조사·공가 규정"(달력일 기준은 주말·공휴일 포함, 2026-10-23)과
 * 10장 "새 공휴일이 들어오면 … 자동으로 다시 계산". 근무일 기준 휴가의 재계산은 HolidayImpactServiceTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 추가: 달력일 기준 경조사 휴가는 그대로")
class HolidayImpactCalendarDayRuleTest {

    private static final LocalDate MON = LocalDate.of(2027, 5, 3);
    private static final LocalDate FRI = LocalDate.of(2027, 5, 7);
    private static final Map<LocalDate, String> newHolidays = Map.of(MON, "대체공휴일(노동절)");

    @Mock private LeaveRequestRepository requestRepository;
    @Mock private HolidayRepository holidayRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private CalendarEventRepository calendarEventRepository;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;
    @Mock private PolicyService policyService;

    private HolidayImpactService service;
    private final LeaveType condolence = new LeaveType("CONDOLENCE", "경조사 휴가", new BigDecimal("0.0"), true, false, false,
            "#000", 5);

    // 공통 준비: 실제 일수 계산기, 공휴일 표에는 새 공휴일(월)이 이미 저장돼 있다
    @BeforeEach
    void setUp() {
        service = new HolidayImpactService(requestRepository, holidayRepository, new WorkdayCalculator(),
                balanceService, calendarEventRepository, notificationService, auditService, policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()));
        lenient().when(policyService.getActivePolicy()).thenReturn(LeavePolicy.createDefault());
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new Holiday(MON, "대체공휴일(노동절)")));
    }

    // 달력일 기준은 공휴일도 일수에 넣었으므로 공휴일이 생겨도 5일 그대로, 알림도 없다.
    @Test
    @DisplayName("달력일 기준 경조사 휴가는 공휴일이 생겨도 일수가 그대로다")
    void calendarDayCondolenceKeepsDaysOnNewHoliday() {
        // given: 부모상(달력일 기준)으로 월~금 5일 승인된 경조사
        LeaveRequest request = approvedCondolence(MON, FRI, "5", SpecialRuleDayBasis.CALENDAR_DAYS);

        // when: 월요일이 공휴일로 추가됨
        HolidayImpactService.ImpactSummary summary = service.applyNewHolidays(newHolidays);

        // then: 5일 그대로, 조정 0건, 알림 없음
        assertThat(request.getDays()).isEqualByComparingTo("5");
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(summary.adjustedRequests()).isZero();
        verifyNoInteractions(notificationService);
    }

    // 하루짜리 달력일 기준 휴가도 공휴일이 됐다고 자동 취소하지 않는다(규정 사용 기록이 남아야 한다).
    @Test
    @DisplayName("하루짜리 달력일 기준 휴가도 공휴일이 돼도 자동 취소하지 않는다")
    void oneDayCalendarDayLeaveIsNotAutoCancelled() {
        // given: 월요일 하루 달력일 기준 경조사
        LeaveRequest request = approvedCondolence(MON, MON, "1", SpecialRuleDayBasis.CALENDAR_DAYS);

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 승인 상태 그대로, 캘린더 일정도 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verifyNoInteractions(calendarEventRepository);
    }

    // 대조군: 같은 휴가가 근무일 기준이면 예전처럼 공휴일만큼 줄어든다.
    @Test
    @DisplayName("근무일 기준 경조사 휴가는 예전처럼 공휴일만큼 줄어든다")
    void workdayCondolenceShrinksByHolidaysAsBefore() {
        // given: 본인 결혼(근무일 기준)으로 월~금 5일 승인된 경조사
        LeaveRequest request = approvedCondolence(MON, FRI, "5", SpecialRuleDayBasis.WORKDAYS);

        // when: 월요일이 공휴일로 추가됨
        service.applyNewHolidays(newHolidays);

        // then: 4일
        assertThat(request.getDays()).isEqualByComparingTo("4");
    }

    // --- 테스트 데이터 ---
    // 직원 1(홍길동)의 승인된 경조사(연차 차감 없음)를 만들고 저장소가 돌려주게 한다
    private LeaveRequest approvedCondolence(LocalDate start, LocalDate end, String days, SpecialRuleDayBasis basis) {
        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        LeaveRequest request = new LeaveRequest(employee, condolence, start, end, new BigDecimal(days), BigDecimal.ZERO,
                2027, "사유");
        ReflectionTestUtils.setField(request, "id", 100L);
        request.attachSpecialRule(1L, "부모상", new BigDecimal("5"), basis);
        request.approve(employee, Instant.now());
        lenient().when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of(request));
        return request;
    }
}
