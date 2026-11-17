package com.company.leave.security;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.util.Collection;
import java.util.List;
import lombok.Getter;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * 인증된 사용자 principal. Spring Security 컨텍스트에 저장된다.
 * 세션(DB)에 직렬화되어 저장되므로 serialVersionUID 를 고정하고,
 * 인증 직후 비밀번호 해시를 지워 세션에 남지 않게 한다(CredentialsContainer).
 */
public class UserPrincipal implements UserDetails, CredentialsContainer {

    private static final long serialVersionUID = 1L;

    @Getter
    private final Long id;
    private final String email;
    /** UserDetails#getPassword. 인증 직후 eraseCredentials 로 지운다. */
    @Getter
    private String password;
    @Getter
    private final String name;
    @Getter
    private final Long departmentId;
    private final boolean active;
    private final List<GrantedAuthority> authorities;
    /** 비밀번호 변경 필요(AccountStateFilter 가 매 요청 DB 값으로 다시 만든 principal 에서 확인). */
    @Getter
    private final boolean passwordChangeRequired;
    /**
     * 처음 관리 계정이 첫 로그인 변경(아이디·비밀번호)을 마치기 전({@link Employee#isLoginIdChangeRequired()}, 2026-11-12).
     * 비밀번호 변경 필요와 마찬가지로 AccountStateFilter 가 매 요청 다시 만든 principal 에서 확인한다.
     * 세션에 직렬화된 예전 principal 에는 이 칸이 없어 false 로 읽히지만, 필터는 세션 값이 아니라 DB 값을 본다.
     */
    @Getter
    private final boolean loginIdChangeRequired;

    private UserPrincipal(Long id, String email, String password, String name,
                          Long departmentId, boolean active, List<GrantedAuthority> authorities,
                          boolean passwordChangeRequired, boolean loginIdChangeRequired) {
        this.id = id;
        this.email = email;
        this.password = password;
        this.name = name;
        this.departmentId = departmentId;
        this.active = active;
        this.authorities = authorities;
        this.passwordChangeRequired = passwordChangeRequired;
        this.loginIdChangeRequired = loginIdChangeRequired;
    }

    public static UserPrincipal from(Employee e) {
        // 권한은 하나지만 상위 권한은 하위 권한을 포함하므로, 쓸 수 있는 권한을 모두 펼쳐 둔다
        // (예: 인사관리자 → HR_ADMIN·TEAM_LEAD·EMPLOYEE). @PreAuthorize 는 RoleHierarchy 로도 같은 결과
        List<GrantedAuthority> auths = java.util.Arrays.stream(Role.values())
                .filter(e::hasRole)
                .map(Role::authority)
                .map(SimpleGrantedAuthority::new)
                .map(a -> (GrantedAuthority) a)
                .toList();
        return new UserPrincipal(e.getId(), e.getEmail(), e.getPasswordHash(), e.getName(),
                e.getDepartmentId(), e.isActive(), auths, e.isPasswordChangeRequired(), e.isLoginIdChangeRequired());
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return active;
    }

    @Override
    public void eraseCredentials() {
        this.password = null;
    }
}
