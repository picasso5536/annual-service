package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.license.LicenseService;
import com.company.leave.position.PositionRepository;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 퇴사 처리와 복원(퇴사 되돌리기). 본인 정보 수정은 EmployeeServiceMyProfileTest 가 본다.
 * <p>지키는 규칙: 퇴사하면 모든 로그인이 바로 끊기고 맡던 부서장 자리를 비운다, 관리 전용 계정(admin)과 본인은 퇴사 처리할 수
 * 없다, 복원은 재직 상태만 되돌리고 팀장 자리는 다시 채우지 않는다, 복원도 등록처럼 라이선스 최대 사용자 수를 검사한다,
 * 첫 비밀번호를 바꾸기 전인 계정을 복원하면 재설정 링크 메일을 보낸다(2026-11-24 최종 점검 L1).
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안), 13장(부서와 팀장),
 * docs/decisions/2026-10-23-department-role-mapping.md(팀장 줄, 퇴사하면 팀장 자리를 비움),
 * docs/operations/LICENSING.md(최대 사용자 수, 복원 포함은 2026-11-17 사용자 결정).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("직원 퇴사·복원")
class EmployeeServiceResignTest {

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private LicenseService licenseService;
    @Mock private SessionTerminator sessionTerminator;
    @Mock private TemporaryPasswordGenerator passwordGenerator;
    @Mock private PasswordResetService passwordResetService;
    @Mock private TeamLeadAssigner leadAssigner;
    @Mock private PositionRepository positions;

    /** 퇴사 처리하는 인사관리자 */
    private static final Long HR_ID = 11L;

    private EmployeeService service;
    private final Department devTeam = department(3L, "개발팀");

    /** 모든 협력 객체를 가짜로 둔 서비스. 부서장 지정(leadAssigner)은 무엇을 넘겼는지만 본다. */
    @BeforeEach
    void setUp() {
        service = new EmployeeService(employees, departments, passwordEncoder, eventPublisher, licenseService,
                sessionTerminator, passwordGenerator, passwordResetService, leadAssigner, positions, TestClock.CLOCK);
    }

    /** 인사관리자의 퇴사 처리: 상태·퇴사일, 세션 종료, 부서장 넘김, 금지 대상(admin·본인·없는 직원). */
    @Nested
    @DisplayName("퇴사")
    class Resign {

        // 퇴사자가 열어 둔 화면으로 계속 쓰지 못하게, 처리 즉시 모든 기기의 세션을 끊어야 한다.
        // 퇴사한 팀장이 계속 부서장으로 남으면 팀원 신청이 퇴사자에게 결재 대기로 쌓이므로 맡던 자리도 비운다.
        // 새 팀장은 자동으로 채우지 않는다.
        @Test
        @DisplayName("퇴사 처리하면 상태와 퇴사일을 남기고 로그인 세션을 모두 끊고 맡던 팀장 자리를 비운다")
        void resignSetsStatusAndDateAndEndsAllSessions() {
            // given: 개발팀 팀장
            Employee targetEmployee = employee(30L, Set.of(Role.TEAM_LEAD), false);
            when(employees.findById(30L)).thenReturn(Optional.of(targetEmployee));

            // when: 10월 31일자로 퇴사 처리
            service.resign(HR_ID, 30L, LocalDate.of(2026, 10, 31));

            // then: 퇴사 상태·퇴사일, 모든 세션 종료, 맡던 팀장 자리 비우기 호출
            assertThat(targetEmployee.getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
            assertThat(targetEmployee.getResignedDate()).isEqualTo(LocalDate.of(2026, 10, 31));
            verify(sessionTerminator).terminateAll(30L);
            verify(leadAssigner).vacateAll(targetEmployee);
        }

        // 화면에서 퇴사일을 비워 보내도 퇴사일 없는 퇴사자가 생기지 않게 한다. 서비스에 고정 시계를 넣어 자정에 돌려도 어긋나지 않는다.
        @Test
        @DisplayName("퇴사일을 주지 않으면 오늘로 처리한다")
        void resignWithoutDateUsesToday() {
            // given: 개발팀 사원
            Employee targetEmployee = employee(30L, Set.of(Role.EMPLOYEE), false);
            when(employees.findById(30L)).thenReturn(Optional.of(targetEmployee));

            // when: 퇴사일 없이 퇴사 처리
            service.resign(HR_ID, 30L, null);

            // then: 퇴사일은 고정 시계의 오늘(2026-10-21)
            assertThat(targetEmployee.getResignedDate()).isEqualTo(LocalDate.of(2026, 10, 21));
        }

        // admin 은 시스템 관리자 권한을 가진 유일한 계정이라 퇴사시키면 시스템 관리 기능을 쓸 사람이 없어진다.
        @Test
        @DisplayName("관리 전용 계정은 퇴사 처리하지 않는다")
        void systemAccountCannotResign() {
            // given: 관리 전용 계정
            Employee adminAccount = employee(1L, Set.of(Role.SYSTEM_ADMIN), true);
            when(employees.findById(1L)).thenReturn(Optional.of(adminAccount));

            // when & then: SYSTEM_ACCOUNT_CANNOT_RESIGN, 재직 그대로이고 세션도 끊지 않는다
            assertThatThrownBy(() -> service.resign(HR_ID, 1L, LocalDate.of(2026, 10, 31)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SYSTEM_ACCOUNT_CANNOT_RESIGN));
            assertThat(adminAccount.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            verify(sessionTerminator, never()).terminateAll(anyLong());
        }

        // 실수로 자기 관리 권한을 잃지 않게 한다(정책 14장). 다른 관리자에게 요청해야 한다.
        @Test
        @DisplayName("인사관리자는 본인을 퇴사 처리할 수 없다")
        void hrCannotResignSelf() {
            // given: 처리하는 인사관리자 본인
            Employee hrAdmin = employee(HR_ID, Set.of(Role.HR_ADMIN), false);
            when(employees.findById(HR_ID)).thenReturn(Optional.of(hrAdmin));

            // when & then: SELF_RESIGN_NOT_ALLOWED, 재직 그대로이고 세션도 끊지 않는다
            assertThatThrownBy(() -> service.resign(HR_ID, HR_ID, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SELF_RESIGN_NOT_ALLOWED));
            assertThat(hrAdmin.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            verify(sessionTerminator, never()).terminateAll(anyLong());
        }

        @Test
        @DisplayName("없는 직원은 퇴사 처리할 수 없다")
        void cannotResignUnknownEmployee() {
            // given: 99번 직원은 없다
            when(employees.findById(99L)).thenReturn(Optional.empty());

            // when & then: EMPLOYEE_NOT_FOUND, 세션 종료도 부르지 않는다
            assertThatThrownBy(() -> service.resign(HR_ID, 99L, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EMPLOYEE_NOT_FOUND));
            verify(sessionTerminator, never()).terminateAll(anyLong());
        }
    }

    /** 퇴사자를 재직으로 되돌리기. */
    @Nested
    @DisplayName("복원")
    class Restore {

        // 퇴사 때 팀장 자리를 비웠으므로 복원은 재직 상태만 되돌린다. 팀장은 사용자 관리에서 다시 지정한다.
        // (복원해도 팀장 줄이 다시 생기지 않는 것은 EmployeeServiceSingleLeadTest 가 실제 지정 객체로 본다.)
        @Test
        @DisplayName("복원하면 재직으로 돌리고 퇴사일을 지운다")
        void restoreMakesActiveAndClearsResignDate() {
            // given: 9월 30일 퇴사한 팀장
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE, Role.TEAM_LEAD), false);
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));

            // when: 복원
            service.reactivate(30L);

            // then: 재직, 퇴사일 없음
            assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            assertThat(resigned.getResignedDate()).isNull();
        }

        // 엑셀로 퇴사자 등록한 사람은 부여 기록이 없어 복원 뒤 다음 날 부여 작업까지 잔여가 비어 보였다(최종 점검 L4).
        @Test
        @DisplayName("복원하면 커밋 뒤 지금 기간 연차를 바로 맞추도록 알린다")
        void restorePublishesGrantEvent() {
            // given: 퇴사한 사원
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE), false);
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));

            // when: 복원
            service.reactivate(30L);

            // then: 복원 이벤트 하나
            verify(eventPublisher).publishEvent(new EmployeeService.EmployeeReactivatedEvent(30L));
        }

        // 엑셀 퇴사 줄로 등록한 사람은 임시 비밀번호 해시만 있고 메일을 받은 적이 없다. 비밀번호 찾기도 "임시 비밀번호로 먼저
        // 로그인" 안내만 보내서, 복원해도 로그인할 길이 없었다(최종 점검 L1). 관리자 초기화와 같은 링크 발급을 불러야 한다.
        @Test
        @DisplayName("첫 비밀번호를 바꾸기 전인 계정을 복원하면 재설정 링크 메일을 보낸다")
        void restoreIssuesResetLinkWhenPasswordChangeRequired() {
            // given: 엑셀 퇴사 줄로 등록된 사원(첫 비밀번호 변경 전)
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE), false);
            resigned.requirePasswordChange();
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));

            // when: 복원
            service.reactivate(30L);

            // then: 재직이 되고, 관리자 초기화와 같은 링크 발급(토큰 저장 + 커밋 뒤 메일)을 부른다
            assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            verify(passwordResetService).issue(resigned);
        }

        // 이미 본인 비밀번호를 정한 사람은 예전 비밀번호로 로그인하면 된다. 복원할 때마다 링크 메일이 가면 엉뚱하다.
        @Test
        @DisplayName("이미 비밀번호를 바꾼 계정을 복원하면 재설정 메일을 보내지 않는다")
        void restoreDoesNotIssueResetLinkWhenPasswordAlreadyChanged() {
            // given: 본인 비밀번호를 정한 뒤 퇴사한 사원
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE), false);
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));

            // when: 복원
            service.reactivate(30L);

            // then: 재직이 되고, 링크 발급은 부르지 않는다
            assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            verify(passwordResetService, never()).issue(org.mockito.ArgumentMatchers.any(Employee.class));
        }

        // admin 에 복원을 불러도 오류 없이 아무 일도 없어야 한다(퇴사 막기와 짝).
        @Test
        @DisplayName("관리 전용 계정은 퇴사하지 않으므로 복원해도 재직 그대로다")
        void restoringSystemAccountKeepsItActive() {
            // given: 재직 중인 관리 전용 계정
            Employee adminAccount = employee(1L, Set.of(Role.SYSTEM_ADMIN), true);
            when(employees.findById(1L)).thenReturn(Optional.of(adminAccount));

            // when: 복원
            service.reactivate(1L);

            // then: 재직 그대로이고, 인원에 세지 않는 계정이라 라이선스 인원 검사도, 연차 맞추기도 하지 않는다
            assertThat(adminAccount.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
            verify(licenseService, never()).checkUserQuota(anyLong());
            verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any(Object.class));
        }

        // 복원은 재직자를 한 명 늘린다. 등록처럼 잠근 뒤 재직자 수를 세어 검사해야, 퇴사·복원을 되풀이해 정원을 넘기지 못한다.
        @Test
        @DisplayName("복원은 등록처럼 잠근 뒤 재직자 수로 라이선스 인원을 검사한다")
        void restoreChecksLicenseSeatsAfterLock() {
            // given: 퇴사한 사원, 지금 관리 전용 계정을 뺀 재직자 99명
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE), false);
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));
            when(employees.countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE)).thenReturn(99L);

            // when: 복원
            service.reactivate(30L);

            // then: 잠금 → 재직자 수(99)로 인원 검사 순서로 부르고 재직이 된다
            InOrder order = inOrder(employees, licenseService);
            order.verify(employees).lockForUserCreation();
            order.verify(employees).countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE);
            order.verify(licenseService).checkUserQuota(99L);
            assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
        }

        // 정원 100명에 재직 100명이면 등록이 막히는 것처럼 복원도 막혀야 한다. 막혔으면 퇴사 상태·퇴사일이 그대로 남아야 한다.
        @Test
        @DisplayName("재직자가 라이선스 정원에 닿았으면 복원하지 않는다")
        void restoreBlockedWhenSeatLimitReached() {
            // given: 퇴사한 사원, 재직 100명, 라이선스는 100명에서 막는다
            Employee resigned = employee(30L, Set.of(Role.EMPLOYEE), false);
            resigned.resign(LocalDate.of(2026, 9, 30));
            when(employees.findById(30L)).thenReturn(Optional.of(resigned));
            when(employees.countByStatusAndSystemAccountFalse(EmployeeStatus.ACTIVE)).thenReturn(100L);
            doThrow(new BusinessException(ErrorCode.LICENSE_USER_LIMIT, "라이선스 최대 사용자 수(100명)에 도달했습니다."))
                    .when(licenseService).checkUserQuota(100L);

            // when & then: LICENSE_USER_LIMIT, 퇴사 상태와 퇴사일이 그대로다
            assertThatThrownBy(() -> service.reactivate(30L))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LICENSE_USER_LIMIT));
            assertThat(resigned.getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
            assertThat(resigned.getResignedDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        }

        // 이미 재직 중인 사람을 복원해도 인원은 그대로다. 정원이 꽉 찬 회사에서 이 요청이 정원 오류로 실패하면 엉뚱하다.
        @Test
        @DisplayName("이미 재직 중이면 복원해도 라이선스 인원을 검사하지 않는다")
        void restoringActiveEmployeeSkipsSeatCheck() {
            // given: 재직 중인 사원
            Employee active = employee(30L, Set.of(Role.EMPLOYEE), false);
            when(employees.findById(30L)).thenReturn(Optional.of(active));

            // when: 복원
            service.reactivate(30L);

            // then: 잠금·인원 검사 없이 재직 그대로
            verify(employees, never()).lockForUserCreation();
            verify(licenseService, never()).checkUserQuota(anyLong());
            assertThat(active.getStatus()).isEqualTo(EmployeeStatus.ACTIVE);
        }
    }

    /**
     * 엑셀 일괄 등록의 퇴사 줄(상태 "퇴사"): 만든 뒤 화면 퇴사 처리와 같은 경로를 타고, 계정 안내 메일·초기 연차·인원 검사는 없다
     * (docs/decisions/2026-11-17-leave-of-absence.md 결정 9, 2026-11-24 변경).
     */
    @Nested
    @DisplayName("퇴사자로 등록")
    class CreateResigned {

        // 이미 회사를 떠난 사람에게 임시 비밀번호 메일이 가면 안 되고, 재직자가 늘지 않으니 정원이 꽉 차도 막지 않는다.
        // 팀장 권한은 퇴사 처리가 어차피 비우므로 처음부터 빼서, 지금 그 부서 팀장과 부딪히지 않게 한다.
        @Test
        @DisplayName("퇴사자로 등록하면 메일과 초기 연차 없이 퇴사 처리까지 하고 퇴사일이 비면 오늘로 한다")
        void createsResignedWithoutMailAndUsesTodayWhenDateMissing() {
            // given: 저장하면 id 40 이 붙고, 퇴사 처리가 그 직원을 다시 찾는다
            Employee[] saved = new Employee[1];
            when(employees.save(org.mockito.ArgumentMatchers.any(Employee.class))).thenAnswer(inv -> {
                saved[0] = inv.getArgument(0);
                ReflectionTestUtils.setField(saved[0], "id", 40L);
                return saved[0];
            });
            when(employees.findById(40L)).thenAnswer(inv -> Optional.of(saved[0]));
            var req = new com.company.leave.employee.dto.EmployeeRequests.Create("gone@company.com", "퇴사자",
                    java.util.List.of(), null, null, LocalDate.of(2020, 3, 2), java.util.List.of(Role.TEAM_LEAD));

            // when: 퇴사일 칸이 빈 퇴사 줄 등록
            service.createResigned(HR_ID, req, null);

            // then: 퇴사 상태, 퇴사일은 고정 시계의 오늘(2026-10-21), 세션 종료·팀장 자리 비우기까지 화면 퇴사와 같다
            assertThat(saved[0].getStatus()).isEqualTo(EmployeeStatus.RESIGNED);
            assertThat(saved[0].getResignedDate()).isEqualTo(LocalDate.of(2026, 10, 21));
            verify(sessionTerminator).terminateAll(40L);
            verify(leadAssigner).vacateAll(saved[0]);
            // then: 팀장 권한은 빼고 등록(맡을 부서 없음), 메일·초기 연차 이벤트 없음, 라이선스 인원 검사 없음
            verify(leadAssigner).assign(saved[0], java.util.List.of(), false);
            verify(eventPublisher, never()).publishEvent(org.mockito.ArgumentMatchers.any(Object.class));
            verify(licenseService, never()).checkUserQuota(anyLong());
        }

        // 손으로 만든 파일에 예전 팀장을 "1팀, 2팀 / 팀장 / 퇴사"로 적으면, 팀장 권한을 빼면서 사원 규칙의 "팀장만 됩니다"가
        // 나와 왜 막혔는지 알 수 없었다(2026-11-24 최종 점검 L3). 퇴사 줄에 맞는 안내로 바꿨다.
        @Test
        @DisplayName("퇴사 줄에 부서를 여러 개 적으면 부서를 하나만 적으라고 안내한다")
        void rejectsResignedRowWithSeveralDepartments() {
            // given: 두 부서를 맡던 팀장을 퇴사 줄로 적음
            var req = new com.company.leave.employee.dto.EmployeeRequests.Create("gone@company.com", "퇴사자",
                    java.util.List.of(10L, 11L), null, null, LocalDate.of(2020, 3, 2), java.util.List.of(Role.TEAM_LEAD));

            // when & then: 퇴사 줄에 맞는 안내
            assertThatThrownBy(() -> service.createResigned(HR_ID, req, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("퇴사 줄은 부서를 하나만 적어 주세요(퇴사자는 팀장 자리를 맡지 않습니다).");
            // then: 아무것도 저장하지 않았다
            verify(employees, never()).save(org.mockito.ArgumentMatchers.any(Employee.class));
        }

        // 퇴사일이 입사일보다 앞서거나 앞날이면 기록이 앞뒤가 안 맞는다. 저장 전에 막아 그 줄만 오류가 되게 한다.
        @Test
        @DisplayName("퇴사일이 입사일보다 앞서거나 오늘보다 뒤면 등록하지 않는다")
        void rejectsResignedDateBeforeHireOrInFuture() {
            // given: 2024-03-02 입사
            var req = new com.company.leave.employee.dto.EmployeeRequests.Create("gone@company.com", "퇴사자",
                    java.util.List.of(), null, null, LocalDate.of(2024, 3, 2), java.util.List.of());

            // when & then: 입사 전날 퇴사는 입사일 안내, 내일(고정 시계 다음 날) 퇴사는 오늘보다 뒤 안내
            assertThatThrownBy(() -> service.createResigned(HR_ID, req, LocalDate.of(2024, 3, 1)))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("입사일(2024-03-02)보다 앞설 수 없습니다");
            assertThatThrownBy(() -> service.createResigned(HR_ID, req, LocalDate.of(2026, 10, 22)))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("오늘보다 뒤일 수 없습니다");
            // then: 아무것도 저장하지 않았다
            verify(employees, never()).save(org.mockito.ArgumentMatchers.any(Employee.class));
        }
    }

    /** 개발팀 소속 재직 직원. 권한을 여러 개 주면 가장 높은 하나만 준다(팀장이면 개발팀 팀장 줄). */
    private Employee employee(Long id, Set<Role> roles, boolean systemAccount) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name("홍길동").position(new com.company.leave.position.Position("사원", 0))
                .phone("010-0000-0000").passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1))
                .department(devTeam).role(Role.highest(roles)).systemAccount(systemAccount).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    /** 최상위 부서 하나를 id 를 붙여 만든다. */
    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
