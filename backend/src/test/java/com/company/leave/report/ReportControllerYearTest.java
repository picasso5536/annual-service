package com.company.leave.report;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.excel.ProtectedExportStub;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 보안 점검 L2: 연차현황표 연도에 범위가 없어 999999999 는 409, 20억은 500, 0·음수는 빈 엑셀이었다.
 * 공휴일 API 처럼 2000~2100 만 받는다. 2026-10-30부터 연도는 POST 본문으로 받지만 범위 규칙은 같다.
 * <p>근거: SEC-L2(docs/decisions/2026-10-14-security-review.md), docs/decisions/2026-10-30-encrypted-excel-export.md.
 * <p>부서·사용자 목록에 섞인 null 은 빼고 쓴다(2026-11-10 점검 L7: 전에는 500).
 */
@DisplayName("연차현황표 엑셀 요청 값(연도 범위·빈 칸)")
class ReportControllerYearTest {

    private LeaveReportService service;
    private MockMvc mvc;

    /**
     * 엑셀 생성은 가짜 서비스가 1바이트로 답하고, 컨트롤러만 MockMvc 로 감싼다(권한·범위 검사는 ReportControllerAccessTest,
     * 비밀번호·메일은 ProtectedExportServiceTest). 컨트롤러가 로그인한 사람의 범위를 구하므로 1번 직원으로 로그인해 두고,
     * 범위는 전체로 둔다.
     */
    @BeforeEach
    void setUp() {
        service = mock(LeaveReportService.class);
        when(service.exportUsage(anyInt(), any(), any(), any())).thenReturn(new byte[] {1});
        ReportScopeService scopes = mock(ReportScopeService.class);
        when(scopes.of(any())).thenReturn(ReportScope.ALL);
        mvc = MockMvcBuilders.standaloneSetup(new ReportController(service, scopes, ProtectedExportStub.passThrough()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        Employee hr = Employee.builder().email("hr@company.com").name("인사").role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(hr);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    // 예전 증상(409·500·빈 엑셀)을 낸 값과 경계 바로 밖(1999·2101)을 모두 넣는다. 엑셀을 만들기 전에 막아야 헛일이 없다.
    @ParameterizedTest
    @DisplayName("범위 밖 연도는 엑셀을 만들기 전에 400")
    @ValueSource(strings = {"999999999", "2000000000", "0", "-5", "1999", "2101"})
    void outOfRangeYearReturns400BeforeBuildingExcel(String year) throws Exception {
        // when & then: 400 INVALID_INPUT, 서비스는 불리지 않는다
        mvc.perform(download("{\"year\":" + year + ",\"reason\":\"점검\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        verifyNoInteractions(service);
    }

    // 경계값(2000·2100)이 포함되는지 본다. 하나 차이로 막히면 그해 보고서를 받을 수 없다.
    @ParameterizedTest
    @DisplayName("범위 안 연도는 그 연도로 만든다")
    @ValueSource(ints = {2000, 2026, 2100})
    void inRangeYearBuildsThatYear(int year) throws Exception {
        // when & then: 200, 받은 연도 그대로 서비스에 넘긴다
        mvc.perform(download("{\"year\":" + year + ",\"reason\":\"점검\"}"))
                .andExpect(status().isOk());
        verify(service).exportUsage(eq(year), any(), any(), any());
    }

    // 범위 검사를 넣으면서 연도 없는 기본 요청까지 막지 않는지 본다.
    @Test
    @DisplayName("연도를 주지 않으면 올해로 만든다")
    void missingYearBuildsCurrentYear() throws Exception {
        // when & then: 연도 없이 요청 → 200, 올해로 만든다
        mvc.perform(download("{\"reason\":\"점검\"}")).andExpect(status().isOk());
        verify(service).exportUsage(eq(LocalDate.now(ZoneId.of("Asia/Seoul")).getYear()), any(), any(), any());
    }

    // 2026-11-10 점검 L7: 화면은 보내지 않지만 본문을 꾸며 "departmentIds":[null] 을 넣으면 NPE 로 500 이 났다.
    // 빈 칸만 빼고 나머지 고른 값은 그대로 써야 한다.
    @Test
    @DisplayName("부서·사용자 목록에 섞인 빈 칸은 빼고 나머지로 만든다")
    void dropsNullsFromDepartmentAndEmployeeLists() throws Exception {
        // when & then: 부서 [null, 3]·사용자 [null] → 200, 서비스에는 부서 [3]·사용자 [] 만 넘어간다
        mvc.perform(download("{\"year\":2026,\"departmentIds\":[null,3],\"employeeIds\":[null],\"reason\":\"점검\"}"))
                .andExpect(status().isOk());
        verify(service).exportUsage(eq(2026), eq(List.of(3L)), eq(List.of()), any());
    }

    /** 본문(JSON)을 실은 내려받기 요청 */
    private static MockHttpServletRequestBuilder download(String json) {
        return post("/api/reports/leave-usage/export").contentType(MediaType.APPLICATION_JSON).content(json);
    }
}
