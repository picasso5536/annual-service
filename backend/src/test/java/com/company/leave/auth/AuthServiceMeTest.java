package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.MeResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 내 정보 조회(AuthService.me, /api/auth/me). 화면이 쓰는 입사일·비밀번호 변경 필요 여부와 자동 로그아웃 시간도 함께 알려 준다.
 * (로그인은 AuthServiceLoginTest, 로그아웃은 AuthServiceLogoutTest)
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("내 정보 조회")
class AuthServiceMeTest {

    // 공통 준비: 로그인한 직원의 ID
    private static final long EMPLOYEE_ID = 42L;

    @Mock
    private AuthenticationManager authenticationManager;
    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private LoginAttemptService loginAttemptService;
    @Mock
    private SecurityContextRepository securityContextRepository;
    @Mock
    private SessionTerminator sessionTerminator;

    private AuthService authService;

    // 공통 준비: 목으로 만든 서비스(BCrypt 비용 4로 빠르게)
    @BeforeEach
    void setUp() {
        authService = new AuthService(authenticationManager, employeeRepository, auditService,
                loginAttemptService, securityContextRepository, CookieCsrfTokenRepository.withHttpOnlyFalse(),
                sessionTerminator, new BCryptPasswordEncoder(4));
    }

    // 화면은 이 응답으로 첫 로그인 비밀번호 변경 화면 이동과 자동 로그아웃 타이머를 정한다.
    @Test
    @DisplayName("내 정보는 직원 ID로 조회하고 입사일과 비밀번호 변경 필요 여부를 포함한다")
    void meLoadsByEmployeeIdWithHireDateAndPasswordChangeFlag() {
        // given: 비밀번호 변경이 필요한 팀장 직원
        when(employeeRepository.findById(EMPLOYEE_ID)).thenReturn(Optional.of(employee(true)));

        // when: 내 정보를 조회한다
        MeResponse me = authService.me(EMPLOYEE_ID);

        // then: ID·연락처·입사일·역할·비밀번호 변경 필요·자동 로그아웃 시간(600초)이 담긴다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
        assertThat(me.phone()).isEqualTo("010-1234-5678");
        assertThat(me.hireDate()).isEqualTo(LocalDate.of(2021, 7, 5));
        assertThat(me.role()).isEqualTo(Role.TEAM_LEAD);
        assertThat(me.passwordChangeRequired()).isTrue();
        assertThat(me.idleTimeoutSeconds()).isEqualTo(10 * 60);
    }

    // 세션은 남았는데 직원 행이 없는 경우(복원 등) NullPointerException(500)이 아니라 정해진 오류로 끝나야 한다.
    @Test
    @DisplayName("내 정보 조회 시 직원이 없으면 직원 없음 오류를 낸다")
    void meThrowsEmployeeNotFoundWhenMissing() {
        // given: 그 ID 의 직원이 없다
        when(employeeRepository.findById(any())).thenReturn(Optional.empty());

        // when & then: EMPLOYEE_NOT_FOUND 로 거부된다
        assertThatThrownBy(() -> authService.me(EMPLOYEE_ID))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EMPLOYEE_NOT_FOUND));
    }

    // --- 테스트 데이터 ---

    // 재직 중인 팀장 직원(ID 42, 이름 "테스트사원", 입사 2021-07-05)을 만든다. 필요하면 비밀번호 변경 요구를 건다
    private Employee employee(boolean passwordChangeRequired) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash("$2a$10$hash")
                .name("테스트사원")
                .phone("010-1234-5678")
                .hireDate(LocalDate.of(2021, 7, 5))
                .status(EmployeeStatus.ACTIVE)
                .role(Role.TEAM_LEAD)
                .build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        if (passwordChangeRequired) {
            employee.requirePasswordChange();
        }
        return employee;
    }
}
