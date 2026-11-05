package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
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
 * 입사일 기준 연차 기간과 휴가 신청·승인·취소(v2 "미래 차감 분리"와 같은 규칙).
 * 기산일(다음 입사 기념일)을 오늘부터 한 달 넘게 뒤의 월요일로 잡아, 기산일 앞 금요일 ~ 뒤 화요일 휴가는
 * 금요일 1일을 지금 기간에서, 월·화 2일을 다음 기간에서 뺀다. 입사 3년차라 다음 기간 예상 부여는 16일.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 1장(기산일)·3장(소멸·늦은 등록·당겨쓴 연차)·5장(신청 가능 범위·병가 조건),
 * docs/decisions/2026-10-20-leave-date-range.md(신청은 다음 기간 끝까지), docs/decisions/2026-10-13-negative-leave-repayment.md,
 * 보안 점검 L14(미리보기가 잔액 행을 만들지 않음), 2026-10-21 오류 분석 H2(지난 기간 늦은 등록)·H3(신청 뒤 종류 변경).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 신청과 연차 기간")
class LeaveRequestServicePeriodTest {

    // 연차 종류 id
    private static final long ANNUAL_ID = 1L;
    /** 다음 기산일(월요일). */
    private static final LocalDate ANCHOR_DATE = LocalDate.now(TestClock.CLOCK).plusDays(35).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate HIRE_DATE = ANCHOR_DATE.minusYears(3);
    /** 지금 기간: 1년 전 기념일에 시작. */
    private static final int CURRENT_PERIOD = ANCHOR_DATE.getYear() - 1;
    // 기산일 앞 금요일(지금 기간 마지막 근무일)과 기산일 다음 날 화요일(다음 기간)
    private static final LocalDate FRIDAY = ANCHOR_DATE.minusDays(3);
    private static final LocalDate TUESDAY = ANCHOR_DATE.plusDays(1);

    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveTypeService leaveTypeService;
    @Mock private EmployeeService employeeService;
    @Mock private LeaveBalanceService balanceService;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
    @Mock private CalendarEventRepository calendarEventRepository;
    @Mock private NotificationService notificationService;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;
    private final LeavePolicy policy = LeavePolicy.createDefault(); // 입사일 기준, 마이너스 연차 불가, 다음 기간 예약 허용
    private final Map<Integer, LeaveBalance> balances = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private Employee employee;
    private Employee hrAdmin;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    // 공통 준비: 3년차 직원 홍길동(10)과 인사관리자(11), 공휴일·팀장 없음, 결재 대기 0일, 저장한 신청과 잔액은 메모리에 보관,
    // 지금 기간 15일 부여(사용 0)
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

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(HIRE_DATE).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        hrAdmin = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .hireDate(LocalDate.of(2015, 1, 2)).role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hrAdmin, "id", 11L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(employeeService.getEntity(11L)).thenReturn(hrAdmin);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(annual);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenAnswer(inv ->
                balances.computeIfAbsent(inv.<Integer>getArgument(1), y -> new LeaveBalance(10L, y)));
        // 미리보기는 행을 만들지 않고 본다(없으면 빈 행과 같은 0)
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt())).thenAnswer(inv ->
                Optional.ofNullable(balances.get(inv.<Integer>getArgument(1)))
                        .orElseGet(() -> new LeaveBalance(10L, inv.<Integer>getArgument(1))).remaining());
        lenient().when(balanceService.find(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 1000L + requests.size());
            requests.put(r.getId(), r);
            return r;
        });
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));

        balance(CURRENT_PERIOD).setGranted(new BigDecimal("15"));
    }

    // 기산일을 걸친 한 건은 기간별로 나눠 뺀다: 지금 기간에 시작한 휴가라도 기산일부터의 날짜는 다음 기간 몫이다.
    @Test
    @DisplayName("기산일을 걸친 휴가는 기산일부터의 날짜를 다음 기간에서 뺀다")
    void leaveSpanningAnniversaryDeductsLaterDaysFromNextPeriod() {
        // when: 금~화(주말 빼고 3일) 연차 신청
        LeaveRequest saved = apply(FRIDAY, TUESDAY);

        // then: 지금 기간 휴가로 3일 차감, 그중 금요일 1일은 지금 기간, 월·화 2일은 다음 기간
        assertThat(saved.getAppliedYear()).isEqualTo(CURRENT_PERIOD);
        assertThat(saved.getDeductedDays()).isEqualByComparingTo("3");
        assertThat(saved.getCurrentPeriodDeductedDays()).isEqualByComparingTo("1");
        assertThat(saved.getNextPeriodDeductedDays()).isEqualByComparingTo("2");
    }

    // 나눠 뺀 휴가는 승인·취소 때도 기간마다 같은 몫을 빼고 돌려줘야 한다.
    @Test
    @DisplayName("승인하면 두 기간 잔액에서 나눠 빼고 취소하면 나눠 돌려준다")
    void approvalSplitsDeductionAcrossPeriodsAndCancelRestoresBoth() {
        // given: 금~화 3일 신청
        LeaveRequest saved = apply(FRIDAY, TUESDAY);

        // when: 인사관리자가 승인
        service.approve(saved.getId(), hrAdmin.getId());

        // then: 지금 기간 1일, 다음 기간 2일 사용
        assertThat(balance(CURRENT_PERIOD).getUsed()).isEqualByComparingTo("1");
        assertThat(balance(CURRENT_PERIOD + 1).getUsed()).isEqualByComparingTo("2");

        // when: 인사관리자가 취소
        service.cancel(saved.getId(), hrAdmin.getId(), "일정 변경");

        // then: 취소 상태, 두 기간 모두 사용 0으로 돌아옴
        assertThat(saved.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(balance(CURRENT_PERIOD).getUsed()).isZero();
        assertThat(balance(CURRENT_PERIOD + 1).getUsed()).isZero();
    }

    // 지금 기간을 다 써도 다음 기간 날짜는 그 기간 연차로 미리 신청할 수 있다(다음 기간 예약 기본 허용).
    @Test
    @DisplayName("지금 기간 잔여가 0이어도 다음 기간 날짜는 신청할 수 있다")
    void canApplyForNextPeriodDatesWithZeroCurrentBalance() {
        // given: 지금 기간 15일 모두 사용
        balance(CURRENT_PERIOD).addUsed(new BigDecimal("15"));

        // when: 기산일 다음 날(화) 하루 신청
        LeaveRequest saved = apply(TUESDAY, TUESDAY);

        // then: 다음 기간 휴가로 저장(전부 그 기간 몫이라 "다음 기간 몫"은 0)
        assertThat(saved.getAppliedYear()).isEqualTo(CURRENT_PERIOD + 1);
        assertThat(saved.getNextPeriodDeductedDays()).isZero();
    }

    // 병가는 남은 연차가 1일 미만일 때만: 다음 기간 날짜는 그 기간에 부여될 연차로 같은 조건을 본다(4f3b132, 정책 5장 병가).
    @Test
    @DisplayName("병가는 다음 기간 날짜여도 그 기간에 부여될 연차가 1일 이상이면 신청할 수 없다")
    void sickLeaveBlockedWhenNextPeriodGrantIsAtLeastOneDay() {
        // given: 연차 소진 후 사용(EXHAUST_FIRST) 병가 종류, 지금 기간 15일 모두 사용
        LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false,
                com.company.leave.leave.domain.DayPortion.FULL,
                com.company.leave.leave.domain.AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5);
        ReflectionTestUtils.setField(sick, "id", 6L);
        lenient().when(leaveTypeService.getEntity(6L)).thenReturn(sick);
        balance(CURRENT_PERIOD).addUsed(new BigDecimal("15")); // 지금 기간은 다 썼다

        // when & then: 지금 기간 날짜(금)는 잔여 0이라 신청된다
        LeaveRequestDtos.Response now = service.create(10L, new LeaveRequestDtos.Create(6L, FRIDAY, FRIDAY, "아픔"));
        assertThat(now.status()).isEqualTo(LeaveRequestStatus.PENDING);

        // when & then: 다음 기간 날짜는 그 기간에 부여될 연차(15일 이상)가 남아 있어 지금 기간과 똑같이 막는다
        assertThatThrownBy(() -> service.create(10L, new LeaveRequestDtos.Create(6L, TUESDAY.plusDays(1), TUESDAY.plusDays(1), "아픔")))
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED));
        // then: 확인하느라 다음 기간 잔액 행을 만들지 않음
        assertThat(balances).as("미래 기간 잔액 행을 만들지 않는다").doesNotContainKey(CURRENT_PERIOD + 1);
    }

    // 걸친 휴가도 지금 기간 몫(금요일 1일)은 지금 기간 잔여 안이어야 한다: 다음 기간 몫이 있다고 통과하면 안 된다.
    @Test
    @DisplayName("기산일을 걸친 휴가도 지금 기간 몫이 잔여를 넘으면 신청할 수 없다")
    void spanningLeaveBlockedWhenCurrentShareExceedsBalance() {
        // given: 지금 기간 15일 모두 사용
        balance(CURRENT_PERIOD).addUsed(new BigDecimal("15"));

        // when & then: 금~화 신청은 잔여 부족
        assertThatThrownBy(() -> apply(FRIDAY, TUESDAY))
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE));
    }

    // 다음 기간 예약은 그 기간의 예상 부여 일수(3년차 16일)까지만 된다.
    @Test
    @DisplayName("다음 기간 예약은 예상 부여 일수를 넘을 수 없다")
    void nextPeriodReservationCannotExceedExpectedGrant() {
        // given: 다음 기간 16일을 이미 예약
        balance(CURRENT_PERIOD + 1).addUsed(new BigDecimal("16")); // 입사 3년차 예상 부여 16일을 이미 예약

        // when & then: 하루 더 신청하면 잔여 부족, 안내에 "다음 연차 기간(기산일부터)"과 "예약 가능 0일"
        assertThatThrownBy(() -> apply(TUESDAY, TUESDAY))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                    assertThat(ex.getMessage()).contains("다음 연차 기간(" + ANCHOR_DATE + "부터)", "예약 가능 0일");
                });
    }

    // 당겨쓴 연차는 다음 기간이 시작되면 갚으므로, 다음 기간 예약 가능 일수도 그만큼 줄어야 한다(3a2a892, 정책 3장).
    @Test
    @DisplayName("지금 기간에 당겨쓴 연차가 있으면 다음 기간 예약 가능 일수도 그만큼 줄어든다")
    void borrowedCurrentLeaveReducesNextPeriodReservation() {
        // given: 지금 기간 잔여 -2(마이너스 허용을 켰다가 끈 경우 등) — 다음 기간이 시작되면 2일을 갚으므로 예상 16일 중 14일만. 이미 14일 예약
        balance(CURRENT_PERIOD).setGranted(new BigDecimal("15"));
        balance(CURRENT_PERIOD).addUsed(new BigDecimal("17"));
        balance(CURRENT_PERIOD + 1).addUsed(new BigDecimal("14"));

        // when & then: 하루 더 신청하면 "예약 가능 0일"로 잔여 부족
        assertThatThrownBy(() -> apply(TUESDAY, TUESDAY))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                    assertThat(ex.getMessage()).contains("예약 가능 0일");
                });
    }

    // 신청 범위 상한: 잔액은 지금·다음 두 기간만 관리하므로 다음 기간이 끝난 뒤 날짜는 받지 않는다(신청 범위 결정, 정책 5장).
    @Test
    @DisplayName("다음 기간이 끝난 뒤의 날짜는 신청할 수 없다")
    void cannotApplyForDatesAfterNextPeriodEnds() {
        // given: 다다음 기간 첫 주의 평일
        LocalDate dateAfterNextPeriod = ANCHOR_DATE.plusYears(1).plusDays(1); // 화요일 근처, 시작일 검사보다 범위 검사가 먼저

        // when & then: 날짜가 너무 멀다는 오류, 안내에 다음 기간 마지막 날
        assertThatThrownBy(() -> apply(weekday(dateAfterNextPeriod), weekday(dateAfterNextPeriod)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_TOO_FAR);
                    assertThat(ex.getMessage()).contains(ANCHOR_DATE.plusYears(1).minusDays(1).toString());
                });
    }

    // 정책에서 다음 기간 예약을 끄면 직원은 지금 기간 끝까지만 신청한다. 인사관리자 강제 등록은 이 스위치와 상관없다(정책 8장).
    @Test
    @DisplayName("다음 기간 예약을 끄면 기산일 이후 날짜는 신청할 수 없지만 인사관리자 등록은 된다")
    void reservationOffBlocksLaterDatesButAllowsHrRegister() {
        // given: 다음 기간 예약 끔
        ReflectionTestUtils.setField(policy, "nextPeriodReservationEnabled", false);

        // when & then: 직원의 금~화 신청은 "지금 연차 기간" 끝(기산일 전날)까지라는 오류
        assertThatThrownBy(() -> apply(FRIDAY, TUESDAY))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_TOO_FAR);
                    assertThat(ex.getMessage()).contains("지금 연차 기간", ANCHOR_DATE.minusDays(1).toString());
                });

        // when: 인사관리자가 같은 금~화를 등록
        service.register(hrAdmin.getId(), new LeaveRequestDtos.Register(10L, ANNUAL_ID, FRIDAY, TUESDAY, "등록", null, null));

        // then: 등록되고 다음 기간 몫 2일이 빠짐
        assertThat(balance(CURRENT_PERIOD + 1).getUsed()).isEqualByComparingTo("2");
    }

    // 신청 창 미리보기: 남은 연차에서는 지금 기간 몫만 빼서 보여 주고, 다음 기간 몫은 따로 알린다(신청과 같은 계산).
    @Test
    @DisplayName("미리보기는 지금 기간 몫만 잔여에서 빼고 다음 기간 몫을 따로 알려준다")
    void previewDeductsCurrentShareAndReportsNextShareSeparately() {
        // when: 금~화 미리보기
        LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, FRIDAY, TUESDAY, null, null);

        // then: 신청 가능, 차감 3일, 지금 잔여 15일 → 14일, 다음 기간 몫 2일, 지금 기간 끝은 기산일 전날
        assertThat(e.allowed()).isTrue();
        assertThat(e.deduction()).isEqualByComparingTo("3");
        assertThat(e.remainingDays()).isEqualByComparingTo("15");
        assertThat(e.remainingAfter()).isEqualByComparingTo("14");
        assertThat(e.nextPeriodDeduction()).isEqualByComparingTo("2");
        assertThat(e.periodEnd()).isEqualTo(ANCHOR_DATE.minusDays(1));
    }

    // 다음 기간에 시작하는 휴가는 지금 잔여가 아니라 그 기간 예상 부여 일수(16일)를 잔여로 보여 준다.
    @Test
    @DisplayName("다음 기간에 시작하는 휴가의 미리보기 잔여는 예상 부여 일수다")
    void previewBalanceForNextPeriodLeaveIsExpectedGrant() {
        // when: 기산일 다음 날(화) 하루 미리보기
        LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, TUESDAY, TUESDAY, null, null);

        // then: 잔여 16일, 기간 시작은 기산일
        assertThat(e.remainingDays()).isEqualByComparingTo("16");
        assertThat(e.periodStart()).isEqualTo(ANCHOR_DATE);
    }

    // 오류 분석 H2: 기산일 뒤 지난 기간 날짜를 늦게 등록하면 소멸된 연차에서 먼저 빼야 한다. 예전에는 잔여가 마이너스가 됐다.
    @Test
    @DisplayName("정리된 지난 기간 날짜를 늦게 등록하면 소멸된 몫에서 빼고 마이너스로 넘기지 않는다")
    void lateRegisterInClosedPeriodUsesExpiredDaysWithoutGoingNegative() {
        // given: 지난 기간 15일 중 12일 사용, 기간이 끝나 3일 소멸(잔여 0). 인사관리자가 그 기간 날짜 1일을 늦게 등록
        LeaveBalance previousBalance = balance(CURRENT_PERIOD - 1);
        previousBalance.setGranted(new BigDecimal("15"));
        previousBalance.addUsed(new BigDecimal("12"));
        previousBalance.expire(new BigDecimal("3"));
        lenient().when(balanceService.currentYear(10L)).thenReturn(CURRENT_PERIOD);
        lenient().when(balanceService.settledExpired(any())).thenAnswer(inv -> inv.<LeaveBalance>getArgument(0).getExpired());
        LocalDate pastDate = weekday(ANCHOR_DATE.minusYears(1).minusDays(10));

        // when: 지난 기간 평일 하루를 강제 등록
        service.register(hrAdmin.getId(), new LeaveRequestDtos.Register(10L, ANNUAL_ID, pastDate, pastDate, "늦은 등록", null, null));

        // then: 사용 13일, 소멸 3일 → 2일로 되돌려 잔여 0(마이너스가 되지 않음)
        assertThat(previousBalance.getUsed()).isEqualByComparingTo("13");
        assertThat(previousBalance.getExpired()).isEqualByComparingTo("2"); // 3일 소멸 + 이번 기간 1일 상환이 아니라 2일 소멸
        assertThat(previousBalance.remaining()).isZero();
    }

    // 오류 분석 H3: 결재 대기 중에 종류를 "연차와 무관"으로 바꿔도 승인은 신청 때 정한 차감을 빼야 한다. 안 빼고 취소 때 돌려주면 연차가 늘었다.
    @Test
    @DisplayName("결재 대기 중에 종류가 연차와 무관으로 바뀌어도 승인은 신청 때 차감액을 빼고 취소하면 그만큼 돌려준다")
    void approvalUsesDeductionFromRequestTimeEvenIfTypeChanged() {
        // given: 금요일 하루 연차 신청(1일 차감) 뒤 관리자가 종류를 차감 안 함으로 바꿈
        LeaveRequest saved = apply(FRIDAY, FRIDAY);
        ReflectionTestUtils.setField(annual, "annualDeductionMode",
                com.company.leave.leave.domain.AnnualDeductionMode.NONE); // 관리자가 종류를 바꿈

        // when: 승인
        service.approve(saved.getId(), hrAdmin.getId());

        // then: 그래도 1일 사용
        assertThat(balance(CURRENT_PERIOD).getUsed()).isEqualByComparingTo("1"); // 안 빼고 취소 때 1일을 돌려주면 1일이 늘었다

        // when: 취소
        service.cancel(saved.getId(), hrAdmin.getId(), "일정 변경");

        // then: 사용 0(뺀 만큼만 돌려줌)
        assertThat(balance(CURRENT_PERIOD).getUsed()).isZero();
    }

    // --- helpers ---

    // 지금 기간 잔액 등 연도별 잔액(없으면 빈 잔액을 만들어 둔다)
    private LeaveBalance balance(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }

    // 직원 본인이 연차를 신청하고 저장된 신청을 돌려준다
    private LeaveRequest apply(LocalDate start, LocalDate end) {
        LeaveRequestDtos.Response r = service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, start, end, "사유"));
        return requests.get(r.id());
    }

    // 주말이면 다음 월요일로 옮긴다
    private static LocalDate weekday(LocalDate date) {
        return date.getDayOfWeek().getValue() >= 6 ? date.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) : date;
    }
}
