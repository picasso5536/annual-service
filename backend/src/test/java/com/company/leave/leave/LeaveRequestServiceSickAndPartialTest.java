package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 * 병가 신청(정상 → 조건 실패 → 지난 날짜·연속 사용 한도·금지 기간·주말과 공휴일 같은 비정상 값)과 승인,
 * 경조사·공가 신청(연차와 무관, 규정 선택: 공가는 병가가 아니라 경조사와 같은 취급)과
 * 부분 휴가(반차·시간차, 같은 날 합계 1일, 정책 켜기/끄기).
 * 기준일 2027-05-04(화). 공휴일 없음. 일수 계산은 실제 WorkdayCalculator.
 *
 * <p>지키는 규칙과 근거(docs/policy/policy-overview.md):
 * <ul>
 *   <li>병가: 5장 "병가 (연차 소진 완료 후 사용)", 4장 "연차와의 관계"(2e020cd).
 *       2026-10-27 사용자 결정: 남은 1일 미만 연차는 승인 때 소멸시키지 않고 그대로 둔다(예전 소멸분은 취소 때 되돌림)</li>
 *   <li>공가: 연차와 무관, 경조사처럼 규정을 골라 신청(23c6e1f). 4장 "경조사·공가 규정"</li>
 *   <li>같은 날 부분 휴가 조합과 취소 요청 중인 날: 5장 "기본"(388d8fc, 866e7b3, 7cac51f). 시간차 단위: 4장 "단위"(fc29fae, 0a3a6e2).
 *       2026-10-23 사용자 결정: 반차는 오전+오전·오후+오후만 막고, 시간차는 시작 시각을 골라 반차 시각과 겹치지 않으면 함께 쓴다.
 *       2026-10-26 사용자 결정(유연근무제): 근무 시간을 없애 반차는 정오로만 나누고(오전 = 12:00 전), 시간차는 시작 + 시간 수</li>
 *   <li>경조사 규정(규정 일수·반일 규정·연간 사용 횟수): 4장 "경조사·공가 규정"(8756bdd, 8d012ad, 746c5b8).
 *       승인 때 횟수 다시 세기는 보안 점검 L5(docs/decisions/2026-10-14-security-review.md, 887884d)</li>
 *   <li>사용 통제와 빠지는 종류, 팀 최소 보류 인원 경고: 5장 "사용 통제"(d7b19f8, 340140a, d6affa4, 4916d84, d673c0c)</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("병가·경조사·공가 신청과 부분 휴가")
class LeaveRequestServiceSickAndPartialTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    private static final long EMP = 10L;
    private static final long ADMIN = 1L;

    @Mock
    private LeaveRequestRepository requestRepository;
    @Mock
    private LeaveTypeService leaveTypeService;
    @Mock
    private EmployeeService employeeService;
    @Mock
    private LeaveBalanceService balanceService;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private PolicyService policyService;
    @Mock
    private LeaveAccrualCalculator accrualCalculator;
    @Mock
    private CalendarEventRepository calendarEventRepository;
    @Mock
    private NotificationService notificationService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock
    private LeavePolicy policy;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;
    private final LeaveBalance balance = new LeaveBalance(EMP, 2027);
    private final Map<Long, LeaveRequest> saved = new HashMap<>();
    private Employee employee;

    // LeaveType(code, name, deductDays, paid, portion, deductFromAnnual, requiresAnnualExhausted, color, sort)
    private final LeaveType annual = leaveType(1L, "ANNUAL", "연차", "1.0", DayPortion.FULL, true, false);
    private final LeaveType morningHalf = leaveType(2L, "HALF_AM", "오전 반차", "0.5", DayPortion.HALF, true, false);
    private final LeaveType afternoonHalf = leaveType(3L, "HALF_PM", "오후 반차", "0.5", DayPortion.HALF, true, false);
    private final LeaveType otherHalf = leaveType(8L, "HALF_ETC", "반차(기타)", "0.5", DayPortion.HALF, true, false);
    private final LeaveType hourly = leaveType(4L, "HOURLY", "시간차", "0.125", DayPortion.HOURLY, true, false);
    // 공가는 경조사처럼 연차와 무관(차감·소진 조건 없음) → 연차 사용 금지 기간에도 신청 가능(V29). 병가는 불가
    private final LeaveType condolence = leaveType(5L, "CONDOLENCE", "경조사 휴가", "0.0", DayPortion.FULL, false, false);
    private final LeaveType sick = leaveType(6L, "SICK", "병가", "0.0", DayPortion.FULL, false, true);
    private final LeaveType publicDuty = leaveType(7L, "OFFICIAL", "공가", "0.0", DayPortion.FULL, false, false);

    // 공통 준비: 직원 홍길동(10)·인사관리자(1), 휴가 종류 조회, 정책(모든 단위 허용, 당겨쓰기 넉넉히), 잔액 하나, 저장 때 id 부여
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

        employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", EMP);
        Employee admin = Employee.builder().email("hr@company.com").passwordHash("h").name("인사")
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(admin, "id", ADMIN);
        lenient().when(employeeService.getEntity(EMP)).thenReturn(employee);
        lenient().when(employeeService.getEntity(ADMIN)).thenReturn(admin);
        for (LeaveType t : List.of(annual, morningHalf, afternoonHalf, otherHalf, hourly, condolence, sick, publicDuty)) {
            lenient().when(leaveTypeService.getEntity(t.getId())).thenReturn(t);
        }
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다(상한 검사는 LeaveRequestServiceNegativeLimitTest)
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
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(saved.get(inv.<Long>getArgument(0))));
    }

    // 병가 신청을 대표 다섯 가지로 본다(2026-11-09 사용자 요청): 정상 신청 → 조건을 못 채운 실패 →
    // 화면을 우회한 비정상 값(지난 날짜·연속 사용 한도·금지 기간과 주말·공휴일). 한 케이스 안에서 여러 단계를 차례로 거친다.
    @Nested
    @DisplayName("병가 신청")
    class SickLeaveApply {

        // 병가 조건 두 가지(남은 연차 1일 미만, 결재 대기 연차 없음)를 채우면 신청된다. 0일도 1일 미만이다.
        // 2026-10-27 사용자 결정: 남은 1일 미만 연차는 소멸시키지 않고, 소멸 안내 확인 없이 바로 신청된다.
        @Test
        @DisplayName("남은 연차가 1일 미만이고 대기 중인 연차 신청이 없으면 신청된다")
        void appliesWhenAnnualBelowOneDayAndNoPendingAnnual() {
            // given: 남은 연차 0.5일, 결재 대기 연차 신청 없음
            setRemaining(0.5);

            // when: 병가 신청
            LeaveRequest request = request(sick, null);

            // then: 결재 대기, 남은 0.5일 그대로, 소멸 기록 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");

            // given: 남은 연차 0일(가장 낮은 경계)
            setRemaining(0);
            // when & then: 다음 주 화요일 병가도 결재 대기로 신청된다
            LeaveRequestDtos.Response nextWeek = service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), TUE.plusDays(7), TUE.plusDays(7), "사유"));
            assertThat(saved.get(nextWeek.id()).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 병가는 연차를 다 쓴 뒤에만 쓴다. 남은 연차가 1일 이상이면(딱 1일 포함) 아직 다 쓰지 않은 것이고,
        // 1일 미만이어도 결재 대기 연차 신청이 있으면 그 연차가 반려될 수 있어 아직 다 썼다고 볼 수 없다.
        @Test
        @DisplayName("남은 연차가 1일 이상이거나 대기 중인 연차 신청이 있으면 신청할 수 없다")
        void rejectsWhenAnnualNotExhaustedOrAnnualPending() {
            // given: 남은 연차 3일
            setRemaining(3);
            // when & then: "연차 미소진"으로 거부하고 남은 3일을 알려 준다
            assertThatThrownBy(() -> request(sick, null))
                    .as("남은 3일")
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED);
                        assertThat(ex.getMessage()).contains("3일");
                    });

            // given: 남은 연차 딱 1일(1일 미만의 경계)
            setRemaining(1);
            // when & then: 아직 1일 미만이 아니라 같은 이유로 거부
            assertThatThrownBy(() -> request(sick, null))
                    .as("남은 딱 1일")
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED));

            // given: 남은 연차 0.5일이지만 결재 대기 중인 연차 신청이 있음
            setRemaining(0.5);
            when(requestRepository.existsPendingDeducting(EMP, 2027)).thenReturn(true);
            // when & then: "대기 중인 연차 신청 있음"으로 거부
            assertThatThrownBy(() -> request(sick, null))
                    .as("1일 미만 + 대기 연차")
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_PENDING_ANNUAL_EXISTS));

            // then: 세 번 모두 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 비정상 값: 화면은 오늘 전 날짜를 고르지 못하게 하지만, 요청을 직접 보내면 서버가 막아야 한다(2026-10-20 결정, 점검 M5).
        // 지난 병가는 직원이 아니라 인사관리자가 등록한다.
        @Test
        @DisplayName("지난 날짜 병가는 직원이 신청할 수 없고 인사관리자 등록으로만 남긴다")
        void rejectsPastDateFromEmployeeButHrCanRegister() {
            // given: 오늘은 2026-10-21, 남은 연차 0일
            LocalDate yesterday = LocalDate.of(2026, 10, 20);
            setRemaining(0);

            // when & then: 직원이 어제 날짜로 병가를 보내면 거부하고 인사관리자 등록을 안내한다
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), yesterday, yesterday, "사유")))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).isEqualTo(
                                "오늘 이전 날짜는 신청할 수 없습니다. 지난 날짜는 인사관리자에게 등록을 요청하세요.");
                    });
            verify(requestRepository, never()).save(any());

            // when: 인사관리자가 같은 날짜로 병가를 직접 등록
            LeaveRequestDtos.Response response = service.register(ADMIN,
                    new LeaveRequestDtos.Register(EMP, sick.getId(), yesterday, yesterday, "사유", null, null));

            // then: 바로 승인된 지난 병가로 남는다
            assertThat(saved.get(response.id()).getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        }

        // 비정상 값처럼 보이지만 규칙상 통과: 최대 연속 사용일은 연차처럼 깎는 종류만 센다.
        // 병가는 갑자기 생기는 휴가라 회사가 길이를 막을 수 없다(2026-10-27 결정, 5장 "사용 통제").
        @Test
        @DisplayName("최대 연속 사용일을 넘는 병가도 신청된다")
        void sickLeaveLongerThanMaxConsecutiveIsApplied() {
            // given: 최대 연속 사용 1일, 남은 연차 0일
            // (병가는 한도를 읽기도 전에 빠지므로 lenient: 한도를 보지 않아도 통과해야 맞다)
            lenient().when(policy.getMaxConsecutiveDays()).thenReturn(1);
            setRemaining(0);

            // when: 화~목 3일 병가 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), TUE, TUE.plusDays(2), "사유"));

            // then: 3일짜리 결재 대기로 저장된다
            assertThat(response.days()).isEqualByComparingTo("3");
            assertThat(saved.get(response.id()).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 비정상 값: 금지 기간 안의 날, 주말·공휴일에 시작하는 기간을 직접 보내도 저장되면 안 된다(시작일은 근무일이어야 한다).
        // 병가는 연차와 무관한 경조사·공가와 달리 금지 기간에 막힌다(340140a).
        @Test
        @DisplayName("금지 기간이나 주말 공휴일에 시작하는 병가는 신청할 수 없다")
        void rejectsInBlackoutOrWithoutWorkdays() {
            // given: 남은 연차 0일, 05-04 가 금지 기간
            setRemaining(0);
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
            // when & then: 금지 기간으로 거부
            assertThatThrownBy(() -> request(sick, null))
                    .as("금지 기간")
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT));

            // given: 금지 기간 아님(시작일 검사가 먼저라 읽히지 않을 수 있어 lenient)
            lenient().when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(false);
            // when & then: 토·일(05-08 ~ 05-09)을 고르면 시작일이 근무일이 아니라 거부
            LocalDate saturday = LocalDate.of(2027, 5, 8);
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), saturday, saturday.plusDays(1), "사유")))
                    .as("주말만")
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).isEqualTo("시작일이 주말 또는 공휴일입니다. 근무일부터 신청해 주세요.");
                    });

            // given: 05-05(수)가 공휴일
            LocalDate holiday = TUE.plusDays(1);
            when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                    .thenReturn(List.of(new com.company.leave.calendar.domain.Holiday(holiday, "어린이날")));
            // when & then: 공휴일 하루만 고르면 같은 이유로 거부
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(sick.getId(), holiday, holiday, "사유")))
                    .as("공휴일만")
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).isEqualTo("시작일이 주말 또는 공휴일입니다. 근무일부터 신청해 주세요."));

            // then: 세 번 모두 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }
    }

    // 경조사·공가는 연차와 무관(차감 방식 "연차와 무관"): 남은 연차와 상관없이 신청되고 차감하지 않는다.
    // 공가는 병가가 아니라 경조사와 같은 취급이다(예비군·민방위 등 규정을 골라 신청, 23c6e1f).
    @Nested
    @DisplayName("경조사·공가 신청")
    class CondolenceAndOfficialApply {

        // 공가는 연차와 무관(23c6e1f): 병가와 달리 잔여가 있어도 신청되고 차감하지 않는다.
        @Test
        @DisplayName("공가는 연차와 무관해 잔여 연차가 있어도 신청되고 차감하지 않는다")
        void officialLeaveIsAppliedWithoutDeductionEvenWithAnnualRemaining() {
            // given: 잔여 10일
            setRemaining(10);

            // when: 공가 신청(규정 없음)
            LeaveRequest request = request(publicDuty, null);

            // then: 결재 대기, 차감 0, 잔여 10일 그대로
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("10");
        }

        // 공가에 규정(예비군 등)이 있으면 경조사처럼 규정을 골라야 하고, 골라도 연차는 차감하지 않는다.
        @Test
        @DisplayName("공가에 규정이 있으면 예비군처럼 규정을 골라야 하고 연차는 그대로다")
        void officialLeaveWithRulesRequiresRuleAndKeepsAnnualBalance() {
            // given: 잔여 10일, 공가 규정 "예비군 1일"
            setRemaining(10);
            SpecialLeaveRule reserveForces = new SpecialLeaveRule("예비군", BigDecimal.ONE, "OFFICIAL", 1, null);
            ReflectionTestUtils.setField(reserveForces, "id", 31L);
            when(leaveTypeService.specialRulesOf(publicDuty)).thenReturn(List.of(reserveForces));

            // when & then: 규정 없이 신청하면 규정 선택 오류
            assertThatThrownBy(() -> request(publicDuty, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("공가는 사유(규정)를 선택해야");
                    });
            // when: 예비군 규정을 골라 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(publicDuty.getId(), TUE, TUE, "예비군 훈련", null, 31L));
            LeaveRequest request = saved.get(response.id());

            // then: 규정 이름 기록, 차감 0, 잔여 10일 그대로
            assertThat(request.getSpecialRuleName()).isEqualTo("예비군");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("10");
        }

        // 연차 소진 조건은 병가만의 것이다. 연차와 무관한 다른 종류(경조사)는 잔여와 상관없다.
        @Test
        @DisplayName("경조사는 잔여 연차가 있어도 병가 조건 없이 신청된다")
        void allowsOtherNonDeductLeaveRegardlessOfRemaining() {
            // given: 잔여 10일
            setRemaining(10);

            // when & then: 경조사 신청이 결재 대기로 저장된다
            assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    // 병가 승인 때 남은 연차를 그대로 두는지, 승인 때 조건 다시 보기, 예전 소멸분 되돌리기
    @Nested
    @DisplayName("병가 승인")
    class ApprovalAndForfeit {

        // 2026-10-27 사용자 결정: 병가가 승인되어도 남은 1일 미만 연차(0.5일)는 소멸하지 않고 그대로 남는다.
        // 예전에는 승인과 함께 소멸시키고 알림·메일로 안내했다.
        @Test
        @DisplayName("승인되어도 남은 연차는 소멸하지 않고 그대로 남는다")
        void approvalDoesNotForfeitRemainingAnnualLeave() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인, 소멸 기록 0, 잔여 0.5일 그대로(소멸 0), 소멸 알림 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            verify(notificationService, never()).notify(any(), eq("LEAVE_FORFEITED"), any(), any(), any());
        }

        // 자동 승인처럼 다른 길로 승인돼도 같은 규칙이어야 한다: 인사관리자 직접 등록도 남은 연차를 그대로 둔다.
        @Test
        @DisplayName("인사관리자가 직접 등록해도 남은 연차는 그대로다")
        void hrRegistrationKeepsRemainingAnnualLeave() {
            // given: 잔여 0.5일
            setRemaining(0.5);

            // when: 인사관리자가 병가를 직접 등록(바로 승인)
            LeaveRequestDtos.Response response = service.register(ADMIN,
                    new LeaveRequestDtos.Register(EMP, sick.getId(), TUE, TUE, "사유", null, null));

            // then: 승인, 소멸 기록 0, 잔여 0.5일 그대로
            LeaveRequest request = saved.get(response.id());
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
        }

        // 병가 조건은 승인 때 다시 본다: 신청 뒤 결재 대기 연차 신청이 생겼으면 승인할 수 없다.
        @Test
        @DisplayName("신청 후 대기 중인 연차 신청이 생기면 승인할 수 없다")
        void rejectsApprovalWhenAnnualRequestBecamePending() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기, 그 뒤 결재 대기 연차 신청이 생김
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            when(requestRepository.existsPendingDeducting(EMP, 2027)).thenReturn(true);

            // when & then: 승인은 거부되고 문구는 결재자가 읽도록 "신청자"를 주어로 쓴다
            assertThatThrownBy(() -> service.approve(request.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_PENDING_ANNUAL_EXISTS);
                        assertThat(ex.getMessage()).contains("신청자");
                    });
            // then: 결재 대기 그대로, 잔액 변화 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
        }

        // 신청 뒤 잔여가 1일 이상으로 늘었으면(예: 월별 발생) 병가 조건이 깨져 승인할 수 없다.
        @Test
        @DisplayName("신청 후 잔여가 1일 이상으로 늘면 승인할 수 없다")
        void rejectsApprovalWhenRemainingGrewToOneDayOrMore() {
            // given: 잔여 0.5일일 때 낸 병가, 그 뒤 잔여가 1.5일로 늘어남
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            setRemaining(1.5); // 예: 월별 적치로 연차가 새로 생김

            // when & then: 승인은 "연차 미소진"으로 거부
            assertThatThrownBy(() -> service.approve(request.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ANNUAL_NOT_EXHAUSTED));
        }

        // 반려된 병가는 잔액을 건드리지 않는다.
        @Test
        @DisplayName("반려되면 잔액은 그대로다")
        void rejectionKeepsBalance() {
            // given: 잔여 0.5일에서 낸 병가 결재 대기
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);

            // when: 인사관리자가 반려
            service.reject(request.getId(), ADMIN, "서류 미비");

            // then: 잔여 0.5일 그대로
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
        }

        // 예전 규칙(2026-10-27 전)으로 승인 때 소멸시킨 기록이 남은 병가: 취소하면 그 연차를 돌려주고,
        // 소멸 기록을 0으로 지워 다시 돌려주지 않게 한다.
        @Test
        @DisplayName("예전에 소멸시킨 병가가 취소되면 소멸된 연차를 한 번만 되돌린다")
        void cancellingOldForfeitingSickLeaveRestoresForfeitOnlyOnce() {
            // given: 잔여 0.5일에서 승인된 병가에 예전 규칙의 0.5일 소멸 기록
            setRemaining(0.5);
            LeaveRequest request = request(sick, null);
            service.approve(request.getId(), ADMIN);
            balance.forfeit(new BigDecimal("0.5"));
            request.recordForfeit(new BigDecimal("0.5"));

            // when: 인사관리자가 취소
            service.cancel(request.getId(), ADMIN, "일정 변경");

            // then: 취소, 잔여 0.5일 복구(소멸 0), 소멸 기록 0
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
            assertThat(request.getForfeitedDays()).isEqualByComparingTo("0");

            // when & then: 같은 병가를 한 번 더 취소하면 "취소할 수 없는 상태"로 거부
            assertThatThrownBy(() -> service.cancel(request.getId(), ADMIN, "중복 클릭"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING));
            // then: 두 번째 시도는 소멸분을 또 돌려주지 않아 잔여 0.5일 그대로(1일로 늘지 않는다)
            assertThat(balance.remaining()).isEqualByComparingTo("0.5");
            assertThat(balance.getExpired()).isEqualByComparingTo("0");
        }
    }

    // 신청 창 미리보기가 병가 가능 여부·불가 사유·꺼진 단위를 알려 주는지
    @Nested
    @DisplayName("신청 가능 여부 조회")
    class Eligibility {

        // 잔여 1일 미만이면 미리보기도 병가 신청 가능으로 알려 준다(실제 신청과 같은 판단).
        @Test
        @DisplayName("잔여가 1일 미만이면 병가를 신청할 수 있다고 알려준다")
        void reportsSickLeaveEligibleWhenRemainingBelowOneDay() {
            // given: 잔여 0.5일
            setRemaining(0.5);

            // when: 병가 미리보기
            LeaveRequestDtos.Eligibility result = service.eligibility(EMP, sick.getId(), TUE);

            // then: 신청 가능, 잔여 0.5일
            assertThat(result.allowed()).isTrue();
            assertThat(result.remainingDays()).isEqualByComparingTo("0.5");
        }

        // 병가가 불가하면 미리보기에서 사유와 남은 일수를 알려 준다.
        @Test
        @DisplayName("잔여가 남아 있으면 불가 사유를 알려준다")
        void reportsIneligibleReasonWhenRemainingLeft() {
            // given: 잔여 3일
            setRemaining(3);

            // when: 병가 미리보기
            LeaveRequestDtos.Eligibility result = service.eligibility(EMP, sick.getId(), TUE);

            // then: 불가, 사유와 남은 일수 3일
            assertThat(result.allowed()).isFalse();
            assertThat(result.reason()).contains("3일");
            assertThat(result.remainingDays()).isEqualByComparingTo("3");
        }

        // 정책에서 끈 단위(시간차)는 미리보기에서도 불가로 나와야 한다.
        @Test
        @DisplayName("정책에서 꺼진 종류는 불가로 알려준다")
        void reportsTypeDisabledInPolicyAsIneligible() {
            // given: 정책에서 시간차를 끔
            when(policy.allows(DayPortion.HOURLY)).thenReturn(false);

            // when & then: 시간차 미리보기는 불가
            assertThat(service.eligibility(EMP, hourly.getId(), TUE).allowed()).isFalse();
        }
    }

    // 같은 날 부분 휴가 조합(5장 "기본"), 취소 요청 중인 날, 시간차 단위, 정책 켜기·끄기
    @Nested
    @DisplayName("부분 휴가")
    class PartialLeave {

        // 388d8fc: 취소 요청 중인 휴가와 같은 날 새 신청이 되던 버그. 취소가 반려되면 원래 휴가가 되살아나므로 막는다.
        @Test
        @DisplayName("취소 요청 중인 휴가와 같은 날에는 다시 신청할 수 없다")
        void rejectsApplyOnSameDayAsCancelRequestedLeave() {
            // given: 05-04 승인된 연차를 취소 요청하는 중
            LeaveRequest cancelRequested = new LeaveRequest(employee, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "기존");
            cancelRequested.approve(employee, TestClock.CLOCK.instant());
            cancelRequested.requestCancel("일정 변경");
            when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(cancelRequested));

            // when & then: 같은 날 연차 신청은 "취소 요청 중인 휴가와 날짜가 겹칩니다"로 거부
            assertThatThrownBy(() -> request(annual, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP);
                        assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 866e7b3: 취소 요청 중인 날은 종류와 상관없이 막는다. 시간차도 막고 미리보기도 같은 사유를 보인다.
        @Test
        @DisplayName("취소 요청 중인 연차와 같은 날 시간차도 신청할 수 없다")
        void rejectsHourlyOnSameDayAsCancelRequestedAnnual() {
            // given: 05-04 연차가 취소 요청 중
            existingCancelRequested(annual, BigDecimal.ONE);

            // when & then: 시간차 2시간 신청은 거부
            assertThatThrownBy(() -> request(hourly, 2))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
            // when: 같은 날 시간차 미리보기
            LeaveRequestDtos.Eligibility preview = service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null);
            // then: 불가, 같은 사유
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다");
        }

        // 취소 요청 중인 날에는 병가·공가(연차와 무관한 종류)도 신청할 수 없다.
        @Test
        @DisplayName("취소 요청 중인 연차와 같은 날 병가 공가도 신청할 수 없다")
        void rejectsSickOrOfficialOnSameDayAsCancelRequestedAnnual() {
            // given: 잔여 0일, 05-04 연차가 취소 요청 중
            setRemaining(0);
            existingCancelRequested(annual, BigDecimal.ONE);

            // when & then: 병가·공가 모두 같은 사유로 거부
            for (LeaveType type : List.of(sick, publicDuty)) {
                assertThatThrownBy(() -> request(type, null))
                        .as(type.getName())
                        .isInstanceOfSatisfying(BusinessException.class,
                                ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
            }
        }

        // 취소 요청 중인 것이 반차여도 오전·오후 조합을 따지지 않고 그날 반차·시간차를 모두 막는다.
        @Test
        @DisplayName("취소 요청 중인 반차가 있는 날에는 반차 시간차도 신청할 수 없다")
        void rejectsHalfDayOrHourlyOnDayWithCancelRequestedHalfDay() {
            // given: 05-04 오전 반차가 취소 요청 중
            existingCancelRequested(morningHalf, new BigDecimal("0.5"));

            // when & then: 반차·시간차 신청 모두 같은 사유로 거부
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
            assertThatThrownBy(() -> request(hourly, 1))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("취소 요청 중인 휴가와 날짜가 겹칩니다"));
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 7cac51f + 2026-10-23: 같은 날 반차는 오전+오후만 되고 같은 쪽 두 번은 막는다. 시간차는 오전 반차(12:00 전, 2026-10-26)와
        // 겹치면 막고 오후 시각이면 된다. 종일 휴가는 함께 쓸 수 없다.
        @Test
        @DisplayName("승인된 오전 반차가 있는 날은 오후 반차와 오후 시각의 시간차만 신청할 수 있다")
        void allowsOnlyPmHalfOrPmHourlyOnDayWithApprovedAmHalf() {
            // given: 05-04 승인된 오전 반차
            LeaveRequest approved = new LeaveRequest(employee, morningHalf, TUE, TUE, new BigDecimal("0.5"),
                    new BigDecimal("0.5"), 2027, "기존");
            approved.approve(employee, TestClock.CLOCK.instant());
            when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(approved));

            // when & then: 오후 반차·15시 시간차는 신청되고, 오전 반차·10시 시간차·종일 연차는 거부
            assertThat(request(afternoonHalf, null).getDays()).isEqualByComparingTo("0.5");
            assertThat(hourlyRequest(2, LocalTime.of(15, 0)).timeRange()).isEqualTo("15:00~17:00");
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 오전 반차가 이미 있습니다"));
            assertThatThrownBy(() -> hourlyRequest(1, LocalTime.of(10, 0)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                            .isEqualTo("같은 날 오전 반차(12:00 전)와 시간차(10:00~11:00)의 시각이 겹칩니다."));
            assertThatThrownBy(() -> request(annual, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }

        // 경계(2026-10-26): 오전 반차는 12:00 전이라 12:00 에 시작하는 시간차는 겹치지 않고, 12:00 을 걸치는 시간차는 겹친다.
        @Test
        @DisplayName("오전 반차가 있는 날은 12시부터 시작하는 시간차만 함께 쓸 수 있다")
        void allowsOnlyHourlyFromNoonOnDayWithAmHalf() {
            // given: 05-04 오전 반차 결재 대기
            existingRequest(morningHalf, "0.5");

            // when: 12:00 부터 1시간
            LeaveRequest request = hourlyRequest(1, LocalTime.of(12, 0));

            // then: 12:00~13:00 으로 신청된다
            assertThat(request.getStartTime()).isEqualTo(LocalTime.of(12, 0));
            assertThat(request.getEndTime()).isEqualTo(LocalTime.of(13, 0));
            // when & then: 11:00 부터 2시간(11:00~13:00)은 정오를 걸쳐 거부
            assertThatThrownBy(() -> hourlyRequest(2, LocalTime.of(11, 0)))
                    .hasMessage("같은 날 오전 반차(12:00 전)와 시간차(11:00~13:00)의 시각이 겹칩니다.");
        }

        // 시각이 있는 시간차(15:00~17:00)가 있으면 오후 반차(12:00부터)는 겹치고 오전 반차는 된다.
        @Test
        @DisplayName("오후 시각의 시간차가 있는 날에는 오전 반차만 신청할 수 있다")
        void allowsOnlyAmHalfOnDayWithPmHourly() {
            // given: 05-04 15:00~17:00 시간차 결재 대기
            existingHourly(LocalTime.of(15, 0), LocalTime.of(17, 0));

            // when & then: 오전 반차는 되고 오후 반차는 시각이 겹쳐 거부
            assertThat(request(morningHalf, null).getDays()).isEqualByComparingTo("0.5");
            assertThatThrownBy(() -> request(afternoonHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오후 반차(12:00부터)와 시간차(15:00~17:00)"));
        }

        // 시간차끼리는 합계 1일 안이어도 시각이 겹치면 막는다(같은 시간에 두 번 쉬는 것은 없으므로).
        @Test
        @DisplayName("시간차끼리 시각이 겹치면 거부한다")
        void rejectsOverlappingHourlyWindows() {
            // given: 05-04 10:00~12:00 시간차 결재 대기
            existingHourly(LocalTime.of(10, 0), LocalTime.of(12, 0));

            // when & then: 11:00 부터 1시간은 거부, 15:00 부터 1시간은 된다
            assertThatThrownBy(() -> hourlyRequest(1, LocalTime.of(11, 0)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).isEqualTo("같은 날 10:00~12:00 시간차와 시각이 겹칩니다."));
            assertThat(hourlyRequest(1, LocalTime.of(15, 0)).timeRange()).isEqualTo("15:00~16:00");
        }

        // 2026-10-26 유연근무제: 점심시간을 따로 셈하지 않는다. 11:00 부터 2시간은 11:00~13:00 이다(예전에는 14:00).
        @Test
        @DisplayName("시간차는 점심시간과 상관없이 시작부터 시간 수만큼이다")
        void hourlyWindowIsStartPlusHoursIgnoringLunch() {
            // when: 11:00 부터 2시간
            LeaveRequest request = hourlyRequest(2, LocalTime.of(11, 0));

            // then: 11:00~13:00, 차감은 2시간(0.25일)
            assertThat(request.timeRange()).isEqualTo("11:00~13:00");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0.25");
        }

        // 출퇴근 시각이 사람마다 달라 이른 시각·늦은 시각도 된다. 막는 것은 자정을 넘기는 것과 시각을 고르지 않은 것뿐이다.
        // 미리보기는 시각을 고르기 전이라 시각 검사를 건너뛴다.
        @Test
        @DisplayName("시간차는 자정을 넘지 않으면 아무 시각에나 시작할 수 있다")
        void hourlyCanStartAnytimeIfNotCrossingMidnight() {
            // when & then: 07:00 부터 1시간, 20:00 부터 3시간(23:00 끝)은 된다
            assertThat(hourlyRequest(1, LocalTime.of(7, 0)).timeRange()).isEqualTo("07:00~08:00");
            assertThat(hourlyRequest(3, LocalTime.of(20, 0)).timeRange()).isEqualTo("20:00~23:00");
            // when & then: 22:00 부터 2시간(00:00 끝, 자정 넘김), 시각 없음은 거부
            assertThatThrownBy(() -> hourlyRequest(2, LocalTime.of(22, 0)))
                    .hasMessage("시간차가 자정을 넘습니다. 시작 시각이나 시간을 줄여 주세요.");
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(hourly.getId(), TUE, TUE, "사유",
                    1, null, null, null))).hasMessage("시간차는 시작 시각을 골라 주세요.");
            // when & then: 시각 없는 미리보기는 되고, 시각을 주면 끝 시각을 알려 준다
            assertThat(service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null).allowed()).isTrue();
            assertThat(service.eligibility(EMP, hourly.getId(), TUE, TUE, 2, null, null, LocalTime.of(11, 0)).timeRange())
                    .isEqualTo("11:00~13:00");
        }

        // 시각이 없는 예전 시간차는 오전·오후 어느 쪽과 겹치는지 알 수 없어 반차와 함께 쓸 수 없다(예전 규칙 유지).
        @Test
        @DisplayName("시각이 없는 예전 시간차가 있는 날에는 반차를 신청할 수 없다")
        void rejectsHalfDayOnDayWithLegacyHourlyWithoutTimes() {
            // given: 05-04 시간차 2시간(0.25일) 결재 대기
            existingRequest(hourly, "0.25");

            // when & then: 오후 반차 신청은 거부
            assertThatThrownBy(() -> request(afternoonHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("시간차가 있어 반차를 신청할 수 없습니다"));
        }

        // 관리자가 새로 만든 반차처럼 오전·오후를 알 수 없는 반차는 어느 반차와도 함께 쓸 수 없다.
        @Test
        @DisplayName("오전 오후를 알 수 없는 반차는 어느 반차와도 함께 쓸 수 없다")
        void halfDayWithUnknownPortionCannotCombineWithAnyHalfDay() {
            // given: 05-04 오전·오후 구분이 없는 "반차(기타)" 결재 대기
            existingRequest(otherHalf, "0.5");

            // when & then: 오전 반차·오후 반차 모두 거부
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 반차가 이미 있습니다"));
            assertThatThrownBy(() -> request(afternoonHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }

        // 시간차는 1시간 = 0.125일: 2시간이면 0.25일(옛 반반차를 대신한다, 0a3a6e2).
        @Test
        @DisplayName("시간차 2시간은 0.25일을 차감한다")
        void twoHourHourlyDeductsQuarterDay() {
            // when: 시간차 2시간 신청
            LeaveRequest request = request(hourly, 2);

            // then: 0.25일 신청, 0.25일 차감
            assertThat(request.getDays()).isEqualByComparingTo("0.25");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0.25");
        }

        // 시간 수만큼 0.125일씩 뺀다: 3시간이면 0.375일.
        @Test
        @DisplayName("시간차는 시간 수만큼 0.125일씩 차감한다")
        void hourlyDeductsEighthDayPerHour() {
            // when: 시간차 3시간 신청
            LeaveRequest request = request(hourly, 3);

            // then: 0.375일 신청, 0.375일 차감
            assertThat(request.getDays()).isEqualByComparingTo("0.375");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0.375");
        }

        // 시간차는 한 건에 1~3시간이다(4시간부터는 반차). 시간을 안 고르거나 4시간이면 거부한다.
        @Test
        @DisplayName("시간차는 1에서 3시간만 신청할 수 있다")
        void hourlyAllowsOnlyOneToThreeHours() {
            // when & then: 시간 없이 낸 신청과 4시간 신청은 거부
            assertThatThrownBy(() -> request(hourly, null)).isInstanceOf(BusinessException.class)
                    .hasMessageContaining("1~3시간");
            assertThatThrownBy(() -> request(hourly, 4)).isInstanceOf(BusinessException.class);
        }

        // 정책에서 끈 단위(반차)는 신청할 수 없다.
        @Test
        @DisplayName("정책에서 끈 단위는 신청할 수 없다")
        void rejectsUnitDisabledInPolicy() {
            // given: 정책에서 반차를 끔
            when(policy.allows(DayPortion.HALF)).thenReturn(false);

            // when & then: 오전 반차 신청은 꺼진 종류 오류로 거부
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_TYPE_DISABLED));
        }

        // 반차·시간차 같은 부분 휴가는 하루만 신청할 수 있다.
        @Test
        @DisplayName("부분 휴가는 하루만 신청할 수 있다")
        void partialLeaveAllowsSingleDayOnly() {
            // when & then: 05-04~05-05 이틀짜리 반차 신청은 기간 오류
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(morningHalf.getId(), TUE, TUE.plusDays(1), "사유")))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
        }

        // 시간차끼리는 같은 날 합계 1일까지 된다(경계: 정확히 1일은 허용).
        @Test
        @DisplayName("같은 날 시간차는 합계 1일까지 함께 신청할 수 있다")
        void allowsSameDayHourlyUpToOneDayTotal() {
            // given: 05-04 시간차 3시간 두 건(0.75일) 결재 대기
            existingRequest(hourly, "0.375");
            existingRequest(hourly, "0.375");

            // when: 2시간 더 신청(합계 1일)
            LeaveRequest request = request(hourly, 2); // 0.375 + 0.375 + 0.25 = 1.0

            // then: 0.25일로 신청된다
            assertThat(request.getDays()).isEqualByComparingTo("0.25");
        }

        // 경계 바로 위: 시간차 합계가 1일을 넘으면(1.125일) 막고, 이미 있는 0.75일을 알려 준다.
        @Test
        @DisplayName("같은 날 시간차 합계가 1일을 넘으면 거부한다")
        void rejectsSameDayHourlyOverOneDayTotal() {
            // given: 05-04 시간차 3시간 두 건(0.75일) 결재 대기
            existingRequest(hourly, "0.375");
            existingRequest(hourly, "0.375");

            // when & then: 3시간 더(합계 1.125일)는 겹침으로 거부
            assertThatThrownBy(() -> request(hourly, 3)) // 1.125일
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP);
                        assertThat(ex.getMessage()).contains("0.75일");
                    });
        }

        // 종일 휴가가 있는 날에는 어떤 부분 휴가도 더할 수 없다.
        @Test
        @DisplayName("종일 휴가가 있는 날에는 부분 휴가를 신청할 수 없다")
        void rejectsPartialLeaveOnDayWithFullDayLeave() {
            // given: 05-04 종일 연차 결재 대기
            existingRequest(annual, "1");

            // when & then: 시간차 1시간도 거부
            assertThatThrownBy(() -> request(hourly, 1))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }

        // 반대로 부분 휴가가 있는 날에는 종일 휴가를 신청할 수 없다.
        @Test
        @DisplayName("부분 휴가가 있는 날에는 종일 휴가를 신청할 수 없다")
        void rejectsFullDayLeaveOnDayWithPartialLeave() {
            // given: 05-04 시간차 2시간 결재 대기
            existingRequest(hourly, "0.25");

            // when & then: 종일 연차는 거부
            assertThatThrownBy(() -> request(annual, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }
    }

    // 경조사·공가 규정: 규정 선택 필수, 근무일 기준 규정 일수, 반일(0.5일) 규정은 오전·오후 반차, 연간 사용 횟수.
    // 공가도 같은 규정 방식을 쓴다(예비군·민방위). 여기서는 경조사 규정을 예로 든다
    @Nested
    @DisplayName("경조사·공가 규정")
    class CondolenceRules {

        // 2027-05-04(화) ~ 05-10(월): 달력 7일, 근무일 5일(주말 제외)
        private static final LocalDate MON_NEXT = LocalDate.of(2027, 5, 10);
        private final SpecialLeaveRule ownWedding = rule(1L, "본인 결혼", "5.0");
        private final SpecialLeaveRule childWedding = rule(2L, "자녀 결혼", "1.0");
        private final SpecialLeaveRule birthday = rule(3L, "생일", "0.5");
        /** 연 1회만 쓸 수 있는 생일 반차 규정 */
        private final SpecialLeaveRule birthdayOncePerYear = rule(4L, "생일 반차", "0.5", 1);
        private static final LocalDate JAN_1 = LocalDate.of(2027, 1, 1);
        private static final LocalDate DEC_31 = LocalDate.of(2027, 12, 31);

        // 경조사 종류에 규정 네 개(본인 결혼 5일, 자녀 결혼 1일, 생일 0.5일, 연 1회 생일 반차)를 연결
        @BeforeEach
        void linkRules() {
            lenient().when(leaveTypeService.specialRulesOf(condolence))
                    .thenReturn(List.of(ownWedding, childWedding, birthday, birthdayOncePerYear));
        }

        // 746c5b8: 연간 횟수를 다 쓴 규정은 직원 신청과 미리보기 모두에서 같은 이유로 막는다.
        @Test
        @DisplayName("연간 사용 횟수를 채운 규정은 신청과 미리보기에서 막는다")
        void blocksRuleAtAnnualLimitInApplyAndPreview() {
            // given: 생일 반차(연 1회)를 2027년에 이미 1회 씀
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), any(), eq(JAN_1), eq(DEC_31))).thenReturn(1L);

            // when & then: 05-04 생일 오전 반차 신청은 횟수 초과로 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일",
                    null, 4L, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT);
                        assertThat(ex.getMessage()).contains("1년(1~12월)에 1회까지").contains("2027년에 이미 1회");
                    });
            // when: 같은 조건의 미리보기
            LeaveRequestDtos.Eligibility preview = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, 4L,
                    HalfDayPart.AM);
            // then: 불가, 저장된 신청 없음
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).contains("1회까지");
            assertThat(saved).isEmpty();
        }

        // 횟수는 휴가 시작일이 속한 해(1~12월)의 결재 대기·승인·취소 요청 중 신청을 센다(반려·취소된 건은 빼고).
        @Test
        @DisplayName("연간 사용 횟수는 그해 1월부터 12월에 시작한 대기 승인 취소 요청 중인 신청을 센다")
        void annualLimitCountsPendingApprovedCancelRequestedStartingThatYear() {
            // when: 05-04 생일 오전 반차 신청
            service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, 4L,
                    HalfDayPart.AM));

            // then: 2027-01-01~12-31 범위를 대기·승인·취소 요청 중 상태로 세고, 횟수가 남아 저장된다
            @SuppressWarnings("unchecked")
            org.mockito.ArgumentCaptor<java.util.Collection<LeaveRequestStatus>> statuses =
                    org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requestRepository).countSpecialRuleUses(eq(EMP), eq(4L), statuses.capture(), eq(JAN_1), eq(DEC_31));
            assertThat(statuses.getValue()).containsExactlyInAnyOrder(
                    LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(saved).hasSize(1);
        }

        // 인사관리자 직접 등록은 횟수를 넘어도 막지 않고 확인 창을 거친다(8장). 확인 전에는 저장하지 않는다.
        @Test
        @DisplayName("인사관리자 직접 등록은 횟수를 넘어도 막지 않고 경고를 확인한 뒤에만 등록한다")
        void hrRegistrationOverLimitRequiresWarningConfirmation() {
            // given: 생일 반차를 2027년에 이미 1회 씀
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), any(), eq(JAN_1), eq(DEC_31))).thenReturn(1L);

            // when & then: 확인 없이 등록하면 확인 필요 오류
            assertThatThrownBy(() -> service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE,
                    "생일", null, 4L, HalfDayPart.PM, null)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_LIMIT_NOT_ACKNOWLEDGED);
                        assertThat(ex.getMessage()).contains("홍길동님은 2027년에 이미 1회 신청했습니다");
                    });
            // then: 저장되지 않음
            assertThat(saved).isEmpty();

            // when: 확인하고 다시 등록
            service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE, "생일", null, 4L,
                    HalfDayPart.PM, true));
            // then: 생일 반차 규정으로 저장된다
            assertThat(saved.values()).singleElement()
                    .satisfies(r -> assertThat(r.getSpecialRuleId()).isEqualTo(4L));
        }

        // 횟수 제한이 없는 규정은 셀 필요가 없으니 횟수 조회를 하지 않는다.
        @Test
        @DisplayName("횟수 제한이 없는 규정은 사용 횟수를 세지 않는다")
        void ruleWithoutLimitDoesNotCountUsage() {
            // when: 자녀 결혼(횟수 제한 없음) 신청
            applyCondolence(TUE, TUE, childWedding.getId());

            // then: 횟수 조회 없음
            verify(requestRepository, never()).countSpecialRuleUses(any(), any(), any(), any(), any());
        }

        // 보안 점검 L5(887884d): 결재 대기를 여러 건 쌓아 승인받으면 횟수를 넘던 우회를 막으려고 승인 때 다시 센다.
        @Test
        @DisplayName("승인할 때 그해 승인된 같은 규정이 횟수만큼 있으면 인사관리자도 승인할 수 없다")
        void approvalRecountsApprovedUsageAndBlocksAtLimit() {
            // given: 생일 반차 결재 대기, 그해 같은 규정이 이미 1회 승인됨
            LeaveRequest second = applyBirthdayHalfDay();
            when(requestRepository.countSpecialRuleUses(eq(EMP), eq(4L), eq(APPROVED_STATUSES), eq(JAN_1), eq(DEC_31)))
                    .thenReturn(1L);

            // when & then: 인사관리자 승인도 횟수 초과로 거부
            assertThatThrownBy(() -> service.approve(second.getId(), ADMIN))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT);
                        assertThat(ex.getMessage()).isEqualTo("생일 반차은(는) 1년(1~12월)에 1회까지 쓸 수 있습니다. "
                                + "홍길동님은 2027년에 이미 1회 승인되어 이 신청은 승인할 수 없습니다.");
                    });
            // then: 결재 대기 그대로, 캘린더 일정 없음
            assertThat(second.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            verify(calendarEventRepository, never()).save(any());
        }

        // 승인 때 다시 셀 때는 승인·취소 요청 중만 센다. 결재 대기끼리는 먼저 승인하는 건이 그 횟수를 쓴다.
        @Test
        @DisplayName("승인 때는 승인·취소 요청 중만 세어, 결재 대기끼리는 먼저 승인하는 건이 쓴다")
        void approvalDoesNotCountPendingRequests() {
            // given: 생일 반차 결재 대기(그해 승인된 같은 규정 없음)
            LeaveRequest request = applyBirthdayHalfDay();

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인되고, 승인·취소 요청 중 상태로만 세었다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            verify(requestRepository).countSpecialRuleUses(eq(EMP), eq(4L), eq(APPROVED_STATUSES), eq(JAN_1), eq(DEC_31));
        }

        // 횟수 제한 없는 규정은 승인 때도 세지 않는다.
        @Test
        @DisplayName("횟수 제한이 없는 규정은 승인할 때도 세지 않는다")
        void ruleWithoutLimitIsNotCountedOnApproval() {
            // given: 자녀 결혼 결재 대기
            LeaveRequest request = applyCondolence(TUE, TUE, childWedding.getId());

            // when: 인사관리자가 승인
            service.approve(request.getId(), ADMIN);

            // then: 승인, 횟수 조회 없음
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            verify(requestRepository, never()).countSpecialRuleUses(any(), any(), any(), any(), any());
        }

        // 승인 때 다시 세는 상태: 승인·취소 요청 중
        private static final java.util.Set<LeaveRequestStatus> APPROVED_STATUSES =
                java.util.EnumSet.of(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

        /** 신청 때는 횟수가 남아 결재 대기로 저장된 생일 반차(연 1회) */
        private LeaveRequest applyBirthdayHalfDay() {
            LeaveRequestDtos.Response response = service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE,
                    TUE, "생일", null, birthdayOncePerYear.getId(), HalfDayPart.AM));
            return saved.get(response.id());
        }

        // 8d012ad: 1일 미만 규정(생일 0.5일)은 오전·오후를 골라 반차로 신청되고, 경조사라 연차는 차감하지 않는다.
        @Test
        @DisplayName("반일 규정은 오전 오후를 고르면 반차로 신청된다")
        void halfDayRuleWithPortionIsAppliedAsHalfDay() {
            // when: 생일 규정을 오전으로 골라 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, birthday.getId(), HalfDayPart.AM));
            LeaveRequest request = saved.get(response.id());

            // then: 0.5일 오전 반차, 차감 0, 응답에도 반차·오전
            assertThat(request.getDays()).isEqualByComparingTo("0.5");
            assertThat(request.getHalfDayPart()).isEqualTo(HalfDayPart.AM);
            assertThat(request.getPortion()).isEqualTo(DayPortion.HALF);
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThat(response.portion()).isEqualTo(DayPortion.HALF);
            assertThat(response.halfDayPart()).isEqualTo(HalfDayPart.AM);
        }

        // 반일 규정은 반차로만 쓰므로 오전·오후를 안 고르면 거부한다.
        @Test
        @DisplayName("반일 규정은 오전 오후를 고르지 않으면 거부한다")
        void rejectsHalfDayRuleWithoutPortion() {
            // when & then: 오전·오후 없이 생일 규정 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, birthday.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("반차(0.5일)로만").contains("오전·오후");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 반일 규정 반차도 반차라 하루만 된다.
        @Test
        @DisplayName("반일 규정 반차는 하루만 신청할 수 있다")
        void halfDayRuleAllowsSingleDayOnly() {
            // when & then: 05-04~05-05 생일 오후 반차는 기간 오류
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE,
                    TUE.plusDays(1), "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).contains("반차는 하루만");
                    });
        }

        // 오전·오후 선택은 1일 미만 규정에만 쓴다. 하루 이상 규정에 보내면 거부한다.
        @Test
        @DisplayName("하루 이상 규정에는 오전 오후를 고를 수 없다")
        void rejectsPortionForRuleOfOneDayOrMore() {
            // when & then: 자녀 결혼(1일)에 오후를 고르면 규정 오류
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "사유", null, childWedding.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("1일 미만 규정에서만");
                    });
        }

        // 오전·오후 선택은 반일 규정 전용이다. 연차나 원래 반차 종류(오전·오후가 종류로 정해짐)에는 고를 수 없다.
        @Test
        @DisplayName("규정이 없는 종류나 반차 종류에는 오전 오후를 고를 수 없다")
        void rejectsPortionForTypeWithoutRulesOrHalfDayType() {
            // when & then: 연차·오전 반차에 오전을 고르면 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(annual.getId(), TUE, TUE,
                    "사유", null, null, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전·오후를 따로 고를 수 없습니다"));
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(morningHalf.getId(), TUE, TUE,
                    "사유", null, null, HalfDayPart.AM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전·오후를 따로 고를 수 없습니다"));
        }

        // 반일 규정 반차는 반차 규칙을 따른다: 같은 날 다른 쪽 반차와 합쳐 하루까지 된다.
        @Test
        @DisplayName("반일 규정 반차는 같은 날 다른 반차와 합쳐 하루까지 신청된다")
        void halfDayRuleCombinesWithOtherHalfDayUpToOneDay() {
            // given: 05-04 오전 반차 결재 대기
            existingRequest(morningHalf, "0.5");

            // when: 생일 규정 오후 반차 신청
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE, "생일", null, birthday.getId(), HalfDayPart.PM));

            // then: 0.5일로 신청된다
            assertThat(response.days()).isEqualByComparingTo("0.5");
        }

        // 반일 규정 반차도 같은 날 종일 휴가와는 겹칠 수 없다.
        @Test
        @DisplayName("반일 규정 반차는 같은 날 종일 휴가와 겹칠 수 없다")
        void halfDayRuleCannotOverlapFullDayLeave() {
            // given: 05-04 종일 연차 결재 대기
            existingRequest(annual, "1");

            // when & then: 생일 오후 반차는 겹침으로 거부
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        }

        // 생일 반차(경조사)도 오전·오후가 있는 반차로 쳐서 같은 날 조합 규칙을 그대로 적용한다.
        @Test
        @DisplayName("생일 오전 반차가 있는 날은 오후 반차만 되고 오전 반차와 시간차는 안 된다")
        void birthdayAmHalfAllowsOnlyPmHalfNotAmHalfOrHourly() {
            // given: 05-04 생일 오전 반차
            LeaveRequest birthdayHalf = new LeaveRequest(employee, condolence, TUE, TUE, new BigDecimal("0.5"),
                    BigDecimal.ZERO, 2027, "생일");
            birthdayHalf.markHalfDay(HalfDayPart.AM);
            when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(birthdayHalf));

            // when & then: 오후 반차는 되고, 오전 반차·오전 시각(09:00) 시간차는 거부
            assertThat(request(afternoonHalf, null).getDays()).isEqualByComparingTo("0.5");
            assertThatThrownBy(() -> request(morningHalf, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 오전 반차가 이미 있습니다"));
            assertThatThrownBy(() -> request(hourly, 1))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("오전 반차(12:00 전)와 시간차(09:00~10:00)의 시각이 겹칩니다"));
        }

        // 반대 방향: 일반 오후 반차가 있는 날 생일 반차는 오전만 된다.
        @Test
        @DisplayName("오후 반차가 있는 날 생일 반차는 오전만 된다")
        void birthdayHalfDayIsAmOnlyOnDayWithPmHalf() {
            // given: 05-04 오후 반차 결재 대기
            existingRequest(afternoonHalf, "0.5");

            // when & then: 생일 오후 반차는 거부, 생일 오전 반차는 신청된다
            assertThatThrownBy(() -> service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.PM)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getMessage()).contains("같은 날 오후 반차가 이미 있습니다"));
            assertThat(service.create(EMP, new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE,
                    "생일", null, birthday.getId(), HalfDayPart.AM)).days()).isEqualByComparingTo("0.5");
        }

        // plan() 한 경로: 반일 규정 미리보기도 실제 신청과 같은 판단을 내린다.
        @Test
        @DisplayName("반일 규정 미리보기도 실제 신청과 같다")
        void halfDayRulePreviewMatchesSubmit() {
            // when: 생일 규정을 오전으로 고른 미리보기와 오전·오후 없이 한 미리보기
            LeaveRequestDtos.Eligibility morning = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, birthday.getId(),
                    HalfDayPart.AM);
            LeaveRequestDtos.Eligibility unselected = service.eligibility(EMP, condolence.getId(), TUE, TUE, null, birthday.getId(),
                    null);

            // then: 오전은 가능(차감 0), 미선택은 반차로만 된다는 사유로 불가
            assertThat(morning.allowed()).isTrue();
            assertThat(morning.deduction()).isEqualByComparingTo("0");
            assertThat(unselected.allowed()).isFalse();
            assertThat(unselected.reason()).contains("반차(0.5일)로만");
        }

        // 인사관리자가 반일 규정을 등록해도 캘린더 제목과 메일에 규정·오전/오후 반차가 드러나야 한다(8b1330c, d27ed71).
        @Test
        @DisplayName("인사관리자가 반일 규정을 등록하면 캘린더에 오전 오후 반차로 표시된다")
        void hrRegisteredHalfDayRuleShowsAsAmPmHalfOnCalendar() {
            // when: 인사관리자가 홍길동의 생일 규정 오후 반차를 등록
            service.register(ADMIN, new LeaveRequestDtos.Register(EMP, condolence.getId(), TUE, TUE, "생일", null,
                    birthday.getId(), HalfDayPart.PM));

            // then: 캘린더 제목 "홍길동 - 경조사 휴가(생일) 오후 반차", 0.5일로 저장
            org.mockito.ArgumentCaptor<com.company.leave.calendar.domain.CalendarEvent> event =
                    org.mockito.ArgumentCaptor.forClass(com.company.leave.calendar.domain.CalendarEvent.class);
            verify(calendarEventRepository).save(event.capture());
            assertThat(event.getValue().getTitle()).isEqualTo("홍길동 - 경조사 휴가(생일) 오후 반차");
            assertThat(saved.values()).singleElement()
                    .satisfies(r -> assertThat(r.getDays()).isEqualByComparingTo("0.5"));

            // 등록 메일: 대상자는 휴가 주인, 휴가 구분은 "종류 (규정)"
            org.mockito.ArgumentCaptor<Object> events = org.mockito.ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(events.capture());
            assertThat(events.getAllValues()).filteredOn(com.company.leave.mail.LeaveMail.class::isInstance)
                    .singleElement()
                    .satisfies(m -> assertThat(((com.company.leave.mail.LeaveMail) m).text())
                            .contains("대상자: 홍길동")
                            .contains("휴가 구분: 경조사 휴가 (생일)")
                            .contains("휴가 기간: 2027-05-04 (0.5일, 오후 반차)"));
        }

        // 규정이 있는 종류(경조사)는 규정 선택이 필수다(8756bdd).
        @Test
        @DisplayName("규정이 있는 종류는 규정을 고르지 않으면 신청할 수 없다")
        void rejectsTypeWithRulesWhenNoRuleChosen() {
            // when & then: 규정 없이 낸 경조사 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, null))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID);
                        assertThat(ex.getMessage()).contains("사유(규정)를 선택");
                    });
        }

        // 그 종류에 속하지 않는 규정 id 는 받지 않는다.
        @Test
        @DisplayName("해당 종류의 규정이 아니면 신청할 수 없다")
        void rejectsRuleOfAnotherType() {
            // when & then: 경조사에 없는 규정(99) 신청은 규정 오류
            assertThatThrownBy(() -> applyCondolence(TUE, TUE, 99L))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID));
        }

        // 규정 일수는 근무일로 센다: 화~다음 주 월(달력 7일)은 주말을 빼면 5일이라 본인 결혼(5일) 안이다.
        @Test
        @DisplayName("주말을 뺀 근무일이 규정 일수 이내면 신청되고 규정을 기록한다")
        void appliesWithinRuleWorkdaysAndRecordsRule() {
            // when: 05-04~05-10 본인 결혼 규정으로 신청
            LeaveRequest request = applyCondolence(TUE, MON_NEXT, ownWedding.getId());

            // then: 5일, 규정 id·이름·일수 기록, 차감 0
            assertThat(request.getDays()).isEqualByComparingTo("5");
            assertThat(request.getSpecialRuleId()).isEqualTo(1L);
            assertThat(request.getSpecialRuleName()).isEqualTo("본인 결혼");
            assertThat(request.getSpecialRuleDays()).isEqualByComparingTo("5");
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
        }

        // 경계 바로 위: 근무일 6일이면 규정 5일을 넘어 거부한다.
        @Test
        @DisplayName("근무일이 규정 일수를 넘으면 거부한다")
        void rejectsWorkdaysOverRuleDays() {
            // when & then: 05-04~05-11(근무일 6일)은 규정 초과 오류, 최대 5일·신청 6일 안내
            assertThatThrownBy(() -> applyCondolence(TUE, MON_NEXT.plusDays(1), ownWedding.getId()))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_EXCEEDED);
                        assertThat(ex.getMessage()).contains("최대 5일").contains("신청 6일");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 횟수 제한이 없는 규정은 같은 규정을 여러 번 쓸 수 있다.
        @Test
        @DisplayName("같은 규정을 여러 번 신청할 수 있다")
        void allowsSameRuleMultipleTimes() {
            // when: 자녀 결혼 규정으로 두 번 신청
            applyCondolence(TUE, TUE, childWedding.getId());
            applyCondolence(TUE.plusDays(7), TUE.plusDays(7), childWedding.getId());

            // then: 두 건 모두 자녀 결혼으로 저장
            assertThat(saved.values()).hasSize(2)
                    .allSatisfy(r -> assertThat(r.getSpecialRuleName()).isEqualTo("자녀 결혼"));
        }

        // 규정이 없는 종류(연차)에 규정 id 를 보내면 거부한다.
        @Test
        @DisplayName("규정이 없는 종류에 규정을 보내면 거부한다")
        void rejectsRuleForTypeWithoutRules() {
            // when & then: 연차에 본인 결혼 규정을 붙이면 규정 오류
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE, TUE, "사유", null, ownWedding.getId())))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_INVALID));
        }

        // 경조사를 지정한 규정으로 신청하고 저장된 신청을 돌려준다
        private LeaveRequest applyCondolence(LocalDate start, LocalDate end, Long ruleId) {
            LeaveRequestDtos.Response response = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), start, end, "사유", null, ruleId));
            return saved.get(response.id());
        }

        // 횟수 제한 없는 경조사 규정
        private static SpecialLeaveRule rule(long id, String name, String days) {
            return rule(id, name, days, null);
        }

        // 경조사 규정(annualLimit 이 null 이면 연간 횟수 제한 없음)
        private static SpecialLeaveRule rule(long id, String name, String days, Integer annualLimit) {
            SpecialLeaveRule rule = new SpecialLeaveRule(name, new BigDecimal(days), "CONDOLENCE", (int) id, annualLimit);
            ReflectionTestUtils.setField(rule, "id", id);
            return rule;
        }
    }

    // 금지 기간·최소 사전 신청일·최대 연속 사용일·팀 최소 보류 인원과 거기서 빠지는 종류(5장 "사용 통제", d7b19f8·340140a)
    @Nested
    @DisplayName("연차 사용 금지 기간과 사용 통제")
    class UsageControlExemptions {

        // 340140a: 금지 기간 허용은 종류마다 정한다. 경조사·공가는 되고, 병가와 연차는 막힌다.
        @Test
        @DisplayName("금지 기간에 경조사와 공가는 신청되고 병가와 연차는 막힌다")
        void blackoutAllowsCondolenceAndOfficialButBlocksSickAndAnnual() {
            // given: 모든 날이 금지 기간, 잔여 0일
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
            setRemaining(0);

            // when & then: 경조사·공가는 결재 대기로 저장, 병가·연차는 금지 기간으로 거부
            assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request(publicDuty, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertBlockedByBlackout(sick);
            assertBlockedByBlackout(annual);
        }

        // 미리보기도 실제 신청과 같은 금지 기간 판단을 낸다.
        @Test
        @DisplayName("금지 기간 미리보기도 실제 신청과 같다")
        void blackoutPreviewMatchesSubmit() {
            // given: 모든 날이 금지 기간, 잔여 0일
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
            setRemaining(0);

            // when: 병가·공가 미리보기
            LeaveRequestDtos.Eligibility sickPreview = service.eligibility(EMP, sick.getId(), TUE, TUE, null, null);
            LeaveRequestDtos.Eligibility publicDutyPreview = service.eligibility(EMP, publicDuty.getId(), TUE, TUE, null, null);

            // then: 병가는 금지 기간 사유로 불가, 공가는 가능
            assertThat(sickPreview.allowed()).isFalse();
            assertThat(sickPreview.reason()).isEqualTo(ErrorCode.LEAVE_BLACKOUT.defaultMessage());
            assertThat(publicDutyPreview.allowed()).isTrue();
        }

        // 2026-10-26 사용자 결정(V29): 금지 기간 허용은 차감 방식에 합쳤다. 공가를 연차 차감으로 바꾸면 금지 기간에 막힌다.
        @Test
        @DisplayName("공가를 연차처럼 차감으로 바꾸면 금지 기간에는 막힌다")
        void officialSetToDeductIsBlockedInBlackout() {
            // given: 모든 날이 금지 기간, 잔여 5일, 공가를 연차 1일 차감 방식으로 수정
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
            setRemaining(5);
            publicDuty.update("공가", BigDecimal.ONE, true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#000", 1, true);

            // when & then: 연차와 무관이 아니게 됐으니 금지 기간 신청 불가
            assertThatThrownBy(() -> request(publicDuty, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.LEAVE_BLACKOUT);
        }

        // 반대로 병가를 연차 차감 방식으로 바꾸면 차감은 되지만 금지 기간 불허는 그대로다.
        @Test
        @DisplayName("병가를 연차처럼 차감으로 바꾸면 차감되고 금지 기간에는 여전히 막힌다")
        void sickSetToDeductIsDeductedAndStillBlockedInBlackout() {
            // given: 잔여 5일, 병가를 연차 1일 차감 방식으로 수정
            setRemaining(5);
            sick.update("병가", BigDecimal.ONE, false, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#000", 1, true);

            // when & then: 금지 기간인 날에는 병가가 막힌다
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
            assertBlockedByBlackout(sick);

            // when & then: 금지 기간이 아니면 신청되고 1일 차감
            when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(false);
            assertThat(request(sick, null).getDeductedDays()).isEqualByComparingTo("1");
        }

        // 연차와 무관한 경조사는 마이너스 불허·잔여 0이어도 신청되고 차감하지 않는다(같은 조건의 연차는 잔여 부족).
        @Test
        @DisplayName("연차와 무관한 경조사는 잔여 연차가 없어도 신청되고 차감하지 않는다")
        void nonDeductCondolenceAppliesWithoutRemainingAndNoDeduction() {
            // given: 마이너스 연차 불허, 잔여 0일
            when(policy.isAllowNegative()).thenReturn(false);
            setRemaining(0);

            // when: 경조사 신청
            LeaveRequest request = request(condolence, null);

            // then: 결재 대기, 차감 0. 같은 조건의 연차는 잔여 부족으로 거부
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request.getDeductedDays()).isEqualByComparingTo("0");
            assertThatThrownBy(() -> request(annual, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_LEAVE_BALANCE));
        }

        // 이 종류의 05-04 신청이 금지 기간 오류로 거부되는지 확인
        private void assertBlockedByBlackout(LeaveType type) {
            assertThatThrownBy(() -> request(type, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT));
        }

        // d7b19f8: 최소 사전 신청일은 일반 연차 차감 종류에만 건다. 병가·공가에는 적용하지 않는다.
        @Test
        @DisplayName("최소 사전 신청 기한은 병가와 공가에도 적용하지 않는다")
        void minAdvanceNoticeDoesNotApplyToSickOrOfficial() {
            // given: 최소 사전 신청 10000일, 잔여 0일
            lenient().when(policy.getMinAdvanceDays()).thenReturn(10_000);
            setRemaining(0);

            // when & then: 05-04 병가·공가 모두 결재 대기로 저장
            assertThat(request(sick, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request(publicDuty, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 최소 사전 신청일은 경조사에도 적용하지 않는다(같은 조건의 연차는 막혀 대조된다).
        @Test
        @DisplayName("최소 사전 신청 기한은 경조사에 적용하지 않는다")
        void minAdvanceNoticeDoesNotApplyToCondolence() {
            // given: 최소 사전 신청 10000일
            when(policy.getMinAdvanceDays()).thenReturn(10_000);

            // when & then: 경조사는 저장되고 연차는 사전 신청 기한 오류
            assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThatThrownBy(() -> request(annual, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MIN_ADVANCE));
        }

        // 최대 연속 사용일은 경조사에 적용하지 않는다(같은 조건의 연차 3일은 막힌다).
        @Test
        @DisplayName("최대 연속 사용일은 경조사에 적용하지 않는다")
        void maxConsecutiveDaysDoesNotApplyToCondolence() {
            // given: 최대 연속 사용 1일
            when(policy.getMaxConsecutiveDays()).thenReturn(1);

            // when & then: 경조사 3일은 신청되고 연차 3일은 연속 사용 한도 오류
            LeaveRequestDtos.Response ok = service.create(EMP,
                    new LeaveRequestDtos.Create(condolence.getId(), TUE, TUE.plusDays(2), "사유"));
            assertThat(ok.days()).isEqualByComparingTo("3");
            assertThatThrownBy(() -> service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE.plusDays(7), TUE.plusDays(9), "사유")))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MAX_CONSECUTIVE));
        }

        // d6affa4·4916d84: 팀 최소 보류 인원은 신청을 막지 않고 결재 때 경고만 한다.
        @Test
        @DisplayName("팀 최소 보류 인원보다 적게 남아도 연차와 경조사 모두 신청은 막지 않는다")
        void belowTeamMinStaffDoesNotBlockAnnualOrCondolenceApply() {
            // given: 개발팀 3명, 최소 보류 3명, 동료 한 명이 같은 날 승인 휴가
            stubSameDepartmentColleagueLeave(3, 3, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED));

            // when & then: 연차·경조사 모두 결재 대기로 저장된다
            assertThat(request(annual, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(request(condolence, null).getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 결재함 경고: 부서 재직 인원에서 그날 쉬는 사람(승인·결재 대기·이 신청)을 빼 남는 인원을 세고 내역을 문구로 보여 준다.
        @Test
        @DisplayName("결재함 경고는 부서 재직 인원에서 결재 대기와 승인 휴가를 함께 빼서 남는 인원을 센다")
        void approvalWarningCountsStaffMinusPendingAndApprovedLeave() {
            // given: 5명 중 동료 2명(승인·결재 대기)과 이 신청이 쉬면 2명이 남아 최소 보류 인원 3명보다 적다
            stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED),
                    colleagueLeave(12L, TUE, TUE, LeaveRequestStatus.PENDING));
            LeaveRequest request = request(annual, null);

            // when & then: 결재함 경고에 05-04 남는 인원 2명과 부재 내역(승인 1·결재 대기 1·이 신청)
            assertThat(approvalWarning(request)).isEqualTo(TUE.getMonthValue() + "/" + TUE.getDayOfMonth()
                    + " 개발팀 남는 인원 2명(전체 5명 · 부재 3명: 승인 1명 · 결재 대기 1명 · 이 신청)으로"
                    + " 최소 보류 인원(3명)보다 적습니다. 승인 여부를 판단해 주세요.");
        }

        // 경계: 남는 인원이 최소 보류 인원과 같으면 경고하지 않는다.
        @Test
        @DisplayName("남는 인원이 최소 보류 인원 이상이면 결재함 경고가 없다")
        void noApprovalWarningWhenRemainingStaffMeetsMinimum() {
            // given: 5명 중 2명(동료·이 신청)이 쉬어도 3명이 남는다(최소 보류 3명)
            stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.PENDING));

            // when & then: 경조사 신청의 결재함 경고는 없다
            assertThat(approvalWarning(request(condolence, null))).isNull();
        }

        // 날마다 따로 센다: 신청 기간 안이어도 다른 날 쉬는 동료를 같은 날로 합치지 않는다.
        @Test
        @DisplayName("다른 날 쉬는 동료는 같은 날로 세지 않는다")
        void colleagueOffOnOtherDayIsNotCounted() {
            // given: 화·수 신청, 동료 한 명은 화요일만, 다른 한 명은 수요일만 → 날마다 2명(이 신청 포함)만 쉬어 5명 중 3명이 남는다
            stubSameDepartmentColleagueLeave(3, 5, colleagueLeave(11L, TUE, TUE, LeaveRequestStatus.APPROVED),
                    colleagueLeave(12L, TUE.plusDays(1), TUE.plusDays(1), LeaveRequestStatus.PENDING));
            LeaveRequestDtos.Response r = service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE, TUE.plusDays(1), "사유"));

            // when & then: 결재함 경고 없음
            assertThat(approvalWarning(saved.get(r.id()))).isNull();
        }

        // d673c0c: 공휴일은 근무일이 아니므로 그날 쉬는 사람이 많아도 부재로 세지 않는다.
        @Test
        @DisplayName("공휴일은 부재로 세지 않는다")
        void holidayIsNotCountedAsAbsence() {
            // given: 화~목 신청인데 수요일이 공휴일, 그 수요일에 동료 2명이 쉰다(4명, 최소 보류 3명)
            java.time.LocalDate wed = TUE.plusDays(1);
            stubSameDepartmentColleagueLeave(3, 4, colleagueLeave(11L, wed, wed, LeaveRequestStatus.APPROVED),
                    colleagueLeave(12L, wed, wed, LeaveRequestStatus.PENDING));
            lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                    .thenReturn(List.of(new com.company.leave.calendar.domain.Holiday(wed, "임시공휴일")));
            LeaveRequestDtos.Response r = service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE, TUE.plusDays(2), "사유"));

            // when & then: 근무일(화·목)에는 3명이 남아 경고 없음
            assertThat(approvalWarning(saved.get(r.id()))).isNull();
        }

        // 다른 부서 사람의 휴가는 이 부서 남는 인원에 영향이 없고, 반려·취소된 휴가는 겹침 조회 조건(상태)에서 빠진다.
        @Test
        @DisplayName("다른 부서와 반려 취소된 휴가는 세지 않는다")
        void otherDepartmentAndRejectedOrCancelledLeaveAreNotCounted() {
            // given: 개발팀 2명·최소 보류 1명, 같은 날 영업팀 직원의 휴가가 겹침 조회에 섞여 들어옴
            Employee otherDeptEmployee = Employee.builder().email("other@company.com").passwordHash("h").name("타부서")
                    .department(new com.company.leave.department.domain.Department("영업팀", null, 0)).build();
            ReflectionTestUtils.setField(otherDeptEmployee.getDepartment(), "id", 9L);
            ReflectionTestUtils.setField(otherDeptEmployee, "id", 21L);
            LeaveRequest otherDeptLeave = new LeaveRequest(otherDeptEmployee, annual, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
            stubSameDepartmentColleagueLeave(1, 2, otherDeptLeave);

            // when & then: 개발팀은 이 신청만 빠져 1명이 남아 경고 없음(타부서 휴가까지 셌다면 0명이 남아 경고)
            assertThat(approvalWarning(request(annual, null))).isNull();
            // then: 겹치는 휴가는 결재 대기·승인·취소 요청 중 상태로만 찾는다(반려·취소된 휴가는 조회에 들어오지 않는다)
            @SuppressWarnings("unchecked")
            ArgumentCaptor<java.util.Collection<LeaveRequestStatus>> statuses =
                    ArgumentCaptor.forClass(java.util.Collection.class);
            verify(requestRepository, atLeastOnce()).findByStatusInOverlapping(statuses.capture(), any(), any());
            assertThat(statuses.getAllValues()).allSatisfy(s -> assertThat(s)
                    .containsExactlyInAnyOrder(LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED,
                            LeaveRequestStatus.CANCEL_REQUESTED)
                    .doesNotContain(LeaveRequestStatus.REJECTED, LeaveRequestStatus.CANCELLED));
        }

        // 부서 인원이 최소 보류 인원과 같으면 한 명만 쉬어도 경고한다.
        @Test
        @DisplayName("부서 인원이 최소 보류 인원보다 적으면 혼자 쉬어도 경고한다")
        void warnsEvenAloneWhenDepartmentSmallerThanMinimum() {
            // given: 개발팀 2명, 최소 보류 2명, 다른 휴가 없음
            stubSameDepartmentColleagueLeave(2, 2);

            // when & then: 경고에 남는 인원 1명과 최소 보류 인원(2명)
            assertThat(approvalWarning(request(annual, null)))
                    .contains("개발팀 남는 인원 1명(전체 2명 · 부재 1명: 승인 0명 · 결재 대기 0명 · 이 신청)")
                    .contains("최소 보류 인원(2명)");
        }

        // 관리 전용 계정은 재직 인원에 들어가지 않으므로 그 휴가도 부재로 빼지 않는다.
        @Test
        @DisplayName("관리 전용 계정의 휴가는 남는 인원을 줄이지 않는다")
        void adminOnlyAccountLeaveDoesNotReduceRemainingStaff() {
            // given: 재직 인원 3명(관리 전용 계정은 인원에 없음), 최소 보류 2명. 관리 전용 계정이 같은 날 쉬어도 2명이 남는다
            LeaveRequest adminLeave = colleagueLeave(15L, TUE, TUE, LeaveRequestStatus.APPROVED);
            ReflectionTestUtils.setField(adminLeave.getEmployee(), "systemAccount", true);
            stubSameDepartmentColleagueLeave(2, 3, adminLeave);

            // when & then: 결재함 경고 없음
            assertThat(approvalWarning(request(annual, null))).isNull();
        }

        // 여러 날 신청이면 가장 적게 남는 날을 골라 경고한다.
        @Test
        @DisplayName("가장 적게 남는 날을 알려 준다")
        void reportsDayWithFewestRemainingStaff() {
            // given: 화·수 신청. 화요일은 동료 1명, 수요일은 동료 2명이 쉰다 → 4명 중 수요일에 1명만 남는다
            java.time.LocalDate wed = TUE.plusDays(1);
            stubSameDepartmentColleagueLeave(3, 4, colleagueLeave(11L, TUE, wed, LeaveRequestStatus.APPROVED),
                    colleagueLeave(12L, wed, wed, LeaveRequestStatus.PENDING));
            LeaveRequestDtos.Response r = service.create(EMP,
                    new LeaveRequestDtos.Create(annual.getId(), TUE, wed, "사유"));

            // when & then: 경고는 수요일 기준(남는 인원 1명, 부재 3명)
            assertThat(approvalWarning(saved.get(r.id())))
                    .startsWith(wed.getMonthValue() + "/" + wed.getDayOfMonth() + " 개발팀 남는 인원 1명(전체 4명 · 부재 3명");
        }

        private final com.company.leave.department.domain.Department devTeam = department();

        // 팀 최소 보류 인원 계산에 쓰는 개발팀(id 3)
        private com.company.leave.department.domain.Department department() {
            com.company.leave.department.domain.Department team =
                    new com.company.leave.department.domain.Department("개발팀", null, 0);
            ReflectionTestUtils.setField(team, "id", 3L);
            return team;
        }

        /**
         * 신청자를 개발팀에 넣고, 팀 최소 보류 인원과 개발팀 재직 인원, 겹치는 다른 사람의 휴가(대기·승인·취소 요청 중 조회 결과)를 정한다.
         */
        private void stubSameDepartmentColleagueLeave(int minStaff, long headcount, LeaveRequest... leaves) {
            ReflectionTestUtils.setField(employee, "department", devTeam);
            lenient().when(requestRepository.findByStatusInOverlapping(any(), any(), any())).thenReturn(List.of(leaves));
            lenient().when(policy.getMinTeamStaff()).thenReturn(minStaff);
            lenient().when(employeeService.activeStaffCount(3L)).thenReturn(headcount);
        }

        // 개발팀 동료의 휴가(APPROVED 면 승인 처리, 아니면 결재 대기)
        private LeaveRequest colleagueLeave(long id, java.time.LocalDate start, java.time.LocalDate end,
                                   LeaveRequestStatus status) {
            Employee mate = Employee.builder().email("mate" + id + "@company.com").passwordHash("h").name("동료" + id)
                    .department(devTeam).build();
            ReflectionTestUtils.setField(mate, "id", id);
            LeaveRequest leave = new LeaveRequest(mate, annual, start, end, BigDecimal.ONE, BigDecimal.ONE, 2027, "휴가");
            if (status == LeaveRequestStatus.APPROVED) {
                leave.approve(mate, TestClock.CLOCK.instant());
            }
            return leave;
        }

        // 이 신청 하나가 든 인사관리자 결재함을 열어 결재 경고 문구를 읽는다
        private String approvalWarning(LeaveRequest request) {
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(request));
            return service.pendingForApprover(ADMIN).getFirst().approvalWarning();
        }
    }

    // --- helpers ---

    // 휴가 종류(id 고정): 단위, 연차 차감 여부, 연차 소진 후 사용 여부를 정한다
    private static LeaveType leaveType(long id, String code, String name, String deduct, DayPortion portion,
                                boolean deductFromAnnual, boolean requiresAnnualExhausted) {
        LeaveType type = new LeaveType(code, name, new BigDecimal(deduct), true, portion, deductFromAnnual,
                requiresAnnualExhausted, "#000", 1);
        ReflectionTestUtils.setField(type, "id", id);
        return type;
    }

    /** 승인 기준 잔여 연차를 맞춘다(부여 = 잔여, 사용·소멸 0 기준에서 현재 소멸분은 유지). */
    private void setRemaining(double remaining) {
        balance.setGranted(BigDecimal.valueOf(remaining).add(balance.getUsed()).add(balance.getExpired()));
    }

    /** TUE 하루짜리 승인 휴가를 취소 요청 중으로 만들어 겹침 조회에 걸리게 한다. */
    private void existingCancelRequested(LeaveType type, BigDecimal days) {
        LeaveRequest r = new LeaveRequest(employee, type, TUE, TUE, days, days, 2027, "기존");
        r.approve(employee, TestClock.CLOCK.instant());
        r.requestCancel("일정 변경");
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(List.of(r));
    }

    // 직원이 05-04 하루를 신청(시간차 시간)하고 저장된 신청을 돌려준다. 시간차는 09:00 부터
    private LeaveRequest request(LeaveType type, Integer hours) {
        LocalTime start = type.getPortion() == DayPortion.HOURLY ? LocalTime.of(9, 0) : null;
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(type.getId(), TUE, TUE, "사유", hours, null, null, start));
        return saved.get(response.id());
    }

    // 직원이 05-04 에 시작 시각을 정해 시간차를 신청한다
    private LeaveRequest hourlyRequest(int hours, LocalTime start) {
        LeaveRequestDtos.Response response = service.create(EMP,
                new LeaveRequestDtos.Create(hourly.getId(), TUE, TUE, "사유", hours, null, null, start));
        return saved.get(response.id());
    }

    /** 같은 날(TUE) 대기 중인 시각이 있는 시간차. */
    private void existingHourly(LocalTime start, LocalTime end) {
        int hours = end.getHour() - start.getHour();
        BigDecimal days = new BigDecimal("0.125").multiply(BigDecimal.valueOf(hours));
        LeaveRequest existing = new LeaveRequest(employee, hourly, TUE, TUE, days, days, 2027, "기존");
        existing.markTime(start, end);
        List<LeaveRequest> current = new java.util.ArrayList<>(
                requestRepository.findActiveOverlapping(EMP, TUE, TUE));
        current.add(existing);
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(current);
    }

    /** 같은 날(TUE) 대기 중인 기존 신청. */
    private void existingRequest(LeaveType type, String days) {
        LeaveRequest existing = new LeaveRequest(employee, type, TUE, TUE, new BigDecimal(days),
                new BigDecimal(days), 2027, "기존");
        List<LeaveRequest> current = new java.util.ArrayList<>(
                requestRepository.findActiveOverlapping(EMP, TUE, TUE));
        current.add(existing);
        when(requestRepository.findActiveOverlapping(EMP, TUE, TUE)).thenReturn(current);
    }
}
