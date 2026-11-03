package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 최상위 부서 팀장이 공석일 때 인사관리자가 켜는 자동 승인(2026-10-28 사용자 결정: 최상위 부서에는 팀장 없이 인사관리자만 둔다).
 * <ul>
 *   <li>위로 끝까지 결재 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장 없는 부서 사원 휴가)은 최상위 부서 설정을 따른다.
 *       기본은 꺼짐이라 지금처럼 인사관리자 결재 대기(보안 점검 2026-10-28 L8 이후 동작)이고, 켜면 자동 승인된다</li>
 *   <li>자동 승인의 결재자는 없다(신청의 결재자 칸이 비고 자동 승인 표시만 남음). 알림·메일·이벤트 로그에는
 *       "자동 승인(회사, 팀장 공석)"으로 쓰고, 결재 대기였다면 결재했을 인사관리자에게 자동 승인 안내가 간다</li>
 *   <li>최상위 부서에 팀장이 있으면 바뀌지 않는다: 그 팀장이 결재자이고 스위치도 그 팀장 설정이다</li>
 *   <li>스위치를 켤 때 이미 들어온 결재 대기·취소 요청도 같은 기준으로 처리한다</li>
 * </ul>
 * 근거: docs/policy/policy-overview.md 6장 "결재"·"자동 승인", docs/developer/topics/leave-requests.md 11-3·11-11장,
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
 * <p>조직: 회사(최상위, 팀장 공석) ⊃ 연구소(연구소장) ⊃ 플랫폼실(실장), 회사 ⊃ 경영지원팀(팀장 없음).
 * 직원: 플랫폼실원(플랫폼실), 경영지원팀원(경영지원팀), 인사관리자(경영지원팀). 날짜: TUE = 2027-05-04(앞날 근무일).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("최상위 부서 팀장 공석일 때의 자동 승인")
class LeaveRequestServiceVacantTopAutoApprovalTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);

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
    @Mock private LeavePolicy policy;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;

    private LeaveRequestService service;

    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final Map<Long, Employee> employees = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private final LeaveBalance balance = new LeaveBalance(0L, 2027);

    private Department 회사;
    private Department 연구소;
    private Department 플랫폼실;
    private Department 경영지원팀;

    private Employee 대표;
    private Employee 연구소장;
    private Employee 실장;
    private Employee 플랫폼실원;
    private Employee 경영지원팀원;
    private Employee 인사관리자;

    // 공통 준비: 위 조직도(회사 팀장 공석)와 직원, 부서장·하위 부서·최상위 부서 조회, 활성 관리자(인사관리자),
    // 잔액(당겨쓰기 넉넉히), 저장 때 id 부여
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher,
                        new AccountMailProperties("noreply@company.com", "http://localhost:5173")),
                auditService, TestClock.CLOCK);

        회사 = department(1L, "회사", null);
        연구소 = department(2L, "연구소", 회사);
        플랫폼실 = department(3L, "플랫폼실", 연구소);
        경영지원팀 = department(6L, "경영지원팀", 회사);

        // 대표는 회사 소속 사원으로 두고, 최상위 팀장이 있는 경우를 볼 때만 회사 팀장으로 지정한다(기본은 회사 팀장 공석)
        대표 = employee(101L, 회사, Role.EMPLOYEE);
        연구소장 = employee(102L, 연구소, Role.TEAM_LEAD);
        실장 = employee(103L, 플랫폼실, Role.TEAM_LEAD);
        플랫폼실원 = employee(105L, 플랫폼실, Role.EMPLOYEE);
        경영지원팀원 = employee(108L, 경영지원팀, Role.EMPLOYEE);
        인사관리자 = employee(110L, 경영지원팀, Role.HR_ADMIN);

        연구소.assignLead(연구소장);
        플랫폼실.assignLead(실장);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(102L)).thenReturn(List.of(연구소));
        lenient().when(departmentRepository.findByLeadId(103L)).thenReturn(List.of(플랫폼실));
        lenient().when(departmentRepository.findSubtreeIds(1L)).thenReturn(List.of(1L, 2L, 3L, 6L));
        lenient().when(departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(회사));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(110L));
        lenient().when(employeeService.employeeIdsInDepartments(any())).thenAnswer(inv -> {
            Collection<Long> deptIds = inv.getArgument(0);
            return employees.values().stream().filter(e -> e.belongsToAny(deptIds)).map(Employee::getId)
                    .collect(java.util.stream.Collectors.toSet());
        });
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다
        lenient().when(policy.getNegativeLimitDays()).thenReturn(new BigDecimal("1000"));
        lenient().when(policy.isNextPeriodReservationEnabled()).thenReturn(true);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenReturn(balance);
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt()))
                .thenAnswer(inv -> balance.remaining());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(leaveTypeService.getEntity(1L)).thenReturn(연차);
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            long id = 1000L + requests.size();
            ReflectionTestUtils.setField(r, "id", id);
            requests.put(id, r);
            return r;
        });
    }

    // 기본값(꺼짐)은 L8 이후 동작 그대로여야 한다: 위로 끝까지 팀장이 없는 신청은 인사관리자 결재 대기.
    @Test
    @DisplayName("꺼져 있으면 하위 팀장 본인 신청과 팀장 없는 부서 사원 신청은 인사관리자 결재 대기다")
    void whenOffSubLeadAndLeaderlessMemberRequestsWaitForHr() {
        // when: 연구소장(하위 팀장)과 경영지원팀원(팀장 없는 부서)이 신청
        LeaveRequestDtos.Response 팀장_신청 = service.create(연구소장.getId(), createForm());
        LeaveRequestDtos.Response 사원_신청 = service.create(경영지원팀원.getId(), createForm());

        // then: 둘 다 결재 대기(자동 아님), 인사관리자에게 결재 요청 알림 두 번
        assertThat(팀장_신청.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(사원_신청.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(팀장_신청.autoApproved()).isFalse();
        verify(notificationService, org.mockito.Mockito.times(2)).notify(eq(인사관리자.getId()), eq("LEAVE_REQUESTED"),
                anyString(), anyString(), anyString());
        verify(auditService, never()).record(eq("auto_approve"), anyString(), anyString(), anyString(),
                org.mockito.Mockito.anyBoolean());
    }

    // 사용자 결정의 핵심: 인사관리자가 회사 신청 자동 승인을 켜면 하위 팀장 본인 휴가가 결재자 없이 자동 승인된다.
    // 결재자가 없어도 승인 처리·알림·이벤트 로그가 깨지지 않아야 한다(AutoApproval 의 결재자 null).
    @Test
    @DisplayName("켜져 있으면 하위 팀장 본인 신청이 결재자 없이 자동 승인된다")
    void whenOnSubLeadOwnRequestIsAutoApproved() {
        // given: 회사(팀장 공석) 신청 자동 승인 켬
        회사.changeAutoApproval(true, false);

        // when: 연구소장이 본인 신청
        LeaveRequestDtos.Response res = service.create(연구소장.getId(), createForm());

        // then: 승인·자동 표시, 결재자 칸은 비어 있음, 연차 1일 차감
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(res.autoApproved()).isTrue();
        assertThat(res.approverName()).isNull();
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        // then: 신청자에게 승인 알림, 결재했을 인사관리자에게 자동 승인 안내, 이벤트 로그 "자동 승인(회사, 팀장 공석)"
        verify(notificationService).notify(eq(연구소장.getId()), eq("LEAVE_APPROVED"), anyString(),
                contains("자동 승인(회사, 팀장 공석)"), anyString());
        verify(notificationService).notify(eq(인사관리자.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(),
                anyString());
        verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                contains("자동 승인(회사, 팀장 공석)"), eq(true));
    }

    // 두 번째 대상: 위로 끝까지 팀장이 없는 부서(경영지원팀)의 사원도 같은 회사 설정을 따른다.
    @Test
    @DisplayName("켜져 있으면 팀장 없는 부서 사원 신청도 자동 승인된다")
    void whenOnLeaderlessDepartmentMemberRequestIsAutoApproved() {
        // given: 회사 신청 자동 승인 켬
        회사.changeAutoApproval(true, false);

        // when: 경영지원팀원이 신청
        LeaveRequestDtos.Response res = service.create(경영지원팀원.getId(), createForm());

        // then: 자동 승인, 결재 요청 알림은 가지 않음
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(res.autoApproved()).isTrue();
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
    }

    // 중간에 결재 팀장이 있으면 그 팀장 부서 설정을 따른다: 회사 스위치가 켜져 있어도 실장 결재 대기여야 한다.
    @Test
    @DisplayName("위에 결재 팀장이 있는 신청은 회사 스위치를 따르지 않는다")
    void requestWithApproverLeadAboveIgnoresCompanySwitch() {
        // given: 회사 신청 자동 승인 켬, 플랫폼실은 꺼짐
        회사.changeAutoApproval(true, false);

        // when: 플랫폼실원 신청
        LeaveRequestDtos.Response res = service.create(플랫폼실원.getId(), createForm());

        // then: 실장 결재 대기
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        verify(notificationService).notify(eq(실장.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
    }

    // 최상위 부서에 팀장이 있으면 바뀌지 않는다: 하위 팀장 본인 휴가는 그 팀장(대표)이 결재자이고 대표 설정을 따른다.
    @Test
    @DisplayName("최상위 팀장이 있으면 하위 팀장 신청은 그 팀장 설정과 결재자를 따른다")
    void subLeadRequestFollowsTopLeadSettingAndApprover() {
        // given: 회사 팀장 대표, 회사 신청 자동 승인 켬(대표 설정)
        회사.assignLead(대표);
        lenient().when(departmentRepository.findByLeadId(101L)).thenReturn(List.of(회사));
        회사.changeAutoApproval(true, false);

        // when: 연구소장이 본인 신청
        LeaveRequestDtos.Response res = service.create(연구소장.getId(), createForm());

        // then: 자동 승인, 결재자는 대표, 이벤트 로그에 "팀장 공석"이 없다
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(res.approverName()).isEqualTo(대표.getName());
        verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                contains("담당자 | " + 대표.getName()), eq(true));
        // then: 팀장이 있으면 공석 줄 대상도 아니다
        assertThat(service.vacantTopDepartments()).isEmpty();
    }

    // 휴직한 최상위 팀장은 결재자가 아니다(L8 과 같은 판단): 공석처럼 회사 설정을 따르고 결재자는 없다.
    @Test
    @DisplayName("최상위 팀장이 휴직이면 공석처럼 회사 설정을 따른다")
    void topLeadOnLeaveIsTreatedAsVacantAndFollowsCompanySetting() {
        // given: 회사 팀장 대표가 휴직, 회사 신청 자동 승인 켬
        회사.assignLead(대표);
        ReflectionTestUtils.setField(대표, "status", EmployeeStatus.ON_LEAVE);
        회사.changeAutoApproval(true, false);

        // when: 연구소장이 본인 신청
        LeaveRequestDtos.Response res = service.create(연구소장.getId(), createForm());

        // then: 자동 승인, 결재자 없음, 회사는 팀장 공석 부서로 나온다
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(res.approverName()).isNull();
        assertThat(service.vacantTopDepartments()).containsExactly(회사);
    }

    // 취소 스위치도 같은 대상에 적용된다: 시작 전 본인 취소가 취소 요청 없이 바로 확정되고 연차가 돌아온다.
    @Test
    @DisplayName("취소 자동 승인이 켜져 있으면 하위 팀장의 본인 취소가 바로 확정된다")
    void subLeadOwnCancelIsConfirmedWhenCancelAutoApprovalIsOn() {
        // given: 회사 취소 자동 승인 켬, 연구소장의 30일 뒤 승인 휴가(1일 차감됨)
        회사.changeAutoApproval(false, true);
        LeaveRequest 승인 = approvedLeave(연구소장, LocalDate.now(TestClock.CLOCK).plusDays(30));
        balance.addUsed(BigDecimal.ONE);

        // when: 연구소장이 본인 취소
        service.cancel(승인.getId(), 연구소장.getId(), "일정 변경");

        // then: 바로 취소, 자동 표시, 연차 환원, 인사관리자에게 취소 요청은 가지 않음
        assertThat(승인.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(승인.isAutoApproved()).isTrue();
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(auditService).record(eq("auto_approve_cancel"), eq("leave-requests"), anyString(),
                contains("취소 자동 승인(회사, 팀장 공석)"), eq(true));
    }

    // 켜는 순간 처리 대상(화면 미리 보기)과 실제 처리가 같은 기준이어야 한다: 회사 스위치를 따르는 신청만 고르고
    // 실장이 결재할 플랫폼실원 신청은 빼야 한다.
    @Test
    @DisplayName("회사 신청 스위치를 켤 때 위로 팀장이 없는 결재 대기만 처리한다")
    void turningOnRequestSwitchProcessesOnlyPendingWithoutLeadAbove() {
        // given: 연구소장·경영지원팀원·플랫폼실원의 결재 대기, 회사 신청 스위치(꺼짐 상태에서 미리 보기)
        LeaveRequest 팀장_대기 = pendingRequest(연구소장);
        LeaveRequest 사원_대기 = pendingRequest(경영지원팀원);
        LeaveRequest 실원_대기 = pendingRequest(플랫폼실원);
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(팀장_대기, 사원_대기, 실원_대기));
        AutoApprovalScope 회사_신청 = new AutoApprovalScope(회사.getId(), AutoApprovalKind.REQUESTS);

        // when: 켜기 전 미리 보기
        List<LeaveRequest> 미리보기 = service.waitingFor(회사_신청);

        // then: 연구소장·경영지원팀원 두 건만
        assertThat(미리보기).containsExactlyInAnyOrder(팀장_대기, 사원_대기);

        // when: 회사 신청 스위치를 켠 뒤 세 건을 처리
        회사.changeAutoApproval(true, false);
        PendingOutcome 팀장_결과 = service.autoApprovePending(팀장_대기.getId(), 회사_신청).outcome();
        PendingOutcome 사원_결과 = service.autoApprovePending(사원_대기.getId(), 회사_신청).outcome();
        PendingOutcome 실원_결과 = service.autoApprovePending(실원_대기.getId(), 회사_신청).outcome();

        // then: 두 건 승인(결재자 없음, 자동 표시), 플랫폼실원 건은 건너뛰어 결재 대기 그대로
        assertThat(팀장_결과).isEqualTo(PendingOutcome.APPROVED);
        assertThat(사원_결과).isEqualTo(PendingOutcome.APPROVED);
        assertThat(실원_결과).isEqualTo(PendingOutcome.SKIPPED);
        assertThat(팀장_대기.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(팀장_대기.getApprover()).isNull();
        assertThat(팀장_대기.isAutoApproved()).isTrue();
        assertThat(실원_대기.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 취소 스위치를 켤 때도 같다: 위로 팀장이 없는 사람의 시작 전 취소 요청만 확정한다.
    @Test
    @DisplayName("회사 취소 스위치를 켤 때 하위 팀장의 취소 요청을 확정한다")
    void turningOnCancelSwitchConfirmsSubLeadCancelRequests() {
        // given: 연구소장의 50일 뒤 휴가 취소 요청 중, 회사 취소 스위치 켬
        LeaveRequest 취소 = cancelRequest(연구소장);
        회사.changeAutoApproval(false, true);

        // when: 켤 때 처리
        PendingOutcome 결과 = service.autoApprovePending(취소.getId(),
                new AutoApprovalScope(회사.getId(), AutoApprovalKind.CANCELLATIONS)).outcome();

        // then: 취소 확정
        assertThat(결과).isEqualTo(PendingOutcome.APPROVED);
        assertThat(취소.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
    }

    // 자가 승인(인사관리자 본인 신청)은 회사 설정과 상관없이 지금처럼 늘 자동이다(2026-10-21, 바꾸지 않음).
    @Test
    @DisplayName("인사관리자 본인 신청은 회사 설정이 꺼져 있어도 본인 결재로 자동 승인된다")
    void hrOwnRequestIsSelfApprovedEvenWhenCompanySettingIsOff() {
        // when: 회사 스위치가 꺼진 채 인사관리자가 본인 신청
        LeaveRequestDtos.Response res = service.create(인사관리자.getId(), createForm());

        // then: 자동 승인, 결재자는 본인
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(res.approverName()).isEqualTo(인사관리자.getName());
    }

    // --- helpers ---

    private Department department(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 테스트용 직원: 이메일 e{id}@company.com, 이름 직원{id}
    private Employee employee(Long id, Department department, Role role) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role)
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    /** TUE 하루짜리 연차 결재 대기 */
    private LeaveRequest pendingRequest(Employee employee) {
        LeaveRequest request = new LeaveRequest(employee, 연차, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    // 지정한 날 하루짜리 연차를 인사관리자가 승인해 둔 상태
    private LeaveRequest approvedLeave(Employee employee, LocalDate start) {
        LeaveRequest request = pendingRequest(employee);
        ReflectionTestUtils.setField(request, "startDate", start);
        ReflectionTestUtils.setField(request, "endDate", start);
        request.approve(인사관리자, TestClock.CLOCK.instant());
        return request;
    }

    // 50일 뒤 승인 휴가를 취소 요청 중으로
    private LeaveRequest cancelRequest(Employee employee) {
        LeaveRequest request = approvedLeave(employee, LocalDate.now(TestClock.CLOCK).plusDays(50));
        request.requestCancel("변경");
        return request;
    }

    // 05-04 연차 1일 신청서
    private static LeaveRequestDtos.Create createForm() {
        return new LeaveRequestDtos.Create(1L, TUE, TUE, "사유");
    }
}
