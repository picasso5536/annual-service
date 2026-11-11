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
 *
 * <p>점검 전에는 GET 미리보기가 아무 연도(예: 1900년)로 불려도 그 연도의 빈 잔액 행을 DB 에 만들었다(commit 391d3d3).
 * 입사일 기준·회계연도 기준 두 정책에서 같은 시나리오를 돌린다. 잔액 행이 없으니 남은 연차는 0일이다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("신청 미리보기는 잔액 행을 만들지 않는다")
class LeaveRequestServicePreviewNoWriteTest {

    private static final long ANNUAL_ID = 1L;
    /** 지금 기간 안의 평일(오늘 2026-10-21 + 14일 = 11-04 수요일 다음의 수요일, 2026-11-11) */
    private static final LocalDate APPLIED_ON = LocalDate.now(TestClock.CLOCK).plusDays(14).with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY));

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
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    // 실제 잔액 서비스 + Map 저장소. 10번 직원은 입사 3년 2개월, 공휴일·맡은 부서·결재 대기 없음
    @BeforeEach
    void setUp() {
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK);
        LeaveBalanceService balanceService = new LeaveBalanceService(balanceRepository, requestRepository,
                employeeRepository, policyService, periods);
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService, periods,
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        // 입사 3년차(입사일 기준이면 지금 기간이 진행 중). 이 직원의 잔액 행은 아직 하나도 없다
        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(LocalDate.now(TestClock.CLOCK).minusYears(3).minusMonths(2)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(annual);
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

    // 기본 정책(입사일 기준 기간)
    @Nested
    @DisplayName("입사일 기준")
    class HireDateBasis {

        // 잔액 행이 없으면 남은 연차 0, 마이너스 불가라 막힌다. 미리보기와 실제 신청의 사유가 달라지면 안 된다.
        @Test
        @DisplayName("잔액 행이 없는 기간의 미리보기는 행을 만들지 않고 실제 신청과 같은 사유로 막는다")
        void previewWithoutBalanceRowCreatesNoRowAndRejectsLikeSubmit() {
            // given·when·then: 공통 시나리오(아래 미리보기와_실제_신청이_같은_사유로_막힌다)
            assertPreviewAndSubmitRejectWithSameReason();
        }

        // 행 없이 계산한 미리보기 숫자가, 실제 신청이 만든 빈 행으로 계산한 숫자와 같아야 한다(L14 수정의 핵심).
        @Test
        @DisplayName("마이너스를 허용하면 미리보기 잔여가 실제 신청으로 만들어진 행의 잔여와 같다")
        void previewRemainderMatchesSubmittedRowWhenNegativeAllowed() {
            // given·when·then: 공통 시나리오(아래 마이너스_허용이면_미리보기_숫자가_실제_행과_같다)
            assertPreviewNumbersMatchSubmittedRowWhenNegativeAllowed();
        }
    }

    // 같은 시나리오를 회계연도(1월 1일 시작) 기간으로
    @Nested
    @DisplayName("회계연도 기준")
    class FiscalYearBasis {

        // 정책을 회계연도 기준으로 바꾼다
        @BeforeEach
        void useFiscalYear() {
            ReflectionTestUtils.setField(policy, "grantBasis", GrantBasis.FISCAL_YEAR);
        }

        // 입사일 기준과 같은 규칙: 미리보기는 행을 만들지 않고 실제 신청과 같은 사유로 막는다.
        @Test
        @DisplayName("잔액 행이 없는 기간의 미리보기는 행을 만들지 않고 실제 신청과 같은 사유로 막는다")
        void previewWithoutBalanceRowCreatesNoRowAndRejectsLikeSubmit() {
            // given·when·then: 공통 시나리오
            assertPreviewAndSubmitRejectWithSameReason();
        }

        // 입사일 기준과 같은 규칙: 미리보기 잔여 = 실제 신청이 만든 행의 잔여
        @Test
        @DisplayName("마이너스를 허용하면 미리보기 잔여가 실제 신청으로 만들어진 행의 잔여와 같다")
        void previewRemainderMatchesSubmittedRowWhenNegativeAllowed() {
            // given·when·then: 공통 시나리오
            assertPreviewNumbersMatchSubmittedRowWhenNegativeAllowed();
        }

        // L14 점검 때 재현한 문제: 아무 연도로 미리보기를 불러 그 연도의 빈 잔액 행을 만들 수 있었다.
        @Test
        @DisplayName("아주 옛날 날짜로 조회해도 그 연도의 잔액 행이 생기지 않는다")
        void veryOldDateQueryCreatesNoBalanceRow() {
            // when: 시작일만 1900-01-02 로 준 미리보기(종료일 없이 종류 조건만 보는 조회)
            // 점검 때 재현한 요청: GET /eligibility?leaveTypeId=1&startDate=1900-01-02
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, LocalDate.of(1900, 1, 2));

            // then: 응답은 남은 연차 0일로 오지만 잔액 행은 하나도 생기지 않음
            assertThat(e.allowed()).isTrue();
            assertThat(e.remainingDays()).isEqualByComparingTo("0");
            assertThat(rows).isEmpty();
        }
    }

    // 여러 날짜 미리보기(/eligibility/batch)도 같은 조회 전용 경로를 써야 한다. 앞 묶음 차감은 뒤 묶음 잔여에 반영된다.
    @Test
    @DisplayName("여러 묶음 미리보기도 잔액 행을 만들지 않는다")
    void batchPreviewCreatesNoBalanceRow() {
        // given: 마이너스 연차 허용, 남은 연차 0
        ReflectionTestUtils.setField(policy, "allowNegative", true);

        // when: 신청일과 그다음 날, 하루씩 두 묶음 미리보기
        LeaveRequestDtos.ManyEligibility many = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(new DateSpan(APPLIED_ON, APPLIED_ON), new DateSpan(APPLIED_ON.plusDays(1), APPLIED_ON.plusDays(1))),
                null, null, null);

        // then: 신청 가능, 신청 후 잔여는 −1일 → −2일, 잔액 행은 생기지 않음
        assertThat(many.allowed()).isTrue();
        assertThat(many.items()).extracting(LeaveRequestDtos.Eligibility::remainingAfter)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("-1"), new BigDecimal("-2"));
        assertThat(rows).isEmpty();
    }

    // --- 공통 시나리오 ---

    // 남은 연차 0일·마이너스 불가에서 하루 연차: 미리보기가 막고 행을 만들지 않으며, 실제 신청도 같은 문구로 막힌다.
    private void assertPreviewAndSubmitRejectWithSameReason() {
        // when: 신청일 하루 연차 미리보기
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, APPLIED_ON, APPLIED_ON, null, null);

        // then: 신청 불가, 잔액 행은 생기지 않음
        assertThat(preview.allowed()).isFalse();
        assertThat(rows).as("미리보기는 잔액 행을 만들지 않는다").isEmpty();

        // when & then: 같은 날 실제 신청은 미리보기 사유와 똑같은 문구로 거부
        assertThatThrownBy(() -> service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, APPLIED_ON, APPLIED_ON, "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo(preview.reason()));
    }

    // 마이너스 허용에서 하루 연차: 미리보기 숫자(잔여 0 → −1)와 실제 신청이 만든 행의 숫자가 같다.
    private void assertPreviewNumbersMatchSubmittedRowWhenNegativeAllowed() {
        // given: 마이너스 연차 허용
        ReflectionTestUtils.setField(policy, "allowNegative", true);

        // when: 신청일 하루 연차 미리보기
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, APPLIED_ON, APPLIED_ON, null, null);

        // then: 신청 가능, 지금 잔여 0일, 신청 후 −1일, 잔액 행은 아직 없음
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.remainingDays()).isEqualByComparingTo("0");
        assertThat(preview.remainingAfter()).isEqualByComparingTo("-1");
        assertThat(rows).as("미리보기는 잔액 행을 만들지 않는다").isEmpty();

        // when: 같은 날 실제로 신청
        LeaveRequestDtos.Response created = service.create(10L,
                new LeaveRequestDtos.Create(ANNUAL_ID, APPLIED_ON, APPLIED_ON, "사유"));

        // then: 차감 일수가 미리보기와 같고, 새로 생긴 행의 잔여가 미리보기 잔여와 같음
        LeaveRequest saved = requests.get(created.id());
        assertThat(saved.getDeductedDays()).isEqualByComparingTo(preview.deduction());
        // 실제 신청은 지금처럼 그 기간의 잔액 행을 만들고, 그 잔여가 미리보기의 잔여와 같다
        assertThat(rows).containsKey(saved.getAppliedYear());
        assertThat(rows.get(saved.getAppliedYear()).remaining()).isEqualByComparingTo(preview.remainingDays());
    }
}
