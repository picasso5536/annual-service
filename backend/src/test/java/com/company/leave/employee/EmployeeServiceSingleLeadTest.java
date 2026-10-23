package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 한 부서에 팀장은 한 명({@link DepartmentLeadSync#checkSingleLead}, 사용자 등록·수정·재입사).
 * <p>지키는 규칙: 이미 부서장이 있는 부서의 직원에게 팀장 권한을 새로 주거나, 팀장을 그 부서로 옮기거나, 팀장이 그 부서로
 * 재입사하면 409 DEPARTMENT_LEAD_EXISTS. 이미 그 부서 팀장이던 사람의 다른 정보 수정과 인사관리자 지정은 막지 않는다.
 * <p>근거: 2026-10-22 1차 기능 테스트 B2(같은 부서에 팀장을 여러 명 둘 수 있었고, 먼저 등록된 사람만 부서장이 되었다),
 * docs/policy/policy-overview.md 14장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("한 부서에 팀장은 한 명")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeServiceSingleLeadTest {
    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private AuditService auditService;

    private EmployeeService service;
    // 공통 준비: 부서장(팀장 1번)이 있는 개발팀(3번)과 부서장이 빈 디자인팀(4번)
    private Department 개발팀;
    private Department 디자인팀;
    private Employee 개발팀장;

    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(departments, employees, auditService));
        개발팀 = 부서(3L, "개발팀");
        디자인팀 = 부서(4L, "디자인팀");
        개발팀장 = 직원(1L, "이개발", 개발팀, Role.TEAM_LEAD);
        개발팀.assignLead(개발팀장);
    }

    // 예전에는 두 번째 팀장도 그대로 저장돼, 권한은 팀장인데 결재·팀 메뉴는 없는 사람이 생겼다.
    @Test
    void 부서장이_있는_부서에_팀장을_새로_등록할_수_없다() {
        // given: 개발팀에 팀장으로 새 직원 등록 요청
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));
        EmployeeRequests.Create req = new EmployeeRequests.Create("new@company.com", "신입팀장", 3L, null, null,
                LocalDate.of(2024, 1, 1), Role.TEAM_LEAD);

        // when & then: 이미 있는 팀장 이름과 함께 409, 저장·메일 없음
        assertThatThrownBy(() -> service.create(req)).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_LEAD_EXISTS);
            assertThat(ex.getMessage()).isEqualTo("개발팀에는 이미 팀장 이개발님이 있습니다. 한 부서에는 팀장을 한 명만 둘 수 있습니다.");
        });
        verify(employees, never()).save(any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    // 사용자 테스트에서 실제로 막아 달라고 한 경로: 같은 부서 사원의 권한을 팀장으로 올리는 수정.
    @Test
    void 부서장이_있는_부서의_사원을_팀장으로_바꿀_수_없고_정보도_그대로다() {
        // given: 개발팀 사원
        Employee 사원 = 직원(2L, "박사원", 개발팀, Role.EMPLOYEE);
        when(employees.findById(2L)).thenReturn(Optional.of(사원));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when & then: 팀장으로 수정 → 409, 이름·권한 그대로
        expectLeadExists(() -> service.update(99L, 2L, 수정("새이름", 3L, Role.TEAM_LEAD)));
        assertThat(사원.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(사원.getName()).isEqualTo("박사원");
    }

    // 권한은 그대로 두고 부서만 옮겨도 그 부서에 팀장이 둘이 된다.
    @Test
    void 팀장을_부서장이_있는_다른_부서로_옮길_수_없다() {
        // given: 디자인팀 팀장
        Employee 디자인팀장 = 직원(5L, "오디자인", 디자인팀, Role.TEAM_LEAD);
        when(employees.findById(5L)).thenReturn(Optional.of(디자인팀장));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when & then: 개발팀으로 옮기는 수정 → 409, 부서 그대로
        expectLeadExists(() -> service.update(99L, 5L, 수정("오디자인", 3L, Role.TEAM_LEAD)));
        assertThat(디자인팀장.getDepartment()).isSameAs(디자인팀);
    }

    // 막는 것은 "팀장이 새로 생기는 순간"뿐이다. 예전에 생긴 두 번째 팀장도 연락처 같은 정보는 고칠 수 있어야 한다.
    @Test
    void 이미_그_부서의_팀장이던_사람은_다른_정보를_고칠_수_있다() {
        // given: 예전에 생긴 개발팀의 두 번째 팀장
        Employee 두번째_팀장 = 직원(6L, "김둘째", 개발팀, Role.TEAM_LEAD);
        when(employees.findById(6L)).thenReturn(Optional.of(두번째_팀장));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when: 같은 부서·권한 그대로 이름만 고친다
        service.update(99L, 6L, 수정("김둘째(수정)", 3L, Role.TEAM_LEAD));

        // then: 저장되고 부서장은 그대로 이개발
        assertThat(두번째_팀장.getName()).isEqualTo("김둘째(수정)");
        assertThat(개발팀.getLead()).isSameAs(개발팀장);
    }

    // 부서장이 빈 부서라면 지금처럼 팀장으로 바꾸고 바로 부서장이 된다(막는 범위가 넓어지지 않았는지).
    @Test
    void 부서장이_빈_부서에서는_팀장으로_바꾸면_부서장이_된다() {
        // given: 부서장이 빈 디자인팀의 사원
        Employee 사원 = 직원(7L, "문디자인", 디자인팀, Role.EMPLOYEE);
        when(employees.findById(7L)).thenReturn(Optional.of(사원));
        when(departments.findById(4L)).thenReturn(Optional.of(디자인팀));

        // when: 팀장으로 수정
        service.update(99L, 7L, 수정("문디자인", 4L, Role.TEAM_LEAD));

        // then: 권한이 바뀌고 디자인팀 부서장이 된다
        assertThat(사원.getRole()).isEqualTo(Role.TEAM_LEAD);
        assertThat(디자인팀.getLead()).isSameAs(사원);
    }

    // 인사관리자는 계층상 팀장 권한을 포함하지만 인사 업무 권한이다. 팀장이 있는 부서에도 둘 수 있어야 한다.
    @Test
    void 부서장이_있는_부서의_직원도_인사관리자로는_바꿀_수_있다() {
        // given: 개발팀 사원
        Employee 사원 = 직원(8L, "김인사", 개발팀, Role.EMPLOYEE);
        when(employees.findById(8L)).thenReturn(Optional.of(사원));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when: 인사관리자로 수정
        service.update(99L, 8L, 수정("김인사", 3L, Role.HR_ADMIN));

        // then: 바뀌고, 부서장은 그대로 이개발
        assertThat(사원.getRole()).isEqualTo(Role.HR_ADMIN);
        assertThat(개발팀.getLead()).isSameAs(개발팀장);
    }

    // 퇴사한 팀장이 돌아오는 사이 그 부서에 새 팀장이 생겼으면, 복원하면 팀장이 둘이 된다.
    @Test
    void 퇴사한_팀장은_그_부서에_다른_팀장이_있으면_재입사할_수_없다() {
        // given: 개발팀에서 퇴사한 예전 팀장
        Employee 예전_팀장 = 직원(9L, "최예전", 개발팀, Role.TEAM_LEAD);
        예전_팀장.resign(LocalDate.of(2026, 1, 31));
        when(employees.findById(9L)).thenReturn(Optional.of(예전_팀장));

        // when & then: 재입사 → 409, 퇴사 상태 그대로
        expectLeadExists(() -> service.reactivate(9L));
        assertThat(예전_팀장.getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
    }

    // 409 DEPARTMENT_LEAD_EXISTS 로 거부되는지 확인한다
    private void expectLeadExists(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_LEAD_EXISTS);
            assertThat(ex.getErrorCode().status().value()).isEqualTo(409);
        });
    }

    // 이름·부서·권한만 정한 수정 요청(이메일은 그대로)
    private EmployeeRequests.Update 수정(String name, Long departmentId, Role role) {
        return new EmployeeRequests.Update("same@company.com", name, departmentId, null, null,
                LocalDate.of(2024, 1, 1), role);
    }

    // 테스트용 부서(id 고정)
    private Department 부서(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 테스트용 재직 직원(id 고정, 이메일은 수정 요청과 같게 둬 이메일 변경 처리가 끼지 않게)
    private Employee 직원(Long id, String name, Department department, Role role) {
        Employee e = Employee.builder().email("same@company.com").name(name).passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
