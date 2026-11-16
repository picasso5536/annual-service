package com.company.leave.config;

import java.util.regex.Pattern;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 자동 로그아웃 시간 설정 검사 = 앱이 켜질 때 환경변수 {@code SESSION_TIMEOUT} 이 "숫자 + 단위(m·h)" 모양인지 보고, 아니면 켜지 않는 방식이다.
 * <ul>
 *   <li>받는 모양: {@code 10m}(분), {@code 1h}(시간). 0 으로 시작하는 수·공백·다른 단위는 받지 않는다.</li>
 *   <li>단위 없는 수({@code 10})를 막는 까닭: Spring 은 이를 초로 읽어 10초 만에 로그아웃된다. 운영자가 "10분"으로 알고 적기 쉽다.</li>
 *   <li>값이 없으면(예전 .env, 로컬) 검사하지 않는다. application.yml 의 기본값 10m 을 쓴다.</li>
 *   <li>오류에는 설정 이름만 넣고 값은 넣지 않는다(다른 설정 오류와 같은 규칙).</li>
 * </ul>
 * 서버의 {@code setup.sh} 도 같은 모양을 켜기 전에 검사한다({@code install-common.sh} 의 {@code check_session_timeout}).
 * 등록: META-INF/spring.factories 의 {@code org.springframework.boot.EnvironmentPostProcessor}.
 */
public class SessionTimeoutSettingCheck implements EnvironmentPostProcessor, Ordered {

    /** 검사하는 설정 이름(.env → docker-compose.prod.yml → 환경변수) */
    static final String SETTING = "SESSION_TIMEOUT";

    /** 1 이상의 정수 + m(분) 또는 h(시간). setup.sh 의 검사와 같은 식 */
    static final Pattern FORMAT = Pattern.compile("^[1-9][0-9]*[mh]$");

    @Override
    public int getOrder() {
        // 설정 파일과 ENC 풀기(ConfigDecryptingEnvironmentPostProcessor) 뒤
        return ConfigDataEnvironmentPostProcessor.ORDER + 2;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        check(environment.getProperty(SETTING));
    }

    /** 값이 있으면 모양을 본다. 틀리면 설정 이름만 담은 오류로 앱을 멈춘다 */
    static void check(String value) {
        if (value == null || FORMAT.matcher(value).matches()) {
            return;
        }
        throw new IllegalStateException("설정 " + SETTING + " 의 형식이 올바르지 않습니다. 숫자 뒤에 m(분) 또는 h(시간)을 붙여 "
                + "10m, 1h 처럼 적습니다(단위 없는 숫자는 초로 읽혀 쓸 수 없습니다). .env 를 고친 뒤 "
                + "docker compose -f docker-compose.prod.yml up -d 로 다시 켜세요");
    }
}
