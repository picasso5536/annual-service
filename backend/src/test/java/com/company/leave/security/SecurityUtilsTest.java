package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 현재 로그인 사용자 조회: 로그인한 principal 의 id, 로그인하지 않았거나 익명이면 UNAUTHORIZED.
 * 모든 컨트롤러가 "본인" 을 이 값으로 정하므로(CLAUDE.md 보안 규칙), 요청 값이 아니라 로그인 정보에서만 나와야 한다.
 */
@DisplayName("현재 로그인 사용자 조회")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SecurityUtilsTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // 본인 휴가·내 정보 등 모든 "본인" 처리가 이 ID 에 기대므로 로그인한 사람의 ID 가 정확히 나와야 한다.
    @Test
    void 로그인한_사용자의_id를_돌려준다() {
        // given: 직원 ID 7 로 로그인한 상태
        Employee e = Employee.builder().email("hong@company.com").passwordHash("h").name("홍길동")
                .role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", 7L);
        UserPrincipal principal = UserPrincipal.from(e);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));

        // when & then: 현재 직원 ID 는 7 이고, 같은 principal 을 돌려준다
        assertThat(SecurityUtils.currentEmployeeId()).isEqualTo(7L);
        assertThat(SecurityUtils.currentPrincipal()).isSameAs(principal);
    }

    // 로그인 정보가 없을 때 NullPointerException(500)이 아니라 401 로 끝나야 화면이 로그인 화면으로 보낸다.
    @Test
    void 로그인하지_않았으면_인증_필요_예외를_던진다() {
        // when & then: 인증 정보가 없으면 UNAUTHORIZED
        assertThatThrownBy(SecurityUtils::currentEmployeeId)
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
    }

    // Spring 은 로그인 안 한 요청에도 익명 인증 정보를 넣는다. 이를 로그인으로 보면 ClassCastException 이나 잘못된 본인 판단이 난다.
    @Test
    void 익명_사용자는_로그인하지_않은_것으로_본다() {
        // given: 익명 인증 정보가 들어 있다
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        // when & then: UNAUTHORIZED 로 거부된다
        assertThatThrownBy(SecurityUtils::currentEmployeeId)
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
    }
}
