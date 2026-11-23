package com.company.leave.employee.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.AuthorityUtils;

/**
 * 권한 상속: 한 사람은 권한을 여러 개 가질 수 있고(예: 인사관리자 + 팀장, role_assignments), 권한 검사는 그중 가장 높은
 * 권한으로 한다. 상위 권한은 하위 권한의 기능을 모두 쓴다. 시스템 관리자 > 인사관리자 > 팀장 > 사원.
 * <p>도메인 판단({@link Role#includes}, {@link Employee#hasRole})과 Spring Security 의 권한 계층({@link Role#hierarchy})이
 * 같은 순서를 따라야 @PreAuthorize 검사와 서비스 안 검사가 어긋나지 않는다.
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안).
 */
@DisplayName("권한 상속")
class RoleTest {

    // 순서가 하나라도 뒤집히면 아래 권한이 위 기능을 쓰게 된다. null(권한 없음)은 무엇도 포함하지 않아야 한다.
    @Test
    @DisplayName("상위 권한은 자신과 하위 권한을 포함하고 상위는 포함하지 않는다")
    void higherRoleIncludesItselfAndLowerButNotHigher() {
        // when & then: 자기 자신·아래는 포함, 위는 포함하지 않음, null 은 거짓
        assertThat(Role.HR_ADMIN.includes(Role.HR_ADMIN)).isTrue();
        assertThat(Role.HR_ADMIN.includes(Role.TEAM_LEAD)).isTrue();
        assertThat(Role.HR_ADMIN.includes(Role.EMPLOYEE)).isTrue();
        assertThat(Role.HR_ADMIN.includes(Role.SYSTEM_ADMIN)).isFalse();
        assertThat(Role.TEAM_LEAD.includes(Role.HR_ADMIN)).isFalse();
        assertThat(Role.EMPLOYEE.includes(Role.TEAM_LEAD)).isFalse();
        assertThat(Role.SYSTEM_ADMIN.includes(Role.EMPLOYEE)).isTrue();
        assertThat(Role.EMPLOYEE.includes(null)).isFalse();
    }

    // 서비스는 Employee.hasRole 로 판단한다(예: 인사관리자를 팀장으로 보고 부서장 지정). 권한 값 비교(==)로 되돌아가면 안 된다.
    @Test
    @DisplayName("직원의 권한 확인도 상속을 따른다")
    void employeeRoleCheckFollowsHierarchy() {
        // given: 인사관리자, 팀장
        Employee hr = Employee.builder().email("hr").name("인사").role(Role.HR_ADMIN).build();
        Employee lead = Employee.builder().email("lead").name("팀장").role(Role.TEAM_LEAD).build();

        // when & then: 인사관리자는 팀장 기능, 팀장은 사원 기능을 갖지만 팀장은 인사관리자가 아니다
        assertThat(hr.hasRole(Role.TEAM_LEAD)).isTrue();
        assertThat(lead.hasRole(Role.EMPLOYEE)).isTrue();
        assertThat(lead.hasRole(Role.HR_ADMIN)).isFalse();
    }

    // 여러 권한을 가진 사람의 대표 권한(Employee.getRole, 권한 검사·화면 표시)은 가장 높은 하나다(정책 14장).
    // 권한은 모두 그대로 남고(엑셀 내보내기도 전부 적는다), 여기서는 대표 하나를 고르는 규칙만 본다.
    // 권한이 빈 직원이 생기면 로그인해도 아무 화면도 쓸 수 없으므로, 빈 목록·null·권한 줄 없는 직원의 기본값은 가장 낮은 사원이다.
    @Test
    @DisplayName("여러 권한 중 가장 높은 하나를 대표로 고르고 권한이 없으면 사원이다")
    void picksHighestOfSeveralRoles() {
        // when & then: 순서와 상관없이 가장 높은 것, 비면 사원
        assertThat(Role.highest(Role.EMPLOYEE, Role.TEAM_LEAD, Role.HR_ADMIN)).isEqualTo(Role.HR_ADMIN);
        assertThat(Role.highest(List.of(Role.TEAM_LEAD, Role.EMPLOYEE))).isEqualTo(Role.TEAM_LEAD);
        assertThat(Role.highest(List.of())).isEqualTo(Role.EMPLOYEE);
        assertThat(Role.highest((List<Role>) null)).isEqualTo(Role.EMPLOYEE);
        // then: 권한 없이 만든 직원도 사원
        assertThat(Employee.builder().email("e").name("신입").build().getRole()).isEqualTo(Role.EMPLOYEE);
    }

    // @PreAuthorize("hasRole('TEAM_LEAD')") 같은 검사는 이 계층으로 판단한다. 계층 문자열이 틀리면 인사관리자가 팀장 API 에서 403 을 받는다.
    @Test
    @DisplayName("보안 설정의 권한 계층은 인사관리자에게 팀장과 사원 권한을 준다")
    void securityRoleHierarchyGivesHrLeadAndEmployeeAuthorities() {
        // given: 운영과 같은 계층 문자열로 만든 RoleHierarchy
        RoleHierarchyImpl hierarchy = RoleHierarchyImpl.fromHierarchy(Role.hierarchy());

        // when & then: 인사관리자 → 인사관리자·팀장·사원, 팀장 → 팀장·사원
        assertThat(hierarchy.getReachableGrantedAuthorities(AuthorityUtils.createAuthorityList("ROLE_HR_ADMIN")))
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_HR_ADMIN", "ROLE_TEAM_LEAD", "ROLE_EMPLOYEE");
        assertThat(hierarchy.getReachableGrantedAuthorities(AuthorityUtils.createAuthorityList("ROLE_TEAM_LEAD")))
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_TEAM_LEAD", "ROLE_EMPLOYEE");
    }
}
