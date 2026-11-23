package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.annotations.DynamicUpdate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 › 설정의 자동 승인 저장이 인사관리자의 팀장 교체·부서 이동과 겹칠 때 예전 값을 다시 쓰지 않는다.
 * <ul>
 *   <li>부서는 바뀐 칸만 UPDATE 한다(@DynamicUpdate): 자동 승인 저장이 상위 부서·이름을 예전 값으로 되돌리지 않고,
 *       부서 이동이 자동 승인 값을 되돌리지 않는다.</li>
 *   <li>자동 승인 저장은 보낸 부서 행을 먼저 잠그고, 그 뒤에 맡은 부서를 DB 에서 다시 읽어 확인한다. 그사이 팀장이
 *       바뀌었으면 403 으로 막는다(팀장 교체가 끈 자동 승인을 예전 팀장이 다시 켜지 못하게).</li>
 * </ul>
 * <p>근거: docs/decisions/2026-10-28-security-review.md L4, 팀장 교체 때 자동 승인을 끄는 규칙은
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md(2026-10-20 사용자 결정). 실제 행 잠금(FOR UPDATE)의 기다림은 DB 가
 * 하므로 여기서는 잠금 → 다시 확인 순서와, 잠금을 기다리는 사이 팀장이 바뀐 경우를 흉내 내 확인한다.
 * 조직: 플랫폼파트(파트장 7), 개발1파트(4)·개발2파트(9)는 겸임 팀장 20 이 맡는다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 자동 승인 저장과 팀장 교체가 겹칠 때")
class TeamSettingsConcurrentLeadChangeTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;

    private TeamService service;
    private final Map<Long, Employee> employees = new HashMap<>();
    /** 파트장(7)이 지금 DB 에서 맡고 있는 부서. 잠금을 기다리는 사이 팀장 교체가 커밋되는 경우를 흉내 낼 때 바꾼다 */
    private final List<Department> partLeadDepartments = new ArrayList<>();

    private Department platformPart;
    private Department dev1Part;
    private Department dev2Part;
    private Employee partLead;
    private Employee newPartLead;
    private Employee concurrentLead;

    // 공통 준비: 위 조직과 팀장 지정. 맡은 부서 조회는 위 목록(파트장)과 고정 값(겸임 팀장)으로 답한다.
    // 트랜잭션은 실제로 열지 않는다(withoutTransaction)
    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction());
        Department company = department(1L, "회사", null);
        platformPart = department(3L, "플랫폼파트", company);
        dev1Part = department(4L, "개발1파트", company);
        dev2Part = department(9L, "개발2파트", company);
        partLead = employee(7L, platformPart, Role.TEAM_LEAD);
        // 새 파트장은 교체 전에는 팀원이다(팀장 줄이 미리 있으면 플랫폼파트에 팀장 줄이 둘이 되어 부서장이 누군지 정해지지 않는다)
        newPartLead = employee(8L, platformPart, Role.EMPLOYEE);
        concurrentLead = employee(20L, dev1Part, Role.TEAM_LEAD);
        platformPart.assignLead(partLead);
        dev1Part.assignLead(concurrentLead);
        dev2Part.assignLead(concurrentLead);
        partLeadDepartments.add(platformPart);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(7L)).thenAnswer(inv -> List.copyOf(partLeadDepartments));
        lenient().when(departmentRepository.findByLeadId(20L)).thenReturn(List.of(dev2Part, dev1Part));
    }

    // 확인을 잠금보다 먼저 하면 잠금을 기다리는 동안 바뀐 팀장을 못 본다. 잠금은 id 순이어야 두 저장이 서로 기다리다 멈추지 않는다.
    @Test
    @DisplayName("보낸 부서를 id 순으로 잠근 뒤에 맡은 부서를 다시 읽어 확인한다")
    void locksDepartmentsByIdThenRereadsLedDepartments() {
        // given: 겸임 팀장이 개발2파트(9)·개발1파트(4) 순서로 신청 자동 승인을 켜는 요청
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(List.of(
                new TeamDtos.DepartmentSwitches(9L, true, false),
                new TeamDtos.DepartmentSwitches(4L, true, false)));

        // when: 저장
        service.save(concurrentLead.getId(), req);

        // then: 4·9 순으로 잠근 뒤 맡은 부서 조회, 두 부서 모두 켜짐
        InOrder order = inOrder(departmentRepository);
        order.verify(departmentRepository).lockAllById(List.of(4L, 9L));
        order.verify(departmentRepository, calls(1)).findByLeadId(20L);
        assertThat(dev1Part.isAutoApproveRequests()).isTrue();
        assertThat(dev2Part.isAutoApproveRequests()).isTrue();
    }

    // L4 의 겹침: 파트장이 저장을 누른 사이 인사관리자가 팀장을 교체(자동 승인을 끔)하고 먼저 커밋했다. 예전에는 미리 읽은
    // 팀장 정보로 통과해 새 팀장 부서의 자동 승인을 예전 팀장 설정으로 다시 켰다.
    @Test
    @DisplayName("잠금을 기다리는 사이 팀장이 바뀌었으면 자동 승인을 켜지 않고 403으로 막는다")
    void rejectsWith403WhenLeadChangesWhileWaitingForLock() {
        // given: 파트장이 플랫폼파트 신청·취소 자동 승인을 켜는 요청. 부서 잠금을 기다리는 사이 팀장이 새 파트장으로 교체됨
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(List.of(new TeamDtos.DepartmentSwitches(3L, true, true)));
        when(departmentRepository.lockAllById(List.of(3L))).thenAnswer(inv -> {
            platformPart.assignLead(newPartLead);
            partLeadDepartments.clear();
            return List.of(platformPart);
        });

        // when & then: 403 과 새로고침 안내, 자동 승인은 꺼진 그대로, 기존 결재 처리도 하지 않음
        assertThatThrownBy(() -> service.save(partLead.getId(), req))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
                    assertThat(ex.getMessage()).contains("새로고침");
                });
        assertThat(platformPart.isAutoApproveRequests()).isFalse();
        assertThat(platformPart.isAutoApproveCancellations()).isFalse();
        verify(leaveRequestService, never()).pendingIdsFor(org.mockito.ArgumentMatchers.any());
    }

    // 보낼 부서가 없으면 잠글 것도 없다(빈 IN 목록으로 조회하지 않는다).
    @Test
    @DisplayName("보낸 부서가 없으면 잠그지 않는다")
    void doesNotLockWithoutDepartments() {
        // when: 빈 요청 저장
        service.save(partLead.getId(), new TeamDtos.SaveRequest(List.of()));

        // then: 잠금 조회 없음
        verify(departmentRepository, never()).lockAllById(org.mockito.ArgumentMatchers.anyCollection());
    }

    // 행 전체 UPDATE 면 자동 승인 저장이 동시에 커밋된 부서 이동의 상위 부서를 예전 값으로 되돌린다. 이 표시가 빠지면 다시 생긴다.
    @Test
    @DisplayName("부서는 바뀐 칸만 저장한다")
    void savesOnlyChangedDepartmentFields() {
        // when & then: Department 에 @DynamicUpdate
        assertThat(Department.class.isAnnotationPresent(DynamicUpdate.class)).isTrue();
    }

    // --- helpers ---

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다. */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 직원("직원{id}")을 만들어 직원 조회 맵에 넣는다. 팀장이면 그 부서에 팀장 줄이 생긴다. */
    private Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .hireDate(LocalDate.of(2020, 3, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }
}
