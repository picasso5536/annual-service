package com.company.leave.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 화면(SPA) 정적 파일 서빙에서 index.html 로 바꾸지 않는 경로(SpaConfig.isServerPath).
 * 서버가 직접 답하는 주소(API·문서·액추에이터)는 없는 주소일 때 앱 첫 화면 대신 404 가 나와야 한다.
 * 2026-11-17: 액추에이터 주소 목록을 닫은 뒤 뒤 경로 없는 /actuator 가 앱 첫 화면으로 답했다.
 */
@DisplayName("SPA 경로 구분")
class SpaConfigTest {

    // 목록을 닫은 /actuator 가 index.html 로 답하면 서버 주소가 앱 화면처럼 보인다. 뒤 경로가 있든 없든 서버 주소로 본다.
    @Test
    @DisplayName("액추에이터 주소는 뒤 경로가 없어도 서버 주소로 본다")
    void actuatorWithAndWithoutSubPathIsServerPath() {
        // when & then: /actuator, /actuator/health 둘 다 서버 주소
        assertThat(SpaConfig.isServerPath("actuator")).isTrue();
        assertThat(SpaConfig.isServerPath("actuator/health")).isTrue();
    }

    // 앞부분만 같은 화면 경로(/actuators 등)까지 막으면 딥링크 새로고침이 404 가 된다.
    @Test
    @DisplayName("화면 경로와 앞부분만 같은 주소는 화면으로 보낸다")
    void lookalikeScreenPathsAreNotServerPaths() {
        // when & then: 화면 경로와 액추에이터를 닮은 주소는 index.html 대상
        assertThat(SpaConfig.isServerPath("approvals")).isFalse();
        assertThat(SpaConfig.isServerPath("actuators")).isFalse();
    }
}
