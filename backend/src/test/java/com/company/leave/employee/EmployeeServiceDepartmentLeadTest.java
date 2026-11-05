package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.notification.NotificationService;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서 수정 창의 팀장 지정({@link EmployeeService#assignDepartmentLead}, 2026-10-26 사용자 결정).
 * <p>지키는 규칙: 사용자 관리에서 맡을 부서를 고른 것과 같다. 재직자 누구나 고를 수 있고, 팀장 권한이 없던 사람은 팀장 권한이
 * 생기며 그 부서 소속이 된다. 다른 팀장이 있으면 교체를 확인받은 요청만 교체한다. 공석으로 두면 팀장 자리만 빈다.
 * 본인의 팀장 권한이 생기거나 없어지는 지정은 막는다.
 * <p>근거: docs/policy/policy-overview.md 14장, docs/decisions/2026-10-23-department-role-mapping.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 수정 창의 팀장 지정")
class EmployeeServiceDepartmentLeadTest {
    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private AuditService auditService;
    @Mock private NotificationService notifications;
    @Mock private PositionRepository positions;

    private EmployeeService service;
    // 공통 준비: 연구소(10번) 아래 1팀(11번, 팀장 이일팀)·2팀(12번, 팀장 없음)
    private Department lab;
    private Department team1;
    private Department team2;
    private Employee team1Lead;

    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(auditService, notifications, employees, departments), positions);
        lab = department(10L, "연구소", null);
        team1 = department(11L, "1팀", lab);
        team2 = department(12L, "2팀", lab);
        team1Lead = employee(1L, "이일팀", team1, Role.TEAM_LEAD);
    }

    // 부서 화면에서는 다른 부서 사람도 고른다. 팀장이 그 부서에 소속되지 않으면 결재 경로가 어긋난다.
    @Test
    @DisplayName("팀장 없는 부서에 다른 부서 사원을 고르면 팀장이 되고 그 부서 소속이 된다")
    void assigningEmployeeToVacantDepartmentMakesLeadAndMember() {
        // given: 1팀 사원을 2팀 팀장으로
        Employee staff = employee(2L, "박사원", team1, Role.EMPLOYEE);
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(employees.findById(2L)).thenReturn(Optional.of(staff));

        // when: 팀장 지정
        service.assignDepartmentLead(99L, 12L, 2L, false);

        // then: 2팀 팀장이고 소속도 2팀(1팀에서는 빠짐)
        assertThat(team2.getLead()).isSameAs(staff);
        assertThat(staff.isTeamLead()).isTrue();
        assertThat(staff.getMemberDepartments()).containsExactly(team2);
    }

    // 여러 팀 팀장(2026-10-23): 부서 화면에서 한 팀을 더 맡겨도 맡던 팀을 잃으면 안 된다.
    @Test
    @DisplayName("이미 팀장인 사람을 고르면 맡던 부서는 그대로 두고 함께 맡는다")
    void assigningExistingLeadAddsDepartmentKeepingOthers() {
        // given: 1팀 팀장을 2팀 팀장으로
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(employees.findById(1L)).thenReturn(Optional.of(team1Lead));

        // when: 팀장 지정
        service.assignDepartmentLead(99L, 12L, 1L, false);

        // then: 1팀·2팀 둘 다 팀장
        assertThat(team1.getLead()).isSameAs(team1Lead);
        assertThat(team2.getLead()).isSameAs(team1Lead);
        assertThat(team1Lead.getLedDepartments()).containsExactlyInAnyOrder(team1, team2);
    }

    // 한 부서에 팀장은 한 명. 확인 창을 거치지 않은 요청이 기존 팀장을 몰래 밀어내면 안 된다.
    @Test
    @DisplayName("다른 팀장이 있으면 교체를 확인받지 않은 요청은 409이고 그대로다")
    void replacingLeadWithoutConfirmationReturns409() {
        // given: 2팀 사원을 1팀(팀장 있음) 팀장으로, replace 없음
        Employee staff = employee(2L, "박사원", team2, Role.EMPLOYEE);
        when(departments.findById(11L)).thenReturn(Optional.of(team1));
        when(employees.findById(2L)).thenReturn(Optional.of(staff));

        // when & then: 409, 1팀 팀장 그대로, 사원은 2팀 사원 그대로
        assertThatThrownBy(() -> service.assignDepartmentLead(99L, 11L, 2L, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_LEAD_EXISTS));
        assertThat(team1.getLead()).isSameAs(team1Lead);
        assertThat(staff.isTeamLead()).isFalse();
        assertThat(staff.getDepartment()).isSameAs(team2);
    }

    // 사용자 관리의 교체(a040c69)와 같은 결과여야 한다: 기존 팀장은 맡은 부서가 없으면 사원으로 그 부서에 남는다.
    @Test
    @DisplayName("교체를 확인받으면 새 팀장이 맡고 기존 팀장은 사원으로 남는다")
    void confirmedReplacementDemotesOldLeadToEmployee() {
        // given: 2팀 사원을 1팀 팀장으로, replace
        Employee staff = employee(2L, "박사원", team2, Role.EMPLOYEE);
        when(departments.findById(11L)).thenReturn(Optional.of(team1));
        when(employees.findById(2L)).thenReturn(Optional.of(staff));

        // when: 교체
        service.assignDepartmentLead(99L, 11L, 2L, true);

        // then: 1팀 팀장은 박사원, 이일팀은 팀장 권한 없이 1팀 소속
        assertThat(team1.getLead()).isSameAs(staff);
        assertThat(staff.getDepartment()).isSameAs(team1);
        assertThat(team1Lead.isTeamLead()).isFalse();
        assertThat(team1Lead.getDepartment()).isSameAs(team1);
    }

    // 공석: 팀장 자리만 비우고 사람은 그 부서에 남는다(퇴사로 비울 때와 같게).
    @Test
    @DisplayName("공석으로 두면 팀장은 사원이 되고 소속은 그대로다")
    void vacatingMakesLeadEmployeeKeepingMembership() {
        // given: 1팀 팀장 있음
        when(departments.findById(11L)).thenReturn(Optional.of(team1));

        // when: 공석으로
        service.assignDepartmentLead(99L, 11L, null, false);

        // then: 1팀 팀장 없음, 이일팀은 1팀 사원
        assertThat(team1.getLead()).isNull();
        assertThat(team1Lead.isTeamLead()).isFalse();
        assertThat(team1Lead.getDepartment()).isSameAs(team1);
    }

    // 여러 팀을 맡던 팀장의 한 팀만 비우면 나머지 팀장 자리와 소속은 남아야 한다.
    @Test
    @DisplayName("여러 부서를 맡던 팀장의 한 부서만 공석으로 두면 나머지는 그대로이고 대표 소속이 옮긴다")
    void vacatingOneOfSeveralKeepsOthersAndMovesPrimary() {
        // given: 이일팀이 1팀(대표 소속)·2팀 팀장
        team2.assignLead(team1Lead);
        when(departments.findById(11L)).thenReturn(Optional.of(team1));

        // when: 1팀을 공석으로
        service.assignDepartmentLead(99L, 11L, null, false);

        // then: 1팀 공석, 2팀 팀장 그대로, 대표 소속은 2팀
        assertThat(team1.getLead()).isNull();
        assertThat(team2.getLead()).isSameAs(team1Lead);
        assertThat(team1Lead.getDepartment()).isSameAs(team2);
        assertThat(team1Lead.getMemberDepartments()).containsExactly(team2);
    }

    // 인사관리자는 팀장을 겸하지 않으면 회사 전체 소속이다(2026-10-26). 부서 화면에서 팀장 자리를 비워도 맞춰야 한다.
    @Test
    @DisplayName("팀장을 겸하던 인사관리자의 마지막 부서를 공석으로 두면 소속이 최상위 부서로 간다")
    void vacatingHrAdminsLastDepartmentMovesHrToTop() {
        // given: 인사관리자 겸 2팀 팀장
        Employee hrLead = employee(6L, "김인사", team2, Role.TEAM_LEAD);
        hrLead.changeCompanyRoles(java.util.List.of(Role.HR_ADMIN), lab);
        when(departments.findById(12L)).thenReturn(Optional.of(team2));

        // when: 2팀을 공석으로
        service.assignDepartmentLead(99L, 12L, null, false);

        // then: 2팀 공석, 김인사는 인사관리자로 남고 소속은 최상위 연구소
        assertThat(team2.getLead()).isNull();
        assertThat(hrLead.getRoles()).containsExactly(Role.HR_ADMIN);
        assertThat(hrLead.getDepartment()).isSameAs(lab);
    }

    // 교체로 맡은 부서를 모두 잃은 인사관리자도 같다(사원이면 그 부서에 남지만 인사관리자는 회사 소속).
    @Test
    @DisplayName("교체로 맡은 부서를 모두 잃은 인사관리자는 소속이 최상위 부서로 간다")
    void hrAdminLosingAllLedDepartmentsMovesToTop() {
        // given: 인사관리자 겸 2팀 팀장, 1팀 사원
        Employee hrLead = employee(6L, "김인사", team2, Role.TEAM_LEAD);
        hrLead.changeCompanyRoles(java.util.List.of(Role.HR_ADMIN), lab);
        Employee staff = employee(2L, "박사원", team1, Role.EMPLOYEE);
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(employees.findById(2L)).thenReturn(Optional.of(staff));

        // when: 2팀 팀장을 박사원으로 교체
        service.assignDepartmentLead(99L, 12L, 2L, true);

        // then: 2팀 팀장은 박사원, 김인사는 인사관리자로 연구소 소속
        assertThat(team2.getLead()).isSameAs(staff);
        assertThat(hrLead.isTeamLead()).isFalse();
        assertThat(hrLead.getDepartment()).isSameAs(lab);
    }

    // 퇴사자는 결재를 할 수 없고, admin 은 팀장 줄을 두지 않는다(관리 전용 계정).
    @Test
    @DisplayName("퇴사자와 관리 전용 계정은 팀장으로 고를 수 없다")
    void resignedOrSystemAccountCannotBeLead() {
        // given: 퇴사자와 admin
        Employee resigned = employee(3L, "최퇴사", team1, Role.EMPLOYEE);
        ReflectionTestUtils.setField(resigned, "status", EmployeeStatus.RESIGNED);
        Employee admin = Employee.builder().email("admin").name("관리자").passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).department(lab).systemAccount(true).build();
        ReflectionTestUtils.setField(admin, "id", 4L);
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(employees.findById(3L)).thenReturn(Optional.of(resigned));
        when(employees.findById(4L)).thenReturn(Optional.of(admin));

        // when & then: 둘 다 400, 2팀은 공석 그대로
        assertThatThrownBy(() -> service.assignDepartmentLead(99L, 12L, 3L, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("퇴사한 사람은 팀장으로 지정할 수 없습니다."));
        assertThatThrownBy(() -> service.assignDepartmentLead(99L, 12L, 4L, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("관리 전용 계정은 팀장으로 지정할 수 없습니다."));
        assertThat(team2.getLead()).isNull();
    }

    // 사용자 관리에서 본인 권한을 못 바꾸는 규칙(SELF_ROLE_CHANGE_NOT_ALLOWED)을 부서 화면으로 돌아가지 못하게 한다.
    @Test
    @DisplayName("본인의 팀장 권한이 생기거나 없어지는 지정은 막는다")
    void blocksAssignmentChangingOwnLeadRole() {
        // given: 1팀 사원인 인사관리자 본인(5번), 1팀 팀장 본인(1번)
        Employee self = employee(5L, "김인사", team1, Role.HR_ADMIN);
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(departments.findById(11L)).thenReturn(Optional.of(team1));
        when(employees.findById(5L)).thenReturn(Optional.of(self));

        // when & then: 본인을 2팀 팀장으로, 본인이 맡은 유일한 1팀을 공석으로 → 둘 다 막힘
        assertThatThrownBy(() -> service.assignDepartmentLead(5L, 12L, 5L, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED));
        assertThatThrownBy(() -> service.assignDepartmentLead(1L, 11L, null, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED));
        // then: 2팀 공석, 1팀 팀장 그대로
        assertThat(team2.getLead()).isNull();
        assertThat(team1.getLead()).isSameAs(team1Lead);
    }

    // 이미 팀장인 본인이 한 팀을 더 맡는 것은 사용자 관리에서도 된다(60cde1b).
    @Test
    @DisplayName("이미 팀장인 본인은 부서를 더 맡을 수 있다")
    void existingLeadCanTakeMoreDepartmentsForSelf() {
        // given: 1팀 팀장 본인
        when(departments.findById(12L)).thenReturn(Optional.of(team2));
        when(employees.findById(1L)).thenReturn(Optional.of(team1Lead));

        // when: 본인을 2팀 팀장으로
        service.assignDepartmentLead(1L, 12L, 1L, false);

        // then: 1팀·2팀 팀장
        assertThat(team1Lead.getLedDepartments()).containsExactlyInAnyOrder(team1, team2);
    }

    // 테스트용 부서(id 고정)
    private Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 테스트용 재직 직원(id 고정). 팀장이면 그 부서 팀장 줄
    private Employee employee(Long id, String name, Department department, Role role) {
        Employee e = Employee.builder().email(name + "@company.com").name(name).passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
