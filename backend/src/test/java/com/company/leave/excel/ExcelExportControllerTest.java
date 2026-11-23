package com.company.leave.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.audit.AuditNotes;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.EmployeeController;
import com.company.leave.employee.EmployeeExcelService;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.ExportPasswordMailService;
import com.company.leave.mail.MailRecorder;
import com.company.leave.report.LeaveReportService;
import com.company.leave.report.ReportController;
import com.company.leave.report.ReportScope;
import com.company.leave.report.ReportScopeService;
import com.company.leave.security.UserPrincipal;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 엑셀 내려받기 API(연차현황표·사용자 엑셀)를 실제 {@link ProtectedExportService} 와 함께 끝까지 돌려 본다(메일 발송기·직원 저장소만 가짜,
 * DB 없음). 권한(@PreAuthorize)도 실제로 거친다.
 * <p>지키는 규칙: POST 본문으로만 받고(사유가 주소에 남지 않게, 옛 GET 우회로 없음), 사유 필수, 비밀번호 받는 사람 규칙,
 * 메일 실패면 파일 없이 502, 응답 머리글에는 일부 가린 주소만, 이벤트 로그 문구(요청 속성)에 사유·받는 사람은 있고 비밀번호는 없다.
 * 사용자 엑셀은 인사관리자·시스템 관리자만.
 * <p>근거: docs/decisions/2026-10-30-encrypted-excel-export.md.
 */
@DisplayName("엑셀 내려받기 API(비밀번호를 건 파일)")
class ExcelExportControllerTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String REPORT = "/api/reports/leave-usage/export";
    private static final String EMPLOYEES = "/api/employees/export";

    private AnnotationConfigApplicationContext context;
    private MockMvc mvc;
    private EmployeeRepository employees;
    private JavaMailSender mailSender;
    private LeaveReportService reports;
    private EmployeeExcelService excel;

    private Employee hrAdmin;
    private Employee admin;

    // 두 컨트롤러를 실제 내려받기 서비스와 함께 올린다. 엑셀은 시트 하나짜리 파일로 대신한다
    @BeforeEach
    void setUp() throws Exception {
        employees = mock(EmployeeRepository.class);
        mailSender = mock(JavaMailSender.class);
        lenient().when(mailSender.createMimeMessage()).thenAnswer(inv -> SentMails.blank());
        ProtectedExportService service = new ProtectedExportService(employees,
                new ExportPasswordMailService(mailSender,
                        new AccountMailProperties("no-reply@company.com", "https://leave.company.com"), MailRecorder.NONE),
                Clock.fixed(Instant.parse("2026-10-30T05:05:00Z"), ZoneId.of("Asia/Seoul")));
        reports = mock(LeaveReportService.class);
        byte[] xlsx = ExcelEncryptionTest.xlsxWithText("연차 내용");
        lenient().when(reports.exportUsage(anyInt(), any(), any(), any())).thenReturn(xlsx);
        excel = mock(EmployeeExcelService.class);
        lenient().when(excel.export()).thenReturn(xlsx);
        ReportScopeService scopes = mock(ReportScopeService.class);
        lenient().when(scopes.of(any())).thenReturn(ReportScope.ALL);

        context = new AnnotationConfigApplicationContext();
        context.register(MethodSecurity.class);
        context.registerBean(ProtectedExportService.class, () -> service);
        context.registerBean(LeaveReportService.class, () -> reports);
        context.registerBean(ReportScopeService.class, () -> scopes);
        context.registerBean(EmployeeService.class, () -> mock(EmployeeService.class));
        context.registerBean(EmployeeExcelService.class, () -> excel);
        context.registerBean(SessionTerminator.class, () -> mock(SessionTerminator.class));
        context.registerBean(ReportController.class);
        context.registerBean(EmployeeController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(ReportController.class),
                        context.getBean(EmployeeController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        hrAdmin = employee(2L, "hr.kim@company.com", "인사담당", Role.HR_ADMIN, false, EmployeeStatus.ACTIVE);
        admin = employee(1L, "admin", "관리자", Role.SYSTEM_ADMIN, true, EmployeeStatus.ACTIVE);
        employee(8L, "kim@company.com", "김재직", Role.EMPLOYEE, false, EmployeeStatus.ACTIVE);
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 사용자 엑셀에는 전 직원 개인정보가 있다. 비밀번호를 걸었다고 팀장·사원에게 열면 안 된다.
    @Test
    @DisplayName("사원과 팀장은 사용자 엑셀을 내려받을 수 없다")
    void employeeAndLeadCannotDownloadUserExcel() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            login(employee(9L, "lead@company.com", "팀장", role, false, EmployeeStatus.ACTIVE));
            // when & then: 403
            mvc.perform(download(EMPLOYEES, "{\"reason\":\"확인\"}")).andExpect(status().isForbidden());
        }
        // then: 엑셀도 메일도 없다
        verifyNoInteractions(excel);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    // 끝까지 한 번: 파일은 비밀번호로 잠겨 오고, 메일 비밀번호로 열리며, 화면에는 가린 주소만, 이벤트 로그 문구에는 비밀번호가 없다.
    @Test
    @DisplayName("인사관리자는 사유를 적으면 비밀번호를 건 사용자 엑셀과 보낸 주소를 받는다")
    void hrWithReasonGetsProtectedUserExcelAndMailedAddress() throws Exception {
        // given: 인사관리자로 로그인
        login(hrAdmin);

        // when: 사유를 적어 사용자 엑셀을 내려받는다
        MvcResult result = mvc.perform(download(EMPLOYEES, "{\"reason\":\"인사 감사 제출\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(ProtectedExportService.MAIL_TO_HEADER,
                        URLEncoder.encode("hr***@company.com", StandardCharsets.UTF_8)))
                .andReturn();

        // then: 받은 파일은 메일의 비밀번호로 열린다
        String password = SentMails.password(sentMail());
        byte[] body = result.getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(ExcelEncryption.decrypt(body, password)))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("연차 내용");
        }
        // then: 이벤트 로그에 붙일 문구에는 사유·받는 사람이 있고 비밀번호는 없다. 응답 머리글에도 비밀번호는 없다
        String note = AuditNotes.of(result.getRequest());
        assertThat(note).isEqualTo("사유: 인사 감사 제출 · 비밀번호 받는 사람 인사담당");
        assertThat(note).doesNotContain(password);
        assertThat(result.getResponse().getHeaderNames())
                .allSatisfy(name -> assertThat(result.getResponse().getHeader(name)).doesNotContain(password));
    }

    // 사유 없이는 내려받을 수 없다. 화면이 막아도 API 를 직접 부르면 들어오므로 서버가 막는다.
    @Test
    @DisplayName("사유 없이 연차현황표를 내려받으면 400과 안내를 받는다")
    void leaveReportWithoutReasonReturns400WithMessage() throws Exception {
        // given: 인사관리자로 로그인
        login(hrAdmin);

        // when & then: 400, 사유를 적으라는 안내
        mvc.perform(download(REPORT, "{\"year\":2026,\"reason\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("내려받는 사유를 적어 주세요."));
        // then: 엑셀을 만들지 않았다
        verifyNoInteractions(reports);
    }

    // 사유를 받지 않던 옛 GET 주소가 남으면 우회로가 된다. GET 은 사용자 단건 조회(/{id})로 해석돼 숫자가 아니라 400 이다.
    @Test
    @DisplayName("옛 GET 주소로는 사용자 엑셀을 받을 수 없다")
    void oldGetUrlCannotDownloadUserExcel() throws Exception {
        // given: 인사관리자로 로그인
        login(hrAdmin);

        // when & then: 200 이 아니다(400)
        mvc.perform(get(EMPLOYEES)).andExpect(status().isBadRequest());
        // then: 엑셀을 만들지 않았다
        verifyNoInteractions(excel);
    }

    // admin 은 메일 주소가 없어 받는 사람을 꼭 골라야 하고, 고른 재직자에게 비밀번호가 간다. 고르지 않으면 막는 규칙은
    // ProtectedExportServiceTest 가 본다. 여기서는 본문의 passwordRecipientId 가 서비스까지 가고 응답 머리글에 실리는지 본다.
    @Test
    @DisplayName("admin이 고른 받는 사람에게 비밀번호가 간다")
    void adminChosenRecipientGetsPassword() throws Exception {
        // given: admin 으로 로그인
        login(admin);

        // when & then: 김재직(8)을 고르면 200, 가린 주소는 김재직 것
        mvc.perform(download(REPORT, "{\"year\":2026,\"reason\":\"감사 자료\",\"passwordRecipientId\":8}"))
                .andExpect(status().isOk())
                .andExpect(header().string(ProtectedExportService.MAIL_TO_HEADER,
                        URLEncoder.encode("ki***@company.com", StandardCharsets.UTF_8)));
        // then: 메일은 김재직에게
        assertThat(sentMail().getRecipients(Message.RecipientType.TO)[0].toString()).isEqualTo("kim@company.com");
    }

    // 사용자 결정: 메일이 실패하면 파일도 주지 않는다. 엑셀 대신 오류 JSON(502)이 와야 화면이 안내를 띄운다.
    @Test
    @DisplayName("메일이 실패하면 파일 없이 502와 안내를 받는다")
    void mailFailureReturns502WithMessageAndNoFile() throws Exception {
        // given: 인사관리자, SMTP 가 거부한다
        login(hrAdmin);
        doThrow(new MailSendException("smtp down")).when(mailSender).send(any(MimeMessage.class));

        // when & then: 502 EXPORT_MAIL_FAILED와 안내 문구, 비밀번호 머리글 없음
        mvc.perform(download(REPORT, "{\"year\":2026,\"reason\":\"점검\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("EXPORT_MAIL_FAILED"))
                .andExpect(jsonPath("$.error.message").value(ErrorCode.EXPORT_MAIL_FAILED.defaultMessage()))
                .andExpect(header().doesNotExist(ProtectedExportService.MAIL_TO_HEADER));
    }

    // --- 도우미 ---

    /** 본문(JSON)을 실은 내려받기 요청 */
    private static MockHttpServletRequestBuilder download(String path, String json) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    /** 저장소에서 찾을 수 있는 직원 */
    private Employee employee(Long id, String email, String name, Role role, boolean system, EmployeeStatus status) {
        Employee e = Employee.builder().email(email).name(name).role(role).systemAccount(system).status(status).build();
        ReflectionTestUtils.setField(e, "id", id);
        lenient().when(employees.findById(id)).thenReturn(Optional.of(e));
        return e;
    }

    private static void login(Employee e) {
        UserPrincipal principal = UserPrincipal.from(e);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 마지막으로 보낸 메일 */
    private MimeMessage sentMail() {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender, org.mockito.Mockito.atLeastOnce()).send(captor.capture());
        return captor.getValue();
    }
}
