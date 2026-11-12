package com.company.leave.common.crypto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * 운영 설정값 풀기 = 앱이 켜질 때 모든 설정 출처에서 {@code ENC(…)} 값을 찾아 풀고, 푼 값을 담은 출처를 원래 출처
 * 바로 앞에 끼워 넣는 방식이다.
 * <ul>
 *   <li>출처: .env 로 넘어온 환경변수, configtree secret 파일(/run/secrets), yml, 명령 인자 등 이름을 셀 수 있는 모든 출처.</li>
 *   <li>원래 출처를 감싸지 않고 바로 앞에 끼운다. 감싸면 환경변수의 느슨한 이름 맞추기(SPRING_DATASOURCE_URL 등)가 깨진다.
 *       환경변수에서 푼 값은 같은 종류(SystemEnvironmentPropertySource)에 담아 그 규칙을 그대로 쓴다.</li>
 *   <li>바로 앞에 끼우므로 우선순위는 그대로다. {@code ${DB_NAME}} 같은 자리표시자도 푼 값으로 이어진다.</li>
 *   <li>{@code ENC(} 로 시작하지 않는 값은 평문 그대로 둔다(로컬 application-secret.yml, 예전 .env).</li>
 *   <li>{@code ENC(…)} 가 있는데 마스터 키가 없거나 풀리지 않으면 앱을 켜지 않는다. 오류에는 설정 이름만 넣고 값은 넣지 않는다.</li>
 * </ul>
 * 등록: META-INF/spring.factories 의 {@code org.springframework.boot.EnvironmentPostProcessor}(Boot 4.1).
 * 설정 파일을 모두 읽은 뒤(ConfigDataEnvironmentPostProcessor 다음) 돈다.
 * 결정: docs/decisions/2026-11-12-config-encryption.md
 */
public class ConfigDecryptingEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** 설정 파일(yml·configtree)을 다 읽은 바로 뒤 */
    public static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 1;

    /** 끼워 넣는 출처 이름 앞붙이 */
    static final String SOURCE_PREFIX = "decrypted:";

    private final Log log;

    public ConfigDecryptingEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(ConfigDecryptingEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<Found> found = findEncrypted(environment);
        if (found.isEmpty()) {
            return;
        }
        List<String> names = found.stream().flatMap(f -> f.values().keySet().stream()).distinct().toList();
        ConfigCipher cipher = cipher(environment, names);
        for (Found f : found) {
            Map<String, Object> plain = new LinkedHashMap<>();
            f.values().forEach((name, value) -> plain.put(name, decrypt(cipher, f.source(), name, value)));
            String overlayName = SOURCE_PREFIX + f.source().getName();
            PropertySource<?> overlay = f.source() instanceof SystemEnvironmentPropertySource
                    ? new SystemEnvironmentPropertySource(overlayName, plain)
                    : new MapPropertySource(overlayName, plain);
            environment.getPropertySources().addBefore(f.source().getName(), overlay);
        }
        // 이름만 남긴다(값은 남기지 않는다)
        log.info("암호화된 설정 " + names.size() + "개를 풀었습니다: " + String.join(", ", names));
    }

    /** 출처마다 ENC 값(이름 → 암호문). 이미 끼운 출처(같은 환경에서 두 번 돌 때)는 건너뛴다 */
    private static List<Found> findEncrypted(ConfigurableEnvironment environment) {
        List<Found> found = new ArrayList<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!(source instanceof EnumerablePropertySource<?> enumerable)
                    || source.getName().startsWith(SOURCE_PREFIX)
                    || environment.getPropertySources().contains(SOURCE_PREFIX + source.getName())) {
                continue;
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (String name : enumerable.getPropertyNames()) {
                String text = text(enumerable.getProperty(name));
                if (ConfigCipher.isEncrypted(text)) {
                    values.put(name, text);
                }
            }
            if (!values.isEmpty()) {
                found.add(new Found(enumerable, values));
            }
        }
        return found;
    }

    private static String text(Object value) {
        Object raw = value instanceof OriginTrackedValue tracked ? tracked.getValue() : value;
        // configtree 파일 값은 String 이 아닌 CharSequence 다
        return raw instanceof CharSequence chars ? chars.toString() : null;
    }

    private static ConfigCipher cipher(ConfigurableEnvironment environment, List<String> names) {
        String key = MasterKey.read(environment);
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("암호화된 설정(ENC)이 있는데 마스터 키(secret 파일 master_key 또는 환경변수 MASTER_KEY)가 "
                    + "없습니다. 설정: " + String.join(", ", names));
        }
        try {
            return ConfigCipher.fromMasterKey(key);
        } catch (IllegalStateException e) {
            // 키 형식 오류 문장에는 키 값이 들어 있지 않다(MasterKey.parse)
            throw new IllegalStateException("암호화된 설정(ENC)을 풀 마스터 키가 올바르지 않습니다: " + e.getMessage()
                    + ". 설정: " + String.join(", ", names));
        }
    }

    private static String decrypt(ConfigCipher cipher, PropertySource<?> source, String name, String value) {
        try {
            return cipher.decrypt(value);
        } catch (RuntimeException e) {
            // 원인 예외는 붙이지 않는다(값 조각이 메시지에 섞일 수 있다)
            throw new IllegalStateException("설정 '" + name + "'(" + source.getName() + ")의 암호화 값(ENC)을 풀지 못했습니다: "
                    + e.getMessage() + ". 이 값을 만들 때 쓴 마스터 키와 지금 master_key 가 같은지, 값이 잘리지 않았는지 확인하세요");
        }
    }

    private record Found(EnumerablePropertySource<?> source, Map<String, String> values) {
    }
}
