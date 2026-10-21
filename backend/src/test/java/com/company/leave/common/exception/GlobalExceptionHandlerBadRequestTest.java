package com.company.leave.common.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * 깨진 업로드·필수 헤더 누락 같은 요청 형식 오류는 500 이 아니라 400 이다(2026-10-21 오류 분석 M7).
 *
 * <p>BUG-M7: 사용자 잘못을 500(서버 오류)으로 돌려주면 화면은 "서버 오류"를 띄우고 운영자는 없는 장애를 찾게 된다.
 * 라이브러리 오류 원문은 화면에 보이지 않는다. 파일 크기 초과는 원래대로 413 이다.
 */
@DisplayName("요청 형식 오류 응답")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GlobalExceptionHandlerBadRequestTest {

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
    }

    /** 가짜 컨트롤러에 실제 오류 처리기(GlobalExceptionHandler)를 붙인다. */
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Throwing()).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 원문("no multipart boundary…")은 사용자에게 뜻이 없고 내부 구현이 드러난다. 일반 입력 오류 문구로 바꾼다.
    @Test
    void 깨진_파일_업로드_요청은_400이고_원문을_보이지_않는다() throws Exception {
        // when & then: 400, INVALID_INPUT, 일반 안내 문구
        mvc.perform(post("/broken-multipart"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value("요청 값이 올바르지 않습니다. 입력을 확인해 주세요."));
    }

    // 필수 헤더가 빠진 것은 요청을 보낸 쪽 잘못이다(BUG-M7).
    @Test
    void 필수_헤더가_없으면_400이다() throws Exception {
        // when & then: 400
        mvc.perform(post("/missing-header")).andExpect(status().isBadRequest());
    }

    // 크기 초과는 MultipartException 의 한 종류라, 400 처리를 넓게 잡으면 413 안내까지 400 으로 바뀐다.
    @Test
    void 파일_크기_초과는_그대로_413이다() throws Exception {
        // when & then: 413
        mvc.perform(post("/too-large")).andExpect(status().isContentTooLarge());
    }
}
