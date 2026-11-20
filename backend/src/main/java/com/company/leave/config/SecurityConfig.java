package com.company.leave.config;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.common.web.RequestBodyLimitFilter;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.AccountStateFilter;
import com.company.leave.security.CustomUserDetailsService;
import com.company.leave.security.RestAuthEntryPoints;
import com.company.leave.security.SessionTolerantSecurityContextRepository;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private static final String[] PUBLIC_PATHS = {
            "/api/auth/login",
            "/api/auth/csrf",
            "/api/auth/password-reset/**",
            "/api/license",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/actuator/health",
    };

    /** 시스템 관리자만 여는 액추에이터 경로. 하위 경로(/actuator/info/…)도 같은 규칙으로 막는다 */
    static final String[] ACTUATOR_INFO_PATHS = {
            "/actuator/info",
            "/actuator/info/**",
    };

    /** 인사관리자 이상만 POST 할 수 있는 직원 엑셀 가져오기 경로(2026-11-20 점검 M2). 하위 경로도 같은 규칙으로 막는다 */
    static final String[] IMPORT_UPLOAD_PATHS = {
            RequestBodyLimitFilter.UPLOAD_PATH,
            RequestBodyLimitFilter.UPLOAD_PATH + "/**",
    };

    /**
     * 응답 헤더 Content-Security-Policy.
     * <p>form-action 은 default-src 로 대신 정해지지 않는 지시어라 따로 적는다(2026-11-03 ZAP Z4 "Failure to Define Directive
     * with No Fallback"). 화면의 form 은 모두 action 없이 onSubmit 에서 막고 API 를 부르므로 'self' 로 충분하고, 주입된 form 이
     * 다른 사이트로 입력을 보내는 것을 막는다. frame-ancestors·base-uri 도 같은 까닭으로 따로 적어 두었다.
     * style-src 'unsafe-inline' 은 UI 라이브러리(Radix 등)의 인라인 style 때문에 둔다(결정 문서 "하지 않음").
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
            + "script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' data:; "
            + "font-src 'self' data:; "
            + "connect-src 'self'; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "frame-ancestors 'none'; "
            + "form-action 'self'";

    private final RestAuthEntryPoints authEntryPoints;
    private final CustomUserDetailsService userDetailsService;
    private final Environment environment;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           SecurityContextRepository securityContextRepository,
                                           CsrfTokenRepository csrfTokenRepository,
                                           ObjectProvider<AbsenceStatusLookup> absenceLookup) throws Exception {
        http
                // SPA 방식 CSRF: XSRF-TOKEN 쿠키로 발급 → 프론트가 X-XSRF-TOKEN 헤더로 전송.
                // 저장소는 로그인/로그아웃 시 토큰 교체에도 쓰도록 빈으로 공유(spa() 의 기본 저장소와 동일 설정).
                .csrf(csrf -> csrf
                        .spa()
                        .csrfTokenRepository(csrfTokenRepository))
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                // 로그인 API 가 세션에 명시 저장하는 저장소와 동일 인스턴스로 요청마다 인증을 복원
                .securityContext(sc -> sc.securityContextRepository(securityContextRepository))
                .headers(headers -> headers
                        // 기본(X-Frame-Options:DENY, X-Content-Type-Options:nosniff, HSTS-over-HTTPS)에 더해
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(rp -> rp.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Permissions-Policy", "geolocation=(), microphone=(), camera=()")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        // 앱 이름·설명·빌드 시각(/actuator/info)은 로그인한 시스템 관리자만. 권한 상속상 SYSTEM_ADMIN 이 맨 위라
                        // 인사관리자 이하는 403, 로그인하지 않으면 401. /actuator/health 는 위 공개 목록(컨테이너 상태 검사)
                        .requestMatchers(ACTUATOR_INFO_PATHS).hasRole(Role.SYSTEM_ADMIN.name())
                        // 직원 엑셀 가져오기(multipart, 최대 8MB)는 인사관리자 이상만. 메서드의 @PreAuthorize 는 DispatcherServlet 이
                        // multipart 를 메모리에 다 읽은 뒤에야 돌아, 사원도 요청마다 8MB 를 올리게 할 수 있었다(2026-11-20 점검 M2).
                        // 여기서 막으면 본문을 읽기 전에 403 이다. 시스템 관리자는 권한 상속으로 통과한다. 하위 경로도 같은 규칙
                        .requestMatchers(HttpMethod.POST, IMPORT_UPLOAD_PATHS).hasRole(Role.HR_ADMIN.name())
                        .requestMatchers("/api/**").authenticated()
                        // 정적 프론트엔드(SPA)·자원은 공개
                        .anyRequest().permitAll())
                // 로그인 뒤 "원래 가려던 요청"으로 돌려보내는 기능은 쓰지 않는다(SPA 가 직접 이동).
                // 켜 두면 로그인 안 한 GET /api/... 마다 세션(spring_session 행)이 하나씩 생긴다(Fable 점검 2026-11-12 L1).
                .requestCache(cache -> cache.disable())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authEntryPoints.authenticationEntryPoint())
                        .accessDeniedHandler(authEntryPoints.accessDeniedHandler()))
                // 세션 인증 사용자의 재직 상태·역할·휴직 여부를 매 요청 DB 로 재확인 (인가 판단 전).
                // 휴직 조회 빈이 없는 테스트 설정에서는 휴직을 보지 않는다
                .addFilterBefore(new AccountStateFilter(userDetailsService, authEntryPoints,
                                absenceLookup.getIfAvailable(AbsenceStatusLookup::none)),
                        AnonymousAuthenticationFilter.class);
        return http.build();
    }

    /**
     * 요청 속성 + HttpSession(=Spring Session JDBC) 저장소(Spring Security 기본 구성과 동일)에,
     * 역직렬화할 수 없는 세션은 폐기하고 미인증 처리하는 보호막을 씌운다.
     */
    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new SessionTolerantSecurityContextRepository(new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(),
                new HttpSessionSecurityContextRepository()));
    }

    /** 권한 상속: 시스템 관리자 > 인사관리자 > 팀장 > 사원. @PreAuthorize 의 hasRole 이 상위 권한도 통과시킨다. */
    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy(Role.hierarchy());
    }

    /** csrf.spa() 가 쓰는 것과 같은 쿠키 저장소(XSRF-TOKEN, JS 읽기 허용). */
    @Bean
    public CsrfTokenRepository csrfTokenRepository() {
        return xsrfCookieRepository();
    }

    /**
     * XSRF-TOKEN 쿠키 저장소.
     * <ul>
     *   <li>HttpOnly 를 끈다: 화면(axios)이 쿠키 값을 읽어 X-XSRF-TOKEN 헤더로 보내야 하는 방식이다(ZAP "No HttpOnly" 는 의도).</li>
     *   <li>SameSite=Lax: 다른 사이트에서 시작한 요청(이미지·form POST 등)에는 이 쿠키를 싣지 않는다. 세션 쿠키와 같은 값
     *       (2026-11-03 ZAP Z5 "Cookie without SameSite Attribute"). 같은 사이트의 화면·링크로 여는 것은 그대로다.</li>
     *   <li>Secure 는 기본 그대로(HTTPS 요청이면 붙음).</li>
     * </ul>
     */
    static CookieCsrfTokenRepository xsrfCookieRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
        return repository;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        String origins = environment.getProperty("app.cors.allowed-origins",
                "http://localhost:5173");
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("Content-Disposition"));
        // 프론트는 같은 출처(운영: Caddy 뒤 동일 도메인, 개발: Vite 프록시)로만 호출하므로
        // 교차 출처 쿠키 자격증명을 허용할 필요 없음 → false (CWE-942 완화)
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }
}
