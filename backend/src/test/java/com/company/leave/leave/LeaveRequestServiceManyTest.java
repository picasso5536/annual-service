package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 달력에서 여러 날짜를 골라 신청(이어진 묶음마다 신청 한 건). 묶음마다 단건 신청과 같은 검증을 하고,
 * 앞 묶음의 차감을 다음 묶음의 잔액 검사에 넣으며, 걸린 묶음은 날짜를 붙여 알린다.
 * 입사 기념일은 신청 주보다 반년쯤 뒤라 모든 묶음이 같은 연차 기간이다.
 *
 * <p>규칙 출처: policy-overview 5장 "날짜 고르기", 결정 기록 docs/decisions/2026-10-14-multi-date-selection.md
 * (commit a0b2dff). 묶음 신청은 전부 되거나 전부 안 되며(all-or-nothing), 오류 문구 앞에 걸린 날짜("6/2 ~ 6/3: ")를 붙인다.
 * 금지 기간(블랙아웃)을 여러 묶음으로 등록할 때의 기존 휴가 처리와 사유 길이(보안 점검 L1)도 여기서 본다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("여러 날짜 묶음 신청")
class LeaveRequestServiceManyTest {

    private static final long ANNUAL_ID = 1L;
    private static final long HALF_ID = 2L;
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK);
    /** 3주 뒤 월요일부터 한 주(월~금). */
    private static final LocalDate monday = LocalDate.now(TestClock.CLOCK).plusWeeks(3).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    private static final LocalDate tuesday = monday.plusDays(1);
    private static final LocalDate wednesday = monday.plusDays(2);
    private static final LocalDate thursday = monday.plusDays(3);
    private static final LocalDate friday = monday.plusDays(4);
    private static final LocalDate hiredOn = monday.plusMonths(6).minusYears(5);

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
    private Employee employee;
    private int period;

    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);

    // 입사 약 4년 6개월 된 10번 직원, 기본 정책(입사일 기준·마이너스 불가), 공휴일 없음, 이번 기간 15일 부여.
    // 저장된 신청은 Map 에 쌓여 다음 묶음의 결재 대기 합계에 잡힌다.
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService, PERIODS,
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(hiredOn).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        ReflectionTestUtils.setField(annual, "id", ANNUAL_ID);
        ReflectionTestUtils.setField(morningHalf, "id", HALF_ID);
        lenient().when(employeeService.getEntity(10L)).thenReturn(employee);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(annual);
        lenient().when(leaveTypeService.getEntity(HALF_ID)).thenReturn(morningHalf);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        // 저장된 결재 대기 신청의 차감 합계(앞 묶음이 저장되면 다음 묶음에서 보인다)
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenAnswer(inv -> requests
                .values().stream()
                .filter(r -> r.getStatus() == LeaveRequestStatus.PENDING
                        && r.getAppliedYear() == inv.<Integer>getArgument(1))
                .map(LeaveRequest::getDeductedDays)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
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

        period = PERIODS.yearOf(hiredOn, monday, policy);
        balances.computeIfAbsent(period, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    // 이번 기간 부여 일수를 바꾼다(사용·소멸 0이라 곧 잔여)
    private void givenGranted(String days) {
        balances.get(period).setGranted(new BigDecimal(days));
    }

    private static DateSpan span(LocalDate start, LocalDate end) {
        return new DateSpan(start, end);
    }

    // 여러 묶음 신청 본문(사유·시간·규정 등은 없음)
    private LeaveRequestDtos.CreateMany manyRequest(long typeId, DateSpan... spans) {
        return new LeaveRequestDtos.CreateMany(typeId, List.of(spans), null, null, null, null);
    }

    // 오류 문구 앞에 붙는 날짜 표기("6/2")
    private static String dateLabel(LocalDate d) {
        return d.getMonthValue() + "/" + d.getDayOfMonth();
    }

    // 떨어진 날짜는 건을 나눠 저장하고, 결재·알림도 건마다 따로다.
    @Test
    @DisplayName("떨어진 묶음 둘은 신청 두 건이 되고 각각 결재 대기다")
    void twoSeparateSpansBecomeTwoPendingRequests() {
        // when: 월~화, 목 두 묶음으로 연차 신청
        List<LeaveRequestDtos.Response> created = service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, tuesday), span(thursday, thursday)));

        // then: 신청 두 건(월 시작 2일, 목 시작 1일), 둘 다 결재 대기
        assertThat(created).hasSize(2);
        assertThat(requests.values()).extracting(LeaveRequest::getStartDate).containsExactly(monday, thursday);
        assertThat(requests.values()).extracting(LeaveRequest::getDeductedDays)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("2"), new BigDecimal("1"));
        assertThat(requests.values()).allMatch(r -> r.getStatus() == LeaveRequestStatus.PENDING);
    }

    // 떨어진 날짜를 한 번에 신청하면 신청 메일은 날짜마다인데 첫 날짜 메일에 나머지가 답장으로 붙는다(2026-10-26 사용자 결정).
    // 앱 알림·결재는 지금처럼 건마다다. 나중에 건마다 오는 승인 메일도 같은 대화에 붙도록, 건마다 묶음의 첫 신청 ID 를 남긴다.
    @Test
    @DisplayName("떨어진 묶음 신청은 첫 날짜 메일에 나머지를 답장으로 보내고 건마다 묶음을 남긴다")
    void separateSpansMailRepliesToFirstDateAndRecordsGroup() {
        // when: 월, 목 두 묶음으로 연차 신청
        service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, monday), span(thursday, thursday)));

        // then: 두 건 모두 첫 신청(1000번)의 묶음, 신청자 메일은 월요일 건(첫 메일)과 목요일 건(답장), 접수 알림은 건마다.
        // 제목은 메일마다 그 건의 날짜만(2026-10-26 M-02 피드백)
        assertThat(requests.values()).extracting(LeaveRequest::getBatchRootId).containsExactly(1000L, 1000L);
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).hasSize(2);
        assertThat(mails).allSatisfy(m -> assertThat(m.to()).containsExactly("user@company.com"));
        assertThat(mails.get(0).subject()).endsWith(" " + dateLabel(monday));
        assertThat(mails.get(1).subject()).startsWith("RE: ").endsWith(" " + dateLabel(thursday));
        assertThat(mails.get(0).text()).contains("휴가 기간: " + monday).doesNotContain("건수:");
        assertThat(mails.get(1).inReplyTo()).isEqualTo(mails.get(0).messageId());
        assertThat(mails.get(1).text()).contains("휴가 기간: " + thursday);
        verify(notificationService, times(2)).notify(eq(10L), eq("LEAVE_SUBMITTED"), any(), any(), any());
    }

    // 2026-10-27 M-08 피드백: 인사관리자가 같은 직원의 떨어진 날짜를 한 번에 등록해도 직원 묶음 신청처럼 묶는다.
    // 예전에는 묶음을 남기지 않아 날짜마다 새 메일이었고, 나중 취소 메일도 각자 대화로 흩어졌다.
    @Test
    @DisplayName("인사관리자의 떨어진 날짜 묶음 등록도 첫 날짜 메일에 나머지를 답장으로 보내고 묶음을 남긴다")
    void hrSeparateSpansRegistrationAlsoRepliesToFirstDateMail() {
        // given: 인사관리자 11번
        Employee hr = Employee.builder().email("hr@company.com").passwordHash("h").name("김인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 11L);
        lenient().when(employeeService.getEntity(11L)).thenReturn(hr);

        // when: 월, 목 두 묶음을 직원 10번에게 등록
        service.registerMany(11L, new LeaveRequestDtos.RegisterMany(10L, ANNUAL_ID, List.of(span(monday, monday), span(thursday, thursday)),
                null, null, null, null, null));

        // then: 두 건 모두 승인 상태로 첫 등록(1000번)의 묶음
        assertThat(requests.values()).extracting(LeaveRequest::getBatchRootId).containsExactly(1000L, 1000L);
        assertThat(requests.values()).allMatch(r -> r.getStatus() == LeaveRequestStatus.APPROVED);
        // then: 직원 메일은 월요일 건(첫 메일, 제목은 그 날짜)과 목요일 건(답장)
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).subject()).endsWith(" " + dateLabel(monday));
        assertThat(mails.get(0).text()).contains("함께 등록한 다른 날짜는 이 메일에 답장으로");
        assertThat(mails.get(1).subject()).startsWith("RE: ").endsWith(" " + dateLabel(thursday));
        assertThat(mails.get(1).inReplyTo()).isEqualTo(mails.get(0).messageId());
    }

    // 묶음 하나뿐이면 단건 신청과 같다: 묶음 대화를 만들지 않는다.
    @Test
    @DisplayName("묶음이 하나면 묶음을 남기지 않고 평소 신청 메일을 보낸다")
    void singleSpanSendsNormalMailWithoutGroup() {
        // when: 월~화 한 묶음으로 연차 신청
        service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, tuesday)));

        // then: 묶음 없음, 신청자 메일은 평소 기간 표기
        assertThat(requests.values()).extracting(LeaveRequest::getBatchRootId).containsOnlyNulls();
        assertThat(leaveMails()).singleElement().satisfies(m -> assertThat(m.text())
                .contains("휴가 기간: " + monday + " ~ " + tuesday).doesNotContain("건수:"));
    }

    // 발행된 이벤트 중 휴가 결재 메일만 순서대로
    private List<LeaveMail> leaveMails() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
    }

    // 앞 묶음의 차감을 뒤 묶음 잔액 검사에 넣으므로, 처리 순서가 날짜순이어야 결과(어느 날짜가 막히는지)가 일정하다.
    @Test
    @DisplayName("보낸 순서와 상관없이 날짜순으로 신청한다")
    void appliesInDateOrderRegardlessOfInputOrder() {
        // when: 목~금을 먼저, 월을 나중에 보냄
        service.createMany(10L, manyRequest(ANNUAL_ID, span(thursday, friday), span(monday, monday)));

        // then: 월 신청이 먼저 저장되고 목 신청이 뒤에 저장됨
        assertThat(requests.values()).extracting(LeaveRequest::getStartDate).containsExactly(monday, thursday);
    }

    // 묶음마다 따로 보면 각각 통과하지만 합치면 잔여를 넘는다. 앞 묶음을 결재 대기로 쳐서 막아야 한다.
    @Test
    @DisplayName("뒤 묶음이 앞 묶음까지 합쳐 잔여를 넘으면 그 날짜를 붙여 거부한다")
    void rejectsWithDateWhenLaterSpanExceedsBalanceWithEarlierOnes() {
        // given: 잔여 3일
        givenGranted("3");

        // when & then: 월~화(2일) + 목~금(2일) = 4일 → 잔여 부족, 문구 앞에 걸린 묶음 "목 ~ 금: "
        assertThatThrownBy(() -> service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, tuesday), span(thursday, friday))))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE);
                    assertThat(ex.getMessage()).startsWith(dateLabel(thursday) + " ~ " + dateLabel(friday) + ": ");
                });
    }

    // 묶음이 하나면 어느 날짜인지 분명하므로 단건 신청과 같은 문구를 쓴다.
    @Test
    @DisplayName("묶음 하나면 사유 앞에 날짜를 붙이지 않는다")
    void singleSpanErrorHasNoDatePrefix() {
        // given: 잔여 1일
        givenGranted("1");

        // when & then: 월~화 2일 신청은 날짜 없이 "잔여 연차가 부족합니다…"
        assertThatThrownBy(() -> service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, tuesday))))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).startsWith("잔여 연차가 부족합니다"));
    }

    // 미리보기(/eligibility/batch)도 실제 신청처럼 앞 묶음을 결재 대기로 친다(plan(..., extraPending)).
    @Test
    @DisplayName("미리보기는 앞 묶음의 차감을 결재 대기에 더해 신청 후 잔여를 차례로 줄인다")
    void previewAddsEarlierSpansToPendingAndReducesRemainingInTurn() {
        // given: 잔여 5일
        givenGranted("5");

        // when: 월~화, 목~금 두 묶음 미리보기
        LeaveRequestDtos.ManyEligibility e = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(span(monday, tuesday), span(thursday, friday)), null, null, null);

        // then: 첫 묶음은 대기 0·신청 후 3일, 둘째 묶음은 대기 2(앞 묶음)·신청 후 1일, 아무것도 저장 안 함
        assertThat(e.allowed()).isTrue();
        assertThat(e.items()).hasSize(2);
        assertThat(e.items().get(0).pendingDays()).isEqualByComparingTo("0");
        assertThat(e.items().get(0).remainingAfter()).isEqualByComparingTo("3");
        assertThat(e.items().get(1).pendingDays()).isEqualByComparingTo("2");
        assertThat(e.items().get(1).remainingAfter()).isEqualByComparingTo("1");
        assertThat(requests).as("미리보기는 저장하지 않는다").isEmpty();
    }

    // 미리보기는 걸린 묶음에서 멈추고 그 날짜를 알려 준다(뒤 묶음은 계산하지 않음).
    @Test
    @DisplayName("미리보기에서 뒤 묶음이 잔여를 넘으면 불가와 그 날짜를 알려 주고 멈춘다")
    void previewStopsWithIneligibleDateWhenLaterSpanExceedsBalance() {
        // given: 잔여 3일
        givenGranted("3");

        // when: 월~화(2일), 목~금(2일), 다음 주 월(1일) 세 묶음 미리보기
        LeaveRequestDtos.ManyEligibility e = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(span(monday, tuesday), span(thursday, friday), span(friday.plusDays(3), friday.plusDays(3))), null, null, null);

        // then: 불가, 사유는 "목 ~ 금: 잔여 연차가 부족합니다…", 결과 항목은 걸린 묶음까지 2개
        assertThat(e.allowed()).isFalse();
        assertThat(e.reason()).startsWith(dateLabel(thursday) + " ~ " + dateLabel(friday) + ": 잔여 연차가 부족합니다");
        assertThat(e.items()).hasSize(2);
    }

    // 반차·시간차는 날짜 하나만(policy-overview 5장). 여러 묶음으로 나눠 보내도 안 된다.
    @Test
    @DisplayName("반차는 날짜 하나만 신청할 수 있다")
    void halfDayAllowsOnlyOneDate() {
        // when & then: 월·수 두 날짜 오전 반차는 거부
        assertThatThrownBy(() -> service.createMany(10L, manyRequest(HALF_ID, span(monday, monday), span(wednesday, wednesday))))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("반차·시간차는 날짜 하나만"));
        // then: 하나도 저장되지 않음
        assertThat(requests).isEmpty();
    }

    // 같은 날이 두 묶음에 들어가면 같은 날 휴가가 두 번 저장된다. 묶음끼리 겹치면 통째로 거부한다.
    @Test
    @DisplayName("겹치는 묶음은 받지 않는다")
    void rejectsOverlappingSpans() {
        // when & then: 월~수와 수~금(수요일이 겹침) → "고른 날짜가 겹칩니다…"
        assertThatThrownBy(() -> service.createMany(10L, manyRequest(ANNUAL_ID, span(monday, wednesday), span(wednesday, friday))))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).startsWith("고른 날짜가 겹칩니다"));
        // then: 하나도 저장되지 않음
        assertThat(requests).isEmpty();
    }

    // 한 번 신청에 받는 묶음은 31개까지다(화면 달력엔 이 제한이 없어 API 가 막는다). 따로 낸 신청과는 합쳐 세지 않는다.
    // 32번째 묶음에서 앞 31건만 저장되면 안 되고 통째로 거부해야 한다.
    @Test
    @DisplayName("한 번에 32묶음을 신청하면 통째로 거부하고 하나도 저장하지 않는다")
    void rejectsMoreThanMaxSpansInOneRequest() {
        // given: 이틀 간격 하루짜리 32묶음(31묶음 한도 + 1)
        DateSpan[] spans = java.util.stream.IntStream.range(0, DateSpan.MAX_SPANS + 1)
                .mapToObj(i -> span(monday.plusDays(2L * i), monday.plusDays(2L * i)))
                .toArray(DateSpan[]::new);

        // when & then: "한 번에 최대 31묶음까지 신청할 수 있습니다."
        assertThatThrownBy(() -> service.createMany(10L, manyRequest(ANNUAL_ID, spans)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("한 번에 최대 31묶음까지 신청할 수 있습니다.");
                });
        // then: 하나도 저장되지 않음
        assertThat(requests).isEmpty();
    }

    // 한 휴가가 여러 금지 묶음에 걸쳐도 반려·알림은 한 번만이어야 한다(묶음마다 처리하면 중복 처리).
    @Test
    @DisplayName("금지 기간 여러 묶음에 걸친 휴가는 한 번만 처리하고 유지 목록에 남기지 않는다")
    void leaveAcrossSeveralBlackoutSpansIsHandledOnceAndNotKept() {
        // given: 월~금 결재 대기 휴가 하나가 금지 묶음 월·목 둘 다에 걸친다
        LeaveRequest overlappingLeave = new LeaveRequest(employee, annual, monday, friday, new BigDecimal("5"), new BigDecimal("5"), period, null);
        ReflectionTestUtils.setField(overlappingLeave, "id", 77L);
        when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of(overlappingLeave));

        // when: "승인된 휴가만 유지" 방식으로 월·목 금지 기간 처리 계획
        LeaveRequestService.BlackoutPlan plan = service.planBlackouts(
                List.of(span(monday, monday), span(thursday, thursday)), BlackoutConflictMode.KEEP_APPROVED);

        // then: 반려 목록에 한 번만, 유지(경고) 목록에는 없음
        assertThat(plan.reject()).containsExactly(overlappingLeave);
        assertThat(plan.kept()).isEmpty();
    }

    // 전에는 사유에 묶음을 모두 늘어놓아 15~20묶음이면 500자(반려·취소 사유, 알림 문구 컬럼)를 넘어 저장이 실패했다(보안 점검 L1).
    // 그래서 "첫 기간 외 N묶음"으로 줄인다.
    @Test
    @DisplayName("금지 기간 31묶음과 100자 이름이어도 반려 사유와 알림은 500자를 넘지 않는다")
    void blackoutRejectReasonStaysWithin500CharsFor31Spans() {
        // given: 이름 100자인 인사관리자(20번), 월~금 결재 대기 휴가, 이틀 간격 하루짜리 금지 묶음 31개(최대)
        Employee hr = Employee.builder().email("hr@company.com").passwordHash("h").name("김".repeat(100))
                .hireDate(hiredOn).role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 20L);
        when(employeeService.getEntity(20L)).thenReturn(hr);
        LeaveRequest leaveRequest = new LeaveRequest(employee, annual, monday, friday, new BigDecimal("5"), new BigDecimal("5"), period, null);
        ReflectionTestUtils.setField(leaveRequest, "id", 77L);
        when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of(leaveRequest));
        List<DateSpan> spans = java.util.stream.IntStream.range(0, DateSpan.MAX_SPANS)
                .mapToObj(i -> span(monday.plusDays(2L * i), monday.plusDays(2L * i))).toList();
        org.mockito.ArgumentCaptor<String> message = org.mockito.ArgumentCaptor.forClass(String.class);

        // when: 이름 100자 금지 기간을 31묶음으로 저장(승인된 휴가만 유지)
        service.applyBlackouts("가".repeat(100), spans, BlackoutConflictMode.KEEP_APPROVED, 20L);

        // then: 결재 대기 휴가는 자동 반려, 사유는 500자 이하로 "첫 기간 외 30묶음"과 이름을 담음
        assertThat(leaveRequest.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
        assertThat(leaveRequest.getRejectReason()).hasSizeLessThanOrEqualTo(500)
                .contains(monday + " ~ " + monday + " 외 30묶음").contains("가".repeat(100));
        // then: 신청자에게 간 알림 문구도 500자 이하
        org.mockito.Mockito.verify(notificationService)
                .notify(org.mockito.ArgumentMatchers.eq(10L), any(), any(), message.capture(), any());
        assertThat(message.getValue()).hasSizeLessThanOrEqualTo(500);
    }

    // 금지 기간 이름표: 하나면 "시작 ~ 끝", 여럿이면 "첫 기간 외 N묶음"(사유·알림 길이를 묶음 수와 상관없이 짧게)
    @Test
    @DisplayName("금지 기간 이름표는 묶음 하나면 그 기간만 여럿이면 첫 기간과 나머지 수다")
    void blackoutLabelIsSinglePeriodOrFirstPlusRestCount() {
        // when & then: 월~금 한 묶음 → "월 ~ 금", 세 묶음 → "월 ~ 화 외 2묶음"
        assertThat(LeaveRequestService.spansLabel(List.of(span(monday, friday)))).isEqualTo(monday + " ~ " + friday);
        assertThat(LeaveRequestService.spansLabel(List.of(span(monday, tuesday), span(thursday, thursday), span(friday, friday))))
                .isEqualTo(monday + " ~ " + tuesday + " 외 2묶음");
    }
}
