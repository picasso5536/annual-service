package com.company.leave.security;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 세션 인증 사용자의 재직 상태·역할·비밀번호 변경 필요 여부를 매 요청 DB 에서 다시 확인한다.
 * 세션에 저장된 principal 은 로그인 시점 값이므로, 퇴사·역할 변경을 즉시 반영하려면
 * 요청마다 최신 principal 로 교체해야 한다(교체 결과는 세션에 저장하지 않음).
 * <ul>
 *   <li>재직 중이 아니면 세션을 삭제하고 401</li>
 *   <li>오늘 휴직 중(확정된 휴직 기간 안)이면 허용 목록 외 요청은 403 ABSENCE_LOGIN_BLOCKED(휴직 기간을 넣은 안내, 2026-11-19)</li>
 *   <li>처음 관리 계정(아이디가 아직 admin)이면 허용 목록 외 요청은 403 INITIAL_ACCOUNT_CHANGE_REQUIRED(2026-11-12)</li>
 *   <li>비밀번호 변경이 필요하면 허용 목록 외 요청은 403 PASSWORD_CHANGE_REQUIRED</li>
 * </ul>
 *
 * <p>SecurityConfig 에서 직접 생성해 보안 체인에만 등록한다(서블릿 필터로 중복 등록 방지 위해 @Component 아님).
 */
public class    AccountStateFilter extends OncePerRequestFilter {

    /** 비밀번호 변경 전에도 허용하는 요청: "METHOD 경로". */
    static final Set<String> ALLOWED_BEFORE_PASSWORD_CHANGE = Set.of(
            // 같은 브라우저에서 다른 계정으로 다시 로그인하는 경우를 막지 않도록 허용
            "POST /api/auth/login",
            "GET /api/auth/csrf",
            "GET /api/auth/me",
            "POST /api/auth/logout",
            "POST /api/auth/idle-logout",
            "PATCH /api/employees/me/password",
            // 임시 비밀번호 상태 세션이 남은 브라우저에서도 재설정 링크로 비밀번호를 바꿀 수 있게 허용(2026-11-19 점검 L1)
            "POST /api/auth/password-reset/request",
            "POST /api/auth/password-reset/check",
            "POST /api/auth/password-reset/confirm",
            "GET /api/license");

    /** 처음 관리 계정 바꾸기 전(아이디가 아직 admin)에도 허용하는 요청. 비밀번호만 바꾸는 요청은 빼고 첫 로그인 변경을 넣는다. */
    static final Set<String> ALLOWED_BEFORE_INITIAL_ACCOUNT_CHANGE = Set.of(
            "POST /api/auth/login",
            "GET /api/auth/csrf",
            "GET /api/auth/me",
            "POST /api/auth/logout",
            "POST /api/auth/idle-logout",
            "POST /api/auth/initial-account",
            "POST /api/auth/password-reset/request",
            "POST /api/auth/password-reset/check",
            "POST /api/auth/password-reset/confirm",
            "GET /api/license");

    /**
     * 휴직 중(확정된 휴직 기간 안)에도 허용하는 요청(휴직 결정 7). 로그아웃(두 가지)과 CSRF 토큰, 같은 브라우저에서 다른 계정으로
     * 로그인하는 요청만 연다. 내 정보(/api/auth/me)는 막는다: 열어 두면 새로 고친 화면이 로그인된 것으로 보고 들어왔다가 다음
     * 요청마다 쫓겨난다. 막으면 화면이 이 코드를 보고 바로 로그인 화면에 안내를 띄운다.
     */
    static final Set<String> ALLOWED_DURING_ABSENCE = Set.of(
            "POST /api/auth/login",
            "GET /api/auth/csrf",
            "POST /api/auth/logout",
            "POST /api/auth/idle-logout",
            // 휴직자 세션이 남은 브라우저(화면은 로그인 화면으로 갔지만 서버 세션은 만료 전)에서도 재설정 링크로 비밀번호를 바꿀 수
            // 있게 연다. 막으면 재설정이 실패하고 그 화면에 세션 주인의 휴직 기간이 떴다(2026-11-20 점검 L2). 세 경로는 세션 주인을
            // 쓰지 않는 공개 기능이다
            "POST /api/auth/password-reset/request",
            "POST /api/auth/password-reset/check",
            "POST /api/auth/password-reset/confirm");

    private final CustomUserDetailsService userDetailsService;
    private final RestAuthEntryPoints authEntryPoints;
    private final AbsenceStatusLookup absenceLookup;
    private final SecurityContextHolderStrategy contextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();

    /** 휴직을 보지 않는 필터(휴직과 상관없는 테스트용) */
    public AccountStateFilter(CustomUserDetailsService userDetailsService,
                              RestAuthEntryPoints authEntryPoints) {
        this(userDetailsService, authEntryPoints, AbsenceStatusLookup.none());
    }

    public AccountStateFilter(CustomUserDetailsService userDetailsService,
                              RestAuthEntryPoints authEntryPoints,
                              AbsenceStatusLookup absenceLookup) {
        this.userDetailsService = userDetailsService;
        this.authEntryPoints = authEntryPoints;
        this.absenceLookup = absenceLookup;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 정적 자원(SPA)은 세션 조회가 필요 없음. 디코딩한 경로로 본다(/%61pi/... 로 이 검사를 건너뛰지 못하게)
        return !RequestPaths.of(request).startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        Authentication current = contextHolderStrategy.getContext().getAuthentication();
        if (current == null || !(current.getPrincipal() instanceof UserPrincipal sessionPrincipal)) {
            filterChain.doFilter(request, response);
            return;
        }

        UserPrincipal fresh = loadOrNull(sessionPrincipal.getId());
        if (fresh == null || !fresh.isEnabled()) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
            contextHolderStrategy.clearContext();
            authEntryPoints.authenticationEntryPoint().commence(request, response,
                    new InsufficientAuthenticationException("비활성화된 계정"));
            return;
        }

        String endpoint = request.getMethod() + " " + RequestPaths.of(request);
        // 휴직 중이면 켜져 있던 화면도 휴직 시작일부터 막는다(휴직 결정 7). 세션은 지우지 않는다: 여러 탭의 요청이 모두 같은
        // 안내(403 이 코드)를 받아 로그인 화면에 휴직 기간을 보이게 한다. 세션은 미사용 만료나 로그아웃으로 끝난다.
        // 조회는 (직원, 시작일) 색인을 쓰는 쿼리 한 번이다
        if (!ALLOWED_DURING_ABSENCE.contains(endpoint)) {
            Optional<LeaveOfAbsence> absence = absenceLookup.currentAbsence(fresh.getId());
            if (absence.isPresent()) {
                authEntryPoints.write(response, ErrorCode.ABSENCE_LOGIN_BLOCKED,
                        AbsenceStatusLookup.blockedMessage(absence.get()));
                return;
            }
        }
        // 처음 관리 계정은 비밀번호만 바꿔서는 풀리지 않는다(아이디도 바꿔야 한다). 그래서 이 검사를 먼저 한다
        if (fresh.isLoginIdChangeRequired()) {
            if (!ALLOWED_BEFORE_INITIAL_ACCOUNT_CHANGE.contains(endpoint)) {
                authEntryPoints.write(response, ErrorCode.INITIAL_ACCOUNT_CHANGE_REQUIRED);
                return;
            }
        } else if (fresh.isPasswordChangeRequired() && !ALLOWED_BEFORE_PASSWORD_CHANGE.contains(endpoint)) {
            authEntryPoints.write(response, ErrorCode.PASSWORD_CHANGE_REQUIRED);
            return;
        }

        UsernamePasswordAuthenticationToken refreshed = UsernamePasswordAuthenticationToken.authenticated(
                fresh, null, fresh.getAuthorities());
        refreshed.setDetails(current.getDetails());
        SecurityContext context = contextHolderStrategy.createEmptyContext();
        context.setAuthentication(refreshed);
        contextHolderStrategy.setContext(context);

        filterChain.doFilter(request, response);
    }

    private UserPrincipal loadOrNull(Long employeeId) {
        try {
            return (UserPrincipal) userDetailsService.loadById(employeeId);
        } catch (UsernameNotFoundException ex) {
            return null;
        }
    }
}
