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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServiceConsecutiveLimitTest {

    private static final long ANNUAL_ID = 1L;
    private static final long HALF_ID = 2L;
    private static final long SPECIAL_ID = 3L;
    private static final LeavePeriodCalculator PERIODS =
            new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                    com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK);
    private static final LocalDate 월 =
            LocalDate.now(TestClock.CLOCK).plusWeeks(3).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    private static final LocalDate 화 = 월.plusDays(1);
    private static final LocalDate 수 = 월.plusDays(2);
    private static final LocalDate 목 = 월.plusDays(3);
    private static final LocalDate 금 = 월.plusDays(4);
    private static final LocalDate 다음_월 = 월.plusWeeks(1);
    private static final LocalDate 다음_화 = 화.plusWeeks(1);
    private static final LocalDate 다음_수 = 수.plusWeeks(1);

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
    private Employee 직원;

    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final LeaveType 오전반차 = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
    private final LeaveType 경조사 = new LeaveType("SPECIAL", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 3);

    // 입사 약 4년 6개월 된 10번 직원, 기본 정책에 최대 연속 5일, 이번 기간 15일 부여.
    // 저장된 신청은 Map 에 쌓여 겹침·연속 조회(findActiveOverlapping)와 결재 대기 합계에 잡힌다.
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService, PERIODS,
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173")),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(월.plusMonths(6).minusYears(5)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        ReflectionTestUtils.setField(연차, "id", ANNUAL_ID);
        ReflectionTestUtils.setField(오전반차, "id", HALF_ID);
        ReflectionTestUtils.setField(경조사, "id", SPECIAL_ID);
        ReflectionTestUtils.setField(policy, "maxConsecutiveDays", 5);
        lenient().when(employeeService.getEntity(10L)).thenReturn(직원);
        lenient().when(leaveTypeService.getEntity(ANNUAL_ID)).thenReturn(연차);
        lenient().when(leaveTypeService.getEntity(HALF_ID)).thenReturn(오전반차);
        lenient().when(leaveTypeService.getEntity(SPECIAL_ID)).thenReturn(경조사);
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

        int 기간 = PERIODS.yearOf(직원.getHireDate(), 월, policy);
        balances.computeIfAbsent(기간, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    // 이미 있는 휴가(상태를 정해 Map 에 넣는다)
    private LeaveRequest 기존(LeaveType type, LocalDate start, LocalDate end, String days, LeaveRequestStatus status) {
        int year = PERIODS.yearOf(직원.getHireDate(), start, policy);
        BigDecimal deducted = type.isDeductFromAnnual() ? new BigDecimal(days) : BigDecimal.ZERO;
        LeaveRequest r = new LeaveRequest(직원, type, start, end, new BigDecimal(days), deducted, year, "기존");
        ReflectionTestUtils.setField(r, "id", 1000L + requests.size());
        if (status == LeaveRequestStatus.APPROVED) {
            r.approve(직원, TestClock.CLOCK.instant());
        } else if (status == LeaveRequestStatus.REJECTED) {
            r.reject(직원, "반려", TestClock.CLOCK.instant());
        } else if (status == LeaveRequestStatus.CANCELLED) {
            r.cancel();
        }
        requests.put(r.getId(), r);
        return r;
    }

    private LeaveRequestDtos.Response 연차_신청(LocalDate start, LocalDate end) {
        return service.create(10L, new LeaveRequestDtos.Create(ANNUAL_ID, start, end, "사유"));
    }

    private static DateSpan 묶음(LocalDate start, LocalDate end) {
        return new DateSpan(start, end);
    }

    // 사용자 예(한도 5일): 수~금 승인 + 다음 월~화 = 5일. 주말은 잇기만 하고 세지 않으므로 통과해야 한다.
    @Test
    void 주말을_사이에_두고_이어져도_합계가_한도_이하면_신청된다() {
        // given: 수~금 승인된 연차 3일
        기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~화 연차 2일 신청
        LeaveRequestDtos.Response response = 연차_신청(다음_월, 다음_화);

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 사용자 예(한도 5일): 다음 수요일까지면 6일. 예전에는 신청 한 건(3일)만 봐서 통과했다.
    @Test
    void 이어진_휴가와_합쳐_한도를_넘으면_막고_이어진_기간과_합계를_알려준다() {
        // given: 수~금 결재 대기 연차 3일
        기존(연차, 수, 금, "3", LeaveRequestStatus.PENDING);

        // when & then: 다음 월~수 3일 신청은 연속 사용 한도 오류, 문구에 수 ~ 다음 수와 6일
        assertThatThrownBy(() -> 연차_신청(다음_월, 다음_수))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).contains(수 + " ~ " + 다음_수).contains("6일")
                            .contains("최대 연속 5일");
                });
    }

    // 미리보기와 실제 신청은 plan() 하나로 판단한다: 미리보기도 같은 사유로 불가여야 한다.
    @Test
    void 미리보기도_이어진_휴가와_합쳐_같은_사유로_불가를_알려준다() {
        // given: 수~금 승인된 연차 3일
        기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~수 미리보기
        LeaveRequestDtos.Eligibility preview = service.eligibility(10L, ANNUAL_ID, 다음_월, 다음_수, null, null);

        // then: 불가, 사유에 6일
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.reason()).contains("6일").contains("최대 연속 5일");
    }

    // 취소 요청 중인 휴가는 취소가 반려되면 승인으로 돌아가므로 아직 날짜를 차지한 것으로 본다.
    @Test
    void 취소_요청_중인_휴가도_합친다() {
        // given: 수~금 승인 뒤 취소 요청 중인 연차 3일
        LeaveRequest r = 기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);
        r.requestCancel("일정 변경");

        // when & then: 다음 월~수 3일 신청은 막힌다
        assertThatThrownBy(() -> 연차_신청(다음_월, 다음_수))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE));
    }

    // 반려·취소된 휴가는 쓰지 않는 휴가라 합치지 않는다.
    @Test
    void 반려되거나_취소된_휴가는_합치지_않는다() {
        // given: 수~목 반려된 연차, 금 취소된 연차
        기존(연차, 수, 목, "2", LeaveRequestStatus.REJECTED);
        기존(연차, 금, 금, "1", LeaveRequestStatus.CANCELLED);

        // when: 다음 월~수 3일 신청
        LeaveRequestDtos.Response response = 연차_신청(다음_월, 다음_수);

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 공휴일은 주말처럼 잇기만 한다: 다음 월요일이 공휴일이면 금요일 휴가와 다음 화요일 휴가가 이어진다.
    @Test
    void 사이의_공휴일은_이어_주고_일수에는_넣지_않는다() {
        // given: 다음 월요일 공휴일, 수~금 승인된 연차 3일
        holidays.add(new Holiday(다음_월, "대체공휴일"));
        기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 화~수 2일 신청(공휴일을 사이에 두고 5일)
        LeaveRequestDtos.Response ok = 연차_신청(다음_화, 다음_수);

        // then: 결재 대기로 저장
        assertThat(ok.status()).isEqualTo(LeaveRequestStatus.PENDING);
        // when & then: 다음 목요일 하루를 더 신청하면 6일이 되어 막힌다
        assertThatThrownBy(() -> 연차_신청(다음_수.plusDays(1), 다음_수.plusDays(1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("6일"));
    }

    // 끊김의 기준: 휴가 없는 근무일이 끼면 따로 센다.
    @Test
    void 휴가_없는_근무일이_끼면_따로_센다() {
        // given: 월~화 승인된 연차 2일, 수요일 출근
        기존(연차, 월, 화, "2", LeaveRequestStatus.APPROVED);

        // when: 목 ~ 다음 수 5일 신청
        LeaveRequestDtos.Response response = 연차_신청(목, 다음_수);

        // then: 결재 대기로 저장(월~화와 합치지 않음)
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 반차는 그날 0.5일로 세고 이어 준다.
    @Test
    void 이어진_반차는_반나절로_합친다() {
        // given: 다음 월 결재 대기 오전 반차
        기존(오전반차, 다음_월, 다음_월, "0.5", LeaveRequestStatus.PENDING);

        // when & then: 월~금 5일 신청은 5.5일이 되어 막힌다
        assertThatThrownBy(() -> 연차_신청(월, 금))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("5.5일"));
    }

    // 2026-10-27 결정: 경조사처럼 차감하지 않는 휴가가 사이에 끼면 이어 주되 일수에는 넣지 않는다.
    @Test
    void 사이에_낀_경조사는_이어_주되_세지_않는다() {
        // given: 월~화 승인된 연차 2일, 수 승인된 경조사
        기존(연차, 월, 화, "2", LeaveRequestStatus.APPROVED);
        기존(경조사, 수, 수, "1", LeaveRequestStatus.APPROVED);

        // when: 목~금 2일 신청(연차만 4일)
        LeaveRequestDtos.Response ok = 연차_신청(목, 금);

        // then: 결재 대기로 저장
        assertThat(ok.status()).isEqualTo(LeaveRequestStatus.PENDING);
        // when & then: 다음 월~화를 더 신청하면 연차 6일(경조사 하루 제외)로 막히고 기간은 월부터
        assertThatThrownBy(() -> 연차_신청(다음_월, 다음_화))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                        .contains(월 + " ~ " + 다음_화).contains("6일"));
    }

    // 경조사 자체는 한도 밖이다(갑자기 생기는 휴가). 이어진 연차가 많아도 경조사 신청은 막지 않는다.
    @Test
    void 경조사_신청은_한도를_보지_않는다() {
        // given: 월~금 승인된 연차 5일
        기존(연차, 월, 금, "5", LeaveRequestStatus.APPROVED);

        // when: 다음 월 경조사 신청
        LeaveRequestDtos.Response response = service.create(10L,
                new LeaveRequestDtos.Create(SPECIAL_ID, 다음_월, 다음_월, "사유"));

        // then: 결재 대기로 저장
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 연차 기간(기산일)이 바뀌어도 쉬는 날은 이어진 것이다: 기간마다 따로 세면 기산일 앞뒤로 한도를 두 번 쓸 수 있다.
    @Test
    void 기산일을_사이에_두고도_합친다() {
        // given: 다음 월요일이 입사 기념일(새 연차 기간 시작)인 직원, 수~금 승인된 연차 3일
        직원 = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동")
                .hireDate(다음_월.minusYears(5)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(직원, "id", 10L);
        lenient().when(employeeService.getEntity(10L)).thenReturn(직원);
        기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);
        assertThat(PERIODS.yearOf(직원.getHireDate(), 다음_월, policy))
                .as("다음 월요일부터 새 기간").isEqualTo(PERIODS.yearOf(직원.getHireDate(), 금, policy) + 1);

        // when & then: 새 기간의 다음 월~수 3일 신청은 6일로 막힌다
        assertThatThrownBy(() -> 연차_신청(다음_월, 다음_수))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).contains("6일");
                });
    }

    // 여러 날짜 신청: 앞 날짜를 저장한 뒤 다음 날짜를 보므로 같은 묶음 안에서도 합쳐 막고, 날짜를 앞에 붙인다.
    @Test
    void 여러_날짜_신청은_같은_묶음의_앞_날짜와도_합친다() {
        // when & then: 수~금, 다음 월~수 두 묶음 신청은 두 번째 묶음에서 6일로 막힌다
        assertThatThrownBy(() -> service.createMany(10L, new LeaveRequestDtos.CreateMany(ANNUAL_ID,
                List.of(묶음(수, 금), 묶음(다음_월, 다음_수)), null, null, null, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE);
                    assertThat(ex.getMessage()).startsWith(묶음(다음_월, 다음_수).label() + ": ").contains("6일");
                });
    }

    // 여러 날짜 미리보기는 저장하지 않으므로 앞 날짜를 따로 넘겨야 실제 신청과 같은 답이 나온다.
    @Test
    void 여러_날짜_미리보기도_앞_날짜와_합쳐_실제_신청과_같다() {
        // when: 수~금, 다음 월~수 두 묶음 미리보기 / 수~금, 다음 월~화 두 묶음 미리보기
        LeaveRequestDtos.ManyEligibility over = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(묶음(수, 금), 묶음(다음_월, 다음_수)), null, null, null);
        LeaveRequestDtos.ManyEligibility fit = service.eligibilityMany(10L, ANNUAL_ID,
                List.of(묶음(수, 금), 묶음(다음_월, 다음_화)), null, null, null);

        // then: 6일은 불가(두 번째 묶음 날짜를 앞에 붙인 사유), 5일은 가능
        assertThat(over.allowed()).isFalse();
        assertThat(over.reason()).startsWith(묶음(다음_월, 다음_수).label() + ": ").contains("6일");
        assertThat(fit.allowed()).isTrue();
        // then: 미리보기는 아무것도 저장하지 않는다
        assertThat(requests).isEmpty();
    }

    // 인사관리자 강제 등록은 사용 통제를 보지 않는다(정책에 어긋나도 등록되어야 강제 등록).
    @Test
    void 인사관리자_강제_등록은_한도를_보지_않는다() {
        // given: 인사관리자 11번, 수~금 승인된 연차 3일
        Employee 인사 = Employee.builder().email("hr@company.com").passwordHash("h").name("김인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(인사, "id", 11L);
        lenient().when(employeeService.getEntity(11L)).thenReturn(인사);
        기존(연차, 수, 금, "3", LeaveRequestStatus.APPROVED);

        // when: 다음 월~수 3일 강제 등록(합치면 6일)
        LeaveRequestDtos.Response response = service.register(11L,
                new LeaveRequestDtos.Register(10L, ANNUAL_ID, 다음_월, 다음_수, "사유", null, null));

        // then: 바로 승인
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
    }
}
