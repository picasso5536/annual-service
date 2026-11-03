package com.company.leave.award;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.award.domain.AwardItem;
import com.company.leave.award.domain.AwardStatus;
import com.company.leave.award.domain.LeaveAward;
import com.company.leave.award.dto.AwardDtos;
import com.company.leave.award.repository.AwardItemRepository;
import com.company.leave.award.repository.LeaveAwardRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.ServiceAwardLookup;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 일반 포상 자동 승인은 같은 직원·같은 항목·같은 연차 기간에 한 번만 하고, 잔액의 포상 칸이 넘치기 전에 400 으로 막는다.
 * <ul>
 *   <li>그 기간에 같은 항목을 이미 받았으면(자동 승인·결재 승인·지급, 회수된 것 포함) 신청은 받되 결재 대기로 두고
 *       인사관리자에게 평소처럼 결재를 요청한다. 다른 항목이나 다음 연차 기간이면 다시 자동 승인한다.</li>
 *   <li>직원 잠금을 잡은 뒤에 세어 같은 직원의 동시 신청이 둘 다 자동 승인되지 않게 한다.</li>
 *   <li>승인·지급·자동 승인으로 포상 칸(NUMERIC(6,3), 999.999일)을 넘게 되면 DB 오류 대신 400 안내.</li>
 * </ul>
 * <p>근거: docs/decisions/2026-10-28-security-review.md M3(자동 승인 상태에서 30일 항목을 반복 신청해 잔여를 999.999일까지
 * 늘릴 수 있었다), docs/policy/policy-overview.md "일반 포상", docs/decisions/2026-10-23-general-award-leave.md.
 * <p>고정 오늘은 2026-10-21({@link TestClock}). 직원은 2020-03-02 입사(입사일 기준)라 지금 기간은 2026년 기간
 * (2026-03-02 ~ 2027-03-01)이다. 저장한 포상 기록은 메모리에 쌓이고, "이 기간에 받았는지" 조회는 그 기록으로 답한다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("일반 포상 자동 승인 한 번만")
class AwardAutoApprovalOncePerPeriodTest {

    private static final int currentPeriod = 2026;

    @Mock private AwardItemRepository itemRepository;
    @Mock private LeaveAwardRepository awardRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private PolicyService policyService;
    @Mock private AwardMessenger messenger;
    @Mock private AuditService auditService;

    private AwardService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Integer, LeaveBalance> balances = new HashMap<>();
    private final Map<Long, LeaveAward> saved = new HashMap<>();

    private Employee targetEmployee;
    private Employee hr;
    private AwardItem projectItem;
    private AwardItem excellentStaffItem;

    // 공통 준비: 직원(10)·인사관리자(11), 항목 "프로젝트 완성" 30일·"우수 사원" 1일, 자동 승인 켜짐.
    // 저장한 기록은 Map 에 쌓이고, 이 기간에 받았는지 조회는 그 기록의 직원·항목·기간·상태로 답한다
    @BeforeEach
    void setUp() {
        service = service(TestClock.CLOCK);
        policy.changeAwardAutoApprove(true);

        targetEmployee = employee(10L, "홍길동", Role.EMPLOYEE);
        hr = employee(11L, "이인사", Role.HR_ADMIN);
        projectItem = awardItem(1L, "프로젝트 완성", "30");
        excellentStaffItem = awardItem(2L, "우수 사원", "1");

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(itemRepository.findById(1L)).thenReturn(Optional.of(projectItem));
        lenient().when(itemRepository.findById(2L)).thenReturn(Optional.of(excellentStaffItem));
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(targetEmployee));
        lenient().when(employeeRepository.findById(11L)).thenReturn(Optional.of(hr));
        lenient().when(employeeRepository.findIdsByAnyRoleAndStatus(any(), any())).thenReturn(List.of(11L));
        lenient().when(employeeRepository.findAllById(List.of(11L))).thenReturn(List.of(hr));
        lenient().when(employeeRepository.findAllById(List.of(10L))).thenReturn(List.of(targetEmployee));
        lenient().when(balanceService.getOrCreate(eq(10L), anyInt())).thenAnswer(inv ->
                balances.computeIfAbsent(inv.<Integer>getArgument(1), y -> new LeaveBalance(10L, y)));
        lenient().when(awardRepository.save(any(LeaveAward.class))).thenAnswer(inv -> {
            LeaveAward a = inv.getArgument(0);
            ReflectionTestUtils.setField(a, "id", 100L + saved.size());
            saved.put(a.getId(), a);
            return a;
        });
        lenient().when(awardRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(saved.get(inv.<Long>getArgument(0))));
        lenient().when(awardRepository.findCurrentStatus(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(saved.get(inv.<Long>getArgument(0))).map(LeaveAward::getStatus));
        lenient().when(awardRepository.existsInPeriod(anyLong(), anyLong(), anyInt(), anyCollection()))
                .thenAnswer(inv -> {
                    Long employeeId = inv.getArgument(0);
                    Long itemId = inv.getArgument(1);
                    int year = inv.getArgument(2);
                    Collection<AwardStatus> statuses = inv.getArgument(3);
                    return saved.values().stream().anyMatch(a -> a.getEmployee().getId().equals(employeeId)
                            && a.getItem() != null && a.getItem().getId().equals(itemId)
                            && a.getAppliedYear() != null && a.getAppliedYear() == year
                            && statuses.contains(a.getStatus()));
                });
    }

    // M3 의 핵심 경계: 첫 신청은 자동, 같은 기간·같은 항목의 두 번째부터는 사람이 결재한다. 신청 자체는 막지 않는다.
    @Test
    @DisplayName("첫 신청은 자동 승인되고 같은 기간 같은 항목의 두 번째는 결재 대기로 남는다")
    void firstIsAutoApprovedSecondSameItemInPeriodStaysPending() {
        // given: "프로젝트 완성"(30일)을 한 번 신청해 자동 승인됨
        AwardDtos.Award firstAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when: 같은 항목을 같은 기간에 다시 신청
        AwardDtos.Award secondAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, "한 번 더"));

        // then: 첫째는 자동 승인, 둘째는 결재 대기(기록은 남음), 잔여에는 30일만 더해짐, 인사관리자에게 결재 요청
        assertThat(firstAward.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(firstAward.autoApproved()).isTrue();
        assertThat(secondAward.status()).isEqualTo(AwardStatus.PENDING);
        assertThat(secondAward.autoApproved()).isFalse();
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("30");
        verify(messenger, times(1)).autoApproved(any(), any(), any());
        verify(messenger).requested(any(), eq(List.of(hr)));
    }

    // 결재 대기로 넘긴 두 번째 신청은 인사관리자가 평소처럼 승인할 수 있어야 한다(막는 것이 아니라 사람이 보게 하는 것).
    @Test
    @DisplayName("결재 대기로 넘긴 두 번째 신청도 인사관리자가 승인하면 더한다")
    void pendingSecondRequestAddsWhenHrApproves() {
        // given: 같은 항목 두 번 신청(둘째는 결재 대기)
        service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        AwardDtos.Award secondAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when: 인사관리자가 둘째를 승인
        AwardDtos.Award approvedAward = service.approve(secondAward.id(), 11L);

        // then: 승인, 잔여에 30일 + 30일
        assertThat(approvedAward.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("60");
    }

    // 한 번만은 "항목마다"다. 다른 항목까지 막으면 정당한 포상도 사람 결재로 밀린다.
    @Test
    @DisplayName("다른 항목은 같은 기간에도 자동 승인된다")
    void differentItemIsAutoApprovedInSamePeriod() {
        // given: "프로젝트 완성"을 이미 자동 승인 받음
        service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when: 같은 기간에 "우수 사원"(1일) 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(2L, null));

        // then: 자동 승인, 잔여에 30 + 1일
        assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(a.autoApproved()).isTrue();
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("31");
    }

    // 기간은 기산일(입사일) 기준이다. 기산일 전날까지는 같은 기간, 기산일부터는 새 기간이라 다시 한 번 자동 승인된다.
    @Test
    @DisplayName("기산일이 지나 다음 기간이 되면 같은 항목도 다시 자동 승인된다")
    void sameItemAutoApprovedAgainInNextPeriod() {
        // given: 2026년 기간 마지막 날(2027-03-01)에 "프로젝트 완성" 자동 승인, 같은 날 두 번째는 결재 대기
        AwardService lastDayService = service(clockAt(LocalDate.of(2027, 3, 1)));
        AwardDtos.Award firstAward = lastDayService.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        AwardDtos.Award sameDayAward = lastDayService.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when: 기산일(2027-03-02)에 같은 항목 신청
        AwardService anchorDateService = service(clockAt(LocalDate.of(2027, 3, 2)));
        AwardDtos.Award newPeriodAward = anchorDateService.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 2026년 기간에 한 번, 2027년 기간에 다시 자동 승인
        assertThat(firstAward.appliedYear()).isEqualTo(2026);
        assertThat(sameDayAward.status()).isEqualTo(AwardStatus.PENDING);
        assertThat(newPeriodAward.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(newPeriodAward.appliedYear()).isEqualTo(2027);
        assertThat(balances.get(2027).getAwarded()).isEqualByComparingTo("30");
    }

    // 회수는 인사관리자의 결정이다. 회수된 포상을 다시 신청해 자동으로 되살리면 그 결정이 없던 일이 된다.
    @Test
    @DisplayName("회수된 포상도 받은 것으로 세어 다시 자동 승인하지 않는다")
    void revokedAwardStillCountsAsReceived() {
        // given: 자동 승인 받은 뒤 인사관리자가 회수
        AwardDtos.Award firstAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        service.revoke(firstAward.id(), 11L, "중복 신청");

        // when: 같은 항목을 다시 신청
        AwardDtos.Award reappliedAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 결재 대기, 잔여의 포상은 회수 뒤 그대로 0
        assertThat(reappliedAward.status()).isEqualTo(AwardStatus.PENDING);
        assertThat(balances.get(currentPeriod).getAwarded()).isZero();
    }

    // 인사관리자가 지급한 것도 그 항목을 받은 것이다. 지급받은 뒤 직접 신청해 같은 포상을 한 번 더 자동으로 받으면 안 된다.
    @Test
    @DisplayName("인사관리자가 지급한 항목도 받은 것으로 센다")
    void hrGrantedItemCountsAsReceived() {
        // given: 인사관리자가 직원에게 "프로젝트 완성" 지급
        service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L), null));

        // when: 직원이 같은 항목 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 결재 대기
        assertThat(a.status()).isEqualTo(AwardStatus.PENDING);
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("30");
    }

    // 반려·철회는 받은 적이 없는 것이다. 이것까지 세면 자동 승인을 켜기 전에 철회한 사람이 자동 승인을 못 받는다.
    @Test
    @DisplayName("반려되거나 철회된 신청은 세지 않는다")
    void rejectedOrWithdrawnRequestsDoNotCount() {
        // given: 자동 승인이 꺼져 있을 때 신청 두 건(하나는 반려, 하나는 철회), 그 뒤 자동 승인을 켬
        policy.changeAwardAutoApprove(false);
        AwardDtos.Award awardToReject = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        AwardDtos.Award awardToWithdraw = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        service.reject(awardToReject.id(), 11L, "대상 아님");
        service.withdraw(awardToWithdraw.id(), 10L);
        policy.changeAwardAutoApprove(true);

        // when: 같은 항목 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 자동 승인
        assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
    }

    // 동시 신청: 세기 전에 직원 잠금을 잡아야, 두 요청이 동시에 "아직 없음"을 보고 둘 다 자동 승인되는 일이 없다.
    // 잠금(pg_advisory_xact_lock)을 기다린 쪽은 앞 요청이 커밋한 기록을 보고 결재 대기가 된다(READ COMMITTED).
    @Test
    @DisplayName("이미 받았는지는 직원 잠금을 잡은 뒤에 센다")
    void countsReceivedAfterLockingEmployee() {
        // when: 신청
        service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 직원 잠금 → 이 기간에 받았는지 조회 → 기록 저장 순서
        InOrder order = inOrder(requestRepository, awardRepository);
        order.verify(requestRepository).lockEmployee(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS, Long.hashCode(10L));
        order.verify(awardRepository).existsInPeriod(eq(10L), eq(1L), eq(currentPeriod), eq(AwardService.ONCE_PER_PERIOD));
        order.verify(awardRepository).save(any(LeaveAward.class));
    }

    // 자동 승인이 꺼져 있으면 셀 필요가 없다(모두 사람이 결재). 꺼진 상태의 동작은 그대로여야 한다.
    @Test
    @DisplayName("자동 승인이 꺼져 있으면 세지 않고 결재 대기로 둔다")
    void autoApprovalOffLeavesPendingWithoutCounting() {
        // given: 자동 승인 꺼짐
        policy.changeAwardAutoApprove(false);

        // when: 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 결재 대기, 조회하지 않음
        assertThat(a.status()).isEqualTo(AwardStatus.PENDING);
        verify(awardRepository, never()).existsInPeriod(anyLong(), anyLong(), anyInt(), anyCollection());
    }

    // --- 포상 칸 한도(999.999일) ---

    // 칸이 넘치면 예전에는 DB 오류(500)였다. 넘기 직전까지는 더하고, 넘게 되는 순간 400 과 알아볼 수 있는 안내를 낸다.
    @Test
    @DisplayName("자동 승인으로 포상 칸 한도를 넘게 되면 400으로 막고 더하지 않는다")
    void autoApprovalOverAwardLimitIsRejectedWith400() {
        // given: 이번 기간 포상이 이미 970일(30일을 더하면 1000일 > 999.999)
        balances.computeIfAbsent(currentPeriod, y -> new LeaveBalance(10L, y)).addAwarded(new BigDecimal("970"));

        // when & then: 400, 안내에 한도, 포상은 970일 그대로
        assertThatThrownBy(() -> service.apply(10L, new AwardDtos.ApplyRequest(1L, null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("999.999일");
                });
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("970");
    }

    // 경계: 한도 안(999.5일)까지는 더한다. 한도 검사가 하나 일찍 막으면 안 된다.
    @Test
    @DisplayName("한도 안이면 더한다")
    void addsWithinLimit() {
        // given: 이번 기간 포상 969.5일(30일을 더하면 999.5일)
        balances.computeIfAbsent(currentPeriod, y -> new LeaveBalance(10L, y)).addAwarded(new BigDecimal("969.5"));

        // when: 신청(자동 승인)
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 승인, 999.5일
        assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("999.5");
    }

    // 한도 검사는 자동 승인만이 아니라 결재 승인·지급에도 같다(세 길 모두 같은 곳에서 더한다).
    @Test
    @DisplayName("결재 승인과 지급도 한도를 넘게 되면 400으로 막는다")
    void approvalAndGrantOverLimitAreRejectedWith400() {
        // given: 자동 승인 꺼짐, 결재 대기 신청 하나, 이번 기간 포상 970일
        policy.changeAwardAutoApprove(false);
        AwardDtos.Award pendingAward = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        balances.computeIfAbsent(currentPeriod, y -> new LeaveBalance(10L, y)).addAwarded(new BigDecimal("970"));

        // when & then: 승인도 지급도 400, 포상은 970일 그대로, 신청은 결재 대기 그대로
        assertThatThrownBy(() -> service.approve(pendingAward.id(), 11L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThatThrownBy(() -> service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("홍길동"));
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("970");
        assertThat(saved.get(pendingAward.id()).getStatus()).isEqualTo(AwardStatus.PENDING);
    }

    // --- helpers ---

    /** 이 시계로 "오늘"을 정한 서비스 */
    private AwardService service(Clock clock) {
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                ServiceAwardLookup.NONE, clock);
        return new AwardService(itemRepository, awardRepository, employeeRepository, requestRepository,
                balanceService, periods, policyService, messenger, auditService, clock);
    }

    /** 그날 09:00(한국 시각)에 멈춘 시계 */
    private static Clock clockAt(LocalDate day) {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        Instant at = day.atTime(9, 0).atZone(seoul).toInstant();
        return Clock.fixed(at, seoul);
    }

    private static AwardItem awardItem(Long id, String name, String days) {
        AwardItem item = new AwardItem(name, null, new BigDecimal(days), 0);
        ReflectionTestUtils.setField(item, "id", id);
        return item;
    }

    // 지정한 권한·이름의 직원(2020-03-02 입사)
    private static Employee employee(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name)
                .hireDate(LocalDate.of(2020, 3, 2)).role(role).status(EmployeeStatus.ACTIVE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
