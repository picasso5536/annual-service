package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 권한 제한")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeServiceRoleTest {
    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private com.company.leave.audit.AuditService auditService;

    private EmployeeService service;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private Employee hr;

    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, encoder, events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(departments, employees, auditService));
        hr = employee(11L, false, Role.HR_ADMIN);
        UserPrincipal principal = UserPrincipal.from(hr);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 시스템_관리자_권한으로는_직원을_만들_수_없다() {
        EmployeeRequests.Create req = new EmployeeRequests.Create("new@company.com", "신입", null, null, null,
                LocalDate.of(2024, 1, 1), Role.SYSTEM_ADMIN);
        expectError(() -> service.create(req), ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        verify(employees, never()).save(any());
        verify(employees, never()).lockForUserCreation();
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void 다른_직원에게_시스템_관리자_권한을_줄_수_없고_정보도_바뀌지_않는다() {
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        expectError(() -> service.update(hr.getId(), 20L, update(Role.SYSTEM_ADMIN)),
                ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        assertThat(target.getEmail()).isEqualTo("user20@company.com");
        assertThat(target.getRole()).isEqualTo(Role.EMPLOYEE);
    }

    @Test
    void 인사관리자는_자신에게_시스템_관리자_권한을_줄_수_없다() {
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));
        expectError(() -> service.update(hr.getId(), hr.getId(), update(Role.SYSTEM_ADMIN)),
                ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);
    }

    @Test
    void 관리_전용_계정은_직원_수정으로_권한을_바꿀_수_없다() {
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        when(employees.findById(1L)).thenReturn(Optional.of(admin));
        for (Role role : java.util.List.of(Role.HR_ADMIN, Role.TEAM_LEAD, Role.EMPLOYEE)) {
            expectError(() -> service.update(hr.getId(), 1L, update(role)), ErrorCode.SYSTEM_ACCOUNT_ROLE_IMMUTABLE);
        }
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    @Test
    void 관리_전용_계정은_아이디와_권한은_그대로_두고_이름_입사일을_고칠_수_있다() {
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        String loginId = admin.getEmail();
        when(employees.findById(1L)).thenReturn(Optional.of(admin));

        service.update(hr.getId(), 1L, new EmployeeRequests.Update(null, "시스템관리자(테스트)", null, null, null,
                LocalDate.of(2023, 10, 6), null));
        service.update(hr.getId(), 1L, new EmployeeRequests.Update(null, "시스템관리자", null, null, null,
                LocalDate.of(2023, 10, 6), Role.SYSTEM_ADMIN));

        assertThat(admin.getName()).isEqualTo("시스템관리자");
        assertThat(admin.getHireDate()).isEqualTo(LocalDate.of(2023, 10, 6));
        assertThat(admin.getEmail()).isEqualTo(loginId);
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    @Test
    void 일반_직원은_이메일을_비우면_고칠_수_없다() {
        Employee user = employee(2L, false, Role.EMPLOYEE);
        when(employees.findById(2L)).thenReturn(Optional.of(user));

        expectError(() -> service.update(hr.getId(), 2L, new EmployeeRequests.Update(" ", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), Role.EMPLOYEE)), ErrorCode.INVALID_INPUT);
    }

    @Test
    void 관리_전용_계정도_자기_비밀번호는_바꿀_수_있다() {
        Employee admin = employee(1L, true, Role.SYSTEM_ADMIN);
        admin.setTemporaryPassword(encoder.encode("old-password"));
        when(employees.findById(1L)).thenReturn(Optional.of(admin));
        service.changeMyPassword(1L, "old-password", "new-password");
        assertThat(encoder.matches("new-password", admin.getPasswordHash())).isTrue();
        assertThat(admin.isPasswordChangeRequired()).isFalse();
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    @Test
    void 일반_권한은_하나로_바꿀_수_있다() {
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        service.update(hr.getId(), 20L, update(Role.HR_ADMIN));
        assertThat(target.getRole()).isEqualTo(Role.HR_ADMIN);
    }

    @Test
    void 인사관리자는_본인의_권한을_바꿀_수_없지만_다른_정보는_고칠_수_있다() {
        when(employees.findById(hr.getId())).thenReturn(Optional.of(hr));

        for (Role lower : java.util.List.of(Role.TEAM_LEAD, Role.EMPLOYEE)) {
            expectError(() -> service.update(hr.getId(), hr.getId(), update(lower)), ErrorCode.SELF_ROLE_CHANGE_NOT_ALLOWED);
        }
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);

        service.update(hr.getId(), hr.getId(), update(Role.HR_ADMIN));
        assertThat(hr.getName()).isEqualTo("수정");
        assertThat(hr.getRole()).isEqualTo(Role.HR_ADMIN);
    }

    @Test
    void 이메일을_바꾸면_아직_쓰지_않은_재설정_링크를_무효로_한다() {
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));

        service.update(hr.getId(), 20L, update(Role.EMPLOYEE));

        assertThat(target.getEmail()).isEqualTo("changed@company.com");
        verify(resets).revokeUnused(20L);
    }

    @Test
    void 이메일이_그대로면_재설정_링크는_그대로_둔다() {
        Employee target = employee(20L, false, Role.EMPLOYEE);
        when(employees.findById(20L)).thenReturn(Optional.of(target));

        service.update(hr.getId(), 20L, new EmployeeRequests.Update("user20@company.com", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), Role.EMPLOYEE));

        verify(resets, never()).revokeUnused(any());
    }

    @Test
    void 권한을_비우면_사원이다() {
        Employee target = employee(20L, false, Role.TEAM_LEAD);
        when(employees.findById(20L)).thenReturn(Optional.of(target));
        service.update(hr.getId(), 20L, update(null));
        assertThat(target.getRole()).isEqualTo(Role.EMPLOYEE);
    }

    @Test
    void 전사_결재자는_재직_중인_인사관리자와_시스템_관리자다() {
        when(employees.findIdsByAnyRoleAndStatus(Set.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN),
                com.company.leave.employee.domain.EmployeeStatus.ACTIVE)).thenReturn(java.util.List.of(1L, 11L));
        assertThat(service.activeAdminIds()).containsExactly(1L, 11L);
        verify(employees).findIdsByAnyRoleAndStatus(Set.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN),
                com.company.leave.employee.domain.EmployeeStatus.ACTIVE);
    }

    private EmployeeRequests.Update update(Role role) {
        return new EmployeeRequests.Update("changed@company.com", "수정", null, null, null,
                LocalDate.of(2024, 1, 1), role);
    }

    private Employee employee(Long id, boolean system, Role role) {
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).systemAccount(system).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private void expectError(Runnable operation, ErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BusinessException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(code);
            assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
        });
    }
}
