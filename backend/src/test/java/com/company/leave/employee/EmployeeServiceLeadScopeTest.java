package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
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
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.position.PositionRepository;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 관리의 팀장 조회 범위({@link EmployeeService#get}, {@link EmployeeService#search}): 맡은 부서(하위 포함) 소속 중
 * 그 팀장보다 위에 있는 사람은 뺀다. 휴가 결재와 같은 판단({@link LeadScope})이다.
 * <p>근거: docs/decisions/2026-10-28-security-review.md M2(연구소장이 손자 팀을 함께 맡으면 그 사이 플랫폼실장이 연구소장의
 * 상세를 봄). 조직: 연구소(연구소장) ⊃ 플랫폼실(실장) ⊃ 개발1파트(연구소장이 함께 맡음).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 조회의 팀장 범위")
class EmployeeServiceLeadScopeTest {

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private com.company.leave.audit.AuditService auditService;
    @Mock private PositionRepository positions;

    private EmployeeService service;
    private Department platformOffice;
    private Employee labHead;
    private Employee dev1PartMember;

    /** 위 조직을 만들고 플랫폼실장(103)으로 로그인한 상태로 둔다. */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, new DepartmentLeadSync(auditService,
                org.mockito.Mockito.mock(com.company.leave.notification.NotificationService.class), employees, departments), positions);
        Department lab = department(2L, null);
        platformOffice = department(3L, lab);
        Department dev1Part = department(4L, platformOffice);
        labHead = employee(102L, lab, Role.TEAM_LEAD);
        Employee officeHead = employee(103L, platformOffice, Role.TEAM_LEAD);
        dev1PartMember = employee(106L, dev1Part, Role.EMPLOYEE);
        lab.assignLead(labHead);
        dev1Part.assignLead(labHead);
        platformOffice.assignLead(officeHead);
        lenient().when(departments.findByLeadId(103L)).thenReturn(List.of(platformOffice));
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));
        lenient().when(employees.findById(102L)).thenReturn(Optional.of(labHead));
        lenient().when(employees.findById(106L)).thenReturn(Optional.of(dev1PartMember));

        UserPrincipal principal = UserPrincipal.from(officeHead);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 다른 테스트에 로그인 상태가 남지 않게 지운다. */
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // M2: 연구소장은 개발1파트 소속이라 부서만 보면 실장 범위지만, 실장보다 위라 "없는 사람"으로 처리해야 한다(범위 밖과 같은 응답).
    @Test
    @DisplayName("중간 팀장은 손자 팀을 함께 맡은 상위 팀장의 상세를 볼 수 없다")
    void midLeadCannotViewUpperLeadAlsoLeadingGrandchild() {
        // when & then: 연구소장 상세는 EMPLOYEE_NOT_FOUND
        assertThatThrownBy(() -> service.get(labHead.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    // 고친 뒤에도 맡은 손자 팀의 팀원은 그대로 보인다(빼는 범위가 넓어지지 않게).
    @Test
    @DisplayName("중간 팀장은 손자 팀 팀원의 상세를 본다")
    void midLeadViewsGrandchildTeamMember() {
        // when & then: 개발1파트원 상세는 그대로 보인다
        assertThat(service.get(dev1PartMember.getId()).id()).isEqualTo(dev1PartMember.getId());
    }

    // 목록 검색은 DB 조건으로 거른다: 허용 부서(플랫폼실·개발1파트)와 뺄 직원(연구소장)을 함께 넘겨야 한다.
    @Test
    @DisplayName("중간 팀장의 사용자 목록 조건에서 상위 팀장을 뺀다")
    void midLeadUserListExcludesUpperLead() {
        // given: 검색 결과는 비어 있다(조건만 본다)
        when(employees.search(any(), any())).thenReturn(Page.empty());
        Pageable pageable = PageRequest.of(0, 20);

        // when: 실장이 사용자 목록을 조회
        service.search(new EmployeeSearchCondition(null, null, null), pageable);

        // then: 허용 부서 3·4, 뺄 직원은 연구소장
        ArgumentCaptor<EmployeeSearchCondition> condition = ArgumentCaptor.forClass(EmployeeSearchCondition.class);
        verify(employees).search(condition.capture(), any());
        assertThat(condition.getValue().allowedDepartmentIds()).containsExactlyInAnyOrder(3L, 4L);
        assertThat(condition.getValue().excludedEmployeeIds()).containsExactly(labHead.getId());
    }

    private static Department department(Long id, Department parent) {
        Department d = new Department("부서" + id, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
