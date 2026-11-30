package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.company.leave.position.PositionRepository;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 등록·수정의 권한 제한({@link EmployeeService#create}, {@link EmployeeService#update}).
 * <p>지키는 규칙: 권한은 직원 | 부서 | 권한 줄로 저장하고 줄이 없으면 사원, 인사관리자 줄은 최상위 부서에 둔다,
 * 시스템 관리자 권한은 관리 전용 계정(admin)에만 있고 누구에게도 줄 수 없다, admin 의 아이디·권한은 바꿀 수 없다,
 * 인사관리자는 본인의 인사관리자 권한을 뺄 수 없지만 팀장 권한·맡을 부서는 바꿀 수 있다, 시스템 관리자 계정은 시스템 관리자만
 * 고친다(2026-11-23 UI 테스트 피드백), 이메일을 바꾸면 쓰지 않은 재설정 링크는 무효.
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안), docs/decisions/2026-10-23-department-role-mapping.md,
 * 오류 분석 BUG-L13(이메일 변경 시 재설정 링크 무효, docs/developer/developer-reference.html 6-4장).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 권한 제한")
class EmployeeServiceRoleTest {
    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private com.company.leave.audit.AuditService auditService;
    @Mock private PositionRepository positions;

    private EmployeeService service;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private Employee hr;

    /** 인사관리자(id 11)로 로그인한 상태를 만들고, 실제 부서장 지정과 비밀번호 해시로 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, encoder, events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new TeamLeadAssigner(auditService,
                org.mockito.Mockito.mock(com.company.leave.notification.NotificationService.class), employees, departments), positions);
        hr = employee(11L, false, Role.HR_ADMIN);
        loginAs(hr);
    }

    /** 이 사람으로 로그인한 상태로 바꾼다. */
    private static void loginAs(Employee actor) {
        UserPrincipal principal = UserPrincipal.from(actor);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 다른 테스트에 로그인 상태가 남지 않게 지운다. */
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 인사관리자가 시스템 관리자 계정을 하나 더 만들어 자기 권한을 넘어서지 못하게 한다. 잠금·저장·메일 전에 막아야 한다.
    @Test
    @DisplayName("시스템 관리자 권한으로는 직원을 만들 수 없다")
    void cannotCreateEmployeeWithSystemAdminRole() {
        // given: 시스템 관리자 권한으로 등록 요청
        EmployeeRequests.Create req = new EmployeeRequests.Create("new@company.com", "신입", null, null, null,
                LocalDate.of(2024, 1, 1), List.of(Role.SYSTEM_ADMIN));
        // when & then: 400 SYSTEM_ADMIN_ROLE_RESTRICTED, 잠금·저장·이벤트 모두 없음
        expectError(() -> service.create(req), ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        verify(employees, never()).save(any());
        verify(employees, never()).lockForUserCreation();
        verify(events, never()).publishEvent(any(Object.class));
    }

    // 거부만 하고 이메일 등 다른 칸은 먼저 바뀌어 버리면 반쪽 수정이 된다. 검사는 어떤 변경보다 먼저여야 한다.
    @Test
    @DisplayName("다른 직원에게 시스템 관리자 권한을 줄 수 없고 정보도 바뀌지 않는다")
    void cannotGrantSystemAdminToOtherAndNothingChanges() {
        // given: 사원 한 명
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        // when & then: 이메일과 함께 시스템 관리자 권한으로 수정 → 400, 이메일·권한 모두 그대로
        expectError(() -> service.update(hr.getId(), 20L, update(Role.SYSTEM_ADMIN)),
                ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        assertThat(target.getEmail()).isEqualTo("user20@company.com");
        assertThat(target.getRole()).isEqualTo(Role.EMPLOYEE);
    }

    // 인사관리자가 자기 권한을 시스템 관리자로 올리는 길을 막는다. 본인 권한 변경 금지보다 먼저 이 제한으로 거부된다.
    @Test
    @DisplayName("인사관리자는 자신에게 시스템 관리자 권한을 줄 수 없다")
    void hrAdminCannotGrantSelfSystemAdmin() {
        // given: 로그인한 인사관리자 본인
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));
        // when & then: 본인을 시스템 관리자로 수정 → SYSTEM_ADMIN_ROLE_RESTRICTED, 권한 그대로
        expectError(() -> service.update(hr.getId(), hr.getId(), update(Role.SYSTEM_ADMIN)),
                ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);
    }

    // admin 의 권한이 낮아지면 시스템 관리자가 아무도 없게 된다. 본인(시스템 관리자)이 고쳐도 어느 아래 권한으로도 바꿀 수 없어야 한다.
    @Test
    @DisplayName("관리 전용 계정은 직원 수정으로 권한을 바꿀 수 없다")
    void systemAccountRoleCannotChangeViaEmployeeUpdate() {
        // given: 관리 전용 계정 본인으로 로그인
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        loginAs(admin);
        when(employees.findById(1L)).thenReturn(Optional.of(admin));
        // when & then: 인사관리자·팀장·사원 어느 것으로 바꿔도 SYSTEM_ACCOUNT_ROLE_IMMUTABLE, 권한 그대로
        for (Role role : java.util.List.of(Role.HR_ADMIN, Role.TEAM_LEAD, Role.EMPLOYEE)) {
            expectError(() -> service.update(1L, 1L, update(role)), ErrorCode.SYSTEM_ACCOUNT_ROLE_IMMUTABLE);
        }
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    // admin 수정 요청에 이메일·권한이 비어 오든 지금 값 그대로 오든, 오류 없이 나머지 칸만 고쳐져야 한다.
    // 시스템 관리자 계정은 시스템 관리자만 고치므로 본인으로 로그인해 고친다.
    @Test
    @DisplayName("관리 전용 계정은 아이디와 권한은 그대로 두고 이름 입사일을 고칠 수 있다")
    void systemAccountCanUpdateNameAndHireDateKeepingIdAndRole() {
        // given: 관리 전용 계정 본인으로 로그인
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        loginAs(admin);
        String loginId = admin.getEmail();
        when(employees.findById(1L)).thenReturn(Optional.of(admin));

        // when: 이메일·권한을 비운 수정, 이어서 권한을 지금 값 그대로 보낸 수정
        service.update(1L, 1L, new EmployeeRequests.Update(null, "시스템관리자(테스트)", null, null, null,
                LocalDate.of(2023, 10, 6), null));
        service.update(1L, 1L, new EmployeeRequests.Update(null, "시스템관리자", null, null, null,
                LocalDate.of(2023, 10, 6), List.of(Role.SYSTEM_ADMIN)));

        // then: 이름·입사일만 바뀌고 아이디·권한은 그대로
        assertThat(admin.getName()).isEqualTo("시스템관리자");
        assertThat(admin.getHireDate()).isEqualTo(LocalDate.of(2023, 10, 6));
        assertThat(admin.getEmail()).isEqualTo(loginId);
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    // 이메일을 비워도 되는 것은 admin 뿐이다. 직원 이메일은 로그인 아이디라 비면 로그인할 수 없다.
    @Test
    @DisplayName("일반 직원은 이메일을 비우면 고칠 수 없다")
    void regularEmployeeCannotBeUpdatedWithBlankEmail() {
        // given: 사원 한 명
        Employee user = employee(2L, false, Role.EMPLOYEE);
        when(employees.findById(2L)).thenReturn(Optional.of(user));

        // when & then: 공백 이메일로 수정 → 400 INVALID_INPUT
        expectError(() -> service.update(hr.getId(), 2L, new EmployeeRequests.Update(" ", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), List.of())), ErrorCode.INVALID_INPUT);
    }

    // 2026-10-26 사용자 테스트: 하위 부서 사람을 인사관리자로 지정하면 소속이 하위 부서에 그대로 남았다.
    // 인사관리자는 회사 전체 소속이므로 팀장을 겸하지 않으면 요청에 고른 부서가 있어도 최상위 부서다.
    // 제한이 너무 넓어 정상적인 권한 변경까지 막지 않는지도 본다: 인사관리자는 계층상 팀장 권한을 포함하지만 회사 전체
    // 권한이라 최상위 부서에 줄을 두므로, 팀장이 있는 부서의 직원도 인사관리자가 될 수 있다(고른 부서는 쓰지 않는다).
    @Test
    @DisplayName("팀장을 겸하지 않는 인사관리자는 고른 부서와 상관없이 최상위 부서 소속이고 그 줄도 최상위 부서에 둔다")
    void hrAdminWithoutLeadBelongsToTopDepartmentRegardlessOfChoice() {
        // given: 하위 부서 사원, 최상위 부서 MLsoft
        Employee target = employee(20L, false, Role.EMPLOYEE);
        Department rootDept = department(1L, "MLsoft");
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(rootDept));

        // when: 하위 부서(5번)를 고른 채 인사관리자로 수정
        service.update(hr.getId(), 20L, new EmployeeRequests.Update("user20@company.com", "수정", List.of(5L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN)));

        // then: 권한은 인사관리자 하나이고 그 줄의 부서와 소속 모두 MLsoft(고른 하위 부서는 쓰지 않음)
        assertThat(target.getRoles()).containsExactly(Role.HR_ADMIN);
        assertThat(target.getRoleAssignments()).singleElement()
                .satisfies(r -> assertThat(r.getDepartment()).isSameAs(rootDept));
        assertThat(target.getDepartment()).isSameAs(rootDept);
        assertThat(target.getMemberDepartments()).containsExactly(rootDept);
    }

    // 팀장을 겸하면 맡은 팀이 소속이다(2026-10-23 사용자 결정: 표시는 경영지원팀).
    @Test
    @DisplayName("팀장을 겸한 인사관리자는 맡은 팀이 소속이다")
    void hrAdminWhoLeadsBelongsToLedTeams() {
        // given: 사원, 팀장 없는 경영지원팀(2번)
        Employee target = employee(20L, false, Role.EMPLOYEE);
        Department supportTeam = department(2L, "경영지원팀");
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        when(departments.findById(2L)).thenReturn(Optional.of(supportTeam));
        when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(department(1L, "MLsoft")));

        // when: 인사관리자 + 경영지원팀 팀장으로 수정
        service.update(hr.getId(), 20L, new EmployeeRequests.Update("user20@company.com", "수정", List.of(2L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN, Role.TEAM_LEAD)));

        // then: 소속·맡은 부서 모두 경영지원팀
        assertThat(target.getDepartment()).isSameAs(supportTeam);
        assertThat(target.getLedDepartments()).containsExactly(supportTeam);
    }

    // 2026-11-23 UI 테스트 피드백: 인사관리자는 회사 전체 소속이라, 팀 소속을 정하려면 본인에게 팀장 권한을 줘 맡을 팀을 골라야 한다.
    // 예전에는 본인 권한 전체를 막아 다른 관리자에게 부탁해야 했다. 막는 것은 인사관리자 권한을 빼는 것뿐이다.
    @Test
    @DisplayName("인사관리자는 본인에게 팀장 권한을 주고 뺄 수 있다")
    void hrAdminCanGrantAndRemoveOwnTeamLead() {
        // given: 로그인한 인사관리자 본인, 최상위 부서 MLsoft 아래 팀장 없는 1팀(2번)
        Department rootDept = department(1L, "MLsoft");
        Department team1 = new Department("1팀", rootDept, 0);
        ReflectionTestUtils.setField(team1, "id", 2L);
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));
        when(departments.findById(2L)).thenReturn(Optional.of(team1));
        lenient().when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(rootDept));

        // when: 본인을 인사관리자 + 1팀 팀장으로 수정
        service.update(hr.getId(), hr.getId(), new EmployeeRequests.Update("user11@company.com", "수정", List.of(2L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN, Role.TEAM_LEAD)));
        // then: 1팀 팀장이 되고 소속도 1팀, 인사관리자 권한은 그대로
        assertThat(hr.getRoles()).containsExactlyInAnyOrder(Role.HR_ADMIN, Role.TEAM_LEAD);
        assertThat(hr.getLedDepartments()).containsExactly(team1);
        assertThat(hr.getDepartment()).isSameAs(team1);

        // when: 다시 인사관리자만으로 수정(팀장 권한 빼기)
        service.update(hr.getId(), hr.getId(), new EmployeeRequests.Update("user11@company.com", "수정", List.of(2L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN)));
        // then: 팀장 권한만 빠지고 소속은 회사 전체(최상위 부서)
        assertThat(hr.getRoles()).containsExactly(Role.HR_ADMIN);
        assertThat(team1.getLead()).isNull();
        assertThat(hr.getDepartment()).isSameAs(rootDept);
    }

    // 2026-11-23 UI 테스트 피드백: 인사관리자가 시스템 관리자 계정의 이름·부서·연락처를 바꾸거나 재설정 메일을 보낼 수 있었다.
    // 시스템 관리자는 인사관리자보다 높은 권한이라 그 계정은 시스템 관리자만 고친다. 403 이고 아무것도 바뀌지 않아야 한다.
    @Test
    @DisplayName("인사관리자는 시스템 관리자 계정을 고치거나 재설정 메일을 보낼 수 없다")
    void hrAdminCannotEditSystemAccount() {
        // given: 관리 전용 계정(시스템 관리자), 로그인한 사람은 인사관리자
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        when(employees.findById(1L)).thenReturn(Optional.of(admin));

        // when & then: 이름 수정과 재설정 메일 모두 403 SYSTEM_ACCOUNT_EDIT_FORBIDDEN
        assertThatThrownBy(() -> service.update(hr.getId(), 1L, new EmployeeRequests.Update(null, "바꾼이름", null,
                null, null, LocalDate.of(2023, 10, 6), null)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SYSTEM_ACCOUNT_EDIT_FORBIDDEN);
                    assertThat(ex.getErrorCode().status().value()).isEqualTo(403);
                    assertThat(ex.getMessage()).isEqualTo("시스템 관리자 계정은 시스템 관리자만 수정할 수 있습니다.");
                });
        assertThatThrownBy(() -> service.sendPasswordResetMail(1L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SYSTEM_ACCOUNT_EDIT_FORBIDDEN));
        // then: 이름 그대로, 재설정 링크 없음
        assertThat(admin.getName()).isEqualTo("직원");
        verify(resets, never()).issue(any());
    }

    // 실수로 자기 관리 권한을 잃지 않게 한다(정책 14장). 같은 권한을 그대로 보내는 일반 수정은 막으면 안 된다.
    @Test
    @DisplayName("인사관리자는 본인의 인사관리자 권한을 뺄 수 없지만 다른 정보는 고칠 수 있다")
    void hrAdminCannotChangeOwnRoleButCanUpdateOtherInfo() {
        // given: 로그인한 인사관리자 본인(팀장 겸직 아님 → 소속은 최상위 부서)
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));
        when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(department(1L, "MLsoft")));

        // when & then: 인사관리자를 빼고 팀장·사원으로 낮추면 SELF_ROLE_CHANGE_NOT_ALLOWED, 권한 그대로
        for (Role lower : java.util.List.of(Role.TEAM_LEAD, Role.EMPLOYEE)) {
            expectError(() -> service.update(hr.getId(), hr.getId(), update(lower)), ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED);
        }
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);

        // when: 같은 권한으로 이름 등만 수정
        service.update(hr.getId(), hr.getId(), update(Role.HR_ADMIN));
        // then: 이름은 바뀌고 권한은 그대로
        assertThat(hr.getName()).isEqualTo("수정");
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);
    }

    // 2026-10-26 사용자 요청: 인사관리자 겸 팀장이 자기 맡을 부서를 바꾼다.
    // 화면이 본인의 맡을 부서 체크까지 잠가서 바꿀 길이 없었다. 서버는 인사관리자 권한이 그대로인지만 본다.
    @Test
    @DisplayName("팀장을 겸한 인사관리자는 본인의 맡을 부서를 바꿀 수 있다")
    void hrAdminWhoLeadsCanChangeOwnLedDepartments() {
        // given: 인사관리자 본인이 1팀 팀장을 겸한다. 2팀은 팀장 없음
        Department team1 = department(2L, "1팀");
        Department team2 = department(3L, "2팀");
        team1.assignLead(hr);
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));
        lenient().when(departments.findById(2L)).thenReturn(Optional.of(team1));
        when(departments.findById(3L)).thenReturn(Optional.of(team2));
        lenient().when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(department(1L, "MLsoft")));

        // when: 같은 권한(인사관리자 + 팀장)으로 맡을 부서만 2팀으로
        service.update(hr.getId(), hr.getId(), new EmployeeRequests.Update("changed@company.com", "수정", List.of(3L),
                null, null, LocalDate.of(2024, 1, 1), List.of(Role.HR_ADMIN, Role.TEAM_LEAD)));

        // then: 맡은 부서는 2팀만, 권한은 그대로(인사관리자 + 팀장)
        assertThat(hr.getLedDepartments()).extracting(Department::getName).containsExactly("2팀");
        assertThat(hr.getRoles()).containsExactlyInAnyOrder(Role.HR_ADMIN, Role.TEAM_LEAD);
    }

    // 오류 분석 BUG-L13: 예전 주소로 간 링크가 30분 동안 살아 있으면, 그 주소를 가진 다른 사람이 비밀번호를 바꿀 수 있었다.
    @Test
    @DisplayName("이메일을 바꾸면 아직 쓰지 않은 재설정 링크를 무효로 한다")
    void changingEmailInvalidatesUnusedResetLinks() {
        // given: user20@company.com 사원
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));

        // when: changed@company.com 으로 수정
        service.update(hr.getId(), 20L, update(Role.EMPLOYEE));

        // then: 이메일이 바뀌고 쓰지 않은 재설정 링크를 지운다
        assertThat(target.getEmail()).isEqualTo("changed@company.com");
        verify(resets).revokeUnused(20L);
    }

    // 이름만 고쳐도 링크가 지워지면, 재설정 메일을 받은 직원이 그 사이 관리자 수정 한 번에 링크를 잃는다.
    @Test
    @DisplayName("이메일이 그대로면 재설정 링크는 그대로 둔다")
    void keepsResetLinksWhenEmailUnchanged() {
        // given: user20@company.com 사원
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));

        // when: 같은 이메일로 이름만 수정
        service.update(hr.getId(), 20L, new EmployeeRequests.Update("user20@company.com", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), List.of()));

        // then: 링크 무효화를 부르지 않는다
        verify(resets, never()).revokeUnused(any());
    }

    // 권한이 없는 직원이 생기면 어떤 화면도 쓸 수 없다. 비우면 가장 낮은 사원으로 보고, 맡던 팀장 자리도 비운다.
    @Test
    @DisplayName("권한을 비우면 사원이다")
    void emptyRolesMeansEmployee() {
        // given: 개발팀 팀장 한 명
        Department devTeam = department(3L, "개발팀");
        Employee target = Employee.builder().email("user20@company.com").name("직원").passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).department(devTeam).role(Role.TEAM_LEAD).build();
        ReflectionTestUtils.setField(target, "id", 20L);
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        when(departments.findById(3L)).thenReturn(Optional.of(devTeam));
        // when: 개발팀 소속 그대로 권한을 비워 수정
        service.update(hr.getId(), 20L, new EmployeeRequests.Update("changed@company.com", "수정", List.of(3L), null,
                null, LocalDate.of(2024, 1, 1), null));
        // then: 사원이고 개발팀 팀장 자리는 비었다
        assertThat(target.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(devTeam.getLead()).isNull();
    }

    // 결재할 팀장이 위로 끝까지 없으면 결재 요청은 인사관리자 전원에게 간다(정책 6장). 시스템 관리자도 HR 과 같은 결재자다.
    @Test
    @DisplayName("전사 결재자는 재직 중인 인사관리자와 시스템 관리자다")
    void companyApproversAreActiveHrAndSystemAdmins() {
        // given: 재직 중인 인사관리자·시스템 관리자 조회 결과 1, 11
        // when & then: 그대로 돌려주고, 조회 조건이 두 권한과 재직 상태다
        when(employees.findIdsByAnyRoleAndStatus(Set.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN),
                com.company.leave.employee.domain.EmployeeStatus.ACTIVE)).thenReturn(java.util.List.of(1L, 11L));
        assertThat(service.activeAdminIds()).containsExactly(1L, 11L);
        verify(employees).findIdsByAnyRoleAndStatus(Set.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN),
                com.company.leave.employee.domain.EmployeeStatus.ACTIVE);
    }

    /** 이메일을 changed@company.com, 이름을 "수정"으로 바꾸고 권한만 고르는 수정 요청(사원·null 이면 권한 없음). */
    private EmployeeRequests.Update update(Role role) {
        return new EmployeeRequests.Update("changed@company.com", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), role == null || role == Role.EMPLOYEE ? List.of() : List.of(role));
    }

    /** id 를 붙인 최상위 부서. */
    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** user{id}@company.com 직원. system 이 true 면 관리 전용 계정. */
    private Employee employee(Long id, boolean system, Role role) {
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).systemAccount(system).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    /** 주어진 오류 코드로 실패하고, 그 코드가 400(사용자가 고칠 입력 오류)인지 확인한다. */
    private void expectError(Runnable operation, ErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(code);
            assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
        });
    }
}
