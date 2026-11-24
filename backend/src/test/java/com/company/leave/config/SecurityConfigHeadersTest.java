package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import java.util.List;
import org.apache.tomcat.util.http.Rfc6265CookieProcessor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;

/**
 * 보안 응답 헤더와 XSRF-TOKEN 쿠키({@link SecurityConfig}).
 * <p>지키는 규칙: CSP 에 default-src 로 대신 정해지지 않는 form-action 을 적는다(ZAP Z4), XSRF-TOKEN 쿠키는 SameSite=Lax 이고
 * 화면이 읽어야 하므로 HttpOnly 가 없으며, Secure 는 HTTPS 요청일 때만 붙는다(ZAP Z5).
 * <p>근거: docs/decisions/2026-11-03-zap-active-scan.md Z4·Z5, docs/developer/developer-reference.html 6-6(CSRF, CORS, 보안 헤더).
 */
@DisplayName("보안 응답 헤더·XSRF-TOKEN 쿠키")
class SecurityConfigHeadersTest {

    // ZAP Z4: form-action 이 없으면 주입된 form 이 입력을 다른 사이트로 보낼 수 있다(default-src 가 대신하지 않음).
    // 다른 지시어를 지우거나 스크립트를 느슨하게 바꾸면 기존 방어가 사라지므로 함께 본다.
    @Test
    @DisplayName("CSP 에 form action self 가 있고 기존 지시어도 그대로다")
    void cspHasFormActionSelfAndKeepsExistingDirectives() {
        // given: 응답 헤더에 쓰는 CSP 값
        List<String> directives = Arrays.stream(SecurityConfig.CONTENT_SECURITY_POLICY.split(";"))
                .map(String::trim).toList();

        // then: form-action 'self' 가 있고, 스크립트는 같은 출처만·eval 없음, 다른 사이트에 끼워 넣기 금지
        assertThat(directives).contains("form-action 'self'", "default-src 'self'", "script-src 'self'",
                "object-src 'none'", "base-uri 'self'", "frame-ancestors 'none'");
        assertThat(SecurityConfig.CONTENT_SECURITY_POLICY).doesNotContain("unsafe-eval");
    }

    // ZAP Z5: SameSite 가 없으면 브라우저 기본값에 맡기게 된다. 세션 쿠키와 같은 Lax 로 정해 둔다.
    // 화면(axios)이 이 쿠키를 읽어 X-XSRF-TOKEN 헤더로 보내므로 HttpOnly 가 붙으면 모든 저장이 403 이 된다.
    @Test
    @DisplayName("XSRF TOKEN 쿠키는 SameSite Lax 이고 HttpOnly 가 없다")
    void xsrfTokenCookieIsSameSiteLaxWithoutHttpOnly() {
        // given: 쿠키 저장소와 HTTP 요청
        CookieCsrfTokenRepository repository = SecurityConfig.xsrfCookieRepository();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        CsrfToken token = repository.generateToken(request);

        // when: 토큰을 쿠키로 내려보낸다
        repository.saveToken(token, request, response);

        // then: Tomcat 이 실제로 쓰는 Set-Cookie 머리글은 XSRF-TOKEN=값, SameSite=Lax, HttpOnly·Secure 없음(HTTP 요청)
        String setCookie = tomcatSetCookieHeader(response, request);
        assertThat(setCookie).startsWith("XSRF-TOKEN=" + token.getToken()).contains("SameSite=Lax")
                .doesNotContain("HttpOnly").doesNotContain("Secure");
    }

    // Secure 는 예전처럼 요청이 HTTPS 일 때 붙는다(운영 Caddy 뒤, forward-headers 로 HTTPS 로 보임). 바꾸지 않았는지 본다.
    @Test
    @DisplayName("HTTPS 요청이면 Secure 도 붙는다")
    void httpsRequestAddsSecure() {
        // given: HTTPS 요청
        CookieCsrfTokenRepository repository = SecurityConfig.xsrfCookieRepository();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSecure(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when: 토큰을 쿠키로 내려보낸다
        repository.saveToken(repository.generateToken(request), request, response);

        // then: Secure 와 SameSite=Lax
        assertThat(tomcatSetCookieHeader(response, request)).contains("Secure").contains("SameSite=Lax");
    }

    /**
     * 저장소가 응답에 넣은 XSRF-TOKEN 쿠키를 Tomcat 의 쿠키 처리기로 Set-Cookie 머리글 글자로 바꾼다. MockHttpServletResponse 의
     * 머리글은 SameSite 같은 쿠키 속성을 빼고 적어서, 실제로 브라우저가 받는 글자는 이렇게 봐야 한다.
     */
    private static String tomcatSetCookieHeader(MockHttpServletResponse response, MockHttpServletRequest request) {
        Cookie cookie = response.getCookie("XSRF-TOKEN");
        assertThat(cookie).isNotNull();
        return new Rfc6265CookieProcessor().generateHeader(cookie, request);
    }
}
