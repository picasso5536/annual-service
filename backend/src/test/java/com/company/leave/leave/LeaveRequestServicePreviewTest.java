package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 신청 미리보기(eligibility 에 종료일까지 준 경우): 신청과 같은 계산으로 근무일·차감·신청 후 잔여를 알려 주고,
 * 규칙 위반이면 allowed=false 와 사유를 준다. 저장하지 않는다.
 * 기준 주: 2027-06-10(목), 06-11(금), 06-12(토), 06-13(일), 06-14(월). 공휴일 없음. 일수 계산은 실제 WorkdayCalculator.
 *
 * <p>미리보기와 실제 신청은 같은 검증 경로({@code plan})를 쓴다. 그래서 화면에서 "가능"이라 본 신청이 제출 때 막히거나
 * 숫자가 달라지면 안 된다(commit 62e7e9a). 사유 문구는 policy-overview 5장 신청 규칙을 따른다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 신청 미리보기")
class LeaveRequestServicePreviewTest {

    private static final LocalDate THU = LocalDate.of(2027, 6, 10);
    private static final LocalDate FRI = LocalDate.of(2027, 6, 11);
    private static final LocalDate SAT = LocalDate.of(2027, 6, 12);
    private static final LocalDate MON = LocalDate.of(2027, 6, 14);
    private static final long EMP = 10L;
    private static final long ADMIN = 1L;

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
    private final LeaveBalance balance = new LeaveBalance(EMP, 2027);
    private final Map<Long, LeaveRequest> saved = new HashMap<>();
    private Employee employee;

    private final LeaveType annual = leaveType(1L, "ANNUAL", "연차", "1.0", DayPortion.FULL, true, false);
    private final LeaveType halfDay = leaveType(2L, "HALF_AM", "오전 반차", "0.5", DayPortion.HALF, true, false);
    private final LeaveType sick = leaveType(6L, "SICK", "병가", "0.0", DayPortion.FULL, false, true);

    // 10번 직원(입사일 없음)과 1번 인사관리자, 연차·오전 반차·병가 종류. 2027 기간 잔여는 기본 15일, 결재 대기 0일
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

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", EMP);
        Employee admin = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(admin, "id", ADMIN);
        lenient().when(employeeService.getEntity(EMP)).thenReturn(employee);
        lenient().when(employeeService.getEntity(ADMIN)).thenReturn(admin);
        for (LeaveType t : List.of(annual, halfDay, sick)) {
            lenient().when(leaveTypeService.getEntity(t.getId())).thenReturn(t);
        }
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.allows(any())).thenReturn(true);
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
        setRemaining(15);
    }

    // 미리보기의 근무일·차감·결재 대기·신청 후 잔여가 실제 신청 결과와 같아야 한다(주말은 근무일에서 빠짐).
    @Test
    @DisplayName("주말이 낀 3일 기간의 근무일과 차감이 실제 신청 결과와 같다")
    void threeDaySpanWithWeekendMatchesSubmitWorkdaysAndDeduction() {
        // given: 잔여 15일, 2027 기간 결재 대기 1일
        when(requestRepository.sumPendingDeductedDays(EMP, 2027)).thenReturn(BigDecimal.ONE);

        // when: 목(06-10) ~ 토(06-12) 연차 미리보기
        LeaveRequestDtos.Eligibility preview = preview(annual, THU, SAT, null);

        // then: 신청 가능, 근무일 2일(목·금), 차감 2일, 대기 1일, 신청 후 잔여 15 − 1 − 2 = 12일, 저장은 안 함
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.workdays()).isEqualTo(2);
        assertThat(preview.deduction()).isEqualByComparingTo("2");
        assertThat(preview.pendingDays()).isEqualByComparingTo("1");
        assertThat(preview.remainingAfter()).isEqualByComparingTo("12");
        verify(requestRepository, never()).save(any());

        // when: 같은 기간 실제 신청
        LeaveRequest created = request(annual, THU, SAT);
        // then: 저장된 일수·차감이 미리보기와 같음
        assertThat(created.getDays()).isEqualByComparingTo(BigDecimal.valueOf(preview.workdays()));
        assertThat(created.getDeductedDays()).isEqualByComparingTo(preview.deduction());
    }

    // 시작일 근무일 규칙(LeaveRequestServiceStartDateTest)이 미리보기에서도 같은 사유로 나와야 한다.
    @Test
    @DisplayName("시작일이 토요일이면 신청할 수 없다고 알려준다")
    void reportsIneligibleWhenStartIsSaturday() {
        // when: 토(06-12) ~ 월(06-14) 연차 미리보기
        LeaveRequestDtos.Eligibility preview = preview(annual, SAT, MON, null);

        // then: 불가, 사유에 "시작일", 근무일 수는 계산 전이라 없음, 저장 안 함
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("시작일");
        assertThat(preview.workdays()).isNull();
        verify(requestRepository, never()).save(any());
    }

    // 반차는 날짜 하나만 신청할 수 있다(policy-overview 5장 날짜 고르기).
    @Test
    @DisplayName("반차에 종료일을 시작일과 다르게 주면 하루만 신청할 수 있다고 알려준다")
    void reportsSingleDayOnlyWhenHalfDayEndDiffers() {
        // when: 목 ~ 금 이틀짜리 오전 반차 미리보기
        LeaveRequestDtos.Eligibility preview = preview(halfDay, THU, FRI, null);

        // then: 불가, 사유에 "하루만"
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("하루만");
    }

    // 종일 휴가는 대기·승인 중인 다른 휴가와 하루도 겹칠 수 없다(policy-overview 5장 기본).
    @Test
    @DisplayName("대기 중인 신청과 기간이 겹치면 신청할 수 없다고 알려준다")
    void reportsIneligibleWhenOverlappingPendingRequest() {
        // given: 금(06-11) 하루 연차가 이미 결재 대기 중
        LeaveRequest existing = new LeaveRequest(employee, annual, FRI, FRI, BigDecimal.ONE, BigDecimal.ONE, 2027, "기존");
        when(requestRepository.findActiveOverlapping(EMP, THU, FRI)).thenReturn(List.of(existing));

        // when: 목 ~ 금 연차 미리보기
        LeaveRequestDtos.Eligibility preview = preview(annual, THU, FRI, null);

        // then: 불가, 사유에 "겹칩니다"
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("겹칩니다");
    }

    // 정책에서 마이너스 연차를 허용하지 않으면(mock 기본값 false) 잔여보다 많이 신청할 수 없다.
    @Test
    @DisplayName("잔여 연차보다 많이 신청하면 부족하다고 알려준다")
    void reportsInsufficientWhenExceedingRemaining() {
        // given: 잔여 1일
        setRemaining(1);

        // when: 목 ~ 금 2일 연차 미리보기
        LeaveRequestDtos.Eligibility preview = preview(annual, THU, FRI, null);

        // then: 불가, 사유에 "잔여 연차가 부족"
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("잔여 연차가 부족");
    }

    // 병가는 남은 연차가 1일 미만일 때만 쓸 수 있고, 남은 연차는 소멸하지 않는다(policy-overview 5장 병가,
    // 2026-10-27 사용자 결정). 미리보기의 "신청 후 잔여"와 실제 승인 뒤 잔여가 같아야 한다.
    @Test
    @DisplayName("병가 미리보기의 신청 후 잔여가 실제 승인 뒤 잔여와 같다")
    void sickPreviewRemainingMatchesRemainingAfterApproval() {
        // given: 잔여 0.5일
        setRemaining(0.5);

        // when: 목 ~ 금 병가 미리보기
        LeaveRequestDtos.Eligibility preview = preview(sick, THU, FRI, null);

        // then: 가능, 연차 차감 0일, 신청 후 잔여 0.5일 그대로
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.deduction()).isEqualByComparingTo("0");
        assertThat(preview.remainingAfter()).isEqualByComparingTo("0.5");

        // when: 실제 신청, 인사관리자가 승인
        LeaveRequest created = request(sick, THU, FRI);
        service.approve(created.getId(), ADMIN);
        // then: 소멸 없음, 잔여가 미리보기와 같은 0.5일
        assertThat(created.getForfeitedDays()).isEqualByComparingTo("0");
        assertThat(balance.remaining()).isEqualByComparingTo(preview.remainingAfter());
    }

    // 종료일 없이 부르는 예전 호출(종류 선택 단계)은 날짜 규칙을 보지 않는다. 미리보기 도입으로 바뀌면 안 된다.
    @Test
    @DisplayName("종료일이 없으면 기존처럼 종류 조건만 보고 시작일은 검사하지 않는다")
    void withoutEndDateChecksTypeOnlyNotStartDate() {
        // when: 시작일만 토요일로 준 조회
        LeaveRequestDtos.Eligibility result = service.eligibility(EMP, annual.getId(), SAT);

        // then: 가능, 근무일 계산 없음
        assertThat(result.allowed()).isTrue();
        assertThat(result.workdays()).isNull();
    }

    // --- helpers ---

    // id 가 정해진 휴가 종류(유급). requiresAnnualExhausted = 연차를 다 써야 쓸 수 있는 종류(병가)
    private static LeaveType leaveType(long id, String code, String name, String deduct, DayPortion portion,
                                boolean deductFromAnnual, boolean requiresAnnualExhausted) {
        LeaveType type = new LeaveType(code, name, new BigDecimal(deduct), true, portion, deductFromAnnual,
                requiresAnnualExhausted, "#000", 1);
        ReflectionTestUtils.setField(type, "id", id);
        return type;
    }

    /** 승인 기준 잔여 연차를 맞춘다. */
    private void setRemaining(double remaining) {
        balance.setGranted(BigDecimal.valueOf(remaining).add(balance.getUsed()).add(balance.getExpired()));
    }

    // 10번 직원의 시작~종료일 미리보기(GET /leave-requests/eligibility 와 같은 호출)
    private LeaveRequestDtos.Eligibility preview(LeaveType type, LocalDate start, LocalDate end, Integer hours) {
        return service.eligibility(EMP, type.getId(), start, end, hours, null);
    }

    // 10번 직원의 실제 신청
    private LeaveRequest request(LeaveType type, LocalDate start, LocalDate end) {
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(type.getId(), start, end, "사유"));
        return saved.get(response.id());
    }
}
