package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.DateSpan;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * 연속 사용 한도(정책 "최대 연속 사용일"): 나눠 신청해도 앞뒤로 이어진 휴가와 합쳐 한도를 넘으면 신청을 막는다.
 * 기준: 오늘(TestClock) 3주 뒤 월요일부터 두 주, 한도 5일, 공휴일은 테스트마다 정한다.
 *
 * <p>지키는 규칙: docs/decisions/2026-10-27-consecutive-limit-sick-no-forfeit.md (2026-10-27 사용자 결정),
 * policy-overview 5장 "사용 통제"
 * <ul>
 *   <li>사용자 예: 수~금 + 다음 월~화 = 5일이면 통과, 다음 수요일까지면 6일이라 막음(경고가 아니라 차단)</li>
 *   <li>합치는 휴가: 결재 대기·승인·취소 요청 중. 반려·취소된 휴가는 빼고, 기간(기산일) 경계도 넘어서 합친다</li>
 *   <li>여러 날짜 신청(/batch)은 같은 묶음의 앞 날짜도 합친다(미리보기와 실제 신청이 같다)</li>
 *   <li>인사관리자 강제 등록은 한도를 보지 않는다</li>
 * </ul>
 * 이어짐·일수 계산 자체는 {@link ConsecutiveUseTest}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연속 사용 한도: 이어진 휴가와 합쳐 막기")
class LeaveRequestServiceConsecutiveLimitTest {

    private static final long ANNUAL_ID = 1L;
    private static final long HALF_ID = 2L;
    private static final long SPECIAL_ID = 3L;
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK);
    private static final LocalDate MON =
            LocalDate.now(TestClock.CLOCK).plusWeeks(3).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    private static final LocalDate TUE = MON.plusDays(1);
    private static final LocalDate WED = MON.plusDays(2);
    private static final LocalDate THU = MON.plusDays(3);
    private static final LocalDate FRI = MON.plusDays(4);
    private static final LocalDate NEXT_MON = MON.plusWeeks(1);
    private static final LocalDate NEXT_TUE = TUE.plusWeeks(1);
    private static final LocalDate NEXT_WED = WED.plusWeeks(1);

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
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new LinkedHashMap<>();
    private final List<Holiday> holidays = new ArrayList<>();
    private Employee employee;

    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
    private final LeaveType condolence = new LeaveType("SPECIAL", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 3);

    // 입사 약 4년 6개월 된 10번 직원, 기본 정책에 최대 연속 5일, 이번 기간 15일 부여.
    // 저장된 신청은 Map 에 쌓여 겹침·연속 조회(findActiveOverlapping)와 결재 대기 합계에 잡힌다.
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService, PERIODS,
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(MON.plusMonths(6).minusYears(5)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        ReflectionTestUtils.setField(annual, "id", ANNUAL_ID);
        ReflectionTestUtils.setField(morningHalf, "id", HALF_ID);
        ReflectionTestUtils.setField(condolence, "id", SPECIAL_ID);
        ReflectionTestUtils.setField(policy, "maxConsecutiveDays", 5);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(annual);
        lenient().when(leaveTypeService.getEntity(HALF_ID)).thenReturn(morningHalf);
        lenient().when(leaveTypeService.getEntity(SPECIAL_ID)).thenReturn(condolence);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenAnswer(inv ->
                holidays.stream().filter(h -> !h.getDate().isBefore(inv.getArgument(0))
                        && !h.getDate().isAfter(inv.getArgument(1))).toList());
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        // 실제 쿼리처럼 결재 대기·승인·취소 요청 중이면서 기간이 겹치는 것만
        lenient().when(requestRepository.findActiveOverlapping(eq(10L), any(), any())).thenAnswer(inv -> requests
                .values().stream()
                .filter(r -> Set.of(LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED,
                        LeaveRequestStatus.CANCEL_REQUESTED).contains(r.getStatus()))
                .filter(r -> !r.getStartDate().isAfter(inv.getArgument(2))
                        && !r.getEndDate().isBefore(inv.getArgument(1)))
                .toList());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenAnswer(inv -> requests
                .values().stream()
                .filter(r -> r.getStatus() == LeaveRequestStatus.PENDING
                        && r.getAppliedYear() == inv.<Integer>getArgument(1))
                .map(LeaveRequest::getDeductedDays)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenAnswer(inv ->
                balances.computeIfAbsent(inv.<Integer>getArgument(1), y -> new LeaveBalance(10L, y)));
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

        int period = PERIODS.yearOf(employee.getHireDate(), MON, policy);
        balances.computeIfAbsent(period, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    // 이미 있는 휴가(상태를 정해 Map 에 넣는다)
    private LeaveRequest existingLeave(LeaveType type, LocalDate start, LocalDate end, String days, LeaveRequestStatus status) {
        int year = PERIODS.yearOf(employee.getHireDate(), start, policy);
        BigDecimal deducted = type.isDeductFromAnnual() ? new BigDecimal(days) : BigDecimal.ZERO;
        LeaveRequest r = new LeaveRequest(employee, type, start, end, new BigDecimal(days), deducted, year, "기존");
        ReflectionTestUtils.setField(r, "id", 1000L + requests.size());
        if (status == LeaveRequestStatus.APPROVED) {
            r.approve(employee, TestClock.CLOCK.instant());
        } else if (status == LeaveRequestStatus.REJECTED) {
            r.reject(employee, "반려", TestClock.CLOCK.instant());
        } else if (status == LeaveRequestStatus.CANCELLED) {
            r.cancel();
        }
        requests.put(r.getId(), r);
        return r;
    }

    private LeaveRequestDtos.Response applyAnnual(LocalDate start, LocalDate end) {
        return service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, start, end, "사유"));
    }

    private static DateSpan span(LocalDate start, LocalDate end) {
        return new DateSpan(start, end);
    }

    // 사용자 예(한도 5일): 수~금 승인 + 다음 월~화 = 5일. 주말은 잇기만 하고 세지 않으므로 통과해야 한다.
    @Test
    @DisplayName("주말을 사이에 두고 이어져도 합계가 한도 이하면 신청된다")
    void allowsAcrossWeekendWhenTotalWithinLimit() {
        // given: 수~금 승인된 연차 3일
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~화 연차 2일 신청
        LeaveRequestDtos.Response response = applyAnnual(NEXT_MON, NEXT_TUE);

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 사용자 예(한도 5일): 다음 수요일까지면 6일. 예전에는 신청 한 건(3일)만 봐서 통과했다.
    @Test
    @DisplayName("이어진 휴가와 합쳐 한도를 넘으면 막고 이어진 기간과 합계를 알려준다")
    void rejectsOverLimitWithAdjacentLeaveAndReportsRangeAndTotal() {
        // given: 수~금 결재 대기 연차 3일
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.PENDING);

        // when & then: 다음 월~수 3일 신청은 연속 사용 한도 오류, 문구에 수 ~ 다음 수와 6일
        assertThatThrownBy(() -> applyAnnual(NEXT_MON, NEXT_WED))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).contains(WED + " ~ " + NEXT_WED).contains("6일")
                            .contains("최대 연속 5일");
                });
    }

    // 미리보기와 실제 신청은 plan() 하나로 판단한다: 미리보기도 같은 사유로 불가여야 한다.
    @Test
    @DisplayName("미리보기도 이어진 휴가와 합쳐 같은 사유로 불가를 알려준다")
    void previewReportsSameReasonWithAdjacentLeave() {
        // given: 수~금 승인된 연차 3일
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~수 미리보기
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, NEXT_MON, NEXT_WED, null, null);

        // then: 불가, 사유에 6일
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("6일").contains("최대 연속 5일");
    }

    // 취소 요청 중인 휴가는 취소가 반려되면 승인으로 돌아가므로 아직 날짜를 차지한 것으로 본다.
    @Test
    @DisplayName("취소 요청 중인 휴가도 합친다")
    void includesCancelRequestedLeave() {
        // given: 수~금 승인 뒤 취소 요청 중인 연차 3일
        LeaveRequest r = existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);
        r.requestCancel("일정 변경");

        // when & then: 다음 월~수 3일 신청은 막힌다
        assertThatThrownBy(() -> applyAnnual(NEXT_MON, NEXT_WED))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE));
    }

    // 반려·취소된 휴가는 쓰지 않는 휴가라 합치지 않는다. 조회가 상태로 거르지 못해도 연속 사용 계산(ConsecutiveUse)이
    // 스스로 빼야 하므로, 여기서는 겹침 조회가 모든 상태를 그대로 돌려주게 둔다(합쳤다면 2 + 1 + 3 = 6일로 한도 5일 초과).
    @Test
    @DisplayName("반려되거나 취소된 휴가는 합치지 않는다")
    void excludesRejectedOrCancelledLeave() {
        // given: 수~목 반려된 연차, 금 취소된 연차, 겹침 조회는 상태와 상관없이 기간만 보고 돌려준다
        existingLeave(annual, WED, THU, "2", LeaveRequestStatus.REJECTED);
        existingLeave(annual, FRI, FRI, "1", LeaveRequestStatus.CANCELLED);
        lenient().when(requestRepository.findActiveOverlapping(eq(10L), any(), any())).thenAnswer(inv -> requests
                .values().stream()
                .filter(r -> !r.getStartDate().isAfter(inv.getArgument(2))
                        && !r.getEndDate().isBefore(inv.getArgument(1)))
                .toList());

        // when: 다음 월~수 3일 신청
        LeaveRequestDtos.Response response = applyAnnual(NEXT_MON, NEXT_WED);

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 공휴일은 주말처럼 잇기만 한다: 다음 월요일이 공휴일이면 금요일 휴가와 다음 화요일 휴가가 이어진다.
    @Test
    @DisplayName("사이의 공휴일은 이어 주고 일수에는 넣지 않는다")
    void holidayInBetweenBridgesWithoutCounting() {
        // given: 다음 월요일 공휴일, 수~금 승인된 연차 3일
        holidays.add(new Holiday(NEXT_MON, "대체공휴일"));
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 화~수 2일 신청(공휴일을 사이에 두고 5일)
        LeaveRequestDtos.Response ok = applyAnnual(NEXT_TUE, NEXT_WED);

        // then: 결재 대기로 저장
        assertThat(ok.status()).isEqualTo(LeaveRequestStatus.PENDING);
        // when & then: 다음 목요일 하루를 더 신청하면 6일이 되어 막힌다
        assertThatThrownBy(() -> applyAnnual(NEXT_WED.plusDays(1), NEXT_WED.plusDays(1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("6일"));
    }

    // 끊김의 기준: 휴가 없는 근무일이 끼면 따로 센다.
    @Test
    @DisplayName("휴가 없는 근무일이 끼면 따로 센다")
    void workdayWithoutLeaveBreaksTheRun() {
        // given: 월~화 승인된 연차 2일, 수요일 출근
        existingLeave(annual, MON, TUE, "2", LeaveRequestStatus.APPROVED);

        // when: 목 ~ 다음 수 5일 신청
        LeaveRequestDtos.Response response = applyAnnual(THU, NEXT_WED);

        // then: 결재 대기로 저장(월~화와 합치지 않음)
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 반차는 그날 0.5일로 세고 이어 준다.
    @Test
    @DisplayName("이어진 반차는 반나절로 합친다")
    void adjacentHalfDayCountsAsHalf() {
        // given: 다음 월 결재 대기 오전 반차
        existingLeave(morningHalf, NEXT_MON, NEXT_MON, "0.5", LeaveRequestStatus.PENDING);

        // when & then: 월~금 5일 신청은 5.5일이 되어 막힌다
        assertThatThrownBy(() -> applyAnnual(MON, FRI))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("5.5일"));
    }

    // 2026-10-27 결정: 경조사처럼 차감하지 않는 휴가가 사이에 끼면 이어 주되 일수에는 넣지 않는다.
    @Test
    @DisplayName("사이에 낀 경조사는 이어 주되 세지 않는다")
    void condolenceLeaveInBetweenBridgesWithoutCounting() {
        // given: 월~화 승인된 연차 2일, 수 승인된 경조사
        existingLeave(annual, MON, TUE, "2", LeaveRequestStatus.APPROVED);
        existingLeave(condolence, WED, WED, "1", LeaveRequestStatus.APPROVED);

        // when: 목~금 2일 신청(연차만 4일)
        LeaveRequestDtos.Response ok = applyAnnual(THU, FRI);

        // then: 결재 대기로 저장
        assertThat(ok.status()).isEqualTo(LeaveRequestStatus.PENDING);
        // when & then: 다음 월~화를 더 신청하면 연차 6일(경조사 하루 제외)로 막히고 기간은 월부터
        assertThatThrownBy(() -> applyAnnual(NEXT_MON, NEXT_TUE))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                        .contains(MON + " ~ " + NEXT_TUE).contains("6일"));
    }

    // 경조사 자체는 한도 밖이다(갑자기 생기는 휴가). 이어진 연차가 많아도 경조사 신청은 막지 않는다.
    @Test
    @DisplayName("경조사 신청은 한도를 보지 않는다")
    void condolenceRequestIgnoresLimit() {
        // given: 월~금 승인된 연차 5일
        existingLeave(annual, MON, FRI, "5", LeaveRequestStatus.APPROVED);

        // when: 다음 월 경조사 신청
        LeaveRequestDtos.Response response = service.create(10L,
                new LeaveRequestDtos.Create(SPECIAL_ID, NEXT_MON, NEXT_MON, "사유"));

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 연차 기간(기산일)이 바뀌어도 쉬는 날은 이어진 것이다: 기간마다 따로 세면 기산일 앞뒤로 한도를 두 번 쓸 수 있다.
    @Test
    @DisplayName("기산일을 사이에 두고도 합친다")
    void mergesAcrossAnniversary() {
        // given: 다음 월요일이 입사 기념일(새 연차 기간 시작)인 직원, 수~금 승인된 연차 3일
        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(NEXT_MON.minusYears(5)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);
        assertThat(PERIODS.yearOf(employee.getHireDate(), NEXT_MON, policy))
                .as("다음 월요일부터 새 기간").isEqualTo(PERIODS.yearOf(employee.getHireDate(), FRI, policy) + 1);

        // when & then: 새 기간의 다음 월~수 3일 신청은 6일로 막힌다
        assertThatThrownBy(() -> applyAnnual(NEXT_MON, NEXT_WED))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).contains("6일");
                });
    }

    // 여러 날짜 신청: 앞 날짜를 저장한 뒤 다음 날짜를 보므로 같은 묶음 안에서도 합쳐 막고, 날짜를 앞에 붙인다.
    @Test
    @DisplayName("여러 날짜 신청은 같은 묶음의 앞 날짜와도 합친다")
    void batchRequestMergesWithEarlierSpansInBatch() {
        // when & then: 수~금, 다음 월~수 두 묶음 신청은 두 번째 묶음에서 6일로 막힌다
        assertThatThrownBy(() -> service.createMany(10L, new LeaveRequestDtos.CreateMany(ANNUAL_ID,
                List.of(span(WED, FRI), span(NEXT_MON, NEXT_WED)), null, null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).startsWith(span(NEXT_MON, NEXT_WED).label() + ": ").contains("6일");
                });
    }

    // 여러 날짜 미리보기는 저장하지 않으므로 앞 날짜를 따로 넘겨야 실제 신청과 같은 답이 나온다.
    @Test
    @DisplayName("여러 날짜 미리보기도 앞 날짜와 합쳐 실제 신청과 같다")
    void batchPreviewMergesEarlierSpansLikeSubmit() {
        // when: 수~금, 다음 월~수 두 묶음 미리보기 / 수~금, 다음 월~화 두 묶음 미리보기
        LeaveRequestDtos.ManyEligibility over = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(span(WED, FRI), span(NEXT_MON, NEXT_WED)), null, null, null);
        LeaveRequestDtos.ManyEligibility fit = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(span(WED, FRI), span(NEXT_MON, NEXT_TUE)), null, null, null);

        // then: 6일은 불가(두 번째 묶음 날짜를 앞에 붙인 사유), 5일은 가능
        assertThat(over.allowed()).isFalse();
        assertThat(over.reason()).startsWith(span(NEXT_MON, NEXT_WED).label() + ": ").contains("6일");
        assertThat(fit.allowed()).isTrue();
        // then: 미리보기는 아무것도 저장하지 않는다
        assertThat(requests).isEmpty();
    }

    // 인사관리자 강제 등록은 사용 통제를 보지 않는다(정책에 어긋나도 등록되어야 강제 등록).
    @Test
    @DisplayName("인사관리자 강제 등록은 한도를 보지 않는다")
    void hrForceRegisterIgnoresLimit() {
        // given: 인사관리자 11번, 수~금 승인된 연차 3일
        Employee hr = Employee.builder().email("hr@company.com").passwordHash("h").name("김인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 11L);
        lenient().when(employeeService.getEntity(11L)).thenReturn(hr);
        existingLeave(annual, WED, FRI, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~수 3일 강제 등록(합치면 6일)
        LeaveRequestDtos.Response response = service.register(11L,
                new LeaveRequestDtos.Register(10L, ANNUAL_ID, NEXT_MON, NEXT_WED, "사유", null, null));

        // then: 바로 승인
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 연속 한도는 신청·미리보기 때만 보고 승인 때 다시 보지 않는다(2026-10-27 결정). 한도를 나중에 줄여도
    // 그 전에 규칙대로 낸 결재 대기는 승인할 수 있어야 한다(2026-11-11 사용자 확인: 실제 동작을 테스트로 남김).
    @Test
    @DisplayName("한도 5일 때 낸 5일 연차는 한도를 3일로 줄인 뒤에도 승인된다")
    void approvesPendingRequestAfterLimitIsLowered() {
        // given: 한도 5일일 때 낸 월~금 연차 5일 결재 대기, 인사관리자 11번
        LeaveRequestDtos.Response created = applyAnnual(MON, FRI);
        Employee hr = Employee.builder().email("hr@company.com").passwordHash("h").name("김인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 11L);
        lenient().when(employeeService.getEntity(11L)).thenReturn(hr);
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));

        // when: 정책의 연속 한도를 3일로 줄인 뒤 인사관리자가 승인
        ReflectionTestUtils.setField(policy, "maxConsecutiveDays", 3);
        LeaveRequestDtos.Response approved = service.approve(created.id(), 11L);

        // then: 승인되고 5일 차감
        assertThat(approved.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        int period = PERIODS.yearOf(employee.getHireDate(), MON, policy);
        assertThat(balances.get(period).getUsed()).isEqualByComparingTo("5");
    }
}
