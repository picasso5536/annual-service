package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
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
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.domain.RoleAssignment;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.List;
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
 * 권한 매핑(직원 | 부서 | 권한)으로 사용자 등록·수정({@link EmployeeService#create}, {@link EmployeeService#update}).
 * <p>지키는 규칙: 인사관리자 줄은 최상위 부서(MLsoft)에 둔다, 인사관리자와 팀장을 한 사람이 함께 가질 수 있다,
 * 팀장은 여러 부서를 맡고 맡은 부서 모두에 동시 소속이다, 대표 소속은 고른 부서 중 최상위에 가장 가까운 부서,
 * 여러 부서에 소속되는 것은 팀장만 된다.
 * <p>근거: docs/decisions/2026-10-23-department-role-mapping.md(2026-10-23 회사 요구·사용자 결정).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("권한 매핑으로 사용자 등록·수정")
class EmployeeServiceDepartmentRoleTest {
    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private AuditService auditService;
    @Mock private PositionRepository positions;

    private EmployeeService service;
    // 공통 준비: MLsoft › 경영지원팀, MLsoft › 연구소 › 개발팀·QA
    private Department mlsoft;
    private Department supportTeam;
    private Department lab;
    private Department devTeam;
    private Department qa;

    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(auditService,
                org.mockito.Mockito.mock(com.company.leave.notification.NotificationService.class), employees, departments), positions);
        mlsoft = department(1L, "MLsoft", null);
        supportTeam = department(2L, "경영지원팀", mlsoft);
        lab = department(3L, "연구소", mlsoft);
        devTeam = department(4L, "개발팀", lab);
        qa = department(5L, "QA", lab);
        for (Department d : List.of(mlsoft, supportTeam, lab, devTeam, qa)) {
            lenient().when(departments.findById(d.getId())).thenReturn(Optional.of(d));
        }
        lenient().when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(mlsoft));
        lenient().when(employees.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    // 회사 요구의 예: MLsoft 인사관리자이면서 경영지원팀 팀장. 소속 표시는 MLsoft(회사 전체)가 아니라 경영지원팀이다.
    @Test
    @DisplayName("인사관리자 겸 팀장은 최상위 부서의 인사관리자 줄과 맡은 부서의 팀장 줄을 갖는다")
    void hrLeadHasHrRowOnTopAndLeadRowOnLedDepartment() {
        // given: 경영지원팀을 맡는 인사관리자 겸 팀장 등록 요청
        EmployeeRequests.Create req = new EmployeeRequests.Create("hr@company.com", "정인사", List.of(2L), null, null,
                LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN, Role.TEAM_LEAD));

        // when: 등록
        EmployeeResponse saved = service.create(req);

        // then: (MLsoft, 인사관리자)·(경영지원팀, 팀장) 두 줄, 경영지원팀 부서장, 소속 표시는 경영지원팀
        assertThat(saved.roles()).containsExactly(Role.HR_ADMIN, Role.TEAM_LEAD);
        assertThat(saved.role()).isEqualTo(Role.HR_ADMIN);
        assertThat(saved.departmentName()).isEqualTo("경영지원팀");
        assertThat(supportTeam.getLead()).isNotNull();
        assertThat(supportTeam.getLead().getName()).isEqualTo("정인사");
        assertThat(roleRows(supportTeam.getLead())).containsExactlyInAnyOrder("MLsoft-HR_ADMIN", "경영지원팀-TEAM_LEAD");
    }

    // 연구소장처럼 상위 부서 사람이 아래 팀까지 맡으면, 대표 소속이 위 부서여야 본인 휴가 결재가 자기 자신이 아닌 위로 간다.
    @Test
    @DisplayName("팀장이 여러 부서를 맡으면 모두에 소속되고 대표 소속은 최상위에 가까운 부서다")
    void multiDepartmentLeadBelongsToAllWithPrimaryClosestToTop() {
        // given: 개발팀·QA·연구소 순서로 고른 팀장 등록 요청
        EmployeeRequests.Create req = new EmployeeRequests.Create("lab@company.com", "김연구", List.of(4L, 5L, 3L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.TEAM_LEAD));

        // when: 등록
        EmployeeResponse saved = service.create(req);

        // then: 대표 소속 연구소, 소속은 연구소·개발팀·QA, 세 부서의 부서장
        assertThat(saved.departmentId()).isEqualTo(3L);
        assertThat(saved.departmentIds()).containsExactly(3L, 4L, 5L);
        assertThat(saved.departmentName()).isEqualTo("연구소, 개발팀, QA");
        assertThat(List.of(lab, devTeam, qa)).allSatisfy(d -> assertThat(d.getLead().getName()).isEqualTo("김연구"));
    }

    // 여러 팀 동시 소속은 팀장만 된다(2026-10-23 사용자 확인: X팀 사원이면서 Y팀 소속인 경우는 없다).
    @Test
    @DisplayName("팀장이 아니면 부서를 두 개 고를 수 없다")
    void nonLeadCannotChooseTwoDepartments() {
        // given: 사원으로 개발팀·QA 를 고른 등록 요청
        EmployeeRequests.Create req = new EmployeeRequests.Create("emp@company.com", "박사원", List.of(4L, 5L),
                null, null, LocalDate.of(2024, 1, 1), List.of());

        // when & then: 400 INVALID_INPUT, 안내 문구
        assertThatThrownBy(() -> service.create(req)).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
            assertThat(ex.getMessage()).contains("소속 부서는 하나만");
        });
    }

    // 팀장 줄은 부서마다 있어야 하므로, 맡을 부서 없이 팀장 권한만 주는 것은 막는다(예전 "부서 없는 팀장 역할자"가 생기지 않게).
    @Test
    @DisplayName("팀장은 맡을 부서가 있어야 한다")
    void leadRequiresLedDepartment() {
        // given: 부서 없이 팀장 등록 요청
        EmployeeRequests.Create req = new EmployeeRequests.Create("lead@company.com", "이팀장", List.of(),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.TEAM_LEAD));

        // when & then: 400 INVALID_INPUT
        assertThatThrownBy(() -> service.create(req)).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getMessage()).isEqualTo("팀장이 맡을 부서를 하나 이상 골라 주세요."));
    }

    // 인사관리자를 내려도 팀장 줄은 남아야 한다(두 권한은 따로 붙고 따로 떨어진다).
    @Test
    @DisplayName("인사관리자만 빼면 팀장 줄은 그대로 남는다")
    void removingOnlyHrKeepsLeadRows() {
        // given: 경영지원팀 팀장 겸 인사관리자
        Employee jungHr = Employee.builder().email("hr@company.com").name("정인사").passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(supportTeam).build();
        ReflectionTestUtils.setField(jungHr, "id", 30L);
        jungHr.changeCompanyRoles(List.of(Role.HR_ADMIN), mlsoft);
        supportTeam.assignLead(jungHr);
        when(employees.findById(30L)).thenReturn(Optional.of(jungHr));

        // when: 팀장만 남기는 수정
        service.update(99L, 30L, new EmployeeRequests.Update("hr@company.com", "정인사", List.of(2L), null, null,
                LocalDate.of(2024, 1, 1), List.of(Role.TEAM_LEAD)));

        // then: 팀장 하나, 경영지원팀 부서장 그대로
        assertThat(jungHr.getRoles()).containsExactly(Role.TEAM_LEAD);
        assertThat(supportTeam.getLead()).isSameAs(jungHr);
    }

    /** 이 직원의 권한 줄을 "부서-권한"으로. */
    private static List<String> roleRows(Employee e) {
        return e.getRoleAssignments().stream()
                .map((RoleAssignment r) -> r.getDepartment().getName() + "-" + r.getRole()).toList();
    }

    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
