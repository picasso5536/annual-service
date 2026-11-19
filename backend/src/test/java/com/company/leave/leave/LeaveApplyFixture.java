package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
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
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 병가·경조사·공가·부분 휴가·사용 통제 테스트가 함께 쓰는 준비: 직원, 휴가 종류, 정책(모든 단위 허용, 당겨쓰기 넉넉히),
 * 잔액 하나, 저장 때 id 부여, 같은 날 기존 신청을 만드는 도우미.
 * 기준일 2027-05-04(화). 공휴일 없음. 일수 계산은 실제 WorkdayCalculator.
 * <p>테스트 클래스가 아니다(실행되는 테스트 없음). 원래 LeaveRequestServiceSickAndPartialTest 한 파일에 있던 것을 기능별로 나누며 뺐다.
 */
@ExtendWith(MockitoExtension.class)
abstract class LeaveApplyFixture {

    static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    static final long EMP = 10L;
    static final long ADMIN = 1L;

    @Mock
    LeaveRequestRepository requestRepository;
    @Mock
    LeaveTypeService leaveTypeService;
    @Mock
    EmployeeService employeeService;
    @Mock
    LeaveBalanceService balanceService;
    @Mock
    HolidayRepository holidayRepository;
    @Mock
    PolicyService policyService;
    @Mock
    LeaveAccrualCalculator accrualCalculator;
    @Mock
    CalendarEventRepository calendarEventRepository;
    @Mock
    NotificationService notificationService;
    @Mock
    DepartmentRepository departmentRepository;
    @Mock
    BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock
    LeavePolicy policy;
    @Mock
    ApplicationEventPublisher eventPublisher;
    /** 확정된 휴직 조회. 따로 정하지 않으면 아무도 휴직 중이 아니다 */
    @Mock
    LeaveOfAbsenceRepository absenceRepository;

    LeaveRequestService service;
    final LeaveBalance balance = new LeaveBalance(EMP, 2027);
    final Map<Long, LeaveRequest> saved = new HashMap<>();
    Employee employee;

    // LeaveType(code, name, deductDays, paid, portion, deductFromAnnual, requiresAnnualExhausted, color, sort)
    final LeaveType annual = leaveType(1L, "ANNUAL", "연차", "1.0", DayPortion.FULL, true, false);
    final LeaveType morningHalf = leaveType(2L, "HALF_AM", "오전 반차", "0.5", DayPortion.HALF, true, false);
    final LeaveType afternoonHalf = leaveType(3L, "HALF_PM", "오후 반차", "0.5", DayPortion.HALF, true, false);
    final LeaveType otherHalf = leaveType(8L, "HALF_ETC", "반차(기타)", "0.5", DayPortion.HALF, true, false);
    final LeaveType hourly = leaveType(4L, "HOURLY", "시간차", "0.125", DayPortion.HOURLY, true, false);
    // 공가는 경조사처럼 연차와 무관(차감·소진 조건 없음) → 연차 사용 금지 기간에도 신청 가능(V29). 병가는 불가
    final LeaveType condolence = leaveType(5L, "CONDOLENCE", "경조사 휴가", "0.0", DayPortion.FULL, false, false);
    final LeaveType sick = leaveType(6L, "SICK", "병가", "0.0", DayPortion.FULL, false, true);
    final LeaveType publicDuty = leaveType(7L, "OFFICIAL", "공가", "0.0", DayPortion.FULL, false, false);

    // 공통 준비: 직원 홍길동(10)·인사관리자(1), 휴가 종류 조회, 정책(모든 단위 허용, 당겨쓰기 넉넉히), 잔액 하나, 저장 때 id 부여
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class),
                new AbsenceStatusLookup(absenceRepository, TestClock.CLOCK), TestClock.CLOCK);

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", EMP);
        Employee admin = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(admin, "id", ADMIN);
        lenient().when(employeeService.getEntity(EMP)).thenReturn(employee);
        lenient().when(employeeService.getEntity(ADMIN)).thenReturn(admin);
        for (LeaveType t : List.of(annual, morningHalf, afternoonHalf, otherHalf, hourly, condolence, sick, publicDuty)) {
            lenient().when(leaveTypeService.getEntity(t.getId())).thenReturn(t);
        }
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다(상한 검사는 LeaveRequestServiceNegativeLimitTest)
        lenient().when(policy.getNegativeLimitDays()).thenReturn(new BigDecimal("1000"));
        lenient().when(policy.isNextPeriodReservationEnabled()).thenReturn(true);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenReturn(balance);
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt()))
                .thenAnswer(inv -> balance.remaining());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 500L + saved.size());
            saved.put(r.getId(), r);
            return r;
        });
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(saved.get(inv.<Long>getArgument(0))));
    }

    // 휴가 종류(id 고정): 단위, 연차 차감 여부, 연차 소진 후 사용 여부를 정한다
    static LeaveType leaveType(long id, String code, String name, String deduct, DayPortion portion,
                                boolean deductFromAnnual, boolean requiresAnnualExhausted) {
        LeaveType type = new LeaveType(code, name, new BigDecimal(deduct), true, portion, deductFromAnnual,
                requiresAnnualExhausted, "#000", 1);
        ReflectionTestUtils.setField(type, "id", id);
        return type;
    }

    /** 승인 기준 잔여 연차를 맞춘다(부여 = 잔여, 사용·소멸 0 기준에서 현재 소멸분은 유지). */
    void setRemaining(double remaining) {
        balance.setGranted(BigDecimal.valueOf(remaining).add(balance.getUsed()).add(balance.getExpired()));
    }

    /** TUE 하루짜리 승인 휴가를 취소 요청 중으로 만들어 겹침 조회에 걸리게 한다. */
    void existingCancelRequested(LeaveType type, BigDecimal days) {
        LeaveRequest r = new LeaveRequest(employee, type, TUE, TUE, days, days, 2027, "기존");
        r.approve(employee, TestClock.CLOCK.instant());
        r.requestCancel("일정 변경");
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(r));
    }

    // 직원이 05-04 하루를 신청(시간차 시간)하고 저장된 신청을 돌려준다. 시간차는 09:00 부터
    LeaveRequest request(LeaveType type, Integer hours) {
        LocalTime start = type.getPortion() == DayPortion.HOURLY ? LocalTime.of(9, 0) : null;
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(type.getId(), TUE, TUE, "사유", hours, null, null, start));
        return saved.get(response.id());
    }

    // 직원이 05-04 에 시작 시각을 정해 시간차를 신청한다
    LeaveRequest hourlyRequest(int hours, LocalTime start) {
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(hourly.getId(), TUE, TUE, "사유", hours, null, null, start));
        return saved.get(response.id());
    }

    /** 같은 날(TUE) 대기 중인 시각이 있는 시간차. */
    void existingHourly(LocalTime start, LocalTime end) {
        int hours = end.getHour() - start.getHour();
        BigDecimal days = new BigDecimal("0.125").multiply(BigDecimal.valueOf(hours));
        LeaveRequest existing = new LeaveRequest(employee, hourly, TUE, TUE, days, days, 2027, "기존");
        existing.markTime(start, end);
        List<LeaveRequest> current = new java.util.ArrayList<>(
                requestRepository.findActiveOverlapping(EMP, TUE, TUE));
        current.add(existing);
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(current);
    }

    /** 같은 날(TUE) 대기 중인 기존 신청. */
    void existingRequest(LeaveType type, String days) {
        LeaveRequest existing = new LeaveRequest(employee, type, TUE, TUE, new BigDecimal(days),
                new BigDecimal(days), 2027, "기존");
        List<LeaveRequest> current = new java.util.ArrayList<>(
                requestRepository.findActiveOverlapping(EMP, TUE, TUE));
        current.add(existing);
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(current);
    }
}
