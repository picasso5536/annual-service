package com.company.leave.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.excel.ProtectedExportService.ExportFile;
import com.company.leave.excel.ProtectedExportStub;
import com.company.leave.security.UserPrincipal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 연차현황표 엑셀 파일 이름: "연차_사용현황_{보고서 연도}_{내려받은 날 yyyyMMdd}.xlsx". 내려받은 날은 서울 날짜다.
 * 화면은 서버가 준 이름(Content-Disposition)으로 저장하고, 비밀번호 메일에 적히는 파일 이름도 같은 값이다.
 * <p>근거: docs/policy/policy-overview.md "리포트"의 엑셀 모양(파일 이름), 2026-11-27 UI 테스트 요청 S14-08.
 */
@DisplayName("연차현황표 엑셀 파일 이름(연도·내려받은 날)")
class ReportControllerFileNameTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private ProtectedExportService protectedExport;
    private MockMvc mvc;

    /**
     * 서울은 2026-11-27 00:30, 세계 표준시(UTC)는 아직 11-26 인 시각으로 시계를 고정한다. 엑셀 생성·비밀번호 메일은
     * 가짜가 맡고, 1번 인사관리자로 로그인해 둔다.
     */
    @BeforeEach
    void setUp() {
        LeaveReportService service = mock(LeaveReportService.class);
        when(service.exportUsage(anyInt(), any(), any(), any())).thenReturn(new byte[] {1});
        ReportScopeService scopes = mock(ReportScopeService.class);
        when(scopes.of(any())).thenReturn(ReportScope.ALL);
        protectedExport = ProtectedExportStub.passThrough();
        Clock clock = Clock.fixed(Instant.parse("2026-11-26T15:30:00Z"), SEOUL);
        mvc = MockMvcBuilders.standaloneSetup(new ReportController(service, scopes, protectedExport, clock))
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

    // 같은 연도 보고서를 여러 번 받으면 이름이 같아 어느 날 받은 파일인지 알 수 없었다(사용자 요청).
    // 시계가 UTC 로 읽히면 서울 자정~09시에 받은 파일에 전날 날짜가 붙으므로, UTC 로는 아직 전날인 시각으로 본다.
    @Test
    @DisplayName("파일 이름에 보고서 연도와 서울 기준 내려받은 날이 붙는다")
    void fileNameCarriesReportYearAndSeoulDownloadDate() throws Exception {
        // given: 2026년 보고서를 서울 2026-11-27 00:30 에 내려받는다
        String koreanName = "연차_사용현황_2026_20261127.xlsx";

        // when: 내려받기 요청
        String disposition = mvc.perform(post("/api/reports/leave-usage/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"year\":2026,\"reason\":\"월말 점검\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION);

        // then: 한글 이름(filename*)과 한글을 못 읽는 프로그램용 영문 이름(filename) 모두 같은 연도·날짜
        assertThat(disposition)
                .contains("filename=\"leave-usage_2026_20261127.xlsx\"")
                .contains("filename*=UTF-8''" + URLEncoder.encode(koreanName, StandardCharsets.UTF_8));
    }

    // 비밀번호 메일 본문의 "파일: 연차현황표 엑셀 (…)" 이 실제로 받은 파일 이름과 다르면 어느 파일의 비밀번호인지 헷갈린다.
    // 연도는 내려받은 해가 아니라 보고서 연도여야 한다.
    @Test
    @DisplayName("비밀번호 메일에 적는 파일 이름도 내려받은 파일 이름과 같다")
    void passwordMailUsesSameFileName() throws Exception {
        // when: 2026-11-27 에 지난해(2025년) 보고서를 내려받는다
        mvc.perform(post("/api/reports/leave-usage/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"year\":2025,\"reason\":\"월말 점검\"}"))
                .andExpect(status().isOk());

        // then: 메일 쪽으로 넘긴 파일 이름은 보고서 연도 2025 와 내려받은 날 20261127
        ArgumentCaptor<ExportFile> file = ArgumentCaptor.forClass(ExportFile.class);
        verify(protectedExport).export(any(), any(), any(), file.capture(), any(), any(), any());
        assertThat(file.getValue().fileName()).isEqualTo("연차_사용현황_2025_20261127.xlsx");
    }
}
