package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.notification.NotificationService;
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
 * 사용자 수정({@link EmployeeService#update})으로 퇴사자를 팀장에 지정하지 못하게 막는 규칙.
 * <p>지키는 규칙: 퇴사자는 지금 맡지 않은 부서의 팀장이 될 수 없다. 부서 수정 창의 팀장 지정과 같은 문구
 * "퇴사한 사람은 팀장으로 지정할 수 없습니다."로 막는다. 팀장 줄을 새로 만들지 않는 저장(이름만 고치기 등)은 그대로 된다.
 * <p>근거: 2026-11-23 정적 점검 L9(docs/decisions/2026-11-23-static-review.md), 부서 수정 창 쪽 규칙은
 * docs/decisions/2026-10-23-department-role-mapping.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 수정에서 퇴사자 팀장 지정 막기")
class EmployeeServiceResignedLeadTest {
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
    // 공통 준비: 연구소(10번) 아래 1팀(11번, 팀장 이일팀), 1팀 소속 퇴사자 박퇴사(20번)
    private Department team1;
    private Employee team1Lead;
    private Employee resigned;

    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets,
                new TeamLeadAssigner(auditService, notifications, employees, departments), positions);
        Department lab = department(10L, "연구소", null);
        team1 = department(11L, "1팀", lab);
        lenient().when(departments.findById(11L)).thenReturn(Optional.of(team1));

        team1Lead = Employee.builder().email("lead@company.com").name("이일팀").passwordHash("h")
                .hireDate(LocalDate.of(2020, 1, 1)).department(team1).build();
        ReflectionTestUtils.setField(team1Lead, "id", 1L);
        team1.assignLead(team1Lead);

        resigned = Employee.builder().email("gone@company.com").name("박퇴사").passwordHash("h")
                .hireDate(LocalDate.of(2021, 1, 1)).department(team1).build();
        ReflectionTestUtils.setField(resigned, "id", 20L);
        resigned.resign(LocalDate.of(2026, 10, 31));
        when(employees.findById(20L)).thenReturn(Optional.of(resigned));
    }

    // 점검 L9 재현: 교체 확인(replaceLeads)까지 보내면 지금 팀장이 밀려나고 팀원에게 "결재는 (퇴사자)님이 합니다"가 갔다.
    @Test
    @DisplayName("퇴사자에게 팀장 권한과 맡을 부서를 주는 수정은 교체 확인이 있어도 막고 지금 팀장은 그대로다")
    void rejectsLeadRoleForResignedEmployeeEvenWithReplace() {
        // given: 퇴사자 수정 창에서 팀장 권한·맡을 부서 1팀을 넣고 교체 확인까지 한 요청
        EmployeeRequests.Update req = update("박퇴사", List.of(Role.TEAM_LEAD), true);

        // when & then: 부서 수정 창과 같은 오류 코드·문구
        assertThatThrownBy(() -> service.update(99L, 20L, req)).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
            assertThat(ex.getMessage()).isEqualTo("퇴사한 사람은 팀장으로 지정할 수 없습니다.");
        });
        // then: 1팀 팀장은 이일팀 그대로, 퇴사자에게 팀장 줄이 생기지 않음
        assertThat(team1.getLead()).isSameAs(team1Lead);
        assertThat(resigned.isTeamLead()).isFalse();
    }

    // 막는 것은 팀장 자리를 새로 얻는 경우뿐이다. 퇴사자의 이름·연락처를 고치는 평소 저장까지 막으면 안 된다.
    @Test
    @DisplayName("퇴사자의 권한을 그대로 두고 이름만 고치는 수정은 된다")
    void allowsProfileEditOfResignedEmployeeWithoutLeadChange() {
        // given: 사원 권한 그대로, 이름만 바꾼 요청
        EmployeeRequests.Update req = update("박퇴사2", List.of(), false);

        // when: 수정
        service.update(99L, 20L, req);

        // then: 이름이 바뀌고 팀장 줄은 여전히 없음
        assertThat(resigned.getName()).isEqualTo("박퇴사2");
        assertThat(resigned.isTeamLead()).isFalse();
        assertThat(team1.getLead()).isSameAs(team1Lead);
    }

    private static EmployeeRequests.Update update(String name, List<Role> roles, boolean replaceLeads) {
        return new EmployeeRequests.Update("gone@company.com", name, List.of(11L), null, null,
                LocalDate.of(2021, 1, 1), roles, replaceLeads);
    }

    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
