package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 보안 응답 헤더({@link SecurityConfig}).
 * <p>지키는 규칙: CSP 에 default-src 로 대신 정해지지 않는 form-action 을 적는다(ZAP Z4).
 * <p>근거: docs/decisions/2026-11-03-zap-active-scan.md Z4, docs/security/SECURITY.md 6장.
 */
@DisplayName("보안 응답 헤더")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SecurityConfigHeadersTest {

    // ZAP Z4: form-action 이 없으면 주입된 form 이 입력을 다른 사이트로 보낼 수 있다(default-src 가 대신하지 않음).
    // 다른 지시어를 지우거나 스크립트를 느슨하게 바꾸면 기존 방어가 사라지므로 함께 본다.
    @Test
    void CSP_에_form_action_self_가_있고_기존_지시어도_그대로다() {
        // given: 응답 헤더에 쓰는 CSP 값
        List<String> directives = Arrays.stream(SecurityConfig.CONTENT_SECURITY_POLICY.split(";"))
                .map(String::trim).toList();

        // then: form-action 'self' 가 있고, 스크립트는 같은 출처만·eval 없음, 다른 사이트에 끼워 넣기 금지
        assertThat(directives).contains("form-action 'self'", "default-src 'self'", "script-src 'self'",
                "object-src 'none'", "base-uri 'self'", "frame-ancestors 'none'");
        assertThat(SecurityConfig.CONTENT_SECURITY_POLICY).doesNotContain("unsafe-eval");
    }
}
