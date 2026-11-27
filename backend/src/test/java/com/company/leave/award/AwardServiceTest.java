package com.company.leave.award;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditRequestLine;
import com.company.leave.audit.AuditService;
import com.company.leave.award.domain.AwardItem;
import com.company.leave.award.domain.AwardKind;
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
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 일반 포상휴가: 항목을 골라 신청 → 인사관리자 결재(또는 자동 승인) → 오늘이 속한 연차 기간 잔여에 더함, 인사관리자 지급(여러 명),
 * 회수(지금 기간만, 마이너스 허용), 철회(본인·결재 대기만), 신청 시점 값 스냅샷.
 * <p>근거: docs/decisions/2026-10-23-general-award-leave.md(사용자 결정 1~7), policy-overview 2장 "일반 포상".
 * 자가 승인은 이벤트 로그에 "자가 승인" 한 줄만 남긴다: 그 기록이 저장됐을 때(record 가 true)만 같은 요청의 일반 승인 줄을
 * 생략하도록 표시한다(AuditRequestLine, 휴가·휴직 자가 승인과 같은 방식).
 * <p>고정 오늘은 2026-10-21({@link TestClock}). 직원은 2020-03-02 입사(입사일 기준)라 지금 기간은 2026년 기간
 * (2026-03-02 ~ 2027-03-01)이다. 잔액 행은 실제 {@link LeaveBalance} 를 메모리에 둔다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("일반 포상휴가")
class AwardServiceTest {

    private static final int currentPeriod = 2026;
    /** 2020-03-02 입사, 입사일 기준: 지금 기간 2026-03-02 ~ 2027-03-01 의 마지막 날 */
    private static final LocalDate useDeadline = LocalDate.of(2027, 3, 1);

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

    // 공통 준비: 직원(10)·인사관리자(11), 항목 "프로젝트 완성" 2일, 지금 기간 부여 15일. 저장한 기록은 Map 에 쌓이고
    // 지금 상태 조회는 그 기록의 상태를 돌려준다
    @BeforeEach
    void setUp() {
        LeavePeriodCalculator periods = new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                ServiceAwardLookup.NONE, TestClock.CLOCK);
        service = new AwardService(itemRepository, awardRepository, employeeRepository, requestRepository,
                balanceService, periods, policyService, messenger, auditService, TestClock.CLOCK);

        targetEmployee = employee(10L, "홍길동", Role.EMPLOYEE);
        hr = employee(11L, "이인사", Role.HR_ADMIN);
        projectItem = new AwardItem("프로젝트 완성", "OO 프로젝트 마감으로 야근이 많아 지급", new BigDecimal("2"), 0);
        ReflectionTestUtils.setField(projectItem, "id", 1L);

        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(itemRepository.findById(1L)).thenReturn(Optional.of(projectItem));
        lenient().when(employeeRepository.findById(10L)).thenReturn(Optional.of(targetEmployee));
        lenient().when(employeeRepository.findById(11L)).thenReturn(Optional.of(hr));
        lenient().when(employeeRepository.findIdsByAnyRoleAndStatus(any(), any())).thenReturn(List.of(11L));
        lenient().when(employeeRepository.findAllById(List.of(11L))).thenReturn(List.of(hr));
        lenient().when(balanceService.getOrCreate(eq(10L), anyInt())).thenAnswer(inv ->
                balances.computeIfAbsent(inv.<Integer>getArgument(1), y -> new LeaveBalance(10L, y)));
        lenient().when(balanceService.find(eq(10L), anyInt()))
                .thenAnswer(inv -> Optional.ofNullable(balances.get(inv.<Integer>getArgument(1))));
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

        balances.computeIfAbsent(currentPeriod, y -> new LeaveBalance(10L, y)).setGranted(new BigDecimal("15"));
    }

    // --- 신청과 결재 ---

    // 포상은 휴가를 쓰는 신청이 아니라 잔여를 늘리는 신청이다. 결재 전에는 잔여가 그대로여야 한다.
    // 자동 승인이 꺼져 있으면 모두 사람이 결재하므로, 이 기간에 이미 받았는지(한 번만 규칙)도 셀 필요가 없다.
    @Test
    @DisplayName("자동 승인이 꺼져 있으면 신청은 결재 대기로 남고 인사관리자에게 결재를 요청한다")
    void requestStaysPendingAndAsksHrWhenAutoApprovalOff() {
        // given: 자동 승인 꺼짐(기본)

        // when: 직원이 "프로젝트 완성"을 사유와 함께 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, "야근 많았음"));

        // then: 결재 대기, 아직 잔여에 더하지 않음, 인사관리자에게 결재 요청, 이 기간에 받았는지는 조회하지 않음
        assertThat(a.status()).isEqualTo(AwardStatus.PENDING);
        assertThat(a.kind()).isEqualTo(AwardKind.REQUEST);
        assertThat(a.reason()).isEqualTo("야근 많았음");
        assertThat(balances.get(currentPeriod).getAwarded()).isZero();
        verify(messenger).requested(any(), eq(List.of(hr)));
        verify(awardRepository, never()).existsInPeriod(anyLong(), anyLong(), anyInt(), anyCollection());
    }

    // 사용자 결정 3: 자동 승인 스위치를 켜면 신청과 함께 승인된다(결재자 없음). 이벤트 로그에 자동 승인을 남긴다.
    @Test
    @DisplayName("자동 승인이 켜져 있으면 신청과 함께 지금 기간 잔여에 더한다")
    void addsToCurrentPeriodOnRequestWhenAutoApprovalOn() {
        // given: 자동 승인 켜짐
        policy.changeAwardAutoApprove(true);

        // when: 직원이 신청
        AwardDtos.Award a = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // then: 승인(자동, 결재자 없음), 2026년 기간 잔여 15 → 17, 사용 기한(지금 기간 마지막 날)을 담은 승인 안내, 이벤트 로그 "auto_approve"
        assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(a.autoApproved()).isTrue();
        assertThat(a.decidedByName()).isNull();
        assertThat(a.appliedYear()).isEqualTo(currentPeriod);
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("2");
        assertThat(balances.get(currentPeriod).remaining()).isEqualByComparingTo("17");
        verify(messenger).autoApproved(any(), eq(List.of(hr)), eq(useDeadline));
        verify(messenger, never()).requested(any(), any());
        verify(auditService).record(eq("auto_approve"), eq("awards"), anyString(), anyString(), eq(true));
    }

    // 사용자 결정 7: 신청 뒤에 항목 일수를 바꿔도 그 신청은 신청할 때의 일수로 승인된다(v2 와 같은 스냅샷).
    @Test
    @DisplayName("승인하면 오늘이 속한 기간에 신청 시점 일수를 더한다")
    void approvalAddsRequestedDaysToTodaysPeriod() {
        // given: 2일 항목으로 신청한 뒤 항목을 5일로 바꿈
        AwardDtos.Award applied = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        projectItem.update("프로젝트 완성", null, new BigDecimal("5"), 0);

        // when: 인사관리자가 승인
        AwardDtos.Award a = service.approve(applied.id(), 11L);

        // then: 신청 시점 값 2일을 2026년 기간에 더함, 처리자는 인사관리자, 받는 사람에게 사용 기한을 담은 승인 안내
        assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
        assertThat(a.days()).isEqualByComparingTo("2");
        assertThat(a.decidedByName()).isEqualTo("이인사");
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("2");
        verify(messenger).approved(any(), eq(hr), eq(useDeadline));
    }

    // 두 인사관리자가 동시에 누르거나 오래된 화면에서 다시 누르면 두 번 더해지면 안 된다.
    @Test
    @DisplayName("이미 처리된 신청은 다시 승인하거나 반려할 수 없다")
    void cannotApproveOrRejectProcessedRequest() {
        // given: 승인까지 끝난 신청
        AwardDtos.Award applied = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));
        service.approve(applied.id(), 11L);

        // when & then: 다시 승인·반려하면 409, 잔여는 한 번만 더해져 있다
        assertThatThrownBy(() -> service.approve(applied.id(), 11L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
        assertThatThrownBy(() -> service.reject(applied.id(), 11L, "중복"))
                .isInstanceOf(BusinessException.class);
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("2");
    }

    // 반려는 잔여를 바꾸지 않고 사유를 남긴다.
    @Test
    @DisplayName("반려하면 잔여는 그대로이고 사유가 남는다")
    void rejectionKeepsBalanceAndStoresReason() {
        // given: 결재 대기 신청
        AwardDtos.Award applied = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when: "대상 아님"으로 반려
        AwardDtos.Award a = service.reject(applied.id(), 11L, " 대상 아님 ");

        // then: 반려, 사유(앞뒤 공백 없이), 잔여 그대로, 반려 안내
        assertThat(a.status()).isEqualTo(AwardStatus.REJECTED);
        assertThat(a.rejectReason()).isEqualTo("대상 아님");
        assertThat(balances.get(currentPeriod).getAwarded()).isZero();
        verify(messenger).rejected(any(), eq(hr), eq("대상 아님"));
    }

    // 사용자 결정 3: 인사관리자 본인 신청도 본인이 승인할 수 있고, 이벤트 로그에 본인 승인임이 보여야 한다.
    @Test
    @DisplayName("인사관리자가 본인 신청을 승인하면 본인 승인으로 남긴다")
    void hrApprovingOwnRequestIsRecordedAsSelfApproval() {
        // given: 인사관리자(11) 본인 신청
        lenient().when(balanceService.getOrCreate(eq(11L), anyInt())).thenReturn(new LeaveBalance(11L, currentPeriod));
        AwardDtos.Award applied = service.apply(11L, new AwardDtos.ApplyRequest(1L, null));
        MockHttpServletRequest http =
                new MockHttpServletRequest("POST", "/api/awards/1/approve");
        when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(http));

        try {
            // when: 본인이 승인
            service.approve(applied.id(), 11L);

            // then: 이벤트 로그 "self_approve", 같은 요청의 "포상 승인" 줄은 남기지 않도록 표시(두 줄을 한 줄로, 2026-11-27)
            verify(auditService).record(eq("self_approve"), eq("awards"), anyString(), anyString(), eq(true));
            assertThat(AuditRequestLine.isReplaced(http)).isTrue();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    // 사용자 결정 4: 퇴사자는 신청·지급 대상이 아니다.
    @Test
    @DisplayName("퇴사자는 신청할 수 없다")
    void resignedEmployeeCannotRequest() {
        // given: 퇴사한 직원
        targetEmployee.resign(LocalDate.of(2026, 10, 1));

        // when & then: 403, 아무것도 저장하지 않음
        assertThatThrownBy(() -> service.apply(10L, new AwardDtos.ApplyRequest(1L, null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verify(awardRepository, never()).save(any());
    }

    // --- 철회 ---

    // 결재 대기는 본인만 철회한다. 남의 신청을 철회하면 안 된다.
    @Test
    @DisplayName("결재 대기는 본인만 철회할 수 있다")
    void onlyOwnerCanWithdrawPendingRequest() {
        // given: 직원(10)의 결재 대기 신청
        AwardDtos.Award applied = service.apply(10L, new AwardDtos.ApplyRequest(1L, null));

        // when & then: 인사관리자(11)가 철회하면 403
        assertThatThrownBy(() -> service.withdraw(applied.id(), 11L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // when: 본인이 철회
        AwardDtos.Award a = service.withdraw(applied.id(), 10L);

        // then: 철회, 인사관리자에게 알림
        assertThat(a.status()).isEqualTo(AwardStatus.WITHDRAWN);
        verify(messenger).withdrawn(any(), eq(List.of(hr)));
    }

    // --- 지급 ---

    // 사용자 결정 4: 신청 없이 여러 명에게 한 번에 준다. 처음부터 승인 상태이고 각자의 지금 기간에 더한다.
    @Test
    @DisplayName("지급은 고른 사람마다 승인된 기록을 만들고 지금 기간 잔여에 더한다")
    void grantCreatesApprovedRecordPerRecipientAndAddsBalance() {
        // given: 직원(10)과 다른 직원(12)
        Employee kimStaff = employee(12L, "김사원", Role.EMPLOYEE);
        LeaveBalance kimStaffBalance = new LeaveBalance(12L, currentPeriod);
        when(employeeRepository.findAllById(List.of(10L, 12L))).thenReturn(List.of(targetEmployee, kimStaff));
        when(balanceService.getOrCreate(eq(12L), anyInt())).thenReturn(kimStaffBalance);

        // when: 인사관리자가 둘에게 "프로젝트 완성" 지급(같은 사람을 두 번 보내도 한 번)
        List<AwardDtos.Award> granted = service.grant(11L,
                new AwardDtos.GrantRequest(1L, List.of(10L, 12L, 10L), "OO 프로젝트"));

        // then: 두 건, 지급·승인 상태, 각자 2일씩 더함, 받는 사람마다 사용 기한을 담은 지급 안내
        assertThat(granted).hasSize(2).allSatisfy(a -> {
            assertThat(a.kind()).isEqualTo(AwardKind.GRANT);
            assertThat(a.status()).isEqualTo(AwardStatus.APPROVED);
            assertThat(a.reason()).isEqualTo("OO 프로젝트");
        });
        assertThat(balances.get(currentPeriod).getAwarded()).isEqualByComparingTo("2");
        assertThat(kimStaffBalance.getAwarded()).isEqualByComparingTo("2");
        verify(messenger, times(2)).granted(any(), eq(hr), eq(useDeadline));
    }

    // 연차 상한(기본 25일)은 해마다 새로 받는 연차에만 걸린다. 포상은 그 위에 따로 더하므로 합계가 25일을 넘어도 깎지 않는다
    // (policy-overview 2장 "포상은 상한과 별개", 장기근속 포상은 SeniorityAndServiceAwardTest 가 본다).
    @Test
    @DisplayName("연차 19일인 사람에게 포상 7일을 주면 상한 25일을 넘어 26일이 된다")
    void awardIsAddedBeyondMaxAnnualDays() {
        // given: 연차 상한 25일(기본 정책), 이번 기간 받은 연차 19일, 7일짜리 포상 항목
        assertThat(policy.getMaxAnnualDays()).isEqualByComparingTo("25");
        balances.get(currentPeriod).setGranted(new BigDecimal("19"));
        AwardItem bigItem = new AwardItem("우수 사원", "연간 우수 사원 선정", new BigDecimal("7"), 1);
        ReflectionTestUtils.setField(bigItem, "id", 2L);
        when(itemRepository.findById(2L)).thenReturn(Optional.of(bigItem));
        when(employeeRepository.findAllById(List.of(10L))).thenReturn(List.of(targetEmployee));

        // when: 인사관리자가 포상 7일 지급
        service.grant(11L, new AwardDtos.GrantRequest(2L, List.of(10L), null));

        // then: 받은 연차 19일은 그대로, 포상 7일이 따로 붙어 잔여 26일(25일로 깎지 않음)
        LeaveBalance b = balances.get(currentPeriod);
        assertThat(b.getGranted()).isEqualByComparingTo("19");
        assertThat(b.getAwarded()).isEqualByComparingTo("7");
        assertThat(b.remaining()).isEqualByComparingTo("26");
    }

    // 2026-11-11 사용자 질문: 상한 바로 아래(23일)인 사람이 신청·승인으로 포상을 받아도 상한이 걸리지 않는지.
    // 위 테스트는 인사관리자 지급 경로, 여기는 직원 신청 → 인사관리자 승인 경로다.
    @Test
    @DisplayName("연차 23일인 사람이 포상 7일을 신청해 승인받으면 상한 25일로 깎지 않고 30일이 된다")
    void approvedAwardRequestIsAddedBeyondMaxAnnualDays() {
        // given: 연차 상한 25일(기본 정책), 이번 기간 받은 연차 23일, 7일짜리 포상 항목으로 낸 신청
        assertThat(policy.getMaxAnnualDays()).isEqualByComparingTo("25");
        balances.get(currentPeriod).setGranted(new BigDecimal("23"));
        AwardItem bigItem = new AwardItem("우수 사원", "연간 우수 사원 선정", new BigDecimal("7"), 1);
        ReflectionTestUtils.setField(bigItem, "id", 2L);
        when(itemRepository.findById(2L)).thenReturn(Optional.of(bigItem));
        AwardDtos.Award applied = service.apply(10L, new AwardDtos.ApplyRequest(2L, null));

        // when: 인사관리자가 승인
        service.approve(applied.id(), 11L);

        // then: 받은 연차 23일은 그대로, 포상 7일이 따로 붙어 잔여 30일(25일로 깎지 않음)
        LeaveBalance b = balances.get(currentPeriod);
        assertThat(b.getGranted()).isEqualByComparingTo("23");
        assertThat(b.getAwarded()).isEqualByComparingTo("7");
        assertThat(b.remaining()).isEqualByComparingTo("30");
    }

    // 한 사람이라도 대상이 아니면 아무에게도 주지 않는다(일부만 지급되면 누가 받았는지 헷갈린다).
    @Test
    @DisplayName("관리 전용 계정이나 퇴사자가 끼면 아무에게도 지급하지 않는다")
    void grantsNothingWhenAdminAccountOrResignedIncluded() {
        // given: 관리 전용 계정(1)과 퇴사자(13)
        Employee admin = Employee.builder().email("admin").name("시스템 관리자").systemAccount(true)
                .role(Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(admin, "id", 1L);
        Employee resigned = employee(13L, "퇴사자", Role.EMPLOYEE);
        resigned.resign(LocalDate.of(2026, 9, 30));
        when(employeeRepository.findAllById(List.of(10L, 1L))).thenReturn(List.of(targetEmployee, admin));
        when(employeeRepository.findAllById(List.of(10L, 13L))).thenReturn(List.of(targetEmployee, resigned));

        // when & then: 둘 다 400, 직원(10)에게도 더하지 않음
        assertThatThrownBy(() -> service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L, 1L), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThatThrownBy(() -> service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L, 13L), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("퇴사자"));
        assertThat(balances.get(currentPeriod).getAwarded()).isZero();
        verify(awardRepository, never()).save(any());
    }

    // 사용자 결정 3: 인사관리자가 본인에게 지급해도 되고, 이벤트 로그에 본인 지급임이 보여야 한다.
    @Test
    @DisplayName("인사관리자가 본인에게 지급하면 본인 지급으로 남긴다")
    void hrGrantingSelfIsRecordedAsSelfGrant() {
        // given: 받는 사람에 인사관리자 본인
        when(employeeRepository.findAllById(List.of(11L))).thenReturn(List.of(hr));
        when(balanceService.getOrCreate(eq(11L), anyInt())).thenReturn(new LeaveBalance(11L, currentPeriod));

        // when: 본인에게 지급
        service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(11L), null));

        // then: 이벤트 로그 "self_grant"
        verify(auditService).record(eq("self_grant"), eq("awards"), anyString(), anyString(), eq(true));
    }

    // --- 회수 ---

    // 사용자 결정 5: 더한 일수를 빼고, 이미 써서 모자라면 잔여가 마이너스가 되는 것을 그대로 허용한다.
    @Test
    @DisplayName("회수하면 더한 일수를 빼고 이미 써서 모자라면 잔여가 마이너스가 된다")
    void revokeSubtractsDaysAndCanGoNegative() {
        // given: 지급 2일 뒤 17일을 모두 쓴 상태(잔여 0)
        when(employeeRepository.findAllById(List.of(10L))).thenReturn(List.of(targetEmployee));
        AwardDtos.Award granted = service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L), null)).get(0);
        balances.get(currentPeriod).addUsed(new BigDecimal("17"));

        // when: "중복 지급"으로 회수
        AwardDtos.Award a = service.revoke(granted.id(), 11L, "중복 지급");

        // then: 회수, 포상 0, 잔여 −2, 회수 안내에 잔여 −2
        assertThat(a.status()).isEqualTo(AwardStatus.REVOKED);
        assertThat(a.revokeReason()).isEqualTo("중복 지급");
        assertThat(balances.get(currentPeriod).getAwarded()).isZero();
        assertThat(balances.get(currentPeriod).remaining()).isEqualByComparingTo("-2");
        verify(messenger).revoked(any(), eq(hr), eq("중복 지급"), argThat(r -> r.compareTo(new BigDecimal("-2")) == 0));
    }

    // 사용자 결정 1: 기간이 끝난 포상은 남은 연차와 함께 이미 소멸했다. 지난 기간에서 빼면 다음 기간 갚을 몫이 되어 버린다.
    @Test
    @DisplayName("기간이 끝난 포상은 회수할 수 없다")
    void cannotRevokeAwardFromEndedPeriod() {
        // given: 지난 기간(2025년 기간)에 더한 승인 포상
        LeaveAward pastAward = LeaveAward.grant(targetEmployee, projectItem, null, hr, TestClock.CLOCK.instant(), 2025);
        ReflectionTestUtils.setField(pastAward, "id", 900L);
        saved.put(900L, pastAward);

        // when & then: 409 와 안내, 상태는 승인 그대로
        assertThatThrownBy(() -> service.revoke(900L, 11L, "회수"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo(AwardService.NOT_REVOCABLE);
                });
        assertThat(pastAward.getStatus()).isEqualTo(AwardStatus.APPROVED);
    }

    // 인사관리자 목록은 승인 건마다 회수할 수 있는지와 지금 잔여를 함께 줘서, 화면이 마이너스가 되는지 미리 경고한다.
    @Test
    @DisplayName("목록은 승인 건에 회수 가능 여부와 지금 잔여를 함께 준다")
    void listIncludesRevocabilityAndCurrentBalance() {
        // given: 지금 기간 지급 한 건, 지난 기간 지급 한 건
        when(employeeRepository.findAllById(List.of(10L))).thenReturn(List.of(targetEmployee));
        AwardDtos.Award currentAward = service.grant(11L, new AwardDtos.GrantRequest(1L, List.of(10L), null)).get(0);
        LeaveAward pastAward = LeaveAward.grant(targetEmployee, projectItem, null, hr, TestClock.CLOCK.instant(), 2025);
        when(awardRepository.findByStatusInOrderByCreatedAtDescIdDesc(any()))
                .thenReturn(List.of(saved.get(currentAward.id()), pastAward));

        // when: 승인 건 목록
        List<AwardDtos.Award> list = service.list(List.of(AwardStatus.APPROVED));

        // then: 지금 기간은 회수 가능·잔여 17, 지난 기간은 회수 불가
        assertThat(list.get(0).revocable()).isTrue();
        assertThat(list.get(0).remaining()).isEqualByComparingTo("17");
        assertThat(list.get(1).revocable()).isFalse();
    }

    // 2026-11-03 ZAP Z2: "GET /api/awards?status=" 의 빈 값은 Spring 이 null 로 바꿔 집합에 넣는다. EnumSet.copyOf 가
    // null 에서 NPE 를 내 500 이었다. null 은 버리고 고른 상태만 찾는다.
    @Test
    @DisplayName("목록 상태에 빈 값이 섞여 오면 빼고 나머지 상태만 찾는다")
    void listIgnoresBlankStatusValues() {
        // given: 빈 기록 목록
        when(awardRepository.findByStatusInOrderByCreatedAtDescIdDesc(any())).thenReturn(List.of());

        // when: 대기 상태와 빈 값(null)으로 목록
        List<AwardDtos.Award> list = service.list(java.util.Arrays.asList(AwardStatus.PENDING, null));

        // then: 오류 없이 대기 상태만 찾는다
        assertThat(list).isEmpty();
        verify(awardRepository).findByStatusInOrderByCreatedAtDescIdDesc(java.util.EnumSet.of(AwardStatus.PENDING));
    }

    // 빈 값만 오면 "아무 상태도 고르지 않음"과 같다. 결과가 비어 버리면 화면이 기록이 없다고 잘못 보인다.
    @Test
    @DisplayName("목록 상태가 빈 값뿐이면 전부를 찾는다")
    void listReturnsAllWhenStatusesAllBlank() {
        // given: 빈 기록 목록
        when(awardRepository.findByStatusInOrderByCreatedAtDescIdDesc(any())).thenReturn(List.of());

        // when: 빈 값(null) 하나만 든 집합으로 목록
        service.list(java.util.Collections.singleton(null));

        // then: 모든 상태로 찾는다
        verify(awardRepository).findByStatusInOrderByCreatedAtDescIdDesc(java.util.EnumSet.allOf(AwardStatus.class));
    }

    // --- 항목 ---

    // 일수는 0.5일 단위만 받는다(범위 0.5~30 은 요청 검증이 본다).
    @Test
    @DisplayName("항목 일수는 0점5일 단위만 받는다")
    void itemDaysMustBeHalfDayUnits() {
        // when & then: 1.3일은 400, 1.5일은 저장
        assertThatThrownBy(() -> service.createItem(
                new AwardDtos.ItemRequest("이름", null, new BigDecimal("1.3"), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        when(itemRepository.save(any(AwardItem.class))).thenAnswer(inv -> inv.getArgument(0));
        AwardDtos.Item item = service.createItem(new AwardDtos.ItemRequest(" 우수 사원 ", " ", new BigDecimal("1.5"), null));
        assertThat(item.name()).isEqualTo("우수 사원");
        assertThat(item.description()).isNull();
        assertThat(item.days()).isEqualByComparingTo("1.5");
    }

    // 지정한 권한·이름의 직원(2020-03-02 입사)
    private static Employee employee(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name)
                .hireDate(LocalDate.of(2020, 3, 2)).role(role).status(EmployeeStatus.ACTIVE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
