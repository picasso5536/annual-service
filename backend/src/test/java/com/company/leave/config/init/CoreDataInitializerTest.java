package com.company.leave.config.init;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 관리 전용 계정(직원 아님) 생성. 아이디 admin, 기본 비밀번호 admin1234!.
 * 운영(app.admin.initial-password 미설정)은 첫 로그인 때 변경 강제, 로컬(지정)은 강제 없음.
 * 시드 데이터는 마이그레이션이 아니라 기동 때 이 초기화가 넣는다(CLAUDE.md Startup). 사용자가 한 명이라도 있으면 새로 만들지 않는다.
 * 관리 전용 계정은 직원이 아니며 SYSTEM_ADMIN 역할을 가진 유일한 계정이다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("관리 전용 계정 초기 생성")
class CoreDataInitializerTest {

    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private DepartmentRepository departmentRepository;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private final MockEnvironment environment = new MockEnvironment();

    private CoreDataInitializer initializer;

    // 공통 준비: 빠른 BCrypt(비용 4)와 빈 설정으로 만든 초기화, 루트 부서 "본사"가 이미 있는 상태
    @BeforeEach
    void setUp() {
        initializer = new CoreDataInitializer(employeeRepository, departmentRepository, passwordEncoder, environment);
        lenient().when(departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(new Department("본사", null, 0)));
    }

    // 기본 비밀번호(admin1234!)는 누구나 아는 값이라 운영에서는 첫 로그인 때 반드시 바꾸게 해야 한다.
    @Test
    @DisplayName("운영 신규 설치는 아이디 admin 기본 비밀번호로 만들고 첫 로그인 때 변경을 강제한다")
    void prodInstallCreatesAdminWithDefaultPasswordAndForcesChange() {
        // given: 사용자가 한 명도 없는 새 설치, 초기 비밀번호 설정 없음(운영)
        when(employeeRepository.countAll()).thenReturn(0L);

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 아이디 admin, 기본 비밀번호로 만들어지고 비밀번호 변경이 요구된다
        Employee admin = savedAccount();
        assertThat(admin.getEmail()).isEqualTo("admin");
        assertThat(passwordEncoder.matches("admin1234!", admin.getPasswordHash())).isTrue();
        assertThat(admin.isPasswordChangeRequired()).isTrue();
    }

    // 관리 전용 계정은 보고서 엑셀·사용자 내보내기·라이선스 인원에서 빠지는 시스템 계정이고, 모든 관리 기능을 써야 한다.
    @Test
    @DisplayName("관리 전용 계정은 직원이 아닌 시스템 계정이고 최고관리자 권한을 가진다")
    void adminIsSystemAccountWithSystemAdminRole() {
        // given: 새 설치
        when(employeeRepository.countAll()).thenReturn(0L);

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 시스템 계정 표시가 켜지고 역할은 SYSTEM_ADMIN 이다
        Employee admin = savedAccount();
        assertThat(admin.isSystemAccount()).isTrue();
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
    }

    // 로컬 개발에서 매번 비밀번호를 바꾸게 하면 번거롭다. 설정으로 정한 비밀번호를 쓰고 변경을 강제하지 않는다.
    @Test
    @DisplayName("로컬은 지정된 초기 비밀번호로 만들고 변경을 강제하지 않는다")
    void localCreatesWithConfiguredPasswordWithoutForcingChange() {
        // given: 초기 비밀번호를 설정한 새 설치(로컬)
        environment.setProperty("app.admin.initial-password", "local-pass!");
        when(employeeRepository.countAll()).thenReturn(0L);

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 지정한 비밀번호로 만들어지고 변경은 요구하지 않는다
        Employee admin = savedAccount();
        assertThat(passwordEncoder.matches("local-pass!", admin.getPasswordHash())).isTrue();
        assertThat(admin.isPasswordChangeRequired()).isFalse();
    }

    // 재기동할 때마다 관리 계정을 다시 만들면 중복되거나 바꾼 비밀번호가 덮인다.
    @Test
    @DisplayName("이미 계정이 있으면 새로 만들지 않는다")
    void doesNotCreateWhenAccountExists() {
        // given: 이미 사용자가 있다
        when(employeeRepository.countAll()).thenReturn(5L);

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 아무 계정도 저장하지 않는다
        verify(employeeRepository, never()).save(any());
    }

    // 예전 마이그레이션이 기존 계정 전부에 변경 요구를 걸어 둬서, 로컬 관리자도 갇혀 있었다. 로컬이면 풀어 준다.
    @Test
    @DisplayName("로컬에서는 기존 관리 계정의 비밀번호 변경 요구를 해제한다")
    void localClearsPasswordChangeRequirementOnExistingAdmin() {
        // given: 로컬 설정이 있고, 이미 있는 admin 계정에 변경 요구가 걸려 있다
        environment.setProperty("app.admin.initial-password", "admin1234!");
        Employee existing = Employee.builder().email("admin").passwordHash("h").name("시스템관리자")
                .role(Role.SYSTEM_ADMIN).systemAccount(true).build();
        existing.requirePasswordChange();
        when(employeeRepository.countAll()).thenReturn(5L);
        when(employeeRepository.findByEmail("admin")).thenReturn(Optional.of(existing));

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 변경 요구가 풀린다
        assertThat(existing.isPasswordChangeRequired()).isFalse();
    }

    // 운영에서 기동할 때마다 변경 요구를 풀면 기본 비밀번호를 그대로 쓰게 된다. 운영은 관리 계정을 건드리지도 않아야 한다.
    @Test
    @DisplayName("운영에서는 기존 관리 계정의 비밀번호 변경 요구를 그대로 둔다")
    void prodKeepsPasswordChangeRequirementOnExistingAdmin() {
        // given: 운영(초기 비밀번호 설정 없음)이고 이미 사용자가 있다
        when(employeeRepository.countAll()).thenReturn(5L);

        // when: 기동 초기화를 실행한다
        initializer.run(new DefaultApplicationArguments());

        // then: 관리 계정을 조회하지도 않는다
        verify(employeeRepository, never()).findByEmail(any());
    }

    // 초기화가 저장한 관리 계정 한 건을 꺼낸다(정확히 한 번 저장됐는지도 확인)
    private Employee savedAccount() {
        ArgumentCaptor<Employee> captor = ArgumentCaptor.forClass(Employee.class);
        verify(employeeRepository).save(captor.capture());
        return captor.getValue();
    }
}
