package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.LoginRequest;
import com.company.leave.auth.dto.MeResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직 중 로그인 거부(docs/decisions/2026-11-17-leave-of-absence.md 결정 7 "로그인 불가").
 * <ul>
 *   <li>아이디·비밀번호가 맞고 오늘이 확정(승인)된 휴직 기간 안이면 "휴직 기간(시작일 ~ 종료일)에는 이용할 수 없습니다.
 *       인사관리자에게 문의하세요."로 거부하고 세션을 만들지 않는다</li>
 *   <li>비밀번호가 틀리면 평소 로그인 실패 안내만 한다(휴직 사실을 숨긴다)</li>
 *   <li>휴직 기간의 시작일·종료일 당일도 휴직 중이다. 끝난 다음 날·시작 전날, 결재 대기 휴직은 로그인된다</li>
 *   <li>퇴사(비활성) 계정 거부처럼 실패 횟수를 되돌리지 않고, 이벤트 로그에 거부를 남긴다(휴직 기간은 넣지 않음)</li>
 * </ul>
 * 고정 오늘은 2026-10-21({@link TestClock}). 휴직 기록은 메모리 목록({@link AbsenceFixtures})으로 저장소 조회 규칙대로 찾는다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService 로그인: 휴직 중")
class AuthServiceAbsenceLoginTest {

    private static final String EMAIL = "user@company.com";
    private static final String IP = "10.0.0.7";
    private static final String PASSWORD = "password1234!";
    private static final long EMPLOYEE_ID = 42L;
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);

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
    @Mock
    private PasswordEncoder passwordEncoder;

    private final List<LeaveOfAbsence> absences = new ArrayList<>();
    private LeaveOfAbsenceRepository absenceRepository;
    private AuthService authService;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;
    private Employee employee;

    // 공통 준비: 고정 오늘로 휴직을 판단하는 로그인 서비스, 재직 직원(ID 42), 접속 IP 가 정해진 요청
    @BeforeEach
    void setUp() {
        absenceRepository = AbsenceFixtures.repository(absences);
        authService = new AuthService(authenticationManager, employeeRepository, auditService,
                loginAttemptService, securityContextRepository, CookieCsrfTokenRepository.withHttpOnlyFalse(),
                sessionTerminator, passwordEncoder, new AbsenceStatusLookup(absenceRepository, TestClock.CLOCK));
        request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr(IP);
        response = new MockHttpServletResponse();
        employee = Employee.builder().email(EMAIL).passwordHash("$2a$10$hash").name("테스트사원")
                .status(EmployeeStatus.ACTIVE).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 결정 7 의 핵심: 비밀번호가 맞아도 휴직 중이면 들어가지 못하고, 휴직 기간을 넣은 정해진 문장을 보인다.
    @Test
    @DisplayName("비밀번호가 맞아도 휴직 중이면 휴직 기간을 넣은 안내로 거부하고 세션을 만들지 않는다")
    void correctPasswordDuringAbsenceIsRefusedWithPeriodMessage() {
        // given: 비밀번호가 맞는 직원, 2026-10-01 ~ 2026-12-31 확정 휴직(오늘 10-21 이 안에 든다)
        givenPasswordAccepted();
        absences.add(AbsenceFixtures.approved(employee, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));

        // when & then: ABSENCE_LOGIN_BLOCKED(403), 안내 문장에 휴직 기간
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.ABSENCE_LOGIN_BLOCKED);
                    assertThat(ex.getErrorCode().status().value()).isEqualTo(403);
                    assertThat(ex.getMessage()).isEqualTo(
                            "휴직 기간(2026-10-01 ~ 2026-12-31)에는 이용할 수 없습니다. 인사관리자에게 문의하세요.");
                });

        // then: 세션을 만들지 않고, 실패 횟수를 되돌리지 않는다(퇴사 계정 거부와 같다)
        verify(securityContextRepository, never()).saveContext(any(), any(), any());
        assertThat(request.getSession(false)).isNull();
        verify(loginAttemptService, never()).loginSucceeded(anyString(), anyString());
        // then: 그 직원으로 "로그인 거부(휴직 중)" 동작을 남기되 휴직 기간은 넣지 않는다(동작 코드가 따로라 "휴직"으로 검색된다)
        verify(auditService).record(eq(EMPLOYEE_ID), eq("테스트사원 (" + EMAIL + ")"), eq("LOGIN_ABSENCE_BLOCKED"), eq("auth"),
                eq(String.valueOf(EMPLOYEE_ID)), eq("로그인 거부(휴직 중): 테스트사원 계정 · IP " + IP), eq(false));
    }

    // 비밀번호를 모르는 사람에게 휴직 사실(=계정이 있고 누가 쉬고 있는지)이 드러나면 안 된다(결정 7 "휴직 사실을 숨긴다").
    @Test
    @DisplayName("휴직 중이어도 비밀번호가 틀리면 평소 로그인 실패 안내만 하고 휴직은 조회하지 않는다")
    void wrongPasswordDuringAbsenceGivesNormalFailureWithoutHint() {
        // given: 비밀번호가 틀리고, 이 PC 에서 1번째 실패. 직원은 오늘 휴직 중
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));
        when(loginAttemptService.failures(IP)).thenReturn(1);
        absences.add(AbsenceFixtures.approved(employee, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));

        // when & then: INVALID_CREDENTIALS 와 평소 문장 "(1 / 5)", 휴직이라는 말은 없다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, "wrong!"), request, response))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
                    assertThat(ex.getMessage()).isEqualTo("이메일 또는 비밀번호가 올바르지 않습니다. (1 / 5)")
                            .doesNotContain("휴직");
                });

        // then: 휴직 기록은 아예 조회하지 않는다
        verify(absenceRepository, never()).findApprovedCovering(any(), any());
        verify(auditService).record(isNull(), anyString(), eq("LOGIN"), eq("auth"), anyString(),
                eq("로그인 실패: 테스트사원 계정 · IP " + IP), eq(false));
    }

    // "기간 안"은 양 끝을 포함한다. 시작일 아침이나 종료일 당일에 들어가지면 결정 7 이 지켜지지 않는다.
    @ParameterizedTest(name = "{2}")
    @DisplayName("휴직 시작일과 종료일 당일도 로그인할 수 없다")
    @CsvSource({
        "2026-10-21, 2026-11-30, 오늘이 시작일",
        "2026-09-01, 2026-10-21, 오늘이 종료일",
        "2026-10-21, 2026-10-21, 하루짜리 휴직",
    })
    void startAndEndDayThemselvesAreBlocked(LocalDate start, LocalDate end, String label) {
        // given: 비밀번호가 맞는 직원, 오늘(10-21)이 경계인 확정 휴직
        givenPasswordAccepted();
        absences.add(AbsenceFixtures.approved(employee, start, end));

        // when & then: 휴직 중으로 거부된다
        assertThatThrownBy(() -> authService.login(new LoginRequest(EMAIL, PASSWORD), request, response))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.ABSENCE_LOGIN_BLOCKED));
    }

    // 복직 다음 날·시작 전날에 막히면 일하는 날 들어오지 못한다. 결재 대기 휴직은 아직 확정이 아니라 막지 않는다(결정 1).
    @ParameterizedTest(name = "{3}")
    @DisplayName("휴직이 어제 끝났거나 내일 시작하거나 결재 대기면 로그인된다")
    @CsvSource({
        "2026-09-01, 2026-10-20, APPROVED, 어제 끝난 확정 휴직",
        "2026-10-22, 2026-12-31, APPROVED, 내일 시작하는 확정 휴직",
        "2026-10-01, 2026-12-31, PENDING, 오늘을 덮는 결재 대기 휴직",
        "2026-10-01, 2026-12-31, CANCELLED, 오늘을 덮었던 취소된 휴직",
    })
    void notOnApprovedAbsenceTodayLogsIn(LocalDate start, LocalDate end, AbsenceStatus status, String label) {
        // given: 비밀번호가 맞는 직원과 오늘을 덮지 않거나 확정이 아닌 휴직
        givenPasswordAccepted();
        absences.add(AbsenceFixtures.absence(employee, start, end, status));

        // when: 로그인한다
        MeResponse me = authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 로그인되고 세션이 저장되며 실패 횟수를 되돌린다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
        verify(securityContextRepository).saveContext(any(), eq(request), eq(response));
        verify(loginAttemptService).loginSucceeded(IP, EMAIL);
    }

    // 다른 직원의 휴직이 나에게 걸리면 안 된다(조회는 직원별).
    @Test
    @DisplayName("다른 직원의 휴직은 내 로그인을 막지 않는다")
    void otherEmployeesAbsenceDoesNotBlock() {
        // given: 비밀번호가 맞는 직원, 오늘을 덮는 확정 휴직은 다른 직원(ID 43)의 것
        givenPasswordAccepted();
        Employee colleague = Employee.builder().email("other@company.com").passwordHash("h").name("동료")
                .status(EmployeeStatus.ACTIVE).build();
        ReflectionTestUtils.setField(colleague, "id", 43L);
        absences.add(AbsenceFixtures.approved(colleague, TODAY.minusDays(5), TODAY.plusDays(5)));

        // when: 로그인한다
        MeResponse me = authService.login(new LoginRequest(EMAIL, PASSWORD), request, response);

        // then: 로그인된다
        assertThat(me.id()).isEqualTo(EMPLOYEE_ID);
    }

    // --- 테스트 도구 ---

    /** 비밀번호 확인 통과 + 이메일로 이 직원 조회 */
    private void givenPasswordAccepted() {
        UserPrincipal principal = UserPrincipal.from(employee);
        when(authenticationManager.authenticate(any())).thenReturn(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        when(employeeRepository.findByEmail(EMAIL)).thenReturn(Optional.of(employee));
    }
}
