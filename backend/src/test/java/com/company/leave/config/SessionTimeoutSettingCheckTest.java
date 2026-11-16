package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

/**
 * 자동 로그아웃 시간 설정 검사({@link SessionTimeoutSettingCheck}).
 * <p>지키는 규칙: 운영 .env 의 SESSION_TIMEOUT 은 숫자 + m(분)·h(시간) 모양만 받고, 단위 없는 숫자 등 틀린 값이면 앱이 켜지지 않는다.
 * 값이 없으면(예전 .env·로컬) 기본 10m 으로 켜진다. 오류에는 설정 이름만 넣고 값은 넣지 않는다.
 * <p>근거: 2026-11-16 사용자 결정(SESSION_TIMEOUT 을 .env 로 바꿀 수 있게, 단위 필수), install-common.sh 의 check_session_timeout 과 같은 식.
 */
@DisplayName("자동 로그아웃 시간 설정 검사")
class SessionTimeoutSettingCheckTest {

    private final SessionTimeoutSettingCheck check = new SessionTimeoutSettingCheck();

    // 운영자가 적을 대표 모양(분·시간)은 그대로 켜져야 한다. 막히면 설정을 바꾼 서버가 켜지지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"10m", "30m", "1h", "120m"})
    @DisplayName("숫자 뒤에 m 이나 h 를 붙인 값은 통과한다")
    void acceptsMinutesAndHours(String value) {
        // given: .env 에서 넘어온 단위 붙은 값
        MockEnvironment environment = new MockEnvironment().withProperty("SESSION_TIMEOUT", value);

        // when & then: 앱이 그대로 켜진다
        assertThatCode(() -> check.postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }

    // 2026-11-16 전에 만든 .env 에는 이 줄이 없다. 그때도 기본 10m 으로 켜져야 한다.
    @Test
    @DisplayName("값이 없으면 검사하지 않고 기본값으로 켜진다")
    void skipsWhenNotSet() {
        // given: SESSION_TIMEOUT 이 없는 환경(예전 .env, 로컬)
        MockEnvironment environment = new MockEnvironment();

        // when & then: 오류 없이 지나간다
        assertThatCode(() -> check.postProcessEnvironment(environment, null)).doesNotThrowAnyException();
    }

    // 비정상 값: 단위 없는 10 은 Spring 이 10초로 읽어 모두가 10초마다 로그아웃된다. 0·초 단위·일 단위·공백·빈 값도 같은 식으로 막는다.
    @ParameterizedTest
    @ValueSource(strings = {"10", "0m", "010m", "10s", "1d", "10 m", "10M", ""})
    @DisplayName("단위가 없거나 모양이 틀린 값이면 설정 이름만 담은 오류로 멈춘다")
    void rejectsMalformedValueNamingOnlyTheSetting(String value) {
        // given: 형식이 틀린 SESSION_TIMEOUT
        MockEnvironment environment = new MockEnvironment().withProperty("SESSION_TIMEOUT", value);

        // when & then: 설정 이름과 고치는 법을 담은 오류로 앱이 켜지지 않는다.
        // 문장은 받은 값과 상관없이 늘 같다(다른 틀린 값 "abc" 의 문장과 같음 = 값이 문장에 섞이지 않음)
        assertThatThrownBy(() -> check.postProcessEnvironment(environment, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SESSION_TIMEOUT")
                .hasMessageContaining("10m, 1h")
                .hasMessage(messageFor("abc"));
    }

    private static String messageFor(String value) {
        try {
            SessionTimeoutSettingCheck.check(value);
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
        throw new AssertionError("틀린 값이 통과했다");
    }
}
