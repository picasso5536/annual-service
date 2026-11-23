package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 로그인 사용자 조회: 이메일(관리 전용 계정은 아이디 admin)·id 로 찾아 principal 로 바꾸고, 없으면 UsernameNotFoundException.
 * 퇴사자는 찾되 principal 의 활성 여부가 꺼져 로그인할 수 없다.
 * 한 사람이 역할을 여러 개 가질 수 있고(role_assignments), 권한은 가진 역할 중 가장 높은 역할 기준이며
 * 상위 역할은 하위 역할을 포함한다(SYSTEM_ADMIN > HR_ADMIN > TEAM_LEAD > EMPLOYEE).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("로그인 사용자 조회")
class CustomUserDetailsServiceTest {

    @Mock
    private EmployeeRepository employeeRepository;

    @InjectMocks
    private CustomUserDetailsService service;

    // Spring Security 가 비밀번호 비교와 권한 검사를 이 결과로 한다. 해시·권한이 빠지면 로그인이나 화면 접근이 깨진다.
    @Test
    @DisplayName("이메일로 찾아 권한과 비밀번호 해시를 담는다")
    void loadsByEmailWithRolesAndPasswordHash() {
        // given: 이메일로 찾을 수 있는 재직 팀장(ID 7)
        Employee e = employee(7L, "hong@company.com", EmployeeStatus.ACTIVE, Role.EMPLOYEE, Role.TEAM_LEAD);
        when(employeeRepository.findByEmail("hong@company.com")).thenReturn(Optional.of(e));

        // when: 이메일로 로그인 사용자를 찾는다
        UserDetails user = service.loadUserByUsername("hong@company.com");

        // then: UserPrincipal 에 ID·이메일·해시·펼친 권한(팀장+사원)이 담기고 활성 상태다
        assertThat(user).isInstanceOf(UserPrincipal.class);
        assertThat(((UserPrincipal) user).getId()).isEqualTo(7L);
        assertThat(user.getUsername()).isEqualTo("hong@company.com");
        assertThat(user.getPassword()).isEqualTo("hash");
        assertThat(user.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder(Role.EMPLOYEE.authority(), Role.TEAM_LEAD.authority()); // 팀장은 사원 권한을 포함
        assertThat(user.isEnabled()).isTrue();
    }

    // 관리 전용 계정(admin)은 이메일이 아닌 아이디로 로그인하고, 인사관리자 화면까지 모두 써야 한다.
    @Test
    @DisplayName("관리 전용 계정은 아이디로 찾는다")
    void systemAccountIsFoundByLoginId() {
        // given: 이메일 칸에 아이디 "admin" 이 저장된 시스템 관리자
        Employee admin = employee(1L, "admin", EmployeeStatus.ACTIVE, Role.SYSTEM_ADMIN);
        when(employeeRepository.findByEmail("admin")).thenReturn(Optional.of(admin));

        // when & then: "admin" 으로 찾은 사용자는 시스템 관리자부터 사원까지 모든 권한을 가진다
        assertThat(service.loadUserByUsername("admin").getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly(Role.SYSTEM_ADMIN.authority(), Role.HR_ADMIN.authority(), Role.TEAM_LEAD.authority(),
                        Role.EMPLOYEE.authority()); // 시스템 관리자는 모든 하위 권한을 포함
    }

    // Spring Security 는 이 예외를 받아야 "아이디·비밀번호 틀림"으로 처리한다. null 을 돌려주면 500 이 난다.
    @Test
    @DisplayName("없는 이메일이면 사용자를 찾을 수 없다는 예외를 던진다")
    void unknownEmailThrowsUsernameNotFound() {
        // given: 그 이메일의 직원이 없다
        when(employeeRepository.findByEmail("none@company.com")).thenReturn(Optional.empty());

        // when & then: UsernameNotFoundException 이 난다
        assertThatThrownBy(() -> service.loadUserByUsername("none@company.com"))
                .isInstanceOf(UsernameNotFoundException.class).hasMessageContaining("none@company.com");
    }

    // 퇴사자를 "없음"으로 처리하지 않고 비활성으로 돌려줘야 Spring 이 계정 상태 오류로 막고, 응답 시간 맞추기도 적용된다.
    @Test
    @DisplayName("퇴사자는 찾지만 로그인할 수 없는 상태로 돌려준다")
    void resignedUserIsFoundButDisabled() {
        // given: 퇴사한 직원
        Employee e = employee(9L, "left@company.com", EmployeeStatus.RESIGNED, Role.EMPLOYEE);
        when(employeeRepository.findByEmail("left@company.com")).thenReturn(Optional.of(e));

        // when & then: 찾아지지만 비활성(isEnabled=false)이다
        assertThat(service.loadUserByUsername("left@company.com").isEnabled()).isFalse();
    }

    // 요청마다 DB 에서 역할·상태를 다시 읽을 때 ID 로 찾는다. 이메일은 바뀔 수 있어 ID 가 기준이다.
    @Test
    @DisplayName("id로 찾고 없으면 예외를 던진다")
    void loadsByIdOrThrows() {
        // given: ID 7 은 있고 ID 8 은 없다
        when(employeeRepository.findById(7L))
                .thenReturn(Optional.of(employee(7L, "hong@company.com", EmployeeStatus.ACTIVE, Role.EMPLOYEE)));
        when(employeeRepository.findById(8L)).thenReturn(Optional.empty());

        // when & then: ID 7 은 그 직원으로 찾고, ID 8 은 "id=8"을 담은 UsernameNotFoundException 이 난다
        assertThat(((UserPrincipal) service.loadById(7L)).getId()).isEqualTo(7L);
        assertThatThrownBy(() -> service.loadById(8L))
                .isInstanceOf(UsernameNotFoundException.class).hasMessageContaining("id=8");
    }

    // 주어진 ID·이메일·상태의 직원을 만든다. 넘긴 역할 중 가장 높은 하나만 준다(권한은 가장 높은 역할로 정해지므로 이 테스트에는 그것으로 충분)
    private static Employee employee(Long id, String email, EmployeeStatus status, Role... roles) {
        Employee e = Employee.builder().email(email).passwordHash("hash").name("직원" + id)
                .status(status).role(Role.highest(roles)).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
