package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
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
import com.company.leave.mail.LeaveMail;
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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 신청할 수 있는 날짜 범위(2026-10-20 사용자 결정, 점검 M5).
 * 직원 신청은 오늘부터, 모든 종류가 다음 연차 기간 끝까지(예약을 끄면 연차를 깎는 종류만 지금 기간 끝까지).
 * 인사관리자 등록은 바로 앞 연차 기간 시작일부터 늘 다음 기간 끝까지(앞뒤 1년, 아래쪽은 2026-11-17 점검 M2). 범위는 하루씩 세기 전에 먼저 본다.
 * 기산일(다음 입사 기념일)을 오늘부터 한 달 넘게 뒤의 월요일로 잡는다(입사 3년차).
 *
 * <p>규칙 근거: docs/policy/policy-overview.md 5장 "신청 가능 범위", docs/decisions/2026-10-20-leave-date-range.md,
 * 보안 점검 M5(docs/decisions/2026-10-14-security-review.md, 1cdcd77), 미리보기의 먼 날짜 500(docs/decisions/2026-10-28-security-review.md
 * L1). 여기의 병가·경조사는 연차를 깎지 않는 종류일 뿐이고
 * 병가의 연차 소진 조건은 걸지 않았다(날짜 범위만 본다).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 신청 날짜 범위")
class LeaveRequestServiceDateRangeTest {

    private static final long annualId = 1L;
    private static final long sickId = 2L;
    private static final long condolenceId = 3L;
    private static final LocalDate today = LocalDate.now(TestClock.CLOCK);
    /** 다음 기산일(월요일): 지금 기간은 그 전날까지 */
    private static final LocalDate anchorDate = today.plusDays(35).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    private static final LocalDate currentPeriodEnd = anchorDate.minusDays(1);
    private static final LocalDate nextPeriodEnd = anchorDate.plusYears(1).minusDays(1);
    /** 바로 앞 연차 기간의 첫날: 인사관리자 등록의 아래 한도 */
    private static final LocalDate previousPeriodStart = anchorDate.minusYears(2);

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
    private Employee hrAdmin;

    // LeaveType(code, name, deductDays, paid, halfDay, deductFromAnnual, color, sortOrder)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType sick = new LeaveType("SICK", "병가", new BigDecimal("1.0"), true, false, false, "#111", 2);
    private final LeaveType condolence = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#222", 3);

    // 공통 준비: 입사 3년차 홍길동(10)·인사관리자(11), 기본 정책(입사일 기준·다음 기간 예약 허용), 공휴일 없음, 지금 기간 부여 15일
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, workdays, policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(anchorDate.minusYears(3)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        hrAdmin = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .hireDate(LocalDate.of(2015, 1, 2)).role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hrAdmin, "id", 11L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(employeeService.getEntity(11L)).thenReturn(hrAdmin);
        lenient().when(leaveTypeService.getEntity(annualId)).thenReturn(annual);
        lenient().when(leaveTypeService.getEntity(sickId)).thenReturn(sick);
        lenient().when(leaveTypeService.getEntity(condolenceId)).thenReturn(condolence);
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

        balances.computeIfAbsent(anchorDate.getYear() - 1, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    // 위쪽 한도: 다음 연차 기간 끝까지
    @Nested
    @DisplayName("먼 미래: 다음 연차 기간 끝까지")
    class FarFuture {

        // 위쪽 경계: 다음 기간 마지막 날까지는 모든 종류가 된다(연차를 깎지 않는 종류도 같은 한도).
        // 여기의 병가도 경조사와 같은 "연차를 깎지 않는 종류"라 경조사 하나로 본다.
        @Test
        @DisplayName("연차·경조사 모두 다음 기간 마지막 날까지는 신청할 수 있다")
        void allowsAllTypesUntilEndOfNextPeriod() {
            // when & then: 연차·경조사 각각 다음 기간 마지막 날에 끝나는 신청이 결재 대기로 저장
            for (long typeId : List.of(annualId, condolenceId)) {
                LeaveRequestDtos.Response r = service.create(10L, createRequest(typeId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd));
                assertThat(r.status()).isEqualTo(LeaveRequestStatus.PENDING);
            }
        }

        // 경계 바로 위: 하루라도 넘기면 막고, 미리보기와 실제 신청이 같은 문구다(종류와 상관없이 마지막 날을 알린다).
        @Test
        @DisplayName("연차·경조사 모두 다음 기간을 하루 넘기면 미리보기와 실제 신청이 같은 문구로 막힌다")
        void rejectsOneDayPastNextPeriod() {
            // when & then: 두 종류 모두 다음 기간 끝 다음 날까지 신청하면 같은 문구로 거부
            assertThat(rejectionMessage(annualId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd.plusDays(1)))
                    .isEqualTo("미리 하는 휴가 신청은 " + nextPeriodEnd + "까지만 할 수 있습니다.");
            assertThat(rejectionMessage(condolenceId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd.plusDays(1)))
                    .isEqualTo("미리 하는 휴가 신청은 " + nextPeriodEnd + "까지만 할 수 있습니다.");
        }

        // 다음 기간 예약을 끄면 연차를 깎는 종류만 지금 기간 끝까지다(잔액을 지금·다음 두 기간으로만 나눠 관리하므로).
        @Test
        @DisplayName("다음 기간 예약을 끄면 연차는 지금 기간 끝까지, 병가는 그대로 다음 기간 끝까지")
        void annualLimitedToCurrentPeriodWhenBookingDisabled() {
            // given: 정책에서 다음 기간 예약을 끔
            ReflectionTestUtils.setField(policy, "nextPeriodReservationEnabled", false);

            // when & then: 기산일까지 걸친 연차는 지금 기간 마지막 날을 알리며 거부
            assertThat(rejectionMessage(annualId, weekdayOnOrBefore(currentPeriodEnd), anchorDate))
                    .isEqualTo("미리 하는 휴가 신청은 " + currentPeriodEnd + "까지만 할 수 있습니다.");
            // when & then: 병가는 여전히 다음 기간 끝까지 되고 그다음 날은 막힌다
            assertThat(service.eligibility(10L, sickId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd, null, null).allowed()).isTrue();
            assertThat(rejectionMessage(sickId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd.plusDays(1)))
                    .contains("미리 하는 휴가 신청은 " + nextPeriodEnd);
        }

        // 인사관리자 등록은 예약 스위치와 상관없이 다음 기간 끝까지 되고, 넘기면 막힌다.
        @Test
        @DisplayName("인사관리자 등록은 예약 스위치와 상관없이 다음 기간 끝까지 되고 넘기면 막힌다")
        void hrRegisterAlsoLimitedToEndOfNextPeriod() {
            // given: 다음 기간 예약을 끔
            ReflectionTestUtils.setField(policy, "nextPeriodReservationEnabled", false);

            // when: 인사관리자가 다음 기간 마지막 날까지 연차 등록(예외 없이 통과해야 한다)
            service.register(11L, registerRequest(annualId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd));
            // when & then: 하루 넘긴 병가 등록은 LEAVE_DATE_TOO_FAR
            assertThatThrownBy(() -> service.register(11L, registerRequest(sickId, weekdayOnOrBefore(nextPeriodEnd), nextPeriodEnd.plusDays(1))))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_TOO_FAR));
        }

        // 보안 점검 M5: 범위를 보기 전에 하루씩 세던 때 9999년·999999년 끝 신청이 수억 일을 셌다. 세기 전에 막아야 한다.
        @Test
        @DisplayName("9999년·999999년은 하루씩 세지 않고 바로 막는다")
        void rejectsVeryFarDateWithoutCounting() {
            // given: 일주일 뒤 평일 시작
            LocalDate startDate = weekdayOnOrAfter(today.plusDays(7));
            // when & then: 9999-12-31·999999-12-31에 끝나는 신청과 등록이 2초 안에 모두 거부
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                for (LocalDate endDate : List.of(LocalDate.of(9999, 12, 31), LocalDate.of(999_999, 12, 31))) {
                    assertThat(rejectionMessage(sickId, startDate, endDate)).contains("미리 하는 휴가 신청은");
                    assertThatThrownBy(() -> service.register(11L, registerRequest(sickId, startDate, endDate)))
                            .isInstanceOf(BusinessException.class);
                }
            });
            // then: 일수 계산과 공휴일 조회를 한 번도 하지 않았다
            verify(workdays, never()).computeLeaveDays(any(LocalDate.class), any(LocalDate.class), any(DayPortion.class), any(), any());
            verify(holidayRepository, never()).findByDateBetweenOrderByDateAsc(any(), any());
        }

        // 보안 점검 2026-10-28 L1: 미리보기가 날짜 범위 검사 전에 시작일의 연차 기간·잔여를 세서, 시작일이 +999999999년이면
        // 연도가 넘쳐 500 이 났다(실제 신청은 400). 미리보기도 실제 신청과 같은 "허용 안 됨 + 같은 문구"여야 한다.
        @Test
        @DisplayName("시작일이 +999999999년이어도 미리보기는 500 없이 실제 신청과 같은 문구로 막는다")
        void previewRejectsFarFutureStartWithSameMessageAsSubmit() {
            // given: 날짜가 가질 수 있는 가장 먼 날(+999999999-12-31)
            LocalDate maxDate = LocalDate.MAX;

            // when & then: 연차·병가 모두 미리보기와 실제 신청이 같은 "미리 하는 휴가 신청은 ...까지만" 문구로 거부
            assertThat(rejectionMessage(annualId, maxDate, maxDate))
                    .isEqualTo("미리 하는 휴가 신청은 " + nextPeriodEnd + "까지만 할 수 있습니다.");
            assertThat(rejectionMessage(sickId, maxDate, maxDate))
                    .isEqualTo("미리 하는 휴가 신청은 " + nextPeriodEnd + "까지만 할 수 있습니다.");
        }

        // L1 의 묶음 미리보기 쪽: 묶음도 날짜마다 기간 잔여를 먼저 세던 곳이라 같은 500 이 났다.
        @Test
        @DisplayName("묶음 미리보기에 +999999999년 날짜가 있어도 500 없이 묶음 신청과 같은 문구로 막는다")
        void batchPreviewRejectsFarDateWithSameMessageAsBatchSubmit() {
            // given: 일주일 뒤 평일 하나와 +999999999-12-31 하나를 한 묶음으로
            LocalDate nextWeekday = weekdayOnOrAfter(today.plusDays(7));
            List<DateSpan> spans = List.of(new DateSpan(nextWeekday, nextWeekday), new DateSpan(LocalDate.MAX, LocalDate.MAX));

            // when: 묶음 미리보기와 묶음 신청
            LeaveRequestDtos.ManyEligibility preview = service.eligibilityMany(10L, annualId, spans, null, null, null);
            BusinessException real = catchThrowableOfType(BusinessException.class, () -> service.createMany(10L,
                    new LeaveRequestDtos.CreateMany(annualId, spans, "사유", null, null, null)));

            // then: 둘 다 먼 날짜를 앞에 붙인 같은 문구로 막힌다
            assertThat(preview.allowed()).isFalse();
            assertThat(real).isNotNull();
            assertThat(preview.reason()).isEqualTo(real.getMessage())
                    .contains("미리 하는 휴가 신청은 " + nextPeriodEnd);
        }

        // L1 의 종류 단위 확인(종료일 없이 시작일만): 이 경로도 시작일로 기간 잔여를 세서 500 이 났다. 신청할 수 없는 먼 날이면
        // 기간을 셀 수 없으므로 오늘 기간의 잔여를 보여 준다(종류 조건 판단은 그대로).
        @Test
        @DisplayName("시작일만 준 종류 확인에 +999999999년을 줘도 500 없이 오늘 기간 잔여를 보여 준다")
        void startOnlyCheckWithFarDateShowsTodaysPeriodRemainder() {
            // when: 시작일만 +999999999-12-31 로 연차 종류 확인
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, annualId, LocalDate.MAX);

            // then: 예외 없이 오늘 기간(부여 15일)의 잔여
            assertThat(e.remainingDays()).isEqualByComparingTo("15");
        }
    }

    // 아래쪽 한도: 직원은 오늘부터, 인사관리자 등록은 하한 없음
    @Nested
    @DisplayName("지난 날짜: 직원은 오늘부터, 인사관리자 등록은 바로 앞 기간 시작일부터")
    class PastDate {

        // 직원은 오늘 전에 시작하는 휴가를 신청할 수 없다(병가 포함, 2026-10-20 결정). 지난 날짜는 인사관리자 등록으로 넣는다.
        @Test
        @DisplayName("직원은 어제 시작하는 연차와 지난 날짜의 경조사를 신청할 수 없고 미리보기와 같은 안내를 받는다")
        void rejectsStartYesterday() {
            // given: 어제
            LocalDate yesterday = today.minusDays(1);

            // when & then: 어제~오늘 연차, 1900년 경조사(연차를 깎지 않는 종류) 모두 같은 안내로 거부
            assertThat(rejectionMessage(annualId, yesterday, today)).isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
            assertThat(rejectionMessage(condolenceId, LocalDate.of(1900, 1, 2), LocalDate.of(1900, 1, 2)))
                    .isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
        }

        // 사용자 요청(2026-11-27): "인사관리자에게 등록을 요청하세요"는 인사관리자 본인에게는 등록을 못 하는 것처럼 읽힌다.
        // 인사관리자(시스템 관리자 포함)의 본인 신청에는 휴가 관리 › 휴가 직접 등록으로 가라고 안내한다.
        @Test
        @DisplayName("인사관리자가 본인 신청에서 지난 날짜를 고르면 휴가 직접 등록으로 안내한다")
        void hrAdminPastDateGuidesToDirectRegister() {
            // given: 어제
            LocalDate yesterday = today.minusDays(1);

            // when: 인사관리자(11) 본인의 어제~오늘 연차 미리보기
            LeaveRequestDtos.Eligibility preview = service.eligibility(11L, annualId, yesterday, today, null, null);

            // then: 막히고, 휴가 직접 등록 안내
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).isEqualTo(LeaveRequestService.ADMIN_PAST_DATE_MESSAGE)
                    .contains("휴가 직접 등록");
        }

        // 경계: 오늘 시작은 범위에 걸리지 않는다. 고정 시계의 오늘(2026-10-21)이 수요일이라 신청 가능까지 늘 확인한다.
        @Test
        @DisplayName("오늘 시작하는 신청은 날짜 범위에 걸리지 않는다")
        void allowsToday() {
            // given: 고정 시계의 오늘은 평일(수요일)
            assertThat(today.getDayOfWeek()).isEqualTo(DayOfWeek.WEDNESDAY);

            // when: 오늘 병가 미리보기
            LeaveRequestDtos.Eligibility e = service.eligibility(10L, sickId, today, today, null, null);

            // then: 지난 날짜 안내 없이 신청 가능
            assertThat(e.allowed()).isTrue();
            assertThat(e.reason()).isNull();
        }

        // 입사일 상한(오늘)이 생기기 전에 만든 미래 입사 계정은 오늘 신청이 입사 전이 된다. 직원 신청도 입사일 하한을 따른다(2026-11-10).
        @Test
        @DisplayName("입사일이 앞날로 남아 있는 직원은 입사일 전 날짜를 신청할 수 없다")
        void rejectsStartBeforeFutureHireDate() {
            // given: 입사일이 일주일 뒤 무렵 평일인 직원
            LocalDate hireDate = weekdayOnOrAfter(today.plusDays(7));
            employeeService.getEntity(10L).changeHireDate(hireDate);

            // when & then: 오늘 연차는 미리보기와 실제 신청 모두 입사일 안내로 거부
            assertThat(rejectionMessage(annualId, today, today))
                    .isEqualTo(LeaveRequestService.beforeHireDateMessage(hireDate));
        }

        // 점검 M2: 부여 작업은 바로 앞 기간의 당겨쓴 연차만 지금 기간으로 넘긴다. 그보다 오래된 날짜를 받으면 그 기간 잔여만 바뀌고
        // 지금 잔여에는 반영되지 않았다. 경계는 바로 앞 기간 첫날: 그날은 되고 하루 전은 막는다(연차를 깎지 않는 병가도 같다).
        @Test
        @DisplayName("인사관리자 등록은 바로 앞 연차 기간 첫날까지만 받고 그 전날은 막는다")
        void hrRegisterLimitedToStartOfPreviousPeriod() {
            // given: 바로 앞 기간 첫날 이후 첫 평일과 그 기간 시작 전날(평일)
            LocalDate firstAllowed = weekdayOnOrAfter(previousPeriodStart);
            LocalDate dayBefore = weekdayOnOrBefore(previousPeriodStart.minusDays(1));

            // when: 바로 앞 기간 첫 평일에 병가 등록
            LeaveRequestDtos.Response r = service.register(11L, registerRequest(sickId, firstAllowed, firstAllowed));

            // then: 승인 상태로 등록된다
            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            // when & then: 그 전 기간 날짜의 연차·병가는 바로 앞 기간 시작일 안내로 거부
            for (long typeId : List.of(annualId, sickId)) {
                assertThatThrownBy(() -> service.register(11L, registerRequest(typeId, dayBefore, dayBefore)))
                        .isInstanceOfSatisfying(BusinessException.class, ex -> {
                            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                            assertThat(ex.getMessage())
                                    .isEqualTo(LeaveRequestService.beforePreviousPeriodMessage(previousPeriodStart));
                        });
            }
        }

        // 인사관리자 등록은 지난 날짜도 된다(아래 한도는 입사일과 바로 앞 기간 시작일). 승인 상태로 들어가는 것은 ForceRegisterTest 가 본다.
        // 지난 날짜 등록은 결재를 거친 것이 아니라 기록을 넣은 것이라 승인 안내가 아닌 등록 전용 메일을 보낸다(2026-10-23 사용자 답변).
        // 오늘 이후 등록은 지금 메일 그대로다. 경계는 오늘: 오늘 시작은 지난 날짜가 아니다.
        @Test
        @DisplayName("지난 날짜 등록은 등록 전용 메일을, 오늘 시작 등록은 지금 메일을 보낸다")
        void onlyPastDateRegisterSendsRegisterMail() {
            // given: 열흘 전 무렵의 평일
            LocalDate pastWeekday = weekdayOnOrBefore(today.minusDays(10));

            // when: 인사관리자가 지난 평일 병가와 오늘 병가를 차례로 등록
            service.register(11L, registerRequest(sickId, pastWeekday, pastWeekday));
            service.register(11L, registerRequest(sickId, today, today));

            // then: 앞 메일은 지난 날짜 등록 안내(등록 완료), 뒤 메일은 지금처럼 승인 완료 안내
            ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, atLeast(0)).publishEvent(captor.capture());
            List<LeaveMail> mails = captor.getAllValues().stream()
                    .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
            assertThat(mails).hasSize(2);
            assertThat(mails.get(0).text()).contains("지난 날짜의 휴가 사용을 기록했습니다").contains("처리 상태: 등록 완료");
            assertThat(mails.get(1).text()).contains("아래 휴가 내역은 승인 완료 상태입니다.").doesNotContain("지난 날짜");
        }

        // 묶음 신청은 하나라도 걸리면 전부 막고, 걸린 날짜를 앞에 붙여 알려 준다(docs/decisions/2026-10-14-multi-date-selection.md).
        @Test
        @DisplayName("여러 묶음 중 지난 날짜가 있으면 그 날짜를 앞에 붙인 안내로 전부 막는다")
        void rejectsWholeBatchWithPastDate() {
            // given: 사흘 전 무렵의 평일 하나와 일주일 뒤 평일 하나를 한 묶음으로
            LocalDate pastWeekday = weekdayOnOrBefore(today.minusDays(3));
            LocalDate nextWeekday = weekdayOnOrAfter(today.plusDays(7));
            List<DateSpan> spans = List.of(new DateSpan(pastWeekday, pastWeekday), new DateSpan(nextWeekday, nextWeekday));
            String expected = new DateSpan(pastWeekday, pastWeekday).label() + ": " + LeaveRequestService.PAST_DATE_MESSAGE;

            // when: 묶음 미리보기와 묶음 신청
            LeaveRequestDtos.ManyEligibility preview = service.eligibilityMany(10L, sickId, spans, null, null, null);
            BusinessException real = catchThrowableOfType(BusinessException.class, () -> service.createMany(10L,
                    new LeaveRequestDtos.CreateMany(sickId, spans, "사유", null, null, null)));

            // then: 둘 다 같은 "날짜: 지난 날짜 안내"로 막히고 아무것도 저장되지 않음
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).isEqualTo(expected);
            assertThat(real.getMessage()).isEqualTo(expected);
            assertThat(requests).isEmpty();
        }
    }

    // 회계연도 기준이면 연차 기간이 달력 연도라 위쪽 한도는 다음 해 12-31이다.
    @Test
    @DisplayName("회계연도 기준이면 다음 회계연도 끝까지 되고 그다음 날부터 막힌다")
    void fiscalYearBasisAllowsUntilNextFiscalYearEnd() {
        // given: 정책을 회계연도 기준으로
        ReflectionTestUtils.setField(policy, "grantBasis", GrantBasis.FISCAL_YEAR);
        LocalDate nextFiscalYearEnd = LocalDate.of(today.getYear() + 1, 12, 31);

        // when & then: 다음 해 12-31까지 병가는 되고 그다음 날은 막힌다. 지난 날짜 막기는 그대로
        assertThat(service.eligibility(10L, sickId, weekdayOnOrBefore(nextFiscalYearEnd), nextFiscalYearEnd, null, null).allowed())
                .isTrue();
        assertThat(rejectionMessage(sickId, weekdayOnOrBefore(nextFiscalYearEnd), nextFiscalYearEnd.plusDays(1)))
                .isEqualTo("미리 하는 휴가 신청은 " + nextFiscalYearEnd + "까지만 할 수 있습니다.");
        assertThat(rejectionMessage(annualId, today.minusDays(1), today)).isEqualTo(LeaveRequestService.PAST_DATE_MESSAGE);
    }

    // 입사일이 없는 직원은 예전 동작 그대로: 연차를 깎는 종류만 달력 연도 기준(다음 해 말)까지로 막는다.
    @Test
    @DisplayName("입사일이 없으면 위쪽 한도는 예전처럼 연차를 깎는 종류에만 건다")
    void withoutHireDateBehavesAsBefore() {
        // given: 입사일 없는 직원, 5년 뒤 3월 평일
        Employee noHireDateEmployee = Employee.builder().email("nohire@company.com").passwordHash("h").name("무입사")
                .role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(noHireDateEmployee, "id", 12L);
        lenient().when(employeeService.getEntity(12L)).thenReturn(noHireDateEmployee);
        LocalDate farWeekday = weekdayOnOrAfter(LocalDate.of(today.getYear() + 5, 3, 2));

        // when & then: 병가는 되고, 연차는 "다음 해 12-31까지" 사유로 불가
        assertThat(service.eligibility(12L, sickId, farWeekday, farWeekday, null, null).allowed()).isTrue();
        assertThat(service.eligibility(12L, annualId, farWeekday, farWeekday, null, null).reason())
                .contains("미리 하는 휴가 신청은 " + LocalDate.of(today.getYear() + 1, 12, 31));
    }

    // 화면 달력은 날짜를 정렬해 보내 종료일이 앞설 수 없지만, API 를 직접 부르면 거꾸로 된 기간이 올 수 있다.
    // 날짜 범위·일수 계산보다 먼저 막아야 하고, 미리보기와 실제 신청이 같은 문구여야 한다.
    @Test
    @DisplayName("종료일이 시작일보다 하루 빠른 신청은 미리보기와 실제 신청 모두 막고 저장하지 않는다")
    void rejectsEndDateBeforeStartDate() {
        // given: 일주일 뒤 평일 시작, 종료일은 그 전날
        LocalDate startDate = weekdayOnOrAfter(today.plusDays(7));

        // when & then: 미리보기·실제 신청 모두 "종료일이 시작일보다 빠릅니다."
        assertThat(rejectionMessage(annualId, startDate, startDate.minusDays(1))).isEqualTo("종료일이 시작일보다 빠릅니다.");
        // then: 아무것도 저장하지 않았다
        verify(requestRepository, never()).save(any(LeaveRequest.class));
    }

    // --- 도구 ---

    /** 미리보기 사유와 실제 신청 예외 문구가 같은지 확인하고 그 문구를 돌려준다 */
    private String rejectionMessage(long typeId, LocalDate start, LocalDate end) {
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, typeId, start, end, null, null);
        BusinessException real = catchThrowableOfType(BusinessException.class,
                () -> service.create(10L, createRequest(typeId, start, end)));
        assertThat(preview.allowed()).isFalse();
        assertThat(real).as("실제 신청도 막힌다").isNotNull();
        assertThat(real.getMessage()).as("미리보기와 같은 문구").isEqualTo(preview.reason());
        return preview.reason();
    }

    // 직원 신청서
    private static LeaveRequestDtos.Create createRequest(long typeId, LocalDate start, LocalDate end) {
        return new LeaveRequestDtos.Create(typeId, start, end, "사유");
    }

    // 인사관리자 등록서(대상 직원 10)
    private static LeaveRequestDtos.Register registerRequest(long typeId, LocalDate start, LocalDate end) {
        return new LeaveRequestDtos.Register(10L, typeId, start, end, "등록", null, null);
    }

    /** date 가 주말이면 그 전 금요일 */
    private static LocalDate weekdayOnOrBefore(LocalDate date) {
        return date.getDayOfWeek().getValue() >= 6 ? date.with(TemporalAdjusters.previous(DayOfWeek.FRIDAY)) : date;
    }

    /** date 가 주말이면 다음 월요일 */
    private static LocalDate weekdayOnOrAfter(LocalDate date) {
        return date.getDayOfWeek().getValue() >= 6 ? date.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) : date;
    }
}
