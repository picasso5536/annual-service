package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.dto.InitialAccountRequest;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.TeamLeadAssigner;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.notification.NotificationService;
import com.company.leave.position.PositionRepository;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 처음 관리 계정의 첫 로그인 변경(InitialAccountService): 아이디와 비밀번호를 한 번에 바꾸고 모든 로그인을 끝낸다.
 * <p>지키는 규칙: 새 아이디는 admin 이 들어가면 안 되고(대소문자 무시)·다른 사용자와 중복 금지, 새 비밀번호는 일반 사용자와 같은
 * 규칙에 더해 admin 이 들어가면 안 되고 지금 비밀번호와 달라야 한다, 지금 비밀번호가 틀리면 아무것도 바뀌지 않는다,
 * 성공하면 모든 세션을 끝낸다. 이벤트 로그에는 가린 새 아이디(앞 두 글자 + ***)만 남고 비밀번호는 남지 않는다.
 * <p>근거: docs/decisions/2026-11-12-initial-admin-account.md(선임 지시, 2026-11-23 UI 테스트 피드백),
 * docs/policy/policy-overview.md 14장(계정과 보안).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("처음 관리 계정 아이디·비밀번호 변경")
class InitialAccountServiceTest {

    private static final long ADMIN_ID = 1L;
    private static final String INITIAL_PASSWORD = "admin1234!";
    private static final String NEW_PASSWORD = "Leave#2026";

    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private SessionTerminator sessionTerminator;
    @Mock
    private AuditService auditService;
    @Mock
    private PasswordResetService passwordResetService;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4); // 테스트 속도용 낮은 강도
    private InitialAccountService service;
    private Employee admin;

    /** V1 이 만든 것과 같은 처음 관리 계정(아이디 admin, 비밀번호 admin1234!, 변경 요구)을 저장소가 돌려주게 한다 */
    @BeforeEach
    void setUp() {
        EmployeeService employeeService = new EmployeeService(employeeRepository, mock(DepartmentRepository.class),
                passwordEncoder, mock(ApplicationEventPublisher.class), mock(LicenseService.class), sessionTerminator,
                new TemporaryPasswordGenerator(), passwordResetService,
                new TeamLeadAssigner(auditService, mock(NotificationService.class), employeeRepository,
                        mock(DepartmentRepository.class)),
                mock(PositionRepository.class));
        service = new InitialAccountService(employeeRepository, employeeService, passwordEncoder, passwordResetService,
                sessionTerminator, auditService, TransactionOperations.withoutTransaction(),
                new HttpSessionCsrfTokenRepository());
        admin = Employee.builder().email("admin").passwordHash(passwordEncoder.encode(INITIAL_PASSWORD))
                .name("시스템관리자").role(Role.SYSTEM_ADMIN).systemAccount(true).build();
        admin.requirePasswordChange();
        ReflectionTestUtils.setField(admin, "id", ADMIN_ID);
        lenient().when(employeeRepository.findById(ADMIN_ID)).thenReturn(Optional.of(admin));
        lenient().when(employeeRepository.findByEmail(anyString())).thenReturn(Optional.empty());
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // admin 을 다시 고르면 누구나 아는 아이디가 그대로 남는다. email_hash 가 소문자·앞뒤 공백을 지우고 만들어지므로
    // 대소문자나 공백만 바꾼 값도 같은 아이디라 막아야 한다.
    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"Admin", " admin "})
    @DisplayName("새 아이디가 대소문자나 앞뒤 공백만 다른 admin 이면 거절한다")
    void rejectsAdminDifferingOnlyInCaseOrSpaces(String newLoginId) {
        // when & then: 아이디 오류이고 비밀번호는 바뀌지 않는다
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, newLoginId, NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("아이디에는 admin 을 넣을 수 없습니다. 다른 아이디를 입력하세요.");
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 2026-11-23 UI 테스트 피드백: sysAdmin, admin2 처럼 admin 을 붙이거나 앞에 둔 아이디도 짐작하기 쉬워 막기로 했다.
    // 예전 검사는 admin 과 똑같은 값만 막아 이런 아이디가 그대로 저장됐다.
    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"sysAdmin", "admin2", "my-ADMIN-01"})
    @DisplayName("새 아이디에 admin 이 들어가 있으면 대소문자와 상관없이 거절한다")
    void rejectsLoginIdContainingAdmin(String newLoginId) {
        // when & then: 아이디 오류(400)이고 비밀번호는 바뀌지 않는다
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, newLoginId, NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("아이디에는 admin 을 넣을 수 없습니다. 다른 아이디를 입력하세요.")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 처음 비밀번호(admin1234!)를 조금만 바꾼 값(Admin5678! 등)이 남지 않게 한다. 일반 사용자 규칙(PasswordPolicy)에는 없는,
    // 이 변경에만 있는 규칙이라 따로 본다(2026-11-23 UI 테스트 피드백).
    @Test
    @DisplayName("새 비밀번호에 admin 이 들어가 있으면 대소문자와 상관없이 거절한다")
    void rejectsNewPasswordContainingAdmin() {
        // when & then: 일반 규칙은 맞지만 Admin 이 들어간 비밀번호는 비밀번호 오류이고 바뀌지 않는다
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "it-ops", "Admin5678!")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("비밀번호에는 admin 을 넣을 수 없습니다. 다른 비밀번호를 입력하세요.")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 새 아이디에 @ 가 있으면 메일 주소로 보여 공지·엑셀 비밀번호·비밀번호 찾기 메일이 그 주소로 간다.
    // 관리 전용 계정은 메일 주소가 없는 계정으로 두기로 했다(2026-11-12 사용자 결정).
    @Test
    @DisplayName("새 아이디에 @ 가 있으면 거절한다")
    void rejectsLoginIdContainingAtSign() {
        // when & then: @ 가 들어간 메일 주소 모양 아이디는 아이디 오류이고 비밀번호는 바뀌지 않는다
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "it@company.com", NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("아이디에는 @ 를 쓸 수 없습니다.")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 로그인은 아이디의 email_hash 로 찾는다. 다른 사용자와 겹치면 두 사람 중 누구로 로그인되는지 알 수 없다.
    // 직원 아이디는 보통 메일 주소라 @ 금지로 거의 겹치지 않지만, 검사와 저장 사이의 경합까지 막으려고 남긴 검사다.
    @Test
    @DisplayName("다른 사용자가 쓰는 아이디는 거절한다")
    void rejectsLoginIdUsedByAnotherEmployee() {
        // given: 직원 7번이 hr-ops 를 쓴다(대소문자 무시로 찾힌다)
        Employee other = Employee.builder().email("hr-ops").name("김인사").build();
        ReflectionTestUtils.setField(other, "id", 7L);
        when(employeeRepository.findByEmail("HR-Ops")).thenReturn(Optional.of(other));

        // when & then: 중복 아이디 오류
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "HR-Ops", NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("이미 사용 중인 아이디")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.EMAIL_DUPLICATED);
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 세션을 가로챈 사람이 지금 비밀번호 없이 계정을 가져가지 못하게 한다. 실패 기록에는 입력한 새 아이디를 남기지 않는다.
    @Test
    @DisplayName("지금 비밀번호가 틀리면 아무것도 바꾸지 않고 실패를 기록한다")
    void wrongCurrentPasswordChangesNothingAndRecordsFailure() {
        // when & then: 지금 비밀번호 틀림
        assertThatThrownBy(() -> change(new InitialAccountRequest("wrong-pass1!", "it-ops", NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_MISMATCH);

        // then: 저장·세션 종료 없음, 실패 기록에는 새 아이디가 없다
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
        verify(sessionTerminator, never()).terminateAll(anyLong());
        verify(auditService).record(eq(ADMIN_ID), eq("시스템관리자"), eq(InitialAccountService.AUDIT_ACTION), eq("auth"),
                eq("1"), argThat(detail -> detail.contains("실패") && !detail.contains("it-ops")), eq(false));
    }

    // 같은 비밀번호로 "바꾸면" 누구나 아는 admin1234! 가 그대로 남는다. 무거운 비밀번호 비교 전에 돌려보낸다.
    @Test
    @DisplayName("새 비밀번호가 지금 비밀번호와 같으면 거절한다")
    void rejectsNewPasswordSameAsCurrent() {
        // when & then: 같은 비밀번호 오류
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "it-ops", INITIAL_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("현재 비밀번호와 다른 비밀번호를 입력하세요.");
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 관리 계정도 일반 사용자와 같은 비밀번호 규칙을 따른다. 아이디 포함 검사는 바꾼 뒤에 쓸 새 아이디로 한다.
    @Test
    @DisplayName("새 비밀번호에 새 아이디가 들어 있으면 규칙 위반으로 거절한다")
    void rejectsNewPasswordContainingNewLoginId() {
        // when & then: 새 아이디 leaveops 를 넣은 비밀번호는 정책 위반
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "leaveops", "Leaveops#12")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("비밀번호에 아이디(이메일 @ 앞부분)를 넣을 수 없습니다.");
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 바꾼 뒤에도 옛 세션이 남으면 admin 으로 로그인했던 브라우저가 계속 쓴다. 변경 요구도 풀려야 다음 로그인이 막히지 않는다.
    @Test
    @DisplayName("성공하면 아이디·비밀번호를 저장하고 변경 요구를 풀고 모든 세션을 끝낸다")
    void successSavesAccountClearsFlagAndEndsAllSessions() {
        // given: 저장 쿼리가 한 줄을 바꾼다(비밀번호·변경 요구 해제), 이 브라우저의 세션
        when(employeeRepository.changeOwnPassword(eq(ADMIN_ID), eq(admin.getPasswordHash()), anyString()))
                .thenAnswer(inv -> {
                    admin.setOwnPassword(inv.getArgument(2));
                    return 1;
                });
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/initial-account");
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);

        // when: 새 아이디 " it-ops "(앞뒤 공백), 새 비밀번호로 바꾼다
        service.change(ADMIN_ID, new InitialAccountRequest(INITIAL_PASSWORD, " it-ops ", NEW_PASSWORD),
                request, new MockHttpServletResponse());

        // then: 아이디는 공백을 지워 저장되고, 새 비밀번호가 맞고, 변경 요구·첫 로그인 상태가 풀린다
        assertThat(admin.getEmail()).isEqualTo("it-ops");
        assertThat(passwordEncoder.matches(NEW_PASSWORD, admin.getPasswordHash())).isTrue();
        assertThat(admin.isPasswordChangeRequired()).isFalse();
        assertThat(admin.isLoginIdChangeRequired()).isFalse();
        // then: 모든 세션을 끝내고 이 브라우저 세션도 무효다
        verify(sessionTerminator).terminateAll(ADMIN_ID);
        assertThat(session.isInvalid()).isTrue();
        // then: 이벤트 로그에 옛 아이디 → 가린 새 아이디(앞 두 글자 + ***)가 남고, 새 아이디 전체와 비밀번호는 없다
        verify(auditService).record(eq(ADMIN_ID), eq("시스템관리자"), eq(InitialAccountService.AUDIT_ACTION),
                eq("auth"), eq("1"), argThat(detail -> detail.equals("초기 계정 설정: 아이디 admin → it*** · 모든 기기 로그아웃")
                        && !detail.contains("it-ops") && !detail.contains(NEW_PASSWORD)
                        && !detail.contains(INITIAL_PASSWORD)), eq(true));
    }

    // 이 기능은 처음 설치한 관리 계정만의 길이다. 이미 바꾼 뒤나 일반 직원이 부르면 사용자 관리의 "아이디 바꾸기 금지"를 우회하게 된다.
    @Test
    @DisplayName("아이디를 이미 바꾼 관리 계정은 쓸 수 없다")
    void rejectsAccountWhoseLoginIdWasAlreadyChanged() {
        // given: 이미 it-ops 로 바꾼 관리 계정
        admin.changeEmail("it-ops");

        // when & then: 403 계열 오류이고 저장하지 않는다
        assertThatThrownBy(() -> change(new InitialAccountRequest(INITIAL_PASSWORD, "other-ops", NEW_PASSWORD)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        verify(employeeRepository, never()).changeOwnPassword(anyLong(), anyString(), anyString());
    }

    // 세션 없는 요청으로 서비스를 부른다(실패 경로는 세션을 건드리지 않는다)
    private void change(InitialAccountRequest req) {
        service.change(ADMIN_ID, req, new MockHttpServletRequest(), new MockHttpServletResponse());
    }
}
