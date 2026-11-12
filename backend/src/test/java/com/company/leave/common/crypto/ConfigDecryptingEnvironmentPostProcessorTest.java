package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * 앱이 켜질 때 설정값의 ENC(…) 를 푸는 처리: 환경변수(.env)·secret 파일(configtree)·yml 어디서 와도 풀고,
 * 자리표시자(${DB_NAME})로 이어지며, 평문은 그대로, 키가 없거나 안 풀리면 설정 이름만 알리고 켜지지 않는다.
 * 마스터 키는 master_key 가 없으면 예전 이름 data_key 로 읽는다(application.yml).
 * 근거: docs/decisions/2026-11-12-config-encryption.md
 */
@DisplayName("설정값 ENC 풀기")
class ConfigDecryptingEnvironmentPostProcessorTest {

    private static final String OTHER_KEY = "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100";

    private final ConfigCipher cipher = ConfigCipher.fromMasterKey(DataKeysTest.KEY);
    private final ConfigDecryptingEnvironmentPostProcessor processor =
            new ConfigDecryptingEnvironmentPostProcessor(Supplier::get);

    @TempDir
    Path secrets;

    // 운영의 기본 흐름: .env 의 DB 이름·메일 계정과 secret 파일의 DB 비밀번호가 암호문이고, yml 이 그것을 자리표시자로 가져다 쓴다
    @Test
    @DisplayName("환경변수와 secret 파일의 ENC 를 풀고 자리표시자로 이어 쓴다")
    void decryptsEnvAndSecretFilesThroughPlaceholders() throws IOException {
        // given: secret 파일(master_key, 끝 줄바꿈 있는 db_password), .env 로 넘어온 환경변수, prod yml 같은 자리표시자
        StandardEnvironment env = emptyEnvironment();
        Files.writeString(secrets.resolve("master_key"), DataKeysTest.KEY + "\n");
        Files.writeString(secrets.resolve("db_password"), cipher.encrypt("S3cret-pw") + "\n");
        env.getPropertySources().addLast(new ConfigTreePropertySource("configtree", secrets,
                ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE));
        env.getPropertySources().addLast(new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "DB_NAME", cipher.encrypt("annual_leave"),
                "DB_USERNAME", cipher.encrypt("leave"),
                "MAIL_FROM", "no-reply@example.com")));
        env.getPropertySources().addLast(new MapPropertySource("prod-yml", Map.of(
                MasterKey.PROPERTY, "${master_key}",
                "spring.datasource.url", "jdbc:postgresql://postgres:5432/${DB_NAME}",
                "spring.datasource.username", "${DB_USERNAME}",
                "spring.datasource.password", "${db_password}",
                "app.mail.from", "${MAIL_FROM}")));

        // when: 앱이 켜질 때처럼 처리한다
        processor.postProcessEnvironment(env, null);

        // then: 푼 값으로 이어지고, 평문(MAIL_FROM)은 그대로다
        assertThat(env.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://postgres:5432/annual_leave");
        assertThat(env.getProperty("spring.datasource.username")).isEqualTo("leave");
        assertThat(env.getProperty("spring.datasource.password")).isEqualTo("S3cret-pw");
        assertThat(env.getProperty("app.mail.from")).isEqualTo("no-reply@example.com");
    }

    // 환경변수는 SPRING_MAIL_USERNAME → spring.mail.username 처럼 이름을 바꿔 묶인다. 푼 값도 같은 규칙을 따라야 한다
    @Test
    @DisplayName("환경변수 이름 규칙(SPRING_MAIL_USERNAME)으로 묶을 때도 푼 값이 쓰인다")
    void decryptedEnvValueBindsThroughRelaxedNames() {
        // given: 스프링 설정 이름을 환경변수 모양으로 준 ENC
        StandardEnvironment env = environmentWithKey(DataKeysTest.KEY);
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "SPRING_MAIL_USERNAME", cipher.encrypt("mailer@example.com"))));
        ConfigurationPropertySources.attach(env);

        // when: 처리한 뒤 설정 이름으로 묶는다
        processor.postProcessEnvironment(env, null);
        String bound = Binder.get(env).bind("spring.mail.username", String.class).get();

        // then: 푼 값
        assertThat(bound).isEqualTo("mailer@example.com");
    }

    // 풀어 넣은 값이 더 높은 출처(명령 인자 등)의 평문을 덮으면 운영자가 바꾼 값이 무시된다
    @Test
    @DisplayName("더 우선하는 출처의 평문은 아래 출처의 ENC 를 푼 값보다 앞선다")
    void higherPrioritySourceStillWins() {
        // given: 위에는 평문, 아래에는 ENC
        StandardEnvironment env = environmentWithKey(DataKeysTest.KEY);
        env.getPropertySources().addFirst(new MapPropertySource("yml", Map.of("MAIL_USERNAME", cipher.encrypt("low"))));
        env.getPropertySources().addFirst(new MapPropertySource("commandLine", Map.of("MAIL_USERNAME", "high")));

        // when: 처리한다
        processor.postProcessEnvironment(env, null);

        // then: 위의 평문
        assertThat(env.getProperty("MAIL_USERNAME")).isEqualTo("high");
    }

    // 키 파일을 빠뜨리고 켜면 암호문 그대로 DB 에 접속하려다 알기 어려운 오류가 난다. 어느 설정인지 알려 주고 바로 멈춘다
    @Test
    @DisplayName("마스터 키 없이 ENC 가 있으면 설정 이름만 알리고 켜지지 않는다")
    void failsWithNameOnlyWhenKeyMissing() {
        // given: 키가 없는 환경의 ENC
        StandardEnvironment env = emptyEnvironment();
        String enc = cipher.encrypt("leave");
        env.getPropertySources().addLast(new MapPropertySource("env", Map.of("DB_USERNAME", enc)));

        // when & then: 설정 이름과 키 이름은 있고, 값(평문·암호문)은 없다
        assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_USERNAME")
                .hasMessageContaining("master_key")
                .hasMessageNotContaining("leave")
                .hasMessageNotContaining(enc);
    }

    // 다른 서버의 .env 를 가져왔거나 master_key 를 잘못 바꿨을 때. 틀린 값으로 켜지면 안 된다
    @Test
    @DisplayName("다른 키로 만든 ENC 나 깨진 ENC 는 설정 이름을 알리며 실패한다")
    void failsForOtherKeyOrBrokenValue() {
        // given: 다른 키로 만든 값, 끝이 잘린 값
        StandardEnvironment otherKey = environmentWithKey(DataKeysTest.KEY);
        otherKey.getPropertySources().addLast(new MapPropertySource("env", Map.of(
                "MAIL_FROM", ConfigCipher.fromMasterKey(OTHER_KEY).encrypt("hr@example.com"))));
        StandardEnvironment broken = environmentWithKey(DataKeysTest.KEY);
        String enc = cipher.encrypt("hr@example.com");
        broken.getPropertySources().addLast(new MapPropertySource("env", Map.of(
                "holiday_api_key", enc.substring(0, enc.length() - 5))));

        // when & then: 둘 다 실패, 이름은 있고 평문은 없다
        assertThatThrownBy(() -> processor.postProcessEnvironment(otherKey, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_FROM")
                .hasMessageNotContaining("hr@example.com");
        assertThatThrownBy(() -> processor.postProcessEnvironment(broken, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holiday_api_key")
                .hasMessageNotContaining("hr@example.com");
    }

    // 로컬 개발(application-secret.yml)과 ENC 를 쓰지 않는 설치는 키 없이도 지금처럼 켜져야 한다
    @Test
    @DisplayName("ENC 가 하나도 없으면 키가 없어도 아무것도 바꾸지 않는다")
    void doesNothingWithoutEncValues() {
        // given: 평문만 있는 환경(키 없음)
        StandardEnvironment env = emptyEnvironment();
        env.getPropertySources().addLast(new MapPropertySource("env", Map.of("DB_USERNAME", "leave")));
        int before = env.getPropertySources().size();

        // when: 처리한다
        processor.postProcessEnvironment(env, null);

        // then: 출처 수와 값이 그대로
        assertThat(env.getPropertySources().size()).isEqualTo(before);
        assertThat(env.getProperty("DB_USERNAME")).isEqualTo("leave");
    }

    // 2026-11-12 이름 변경 전 설치는 secret 파일이 data_key 하나뿐이다. 그대로 켜지고 ENC 도 그 키로 풀려야 한다
    @Test
    @DisplayName("master_key 가 없으면 예전 data_key 로 읽는다(실제 application.yml)")
    void fallsBackToDataKeyThroughApplicationYml() throws IOException {
        // given: 실제 application.yml, secret 파일은 data_key 만 있음
        StandardEnvironment env = emptyEnvironment();
        Files.writeString(secrets.resolve("data_key"), DataKeysTest.KEY);
        Files.writeString(secrets.resolve("holiday_api_key"), cipher.encrypt("holiday-key-123"));
        env.getPropertySources().addLast(new ConfigTreePropertySource("configtree", secrets));
        new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);

        // when: 처리한다
        processor.postProcessEnvironment(env, null);

        // then: 마스터 키는 data_key 값이고, ENC 도 풀렸다
        assertThat(MasterKey.read(env)).isEqualTo(DataKeysTest.KEY);
        assertThat(env.getProperty("holiday_api_key")).isEqualTo("holiday-key-123");
    }

    // 두 이름이 다 있으면 새 이름이 이긴다. 예전 data_key 는 지우지 않고 두므로(사용자 규칙) 이 순서가 중요하다
    @Test
    @DisplayName("master_key 와 data_key 가 둘 다 있으면 master_key 를 쓴다")
    void prefersMasterKeyOverDataKey() throws IOException {
        // given: 두 파일의 값이 다르다
        StandardEnvironment env = emptyEnvironment();
        Files.writeString(secrets.resolve("master_key"), DataKeysTest.KEY);
        Files.writeString(secrets.resolve("data_key"), OTHER_KEY);
        env.getPropertySources().addLast(new ConfigTreePropertySource("configtree", secrets));
        new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);

        // when & then: master_key 값
        assertThat(MasterKey.read(env)).isEqualTo(DataKeysTest.KEY);
    }

    private static StandardEnvironment emptyEnvironment() {
        StandardEnvironment env = new StandardEnvironment();
        // 이 PC 의 실제 환경변수·시스템 속성이 섞이지 않게 비운다
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        return env;
    }

    private static StandardEnvironment environmentWithKey(String key) {
        StandardEnvironment env = emptyEnvironment();
        env.getPropertySources().addLast(new MapPropertySource("secret-yml", Map.of(MasterKey.PROPERTY, key)));
        return env;
    }
}
