package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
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
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.employee.repository.EmployeeText;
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
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 전화번호 중복 막기: 모든 사용자(재직·퇴사, 관리 전용 계정 포함)는 서로 같은 전화번호를 쓸 수 없다(UI 테스트 S03-03 사용자 요청.
 * 처음에는 재직자끼리만 막았고, 같은 번호를 둘이 쓸 수 없다는 사용자 결정으로 퇴사자 번호도 막는다).
 * <p>지키는 규칙: 사용자 등록(퇴사자로 등록 포함)·수정(퇴사자 수정 포함)·내 정보 수정·퇴사 복원에서 다른 사용자가 쓰는 번호면
 * 409 PHONE_DUPLICATED. 비교는 숫자만(하이픈 위치 무시), 빈 번호는 보지 않음, 수정은 번호가 바뀔 때만 본다(이미 겹쳐 있던
 * 사람이 다른 칸을 고칠 때 막히지 않게). 다른 사람의 이름은 문구에 넣지 않는다. 수정·내 정보 수정은 번호가 바뀔 때만
 * 등록·복원과 같은 잠금(lockForUserCreation)을 먼저 잡는다(최종 점검 2026-11-27 V-L2: 동시 저장으로 같은 번호가 둘 들어감).
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안). 엑셀 일괄 등록 안의 겹침은 EmployeeExcelServiceImportTest·
 * EmployeeExcelServiceStatusImportTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("전화번호 중복 막기")
class EmployeeServicePhoneDuplicateTest {

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private ApplicationEventPublisher events;
    @Mock private LicenseService license;
    @Mock private SessionTerminator sessions;
    @Mock private PasswordResetService resets;
    @Mock private TeamLeadAssigner leadAssigner;
    @Mock private PositionRepository positions;

    private EmployeeService service;

    /** 저장은 받은 직원을 그대로 돌려준다 */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4), events, license, sessions,
                new TemporaryPasswordGenerator(), resets, leadAssigner, positions, TestClock.CLOCK);
        lenient().when(employees.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    // 사람이 화면·엑셀에 하이픈을 다르게 적어도 같은 번호다. 숫자만 비교하지 않으면 "01012345678" 로 같은 번호가 들어간다.
    @Test
    @DisplayName("다른 사용자가 쓰는 번호로는 등록할 수 없고 하이픈이 달라도 같은 번호로 본다")
    void createRejectsPhoneUsedByOtherUserIgnoringHyphens() {
        // given: 김철수가 010-1234-5678 을 쓰고 있다
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"));

        // when & then: 하이픈 없이 같은 번호로 등록하면 409, 다른 사람 이름은 문구에 없고 저장도 하지 않는다
        assertThatThrownBy(() -> service.create(createRequest("01012345678")))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED);
                    assertThat(ex.getMessage()).isEqualTo("이미 다른 사용자가 쓰고 있는 전화번호입니다.")
                            .doesNotContain("김철수");
                });
        verify(employees, never()).save(any());
    }

    // 전화번호는 선택 칸이다. 빈 값끼리를 같은 번호로 보면 번호 없는 두 번째 사람부터 등록이 막힌다.
    @Test
    @DisplayName("빈 전화번호는 중복을 보지 않는다")
    void blankPhoneIsNotChecked() {
        // when: 전화번호 없이 등록
        service.create(createRequest(""));

        // then: 다른 사용자 번호를 읽지도 않고 저장된다
        verify(employees, never()).findAllTexts();
        verify(employees).save(any(Employee.class));
    }

    // 사용자 결정(S03-03): 같은 번호를 둘이 쓸 수 없으므로 퇴사자가 쓰던 번호도 막는다. 예전에는 재직자 번호만 불러와
    // 퇴사자 번호로는 등록이 됐다. 비교 대상은 상태로 거르지 않은 모든 사용자다.
    @Test
    @DisplayName("퇴사자가 쓰는 번호로도 등록할 수 없다")
    void createRejectsPhoneUsedByResignedUser() {
        // given: 퇴사자 이영희(20)가 010-5555-6666 을 쓰고 있다(모든 사용자 번호에 들어 있다)
        savedPhones(new EmployeeText(20L, "이영희", "lee@company.com", "010-5555-6666"));

        // when & then: 같은 번호로 재직자 등록을 하면 409
        assertThatThrownBy(() -> service.create(createRequest("010-5555-6666")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED));
        verify(employees, never()).save(any());
    }

    // 퇴사자 기록을 옮겨 오는 퇴사자 등록(엑셀 퇴사 줄)도 예외가 아니다. 예전에는 퇴사 줄의 번호를 보지 않았다.
    @Test
    @DisplayName("퇴사자로 등록할 때도 다른 사용자의 번호면 등록하지 않는다")
    void createResignedRejectsPhoneUsedByOtherUser() {
        // given: 김철수가 010-1234-5678 을 쓰고 있다
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"));

        // when & then: 같은 번호로 퇴사자 등록을 하면 409, 저장하지 않는다
        assertThatThrownBy(() -> service.createResigned(11L, createRequest("010-1234-5678"), LocalDate.of(2026, 9, 30)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED));
        verify(employees, never()).save(any());
    }

    // 이 검사 전부터 다른 사용자와 같은 번호였던 사람이 이름만 고칠 때 막히면 그 사람을 고칠 길이 없어진다.
    // 하이픈 위치만 바뀐 저장(010-1234-5678 → 01012345678)도 같은 번호라 검사하지 않는다.
    @Test
    @DisplayName("수정에서 번호가 바뀌지 않으면 이미 겹쳐 있어도 저장된다")
    void updateKeepsExistingDuplicateWhenPhoneUnchanged() {
        // given: 박사원(30)과 김철수(10)가 이미 같은 번호
        Employee employee = employee(30L, "010-1234-5678");
        when(employees.findById(30L)).thenReturn(Optional.of(employee));
        lenient().when(employees.findAllTexts()).thenReturn(List.of(
                new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"),
                new EmployeeText(30L, "박사원", "emp@company.com", "010-1234-5678")));

        // when: 이름만 바꾸고 번호는 하이픈만 빼서 저장
        service.update(11L, 30L, updateRequest("박대리", "01012345678"));

        // then: 저장되고 번호는 표준 모양 그대로, 번호를 읽지도 잠금을 잡지도 않는다
        assertThat(employee.getName()).isEqualTo("박대리");
        assertThat(employee.getPhone()).isEqualTo("010-1234-5678");
        verify(employees, never()).findAllTexts();
        verify(employees, never()).lockForUserCreation();
    }

    // 최종 점검 2026-11-27 V-L2: 전화번호는 암호문 칸이라 DB 유일 제약이 없다. 잠금 없이 "읽고 비교하고 저장"하면 같은 새
    // 번호로 동시에 저장한 두 수정이 모두 통과했다. 번호를 바꿀 때는 등록·복원과 같은 잠금을 먼저 잡고 나서 번호를 읽는다.
    @Test
    @DisplayName("수정·내 정보 수정에서 번호를 바꿀 때는 잠금을 먼저 잡고 중복을 본다")
    void updatesTakeCreationLockBeforeCheckingChangedPhone() {
        // given: 박사원(30)은 010-0000-0000, 같은 번호를 쓰는 사람은 없다
        Employee employee = employee(30L, "010-0000-0000");
        when(employees.findById(30L)).thenReturn(Optional.of(employee));
        savedPhones(new EmployeeText(30L, "박사원", "emp@company.com", "010-0000-0000"));

        // when: 인사관리자가 새 번호로 수정
        service.update(11L, 30L, updateRequest("박사원", "010-2222-3333"));

        // then: 잠금 → 모든 번호 읽기 순서, 새 번호로 저장
        InOrder adminOrder = inOrder(employees);
        adminOrder.verify(employees).lockForUserCreation();
        adminOrder.verify(employees).findAllTexts();
        assertThat(employee.getPhone()).isEqualTo("010-2222-3333");

        // when: 본인이 내 정보 수정에서 다시 다른 번호로 바꿈
        clearInvocations(employees);
        service.updateMyProfile(30L, new EmployeeRequests.UpdateMyProfile("박사원", "010-4444-5555"));

        // then: 여기서도 잠금 → 모든 번호 읽기 순서
        InOrder myOrder = inOrder(employees);
        myOrder.verify(employees).lockForUserCreation();
        myOrder.verify(employees).findAllTexts();
        assertThat(employee.getPhone()).isEqualTo("010-4444-5555");
    }

    // 번호를 바꿀 때는 등록과 같이 본다. 본인의 지금 번호는 자기 자신과 겹친 것으로 세지 않는다.
    @Test
    @DisplayName("수정으로 다른 사용자의 번호로 바꿀 수 없다")
    void updateRejectsChangingToOtherUsersPhone() {
        // given: 박사원(30)은 010-0000-0000, 김철수(10)는 010-1234-5678
        Employee employee = employee(30L, "010-0000-0000");
        when(employees.findById(30L)).thenReturn(Optional.of(employee));
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"),
                new EmployeeText(30L, "박사원", "emp@company.com", "010-0000-0000"));

        // when & then: 409, 이름·번호 모두 그대로
        assertThatThrownBy(() -> service.update(11L, 30L, updateRequest("박대리", "010-1234-5678")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED));
        assertThat(employee.getPhone()).isEqualTo("010-0000-0000");
        assertThat(employee.getName()).isEqualTo("박사원");
    }

    // 예전에는 재직자를 고칠 때만 번호를 봐서 퇴사자 수정으로 다른 사람 번호를 넣을 수 있었다. 이제 퇴사자 번호도 겹치면 안 된다.
    @Test
    @DisplayName("퇴사자를 수정할 때도 다른 사용자의 번호로 바꿀 수 없다")
    void updateOfResignedUserRejectsOtherUsersPhone() {
        // given: 퇴사한 박사원(30)은 010-0000-0000, 김철수(10)는 010-1234-5678
        Employee resigned = employee(30L, "010-0000-0000");
        resigned.resign(LocalDate.of(2026, 9, 30));
        when(employees.findById(30L)).thenReturn(Optional.of(resigned));
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"));

        // when & then: 409, 번호는 그대로
        assertThatThrownBy(() -> service.update(11L, 30L, updateRequest("박사원", "010-1234-5678")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED));
        assertThat(resigned.getPhone()).isEqualTo("010-0000-0000");
    }

    // 개인 설정의 내 정보 수정도 같은 규칙이다. 사원이 스스로 다른 사람 번호를 적어 넣을 수 없게 한다.
    @Test
    @DisplayName("내 정보 수정으로도 다른 사용자의 번호로 바꿀 수 없다")
    void myProfileRejectsOtherUsersPhone() {
        // given: 본인(30)과 번호가 다른 김철수
        Employee me = employee(30L, "010-0000-0000");
        when(employees.findById(30L)).thenReturn(Optional.of(me));
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"));

        // when & then: 409, 번호는 그대로
        assertThatThrownBy(() -> service.updateMyProfile(30L,
                new EmployeeRequests.UpdateMyProfile("박사원", "010-1234-5678")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED));
        assertThat(me.getPhone()).isEqualTo("010-0000-0000");
    }

    // 이 규칙 전(퇴사자 번호를 막지 않던 때)에 저장된 겹친 번호가 남아 있을 수 있다. 복원을 그대로 두면 같은 번호를 쓰는
    // 사람이 둘 생기므로 복원을 막고 번호를 먼저 바꾸라고 안내한다.
    @Test
    @DisplayName("복원할 사람의 번호를 다른 사용자가 쓰고 있으면 복원하지 않는다")
    void reactivateRejectsWhenPhoneTakenByOtherUser() {
        // given: 퇴사한 박사원의 번호를 김철수도 쓰고 있다
        Employee resigned = employee(30L, "010-1234-5678");
        resigned.resign(LocalDate.of(2026, 9, 30));
        when(employees.findById(30L)).thenReturn(Optional.of(resigned));
        savedPhones(new EmployeeText(10L, "김철수", "kim@company.com", "010-1234-5678"));

        // when & then: 409 와 복원 안내("다른 사용자"), 계속 퇴사 상태
        assertThatThrownBy(() -> service.reactivate(30L))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PHONE_DUPLICATED);
                    assertThat(ex.getMessage()).isEqualTo("이 사용자의 전화번호를 이미 다른 사용자가 쓰고 있습니다. "
                            + "사용자 수정에서 전화번호를 바꾸거나 비운 뒤 복원해 주세요.");
                });
        assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
    }

    /** 저장된 모든 사용자(재직·퇴사)의 번호 */
    private void savedPhones(EmployeeText... texts) {
        when(employees.findAllTexts()).thenReturn(List.of(texts));
    }

    private static EmployeeRequests.Create createRequest(String phone) {
        return new EmployeeRequests.Create("new@company.com", "신입", null, null, phone,
                LocalDate.of(2024, 1, 1), List.of());
    }

    private static EmployeeRequests.Update updateRequest(String name, String phone) {
        return new EmployeeRequests.Update("emp@company.com", name, null, null, phone,
                LocalDate.of(2024, 1, 1), List.of());
    }

    /** 부서 없는 재직 사원 박사원 */
    private static Employee employee(Long id, String phone) {
        Employee e = Employee.builder().email("emp@company.com").name("박사원").phone(phone).passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
