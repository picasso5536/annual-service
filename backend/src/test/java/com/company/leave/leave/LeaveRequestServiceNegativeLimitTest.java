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
 * 인사관리자 강제 등록은 막지 않고 확인을 받는다. 허용이 꺼져 있으면 직원 신청·승인은 예전처럼 잔여 0까지고, 강제 등록은
 * 그때도 확인을 받고 등록한다(2026-10-26 사용자 결정: 정책에 어긋나도 등록되어야 강제 등록).
 *
 * <p>날짜: 기산일(다음 입사 기념일)은 오늘부터 한 달 넘게 뒤의 월요일. 지금 기간 날짜는 다음 주 월~금,
 * 기산일 앞 금 ~ 뒤 화 휴가는 금 1일이 지금 기간, 월·화 2일이 다음 기간 몫. 입사 3년차라 다음 기간 예상 부여는 16일.
 *
 * <p>규칙 근거: docs/policy/policy-overview.md 3장 "당겨쓰기 상한"·5장 "기본"(115ac6d).
 * 마이너스 잔여를 다음 기간에서 갚는 규칙은 docs/decisions/2026-10-13-negative-leave-repayment.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("마이너스 연차(당겨쓰기) 상한")
class LeaveRequestServiceNegativeLimitTest {

    private static final long ANNUAL_ID = 1L;
    private static final LocalDate anchorDate = LocalDate.now(TestClock.CLOCK).plusDays(35).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate hiredOn = anchorDate.minusYears(3);
    private static final int currentPeriod = anchorDate.getYear() - 1;
    private static final int nextPeriod = currentPeriod + 1;
    /** 지금 기간 안의 다음 주 월요일(기산일보다 3주 넘게 앞) */
    private static final LocalDate monday = LocalDate.now(TestClock.CLOCK).plusDays(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate friday = monday.plusDays(4);
    private static final LocalDate fridayBeforeAnchor = anchorDate.minusDays(3);
    private static final LocalDate tuesdayAfterAnchor = anchorDate.plusDays(1);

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
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private Employee hrAdmin;

    // 공통 준비: 입사 3년차 홍길동(10)·인사관리자(11), 기본 정책 + 마이너스 허용(상한 5일), 공휴일 없음, 기간별 잔액(지금 기간 부여 15일)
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

        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(hiredOn).role(Role.EMPLOYEE).build();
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
        balance(currentPeriod).setGranted(new BigDecimal("15"));
    }

    // 상한 기본값은 5일이다(V19 기본값과 같다).
    @Test
    @DisplayName("기본 상한은 5일이다")
    void defaultLimitIsFiveDays() {
        // when & then: 기본 정책의 당겨쓰기 상한은 5일
        assertThat(LeavePolicy.createDefault().getNegativeLimitDays()).isEqualByComparingTo("5");
    }

    // 지금 연차 기간 안의 신청·승인
    @Nested
    @DisplayName("지금 기간")
    class CurrentPeriod {

        // 경계: 차감 뒤 잔여가 정확히 −상한(−5일)이면 허용한다.
        @Test
        @DisplayName("상한 안이면 잔여 0 아래로 당겨쓸 수 있다")
        void canBorrowBelowZeroWithinLimit() {
            // given: 부여 15일을 다 써 잔여 0
            useDays(currentPeriod, "15"); // 잔여 0

            // when: 다음 주 월~금 5일 신청(차감 뒤 −5)
            LeaveRequest r = apply(monday, friday); // 5일 → 차감 뒤 −5 = −상한

            // then: 결재 대기, 5일 차감 예정
            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(r.getDeductedDays()).isEqualByComparingTo("5");
        }

        // 경계 바로 위: 차감 뒤 −5.5일이 되면 막고, 사용 가능 일수(상한 포함)를 문구로 알려 준다.
        @Test
        @DisplayName("상한을 넘으면 신청할 수 없다")
        void cannotApplyBeyondLimit() {
            // given: 잔여 −0.5일
            useDays(currentPeriod, "15.5"); // 잔여 −0.5

            // when & then: 5일 신청은 잔여 부족, "최대 5일 (차감 5일 / 사용 가능 4.5일)"
            assertThatThrownBy(() -> apply(monday, friday))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓸 수 있는 연차는 최대 5일입니다. (차감 5일 / 사용 가능 4.5일)");
                    });
        }

        // plan() 한 경로: 미리보기도 같은 상한으로 막는다.
        @Test
        @DisplayName("미리보기도 같은 기준으로 막는다")
        void previewBlocksWithSameRule() {
            // given: 잔여 −0.5일
            useDays(currentPeriod, "15.5");

            // when: 월~금 미리보기
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, ANNUAL_ID, monday, friday, null, null);

            // then: 불가, 같은 문구
            assertThat(e.allowed()).isFalse();
            assertThat(e.reason()).contains("당겨쓸 수 있는 연차는 최대 5일입니다");
        }

        // 정책에서 상한을 바꾸면 다음 신청부터 바로 새 상한을 쓴다.
        @Test
        @DisplayName("상한을 바꾸면 바로 그 상한을 따른다")
        void changedLimitAppliesImmediately() {
            // given: 잔여 0, 상한을 1.5일로 줄임
            useDays(currentPeriod, "15");
            policy.changeNegativeLimitDays(new BigDecimal("1.5"));

            // when & then: 2일 신청은 막히고 1일 신청은 된다
            assertThatThrownBy(() -> apply(monday, monday.plusDays(1)))
                    .hasMessage("당겨쓸 수 있는 연차는 최대 1.5일입니다. (차감 2일 / 사용 가능 1.5일)");
            assertThat(apply(monday, monday).getDeductedDays()).isEqualByComparingTo("1");
        }

        // 상한을 줄이기 전에 이미 더 당겨쓴 직원의 잔액은 그대로 두고, 더 빼는 신청만 막는다.
        @Test
        @DisplayName("이미 상한보다 마이너스인 직원은 그대로 두고 더 빼는 신청만 막는다")
        void employeeAlreadyBeyondLimitIsBlockedOnlyFromFurtherDeduction() {
            // given: 잔여 −7일
            useDays(currentPeriod, "22"); // 잔여 −7(상한을 줄이기 전에 당겨씀)

            // when & then: 1일 신청도 막힌다(사용 가능 0일)
            assertThatThrownBy(() -> apply(monday, monday))
                    .hasMessage("당겨쓸 수 있는 연차는 최대 5일입니다. (차감 1일 / 사용 가능 0일)");
            // then: 잔여 −7일 그대로
            assertThat(balance(currentPeriod).remaining()).isEqualByComparingTo("-7");
        }

        // 신청 뒤 다른 휴가가 승인돼 상한에 가까워졌으면 승인 때 다시 보고 막는다.
        @Test
        @DisplayName("승인할 때 다시 보고 그사이 더 당겨썼으면 승인하지 않는다")
        void approvalRechecksAndRejectsIfMoreBorrowedMeanwhile() {
            // given: 잔여 0에서 3일 결재 대기, 그사이 다른 휴가 3일이 승인돼 잔여 −3
            useDays(currentPeriod, "15");
            LeaveRequest r = apply(monday, monday.plusDays(2)); // 3일, 신청 때는 사용 가능 5일
            useDays(currentPeriod, "3"); // 그사이 다른 휴가가 승인돼 잔여 −3

            // when & then: 승인은 "승인 시점 ... 사용 가능 2일"로 거부
            assertThatThrownBy(() -> service.approve(r.getId(), hrAdmin.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage())
                                .isEqualTo("승인 시점 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 3일 / 사용 가능 2일)");
                    });
            // then: 결재 대기 그대로
            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 상한 안이면 승인되고 잔여는 −상한까지 내려간다.
        @Test
        @DisplayName("상한 안이면 승인된다")
        void approvedWithinLimit() {
            // given: 잔여 0에서 월~금 5일 결재 대기
            useDays(currentPeriod, "15");
            LeaveRequest r = apply(monday, friday);

            // when: 인사관리자가 승인
            service.approve(r.getId(), hrAdmin.getId());

            // then: 승인, 잔여 −5일
            assertThat(r.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(balance(currentPeriod).remaining()).isEqualByComparingTo("-5");
        }
    }

    // 기산일 뒤 날짜(다음 연차 기간)의 몫과 예약도 다음 기간 예상 부여(16일)에서 −상한까지
    @Nested
    @DisplayName("다음 기간")
    class NextPeriod {

        // 경계: 기산일을 걸친 휴가의 다음 기간 몫이 −상한에 정확히 닿으면 허용한다.
        @Test
        @DisplayName("기산일을 걸친 휴가의 다음 기간 몫도 예상치에서 상한까지만 당겨쓴다")
        void nextPeriodShareOfSpanningLeaveBorrowsUpToLimit() {
            // given: 다음 기간 예상 16일, 이미 19일 예약 → 예약 가능 −3 + 상한 5 = 2일
            useDays(nextPeriod, "19");

            // when: 기산일 앞 금 ~ 뒤 화 신청(지금 기간 1일 + 다음 기간 2일)
            LeaveRequest r = apply(fridayBeforeAnchor, tuesdayAfterAnchor);

            // then: 다음 기간 몫 2일로 저장
            assertThat(r.getNextPeriodDeductedDays()).isEqualByComparingTo("2");
        }

        // 경계 바로 위: 다음 기간 몫이 −상한을 넘으면 다음 기간 기준 문구로 막는다.
        @Test
        @DisplayName("기산일을 걸친 휴가의 다음 기간 몫이 상한을 넘으면 신청할 수 없다")
        void cannotApplyWhenNextPeriodShareExceedsLimit() {
            // given: 다음 기간 19.5일 예약(예약 가능 1.5일)
            useDays(nextPeriod, "19.5");

            // when & then: 기산일을 걸친 휴가는 "다음 연차 기간(기산일부터) ... 예약 가능 1.5일"로 거부
            assertThatThrownBy(() -> apply(fridayBeforeAnchor, tuesdayAfterAnchor))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                        assertThat(ex.getMessage()).isEqualTo("다음 연차 기간(" + anchorDate
                                + "부터) 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 2일 / 예약 가능 1.5일)");
                    });
        }

        // 기산일 뒤에만 있는 휴가(다음 기간 예약)도 예상치에서 상한까지만 된다.
        @Test
        @DisplayName("다음 기간 예약도 예상치에서 상한까지다")
        void nextPeriodReservationLimitedToExpectedPlusLimit() {
            // given: 다음 기간 20일 예약
            useDays(nextPeriod, "20"); // 예약 가능 −4 + 5 = 1일
            // when & then: 기산일 뒤 화요일 1일은 다음 기간 휴가로 신청된다
            assertThat(apply(tuesdayAfterAnchor, tuesdayAfterAnchor).getAppliedYear()).isEqualTo(nextPeriod);
            // given: 그 예약이 승인되었다고 보고 1일 더 사용 처리
            useDays(nextPeriod, "1"); // 그 예약이 승인됨 → 예약 가능 −5 + 5 = 0일

            // when & then: 그다음 날 1일 예약은 "예약 가능 0일"로 거부
            assertThatThrownBy(() -> apply(tuesdayAfterAnchor.plusDays(1), tuesdayAfterAnchor.plusDays(1)))
                    .hasMessage("다음 연차 기간(" + anchorDate + "부터) 당겨쓸 수 있는 연차는 최대 5일입니다. (차감 1일 / 예약 가능 0일)");
        }
    }

    // 마이너스 허용을 끄면 상한은 쓰지 않고 예전처럼 잔여 0(다음 기간은 예상치)까지만
    @Nested
    @DisplayName("마이너스 허용이 꺼져 있으면(예전과 같음)")
    class BorrowingDisabled {

        // 마이너스 연차 허용을 끈다
        @BeforeEach
        void disableBorrowing() {
            ReflectionTestUtils.setField(policy, "allowNegative", false);
        }

        // 허용이 꺼져 있으면 상한과 상관없이 잔여 0 아래로 신청할 수 없고 예전 문구를 쓴다.
        @Test
        @DisplayName("잔여 0 아래로는 신청할 수 없고 상한은 쓰지 않는다")
        void cannotGoBelowZeroAndLimitIsUnused() {
            // given: 잔여 0
            useDays(currentPeriod, "15");

            // when & then: 1일 신청은 "잔여 연차가 부족합니다"로 거부
            assertThatThrownBy(() -> apply(monday, monday))
                    .hasMessage("잔여 연차가 부족합니다. (차감 1일 / 사용 가능 0일)");
        }

        // 승인 때도 잔여 0까지만 본다.
        @Test
        @DisplayName("승인할 때도 잔여 0까지만 본다")
        void approvalAlsoChecksDownToZero() {
            // given: 잔여 1일에서 1일 결재 대기, 그사이 1일을 더 써서 잔여 0
            useDays(currentPeriod, "14");
            LeaveRequest r = apply(monday, monday);
            useDays(currentPeriod, "1");

            // when & then: 승인은 "승인 시점 잔여 연차가 부족합니다"로 거부
            assertThatThrownBy(() -> service.approve(r.getId(), hrAdmin.getId()))
                    .hasMessage("승인 시점 잔여 연차가 부족합니다. (차감 1일 / 잔여 0일)");
        }

        // 다음 기간 예약도 예상치(16일)까지만 된다.
        @Test
        @DisplayName("다음 기간 예약은 예상치까지만이다")
        void nextPeriodReservationLimitedToExpected() {
            // given: 다음 기간 16일 모두 예약
            useDays(nextPeriod, "16");

            // when & then: 기산일 뒤 1일 예약은 거부
            assertThatThrownBy(() -> apply(tuesdayAfterAnchor, tuesdayAfterAnchor))
                    .hasMessage("다음 연차 기간(" + anchorDate + "부터) 예약 가능한 연차가 부족합니다. (차감 1일 / 예약 가능 0일)");
        }

        // 2026-10-26 사용자 결정: 강제 등록은 정책에 어긋나도 되어야 한다. 예전에는 허용이 꺼져 있으면 잔여 0 아래로 막혀
        // "잔여 연차가 부족합니다"만 나왔다(2차 테스트 캡처). 이제 막지 않고 확인을 먼저 받는다.
        @Test
        @DisplayName("인사관리자 강제 등록은 잔여가 모자라도 막지 않고 확인을 받는다")
        void hrForceRegisterAsksConfirmationWhenBalanceShort() {
            // given: 잔여 0
            useDays(currentPeriod, "15");

            // when & then: 확인 없이 1일 등록하면 확인 필요 오류와 갚는 방법 안내
            assertThatThrownBy(() -> register(monday, monday, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED);
                        assertThat(ex.getMessage()).isEqualTo("잔여 연차가 부족합니다. (차감 1일 / 사용 가능 0일) "
                                + "등록하면 모자란 만큼은 당겨쓴 연차가 되어 다음 연차 기간에서 갚습니다.");
                    });
            // then: 저장 안 됨
            assertThat(requests).isEmpty();
        }

        // 확인하면 당겨쓰기가 꺼져 있어도 등록되고 잔여가 음수가 된다(다음 기간에서 갚는 마이너스 잔여).
        @Test
        @DisplayName("인사관리자 강제 등록은 확인하면 잔여 0 아래로도 등록된다")
        void hrForceRegisterGoesBelowZeroWhenConfirmed() {
            // given: 잔여 0
            useDays(currentPeriod, "15");

            // when: 확인하고 월~화 2일 등록
            LeaveRequestDtos.Response r = register(monday, monday.plusDays(1), true);

            // then: 승인 상태, 잔여 −2일
            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(balance(currentPeriod).remaining()).isEqualByComparingTo("-2");
        }

        // 잔여 안이면 지금처럼 확인 창 없이 바로 등록된다(확인이 필요한 건 모자랄 때뿐).
        @Test
        @DisplayName("잔여가 넉넉하면 강제 등록은 확인 없이 바로 등록된다")
        void forceRegisterNeedsNoConfirmationWhenBalanceEnough() {
            // given: 잔여 1일
            useDays(currentPeriod, "14");

            // when & then: 1일 등록은 확인 없이 승인 상태
            assertThat(register(monday, monday, null).status()).isEqualTo(LeaveRequestStatus.APPROVED);
        }
    }

    // 인사관리자 강제 등록: 상한을 넘으면 막지 않고 확인을 받는다(경조사 연간 횟수와 같은 확인 흐름)
    @Nested
    @DisplayName("인사관리자 강제 등록")
    class ForceRegister {

        // 강제 등록은 상한을 넘어도 막지 않지만, 확인 전에는 "상한을 넘습니다" 안내로 멈추고 저장하지 않는다.
        @Test
        @DisplayName("상한을 넘으면 막지 않고 확인을 받는다")
        void asksConfirmationInsteadOfBlockingBeyondLimit() {
            // given: 잔여 −0.5일
            useDays(currentPeriod, "15.5");

            // when & then: 확인 없이 월~금 등록하면 확인 필요 오류와 상한 안내
            assertThatThrownBy(() -> register(monday, friday, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED);
                        assertThat(ex.getMessage()).isEqualTo("당겨쓰기 한도(5일)를 넘습니다. "
                                + "당겨쓸 수 있는 연차는 최대 5일입니다. (차감 5일 / 사용 가능 4.5일)");
                    });
            // then: 저장 안 됨
            assertThat(requests).isEmpty();
        }

        // 확인하면 상한을 넘어도 등록되고 잔여는 −상한 아래로 내려간다.
        @Test
        @DisplayName("확인하면 상한을 넘어도 등록된다")
        void registersBeyondLimitWhenConfirmed() {
            // given: 잔여 −0.5일
            useDays(currentPeriod, "15.5");

            // when: 확인하고 월~금 등록
            LeaveRequestDtos.Response r = register(monday, friday, true);

            // then: 승인 상태, 잔여 −5.5일
            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(balance(currentPeriod).remaining()).isEqualByComparingTo("-5.5");
        }

        // 상한 안이면 확인 없이 바로 등록된다.
        @Test
        @DisplayName("상한 안이면 확인 없이 등록된다")
        void registersWithoutConfirmationWithinLimit() {
            // given: 잔여 0
            useDays(currentPeriod, "15");

            // when & then: 확인 없이 월~금 등록이 승인 상태로 된다
            assertThat(register(monday, friday, null).status()).isEqualTo(LeaveRequestStatus.APPROVED);
        }
    }

    // 기간(연도)별 잔액, 없으면 만든다
    private LeaveBalance balance(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }

    // 그 기간에 이만큼 쓴 것으로 더한다
    private void useDays(int year, String days) {
        balance(year).addUsed(new BigDecimal(days));
    }

    // 직원 연차 신청 후 저장된 신청
    private LeaveRequest apply(LocalDate start, LocalDate end) {
        LeaveRequestDtos.Response r = service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, start, end, "사유"));
        return requests.get(r.id());
    }

    // 인사관리자 강제 등록(acknowledged: 상한 초과 확인 여부)
    private LeaveRequestDtos.Response register(LocalDate start, LocalDate end, Boolean acknowledged) {
        return service.register(hrAdmin.getId(), new LeaveRequestDtos.Register(10L, ANNUAL_ID, start, end, "등록",
                null, null, null, acknowledged));
    }
}
