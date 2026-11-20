package com.company.leave.common.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.time.LocalDate;
import java.util.Enumeration;
import java.util.Map;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * 깨진 업로드·필수 헤더 누락·읽을 수 없는 주소 조건 같은 요청 형식 오류는 500 이 아니라 400 이다(2026-10-21 오류 분석 M7,
 * 2026-11-03 ZAP Z2).
 *
 * <p>BUG-M7: 사용자 잘못을 500(서버 오류)으로 돌려주면 화면은 "서버 오류"를 띄우고 운영자는 없는 장애를 찾게 된다.
 * 라이브러리 오류 원문은 화면에 보이지 않는다. 파일 크기 초과는 원래대로 413 이다.
 * <p>ZAP Z2: 이름 없는 주소 조건("?=abc")은 Tomcat 이 getParameter 에서 InvalidParameterException 을 던져 500 이었다
 * (docs/decisions/2026-11-03-zap-active-scan.md).
 * <p>점검 L1(2026-11-20): 아주 먼 날짜로 날짜 계산이 넘치는 DateTimeException 도 500 이 아니라 400 이다
 * (docs/decisions/2026-11-20-system-review.md).
 */
@DisplayName("요청 형식 오류 응답")
class GlobalExceptionHandlerBadRequestTest {

    private static final String BAD_REQUEST_MESSAGE = "요청 값이 올바르지 않습니다. 입력을 확인해 주세요.";
    /** ZAP 점검 때 서버 로그에 찍힌 Tomcat 문구와 같은 모양 */
    private static final String TOMCAT_MESSAGE =
            "Invalid chunk starting at byte [0] and ending at byte [4] with a value of [=abc] ignored";

    private MockMvc mvc;

    /** 경로마다 정해진 예외를 던지는 가짜 컨트롤러 */
    @RestController
    static class Throwing {

        @PostMapping("/broken-multipart")
        void brokenMultipart() {
            throw new MultipartException("Failed to parse multipart servlet request; no multipart boundary was found");
        }

        @PostMapping("/missing-header")
        void missingHeader() throws Exception {
            throw new MissingRequestHeaderException("X-Client-Id",
                    new org.springframework.core.MethodParameter(Throwing.class.getDeclaredMethod("missingHeader"), -1));
        }

        @PostMapping("/too-large")
        void tooLarge() {
            throw new MaxUploadSizeExceededException(5 * 1024 * 1024);
        }

        /** 주소 조건을 받는 화면 API(예: 포상 목록 ?status=) */
        @GetMapping("/with-param")
        String withParam(@RequestParam(required = false) String status) {
            return status;
        }

        @GetMapping("/wrapped-invalid-param")
        void wrappedInvalidParam() {
            throw new IllegalStateException("감싼 예외", new InvalidParameterException(TOMCAT_MESSAGE, 400));
        }

        @GetMapping("/bug")
        void bug() {
            throw new IllegalStateException("서버 버그");
        }

        /** 받은 날짜로 100년 뒤를 계산하는 화면 API(예: 휴직 미리보기의 상한 계산) */
        @GetMapping("/far-date")
        String farDate(@RequestParam String start) {
            return LocalDate.parse(start).plusMonths(1200).toString();
        }
    }

    /**
     * Tomcat 11 이 "?=abc" 를 받았을 때처럼, 주소 조건을 읽으려 하면 InvalidParameterException 을 던지는 요청으로 바꾼다.
     * MockMvc 는 Tomcat 의 조건 해석을 쓰지 않아서 이렇게 흉내 낸다.
     */
    private static final Filter TOMCAT_INVALID_PARAMETER = (request, response, chain) ->
            chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) request) {
                @Override
                public String getParameter(String name) {
                    throw new InvalidParameterException(TOMCAT_MESSAGE, 400);
                }

                @Override
                public String[] getParameterValues(String name) {
                    throw new InvalidParameterException(TOMCAT_MESSAGE, 400);
                }

                @Override
                public Map<String, String[]> getParameterMap() {
                    throw new InvalidParameterException(TOMCAT_MESSAGE, 400);
                }

                @Override
                public Enumeration<String> getParameterNames() {
                    throw new InvalidParameterException(TOMCAT_MESSAGE, 400);
                }
            }, response);

    /** 가짜 컨트롤러에 실제 오류 처리기(GlobalExceptionHandler)를 붙인다. */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Throwing()).setControllerAdvice(new GlobalExceptionHandler())
                .addFilter(TOMCAT_INVALID_PARAMETER, "/with-param").build();
    }

    // 원문("no multipart boundary…")은 사용자에게 뜻이 없고 내부 구현이 드러난다. 일반 입력 오류 문구로 바꾼다.
    @Test
    @DisplayName("깨진 파일 업로드 요청은 400이고 원문을 보이지 않는다")
    void brokenMultipartGets400WithoutRawMessage() throws Exception {
        // when & then: 400, INVALID_INPUT, 일반 안내 문구
        mvc.perform(post("/broken-multipart"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value(BAD_REQUEST_MESSAGE));
    }

    // 필수 헤더가 빠진 것은 요청을 보낸 쪽 잘못이다(BUG-M7).
    @Test
    @DisplayName("필수 헤더가 없으면 400이다")
    void missingRequiredHeaderGets400() throws Exception {
        // when & then: 400
        mvc.perform(post("/missing-header")).andExpect(status().isBadRequest());
    }

    // 크기 초과는 MultipartException 의 한 종류라, 400 처리를 넓게 잡으면 413 안내까지 400 으로 바뀐다.
    @Test
    @DisplayName("파일 크기 초과는 그대로 413이다")
    void fileTooLargeStays413() throws Exception {
        // when & then: 413
        mvc.perform(post("/too-large")).andExpect(status().isContentTooLarge());
    }

    // ZAP Z2: "?=abc" 같은 이름 없는 조건 25건이 500 이었다. Spring 의 @RequestParam 처리가 Tomcat 예외를 감싸지 않고
    // 그대로 넘기는 길을 그대로 지나가게 해서, 오류 처리기가 그 타입을 400 으로 받는지 본다. Tomcat 원문은 보이지 않는다.
    @Test
    @DisplayName("주소 조건을 읽을 수 없으면 400이고 Tomcat 원문을 보이지 않는다")
    void unreadableQueryParamGets400WithoutTomcatMessage() throws Exception {
        // when & then: 400, INVALID_INPUT, 일반 안내 문구
        mvc.perform(get("/with-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value(BAD_REQUEST_MESSAGE));
    }

    // 같은 예외가 다른 예외(감사 기록·라이브러리 등)에 싸여 와도 전체 처리기가 500 으로 보내면 안 된다.
    @Test
    @DisplayName("주소 조건 읽기 실패가 다른 예외에 싸여 와도 400이다")
    void wrappedQueryParamFailureGets400() throws Exception {
        // when & then: 400, INVALID_INPUT
        mvc.perform(get("/wrapped-invalid-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
    }

    // 2026-11-20 점검 L1: +999999995년 시작일로 100년 뒤를 계산하면 DateTimeException 이 나 500 과 스택 로그가 남았다.
    // 사용자가 보낸 값 때문이므로 400 이고, 라이브러리 원문("Invalid value for Year ...")은 보이지 않는다.
    @Test
    @DisplayName("아주 먼 날짜로 날짜 계산이 넘치면 400이고 원문을 보이지 않는다")
    void dateOverflowGets400WithoutRawMessage() throws Exception {
        // when & then: 400, INVALID_INPUT, 일반 안내 문구
        mvc.perform(get("/far-date").param("start", "+999999995-01-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value(BAD_REQUEST_MESSAGE));
    }

    // 원인을 보는 처리가 진짜 서버 버그까지 400 으로 숨기면 운영자가 장애를 놓친다.
    @Test
    @DisplayName("원인이 주소 조건과 무관한 예외는 그대로 500이다")
    void unrelatedCauseStays500() throws Exception {
        // when & then: 500, INTERNAL_ERROR
        mvc.perform(get("/bug"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));
    }
}
