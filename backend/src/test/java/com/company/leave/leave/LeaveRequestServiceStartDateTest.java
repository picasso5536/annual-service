package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 신청 시작일 규칙: 시작일은 근무일이어야 한다(반차 포함).
 * 평일이 하루라도 끼면 기간 중간·끝의 주말·공휴일은 허용하고 차감에서만 뺀다.
 * 기준 주: 2027-04-30(금), 05-01(토), 05-02(일), 05-03(월, 대체공휴일), 05-04(화), 05-05(수, 어린이날).
 * 일수 계산은 실제 WorkdayCalculator 를 쓴다.
 *
 * <p>규칙 출처: policy-overview 5장 "기본"(기간 안에 근무일이 하루는 있어야 함)과 commit f7ba0cf.
 * 그 전에는 반차가 날짜와 상관없이 0.5일로 계산돼 토·일·공휴일 반차가 접수되고 0.5일이 빠졌다.
 * 거부될 때 오류는 LEAVE_INVALID_PERIOD, 문구는 "시작일이 주말 또는 공휴일입니다. 근무일부터 신청해 주세요."
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 신청 시작일 규칙")
class LeaveRequestServiceStartDateTest {

    private static final LocalDate FRI = LocalDate.of(2027, 4, 30);
    private static final LocalDate SAT = LocalDate.of(2027, 5, 1);
    private static final LocalDate SUN = LocalDate.of(2027, 5, 2);
    private static final LocalDate HOLIDAY_MON = LocalDate.of(2027, 5, 3);
    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    private static final LocalDate HOLIDAY_WED = LocalDate.of(2027, 5, 5);

    private static final long ANNUAL_ID = 1L;
    private static final long HALF_ID = 2L;

    @Mock
    private LeaveRequestRepository requestRepository;
    @Mock
    private LeaveTypeService leaveTypeService;
    @Mock
    private EmployeeService employeeService;
    @Mock
    private LeaveBalanceService balanceService;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private PolicyService policyService;
    @Mock
    private LeaveAccrualCalculator accrualCalculator;
    @Mock
    private CalendarEventRepository calendarEventRepository;
    @Mock
    private NotificationService notificationService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock
    private LeavePolicy policy;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);

    // 입사일 없는 10번 직원, 연차·오전 반차 종류, 05-03·05-05 공휴일. 잔액·사용 통제는 모두 통과하게 둔다.
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(annual);
        lenient().when(leaveTypeService.getEntity(HALF_ID)).thenReturn(morningHalf);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(0);
            LocalDate to = inv.getArgument(1);
            return List.of(new Holiday(HOLIDAY_MON, "대체공휴일(노동절)"), new Holiday(HOLIDAY_WED, "어린이날"))
                    .stream().filter(h -> !h.getDate().isBefore(from) && !h.getDate().isAfter(to)).toList();
        });
        // 사용 정책은 모두 통과(잔액 부족 허용, 제한 없음)
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다(상한 검사는 LeaveRequestServiceNegativeLimitTest)
        lenient().when(policy.getNegativeLimitDays()).thenReturn(new BigDecimal("1000"));
        lenient().when(policy.isNextPeriodReservationEnabled()).thenReturn(true);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenReturn(new LeaveBalance(10L, 2027));
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
    }

    // --- 거부 ---

    // 예전 버그: 토요일 반차가 접수되고 0.5일이 빠졌다(commit f7ba0cf).
    @Test
    @DisplayName("토요일 반차는 신청할 수 없다")
    void rejectsSaturdayHalfDay() {
        // when & then: 2027-05-01(토) 오전 반차는 시작일 오류, 저장 안 됨
        assertStartDateRejected(HALF_ID, SAT, SAT);
    }

    // 반차는 하루뿐이라 그날이 공휴일이면 근무일이 없다.
    @Test
    @DisplayName("공휴일 반차는 신청할 수 없다")
    void rejectsHolidayHalfDay() {
        // when & then: 2027-05-05(수, 어린이날) 오전 반차는 시작일 오류
        assertStartDateRejected(HALF_ID, HOLIDAY_WED, HOLIDAY_WED);
    }

    // 기간 안에 근무일이 있어도 시작일 자체는 근무일이어야 한다(주말부터 잡는 신청 방지).
    @Test
    @DisplayName("뒤에 평일이 있어도 토요일에 시작하면 신청할 수 없다")
    void rejectsSaturdayStartEvenWithWeekdaysAfter() {
        // when & then: 토(05-01) ~ 화(05-04) 연차는 시작일 오류
        assertStartDateRejected(ANNUAL_ID, SAT, TUE);
    }

    // 토요일과 같은 규칙을 일요일에도 적용하는지
    @Test
    @DisplayName("뒤에 평일이 있어도 일요일에 시작하면 신청할 수 없다")
    void rejectsSundayStartEvenWithWeekdaysAfter() {
        // when & then: 일(05-02) ~ 화(05-04) 연차는 시작일 오류
        assertStartDateRejected(ANNUAL_ID, SUN, TUE);
    }

    // 평일이지만 공휴일인 날(대체공휴일)도 시작일이 될 수 없다. 요일만 보면 놓치기 쉽다.
    @Test
    @DisplayName("뒤에 평일이 있어도 공휴일에 시작하면 신청할 수 없다")
    void rejectsHolidayStartEvenWithWeekdaysAfter() {
        // when & then: 월(05-03, 대체공휴일) ~ 화(05-04) 연차는 시작일 오류
        assertStartDateRejected(ANNUAL_ID, HOLIDAY_MON, TUE);
    }

    // --- 허용 ---

    // 평일에 시작하면 중간의 주말·공휴일은 막지 않고 차감에서만 뺀다.
    @Test
    @DisplayName("평일에 시작하면 중간의 주말과 공휴일을 끼고 한 번에 신청할 수 있다")
    void weekdayStartCanSpanWeekendsAndHolidaysInOneRequest() {
        // when: 금(04-30) ~ 화(05-04) 연차 신청
        LeaveRequest saved = apply(ANNUAL_ID, FRI, TUE);

        // then: 금·화만 근무일(토·일·월 대체공휴일 제외)이라 2일, 차감도 2일
        assertThat(saved.getDays()).isEqualByComparingTo("2");
        assertThat(saved.getDeductedDays()).isEqualByComparingTo("2");
    }

    // 끝나는 날은 근무일이 아니어도 된다(시작일만 검사).
    @Test
    @DisplayName("평일에 시작하면 주말이나 공휴일로 끝나도 신청할 수 있다")
    void weekdayStartCanEndOnWeekendOrHoliday() {
        // when & then: 금 ~ 일은 금요일 1일, 화 ~ 수(어린이날)는 화요일 1일
        assertThat(apply(ANNUAL_ID, FRI, SUN).getDays()).isEqualByComparingTo("1");
        assertThat(apply(ANNUAL_ID, TUE, HOLIDAY_WED).getDays()).isEqualByComparingTo("1");
    }

    // 근무일 검사를 넣으면서 반차 0.5일 계산이 깨지지 않았는지
    @Test
    @DisplayName("평일 반차는 0 5일로 신청된다")
    void weekdayHalfDayIsHalfADay() {
        // when: 화(05-04) 오전 반차 신청
        LeaveRequest saved = apply(HALF_ID, TUE, TUE);

        // then: 0.5일, 차감도 0.5일
        assertThat(saved.getDays()).isEqualByComparingTo("0.5");
        assertThat(saved.getDeductedDays()).isEqualByComparingTo("0.5");
    }

    // --- helpers ---

    // 신청이 시작일 오류(LEAVE_INVALID_PERIOD, 문구에 "시작일")로 거부되고 저장되지 않았는지 확인
    private void assertStartDateRejected(long typeId, LocalDate start, LocalDate end) {
        assertThatThrownBy(() -> service.create(10L, new LeaveRequestDtos.Create(typeId, start, end, "사유")))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                    assertThat(ex.getMessage()).contains("시작일");
                });
        verify(requestRepository, never()).save(any());
    }

    // 10번 직원으로 신청하고, 마지막으로 저장된 신청을 돌려준다
    private LeaveRequest apply(long typeId, LocalDate start, LocalDate end) {
        service.create(10L, new LeaveRequestDtos.Create(typeId, start, end, "사유"));
        ArgumentCaptor<LeaveRequest> captor = ArgumentCaptor.forClass(LeaveRequest.class);
        verify(requestRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }
}
