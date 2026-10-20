package com.company.leave.report;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 보안 점검 L2: 연차현황표 연도에 범위가 없어 999999999 는 409, 20억은 500, 0·음수는 빈 엑셀이었다.
 * 공휴일 API 처럼 2000~2100 만 받는다.
 */
@DisplayName("연차현황표 엑셀 연도 범위")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ReportControllerYearTest {

    private LeaveReportService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(LeaveReportService.class);
        when(service.exportUsage(anyInt(), any(), any())).thenReturn(new byte[] {1});
        mvc = MockMvcBuilders.standaloneSetup(new ReportController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"999999999", "2000000000", "0", "-5", "1999", "2101"})
    void 범위_밖_연도는_엑셀을_만들기_전에_400(String year) throws Exception {
        mvc.perform(get("/api/reports/leave-usage/export").param("year", year))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(ints = {2000, 2026, 2100})
    void 범위_안_연도는_그_연도로_만든다(int year) throws Exception {
        mvc.perform(get("/api/reports/leave-usage/export").param("year", String.valueOf(year)))
                .andExpect(status().isOk());
        verify(service).exportUsage(eq(year), any(), any());
    }

    @Test
    void 연도를_주지_않으면_올해로_만든다() throws Exception {
        mvc.perform(get("/api/reports/leave-usage/export")).andExpect(status().isOk());
        verify(service).exportUsage(eq(LocalDate.now().getYear()), any(), any());
    }
}
