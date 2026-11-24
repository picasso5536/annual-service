package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 메뉴 › 팀원 현황(TeamService.members): 맡은 부서 하위까지 본인을 빼고 잔여·오늘·이번 주 휴가와 결재 대기 수를 보여 준다.
 * 조직: 제품개발팀(개발팀장, 최상위) ⊃ 플랫폼파트(파트장). 경영지원팀(인사관리자).
 * <p>근거: 종류 가리기는 SEC-L15(동료에게 종류 숨기기)와 같은 판단. 그 팀장보다 위에 있는 사람을 빼는 것은
 * docs/decisions/2026-10-28-security-review.md M2.
 * <p>자동 승인 설정은 TeamServiceAutoApprovalTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀원 현황")
class TeamServiceMembersTest {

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

    private Department productTeam;
    private Department platformPart;
    private Department supportTeam;
    private Employee devLead;
    private Employee partLead;
    private Employee partMember;
    private Employee hrAdmin;

    /**
     * 위 조직과 부서장 지정을 만들고, 직원 조회·맡은 부서 조회·정책을 메모리 값으로 답하게 한다.
     * 트랜잭션은 실제로 열지 않는다(withoutTransaction).
     */
    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction());
        productTeam = department(2L, "제품개발팀", null);
        platformPart = department(3L, "플랫폼파트", productTeam);
        supportTeam = department(5L, "경영지원팀", null);
        devLead = employee(2L, productTeam, Role.TEAM_LEAD);
        partLead = employee(7L, platformPart, Role.TEAM_LEAD);
        partMember = employee(13L, platformPart, Role.EMPLOYEE);
        hrAdmin = employee(11L, supportTeam, Role.HR_ADMIN);
        productTeam.assignLead(devLead);
        platformPart.assignLead(partLead);
        supportTeam.assignLead(hrAdmin);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(productTeam));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(platformPart));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(supportTeam));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(leaveRequestService.ownLeaveAutoApproved(anyLong())).thenReturn(false);
        // 최상위 팀장(개발팀장)·인사관리자는 본인 신청이 설정과 상관없이 늘 자동이다(2026-10-21)
        lenient().when(leaveRequestService.ownLeaveAutoApproved(2L)).thenReturn(true);
        lenient().when(leaveRequestService.ownLeaveAutoApproved(11L)).thenReturn(true);
    }

    // 팀원 현황 한 화면에 여러 규칙이 겹친다: 하위 부서 포함, 본인·퇴사자 제외, 같은 부서는 이름순, 숨김 종류는 "휴가"로,
    // 오늘·이번 주(월~일) 구분, 결재 대기 수. 날짜는 오늘 기준이라 요일과 상관없이 같은 주 안의 다른 날을 골라 쓴다.
    @Test
    @DisplayName("팀원 현황은 맡은 부서 하위까지 본인을 빼고 잔여 오늘 이번 주 휴가와 결재 대기 수를 보여 준다")
    void memberStatusShowsSubtreeExceptSelfWithBalanceLeaveAndPending() {
        // given: 제품개발팀(+플랫폼파트) 소속 개발팀장·파트장·파트원·어제 퇴사자, 파트원은 오늘 병가(숨김 종류),
        // 파트장은 이번 주 다른 날 연차, 파트원 결재 대기 2건, 잔여는 모두 7.5일
        Employee resigned = employee(20L, platformPart, Role.EMPLOYEE);
        resigned.resign(LocalDate.now().minusDays(1));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        when(employeeService.employeeIdsInDepartments(Set.of(2L, 3L))).thenReturn(Set.of(2L, 7L, 13L, 20L));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(devLead, partLead, partMember, resigned));
        LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, true, "#f00", 2);
        LocalDate today = LocalDate.now();
        LeaveRequest todaySick = leaveRequest(1L, partMember, sick, today);
        LocalDate otherDayThisWeek = today.getDayOfWeek() == DayOfWeek.MONDAY ? today.plusDays(1) : today.with(DayOfWeek.MONDAY);
        LeaveRequest weekAnnual = leaveRequest(2L, partLead, new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true,
                "#000", 1), otherDayThisWeek);
        when(requestRepository.findByStatusInOverlapping(any(), eq(today.with(DayOfWeek.MONDAY)),
                eq(today.with(DayOfWeek.MONDAY).plusDays(6)))).thenReturn(List.of(todaySick, weekAnnual));
        LeaveRequest pending = new LeaveRequest(partMember, sick, today.plusDays(30), today.plusDays(30), BigDecimal.ONE,
                BigDecimal.ZERO, today.getYear(), "");
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(pending, pending));
        // 병가는 종류를 가린다고 판단된 경우
        when(leaveRequestService.leaveTypeVisibility(2L)).thenReturn(r -> !r.getLeaveType().getCode().equals("SICK"));
        when(balanceService.remainingWithoutCreating(anyLong(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new BigDecimal("7.5"));

        // when: 개발팀장이 팀원 현황 조회
        List<TeamDtos.Member> members = service.members(devLead.getId());

        // then: 파트원·파트장 두 명(본인·퇴사자 제외), 파트원은 잔여 7.5·대기 2·오늘 "휴가"(병가 숨김),
        // 파트장은 오늘 없음·이번 주 "연차"
        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("직원13", "직원7"); // 같은 부서는 이름순
        TeamDtos.Member partMemberStatus = members.get(0);
        // 화면의 부서 필터가 하위 팀을 나눠 보도록 부서 ID 도 준다
        assertThat(partMemberStatus.departmentId()).isEqualTo(partMember.getDepartmentId()).isNotNull();
        assertThat(partMemberStatus.remainingDays()).isEqualByComparingTo("7.5");
        assertThat(partMemberStatus.pendingCount()).isEqualTo(2);
        assertThat(partMemberStatus.today()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("휴가"));
        TeamDtos.Member partLeadStatus = members.get(1);
        assertThat(partLeadStatus.today()).isEmpty();
        assertThat(partLeadStatus.thisWeek()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("연차"));
    }

    // 보안 점검 2026-10-28 M2: 상위 팀장이 손자 팀까지 함께 맡으면 손자 팀 소속으로 중간 팀장의 팀원 현황에 나와 잔여·휴가가
    // 보였다. 중간 팀장의 범위에서 그 팀장보다 위에 있는 사람은 뺀다(진짜 팀원은 그대로).
    @Test
    @DisplayName("팀원 현황에는 손자 팀을 함께 맡은 상위 팀장이 나오지 않는다")
    void memberStatusOmitsUpperLeadAlsoLeadingGrandchildTeam() {
        // given: 플랫폼파트(3) 아래 개발1파트(4)를 개발팀장(제품개발팀장)이 함께 맡음, 파트장의 범위 소속은 파트장·파트원·개발팀장
        Department dev1Part = department(4L, "개발1파트", platformPart);
        dev1Part.assignLead(devLead);
        when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));
        when(employeeService.employeeIdsInDepartments(Set.of(3L, 4L))).thenReturn(Set.of(2L, 7L, 13L));
        when(employeeRepository.findAllById(any())).thenAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            List<Employee> found = new java.util.ArrayList<>();
            ids.forEach(id -> found.add(employees.get(id)));
            return found;
        });

        // when: 파트장이 팀원 현황 조회
        List<TeamDtos.Member> members = service.members(partLead.getId());

        // then: 파트원만 보이고 개발팀장은 없다(본인도 뺀다)
        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("직원13");
    }

    // 팀원 현황의 팀 버튼은 팀원의 teamIds 로만 만든다. 인사관리자의 설정 목록에는 팀장 공석인 최상위 부서("전체")가
    // 더해지지만(2026-10-28 결정) 팀원 현황 범위는 맡은 부서뿐이라, 설정 목록으로 버튼을 만들면 "전체" 버튼이 두 개 생기고
    // 두 번째는 빈 목록을 보였다. 화면이 기대는 이 차이를 고정한다.
    @Test
    @DisplayName("인사관리자의 설정 목록에는 공석인 최상위 부서가 있어도 팀원의 팀에는 맡은 부서만 있다")
    void hrSettingsIncludeVacantTopButMemberTeamsOnlyLedDepartments() {
        // given: 팀장 공석인 최상위 부서 "전체" 아래 인사팀, 인사관리자가 인사팀을 맡고 인사팀원 한 명
        Department top = department(1L, "전체", null);
        Department hrTeam = department(6L, "인사팀", top);
        Employee hrLead = employee(30L, hrTeam, Role.HR_ADMIN);
        employee(31L, hrTeam, Role.EMPLOYEE);
        hrTeam.assignLead(hrLead);
        when(departmentRepository.findByLeadId(30L)).thenReturn(List.of(hrTeam));
        when(leaveRequestService.vacantTopDepartments()).thenReturn(List.of(top));
        when(departmentRepository.findSubtreeIds(6L)).thenReturn(List.of(6L));
        when(employeeService.employeeIdsInDepartments(Set.of(6L))).thenReturn(Set.of(30L, 31L));
        when(employeeRepository.findAllById(any())).thenAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            List<Employee> found = new java.util.ArrayList<>();
            ids.forEach(id -> found.add(employees.get(id)));
            return found;
        });

        // when: 인사관리자가 설정과 팀원 현황을 조회
        TeamDtos.Settings settings = service.settings(hrLead.getId());
        List<TeamDtos.Member> members = service.members(hrLead.getId());

        // then: 설정에는 인사팀과 공석인 "전체"가 있고, 팀원의 팀은 인사팀뿐이다
        assertThat(settings.departments()).extracting(TeamDtos.DepartmentSetting::departmentId)
                .containsExactlyInAnyOrder(6L, 1L);
        assertThat(members).singleElement().satisfies(m -> assertThat(m.teamIds()).containsExactly(6L));
    }

    // --- helpers ---

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다. */
    private Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 직원("직원{id}")을 만들어 직원 조회 맵에 넣는다. */
    private Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .hireDate(LocalDate.of(2020, 3, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }

    /** 하루짜리 휴가를 만들어 승인 상태로 둔다. */
    private static LeaveRequest leaveRequest(Long id, Employee employee, LeaveType type, LocalDate day) {
        LeaveRequest r = new LeaveRequest(employee, type, day, day, BigDecimal.ONE, BigDecimal.ZERO, day.getYear(), "");
        ReflectionTestUtils.setField(r, "id", id);
        r.approve(employee, Instant.now());
        return r;
    }
}
