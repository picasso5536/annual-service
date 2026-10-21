package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * 경로에 영문·숫자·{@code -._~}(인코딩할 이유가 없는 글자)를 퍼센트 인코딩한 요청을 400 으로 막는 필터(EncodedPathRejectFilter) 테스트.
 * 화면·브라우저는 이런 인코딩을 하지 않으므로, 그런 요청은 경로 검사를 피하려는 시도뿐이다. 한글·공백 등의 인코딩과 쿼리는 그대로 둔다.
 * 근거: SEC-H1(/%61pi/... 로 계정 상태 검사를 건너뛰던 문제), docs/developer/developer-guide.md 1장(경로 판단은 디코딩한 값으로).
 */
@DisplayName("경로에 인코딩할 필요 없는 글자를 인코딩한 요청 거부")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EncodedPathRejectFilterTest {

    // 공통 준비: 오류 응답을 JSON 으로 쓰는 실제 필터
    private final EncodedPathRejectFilter filter = new EncodedPathRejectFilter(JsonMapper.builder().build());

    // 앞부분(/api)·뒷부분(export, download)·숫자 ID·기호(-, _, ~), 대소문자 16진수까지 모두 막는지 본다.
    // 검사를 피해 감사 기록(…/export)이나 관리 API 에 닿는 경로들이다.
    @ParameterizedTest
    @ValueSource(strings = {
        "/%61pi/employees",
        "/%41PI/employees",
        "/api/employees/%65xport",
        "/api/backups/a.dump/%64ownload",
        "/api/employees/%32",
        "/api/leave%2Drequests",
        "/api/x%5Fy",
        "/api/x%7Ey",
    })
    void 영문_숫자_기호를_인코딩한_경로는_400(String uri) throws Exception {
        // when: 인코딩한 경로로 요청한다
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = 실행(uri, chain);

        // then: 400 INVALID_INPUT 과 안내 문구를 주고, 요청은 더 진행되지 않는다
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains("INVALID_INPUT").contains("올바르지 않은 요청 주소입니다.");
        assertThat(chain.getRequest()).isNull();
    }

    // 지나치게 막으면 화면 파일·한글 부서 이름·공백 있는 파일 이름 요청까지 400 이 된다. 정상 요청이 막히지 않는지 본다.
    @ParameterizedTest
    @ValueSource(strings = {
        "/api/employees",
        "/",
        "/assets/index-AbC123.js",
        "/api/holidays/2026-01-01",
        // 한글·공백·예약 문자의 인코딩은 막지 않는다
        "/api/departments/%EA%B0%9C%EB%B0%9C",
        "/api/files/a%20b",
        "/api/x%2Cy",
        // 끝이 잘린 %는 판단하지 않는다(서버가 따로 거부)
        "/api/x%6",
    })
    void 보통_경로는_통과한다(String uri) throws Exception {
        // when: 보통 경로로 요청한다
        MockFilterChain chain = new MockFilterChain();
        실행(uri, chain);

        // then: 다음 단계로 넘어간다
        assertThat(chain.getRequest()).isNotNull();
    }

    // 검색어 등 쿼리 값은 화면이 인코딩해 보내는 것이 정상이라, 쿼리까지 보면 검색이 막힌다.
    @Test
    void 쿼리_문자열은_보지_않는다() throws Exception {
        // given: 경로는 보통이고 쿼리에만 %61 이 있는 요청
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/employees");
        request.setQueryString("keyword=%61dmin");
        MockFilterChain chain = new MockFilterChain();

        // when: 필터를 통과시킨다
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        // then: 다음 단계로 넘어간다
        assertThat(chain.getRequest()).isNotNull();
    }

    // 주어진 경로의 GET 요청을 필터에 통과시키고 응답을 돌려준다
    private MockHttpServletResponse 실행(String uri, MockFilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", uri), response, chain);
        return response;
    }
}
