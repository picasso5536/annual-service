package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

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
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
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
 * 신청할 수 있는 날짜 범위(2026-10-20 사용자 결정, 점검 M5).
 * 직원 신청은 오늘부터, 모든 종류가 다음 연차 기간 끝까지(예약을 끄면 연차를 깎는 종류만 지금 기간 끝까지).
 * 인사관리자 등록은 지난 날짜도 되고 늘 다음 기간 끝까지. 범위는 하루씩 세기 전에 먼저 본다.
 * 기산일(다음 입사 기념일)을 오늘부터 한 달 넘게 뒤의 월요일로 잡는다(입사 3년차).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 신청 날짜 범위")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServiceDateRangeTest {

    private static final long 연차_ID = 1L;
    private static final long 병가_ID = 2L;
    private static final long 경조사_ID = 3L;
    private static final LocalDate 오늘 = LocalDate.now();
    /** 다음 기산일(월요일): 지금 기간은 그 전날까지 */
    private static final LocalDate 기산일 = 오늘.plusDays(35).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate 지금_기간_끝 = 기산일.minusDays(1);
    private static final LocalDate 다음_기간_끝 = 기산일.plusYears(1).minusDays(1);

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
    private final WorkdayCalculator workdays = spy(new WorkdayCalculator());
    private final LeavePolicy policy = LeavePolicy.createDefault(); // 입사일 기준, 다음 기간 예약 허용
    private final Map<Integer, LeaveBalance> balances = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private Employee 인사관리자;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType 병가 = new LeaveType("SICK", "병가", new BigDecimal("1.0"), true, false, false, "#111", 2);
    private final LeaveType 경조사 = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#222", 3);

    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, workdays, policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173")),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class));

        Employee 직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(기산일.minusYears(3)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        인사관리자 = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .hireDate(LocalDate.of(2015, 1, 2)).role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(인사관리자, "id", 11L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(직원);
        lenient().when(employeeService.getEntity(11L)).thenReturn(인사관리자);
        lenient().when(leaveTypeService.getEntity(연차_ID)).thenReturn(연차);
        lenient().when(leaveTypeService.getEntity(병가_ID)).thenReturn(병가);
        lenient().when(leaveTypeService.getEntity(경조사_ID)).thenReturn(경조사);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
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

        balances.computeIfAbsent(기산일.getYear() - 1, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    @Nested
    @DisplayName("먼 미래: 다음 연차 기간 끝까지")
    class 먼_미래 {

        @Test
        @DisplayName("연차·병가·경조사 모두 다음 기간 마지막 날까지는 신청할 수 있다")
        void 모든_종류가_다음_기간_끝까지는_된다() {
            for (long typeId : List.of(연차_ID, 병가_ID, 경조사_ID)) {
                LeaveRequestDtos.Response r = service.create(10L, 신청서(typeId, 평일_전(다음_기간_끝), 다음_기간_끝));
                assertThat(r.status()).isEqualTo(LeaveRequestStatus.PENDING);
            }
        }

        @Test
        @DisplayName("연차·병가·경조사 모두 다음 기간을 하루 넘기면 미리보기와 실제 신청이 같은 문구로 막힌다")
        void 다음_기간을_하루_넘기면_막힌다() {
            assertThat(거부_문구(연차_ID, 평일_전(다음_기간_끝), 다음_기간_끝.plusDays(1)))
                    .isEqualTo("연차는 다음 연차 기간이 끝나는 " + 다음_기간_끝 + "까지 신청할 수 있습니다.");
            assertThat(거부_문구(병가_ID, 평일_전(다음_기간_끝), 다음_기간_끝.plusDays(1)))
                    .isEqualTo("휴가는 다음 연차 기간이 끝나는 " + 다음_기간_끝 + "까지 신청할 수 있습니다.");
            assertThat(거부_문구(경조사_ID, 평일_전(다음_기간_끝), 다음_기간_끝.plusDays(1)))
                    .isEqualTo("휴가는 다음 연차 기간이 끝나는 " + 다음_기간_끝 + "까지 신청할 수 있습니다.");
        }

        @Test
        @DisplayName("다음 기간 예약을 끄면 연차는 지금 기간 끝까지, 병가는 그대로 다음 기간 끝까지")
        void 예약을_끄면_연차만_지금_기간_끝까지() {
            ReflectionTestUtils.setField(policy, "nextPeriodReservationEnabled", false);

            assertThat(거부_문구(연차_ID, 평일_전(지금_기간_끝), 기산일))
                    .isEqualTo("연차는 지금 연차 기간이 끝나는 " + 지금_기간_끝 + "까지 신청할 수 있습니다.");
            assertThat(service.eligibility(10L, 병가_ID, 평일_전(다음_기간_끝), 다음_기간_끝, null, null).allowed()).isTrue();
            assertThat(거부_문구(병가_ID, 평일_전(다음_기간_끝), 다음_기간_끝.plusDays(1)))
                    .contains("다음 연차 기간이 끝나는 " + 다음_기간_끝);
        }

        @Test
        @DisplayName("인사관리자 등록은 예약 스위치와 상관없이 다음 기간 끝까지 되고 넘기면 막힌다")
        void 인사관리자_등록도_다음_기간_끝까지() {
            ReflectionTestUtils.setField(policy, "nextPeriodReservationEnabled", false);

            service.register(11L, 등록서(연차_ID, 평일_전(다음_기간_끝), 다음_기간_끝));
            assertThatThrownBy(() -> service.register(11L, 등록서(병가_ID, 평일_전(다음_기간_끝), 다음_기간_끝.plusDays(1))))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_TOO_FAR));
        }

        @Test
        @DisplayName("9999년·999999년은 하루씩 세지 않고 바로 막는다")
        void 아주_먼_날짜는_세지_않고_막는다() {
            LocalDate 시작 = 평일_후(오늘.plusDays(7));
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                for (LocalDate 끝 : List.of(LocalDate.of(9999, 12, 31), LocalDate.of(999_999, 12, 31))) {
                    assertThat(거부_문구(병가_ID, 시작, 끝)).contains("다음 연차 기간이 끝나는");
                    assertThatThrownBy(() -> service.register(11L, 등록서(병가_ID, 시작, 끝)))
                            .isInstanceOf(BusinessException.class);
                }
            });
            verify(workdays, never()).computeLeaveDays(any(LocalDate.class), any(LocalDate.class), any(DayPortion.class), any(), any());
            verify(holidayRepository, never()).findByDateBetweenOrderByDateAsc(any(), any());
        }
    }

    @Nested
    @DisplayName("지난 날짜: 직원은 오늘부터, 인사관리자 등록은 제한 없음")
    class 지난_날짜 {

        @Test
        @DisplayName("직원은 어제 시작하는 연차·병가를 신청할 수 없고 미리보기와 같은 안내를 받는다")
        void 어제_시작은_막힌다() {
            LocalDate 어제 = 오늘.minusDays(1);

            assertThat(거부_문구(연차_ID, 어제, 오늘)).isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
            assertThat(거부_문구(병가_ID, 어제, 어제)).isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
            assertThat(거부_문구(경조사_ID, LocalDate.of(1900, 1, 2), LocalDate.of(1900, 1, 2)))
                    .isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
        }

        @Test
        @DisplayName("오늘 시작하는 신청은 날짜 범위에 걸리지 않는다")
        void 오늘은_된다() {
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, 병가_ID, 오늘, 오늘, null, null);

            assertThat(e.reason()).isNotEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
            if (오늘.getDayOfWeek().getValue() <= 5) {
                assertThat(e.allowed()).isTrue();
            }
        }

        @Test
        @DisplayName("인사관리자는 지난 날짜도 등록할 수 있다")
        void 인사관리자_등록은_지난_날짜도_된다() {
            LocalDate 지난_평일 = 평일_전(오늘.minusDays(10));

            LeaveRequestDtos.Response r = service.register(11L, 등록서(병가_ID, 지난_평일, 지난_평일));

            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        }

        @Test
        @DisplayName("여러 묶음 중 지난 날짜가 있으면 그 날짜를 앞에 붙인 안내로 전부 막는다")
        void 묶음에_지난_날짜가_있으면_전부_막는다() {
            LocalDate 지난_평일 = 평일_전(오늘.minusDays(3));
            LocalDate 다음_평일 = 평일_후(오늘.plusDays(7));
            List<DateSpan> spans = List.of(new DateSpan(지난_평일, 지난_평일), new DateSpan(다음_평일, 다음_평일));
            String expected = new DateSpan(지난_평일, 지난_평일).label() + ": " + LeaveRequestService.PAST_DATE_MESSAGE;

            LeaveRequestDtos.ManyEligibility preview = service.eligibilityMany(10L, 병가_ID, spans, null, null, null);
            BusinessException real = catchThrowableOfType(BusinessException.class, () -> service.createMany(10L,
                    new LeaveRequestDtos.CreateMany(병가_ID, spans, "사유", null, null, null, null)));

            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).isEqualTo(expected);
            assertThat(real.getMessage()).isEqualTo(expected);
            assertThat(requests).isEmpty();
        }
    }

    @Test
    @DisplayName("회계연도 기준이면 다음 회계연도 끝까지 되고 그다음 날부터 막힌다")
    void 회계연도_기준() {
        ReflectionTestUtils.setField(policy, "grantBasis", GrantBasis.FISCAL_YEAR);
        LocalDate 다음_회계연도_끝 = LocalDate.of(오늘.getYear() + 1, 12, 31);

        assertThat(service.eligibility(10L, 병가_ID, 평일_전(다음_회계연도_끝), 다음_회계연도_끝, null, null).allowed())
                .isTrue();
        assertThat(거부_문구(병가_ID, 평일_전(다음_회계연도_끝), 다음_회계연도_끝.plusDays(1)))
                .isEqualTo("휴가는 다음 연차 기간이 끝나는 " + 다음_회계연도_끝 + "까지 신청할 수 있습니다.");
        assertThat(거부_문구(연차_ID, 오늘.minusDays(1), 오늘)).isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
    }

    @Test
    @DisplayName("입사일이 없으면 위쪽 한도는 예전처럼 연차를 깎는 종류에만 건다")
    void 입사일이_없으면_예전과_같다() {
        Employee 입사일_없음 = Employee.builder().email("nohire@company.com").passwordHash("h").name("무입사")
                .role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(입사일_없음, "id", 12L);
        lenient().when(employeeService.getEntity(12L)).thenReturn(입사일_없음);
        LocalDate 먼_평일 = 평일_후(LocalDate.of(오늘.getYear() + 5, 3, 2));

        assertThat(service.eligibility(12L, 병가_ID, 먼_평일, 먼_평일, null, null).allowed()).isTrue();
        assertThat(service.eligibility(12L, 연차_ID, 먼_평일, 먼_평일, null, null).reason())
                .contains("다음 연차 기간이 끝나는 " + LocalDate.of(오늘.getYear() + 1, 12, 31));
    }

    // --- 도구 ---

    /** 미리보기 사유와 실제 신청 예외 문구가 같은지 확인하고 그 문구를 돌려준다 */
    private String 거부_문구(long typeId, LocalDate start, LocalDate end) {
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, typeId, start, end, null, null);
        BusinessException real = catchThrowableOfType(BusinessException.class,
                () -> service.create(10L, 신청서(typeId, start, end)));
        assertThat(preview.allowed()).isFalse();
        assertThat(real).as("실제 신청도 막힌다").isNotNull();
        assertThat(real.getMessage()).as("미리보기와 같은 문구").isEqualTo(preview.reason());
        return preview.reason();
    }

    private static LeaveRequestDtos.Create 신청서(long typeId, LocalDate start, LocalDate end) {
        return new LeaveRequestDtos.Create(typeId, start, end, "사유");
    }

    private static LeaveRequestDtos.Register 등록서(long typeId, LocalDate start, LocalDate end) {
        return new LeaveRequestDtos.Register(10L, typeId, start, end, "등록", null, null);
    }

    /** date 가 주말이면 그 전 금요일 */
    private static LocalDate 평일_전(LocalDate date) {
        return date.getDayOfWeek().getValue() >= 6 ? date.with(TemporalAdjusters.previous(DayOfWeek.FRIDAY)) : date;
    }

    /** date 가 주말이면 다음 월요일 */
    private static LocalDate 평일_후(LocalDate date) {
        return date.getDayOfWeek().getValue() >= 6 ? date.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) : date;
    }
}
