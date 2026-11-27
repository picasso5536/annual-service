package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.auth.SessionTerminator;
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
 * 사용자 엑셀 내보내기 파일 이름: "사용자_목록_{내려받은 날 yyyyMMdd}.xlsx"(한글을 못 읽는 프로그램에는
 * "employees_{yyyyMMdd}.xlsx"). 내려받은 날은 서울 날짜이고, 연차현황표 파일 이름(ReportControllerFileNameTest)과 같은 방식이다.
 * 화면은 서버가 준 이름(Content-Disposition)으로 저장하고, 비밀번호 메일에 적히는 파일 이름도 같은 값이다.
 * <p>근거: docs/policy/policy-overview.md "사용자 관리"의 엑셀 내보내기, 2026-11-27 UI 테스트 요청.
 */
@DisplayName("사용자 엑셀 내보내기 파일 이름(내려받은 날)")
class EmployeeControllerFileNameTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private ProtectedExportService protectedExport;
    private MockMvc mvc;

    /**
     * 서울은 2026-11-27 00:30, 세계 표준시(UTC)는 아직 11-26 인 시각으로 시계를 고정한다. 엑셀 생성·비밀번호 메일은
     * 가짜가 맡고, 1번 인사관리자로 로그인해 둔다.
     */
    @BeforeEach
    void setUp() {
        EmployeeExcelService excel = mock(EmployeeExcelService.class);
        when(excel.export()).thenReturn(new byte[] {1});
        protectedExport = ProtectedExportStub.passThrough();
        Clock clock = Clock.fixed(Instant.parse("2026-11-26T15:30:00Z"), SEOUL);
        mvc = MockMvcBuilders.standaloneSetup(new EmployeeController(mock(EmployeeService.class), excel,
                        mock(SessionTerminator.class), protectedExport, clock))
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

    // 여러 번 내려받으면 모두 employees.xlsx 라 어느 날 받은 목록인지 알 수 없었다(사용자 요청).
    // 시계가 UTC 로 읽히면 서울 자정~09시에 받은 파일에 전날 날짜가 붙으므로, UTC 로는 아직 전날인 시각으로 본다.
    @Test
    @DisplayName("파일 이름에 서울 기준 내려받은 날이 붙고 영문 이름도 같은 날짜다")
    void fileNameCarriesSeoulDownloadDate() throws Exception {
        // given: 서울 2026-11-27 00:30 에 내려받는다
        String koreanName = "사용자_목록_20261127.xlsx";

        // when: 내려받기 요청
        String disposition = mvc.perform(post("/api/employees/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"인사 점검\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION);

        // then: 한글 이름(filename*)과 한글을 못 읽는 프로그램용 영문 이름(filename) 모두 같은 날짜
        assertThat(disposition)
                .contains("filename=\"employees_20261127.xlsx\"")
                .contains("filename*=UTF-8''" + URLEncoder.encode(koreanName, StandardCharsets.UTF_8));
    }

    // 비밀번호 메일 본문의 "파일: 사용자 엑셀 (…)" 이 실제로 받은 파일 이름과 다르면 어느 파일의 비밀번호인지 헷갈린다.
    @Test
    @DisplayName("비밀번호 메일에 적는 파일 이름도 내려받은 파일 이름과 같다")
    void passwordMailUsesSameFileName() throws Exception {
        // when: 서울 2026-11-27 에 내려받는다
        mvc.perform(post("/api/employees/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"인사 점검\"}"))
                .andExpect(status().isOk());

        // then: 메일 쪽으로 넘긴 파일 이름은 사용자_목록_20261127.xlsx
        ArgumentCaptor<ExportFile> file = ArgumentCaptor.forClass(ExportFile.class);
        verify(protectedExport).export(any(), any(), any(), file.capture(), any(), any(), any());
        assertThat(file.getValue().fileName()).isEqualTo("사용자_목록_20261127.xlsx");
    }
}
