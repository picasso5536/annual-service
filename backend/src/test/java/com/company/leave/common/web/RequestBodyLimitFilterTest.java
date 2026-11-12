package com.company.leave.common.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.exception.GlobalExceptionHandler;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 본문 크기 제한: 직원 엑셀 가져오기(POST /api/employees/import)가 아닌 요청은 1MB 까지만 받고, 넘으면 413
 * REQUEST_TOO_LARGE.
 *
 * <p>SEC-M2: 전에는 JSON 본문 크기 제한이 없어 로그인하지 않은 사람도 요청 하나에 약 100MB 를 서버 메모리에 올릴 수 있었다.
 * 길이를 알린 요청은 읽기 전에, 길이를 감춘(chunked) 요청은 읽다가 1MB 를 넘는 순간 끊는다. 엑셀 업로드는 따로 5MB·8MB 제한.
 * L3(2026-10-28): multipart 이기만 하면 경로와 상관없이 건너뛰어, 로그인 전 요청에도 8MB 까지 보낼 수 있었다. 이제 건너뛰기는
 * 엑셀 가져오기 경로에만, 다른 경로의 multipart 는 같은 1MB(길이를 감추면 셀 수 없어 바로 413).
 * 2026-11-12 점검 M2: 엑셀 가져오기도 CSRF 헤더(X-XSRF-TOKEN)가 있을 때만 건너뛴다. 헤더가 없으면 CSRF 검사가 본문을 다
 * 읽어 로그인 없이 8MB 씩 메모리에 올릴 수 있었다.
 * 근거: docs/developer/topics/auth-security.md 4-1장, docs/decisions/2026-10-14-security-review.md M2,
 * docs/decisions/2026-10-28-security-review.md L3, docs/decisions/2026-11-12-fable-review.md M2(review 브랜치).
 */
@DisplayName("요청 본문 크기 제한(엑셀 가져오기가 아닌 요청 1MB)")
class RequestBodyLimitFilterTest {

    private static final int LIMIT = (int) RequestBodyLimitFilter.MAX_BODY_BYTES;
    private static final String CSRF_HEADER = RequestBodyLimitFilter.CSRF_HEADER;

    /** JSON 본문 받기·파일 업로드·본문 없는 조회를 흉내 내는 가짜 컨트롤러 */
    @RestController
    static class TestController {

        @PostMapping("/api/echo")
        ApiResponse<Integer> echo(@RequestBody Map<String, Object> body) {
            return ApiResponse.ok(String.valueOf(body.get("text")).length());
        }

        @PostMapping(value = "/api/employees/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        ApiResponse<Long> upload(@RequestPart MultipartFile file) {
            return ApiResponse.ok(file.getSize());
        }

        @GetMapping("/api/ping")
        ApiResponse<String> ping() {
            return ApiResponse.ok("ok");
        }

        /** 본문을 읽지 않는 로그인 흉내(L3: 필터에서 막히는지만 본다) */
        @PostMapping("/api/auth/login")
        ApiResponse<String> login() {
            return ApiResponse.ok("ok");
        }
    }

    /** 길이를 미리 알리지 않는 요청(chunked)처럼 Content-Length 를 감춘다 */
    private static final Filter HIDE_CONTENT_LENGTH = (request, response, chain) ->
            chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) request) {
                @Override
                public int getContentLength() {
                    return -1;
                }

                @Override
                public long getContentLengthLong() {
                    return -1;
                }

                @Override
                public String getHeader(String name) {
                    return "Content-Length".equalsIgnoreCase(name) ? null : super.getHeader(name);
                }
            }, response);

    private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter(JsonMapper.builder().build());

    /** 주어진 필터들 뒤에 크기 제한 필터를 붙이고 실제 오류 처리기까지 연결한 MockMvc 를 만든다. */
    private MockMvc mvc(Filter... before) {
        Filter[] filters = new Filter[before.length + 1];
        System.arraycopy(before, 0, filters, 0, before.length);
        filters[before.length] = filter;
        return MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filters)
                .build();
    }

    /** 직원 엑셀 가져오기의 file 파트 */
    private static MockMultipartFile excelFile(byte[] content) {
        return new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", content);
    }

    /** {"text":"aaa…"} 전체 크기가 약 size 바이트인 JSON */
    private static String json(int size) {
        return "{\"text\":\"" + "a".repeat(size - 12) + "\"}";
    }

    // 본문을 다 읽은 뒤에 거르면 이미 메모리를 쓴 뒤다. Content-Length 만 보고 바로 거절해야 한다.
    @Test
    @DisplayName("길이를 알린 1MB 넘는 JSON은 읽기 전에 413")
    void declaredJsonOver1MbGets413BeforeReading() throws Exception {
        // when & then: 1MB+100바이트 JSON 은 413, 코드 REQUEST_TOO_LARGE, 사용자용 안내 문구
        mvc().perform(post("/api/echo").contentType(MediaType.APPLICATION_JSON).content(json(LIMIT + 100)))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error.code").value("REQUEST_TOO_LARGE"))
                .andExpect(jsonPath("$.error.message").value("요청이 너무 큽니다. 입력한 내용을 줄여 다시 시도해 주세요."));
    }

    // Content-Length 만 보면 길이를 감춘(chunked) 요청으로 제한을 그대로 피할 수 있다.
    @Test
    @DisplayName("길이를 알리지 않은 1MB 넘는 JSON은 읽다가 끊고 413")
    void undeclaredJsonOver1MbIsCutOffWith413() throws Exception {
        // when & then: 길이를 감춘 1MB+100바이트 JSON 도 413, REQUEST_TOO_LARGE
        mvc(HIDE_CONTENT_LENGTH)
                .perform(post("/api/echo").contentType(MediaType.APPLICATION_JSON).content(json(LIMIT + 100)))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error.code").value("REQUEST_TOO_LARGE"));
    }

    // 공격은 보통 아주 크게 보낸다. 한도를 한참 넘는 길이 감춘 본문도 같은 413 으로 끝나야 한다.
    @Test
    @DisplayName("길이를 알리지 않은 30MB JSON도 413")
    void undeclared30MbJsonGets413() throws Exception {
        // when & then: 길이를 감춘 30MB JSON 도 413
        mvc(HIDE_CONTENT_LENGTH)
                .perform(post("/api/echo").contentType(MediaType.APPLICATION_JSON).content(json(30 * LIMIT)))
                .andExpect(status().isContentTooLarge());
    }

    // 경계: 한도 바로 아래 크기는 막지 않고, 본문 내용도 잘리지 않고 컨트롤러까지 그대로 간다.
    @Test
    @DisplayName("크기가 1MB 이하인 JSON은 그대로 처리한다")
    void jsonUpTo1MbPasses() throws Exception {
        // when & then: 약 1MB JSON 은 200, 받은 글자 수가 보낸 그대로
        mvc().perform(post("/api/echo").contentType(MediaType.APPLICATION_JSON).content(json(LIMIT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(LIMIT - 12));
    }

    // 세면서 읽는 방식이 정상 크기의 chunked 요청까지 끊지 않는지 본다.
    @Test
    @DisplayName("길이를 알리지 않아도 1MB 이하면 처리한다")
    void undeclaredJsonUpTo1MbPasses() throws Exception {
        // when & then: 길이를 감춘 약 1MB JSON 은 200
        mvc(HIDE_CONTENT_LENGTH)
                .perform(post("/api/echo").contentType(MediaType.APPLICATION_JSON).content(json(LIMIT)))
                .andExpect(status().isOk());
    }

    // 사용자 엑셀 가져오기 파일은 1MB 를 넘을 수 있다. 화면처럼 CSRF 헤더를 실은 multipart 는 이 필터가 아니라
    // 기존 5MB·8MB 제한을 따른다.
    @Test
    @DisplayName("CSRF 헤더가 있는 엑셀 업로드 multipart는 1MB가 넘어도 막지 않는다")
    void excelUploadMultipartWithCsrfHeaderOver1MbIsAllowed() throws Exception {
        // given: 2MB 엑셀 파일
        byte[] excel = new byte[2 * LIMIT];
        // when & then: 화면처럼 X-XSRF-TOKEN 을 실으면 200, 파일 크기 그대로 받음
        mvc().perform(multipart("/api/employees/import").file(excelFile(excel)).header(CSRF_HEADER, "token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(2 * LIMIT));
    }

    // 2026-11-12 점검 M2: 헤더가 없으면 CSRF 검사가 _csrf 파라미터를 찾느라 Tomcat 이 multipart 본문(최대 8MB)을 다 읽은
    // 뒤에 403 을 줬다. 로그인하지 않은 사람도 이런 요청을 여러 개 보내 서버 메모리를 채울 수 있었다.
    @Test
    @DisplayName("CSRF 헤더가 없는 1MB 넘는 엑셀 업로드는 413")
    void excelUploadWithoutCsrfHeaderOver1MbGets413() throws Exception {
        // given: 쿠키·헤더 없이 보낸 2MB 엑셀 파일(로그인하지 않은 사람의 요청)
        byte[] excel = new byte[2 * LIMIT];

        // when & then: 다른 경로와 같은 1MB 제한이라 413, REQUEST_TOO_LARGE
        mvc().perform(multipart("/api/employees/import").file(excelFile(excel)))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error.code").value("REQUEST_TOO_LARGE"));
    }

    // 2026-11-12 점검 M2: 길이를 감추면 multipart 는 셀 수 없다. 헤더 없는 업로드는 크기와 상관없이 바로 막아야 우회가 없다.
    @Test
    @DisplayName("CSRF 헤더 없이 길이를 감춘 엑셀 업로드는 바로 413")
    void undeclaredExcelUploadWithoutCsrfHeaderGets413Immediately() throws Exception {
        // when & then: 길이를 감춘 작은 multipart 도 413
        mvc(HIDE_CONTENT_LENGTH)
                .perform(post("/api/employees/import").contentType("multipart/form-data; boundary=x")
                        .content(new byte[10]))
                .andExpect(status().isContentTooLarge());
    }

    // L3 의 바로 그 경우: 로그인 전 경로에 multipart 형식으로 1MB 넘게 보내면 예전에는 검사를 건너뛰었다.
    @Test
    @DisplayName("엑셀 가져오기가 아닌 경로의 1MB 넘는 multipart는 413")
    void multipartOver1MbOnOtherPathGets413() throws Exception {
        // given: multipart 형식이라고만 밝힌 2MB 본문
        byte[] body = new byte[2 * LIMIT];

        // when & then: POST /api/auth/login 은 413, REQUEST_TOO_LARGE
        mvc().perform(post("/api/auth/login").contentType("multipart/form-data; boundary=x").content(body))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error.code").value("REQUEST_TOO_LARGE"));
    }

    // 경계: 다른 요청과 같은 1MB 라 딱 1MB 는 지나가고 1MB+1 바이트는 막힌다.
    @Test
    @DisplayName("다른 경로의 multipart도 딱 1MB까지는 지나간다")
    void multipartOnOtherPathPassesUpToExactly1Mb() throws Exception {
        // when & then: 1MB 는 200, 1MB+1 은 413
        mvc().perform(post("/api/auth/login").contentType("multipart/form-data; boundary=x").content(new byte[LIMIT]))
                .andExpect(status().isOk());
        mvc().perform(post("/api/auth/login").contentType("multipart/form-data; boundary=x")
                        .content(new byte[LIMIT + 1]))
                .andExpect(status().isContentTooLarge());
    }

    // multipart 본문은 서블릿 컨테이너가 원래 요청에서 직접 읽어 필터가 셀 수 없다. 길이를 감춘 multipart 는 바로 막아야
    // chunked 로 8MB 까지 보내는 우회가 남지 않는다.
    @Test
    @DisplayName("다른 경로로 길이를 감춘 multipart는 바로 413")
    void undeclaredMultipartOnOtherPathGets413Immediately() throws Exception {
        // when & then: 길이를 감춘 작은 multipart 도 413
        mvc(HIDE_CONTENT_LENGTH)
                .perform(post("/api/auth/login").contentType("multipart/form-data; boundary=x").content(new byte[10]))
                .andExpect(status().isContentTooLarge());
    }

    // 엑셀 가져오기와 같은 경로라도 POST 가 아니면 업로드가 아니다(받는 곳은 POST 하나뿐).
    @Test
    @DisplayName("엑셀 가져오기 경로라도 POST가 아니면 1MB 제한이다")
    void nonPostOnExcelImportPathHas1MbLimit() throws Exception {
        // when & then: PUT /api/employees/import 에 2MB multipart 는 413
        mvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/employees/import")
                        .contentType("multipart/form-data; boundary=x").content(new byte[2 * LIMIT]))
                .andExpect(status().isContentTooLarge());
    }

    // 업로드 경로 판단은 RequestPaths 로 해야 ";" 를 붙인 경로도 같은 경로로 본다(MVC 가 맞추는 경로와 같게).
    @Test
    @DisplayName("세미콜론을 붙인 엑셀 가져오기 경로도 업로드로 본다")
    void excelImportPathWithSemicolonCountsAsUpload() throws Exception {
        // given: 2MB 엑셀 파일
        byte[] excel = new byte[2 * LIMIT];

        // when & then: CSRF 헤더를 실은 /api/employees/import;x=1 도 200
        mvc().perform(multipart("/api/employees/import;x=1").file(excelFile(excel)).header(CSRF_HEADER, "token"))
                .andExpect(status().isOk());
    }

    // 이 필터는 모든 요청 앞에 있다. 본문이 없는 조회에서 오류가 나면 앱 전체가 멈춘다.
    @Test
    @DisplayName("본문 없는 요청은 통과한다")
    void requestWithoutBodyPasses() throws Exception {
        // when & then: GET 은 200
        mvc().perform(get("/api/ping")).andExpect(status().isOk());
    }
}
