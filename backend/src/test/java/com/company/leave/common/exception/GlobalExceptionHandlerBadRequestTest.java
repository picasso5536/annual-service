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
 */
@DisplayName("요청 형식 오류 응답")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GlobalExceptionHandlerBadRequestTest {

    private MockMvc mvc;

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

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Throwing()).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void 깨진_파일_업로드_요청은_400이고_원문을_보이지_않는다() throws Exception {
        mvc.perform(post("/broken-multipart"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.message").value("요청 값이 올바르지 않습니다. 입력을 확인해 주세요."));
    }

    @Test
    void 필수_헤더가_없으면_400이다() throws Exception {
        mvc.perform(post("/missing-header")).andExpect(status().isBadRequest());
    }

    @Test
    void 파일_크기_초과는_그대로_413이다() throws Exception {
        mvc.perform(post("/too-large")).andExpect(status().isContentTooLarge());
    }
}
