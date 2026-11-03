package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * 메일 STARTTLS 설정(application.yml): STARTTLS 를 켠 곳에서는 "꼭" 쓰게 해, 암호화가 안 될 때 평문으로 보내지 않는다.
 * 따로 정하지 않으면 MAIL_STARTTLS_REQUIRED 는 MAIL_STARTTLS 를 따른다(운영 compose 는 true, 로컬·testenv 는 false).
 * <p>근거: 2026-11-03 ZAP Active Scan Z3(docs/decisions/2026-11-03-zap-active-scan.md), docs/operations/DEPLOY.md 6-1-1.
 */
@DisplayName("메일 STARTTLS 설정")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MailStartTlsSettingTest {

    private static final String ENABLE = "spring.mail.properties.mail.smtp.starttls.enable";
    private static final String REQUIRED = "spring.mail.properties.mail.smtp.starttls.required";

    /** 환경 변수 값을 앞에 두고 application.yml 을 읽은 Spring 환경. */
    private static StandardEnvironment environment(Map<String, Object> variables) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);
        return env;
    }

    // 운영 compose 는 MAIL_STARTTLS=true 만 넘긴다. 그것만으로 "꼭"이 되어야 다운그레이드(STARTTLS 지우기)에 평문이 나가지 않는다
    @Test
    void STARTTLS_를_켜면_따로_정하지_않아도_꼭_쓰게_된다() throws IOException {
        // given: 운영 compose 처럼 MAIL_STARTTLS=true 만 있음
        StandardEnvironment env = environment(Map.of("MAIL_STARTTLS", "true"));

        // when & then: 켬 + 꼭
        assertThat(env.getProperty(ENABLE)).isEqualTo("true");
        assertThat(env.getProperty(REQUIRED)).isEqualTo("true");
    }

    // 로컬 개발·testenv(mailpit)는 암호화를 지원하지 않아 꺼 둔다. 새 설정 때문에 메일이 막히면 안 된다
    @Test
    void 아무것도_정하지_않으면_지금처럼_끈_채로_보낸다() throws IOException {
        // given: 환경 변수 없음(인텔리제이 로컬 실행)
        StandardEnvironment env = environment(Map.of());

        // when & then: 끔, 꼭도 아님
        assertThat(env.getProperty(ENABLE)).isEqualTo("false");
        assertThat(env.getProperty(REQUIRED)).isEqualTo("false");
    }

    // 회사 SMTP 가 STARTTLS 를 지원하지 않을 때만 쓰는 탈출구(DEPLOY.md 안내). 켬은 그대로 두고 꼭만 끌 수 있어야 한다
    @Test
    void 꼭_쓰기만_따로_끌_수_있다() throws IOException {
        // given: 켬 + 꼭 쓰기만 끔
        StandardEnvironment env = environment(Map.of("MAIL_STARTTLS", "true", "MAIL_STARTTLS_REQUIRED", "false"));

        // when & then: 켬, 꼭 아님(서버가 주면 암호화, 안 주면 평문)
        assertThat(env.getProperty(ENABLE)).isEqualTo("true");
        assertThat(env.getProperty(REQUIRED)).isEqualTo("false");
    }
}
