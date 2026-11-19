package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.backup.MaintenanceMode;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.accrual.AccrualChange;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.ServiceAwardLookup;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 휴직이 연차 부여에 주는 영향: 확정·기간 변경·취소 뒤 다시 계산과 미리보기(휴직 결정 8,
 * docs/decisions/2026-11-17-leave-of-absence.md).
 * <ul>
 *   <li>"비율 차감" 확정 휴직만 줄인다. 종류 값은 신청 때 기록에 남긴 값을 쓴다(출근 인정이면 아무것도 하지 않는다)</li>
 *   <li>연차를 이미 준 뒤 확정·변경·취소되면 그 날들에 기대는 부여를 같은 트랜잭션에서 다시 계산한다(지난 날짜 강제 등록 → 줄고,
 *       취소 → 돌아온다). 아직 시작하지 않은 기간은 건드리지 않는다</li>
 *   <li>미리보기의 숫자는 실제로 다시 부여한 숫자와 같다(같은 계산 한 경로)</li>
 *   <li>관리자 수동 부여처럼 복원 중이면 503, 연차 부여가 돌고 있으면 409</li>
 * </ul>
 * 고정 오늘은 2026-10-21({@link TestClock}). 직원은 2024-03-01 입사(입사일 기준)라 지금 기간은 2026년(2026-03-01 ~
 * 2027-02-28), 그 기간 연차 15일은 이미 받았다. 2025년 기간(2025-03-01 ~ 2026-02-28) 근무일은 260일이다.
 * <p>2026-11-19 점검 M: 이미 끝난 기간의 부여가 줄면 그 기간에 소멸된 연차에서 먼저 메우고 모자란 몫만 다음 기간에서 갚는다.
 * 늘면 다시 소멸한다. 점검 L: 휴직 날에 이미 쓴 연차(반차 포함)는 휴직 근로일로 세지 않는다.
 * 휴직 기록·잔액은 메모리에 두고, 계산기·부여 서비스는 실제 것을 쓴다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴직 연차 다시 계산과 미리보기")
class AbsenceAccrualEffectsTest {

    private static final LocalDate JUNE_1_2025 = LocalDate.of(2025, 6, 1);
    private static final LocalDate AUG_31_2025 = LocalDate.of(2025, 8, 31);

    @Mock private LeaveOfAbsenceRepository absenceRepository;
    @Mock private HolidayRepository holidayRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveBalanceRepository balanceRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private PlatformTransactionManager transactionManager;

    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final List<LeaveOfAbsence> absences = new ArrayList<>();
    private final Map<Integer, LeaveBalance> balances = new TreeMap<>();
    private final MaintenanceMode maintenance = new MaintenanceMode();
    private final AbsenceType contractual =
            new AbsenceType("약정 휴직(개인 사유)", AbsenceCategory.CONTRACTUAL, false, null, null, true, 5);
    private final AbsenceType childcare =
            new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 1);

    private Employee employee;
    private Employee hr;
    private LeaveGrantService grants;
    private AbsenceAccrualEffects effects;

    // 공통 준비: 위 직원과 인사관리자, 2026년 기간 15일 부여, 저장소 쿼리 규칙(확정 + 비율 차감, 시작일순)을 흉내 낸 휴직 조회
    @BeforeEach
    void setUp() {
        employee = Employee.builder().email("e@company.com").passwordHash("h").name("홍길동")
                .hireDate(LocalDate.of(2024, 3, 1)).build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        hr = Employee.builder().email("hr@company.com").passwordHash("h").name("인사").build();
        ReflectionTestUtils.setField(hr, "id", 30L);

        AbsenceAccrualSpans source = new AbsenceAccrualSpans(absenceRepository, holidayRepository, requestRepository);
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(),
                new WorkdayCalculator(), ServiceAwardLookup.NONE, source, TestClock.CLOCK);
        grants = new LeaveGrantService(employeeRepository, balanceRepository, balanceService, periods, policyService,
                requestRepository, transactionManager, TestClock.CLOCK);
        effects = new AbsenceAccrualEffects(periods, policyService, source, grants, maintenance);

        lenient().when(absenceRepository.findAccrualReducing(anyLong())).thenAnswer(inv -> absences.stream()
                .filter(a -> a.getEmployee().getId().equals(inv.getArgument(0))
                        && a.getStatus() == AbsenceStatus.APPROVED && !a.isCountsAsAttendance())
                .sorted(Comparator.comparing(LeaveOfAbsence::getStartDate))
                .toList());
        lenient().when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any())).thenReturn(List.of());
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(employee));
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt()))
                .thenAnswer(inv -> balanceOf(inv.<Integer>getArgument(1)));
        lenient().when(balanceRepository.findByEmployeeIdAndYear(anyLong(), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
        lenient().when(balanceRepository.findByEmployeeIdOrderByYearDesc(anyLong()))
                .thenAnswer(inv -> balances.values().stream()
                        .sorted(Comparator.comparingInt(LeaveBalance::getYear).reversed()).toList());
        balanceOf(2026).setGranted(new BigDecimal("15"));
    }

    // 결정 8 "연차를 이미 준 뒤 휴직이 확정·취소되면 다시 계산": 지난 날짜 강제 등록은 이미 받은 지금 기간 연차를 줄이고,
    // 취소하면 되돌린다. 미리보기 숫자가 실제 부여와 같아야 한다.
    @Test
    @DisplayName("연차를 받은 뒤 지난 기간 휴직을 강제 등록하면 미리보기대로 줄고 취소하면 되돌아온다")
    void backdatedRegistrationReducesGrantAndCancelRestores() {
        // given: 강제 등록 전 미리보기(2025-06-01 ~ 08-31 약정 휴직)
        AbsenceDtos.AccrualImpact preview = effects.preview(employee, false, null, JUNE_1_2025, AUG_31_2025);

        // when: 강제 등록(확정) 뒤 다시 계산
        LeaveOfAbsence absence = register(contractual, JUNE_1_2025, AUG_31_2025);
        effects.recalculate(absence, null, null);

        // then: 2026-03-01 연차 15 → 11.25(근무일 260일 중 65일 휴직), 미리보기와 같은 값
        assertThat(preview.reduces()).isTrue();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.date()).isEqualTo(LocalDate.of(2026, 3, 1));
            assertThat(item.kind()).isEqualTo(AccrualChange.Kind.ANNUAL);
            assertThat(item.before()).isEqualByComparingTo("15");
            assertThat(item.after()).isEqualByComparingTo("11.250");
            assertThat(item.change()).isEqualByComparingTo("-3.750");
        });
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo(preview.items().get(0).after());

        // when: 확정된 휴직 취소 뒤 다시 계산(바뀌기 전 기간을 넘긴다)
        absence.cancel(hr, Instant.now(), "잘못 등록");
        effects.recalculate(absence, JUNE_1_2025, AUG_31_2025);

        // then: 15일로 되돌아온다
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
    }

    // 조기 복직: 줄어든 휴직 날만큼 다음 연차가 돌아온다. 기간 변경 창 미리보기(+)와 실제가 같아야 한다.
    @Test
    @DisplayName("조기 복직하면 미리보기대로 다음 연차가 늘어난다")
    void earlyReturnRaisesGrantAsPreviewed() {
        // given: 2025-06-01 ~ 08-31 확정 휴직이 반영된 2026년 부여(11.25)
        LeaveOfAbsence absence = register(contractual, JUNE_1_2025, AUG_31_2025);
        effects.recalculate(absence, null, null);
        LocalDate newEnd = LocalDate.of(2025, 6, 30);

        // when: 06-30 으로 앞당기는 미리보기, 그 뒤 실제 앞당기기와 다시 계산
        AbsenceDtos.AccrualImpact preview = effects.preview(employee, false, absence.getId(), JUNE_1_2025, newEnd);
        absence.changeEndDate(newEnd);
        effects.recalculate(absence, JUNE_1_2025, AUG_31_2025);

        // then: 6월 근무일 21일만 휴직 → 15 × 239 ÷ 260 = 13.788, 미리보기 11.25 → 13.788(+2.538)
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.before()).isEqualByComparingTo("11.250");
            assertThat(item.after()).isEqualByComparingTo("13.788");
            assertThat(item.change()).isEqualByComparingTo("2.538");
        });
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("13.788");
    }

    // "출근 인정" 종류(신청 때 값)는 연차 계산에 영향이 없다: 미리보기도 "영향 없음", 확정돼도 부여를 건드리지 않는다.
    @Test
    @DisplayName("출근 인정 종류의 휴직은 미리보기도 영향 없음이고 확정돼도 연차가 줄지 않는다")
    void attendanceTypeDoesNotReduce() {
        // given: 2025-06-01 ~ 08-31 육아휴직(출근 인정) 확정
        AbsenceDtos.AccrualImpact preview = effects.preview(employee, true, null, JUNE_1_2025, AUG_31_2025);
        LeaveOfAbsence absence = register(childcare, JUNE_1_2025, AUG_31_2025);

        // when: 확정 뒤 다시 계산, 매일 부여도 한 번
        effects.recalculate(absence, null, null);
        grants.grantCurrentPeriod(10L);

        // then: 영향 없음, 15일 그대로, 다시 계산은 휴직 조회조차 하지 않았다(매일 부여의 조회만)
        assertThat(preview).isEqualTo(AbsenceDtos.AccrualImpact.NOT_REDUCING);
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
        verify(absenceRepository).findAccrualReducing(10L);
    }

    // 아직 시작하지 않은 기간(2027년)의 부여는 지금 만들지 않는다: 그 기간이 시작되면 매일 부여가 휴직을 반영한다.
    // 미리보기는 그 기산일과 줄어들 일수를 보여 준다.
    @Test
    @DisplayName("지금 기간의 휴직은 지금 연차를 건드리지 않고 미리보기로 다음 기산일 차감을 보여 준다")
    void currentPeriodAbsenceShowsNextAnniversaryOnly() {
        // given: 2026-11-02 ~ 12-31 약정 휴직(근무일 44일)
        LocalDate start = LocalDate.of(2026, 11, 2);
        LocalDate end = LocalDate.of(2026, 12, 31);

        // when: 미리보기, 확정 뒤 다시 계산
        AbsenceDtos.AccrualImpact preview = effects.preview(employee, false, null, start, end);
        effects.recalculate(register(contractual, start, end), null, null);

        // then: 2027-03-01 연차(근속 3년 16일) → 16 × 216 ÷ 260 = 13.292, 2026년 15일과 2027년 잔액 행은 그대로
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.date()).isEqualTo(LocalDate.of(2027, 3, 1));
            assertThat(item.before()).isEqualByComparingTo("16");
            assertThat(item.after()).isEqualByComparingTo("13.292");
        });
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
        assertThat(balances).doesNotContainKey(2027);
    }

    // 복원 중에는 연차 데이터 작업을 하지 않는다(관리자 수동 부여와 같은 MaintenanceMode.runDataJob).
    @Test
    @DisplayName("복원 중이면 다시 계산하지 않고 점검 안내로 막는다")
    void blockedDuringRestore() {
        // given: 복원(점검) 중, 지난 날짜 휴직 확정
        LeaveOfAbsence absence = register(contractual, JUNE_1_2025, AUG_31_2025);
        maintenance.begin();

        // when & then: 503 점검 안내, 부여는 그대로
        assertThatThrownBy(() -> effects.recalculate(absence, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.MAINTENANCE);
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
        maintenance.end();
    }

    // 매일 부여·다른 관리자의 수동 부여와 같은 잔액을 함께 고치지 않게 같은 잠금(exclusive)을 쓴다(오류 분석 M5).
    // 잠금을 기다리면 휴직 트랜잭션이 잡은 잔액 행과 엇갈려 멈출 수 있어 기다리지 않고 409 로 되돌린다.
    @Test
    @DisplayName("연차 부여가 돌고 있으면 다시 계산하지 않고 409 로 되돌린다")
    void conflictsWhileGrantRunning() throws Exception {
        // given: 다른 실행이 부여 잠금을 잡고 있다, 지난 날짜 휴직 확정
        LeaveOfAbsence absence = register(contractual, JUNE_1_2025, AUG_31_2025);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> other = CompletableFuture.runAsync(() -> grants.exclusive(() -> {
            holding.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();

        // when & then: 409, 부여는 그대로
        try {
            assertThatThrownBy(() -> effects.recalculate(absence, null, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
            assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
        } finally {
            release.countDown();
            other.get(5, TimeUnit.SECONDS);
        }
    }

    // 바뀐 것이 없으면 잠금도 잡지 않는다: 휴직 날이 모두 주말이면 다시 부여할 것이 없다.
    @Test
    @DisplayName("부여가 달라지지 않으면 잔액을 건드리지 않는다")
    void noRegrantWhenNothingChanges() {
        // given: 2025-06-07 ~ 06-08(토·일) 약정 휴직
        LeaveOfAbsence absence = register(contractual, LocalDate.of(2025, 6, 7), LocalDate.of(2025, 6, 8));

        // when: 다시 계산
        effects.recalculate(absence, null, null);

        // then: 잔액을 만들거나 고치지 않았다
        verify(balanceService, never()).getOrCreate(anyLong(), anyInt());
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("15");
    }

    // 점검 M(2026-11-19): 이미 끝나 정리된 기간의 부여가 줄면 쓰지 않아 소멸된 연차로 먼저 메운다. 예전에는 줄어든 몫이 그대로
    // 마이너스가 돼 지금 기간에서 빠졌다(11일 중 5일만 쓴 직원이 4일을 더 잃는 이중 차감).
    @Test
    @DisplayName("끝난 기간의 부여가 지난 날짜 휴직으로 줄면 소멸된 연차에서 메우고 지금 기간에서 빼지 않는다")
    void closedPeriodDecreaseIsCoveredByExpiredFirst() {
        // given: 2022-03-01 입사, 끝난 2025년 기간 부여 16·사용 5·소멸 11(잔여 0), 지금 2026년 기간 16일
        ReflectionTestUtils.setField(employee, "hireDate", LocalDate.of(2022, 3, 1));
        closedPeriod2025(new BigDecimal("16"), new BigDecimal("5"));
        balanceOf(2026).setGranted(new BigDecimal("16"));

        // when: 2024-06-01 ~ 08-31 약정 휴직을 지난 날짜로 강제 등록하고 다시 계산
        effects.recalculate(register(contractual, LocalDate.of(2024, 6, 1), LocalDate.of(2024, 8, 31)), null, null);

        // then: 2025년 부여 16 × 196 ÷ 261 = 12.015(3.985 줄어듦), 소멸 11 → 7.015 로 메워 잔여 0, 지금 기간 갚을 것 없음
        LeaveBalance closed = balanceOf(2025);
        assertThat(closed.getGranted()).isEqualByComparingTo("12.015");
        assertThat(closed.getExpired()).isEqualByComparingTo("7.015");
        assertThat(closed.remaining()).isEqualByComparingTo("0");
        assertThat(balanceOf(2026).getCarriedOver()).isEqualByComparingTo("0");
        assertThat(balanceOf(2026).remaining()).isEqualByComparingTo("16");
    }

    // 점검 M: 소멸된 몫보다 많이 줄면 모자란 몫만 당겨쓴 연차로 지금 기간에서 갚는다. 휴직을 취소해 그 기간 부여가 다시 늘면
    // 끝난 기간에는 더 쓸 수 없으니 다시 소멸하고, 지금 기간의 마이너스도 그만큼 없어진다(처음 상태로 돌아온다).
    @Test
    @DisplayName("소멸분보다 많이 줄면 모자란 몫만 지금 기간에서 갚고 휴직을 취소하면 다시 소멸해 처음으로 돌아온다")
    void closedPeriodDecreaseBeyondExpiredThenCancelRestores() {
        // given: 2022-03-01 입사, 끝난 2025년 기간 부여 16·사용 14·소멸 2(잔여 0), 지금 2026년 기간 16일
        ReflectionTestUtils.setField(employee, "hireDate", LocalDate.of(2022, 3, 1));
        closedPeriod2025(new BigDecimal("16"), new BigDecimal("14"));
        balanceOf(2026).setGranted(new BigDecimal("16"));
        LocalDate start = LocalDate.of(2024, 6, 1);
        LocalDate end = LocalDate.of(2024, 8, 31);

        // when: 2024-06-01 ~ 08-31 약정 휴직 강제 등록 뒤 다시 계산
        LeaveOfAbsence absence = register(contractual, start, end);
        effects.recalculate(absence, null, null);

        // then: 2025년 12.015 − 14 − 2 = −3.985 중 소멸 2 를 되돌려 −1.985, 그 몫만 2026년 carriedOver 로 갚는다
        assertThat(balanceOf(2025).getExpired()).isEqualByComparingTo("0");
        assertThat(balanceOf(2025).remaining()).isEqualByComparingTo("-1.985");
        assertThat(balanceOf(2026).getCarriedOver()).isEqualByComparingTo("-1.985");

        // when: 휴직 취소 뒤 다시 계산(2025년 부여 16 으로 늘어남)
        absence.cancel(hr, Instant.now(), "잘못 등록");
        effects.recalculate(absence, start, end);

        // then: 늘어난 2025년 잔여 2 는 다시 소멸(쓸 수 없는 끝난 기간), 2026년 갚을 것 없음 → 처음과 같다
        assertThat(balanceOf(2025).getGranted()).isEqualByComparingTo("16");
        assertThat(balanceOf(2025).getExpired()).isEqualByComparingTo("2");
        assertThat(balanceOf(2025).remaining()).isEqualByComparingTo("0");
        assertThat(balanceOf(2026).getCarriedOver()).isEqualByComparingTo("0");
        assertThat(balanceOf(2026).remaining()).isEqualByComparingTo("16");
    }

    // 점검 L(2026-11-19): 늦게 확정된 휴직의 지난 날에 이미 쓴 연차(그대로 둔 휴가)는 휴직 근로일로 세지 않는다. 종일·반차
    // 모두 그날 하루를 뺀다(직원에게 유리). 미리보기와 실제 부여가 같은 날을 빼야 한다.
    @Test
    @DisplayName("휴직 날에 이미 쓴 연차·반차가 있으면 그날은 휴직 근로일로 세지 않고 미리보기와 부여가 같다")
    void annualLeaveDaysInsideAbsenceAreNotCounted() {
        // given: 2025-06-02 ~ 06-03 승인 연차(종일 2일), 2025-06-04 승인 반차
        LeaveRequest fullDays = takenLeave(LocalDate.of(2025, 6, 2), LocalDate.of(2025, 6, 3), "2");
        LeaveRequest halfDay = takenLeave(LocalDate.of(2025, 6, 4), LocalDate.of(2025, 6, 4), "0.5");
        lenient().when(requestRepository.findTakenDeductingBetween(anyLong(), any(), any()))
                .thenReturn(List.of(fullDays, halfDay));

        // when: 2025-06-01 ~ 08-31 약정 휴직 강제 등록 미리보기, 등록 뒤 다시 계산
        AbsenceDtos.AccrualImpact preview = effects.preview(employee, false, null, JUNE_1_2025, AUG_31_2025);
        effects.recalculate(register(contractual, JUNE_1_2025, AUG_31_2025), null, null);

        // then: 휴직 근로일 65 − 3 = 62일 → 15 × 198 ÷ 260 = 11.423, 미리보기와 부여가 같다(3일을 빼지 않으면 11.25)
        assertThat(preview.items()).singleElement()
                .satisfies(item -> assertThat(item.after()).isEqualByComparingTo("11.423"));
        assertThat(balanceOf(2026).getGranted()).isEqualByComparingTo("11.423");
    }

    // 끝난 2025년 기간: 부여 granted, 사용 used, 남은 것은 모두 소멸(잔여 0)
    private void closedPeriod2025(BigDecimal granted, BigDecimal used) {
        LeaveBalance closed = balanceOf(2025);
        closed.setGranted(granted);
        closed.addUsed(used);
        closed.expire(granted.subtract(used));
    }

    // 이 직원의 승인된 연차(days 일, 그만큼 차감)
    private LeaveRequest takenLeave(LocalDate start, LocalDate end, String days) {
        LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);
        LeaveRequest request = new LeaveRequest(employee, annual, start, end, new BigDecimal(days),
                new BigDecimal(days), 2025, "사유");
        ReflectionTestUtils.setField(request, "status", LeaveRequestStatus.APPROVED);
        return request;
    }

    // 강제 등록된(확정) 휴직 기록을 메모리 목록에 넣는다
    private LeaveOfAbsence register(AbsenceType type, LocalDate start, LocalDate end) {
        LeaveOfAbsence absence = LeaveOfAbsence.register(employee, type, start, end, "사유", hr, Instant.now());
        ReflectionTestUtils.setField(absence, "id", (long) absences.size() + 1);
        absences.add(absence);
        return absence;
    }

    // 그 연도 잔액(없으면 빈 잔액을 만들어 둔다)
    private LeaveBalance balanceOf(int year) {
        return balances.computeIfAbsent(year, y -> new LeaveBalance(10L, y));
    }
}
