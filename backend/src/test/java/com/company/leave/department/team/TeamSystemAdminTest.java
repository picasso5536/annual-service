package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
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
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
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
 * 팀 메뉴의 시스템 관리자: 부서장이 아니어도 소속 부서를 팀장처럼 맡는다(팀원 현황·자동 승인 설정).
 *
 * <p>규칙 출처: 2026-10-22 사용자 요청("시스템 관리자도 팀에 속해 있다면 팀장과 같이 팀원을 볼 수 있게, 관리도 가능,
 * 팀원에 count 는 되지 않게"). 관리 전용 계정(admin)은 누구의 팀원 목록에도 들지 않는다.
 * 조직: 연구소(팀장 박태호) ⊃ 개발팀(팀원). 시스템 관리자는 연구소 소속, 경영지원팀은 관계없는 부서.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 메뉴: 시스템 관리자는 소속 부서를 팀장처럼")
class TeamSystemAdminTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;

    private TeamService service;
    private final Map<Long, Employee> employees = new HashMap<>();

    private Department lab;
    private Department supportTeam;
    private Employee admin;
    private Employee labHead;
    private Employee devMember;

    // 공통 준비: 연구소(하위 개발팀)에 소속된 시스템 관리자, 연구소장, 개발팀원
    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction());
        lab = department(26L, "연구소", null);
        Department devTeam = department(27L, "개발팀", lab);
        supportTeam = department(29L, "경영지원팀", null);
        admin = employee(1L, "시스템관리자", lab, Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(admin, "systemAccount", true);
        labHead = employee(12L, "박태호", lab, Role.TEAM_LEAD);
        devMember = employee(94L, "문예린", devTeam, Role.EMPLOYEE);
        lab.assignLead(labHead);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(12L)).thenReturn(List.of(lab));
        lenient().when(departmentRepository.findSubtreeIds(26L)).thenReturn(List.of(26L, 27L));
        lenient().when(employeeService.employeeIdsInDepartments(Set.of(26L, 27L))).thenReturn(Set.of(1L, 12L, 94L));
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of(admin, labHead, devMember));
        lenient().when(policyService.getActivePolicy()).thenReturn(LeavePolicy.createDefault());
    }

    // 시스템 관리자는 부서장으로 지정되지 않아 팀 메뉴가 늘 비어 있었다. 소속 부서가 있으면 팀장처럼 본다.
    @Test
    @DisplayName("소속 부서가 있는 시스템 관리자는 하위 부서까지 팀원을 본다")
    void systemAdminWithDepartmentSeesMembersIncludingSubDepartments() {
        // given: 연구소 소속 시스템 관리자(부서장 아님)
        // when: 팀원 현황을 연다
        List<TeamDtos.Member> members = service.members(admin.getId());

        // then: 연구소장과 하위 개발팀원이 보인다
        assertThat(members).extracting(TeamDtos.Member::name).containsExactlyInAnyOrder("박태호", "문예린");
    }

    // "팀원에 count 는 되지 않게": 관리 전용 계정은 같은 부서 팀장의 팀원 목록·인원 수에 들지 않는다.
    @Test
    @DisplayName("시스템 관리자는 팀장의 팀원 목록에 들지 않는다")
    void systemAdminIsNotInLeadsMemberList() {
        // given: 시스템 관리자가 소속된 연구소의 팀장
        // when: 연구소장이 팀원 현황을 연다
        List<TeamDtos.Member> members = service.members(labHead.getId());

        // then: 개발팀원만, 시스템 관리자는 빠진다
        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("문예린");
    }

    // 같은 부서 직원의 동료 현황에도 관리 전용 계정은 동료로 보이지 않는다.
    @Test
    @DisplayName("시스템 관리자는 직원의 동료 목록에도 들지 않는다")
    void systemAdminIsNotInEmployeesColleagueList() {
        // given: 연구소 소속 직원 화면(연구소에는 시스템 관리자·연구소장)
        Employee researcher = employee(93L, "김도현", lab, Role.EMPLOYEE);
        when(employeeService.employeeIdsInDepartments(List.of(26L))).thenReturn(Set.of(1L, 12L, 93L));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(admin, labHead, researcher));

        // when: 연구원이 팀원 현황을 연다
        List<TeamDtos.Colleague> colleagues = service.colleagues(researcher.getId());

        // then: 연구소장만 보인다
        assertThat(colleagues).extracting(TeamDtos.Colleague::name).containsExactly("박태호");
    }

    // 관리도 가능해야 한다: 소속 부서의 자동 승인 스위치가 설정 탭에 나온다.
    @Test
    @DisplayName("시스템 관리자는 소속 부서의 자동 승인 설정을 본다")
    void systemAdminSeesOwnDepartmentAutoApproval() {
        // given: 연구소 소속 시스템 관리자
        // when: 설정 탭을 연다
        TeamDtos.Settings settings = service.settings(admin.getId());

        // then: 연구소 한 부서
        assertThat(settings.departments()).extracting(TeamDtos.DepartmentSetting::departmentName)
                .containsExactly("연구소");
    }

    // 소속 부서 스위치를 켜면 팀장이 켠 것과 똑같이 부서 설정이 바뀐다.
    @Test
    @DisplayName("시스템 관리자는 소속 부서의 자동 승인을 켤 수 있다")
    void systemAdminCanEnableOwnDepartmentAutoApproval() {
        // given: 연구소 신청 자동 승인이 꺼져 있다
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(26L, true, false)));

        // when: 시스템 관리자가 신청 자동 승인을 켜고 저장
        service.save(admin.getId(), req);

        // then: 연구소 설정이 켜졌다
        assertThat(lab.isAutoApproveRequests()).isTrue();
        assertThat(lab.isAutoApproveCancellations()).isFalse();
    }

    // 소속 부서만 맡는다. 다른 부서 설정까지 열면 팀장 권한 경계가 무너진다.
    @Test
    @DisplayName("시스템 관리자도 소속이 아닌 부서 설정은 바꿀 수 없다")
    void systemAdminCannotChangeOtherDepartmentSettings() {
        // given: 시스템 관리자와 관계없는 경영지원팀
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(29L, true, true)));

        // when & then: 거부되고 경영지원팀 설정은 그대로
        assertThatThrownBy(() -> service.save(admin.getId(), req))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(supportTeam.isAutoApproveRequests()).isFalse();
    }

    // 부서가 없는 시스템 관리자에게는 맡을 팀이 없다(예전과 같음).
    @Test
    @DisplayName("소속 부서가 없는 시스템 관리자는 팀원도 설정도 없다")
    void systemAdminWithoutDepartmentHasNoMembersOrSettings() {
        // given: 부서가 없는 시스템 관리자
        ReflectionTestUtils.setField(admin, "department", null);

        // when: 팀원 현황과 설정을 연다
        List<TeamDtos.Member> members = service.members(admin.getId());
        TeamDtos.Settings settings = service.settings(admin.getId());

        // then: 둘 다 비어 있다
        assertThat(members).isEmpty();
        assertThat(settings.departments()).isEmpty();
    }

    // 관리 전용 계정이 아닌 사람(팀장이 아닌 인사관리자 등)은 소속 부서를 맡은 부서로 보지 않는다.
    @Test
    @DisplayName("관리 전용 계정이 아니면 소속 부서를 맡은 부서로 보지 않는다")
    void nonSystemAccountDepartmentIsNotTreatedAsLed() {
        // given: 경영지원팀 소속 인사관리자, 부서장 아님
        Employee hrAdmin = employee(2L, "인사관리자", supportTeam, Role.HR_ADMIN);

        // when: 팀원 현황과 설정을 연다
        List<TeamDtos.Member> members = service.members(hrAdmin.getId());
        TeamDtos.Settings settings = service.settings(hrAdmin.getId());

        // then: 맡은 부서가 없어 비어 있다
        assertThat(members).isEmpty();
        assertThat(settings.departments()).isEmpty();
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
}
