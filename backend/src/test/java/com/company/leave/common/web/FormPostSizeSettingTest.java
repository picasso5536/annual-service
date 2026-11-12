package com.company.leave.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;

/**
 * 폼 본문 크기 설정(application.yml 의 server.tomcat.max-http-form-post-size): 요청 본문 1MB 제한({@link RequestBodyLimitFilter})을
 * Tomcat 이 직접 읽는 폼 본문(application/x-www-form-urlencoded)에도 똑같이 건다.
 * <p>근거: 2026-11-12 재점검 N3(길이를 숨긴 폼 본문은 필터의 1MB 세기를 거치지 않아 Tomcat 기본값 2MB 까지 읽혔다), 2026-11-12 점검 M2.
 */
@DisplayName("폼 본문 크기 설정")
class FormPostSizeSettingTest {

    // CSRF 검사가 _csrf 파라미터를 찾을 때 Tomcat 이 원래 요청에서 폼 본문을 읽어 필터가 셀 수 없다.
    // 설정이 빠지거나 필터 한도와 어긋나면 로그인 없이 더 큰 본문을 메모리에 올릴 수 있으므로 둘이 같은지 본다.
    @Test
    @DisplayName("Tomcat 이 읽는 폼 본문 한도는 요청 본문 한도와 같은 1MB 다")
    void formPostSizeEqualsRequestBodyLimit() throws IOException {
        // given: application.yml 을 읽은 Spring 환경
        StandardEnvironment env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);

        // when: 폼 본문 한도
        DataSize formLimit = DataSize.parse(env.getRequiredProperty("server.tomcat.max-http-form-post-size"));

        // then: 필터의 1MB 와 같다
        assertThat(formLimit.toBytes()).isEqualTo(RequestBodyLimitFilter.MAX_BODY_BYTES);
    }
}
