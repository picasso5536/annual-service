package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.license.LicenseService;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 개인 설정에서 본인 정보 고치기(EmployeeService.updateMyProfile).
 * <p>지키는 규칙: 본인은 이름·연락처만 바꾼다. 직급·부서·권한은 인사관리자가 사용자 관리에서만 바꾼다.
 * 관리 전용 계정(admin)도 직원처럼 쓰는 계정이라 본인 정보는 고칠 수 있다.
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안), 2026-10-27 사용자 결정(직급은 인사 입력, 개인 설정에서는 읽기 전용).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("내 정보 수정")
class EmployeeServiceMyProfileTest {

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private LicenseService licenseService;
    @Mock private SessionTerminator sessionTerminator;
    @Mock private TemporaryPasswordGenerator passwordGenerator;
    @Mock private PasswordResetService passwordResetService;
    @Mock private TeamLeadAssigner leadAssigner;
    @Mock private PositionRepository positions;

    private EmployeeService service;
    private final Department devTeam = department(3L, "개발팀");

    /** 모든 협력 객체를 가짜로 둔 서비스 */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, passwordEncoder, eventPublisher, licenseService,
                sessionTerminator, passwordGenerator, passwordResetService, leadAssigner, positions, TestClock.CLOCK);
    }

    // 부서·권한은 결재 경로와 접근 권한을 정하므로 본인이 바꿀 수 있으면 안 된다(사용자 관리에서만).
    // 직급도 인사관리자만 부여한다(2026-10-27 사용자 결정, 개인 설정에서는 읽기 전용).
    // 관리 전용 계정(admin)도 같은 길을 쓴다: 권한·퇴사는 막혀 있지만 직원처럼 쓰는 계정이라 계정 구분 없이 이름 등은 고칠 수 있다.
    @Test
    @DisplayName("이름 연락처만 바꾸고 직급 부서 권한은 그대로 둔다")
    void changesOnlyNameAndPhoneKeepingPositionDepartmentRole() {
        // given: 개발팀 팀장 본인
        Employee me = employee(30L, Set.of(Role.EMPLOYEE, Role.TEAM_LEAD), false);
        when(employees.findById(30L)).thenReturn(Optional.of(me));

        // when: 이름·연락처 수정
        EmployeeResponse updated = service.updateMyProfile(30L,
                new EmployeeRequests.UpdateMyProfile("홍길순", "010-1234-5678"));

        // then: 두 칸만 바뀌고 직급(사원)·부서·권한은 그대로
        assertThat(updated.name()).isEqualTo("홍길순");
        assertThat(updated.position()).isEqualTo("사원");
        assertThat(updated.phone()).isEqualTo("010-1234-5678");
        assertThat(updated.departmentId()).isEqualTo(3L);
        assertThat(updated.role()).isEqualTo(Role.TEAM_LEAD);
    }

    // 형식 검사는 칸마다 하이픈을 따로 생략할 수 있어 반쯤 하이픈("0101111-1111")도 통과한다(UI 테스트 S03-04).
    // 저장할 때 표준 모양으로 정리해 목록·엑셀에 같은 모양으로 보이게 한다.
    @Test
    @DisplayName("반쯤 하이픈인 전화번호는 표준 모양으로 정리해 저장한다")
    void normalizesHalfHyphenatedPhoneOnSave() {
        // given: 본인 계정
        Employee me = employee(30L, Set.of(Role.EMPLOYEE), false);
        when(employees.findById(30L)).thenReturn(Optional.of(me));

        // when: 가운데 하이픈만 빠진 번호로 수정
        EmployeeResponse updated = service.updateMyProfile(30L,
                new EmployeeRequests.UpdateMyProfile("홍길동", "0101111-1111"));

        // then: 010-1111-1111 로 저장
        assertThat(me.getPhone()).isEqualTo("010-1111-1111");
        assertThat(updated.phone()).isEqualTo("010-1111-1111");
    }

    /** 개발팀 소속 재직 직원. 권한을 여러 개 주면 가장 높은 하나만 준다(팀장이면 개발팀 팀장 줄). */
    private Employee employee(Long id, Set<Role> roles, boolean systemAccount) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name("홍길동").position(new Position("사원", 0))
                .phone("010-0000-0000").passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1))
                .department(devTeam).role(Role.highest(roles)).systemAccount(systemAccount).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    /** 최상위 부서 하나를 id 를 붙여 만든다. */
    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
