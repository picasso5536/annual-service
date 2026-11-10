package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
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
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.license.LicenseService;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 등록·수정의 입사일 상한: 입사일은 오늘까지만 받는다. 엑셀 등록도 같은 등록(create)을 거친다.
 * <p>미래 입사일로 만든 계정도 바로 재직이라 입사 전에 로그인해 휴가 신청(당겨쓰기 포함) 같은 기능을 쓸 수 있었다
 * (2026-11-10 사용자 발견·결정: 상한은 오늘).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 입사일 상한(오늘까지)")
class EmployeeServiceHireDateTest {

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private TeamLeadAssigner leadAssigner;
    @Mock private PositionRepository positions;

    /** 고정 시계의 오늘(TestClock: 2026-10-21) */
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);

    private EmployeeService service;

    /** 오늘이 2026-10-21 로 고정된 서비스. 저장은 받은 직원을 그대로 돌려준다. */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, leadAssigner, positions, TestClock.CLOCK);
        lenient().when(employees.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    // 상한이 "오늘 포함"인지 본다. 하루 차이로 막으면 오늘 입사한 사람을 등록할 수 없다.
    @Test
    @DisplayName("오늘 입사일은 등록된다")
    void createAcceptsToday() {
        // given: 입사일이 오늘인 사원 등록 요청
        EmployeeRequests.Create req = createRequest(TODAY);

        // when: 등록
        EmployeeResponse saved = service.create(req);

        // then: 입사일 오늘로 저장
        assertThat(saved.hireDate()).isEqualTo(TODAY);
    }

    // 미래 입사일 계정은 입사 전에 로그인해 휴가를 신청할 수 있었다. 라이선스 확인·저장 전에 막아야 아무것도 남지 않는다.
    @Test
    @DisplayName("내일 입사일은 등록하지 않는다")
    void createRejectsTomorrow() {
        // given: 입사일이 내일인 사원 등록 요청
        EmployeeRequests.Create req = createRequest(TODAY.plusDays(1));

        // when & then: 입력 오류(400)와 안내 문구, 저장하지 않는다
        assertThatThrownBy(() -> service.create(req))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("입사일은 오늘 날짜까지만 입력할 수 있습니다.");
                });
        verify(employees, never()).save(any());
    }

    // 등록 때만 막으면 이미 있는 직원의 입사일을 수정으로 미래로 옮길 수 있다. 관리 전용 계정(admin)도 입사일은 고칠 수 있어 같은 검사를 거친다.
    @Test
    @DisplayName("수정으로도 입사일을 미래로 옮길 수 없다")
    void updateRejectsTomorrow() {
        // given: 2024-01-01 입사 사원
        Employee employee = Employee.builder().email("emp@company.com").name("박사원")
                .hireDate(LocalDate.of(2024, 1, 1)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", 30L);
        when(employees.findById(30L)).thenReturn(Optional.of(employee));
        EmployeeRequests.Update req = new EmployeeRequests.Update("emp@company.com", "박사원", null, null, null,
                TODAY.plusDays(1), List.of());

        // when & then: 입력 오류(400), 입사일은 그대로
        assertThatThrownBy(() -> service.update(11L, 30L, req))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThat(employee.getHireDate()).isEqualTo(LocalDate.of(2024, 1, 1));
    }

    private static EmployeeRequests.Create createRequest(LocalDate hireDate) {
        return new EmployeeRequests.Create("new@company.com", "신입", null, null, null, hireDate, List.of());
    }
}
