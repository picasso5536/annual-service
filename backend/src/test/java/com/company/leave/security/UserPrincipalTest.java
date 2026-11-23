package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 세션(DB)에 직렬화되어 저장되는 인증 사용자 정보.
 * 역할은 role_assignments 행으로 여러 개 가질 수 있고(V20), 권한은 가진 역할 중 가장 높은 역할 기준으로 하위 역할까지
 * 펼쳐 담는다(HR_ADMIN → HR_ADMIN·TEAM_LEAD·EMPLOYEE).
 * 세션이 DB 에 저장되므로 비밀번호 해시가 남지 않아야 하고, 직렬화 형식이 배포 사이에 바뀌지 않아야 한다
 * (developer-guide 1장 서버 세션).
 */
@DisplayName("UserPrincipal")
class UserPrincipalTest {

    // @PreAuthorize("hasRole('TEAM_LEAD')") 같은 검사는 ROLE_ 접두사와 펼친 하위 권한이 있어야 인사관리자도 통과한다.
    @Test
    @DisplayName("가장 높은 역할 기준으로 하위 권한까지 ROLE 접두사를 붙여 펼친다")
    void expandsHighestRoleToLowerRolesWithRolePrefix() {
        // given & when: 인사관리자 직원으로 principal 을 만든다
        UserPrincipal principal = UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false));

        // then: 인사관리자·팀장·사원 권한을 모두 갖고, 아이디(이메일)·ID 가 담긴다
        assertThat(principal.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_HR_ADMIN", "ROLE_TEAM_LEAD", "ROLE_EMPLOYEE");
        assertThat(principal.getUsername()).isEqualTo("user@company.com");
        assertThat(principal.getId()).isEqualTo(7L);
    }

    // Spring Security 는 isEnabled 가 false 면 로그인을 막는다. 퇴사자 로그인 차단이 여기에 기댄다.
    @Test
    @DisplayName("재직 중이 아니면 비활성 사용자다")
    void nonActiveEmployeeIsDisabled() {
        // when & then: 재직이면 활성, 퇴사면 비활성
        assertThat(UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false)).isEnabled()).isTrue();
        assertThat(UserPrincipal.from(employee(EmployeeStatus.RESIGNED, false)).isEnabled()).isFalse();
    }

    // 첫 로그인·관리자 초기화 뒤 비밀번호 변경을 강제하는 판단이 이 값에 기댄다.
    @Test
    @DisplayName("비밀번호 변경 필요 여부를 직원 정보에서 가져온다")
    void readsPasswordChangeRequiredFromEmployee() {
        // when & then: 직원의 변경 필요 여부가 그대로 옮겨진다
        assertThat(UserPrincipal.from(employee(EmployeeStatus.ACTIVE, true)).isPasswordChangeRequired()).isTrue();
        assertThat(UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false)).isPasswordChangeRequired()).isFalse();
    }

    // 세션은 DB 에 저장되므로 비밀번호 해시가 남으면 DB 를 본 사람이 해시를 얻는다. 인증 뒤에는 지워야 한다.
    @Test
    @DisplayName("인증 후 자격 증명을 지우면 비밀번호 해시가 남지 않는다")
    void eraseCredentialsRemovesPasswordHash() {
        // given: 인증 전에는 비밀번호 해시가 들어 있다
        UserPrincipal principal = UserPrincipal.from(employee(EmployeeStatus.ACTIVE, false));
        assertThat(principal.getPassword()).isEqualTo("$2a$10$hash");

        // when: 자격 증명을 지운다
        principal.eraseCredentials();

        // then: 해시가 남지 않는다
        assertThat(principal.getPassword()).isNull();
    }

    // 세션은 직렬화해 DB 에 넣었다가 다음 요청에서 복원한다. 필드가 빠지면 로그인 상태에서 이름·권한 등이 사라진다.
    @Test
    @DisplayName("세션 저장을 위해 직렬화했다 복원해도 정보가 그대로다")
    void serializationRoundTripKeepsData() throws Exception {
        // given: 자격 증명을 지운, 비밀번호 변경이 필요한 인사관리자 principal
        UserPrincipal principal = UserPrincipal.from(employee(EmployeeStatus.ACTIVE, true));
        principal.eraseCredentials();

        // when: 직렬화했다가 복원한다
        UserPrincipal restored = serializeAndRestore(principal);

        // then: ID·아이디·이름·변경 필요 여부·권한이 같고, 해시는 여전히 없다
        assertThat(restored.getId()).isEqualTo(7L);
        assertThat(restored.getUsername()).isEqualTo("user@company.com");
        assertThat(restored.getName()).isEqualTo("테스트사원");
        assertThat(restored.getPassword()).isNull();
        assertThat(restored.isPasswordChangeRequired()).isTrue();
        assertThat(restored.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_HR_ADMIN", "ROLE_TEAM_LEAD", "ROLE_EMPLOYEE");
    }

    // 직렬화 버전 ID 를 실수로 바꾸거나 지우면 배포할 때마다 모든 사용자가 로그아웃된다.
    @Test
    @DisplayName("직렬화 버전 ID가 1로 고정돼 있다")
    void serialVersionUidIsFixedToOne() {
        // when & then: 바뀌면 배포 후 기존 세션을 모두 읽지 못한다(SessionTolerantSecurityContextRepository 가 폐기 처리)
        assertThat(ReflectionTestUtils.getField(UserPrincipal.class, "serialVersionUID")).isEqualTo(1L);
    }

    // --- 테스트 데이터 ---

    // 주어진 재직 상태의 인사관리자 직원(ID 7)을 만든다. 필요하면 비밀번호 변경 요구를 건다
    private static Employee employee(EmployeeStatus status, boolean passwordChangeRequired) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash("$2a$10$hash")
                .name("테스트사원")
                .status(status)
                .role(Role.HR_ADMIN)
                .build();
        ReflectionTestUtils.setField(employee, "id", 7L);
        if (passwordChangeRequired) {
            employee.requirePasswordChange();
        }
        return employee;
    }

    // 세션 저장과 같은 자바 직렬화로 바이트로 만들었다가 다시 읽어 들인다
    private static UserPrincipal serializeAndRestore(UserPrincipal principal) throws IOException, ClassNotFoundException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(principal);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (UserPrincipal) in.readObject();
        }
    }
}
