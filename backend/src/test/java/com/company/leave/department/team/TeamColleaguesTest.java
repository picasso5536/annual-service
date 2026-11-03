package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 메뉴의 사원용 팀원 현황({@code TeamService#colleagues}): 같은 부서 동료의 이름·부서·직위, 오늘·이번 주 휴가만 보여 준다.
 *
 * <p>규칙 출처: 2026-10-21 사용자 요청("팀 메뉴를 일반 사원에게도, 팀원 현황만, 이름·부서·직위·오늘·이번 주만").
 * 남은 연차·결재 대기 수는 팀장 화면에만 있다. 동료에게 보이는 휴가는 캘린더와 같은 기준이다:
 * 결재 대기는 보이지 않고(캘린더 날짜 목록), 동료에게 숨기는 휴가 종류는 "휴가"로만 보인다(보안 점검 L15).
 * 조직: 제품개발팀(개발팀장) ⊃ 플랫폼파트(파트장, 파트원, 다른 파트원).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 메뉴: 사원용 팀원 현황(같은 부서 동료)")
class TeamColleaguesTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;

    private TeamService service;
    private final Map<Long, Employee> employees = new HashMap<>();
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);
    private final LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, true, "#f00", 2);

    private Department platformPart;
    private Employee partLead;
    private Employee partMember;
    private Employee otherPartMember;

    // 공통 준비: 플랫폼파트 동료 셋과, 병가 종류는 사원에게 가리는 판단
    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction());
        Department productTeam = department(2L, "제품개발팀", null);
        platformPart = department(3L, "플랫폼파트", productTeam);
        employee(2L, "개발팀장", productTeam, Role.TEAM_LEAD);
        partLead = employee(7L, "파트장", platformPart, Role.TEAM_LEAD);
        partMember = employee(13L, "파트원", platformPart, Role.EMPLOYEE);
        otherPartMember = employee(14L, "다른파트원", platformPart, Role.EMPLOYEE);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.employeeIdsInDepartments(List.of(3L))).thenReturn(Set.of(7L, 13L, 14L));
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of(partLead, partMember, otherPartMember));
        lenient().when(leaveRequestService.leaveTypeVisibility(13L))
                .thenReturn(r -> !r.getLeaveType().getCode().equals("SICK"));
    }

    // 사원 화면은 같은 부서 동료가 오늘·이번 주 언제 쉬는지만 보면 된다. 본인은 "내 휴가"에서 본다.
    @Test
    @DisplayName("같은 부서 동료를 본인을 빼고 이름순으로 보여 준다")
    void listsSameDepartmentColleaguesByNameExcludingSelf() {
        // given: 플랫폼파트 사원(파트원), 같은 부서에 파트장·다른 파트원
        // when: 파트원이 팀원 현황을 연다
        List<TeamDtos.Colleague> colleagues = service.colleagues(partMember.getId());

        // then: 본인을 뺀 두 사람이 이름순, 부서·직위가 함께 온다
        assertThat(colleagues).extracting(TeamDtos.Colleague::name).containsExactly("다른파트원", "파트장");
        assertThat(colleagues).allSatisfy(c -> assertThat(c.departmentName()).isEqualTo("플랫폼파트"));
    }

    // "팀원"은 같은 부서 동료다. 상위·하위 부서까지 넓히면 사원에게 팀장 화면과 같은 범위가 열린다.
    @Test
    @DisplayName("소속 부서만 보고 하위 부서는 찾지 않는다")
    void looksOnlyAtOwnDepartmentsNotChildren() {
        // given: 파트원의 소속은 플랫폼파트
        // when: 팀원 현황을 연다
        service.colleagues(partMember.getId());

        // then: 소속 부서 하나로만 직원을 찾고, 하위 부서 트리는 읽지 않는다
        verify(employeeService).employeeIdsInDepartments(List.of(3L));
        verifyNoInteractions(departmentRepository);
    }

    // 결재 대기는 아직 정해지지 않은 휴가라 캘린더에서도 동료에게 보이지 않는다. 같은 기준으로 맞춘다.
    @Test
    @DisplayName("승인과 취소 요청 중인 휴가만 찾고 결재 대기는 찾지 않는다")
    void findsOnlyApprovedAndCancelRequestedLeaveNotPending() {
        // given: 파트원이 팀원 현황을 연다
        // when: 이번 주 휴가를 찾는다
        service.colleagues(partMember.getId());

        // then: 상태는 승인·취소 요청 중만, 기간은 이번 주 월~일
        LocalDate monday = LocalDate.now().with(DayOfWeek.MONDAY);
        verify(requestRepository).findByStatusInOverlapping(
                eq(EnumSet.of(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED)),
                eq(monday), eq(monday.plusDays(6)));
    }

    // 오늘 쉬는 사람을 한눈에 보는 칸이라, 오늘에 걸친 휴가만 "오늘"에 들어가야 한다.
    @Test
    @DisplayName("오늘 휴가와 이번 주 휴가를 나눠 보여 준다")
    void splitsTodayAndThisWeekLeave() {
        // given: 파트장은 오늘 연차, 다른 파트원은 이번 주 다른 날 연차
        LocalDate today = LocalDate.now();
        LocalDate otherDayThisWeek = today.getDayOfWeek() == DayOfWeek.MONDAY ? today.plusDays(1) : today.with(DayOfWeek.MONDAY);
        when(requestRepository.findByStatusInOverlapping(any(), any(), any()))
                .thenReturn(List.of(leave(1L, partLead, annual, today), leave(2L, otherPartMember, annual, otherDayThisWeek)));

        // when: 파트원이 팀원 현황을 연다
        List<TeamDtos.Colleague> colleagues = service.colleagues(partMember.getId());

        // then: 파트장은 오늘·이번 주 모두, 다른 파트원은 이번 주에만
        TeamDtos.Colleague otherMemberView = colleagues.get(0);
        TeamDtos.Colleague partLeadView = colleagues.get(1);
        assertThat(partLeadView.today()).singleElement().satisfies(l -> assertThat(l.startDate()).isEqualTo(today));
        assertThat(partLeadView.thisWeek()).hasSize(1);
        assertThat(otherMemberView.today()).isEmpty();
        assertThat(otherMemberView.thisWeek()).singleElement()
                .satisfies(l -> assertThat(l.startDate()).isEqualTo(otherDayThisWeek));
    }

    // 병가처럼 동료에게 종류를 숨기는 휴가가 이 화면으로 새면 캘린더에서 가린 의미가 없다(보안 점검 L15).
    @Test
    @DisplayName("동료에게 숨기는 휴가 종류는 휴가로만 보인다")
    void typeHiddenFromColleaguesShowsAsPlainLeave() {
        // given: 다른 파트원이 오늘 병가, 파트원에게 병가는 가리는 종류
        when(requestRepository.findByStatusInOverlapping(any(), any(), any()))
                .thenReturn(List.of(leave(1L, otherPartMember, sick, LocalDate.now())));

        // when: 파트원이 팀원 현황을 연다
        TeamDtos.Colleague otherMemberView = service.colleagues(partMember.getId()).get(0);

        // then: 종류 이름은 "휴가"
        assertThat(otherMemberView.today()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("휴가"));
    }

    // 사원 화면에는 남은 연차·결재 대기 칸이 없다. 서버도 그 값을 읽지 않아 응답으로 새지 않는다.
    @Test
    @DisplayName("남은 연차와 결재 대기는 읽지 않는다")
    void doesNotReadRemainingLeaveOrPending() {
        // given: 파트원이 팀원 현황을 연다
        // when: 동료 목록을 만든다
        service.colleagues(partMember.getId());

        // then: 잔액·결재 대기 조회가 한 번도 없다
        verifyNoInteractions(balanceService, policyService);
        verify(requestRepository, org.mockito.Mockito.never()).findForApproval(any(), any());
    }

    // 퇴사자와 관리 전용 계정(admin)은 팀원이 아니다. 팀장 화면과 같은 기준.
    @Test
    @DisplayName("퇴사자와 관리 전용 계정은 빠진다")
    void excludesResignedAndAdminAccounts() {
        // given: 같은 부서에 어제 퇴사한 직원과 관리 전용 계정이 있다
        Employee resigned = employee(20L, "퇴사자", platformPart, Role.EMPLOYEE);
        resigned.resign(LocalDate.now().minusDays(1));
        Employee adminAccount = employee(1L, "관리자", platformPart, Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(adminAccount, "systemAccount", true);
        when(employeeRepository.findAllById(any())).thenReturn(List.of(partLead, resigned, adminAccount));

        // when: 파트원이 팀원 현황을 연다
        List<TeamDtos.Colleague> colleagues = service.colleagues(partMember.getId());

        // then: 재직 중인 파트장만 남는다
        assertThat(colleagues).extracting(TeamDtos.Colleague::name).containsExactly("파트장");
    }

    // 부서가 없는 직원에게 "같은 부서"는 없다. 부서 없는 사람끼리 묶어 보여 주지 않는다.
    @Test
    @DisplayName("소속 부서가 없으면 빈 목록이다")
    void emptyListWithoutDepartment() {
        // given: 부서가 없는 사원
        Employee unassigned = employee(30L, "무소속", null, Role.EMPLOYEE);

        // when: 팀원 현황을 연다
        List<TeamDtos.Colleague> colleagues = service.colleagues(unassigned.getId());

        // then: 아무도 보이지 않고 직원 조회도 하지 않는다
        assertThat(colleagues).isEmpty();
        verifyNoInteractions(employeeRepository);
    }

    // --- helpers ---

    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private Employee employee(Long id, String name, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name)
                .hireDate(LocalDate.of(2020, 3, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }

    private static LeaveRequest leave(Long id, Employee employee, LeaveType type, LocalDate day) {
        LeaveRequest r = new LeaveRequest(employee, type, day, day, BigDecimal.ONE, BigDecimal.ZERO, day.getYear(), "");
        ReflectionTestUtils.setField(r, "id", id);
        r.approve(employee, Instant.now());
        return r;
    }
}
