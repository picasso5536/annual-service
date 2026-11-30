package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 백업 API 인가: 실행·목록은 인사관리자·시스템 관리자, 내려받기는 시스템 관리자만. 일반 직원·팀장은 모두 403.
 * DB는 기동하지 않는다.
 *
 * <p>백업 파일에는 전 직원 개인정보와 비밀번호 해시가 들어 있어, 파일을 밖으로 가져가는 내려받기·삭제·복원은
 * 시스템 관리자({@code admin} 계정)만 한다. 복원은 DB 전체를 되돌리므로 확인 문구 "복원"을 함께 보내야 한다.
 * 근거: {@code BackupController} 의 {@code @PreAuthorize}, docs/developer/developer-reference.html 10-2장.
 */
@DisplayName("백업 API 인가")
class BackupControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String NAME = "annual_leave_20261008_093000_manual.dump";
    private static final String SETTINGS = """
            {"enabled":true,"cron":"0 30 3 * * MON","keepMonths":6}
            """;
    private static final String RESTORE = "/api/backups/" + NAME + "/restore";
    private static final String CONFIRM = "{\"confirm\":\"복원\"}";
    private static final String DOWNLOAD = "/api/backups/" + NAME + "/download";

    @TempDir
    Path dir;

    private AnnotationConfigApplicationContext context;
    private BackupService service;
    private BackupSettingsService settings;
    private RestoreService restore;
    private MockMvc mvc;

    /** 메서드 보안을 켠 작은 스프링 컨텍스트에 컨트롤러와 가짜 서비스 세 개를 올린다. */
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(BackupService.class);
        context.register(MethodSecurity.class);
        context.registerBean(BackupService.class, () -> service);
        settings = mock(BackupSettingsService.class);
        context.registerBean(BackupSettingsService.class, () -> settings);
        restore = mock(RestoreService.class);
        context.registerBean(RestoreService.class, () -> restore);
        context.registerBean(BackupController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(BackupController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    /** 다음 테스트에 로그인 정보가 남지 않게 지운다. */
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 컨트롤러 전체에 HR 이상 조건이 걸려 있다. 새 엔드포인트가 이 조건에서 빠지지 않았는지 모든 길을 두드려 본다.
    @Test
    @DisplayName("일반 직원과 팀장은 백업을 보거나 실행하거나 내려받을 수 없다")
    void employeeAndLeadCannotViewRunOrDownloadBackups() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 그다음 팀장으로 로그인
            authenticate(Set.of(role));
            // when & then: 목록·실행·내려받기·삭제·설정 조회·미리보기·설정 저장 모두 403
            mvc.perform(get("/api/backups")).andExpect(status().isForbidden());
            mvc.perform(post("/api/backups")).andExpect(status().isForbidden());
            mvc.perform(get(DOWNLOAD)).andExpect(status().isForbidden());
            mvc.perform(delete("/api/backups/" + NAME)).andExpect(status().isForbidden());
            mvc.perform(get("/api/backups/settings")).andExpect(status().isForbidden());
            mvc.perform(get("/api/backups/settings/preview").param("cron", "0 0 2 * * *"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/backups/settings").contentType(MediaType.APPLICATION_JSON).content(SETTINGS))
                    .andExpect(status().isForbidden());
        }
        // then: 서비스까지 간 요청이 하나도 없다
        verifyNoInteractions(service, settings, restore);
    }

    // 인사관리자는 백업을 만들 수는 있지만, 개인정보가 든 파일을 가져가거나 지우는 일은 시스템 관리자만 한다.
    @Test
    @DisplayName("인사관리자는 백업을 보고 실행하지만 내려받거나 지울 수는 없다")
    void hrAdminCanViewAndRunButNotDownloadOrDelete() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 목록·실행은 200, 내려받기·삭제는 403
        mvc.perform(get("/api/backups")).andExpect(status().isOk());
        mvc.perform(post("/api/backups")).andExpect(status().isOk());
        mvc.perform(get(DOWNLOAD)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/backups/" + NAME)).andExpect(status().isForbidden());
        // then: 목록 조회와 수동 백업만 실행되고, 파일 찾기·삭제는 호출되지 않았다
        verify(service).overview();
        verify(service).backup(Kind.MANUAL);
        verify(service, never()).resolve(anyString());
        verify(service, never()).delete(anyString());
    }

    // 내려받기는 파일 이름 그대로 첨부로 내려가야 관리자가 다른 서버에 옮겨 복원할 수 있다.
    @Test
    @DisplayName("시스템 관리자는 백업 파일을 내려받고 지울 수 있다")
    void systemAdminCanDownloadAndDeleteBackups() throws Exception {
        // given: 임시 폴더의 백업 파일, 시스템 관리자로 로그인
        Path file = Files.writeString(dir.resolve(NAME), "PGDMP");
        when(service.resolve(NAME)).thenReturn(file);
        authenticate(Set.of(Role.SYSTEM_ADMIN));

        // when & then: 내려받기는 파일 이름이 붙은 첨부로 내용 그대로, 실행·삭제도 200
        mvc.perform(get(DOWNLOAD))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"" + NAME + "\""))
                .andExpect(content().bytes("PGDMP".getBytes()));
        mvc.perform(post("/api/backups")).andExpect(status().isOk());
        mvc.perform(delete("/api/backups/" + NAME)).andExpect(status().isOk());
        // then: 백업 실행과 그 파일 삭제가 서비스까지 갔다
        verify(service).backup(any());
        verify(service).delete(NAME);
    }

    // 복원은 DB 전체를 되돌리고 모두를 로그아웃시키므로 인사관리자에게도 열지 않는다.
    @Test
    @DisplayName("인사관리자 팀장 직원은 복원하거나 복원 전 확인을 할 수 없다")
    void nonSystemAdminsCannotRestoreOrPreCheck() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.TEAM_LEAD, Role.EMPLOYEE)) {
            // given: 인사관리자·팀장·직원으로 차례로 로그인
            authenticate(Set.of(role));
            // when & then: 확인 문구를 보내도 복원은 403, 복원 전 확인도 403
            mvc.perform(post(RESTORE).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/backups/" + NAME + "/check")).andExpect(status().isForbidden());
        }
        // then: 복원 서비스는 한 번도 불리지 않았다
        verifyNoInteractions(restore);
    }

    // 잘못 누른 요청 하나로 DB 가 되돌아가지 않게, 정확히 "복원"이라고 쓴 요청만 받는다. 띄어쓰기도 다르면 거절.
    @Test
    @DisplayName("확인 문구 복원이 없거나 다르면 400이고 복원하지 않는다")
    void missingOrWrongConfirmPhraseReturns400() throws Exception {
        // given: 시스템 관리자로 로그인
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when & then: 본문 없음, 빈 본문, "복 원" 모두 400
        mvc.perform(post(RESTORE)).andExpect(status().isBadRequest());
        mvc.perform(post(RESTORE).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(RESTORE).contentType(MediaType.APPLICATION_JSON).content("{\"confirm\":\"복 원\"}"))
                .andExpect(status().isBadRequest());
        // then: 복원 서비스는 불리지 않았다
        verifyNoInteractions(restore);
    }

    // 복원 대상은 백업 폴더의 파일과 다른 서버에서 가져온(import) 파일 둘 다다. source 값이 서비스에 바르게 전해져야 한다.
    @Test
    @DisplayName("시스템 관리자는 확인 문구와 함께 복원하고 가져온 파일도 고를 수 있다")
    void systemAdminRestoresWithConfirmPhraseIncludingUploaded() throws Exception {
        // given: 시스템 관리자로 로그인
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when & then: 백업 폴더 파일을 확인 문구와 함께 복원하면 200
        mvc.perform(post(RESTORE).contentType(MediaType.APPLICATION_JSON).content(CONFIRM))
                .andExpect(status().isOk());
        // 복원하면 로그인이 끝나므로(세션 삭제·인증 정보 비움) 다시 로그인한 것으로 둔다
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when & then: 가져온 파일(source=import) 복원과 복원 전 확인도 200
        mvc.perform(post("/api/backups/old.dump/restore").param("source", "import")
                .contentType(MediaType.APPLICATION_JSON).content(CONFIRM)).andExpect(status().isOk());
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        mvc.perform(get("/api/backups/" + NAME + "/check")).andExpect(status().isOk());
        // then: 파일 이름·종류(BACKUP/IMPORT)·실행한 사람(1번, "사용자")이 서비스에 그대로 전해졌다
        verify(restore).restore(NAME, RestoreService.Source.BACKUP, 1L, "사용자");
        verify(restore).restore("old.dump", RestoreService.Source.IMPORT, 1L, "사용자");
        verify(restore).check(NAME, RestoreService.Source.BACKUP);
    }

    // 자동 백업 시각·보관 기간은 정책 화면의 백업 탭에서 인사관리자도 정한다.
    @Test
    @DisplayName("인사관리자는 자동 백업 설정을 보고 바꿀 수 있다")
    void hrAdminCanViewAndChangeAutoBackupSettings() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 설정 조회·미리보기·저장 모두 200
        mvc.perform(get("/api/backups/settings")).andExpect(status().isOk());
        mvc.perform(get("/api/backups/settings/preview").param("cron", "0 0 2 * * *")).andExpect(status().isOk());
        mvc.perform(put("/api/backups/settings").contentType(MediaType.APPLICATION_JSON).content(SETTINGS))
                .andExpect(status().isOk());
        // then: 세 요청 모두 설정 서비스까지 갔다
        verify(settings).get();
        verify(settings).preview("0 0 2 * * *");
        verify(settings).update(any());
    }

    // 보관 기간은 1~24개월, cron 은 비어 있으면 안 된다(BackupDtos.SettingsRequest 검증). 서비스에 닿기 전에 막는다.
    @Test
    @DisplayName("범위를 벗어난 설정은 400이다")
    void outOfRangeSettingsReturn400() throws Exception {
        // given: 시스템 관리자로 로그인
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when & then: 보관 25개월, 공백뿐인 cron 모두 400
        mvc.perform(put("/api/backups/settings").contentType(MediaType.APPLICATION_JSON)
                .content(SETTINGS.replace("\"keepMonths\":6", "\"keepMonths\":25"))).andExpect(status().isBadRequest());
        mvc.perform(put("/api/backups/settings").contentType(MediaType.APPLICATION_JSON)
                .content(SETTINGS.replace("0 30 3 * * MON", " "))).andExpect(status().isBadRequest());
        // then: 설정 서비스는 불리지 않았다
        verifyNoInteractions(settings);
    }

    /** 주어진 역할의 1번 직원("사용자")으로 로그인한 상태를 만든다. 시스템 관리자면 시스템 계정으로 둔다. */
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
