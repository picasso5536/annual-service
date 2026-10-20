package com.company.leave.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.AutoApprovalSource;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 메뉴: 자동 승인 설정(사람마다 다룰 수 있는 것만)과 켤 때 이미 들어온 결재 처리, 팀원 현황.
 * 조직: 제품개발팀(개발팀장, 최상위) ⊃ 플랫폼파트(파트장). 경영지원팀(인사관리자).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 메뉴")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TeamServiceTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;

    private TeamService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Long, Employee> employees = new HashMap<>();

    private Department 제품개발팀;
    private Department 플랫폼파트;
    private Department 경영지원팀;
    private Employee 개발팀장;
    private Employee 파트장;
    private Employee 파트원;
    private Employee 인사관리자;

    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction());
        제품개발팀 = 부서(2L, "제품개발팀", null);
        플랫폼파트 = 부서(3L, "플랫폼파트", 제품개발팀);
        경영지원팀 = 부서(5L, "경영지원팀", null);
        개발팀장 = 직원(2L, 제품개발팀, Role.TEAM_LEAD);
        파트장 = 직원(7L, 플랫폼파트, Role.TEAM_LEAD);
        파트원 = 직원(13L, 플랫폼파트, Role.EMPLOYEE);
        인사관리자 = 직원(11L, 경영지원팀, Role.HR_ADMIN);
        제품개발팀.assignLead(개발팀장);
        플랫폼파트.assignLead(파트장);
        경영지원팀.assignLead(인사관리자);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(제품개발팀));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(플랫폼파트));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(경영지원팀));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(leaveRequestService.canSelfApprove(2L)).thenReturn(true);
        lenient().when(leaveRequestService.canSelfApprove(11L)).thenReturn(true);
    }

    // --- 설정 ---

    @Test
    void 하위_팀장은_맡은_부서_설정만_다룬다() {
        TeamDtos.Settings settings = service.settings(파트장.getId());

        assertThat(settings.departments()).extracting(TeamDtos.DepartmentSetting::departmentName)
                .containsExactly("플랫폼파트");
        assertThat(settings.self()).as("위에 결재할 팀장이 있다").isNull();
        assertThat(settings.leadless()).isNull();
    }

    @Test
    void 인사관리자는_맡은_부서와_내_연차와_팀장_없는_부서_설정을_다룬다() {
        policy.changeLeadlessAutoApproval(true, false);

        TeamDtos.Settings settings = service.settings(인사관리자.getId());

        assertThat(settings.departments()).extracting(TeamDtos.DepartmentSetting::departmentName)
                .containsExactly("경영지원팀");
        assertThat(settings.self()).isEqualTo(new TeamDtos.Switches(false, false));
        assertThat(settings.leadless()).isEqualTo(new TeamDtos.Switches(true, false));
    }

    @Test
    void 맡지_않은_부서를_보내면_아무것도_바꾸지_않고_거부한다() {
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(List.of(
                new TeamDtos.DepartmentSwitches(3L, true, true),
                new TeamDtos.DepartmentSwitches(2L, true, true)), null, null);

        거부(() -> service.save(파트장.getId(), req));
        assertThat(플랫폼파트.isAutoApproveRequests()).isFalse();
        assertThat(제품개발팀.isAutoApproveRequests()).isFalse();
    }

    @Test
    void 자가_승인할_수_없으면_내_연차_자동_승인을_켤_수_없다() {
        거부(() -> service.save(파트장.getId(),
                new TeamDtos.SaveRequest(null, new TeamDtos.Switches(true, true), null)));
        assertThat(파트장.isSelfAutoApproveRequests()).isFalse();
    }

    @Test
    void 인사관리자가_아니면_팀장_없는_부서_설정을_바꿀_수_없다() {
        거부(() -> service.save(개발팀장.getId(),
                new TeamDtos.SaveRequest(null, null, new TeamDtos.Switches(true, true))));
        assertThat(policy.isLeadlessAutoApproveRequests()).isFalse();
    }

    @Test
    void 켜면_그_스위치의_기존_결재를_건마다_처리하고_한_건이_실패해도_나머지를_처리한다() {
        AutoApprovalScope 신청 = new AutoApprovalScope(AutoApprovalSource.DEPARTMENT, 3L, AutoApprovalKind.REQUESTS);
        AutoApprovalScope 취소 = new AutoApprovalScope(AutoApprovalSource.DEPARTMENT, 3L,
                AutoApprovalKind.CANCELLATIONS);
        when(leaveRequestService.pendingIdsFor(신청)).thenReturn(List.of(1L, 2L, 3L, 4L));
        when(leaveRequestService.pendingIdsFor(취소)).thenReturn(List.of(5L));
        when(leaveRequestService.autoApprovePending(1L, 신청)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(leaveRequestService.autoApprovePending(2L, 신청)).thenThrow(new IllegalStateException("동시 처리"));
        when(leaveRequestService.autoApprovePending(3L, 신청))
                .thenReturn(new PendingResult(PendingOutcome.LEFT_PENDING, "직원13 2027-05-04: 잔여 연차가 부족합니다."));
        when(leaveRequestService.autoApprovePending(4L, 신청)).thenReturn(new PendingResult(PendingOutcome.SKIPPED, null));
        when(leaveRequestService.autoApprovePending(5L, 취소)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));

        TeamDtos.SaveResult result = service.save(파트장.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, true)), null, null));

        assertThat(플랫폼파트.isAutoApproveRequests()).isTrue();
        assertThat(플랫폼파트.isAutoApproveCancellations()).isTrue();
        assertThat(result.approved()).isEqualTo(1);
        assertThat(result.leftPending()).isEqualTo(1);
        assertThat(result.cancelled()).isEqualTo(1);
        assertThat(result.leftReasons()).containsExactly("직원13 2027-05-04: 잔여 연차가 부족합니다.");
        assertThat(result.settings().departments()).singleElement()
                .satisfies(d -> assertThat(d.requests()).isTrue());
    }

    @Test
    void 이미_켜져_있던_스위치를_다시_저장하거나_끄면_기존_결재를_건드리지_않는다() {
        플랫폼파트.changeAutoApproval(true, true);

        TeamDtos.SaveResult result = service.save(파트장.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, false)), null, null));

        assertThat(플랫폼파트.isAutoApproveCancellations()).isFalse();
        assertThat(result.approved() + result.leftPending() + result.cancelled()).isZero();
        verify(leaveRequestService, never()).pendingIdsFor(any());
    }

    @Test
    void 본인_설정과_팀장_없는_부서_설정을_켜면_각자의_범위로_처리한다() {
        when(leaveRequestService.pendingIdsFor(any())).thenReturn(List.of());

        service.save(인사관리자.getId(), new TeamDtos.SaveRequest(null, new TeamDtos.Switches(true, false),
                new TeamDtos.Switches(false, true)));

        assertThat(인사관리자.isSelfAutoApproveRequests()).isTrue();
        assertThat(policy.isLeadlessAutoApproveCancellations()).isTrue();
        verify(leaveRequestService).pendingIdsFor(
                new AutoApprovalScope(AutoApprovalSource.SELF, 11L, AutoApprovalKind.REQUESTS));
        verify(leaveRequestService).pendingIdsFor(
                new AutoApprovalScope(AutoApprovalSource.LEADLESS, null, AutoApprovalKind.CANCELLATIONS));
    }

    // --- 팀원 현황 ---

    @Test
    void 팀원_현황은_맡은_부서_하위까지_본인을_빼고_잔여_오늘_이번_주_휴가와_결재_대기_수를_보여_준다() {
        Employee 퇴사자 = 직원(20L, 플랫폼파트, Role.EMPLOYEE);
        퇴사자.resign(LocalDate.now().minusDays(1));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        when(employeeService.employeeIdsInDepartments(Set.of(2L, 3L))).thenReturn(Set.of(2L, 7L, 13L, 20L));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(개발팀장, 파트장, 파트원, 퇴사자));
        LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, true, "#f00", 2);
        LocalDate today = LocalDate.now();
        LeaveRequest 오늘_병가 = 휴가(1L, 파트원, 병가, today);
        LocalDate 이번주_다른날 = today.getDayOfWeek() == DayOfWeek.MONDAY ? today.plusDays(1) : today.with(DayOfWeek.MONDAY);
        LeaveRequest 이번주_연차 = 휴가(2L, 파트장, new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true,
                "#000", 1), 이번주_다른날);
        when(requestRepository.findByStatusInOverlapping(any(), eq(today.with(DayOfWeek.MONDAY)),
                eq(today.with(DayOfWeek.MONDAY).plusDays(6)))).thenReturn(List.of(오늘_병가, 이번주_연차));
        LeaveRequest 대기 = new LeaveRequest(파트원, 병가, today.plusDays(30), today.plusDays(30), BigDecimal.ONE,
                BigDecimal.ZERO, today.getYear(), "");
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(대기, 대기));
        // 병가는 종류를 가린다고 판단된 경우
        when(leaveRequestService.leaveTypeVisibility(2L)).thenReturn(r -> !r.getLeaveType().getCode().equals("SICK"));
        when(balanceService.remainingWithoutCreating(anyLong(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new BigDecimal("7.5"));

        List<TeamDtos.Member> members = service.members(개발팀장.getId());

        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("직원13", "직원7"); // 같은 부서는 이름순
        TeamDtos.Member 파트원_현황 = members.get(0);
        assertThat(파트원_현황.remainingDays()).isEqualByComparingTo("7.5");
        assertThat(파트원_현황.pendingCount()).isEqualTo(2);
        assertThat(파트원_현황.today()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("휴가"));
        TeamDtos.Member 파트장_현황 = members.get(1);
        assertThat(파트장_현황.today()).isEmpty();
        assertThat(파트장_현황.thisWeek()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("연차"));
    }

    @Test
    void 맡은_부서가_없으면_팀원_현황은_비어_있다() {
        assertThat(service.members(13L)).isEmpty();
    }

    // --- helpers ---

    private static void 거부(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private Department 부서(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private Employee 직원(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .hireDate(LocalDate.of(2020, 3, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }

    private static LeaveRequest 휴가(Long id, Employee employee, LeaveType type, LocalDate day) {
        LeaveRequest r = new LeaveRequest(employee, type, day, day, BigDecimal.ONE, BigDecimal.ZERO, day.getYear(), "");
        ReflectionTestUtils.setField(r, "id", id);
        r.approve(employee, Instant.now());
        return r;
    }
}
