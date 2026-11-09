package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 결재·취소·강제 등록·결재 메일·금지 기간 처리 테스트가 함께 쓰는 준비: 조직도와 직원, 가짜 저장소, 테스트 휴가를 만드는 도우미.
 * 조직(공통 준비 {@link LeaveDecisionFixture}): 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 * 날짜: TUE = 2027-05-04(화, 앞날 근무일), PAST_TUE = 2026-09-01(지난 화요일, 강제 등록용), PAST_SAT = 2026-09-05(토).
 * <p>테스트 클래스가 아니다(실행되는 테스트 없음). 원래 LeaveRequestServiceApprovalTest 한 파일에 있던 것을 기능별로 나누며 뺐다.
 */
@ExtendWith(MockitoExtension.class)
abstract class LeaveDecisionFixture {

    static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    static final LocalDate PAST_TUE = LocalDate.of(2026, 9, 1);
    static final LocalDate PAST_SAT = LocalDate.of(2026, 9, 5);

    @Mock LeaveRequestRepository requestRepository;
    @Mock LeaveTypeService leaveTypeService;
    @Mock EmployeeService employeeService;
    @Mock LeaveBalanceService balanceService;
    @Mock HolidayRepository holidayRepository;
    @Mock PolicyService policyService;
    @Mock LeaveAccrualCalculator accrualCalculator;
    @Mock CalendarEventRepository calendarEventRepository;
    @Mock NotificationService notificationService;
    @Mock DepartmentRepository departmentRepository;
    @Mock BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock LeavePolicy policy;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock AuditService auditService;

    LeaveRequestService service;

    final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    final Map<Long, Employee> employees = new HashMap<>();
    final Map<Long, LeaveRequest> requests = new HashMap<>();
    final LeaveBalance balance = new LeaveBalance(0L, 2027);

    Department headOffice;
    Department productTeam;
    Department platformPart;
    Department generalAffairsTeam;

    Employee systemAdmin;
    Employee hrAdmin;
    Employee devLead;
    Employee partLead;
    Employee deputyPartLead;
    Employee devMember;
    Employee partMember;
    Employee salesLead;
    Employee generalAffairsMember;

    // 공통 준비: 위 조직도와 직원, 부서장·하위 부서 조회, 활성 관리자(admin·인사관리자), 잔액(당겨쓰기 넉넉히 허용), 저장 때 id 부여
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher,
                        new AccountMailProperties("noreply@company.com", "http://localhost:5173"), null, null),
                auditService, TestClock.CLOCK);

        headOffice = department(1L, "본사", null);
        productTeam = department(2L, "제품개발팀", headOffice);
        platformPart = department(3L, "플랫폼파트", productTeam);
        Department supportTeam = department(5L, "경영지원팀", headOffice);
        Department salesTeam = department(9L, "영업팀", headOffice);
        generalAffairsTeam = department(10L, "총무팀", headOffice);

        systemAdmin = employee(1L, headOffice, Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(systemAdmin, "systemAccount", true);
        hrAdmin = employee(11L, supportTeam, Role.EMPLOYEE, Role.TEAM_LEAD, Role.HR_ADMIN);
        devLead = employee(2L, productTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        partLead = employee(7L, platformPart, Role.EMPLOYEE, Role.TEAM_LEAD);
        deputyPartLead = employee(20L, platformPart, Role.EMPLOYEE); // 직위만 부파트장, 부서장은 아님(팀장 줄 없음)
        devMember = employee(6L, productTeam, Role.EMPLOYEE);
        partMember = employee(13L, platformPart, Role.EMPLOYEE);
        salesLead = employee(8L, salesTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        generalAffairsMember = employee(14L, generalAffairsTeam, Role.EMPLOYEE);

        productTeam.assignLead(devLead);
        platformPart.assignLead(partLead);
        supportTeam.assignLead(hrAdmin);
        salesTeam.assignLead(salesLead);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(productTeam));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(platformPart));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(supportTeam));
        lenient().when(departmentRepository.findByLeadId(8L)).thenReturn(List.of(salesTeam));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));
        lenient().when(departmentRepository.findSubtreeIds(9L)).thenReturn(List.of(9L));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(1L, 11L));
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다(상한 검사는 LeaveRequestServiceNegativeLimitTest)
        lenient().when(policy.getNegativeLimitDays()).thenReturn(new BigDecimal("1000"));
        lenient().when(policy.isNextPeriodReservationEnabled()).thenReturn(true);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenReturn(balance);
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt()))
                .thenAnswer(inv -> balance.remaining());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(leaveTypeService.getEntity(1L)).thenReturn(annual);
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            long id = 1000L + requests.size();
            ReflectionTestUtils.setField(r, "id", id);
            requests.put(id, r);
            return r;
        });
    }

    // 테스트용 부서(id 고정)
    Department department(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 이 부서를 부모 없는 최상위 부서로 만든다: 자가 승인은 최상위 부서 팀장만(L8)이라 본사 아래 제품개발팀을 올린다
    void makeTopDepartment(Department department) {
        ReflectionTestUtils.setField(department, "parent", null);
    }

    // 테스트용 직원: 이메일 e{id}@company.com, 이름 직원{id}, 주어진 역할 중 가장 높은 하나(한 사람 한 역할)
    Employee employee(Long id, Department department, Role... roles) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(Role.highest(roles))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    // 05-04(TUE) 종일 연차 1일 결재 대기(2027 기간에서 차감)
    LeaveRequest pendingRequest(Employee employee) {
        LeaveRequest request = new LeaveRequest(employee, annual, TUE, TUE,
                BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    /** TUE 하루짜리 결재 대기(반차 종류면 0.5일) */
    LeaveRequest oneDayRequest(Employee employee, LeaveType type) {
        BigDecimal days = type.getDeductDays();
        LeaveRequest request = new LeaveRequest(employee, type, TUE, TUE, days, days, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    // 지정한 날 하루짜리 연차를 인사관리자가 승인해 둔 상태
    LeaveRequest approvedLeave(Employee employee, LocalDate start) {
        LeaveRequest request = pendingRequest(employee);
        ReflectionTestUtils.setField(request, "startDate", start);
        ReflectionTestUtils.setField(request, "endDate", start);
        request.approve(hrAdmin, TestClock.CLOCK.instant());
        return request;
    }

    // 50일 뒤 승인 휴가를 취소 요청 중으로
    LeaveRequest pendingCancelRequest(Employee employee) {
        LeaveRequest request = approvedLeave(employee, LocalDate.now(TestClock.CLOCK).plusDays(50));
        request.requestCancel("변경");
        return request;
    }

    // 05-04 연차 1일 신청서
    static LeaveRequestDtos.Create createForm() {
        return new LeaveRequestDtos.Create(1L, TUE, TUE, "사유");
    }

    // 인사관리자 강제 등록서(지정한 날 하루, 연차)
    static LeaveRequestDtos.Register registerForm(Employee employee, LocalDate date) {
        return new LeaveRequestDtos.Register(employee.getId(), 1L, date, date, "병원", null, null);
    }

    // 결재 권한 없음(LEAVE_NO_APPROVAL_PERMISSION)으로 거부되는지 확인
    static void assertNoApprovalPermission(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NO_APPROVAL_PERMISSION));
    }
}
