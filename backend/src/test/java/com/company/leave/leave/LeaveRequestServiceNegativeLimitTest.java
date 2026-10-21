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
 * 마이너스 연차(당겨쓰기) 상한(2026-10-21, V19). 마이너스 허용이 켜져 있으면 차감 뒤 잔여가 −상한(기본 5일) 아래로 가는
 * 신청·승인을 막는다. 기산일을 걸친 다음 기간 몫과 다음 기간 예약도 같은 기준(다음 기간 예상치에서 −상한까지)이다.
 * 인사관리자 강제 등록은 막지 않고 확인을 받는다. 허용이 꺼져 있으면 예전처럼 잔여 0까지다.
 *
 * <p>날짜: 기산일(다음 입사 기념일)은 오늘부터 한 달 넘게 뒤의 월요일. 지금 기간 날짜는 다음 주 월~금,
 * 기산일 앞 금 ~ 뒤 화 휴가는 금 1일이 지금 기간, 월·화 2일이 다음 기간 몫. 입사 3년차라 다음 기간 예상 부여는 16일.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("마이너스 연차(당겨쓰기) 상한")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServiceNegativeLimitTest {

    private static final long ANNUAL_ID = 1L;
    private static final LocalDate 기산일 = LocalDate.now().plusDays(35).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate 입사 = 기산일.minusYears(3);
    private static final int 지금_기간 = 기산일.getYear() - 1;
    private static final int 다음_기간 = 지금_기간 + 1;
    /** 지금 기간 안의 다음 주 월요일(기산일보다 3주 넘게 앞) */
    private static final LocalDate 월 = LocalDate.now().plusDays(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate 금 = 월.plusDays(4);
    private static final LocalDate 기산일_앞_금 = 기산일.minusDays(3);
    private static final LocalDate 기산일_뒤_화 = 기산일.plusDays(1);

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
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private Employee 인사관리자;

    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173")),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class));

        Employee 직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(입사).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        인사관리자 = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .hireDate(LocalDate.of(2015, 1, 2)).role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(인사관리자, "id", 11L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(직원);
        lenient().when(employeeService.getEntity(11L)).thenReturn(인사관리자);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(연차);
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
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));

        ReflectionTestUtils.setField(policy, "allowNegative", true); // 상한 기본 5일
        잔액(지금_기간).setGranted(new BigDecimal("15"));
    }

    @Test
    void 기본_상한은_5일이다() {
        assertThat(LeavePolicy.createDefault().getNegativeLimitDays()).isEqualByComparingTo("5");
    }

    @Nested
    @DisplayName("지금 기간")
    class 지금_기간 {

        @Test
        void 상한_안이면_잔여_0_아래로_당겨쓸_수_있다() {
            사용(지금_기간, "15"); // 잔여 0

            LeaveRequest r = 신청(월, 금); // 5일 → 차감 뒤 −5 = −상한

            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(r.getDeductedDays()).isEqualByComparingTo("5");
        }

        @Test
        void 상한을_넘으면_신청할_수_없다() {
            사용(지금_기간, "15.5"); // 잔여 −0.5

            assertThatThrownBy(() -> 신청(월, 금))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓸 수 있는 연차는 최대 5일입니다. (차감 5일 / 사용 가능 4.5일)");
                    });
        }

        @Test
        void 미리보기도_같은_기준으로_막는다() {
            사용(지금_기간, "15.5");

            LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, 월, 금, null, null);

            assertThat(e.allowed()).isFalse();
            assertThat(e.reason()).contains("당겨쓸 수 있는 연차는 최대 5일입니다");
        }

        @Test
        void 상한을_바꾸면_바로_그_상한을_따른다() {
            사용(지금_기간, "15");
            policy.changeNegativeLimitDays(new BigDecimal("1.5"));

            assertThatThrownBy(() -> 신청(월, 월.plusDays(1)))
                    .hasMessage("당겨쓸 수 있는 연차는 최대 1.5일입니다. (차감 2일 / 사용 가능 1.5일)");
            assertThat(신청(월, 월).getDeductedDays()).isEqualByComparingTo("1");
        }

        @Test
        void 이미_상한보다_마이너스인_직원은_그대로_두고_더_빼는_신청만_막는다() {
            사용(지금_기간, "22"); // 잔여 −7(상한을 줄이기 전에 당겨씀)

            assertThatThrownBy(() -> 신청(월, 월))
                    .hasMessage("당겨쓸 수 있는 연차는 최대 5일입니다. (차감 1일 / 사용 가능 0일)");
            assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("-7");
        }

        @Test
        void 승인할_때_다시_보고_그사이_더_당겨썼으면_승인하지_않는다() {
            사용(지금_기간, "15");
            LeaveRequest r = 신청(월, 월.plusDays(2)); // 3일, 신청 때는 사용 가능 5일
            사용(지금_기간, "3"); // 그사이 다른 휴가가 승인돼 잔여 −3

            assertThatThrownBy(() -> service.approve(r.getId(), 인사관리자.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage())
                                .isEqualTo("승인 시점 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 3일 / 사용 가능 2일)");
                    });
            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        @Test
        void 상한_안이면_승인된다() {
            사용(지금_기간, "15");
            LeaveRequest r = 신청(월, 금);

            service.approve(r.getId(), 인사관리자.getId());

            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("-5");
        }
    }

    @Nested
    @DisplayName("다음 기간")
    class 다음_기간 {

        @Test
        void 기산일을_걸친_휴가의_다음_기간_몫도_예상치에서_상한까지만_당겨쓴다() {
            // 다음 기간 예상 16일, 이미 19일 예약 → 예약 가능 −3 + 상한 5 = 2일
            사용(다음_기간, "19");

            LeaveRequest r = 신청(기산일_앞_금, 기산일_뒤_화);

            assertThat(r.getNextPeriodDeductedDays()).isEqualByComparingTo("2");
        }

        @Test
        void 기산일을_걸친_휴가의_다음_기간_몫이_상한을_넘으면_신청할_수_없다() {
            사용(다음_기간, "19.5");

            assertThatThrownBy(() -> 신청(기산일_앞_금, 기산일_뒤_화))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage()).isEqualTo("다음 연차 기간(" + 기산일
                                + "부터) 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 2일 / 예약 가능 1.5일)");
                    });
        }

        @Test
        void 다음_기간_예약도_예상치에서_상한까지다() {
            사용(다음_기간, "20"); // 예약 가능 −4 + 5 = 1일
            assertThat(신청(기산일_뒤_화, 기산일_뒤_화).getAppliedYear()).isEqualTo(다음_기간);
            사용(다음_기간, "1"); // 그 예약이 승인됨 → 예약 가능 −5 + 5 = 0일

            assertThatThrownBy(() -> 신청(기산일_뒤_화.plusDays(1), 기산일_뒤_화.plusDays(1)))
                    .hasMessage("다음 연차 기간(" + 기산일 + "부터) 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 1일 / 예약 가능 0일)");
        }
    }

    @Nested
    @DisplayName("마이너스 허용이 꺼져 있으면(예전과 같음)")
    class 허용_꺼짐 {

        @BeforeEach
        void 끈다() {
            ReflectionTestUtils.setField(policy, "allowNegative", false);
        }

        @Test
        void 잔여_0_아래로는_신청할_수_없고_상한은_쓰지_않는다() {
            사용(지금_기간, "15");

            assertThatThrownBy(() -> 신청(월, 월))
                    .hasMessage("잔여 연차가 부족합니다. (차감 1일 / 사용 가능 0일)");
        }

        @Test
        void 승인할_때도_잔여_0까지만_본다() {
            사용(지금_기간, "14");
            LeaveRequest r = 신청(월, 월);
            사용(지금_기간, "1");

            assertThatThrownBy(() -> service.approve(r.getId(), 인사관리자.getId()))
                    .hasMessage("승인 시점 잔여 연차가 부족합니다. (차감 1일 / 잔여 0일)");
        }

        @Test
        void 다음_기간_예약은_예상치까지만이다() {
            사용(다음_기간, "16");

            assertThatThrownBy(() -> 신청(기산일_뒤_화, 기산일_뒤_화))
                    .hasMessage("다음 연차 기간(" + 기산일 + "부터) 예약 가능한 연차가 부족합니다. (차감 1일 / 예약 가능 0일)");
        }

        @Test
        void 인사관리자_강제_등록도_잔여_0_아래로는_막는다() {
            사용(지금_기간, "15");

            assertThatThrownBy(() -> 등록(월, 월, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE));
        }
    }

    @Nested
    @DisplayName("인사관리자 강제 등록")
    class 강제_등록 {

        @Test
        void 상한을_넘으면_막지_않고_확인을_받는다() {
            사용(지금_기간, "15.5");

            assertThatThrownBy(() -> 등록(월, 금, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓰기 상한(5일)을 넘습니다. "
                                + "당겨쓸 수 있는 연차는 최대 5일입니다. (차감 5일 / 사용 가능 4.5일)");
                    });
            assertThat(requests).isEmpty();
        }

        @Test
        void 확인하면_상한을_넘어도_등록된다() {
            사용(지금_기간, "15.5");

            LeaveRequestDtos.Response r = 등록(월, 금, true);

            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(잔액(지금_기간).remaining()).isEqualByComparingTo("-5.5");
        }

        @Test
        void 상한_안이면_확인_없이_등록된다() {
            사용(지금_기간, "15");

            assertThat(등록(월, 금, null).status()).isEqualTo(LeaveRequestStatus.APPROVED);
        }
    }

    private LeaveBalance 잔액(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }

    private void 사용(int year, String days) {
        잔액(year).addUsed(new BigDecimal(days));
    }

    private LeaveRequest 신청(LocalDate start, LocalDate end) {
        LeaveRequestDtos.Response r = service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, start, end, "사유"));
        return requests.get(r.id());
    }

    private LeaveRequestDtos.Response 등록(LocalDate start, LocalDate end, Boolean acknowledged) {
        return service.register(인사관리자.getId(), new LeaveRequestDtos.Register(10L, ANNUAL_ID, start, end, "등록",
                null, null, null, acknowledged));
    }
}
