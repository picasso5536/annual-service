package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.license.LicenseService;
import com.company.leave.mail.AccountMailEvents;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * EmployeeService 의 비밀번호 관련 동작: 등록 시 임시 비밀번호, 관리자 재설정 메일, 본인 변경.
 * <p>지키는 규칙: 임시 비밀번호(12자)는 메일로만 가고 첫 로그인 때 바꿔야 한다, 관리자는 비밀번호를 알거나 정하지 못하고
 * 재설정 링크만 보낸다, 본인 변경은 새 비밀번호 규칙(KISA)과 현재 비밀번호 5회 제한(10분)을 따른다.
 * 본인 변경의 비밀번호 비교는 트랜잭션 밖에서 하고 저장만 짧게 한다(2026-11-10 점검 M2, 로그인과 같은 이유).
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안), docs/developer/developer-guide.md 5장(비밀번호 암호화·규칙·재설정).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("직원 비밀번호 처리")
class EmployeeServicePasswordTest {

    private static final String EMAIL = "new@company.com";

    @Mock
    private EmployeeRepository employeeRepository;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private LicenseService licenseService;
    @Mock
    private SessionTerminator sessionTerminator;
    @Mock
    private PasswordResetService passwordResetService;
    @Mock
    private PositionRepository positions;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4); // 테스트 속도용 낮은 강도
    private final TemporaryPasswordGenerator generator = new TemporaryPasswordGenerator();
    private EmployeeService service;

    /** 저장소·메일·세션은 가짜로, 비밀번호 해시·임시 비밀번호 생성기·부서장 지정은 실제 것으로 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employeeRepository, departmentRepository, passwordEncoder, eventPublisher,
                licenseService, sessionTerminator, generator, passwordResetService,
                new TeamLeadAssigner(org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class),
                        org.mockito.Mockito.mock(com.company.leave.notification.NotificationService.class), employeeRepository, departmentRepository), positions);
    }

    // 관리자가 초기 비밀번호를 알 수 없게 서버가 만들어 메일로만 보낸다. 메일 값과 저장된 해시가 같아야 실제로 로그인된다.
    @Test
    @DisplayName("등록하면 임시 비밀번호로 저장하고 변경을 요구하며 그 비밀번호를 메일로만 보낸다")
    void registerStoresTempPasswordRequiresChangeAndOnlyMailsIt() {
        // given: 같은 이메일이 없고, 저장하면 id 10 이 붙는다
        when(employeeRepository.findAllByEmailIgnoreCase(EMAIL)).thenReturn(List.of());
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> {
            Employee e = inv.getArgument(0);
            ReflectionTestUtils.setField(e, "id", 10L);
            return e;
        });

        // when: 직원 등록
        service.create(new EmployeeRequests.Create(EMAIL, "신입", null, null, null,
                LocalDate.of(2027, 1, 4), List.of()));

        // then: 이벤트 두 개(신규 입사 연차 부여, 계정 생성 메일) 중 메일에 12자 임시 비밀번호가 있고,
        // 저장된 해시와 맞으며 첫 로그인 변경이 요구된다
        ArgumentCaptor<Employee> saved = ArgumentCaptor.forClass(Employee.class);
        verify(employeeRepository).save(saved.capture());
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(events.capture());
        AccountMailEvents.AccountCreated mail = events.getAllValues().stream()
                .filter(AccountMailEvents.AccountCreated.class::isInstance)
                .map(AccountMailEvents.AccountCreated.class::cast)
                .findFirst().orElseThrow();

        assertThat(mail.email()).isEqualTo(EMAIL);
        assertThat(mail.temporaryPassword()).hasSize(12);
        assertThat(passwordEncoder.matches(mail.temporaryPassword(), saved.getValue().getPasswordHash())).isTrue();
        assertThat(saved.getValue().isPasswordChangeRequired()).isTrue();
    }

    // 응답에 실리면 등록한 관리자가 화면·네트워크 기록에서 직원의 첫 비밀번호를 볼 수 있다.
    @Test
    @DisplayName("등록 응답에는 임시 비밀번호가 들어가지 않는다")
    void registerResponseOmitsTempPassword() {
        // given: 같은 이메일이 없다
        when(employeeRepository.findAllByEmailIgnoreCase(EMAIL)).thenReturn(List.of());
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 직원 등록
        var response = service.create(new EmployeeRequests.Create(EMAIL, "신입", null, null, null,
                LocalDate.of(2027, 1, 4), List.of()));

        // then: 메일로 보낸 임시 비밀번호가 응답 어디에도 없다
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(events.capture());
        String temporaryPassword = events.getAllValues().stream()
                .filter(AccountMailEvents.AccountCreated.class::isInstance)
                .map(e -> ((AccountMailEvents.AccountCreated) e).temporaryPassword())
                .findFirst().orElseThrow();
        assertThat(response.toString()).doesNotContain(temporaryPassword);
    }

    // 관리자가 비밀번호를 정하거나 지우면 그 사이 본인이 로그인하지 못하고 관리자가 값을 알게 된다. 본인에게 링크만 보낸다.
    @Test
    @DisplayName("관리자 초기화는 비밀번호를 바꾸지 않고 재설정 메일만 보낸다")
    void adminResetSendsResetMailWithoutChangingPassword() {
        // given: 기존 비밀번호가 있는 직원
        Employee employee = employeeWithPassword("old-hash");
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));

        // when: 관리자가 비밀번호 초기화
        service.sendPasswordResetMail(5L);

        // then: 재설정 링크만 발급되고 비밀번호는 그대로
        verify(passwordResetService).issue(employee);
        assertThat(employee.getPasswordHash()).isEqualTo("old-hash");
    }

    // 변경 요구가 풀리지 않으면 첫 로그인 직원이 비밀번호를 바꾼 뒤에도 계속 변경 화면에 갇힌다.
    @Test
    @DisplayName("본인 변경에 성공하면 새 비밀번호로 바뀌고 변경 요구가 풀린다")
    void ownChangeSetsNewPasswordAndClearsChangeRequirement() {
        // given: 임시 비밀번호로 변경 요구 중인 직원
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        employee.requirePasswordChange();
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));
        String oldHash = employee.getPasswordHash();
        when(employeeRepository.changeOwnPassword(eq(5L), eq(oldHash), anyString())).thenReturn(1);

        // when: 규칙에 맞는 새 비밀번호(대·소문자·특수문자, 14자)로 변경
        service.changeMyPassword(5L, "Temp#Pass123", "myNewPassword!");

        // then: 새 비밀번호로 바뀌고 변경 요구가 풀린다
        assertThat(passwordEncoder.matches("myNewPassword!", employee.getPasswordHash())).isTrue();
        assertThat(employee.isPasswordChangeRequired()).isFalse();
    }

    @Test
    @DisplayName("현재 비밀번호가 틀리면 변경하지 않고 세션 만료가 아닌 400 입력 오류로 알린다")
    void wrongCurrentPasswordReturns400InputErrorNotSessionExpiry() {
        // given: 변경 요구 중인 직원
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        employee.requirePasswordChange();
        String before = employee.getPasswordHash();
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));

        // when & then: 틀린 현재 비밀번호 → 400 CURRENT_PASSWORD_MISMATCH, 비밀번호·변경 요구는 그대로
        // 401 이면 화면이 세션 만료로 보고 로그인 페이지로 보내 버린다
        assertThatThrownBy(() -> service.changeMyPassword(5L, "wrong", "myNewPassword!"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_MISMATCH);
                    assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
                    assertThat(ex.getMessage()).isEqualTo("현재 비밀번호가 올바르지 않습니다.");
                });
        assertThat(employee.getPasswordHash()).isEqualTo(before);
        assertThat(employee.isPasswordChangeRequired()).isTrue();
        verify(passwordResetService, never()).issue(any());
    }

    // 화면에서도 막지만, API 를 직접 불러 같은 값으로 "변경"해 첫 로그인 변경 요구를 풀지 못하게 한다.
    @Test
    @DisplayName("지금과 같은 비밀번호로는 바꿀 수 없어 변경 요구도 그대로 남는다")
    void samePasswordIsRejectedAndChangeRequirementRemains() {
        // given: 임시 비밀번호로 변경 요구 중인 직원
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        employee.requirePasswordChange();
        String before = employee.getPasswordHash();

        // when & then: 같은 값으로 변경 시도 → 입력 오류, 변경 요구는 남는다
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "Temp#Pass123"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("현재 비밀번호와 다른 비밀번호를 입력하세요.");
                });
        assertThat(employee.getPasswordHash()).isEqualTo(before);
        assertThat(employee.isPasswordChangeRequired()).isTrue();
    }

    // 새 비밀번호 규칙(PasswordPolicy)이 본인 변경 경로에서도 적용되는지, 규칙마다 다른 안내가 가는지 본다.
    @Test
    @DisplayName("새 비밀번호가 규칙에 맞지 않으면 바꾸지 않고 이유를 알린다")
    void rejectsPolicyViolatingNewPasswordWithReason() {
        // given: 변경 요구 중인 직원
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        employee.requirePasswordChange();
        String before = employee.getPasswordHash();
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));

        // when & then: 숫자만 8자(1종류) → 종류 부족 안내
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "12345678"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("2종류 이상");
                });
        // 한글은 쓸 수 없다(KISA 기준: 영문·숫자·특수문자만)
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "가".repeat(25)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("영문·숫자·특수문자만"));
        // 73자는 서버 오류(500) 대신 길이 안내(BCrypt 한도 72바이트)
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "Aa1!".repeat(18) + "b"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("너무 깁니다"));
        // then: 세 번 모두 비밀번호·변경 요구는 그대로
        assertThat(employee.getPasswordHash()).isEqualTo(before);
        assertThat(employee.isPasswordChangeRequired()).isTrue();
    }

    // 비밀번호 비교는 트랜잭션 밖이라(2026-11-10 점검 M2), 비교와 저장 사이에 다른 기기에서 비밀번호가 바뀔 수 있다.
    // 그때 옛 비밀번호를 맞혔다는 이유로 새 비밀번호를 덮어쓰면 안 된다.
    @Test
    @DisplayName("비교한 뒤 다른 곳에서 비밀번호가 바뀌었으면 저장하지 않고 현재 비밀번호가 틀렸다고 알린다")
    void doesNotSaveWhenPasswordChangedElsewhereAfterCheck() {
        // given: 현재 비밀번호는 맞지만, 저장할 때는 이미 다른 해시로 바뀌어 0줄이 바뀐다
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));
        when(employeeRepository.changeOwnPassword(eq(5L), anyString(), anyString())).thenReturn(0);

        // when & then: 현재 비밀번호 불일치(400)로 알리고 읽어 온 직원의 비밀번호도 그대로
        String before = employee.getPasswordHash();
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "myNewPassword!"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_MISMATCH));
        assertThat(employee.getPasswordHash()).isEqualTo(before);
    }

    // 같은 값 검사는 무거운 비밀번호 비교보다 먼저 한다(2026-11-10 점검 M2). 직원 조회도 하지 않아야 DB 를 건드리지 않는다.
    @Test
    @DisplayName("새 비밀번호가 현재 입력과 같으면 직원을 읽기 전에 돌려보낸다")
    void samePasswordIsRejectedBeforeReadingEmployee() {
        // when & then: 같은 값 → 입력 오류
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "Temp#Pass123"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        // then: 직원 조회·저장 없음
        verify(employeeRepository, never()).findById(any());
        verify(employeeRepository, never()).changeOwnPassword(any(), any(), any());
    }

    // 로그인 상태의 화면(자리를 비운 PC 등)에서 현재 비밀번호를 무한히 대입해 알아내지 못하게 한다.
    // 막힌 동안에는 맞는 값을 넣어도 막혀야 대입 결과를 알 수 없다.
    @Test
    @DisplayName("현재 비밀번호를 다섯 번 틀리면 맞혀도 잠시 막힌다")
    void fiveWrongCurrentPasswordsBlockTemporarilyEvenIfCorrect() {
        // given: 현재 비밀번호를 다섯 번 틀린 직원
        Employee employee = employeeWithPassword(passwordEncoder.encode("Temp#Pass123"));
        when(employeeRepository.findById(5L)).thenReturn(Optional.of(employee));
        for (int i = 0; i < EmployeeService.PASSWORD_MAX_ATTEMPTS; i++) {
            assertThatThrownBy(() -> service.changeMyPassword(5L, "wrong", "myNewPassword!"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_MISMATCH));
        }

        // when & then: 여섯 번째는 맞는 비밀번호여도 "10분 후" 안내로 막히고(로그인 차단과 같은 10분) 비밀번호는 그대로
        assertThatThrownBy(() -> service.changeMyPassword(5L, "Temp#Pass123", "myNewPassword!"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
                    assertThat(ex.getMessage()).contains("10분 후");
                });
        assertThat(passwordEncoder.matches("Temp#Pass123", employee.getPasswordHash())).isTrue();
    }

    // 이메일은 로그인 아이디다. 대소문자만 다른 두 계정이 생기면 로그인·비밀번호 재설정이 어느 계정인지 모호해진다.
    @Test
    @DisplayName("대소문자만 다른 이메일은 같은 주소로 보고 등록하지 않는다")
    void rejectsEmailDifferingOnlyInCase() {
        // given: user@company.com 이 이미 있다
        Employee existingEmployee = employeeWithPassword("hash");
        when(employeeRepository.findAllByEmailIgnoreCase("User@Company.com")).thenReturn(List.of(existingEmployee));

        // when & then: User@Company.com 등록은 EMAIL_DUPLICATED
        assertThatThrownBy(() -> service.create(new EmployeeRequests.Create("User@Company.com", "신입", null, null, null,
                java.time.LocalDate.of(2026, 1, 2), null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EMAIL_DUPLICATED));
    }

    /** 주어진 비밀번호 해시를 가진 직원(id 5, user@company.com)을 만든다. */
    private Employee employeeWithPassword(String passwordHash) {
        Employee employee = Employee.builder()
                .email("user@company.com")
                .passwordHash(passwordHash)
                .name("홍길동")
                .build();
        ReflectionTestUtils.setField(employee, "id", 5L);
        return employee;
    }
}
