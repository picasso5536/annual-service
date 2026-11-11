package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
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
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.domain.SpecialRuleDayBasis;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 경조사 규정의 일수 기준: 근무일 기준(주말·공휴일 제외, 기존 규정 기본값)과 달력일 기준(주말·공휴일 포함).
 * 기준일 2027-05-06(목) ~ 05-10(월): 달력 5일, 근무일 3일. 일수 계산은 실제 WorkdayCalculator.
 *
 * <p>규칙 출처: 2026-10-23 사용자 승인("정책 추가 후 마우스를 올려놓으면 무슨 기준인지 정책이 보이게"),
 * docs/policy/policy-overview.md 4장 "경조사·공가 규정". 미리보기와 신청은 같은 계산(plan)을 쓴다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("경조사 규정의 일수 기준(근무일·달력일)")
class LeaveRequestServiceSpecialDayBasisTest {

    private static final LocalDate THU = LocalDate.of(2027, 5, 6);
    private static final LocalDate MON = LocalDate.of(2027, 5, 10);
    private static final long EMP = 10L;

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
    @Mock private LeavePolicy policy;
    @Mock private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;
    private final LeaveBalance balance = new LeaveBalance(EMP, 2027);
    private final Map<Long, LeaveRequest> saved = new HashMap<>();

    // 경조사(연차와 무관)와, 규정을 단 연차처럼 차감하는 종류
    private final LeaveType condolence = leaveType(5L, "CONDOLENCE", "경조사 휴가", "0.0", false);
    private final LeaveType deductSpecial = leaveType(9L, "SPECIAL_DEDUCT", "특별 휴가", "1.0", true);

    private final SpecialLeaveRule parentFuneralCalendar = specialRule(1L, "부모상", "5", SpecialRuleDayBasis.CALENDAR_DAYS);
    private final SpecialLeaveRule ownWeddingWorkdays = specialRule(2L, "본인 결혼", "5", SpecialRuleDayBasis.WORKDAYS);
    private final SpecialLeaveRule birthdayCalendar = specialRule(3L, "생일", "0.5", SpecialRuleDayBasis.CALENDAR_DAYS);

    // 공통 준비: 직원 홍길동, 정책(모든 단위 허용, 당겨쓰기 넉넉히), 경조사에 규정 세 개, 저장 때 id 부여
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
        ReflectionTestUtils.setField(employee, "id", EMP);
        lenient().when(employeeService.getEntity(EMP)).thenReturn(employee);
        for (LeaveType t : List.of(condolence, deductSpecial)) {
            lenient().when(leaveTypeService.getEntity(t.getId())).thenReturn(t);
        }
        lenient().when(leaveTypeService.specialRulesOf(condolence)).thenReturn(List.of(parentFuneralCalendar, ownWeddingWorkdays, birthdayCalendar));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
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
    }

    // 달력일 기준의 핵심: 목~월은 근무일 3일이지만 주말을 포함해 5일로 센다.
    @Test
    @DisplayName("달력일 기준 규정은 주말을 포함해 일수를 센다")
    void calendarDayRuleCountsWeekends() {
        // when: 부모상(달력일 5일)으로 목~월 신청
        LeaveRequest request = leaveRequest(condolence, THU, MON, parentFuneralCalendar.getId());

        // then: 5일, 신청에 달력일 기준이 남는다
        assertThat(request.getDays()).isEqualByComparingTo("5");
        assertThat(request.getSpecialRuleDayBasis()).isEqualTo(SpecialRuleDayBasis.CALENDAR_DAYS);
        assertThat(request.countsCalendarDays()).isTrue();
    }

    // 기존 규정(근무일 기준)은 예전 계산 그대로다: 같은 목~월이 3일.
    @Test
    @DisplayName("근무일 기준 규정은 예전처럼 주말을 빼고 센다")
    void workdayRuleExcludesWeekendsAsBefore() {
        // when: 본인 결혼(근무일 5일)으로 목~월 신청
        LeaveRequest request = leaveRequest(condolence, THU, MON, ownWeddingWorkdays.getId());

        // then: 3일, 근무일 기준으로 남는다
        assertThat(request.getDays()).isEqualByComparingTo("3");
        assertThat(request.getSpecialRuleDayBasis()).isEqualTo(SpecialRuleDayBasis.WORKDAYS);
        assertThat(request.countsCalendarDays()).isFalse();
    }

    // 규정 일수 상한도 달력일로 센다: 목~다음 화는 근무일 4일이라 근무일 기준이면 됐겠지만 달력일 6일이라 넘는다.
    @Test
    @DisplayName("달력일 기준 규정은 주말을 포함한 일수가 규정을 넘으면 거부한다")
    void calendarDayRuleRejectsWhenDaysWithWeekendsExceedLimit() {
        // when & then: 부모상(달력일 5일)으로 목~다음 화(달력 6일) 신청은 달력일 기준 초과로 거부
        assertThatThrownBy(() -> leaveRequest(condolence, THU, MON.plusDays(1), parentFuneralCalendar.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_EXCEEDED);
                    assertThat(ex.getMessage()).isEqualTo("부모상은(는) 달력일 기준 최대 5일까지 신청할 수 있습니다. (신청 6일)");
                });
    }

    // 같은 기간이라도 근무일 기준 규정은 4일이라 통과한다(기준에 따라 상한 판단이 갈린다).
    @Test
    @DisplayName("같은 기간도 근무일 기준 규정은 규정 일수 안이라 신청된다")
    void workdayRuleAcceptsSameRangeWithinLimit() {
        // when: 본인 결혼(근무일 5일)으로 목~다음 화 신청
        LeaveRequest request = leaveRequest(condolence, THU, MON.plusDays(1), ownWeddingWorkdays.getId());

        // then: 근무일 4일
        assertThat(request.getDays()).isEqualByComparingTo("4");
    }

    // 미리보기와 실제 신청은 같은 계산이어야 한다: 일수 칸(workdays)도 달력일 수로 보인다.
    @Test
    @DisplayName("미리보기도 달력일 기준으로 일수와 초과를 알려준다")
    void previewAlsoReportsCalendarDaysAndExcess() {
        // when: 같은 규정으로 목~월(5일)과 목~다음 화(6일) 미리보기
        LeaveRequestDtos.Eligibility within = service.eligibility(EMP, condolence.getId(), THU, MON, null,
                parentFuneralCalendar.getId());
        LeaveRequestDtos.Eligibility over = service.eligibility(EMP, condolence.getId(), THU, MON.plusDays(1), null,
                parentFuneralCalendar.getId());

        // then: 5일은 가능(일수 5), 6일은 신청과 같은 문구로 불가, 아무것도 저장하지 않음
        assertThat(within.allowed()).isTrue();
        assertThat(within.workdays()).isEqualTo(5);
        assertThat(over.allowed()).isFalse();
        assertThat(over.reason()).isEqualTo("부모상은(는) 달력일 기준 최대 5일까지 신청할 수 있습니다. (신청 6일)");
        assertThat(saved).isEmpty();
    }

    // "주말·공휴일 포함"이므로 기간 중 공휴일도 센다.
    @Test
    @DisplayName("달력일 기준은 기간 중 공휴일도 센다")
    void calendarDayRuleCountsHolidays() {
        // given: 금요일(05-07)이 공휴일
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(List.of(new Holiday(THU.plusDays(1), "임시공휴일")));

        // when: 부모상(달력일)·본인 결혼(근무일)으로 각각 목~월 신청
        LeaveRequest calendar = leaveRequest(condolence, THU, MON, parentFuneralCalendar.getId());
        LeaveRequest workdays = leaveRequest(condolence, THU, MON, ownWeddingWorkdays.getId());

        // then: 달력일은 그대로 5일, 근무일 기준은 공휴일·주말을 빼고 2일
        assertThat(calendar.getDays()).isEqualByComparingTo("5");
        assertThat(workdays.getDays()).isEqualByComparingTo("2");
    }

    // 시작일 규칙은 기준과 상관없다: 휴가는 근무일부터 고른다(달력에서도 주말은 휴가로 고를 수 없다).
    @Test
    @DisplayName("달력일 기준이어도 시작일은 근무일이어야 한다")
    void calendarDayRuleStillRequiresWorkdayStart() {
        // when & then: 토요일(05-08) 시작은 거부
        assertThatThrownBy(() -> leaveRequest(condolence, THU.plusDays(2), MON, parentFuneralCalendar.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
    }

    // 반일 규정 반차는 하루짜리라 기준과 상관없이 0.5일이다.
    @Test
    @DisplayName("반일 규정은 달력일 기준이어도 반차 0.5일이다")
    void halfDayRuleIsHalfDayEvenOnCalendarBasis() {
        // when: 생일(0.5일, 달력일 기준)을 목요일 오전으로 신청
        LeaveRequestDtos.Response response = service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), THU, THU,
                "생일", null, birthdayCalendar.getId(), HalfDayPart.AM));
        LeaveRequest request = saved.get(response.id());

        // then: 0.5일, 종일 달력일 계산 대상이 아니다
        assertThat(request.getDays()).isEqualByComparingTo("0.5");
        assertThat(request.countsCalendarDays()).isFalse();
    }

    // 연차처럼 차감하는 종류에 달력일 규정을 달면 차감도 센 일수(달력일)대로다: 일수와 차감이 어긋나지 않게.
    @Test
    @DisplayName("차감하는 종류의 달력일 규정은 달력일만큼 차감한다")
    void deductingTypeCalendarRuleDeductsCalendarDays() {
        // given: 차감하는 특별 휴가에 달력일 5일 규정
        SpecialLeaveRule special = specialRule(4L, "특별", "5", SpecialRuleDayBasis.CALENDAR_DAYS);
        when(leaveTypeService.specialRulesOf(deductSpecial)).thenReturn(List.of(special));

        // when: 목~월 신청
        LeaveRequest request = leaveRequest(deductSpecial, THU, MON, special.getId());

        // then: 5일 기록, 5일 차감
        assertThat(request.getDays()).isEqualByComparingTo("5");
        assertThat(request.getDeductedDays()).isEqualByComparingTo("5");
    }

    // --- helpers ---

    private LeaveRequest leaveRequest(LeaveType type, LocalDate start, LocalDate end, Long ruleId) {
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(type.getId(), start, end, "사유", null, ruleId));
        return saved.get(response.id());
    }

    private static LeaveType leaveType(long id, String code, String name, String deduct, boolean deductFromAnnual) {
        LeaveType type = new LeaveType(code, name, new BigDecimal(deduct), true, DayPortion.FULL, deductFromAnnual,
                false, "#000", 1);
        ReflectionTestUtils.setField(type, "id", id);
        return type;
    }

    private static SpecialLeaveRule specialRule(long id, String name, String days, SpecialRuleDayBasis basis) {
        SpecialLeaveRule rule = new SpecialLeaveRule(name, new BigDecimal(days), "CONDOLENCE", (int) id, null, basis);
        ReflectionTestUtils.setField(rule, "id", id);
        return rule;
    }
}
