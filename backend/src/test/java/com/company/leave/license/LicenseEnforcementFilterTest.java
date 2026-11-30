package com.company.leave.license;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * 라이선스 집행 필터: 라이선스가 유효하지 않으면 라이선스 상태 조회를 뺀 모든 API 를 403 으로 막는다.
 * 화면 파일(API 가 아닌 주소)은 막지 않는다. 경로는 디코딩한 값으로 판단한다(SEC-H1).
 * 근거: docs/operations/LICENSING.md, docs/developer/developer-reference.html 6-7장(경로 판단은 디코딩한 값으로).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("라이선스 집행 필터")
class LicenseEnforcementFilterTest {

    @Mock
    private LicenseService licenseService;

    private LicenseEnforcementFilter filter;

    // 공통 준비: 필터와, 상태를 물으면 "만료됨" 사유를 돌려주는 라이선스 서비스(목)
    @BeforeEach
    void setUp() {
        filter = new LicenseEnforcementFilter(licenseService, new ObjectMapper());
        lenient().when(licenseService.status()).thenReturn(new LicenseService.LicenseStatus(
                true, false, "라이선스가 만료되었습니다.", "테스트 회사", LocalDate.of(2026, 1, 1), 0, 0));
    }

    // 화면은 오류 코드(LICENSE_INVALID)와 사유 문장을 보고 안내를 띄우므로 JSON 형식과 사유가 함께 와야 한다.
    @Test
    @DisplayName("라이선스가 유효하지 않으면 API를 403과 사유로 막는다")
    void blocksApiWith403AndReasonWhenLicenseInvalid() throws Exception {
        // given: 라이선스가 유효하지 않다(만료)
        when(licenseService.valid()).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        // when: 일반 API 를 부른다
        filter.doFilter(request("/api/employees"), response, chain);

        // then: 요청은 더 진행되지 않고, 403 JSON 에 LICENSE_INVALID 와 만료 사유가 담긴다
        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString())
                .contains("\"LICENSE_INVALID\"")
                .contains("라이선스가 유효하지 않습니다: 라이선스가 만료되었습니다.");
    }

    // /%61pi/... 처럼 한 글자만 인코딩해 "API 가 아님"으로 보이게 해서 집행을 피하던 우회를 막는다(SEC-H1).
    @Test
    @DisplayName("경로를 인코딩해도 API로 보고 막는다")
    void blocksEncodedApiPath() throws Exception {
        // given: 라이선스가 유효하지 않다
        when(licenseService.valid()).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        // when: "a" 를 %61 로 인코딩한 API 경로를 부른다
        filter.doFilter(request("/%61pi/employees"), response, chain);

        // then: 디코딩한 경로로 API 로 보고 403 으로 막는다
        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    // 상태 조회까지 막으면 화면이 "왜 막혔는지"를 보여 줄 수 없다.
    @Test
    @DisplayName("라이선스가 유효하지 않아도 라이선스 상태 조회는 통과시킨다")
    void allowsLicenseStatusWhenLicenseInvalid() throws Exception {
        // given: 라이선스가 유효하지 않다
        lenient().when(licenseService.valid()).thenReturn(false);
        MockFilterChain chain = new MockFilterChain();

        // when: 화면이 실제로 부르는 상태 조회 주소(GET /api/license)를 부른다
        filter.doFilter(request("/api/license"), new MockHttpServletResponse(), chain);

        // then: 다음 단계로 넘어간다
        assertThat(chain.getRequest()).isNotNull();
    }

    // 화면 파일까지 막으면 안내 화면조차 뜨지 않는다. API 만 막는다.
    @Test
    @DisplayName("라이선스가 유효하지 않아도 화면 파일은 막지 않는다")
    void allowsStaticFilesWhenLicenseInvalid() throws Exception {
        // given: 라이선스가 유효하지 않다
        lenient().when(licenseService.valid()).thenReturn(false);
        MockFilterChain root = new MockFilterChain();
        MockFilterChain asset = new MockFilterChain();

        // when: 첫 화면과 화면 스크립트 파일을 부른다
        filter.doFilter(request("/"), new MockHttpServletResponse(), root);
        filter.doFilter(request("/assets/index.js"), new MockHttpServletResponse(), asset);

        // then: 둘 다 다음 단계로 넘어간다
        assertThat(root.getRequest()).isNotNull();
        assertThat(asset.getRequest()).isNotNull();
    }

    // 정상 라이선스에서 필터가 요청을 건드리면 앱 전체가 멈춘다.
    @Test
    @DisplayName("라이선스가 유효하면 API를 그대로 통과시킨다")
    void passesApiWhenLicenseValid() throws Exception {
        // given: 라이선스가 유효하다
        when(licenseService.valid()).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        // when: 일반 API 를 부른다
        filter.doFilter(request("/api/employees"), response, chain);

        // then: 다음 단계로 넘어가고 응답은 손대지 않은 200 이다
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // 주어진 주소의 GET 요청을 만든다
    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        return request;
    }
}
