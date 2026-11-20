package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.leave.TestClock;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * 켜져 있던 화면도 휴직 시작일부터 막기(docs/decisions/2026-11-17-leave-of-absence.md 결정 7). 계정 상태 필터가 요청마다
 * 오늘 휴직 중인지 보고, 허용 목록(로그인·CSRF·로그아웃·자동 로그아웃) 밖 요청은 403 ABSENCE_LOGIN_BLOCKED(휴직 기간을 넣은
 * 안내)로 막는다. 내 정보(/api/auth/me)도 막아 새로 고친 화면이 로그인 화면으로 간다. 세션은 지우지 않는다.
 * 고정 오늘은 2026-10-21({@link TestClock}).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("계정 상태 필터: 휴직 중")
class AccountStateFilterAbsenceTest {

    private static final long EMPLOYEE_ID = 3L;

    @Mock
    private CustomUserDetailsService userDetailsService;

    private final RestAuthEntryPoints entryPoints = new RestAuthEntryPoints(JsonMapper.builder().build());
    private final List<LeaveOfAbsence> absences = new ArrayList<>();
    private Employee employee;
    private AccountStateFilter filter;

    // 공통 준비: 세션으로 로그인한 재직 직원(ID 3)과 고정 오늘로 휴직을 판단하는 필터
    @BeforeEach
    void setUp() {
        employee = Employee.builder().email("user@company.com").passwordHash("hash").name("홍길동")
                .status(EmployeeStatus.ACTIVE).build();
        ReflectionTestUtils.setField(employee, "id", EMPLOYEE_ID);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        when(userDetailsService.loadById(EMPLOYEE_ID)).thenReturn(principal);
        filter = new AccountStateFilter(userDetailsService, entryPoints,
                AbsenceFixtures.lookup(absences, TestClock.CLOCK));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 휴직 시작일 0시를 넘긴 열린 화면이 계속 쓰이면 결정 7 이 깨진다. 화면은 이 코드와 안내로 로그인 화면에 기간을 띄운다.
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("휴직 중이면 일반 요청과 내 정보 요청을 휴직 기간 안내와 함께 403 으로 막는다")
    @CsvSource({
        "GET, /api/leave-requests/me",
        "POST, /api/leave-requests",
        "GET, /api/auth/me",
        "GET, /api/license",
    })
    void blocksRequestsDuringAbsenceWith403AndPeriod(String method, String uri) throws Exception {
        // given: 오늘(10-21)을 덮는 확정 휴직 10-21 ~ 12-31(시작일 당일)
        absences.add(AbsenceFixtures.approved(employee, LocalDate.of(2026, 10, 21), LocalDate.of(2026, 12, 31)));
        MockHttpSession session = new MockHttpSession();

        // when: 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, session, chain);

        // then: 403, 코드와 휴직 기간 안내, 다음 단계로 넘어가지 않는다
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains("ABSENCE_LOGIN_BLOCKED")
                .contains("휴직 기간(2026-10-21 ~ 2026-12-31)에는 이용할 수 없습니다. 인사관리자에게 문의하세요.");
        assertThat(chain.getRequest()).isNull();
        // then: 세션은 지우지 않는다(다른 탭도 같은 안내를 받게)
        assertThat(session.isInvalid()).isFalse();
    }

    // 로그아웃까지 막으면 휴직자가 공용 PC 에서 로그인을 끝낼 수 없다. 같은 브라우저의 다른 계정 로그인도 막지 않는다.
    // 재설정 세 경로는 휴직자 세션이 남은 브라우저에서 재설정이 실패하고 휴직 기간이 보이던 것을 막는다(2026-11-20 점검 L2).
    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("휴직 중에도 로그아웃·자동 로그아웃·CSRF·로그인·비밀번호 재설정 요청은 통과한다")
    @CsvSource({
        "POST, /api/auth/logout",
        "POST, /api/auth/idle-logout",
        "GET, /api/auth/csrf",
        "POST, /api/auth/login",
        "POST, /api/auth/password-reset/request",
        "POST, /api/auth/password-reset/check",
        "POST, /api/auth/password-reset/confirm",
    })
    void allowsLogoutAndLoginDuringAbsence(String method, String uri) throws Exception {
        // given: 오늘을 덮는 확정 휴직(오늘이 종료일)
        absences.add(AbsenceFixtures.approved(employee, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 10, 21)));

        // when: 허용 목록의 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run(method, uri, new MockHttpSession(), chain);

        // then: 다음 단계로 넘어가고 200 이다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // 휴직이 끝난 다음 날(복직일)에는 다시 쓸 수 있어야 한다. 경계가 하루 밀리면 복직한 직원이 하루 갇힌다.
    @Test
    @DisplayName("휴직이 어제 끝났으면 요청이 통과한다")
    void passesWhenAbsenceEndedYesterday() throws Exception {
        // given: 어제(10-20) 끝난 확정 휴직
        absences.add(AbsenceFixtures.approved(employee, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 10, 20)));

        // when: 일반 요청을 보낸다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = run("GET", "/api/leave-requests/me", new MockHttpSession(), chain);

        // then: 통과한다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // --- 테스트 도구 ---

    private MockHttpServletResponse run(String method, String uri, MockHttpSession session, MockFilterChain chain)
            throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }
}
