package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.GrantBasis;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 신청 미리보기(GET /eligibility)는 잔액 행을 만들지 않는다(2026-10-14 점검 L14).
 * 잔액 행이 없는 기간이어도 실제 신청 때 만들어질 빈 행과 같은 값으로 계산해, 미리보기와 실제 신청 결과가 같다.
 * 잔액 서비스는 실제 객체를 쓰고 저장소만 Map 으로 흉내 내 "행이 생기는지"를 그대로 센다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("신청 미리보기는 잔액 행을 만들지 않는다")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServicePreviewNoWriteTest {

    private static final long ANNUAL_ID = 1L;
    /** 지금 기간 안의 평일(오늘부터 2주 뒤 수요일) */
    private static final LocalDate 신청일 = LocalDate.now().plusDays(14).with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY));

    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveTypeService leaveTypeService;
    @Mock private EmployeeService employeeService;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
    @Mock private CalendarEventRepository calendarEventRepository;
    @Mock private NotificationService notificationService;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;
    private final LeavePolicy policy = LeavePolicy.createDefault(); // 입사일 기준, 마이너스 불가
    /** 저장된 잔액 행(연도 → 행) */
    private final Map<Integer, LeaveBalance> rows = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    @BeforeEach
    void setUp() {
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator());
        LeaveBalanceService balanceService = new LeaveBalanceService(balanceRepository, requestRepository,
                employeeRepository, policyService, periods);
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService, periods,
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173")),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class));

        // 입사 3년차(입사일 기준이면 지금 기간이 진행 중). 이 직원의 잔액 행은 아직 하나도 없다
        Employee 직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(LocalDate.now().minusYears(3).minusMonths(2)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(직원);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(연차);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(balanceRepository.findByEmployeeIdAndYear(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(rows.get(inv.<Integer>getArgument(1))));
        lenient().when(balanceRepository.save(any(LeaveBalance.class))).thenAnswer(inv -> {
            LeaveBalance b = inv.getArgument(0);
            rows.put(b.getYear(), b);
            return b;
        });
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 1000L + requests.size());
            requests.put(r.getId(), r);
            return r;
        });
    }

    @Nested
    @DisplayName("입사일 기준")
    class 입사일_기준 {

        @Test
        void 잔액_행이_없는_기간의_미리보기는_행을_만들지_않고_실제_신청과_같은_사유로_막는다() {
            미리보기와_실제_신청이_같은_사유로_막힌다();
        }

        @Test
        void 마이너스를_허용하면_미리보기_잔여가_실제_신청으로_만들어진_행의_잔여와_같다() {
            마이너스_허용이면_미리보기_숫자가_실제_행과_같다();
        }
    }

    @Nested
    @DisplayName("회계연도 기준")
    class 회계연도_기준 {

        @BeforeEach
        void 회계연도로() {
            ReflectionTestUtils.setField(policy, "grantBasis", GrantBasis.FISCAL_YEAR);
        }

        @Test
        void 잔액_행이_없는_기간의_미리보기는_행을_만들지_않고_실제_신청과_같은_사유로_막는다() {
            미리보기와_실제_신청이_같은_사유로_막힌다();
        }

        @Test
        void 마이너스를_허용하면_미리보기_잔여가_실제_신청으로_만들어진_행의_잔여와_같다() {
            마이너스_허용이면_미리보기_숫자가_실제_행과_같다();
        }

        @Test
        void 아주_옛날_날짜로_조회해도_그_연도의_잔액_행이_생기지_않는다() {
            // 점검 때 재현한 요청: GET /eligibility?leaveTypeId=1&startDate=1900-01-02
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, LocalDate.of(1900, 1, 2));

            assertThat(e.allowed()).isTrue();
            assertThat(e.remainingDays()).isEqualByComparingTo("0");
            assertThat(rows).isEmpty();
        }
    }

    @Test
    void 여러_묶음_미리보기도_잔액_행을_만들지_않는다() {
        ReflectionTestUtils.setField(policy, "allowNegative", true);

        LeaveRequestDtos.ManyEligibility many = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(new DateSpan(신청일, 신청일), new DateSpan(신청일.plusDays(1), 신청일.plusDays(1))),
                null, null, null);

        assertThat(many.allowed()).isTrue();
        assertThat(many.items()).extracting(LeaveRequestDtos.Eligibility::remainingAfter)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("-1"), new BigDecimal("-2"));
        assertThat(rows).isEmpty();
    }

    // --- 공통 시나리오 ---

    private void 미리보기와_실제_신청이_같은_사유로_막힌다() {
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, 신청일, 신청일, null, null);

        assertThat(preview.allowed()).isFalse();
        assertThat(rows).as("미리보기는 잔액 행을 만들지 않는다").isEmpty();

        assertThatThrownBy(() -> service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, 신청일, 신청일, "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo(preview.reason()));
    }

    private void 마이너스_허용이면_미리보기_숫자가_실제_행과_같다() {
        ReflectionTestUtils.setField(policy, "allowNegative", true);

        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, 신청일, 신청일, null, null);

        assertThat(preview.allowed()).isTrue();
        assertThat(preview.remainingDays()).isEqualByComparingTo("0");
        assertThat(preview.remainingAfter()).isEqualByComparingTo("-1");
        assertThat(rows).as("미리보기는 잔액 행을 만들지 않는다").isEmpty();

        LeaveRequestDtos.Response created = service.create(10L,
                new LeaveRequestDtos.Create(ANNUAL_ID, 신청일, 신청일, "사유"));

        LeaveRequest saved = requests.get(created.id());
        assertThat(saved.getDeductedDays()).isEqualByComparingTo(preview.deduction());
        // 실제 신청은 지금처럼 그 기간의 잔액 행을 만들고, 그 잔여가 미리보기의 잔여와 같다
        assertThat(rows).containsKey(saved.getAppliedYear());
        assertThat(rows.get(saved.getAppliedYear()).remaining()).isEqualByComparingTo(preview.remainingDays());
    }
}
