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
import java.util.List;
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
 * <p>지키는 규칙: 이미 부서장이 있는 부서를 맡게 하는 등록·수정은 409 DEPARTMENT_LEAD_EXISTS. 그 부서 팀장 본인의 다른 정보
 * 수정과 인사관리자 지정은 막지 않는다. 퇴사한 팀장은 팀장 자리를 비우고 나가므로 재입사해도 팀장이 둘이 되지 않는다.
 * <p>근거: 2026-10-22 1차 기능 테스트 B2(같은 부서에 팀장을 여러 명 둘 수 있었고, 먼저 등록된 사람만 부서장이 되었다),
 * docs/decisions/2026-10-23-department-role-mapping.md(매핑 테이블에서도 한 부서에 팀장 한 명), docs/policy/policy-overview.md 14장.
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
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(auditService,
                org.mockito.Mockito.mock(com.company.leave.notification.NotificationService.class), employees));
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
        EmployeeRequests.Create req = new EmployeeRequests.Create("new@company.com", "신입팀장", List.of(3L), null, null,
                LocalDate.of(2024, 1, 1), List.of(Role.TEAM_LEAD));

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

    // 맡은 부서를 바꾸거나 하나 더 맡게 해도 그 부서에 팀장이 둘이 된다. 하나라도 걸리면 아무것도 바꾸지 않는다.
    @Test
    void 팀장에게_부서장이_있는_다른_부서를_맡길_수_없고_맡던_부서도_그대로다() {
        // given: 디자인팀 팀장
        Employee 디자인팀장 = 직원(5L, "오디자인", 디자인팀, Role.TEAM_LEAD);
        when(employees.findById(5L)).thenReturn(Optional.of(디자인팀장));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));
        when(departments.findById(4L)).thenReturn(Optional.of(디자인팀));

        // when & then: 디자인팀에 개발팀까지 맡기는 수정 → 409, 디자인팀 팀장 그대로이고 개발팀 팀장도 그대로
        expectLeadExists(() -> service.update(99L, 5L, 수정("오디자인", List.of(4L, 3L), Role.TEAM_LEAD)));
        assertThat(디자인팀.getLead()).isSameAs(디자인팀장);
        assertThat(개발팀.getLead()).isSameAs(개발팀장);
    }

    // 막는 것은 "다른 사람이 팀장인 부서를 맡게 하는 것"뿐이다. 그 부서 팀장 본인은 연락처 같은 정보를 고칠 수 있어야 한다.
    @Test
    void 그_부서의_팀장_본인은_다른_정보를_고칠_수_있다() {
        // given: 개발팀 팀장
        when(employees.findById(1L)).thenReturn(Optional.of(개발팀장));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when: 같은 부서·권한 그대로 이름만 고친다
        service.update(99L, 1L, 수정("이개발(수정)", 3L, Role.TEAM_LEAD));

        // then: 저장되고 부서장은 그대로 이개발
        assertThat(개발팀장.getName()).isEqualTo("이개발(수정)");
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

    // 인사관리자는 계층상 팀장 권한을 포함하지만 회사 전체 권한이라 최상위 부서에 줄을 둔다. 팀장이 있는 부서의 직원도 될 수 있고,
    // 팀장을 겸하지 않으면 소속이 최상위 부서로 옮긴다(2026-10-26).
    @Test
    void 부서장이_있는_부서의_직원도_인사관리자로는_바꿀_수_있다() {
        // given: 개발팀 사원, 최상위 부서 MLsoft
        Employee 사원 = 직원(8L, "김인사", 개발팀, Role.EMPLOYEE);
        Department 회사 = 부서(1L, "MLsoft");
        when(employees.findById(8L)).thenReturn(Optional.of(사원));
        when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(회사));

        // when: 인사관리자로 수정
        service.update(99L, 8L, 수정("김인사", 3L, Role.HR_ADMIN));

        // then: 바뀌고, 소속은 MLsoft, 개발팀 부서장은 그대로 이개발
        assertThat(사원.getRole()).isEqualTo(Role.HR_ADMIN);
        assertThat(사원.getDepartment()).isSameAs(회사);
        assertThat(개발팀.getLead()).isSameAs(개발팀장);
    }

    // 2026-10-26 사용자 결정: 화면이 "개발팀 팀장이 이개발 → 박사원님으로 교체됩니다"를 확인받고 replaceLeads 로 보내면
    // 한 번에 교체한다. 플래그 없는 요청(엑셀 등록 등)은 위 테스트처럼 그대로 막힌다.
    @Test
    void 교체를_확인받은_수정은_기존_팀장과_교체한다() {
        // given: 개발팀 사원 박사원(개발팀 팀장은 이개발)
        Employee 사원 = 직원(2L, "박사원", 개발팀, Role.EMPLOYEE);
        when(employees.findById(2L)).thenReturn(Optional.of(사원));
        when(departments.findById(3L)).thenReturn(Optional.of(개발팀));

        // when: 팀장 + 개발팀, 교체 확인
        service.update(99L, 2L, new EmployeeRequests.Update("same@company.com", "박사원", List.of(3L), null, null,
                LocalDate.of(2024, 1, 1), List.of(Role.TEAM_LEAD), true));

        // then: 개발팀 팀장은 박사원, 이개발은 사원이 되고 소속은 개발팀 그대로
        assertThat(개발팀.getLead()).isSameAs(사원);
        assertThat(개발팀장.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(개발팀장.getMemberDepartmentIds()).containsExactly(3L);
    }

    // 예전에는 퇴사한 팀장이 돌아오면 팀장으로 복원돼, 그 사이 생긴 새 팀장과 둘이 될 수 있었다. 이제는 퇴사 때 자리를 비운다.
    @Test
    void 퇴사한_팀장은_팀원으로_돌아와_그_사이_생긴_팀장과_겹치지_않는다() {
        // given: 디자인팀 팀장이 퇴사하고, 그 사이 문디자인이 디자인팀 팀장이 됐다
        Employee 예전_팀장 = 직원(9L, "최예전", 디자인팀, Role.TEAM_LEAD);
        when(employees.findById(9L)).thenReturn(Optional.of(예전_팀장));
        service.resign(99L, 9L, LocalDate.of(2026, 1, 31));
        Employee 새_팀장 = 직원(10L, "문디자인", 디자인팀, Role.EMPLOYEE);
        디자인팀.assignLead(새_팀장);

        // when: 재입사
        service.reactivate(9L);

        // then: 재직으로 돌아오지만 팀장 줄은 없고, 디자인팀 팀장은 문디자인 한 명
        assertThat(예전_팀장.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
        assertThat(예전_팀장.isTeamLead()).isFalse();
        assertThat(디자인팀.getLead()).isSameAs(새_팀장);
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
        return 수정(name, List.of(departmentId), role);
    }

    // 맡을 부서가 여럿인 수정 요청(팀장)
    private EmployeeRequests.Update 수정(String name, List<Long> departmentIds, Role role) {
        return new EmployeeRequests.Update("same@company.com", name, departmentIds, null, null,
                LocalDate.of(2024, 1, 1), role == Role.EMPLOYEE ? List.of() : List.of(role));
    }

    // 테스트용 부서(id 고정)
    private Department 부서(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 테스트용 재직 직원(id 고정, 이메일은 수정 요청과 같게 둬 이메일 변경 처리가 끼지 않게). 팀장이면 그 부서 팀장 줄
    private Employee 직원(Long id, String name, Department department, Role role) {
        Employee e = Employee.builder().email("same@company.com").name(name).passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
