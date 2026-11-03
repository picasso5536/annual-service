package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.notification.NotificationService;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 팀장 교체·자리 비우기({@link DepartmentLeadSync})가 팀 자동 승인 저장과 겹칠 때 자동 승인을 확실히 끈다.
 * <ul>
 *   <li>바뀔 수 있는 부서(지금 맡은 부서 + 맡을 부서) 행을 맨 앞에서 id 순으로 잠근다. 팀 자동 승인 저장
 *       ({@code TeamService.apply})도 같은 잠금을 id 순으로 잡아 서로 기다리다 멈추지 않는다.</li>
 *   <li>잠근 뒤 자동 승인이 DB 에서 지금 켜져 있는지 값으로 읽는다(메모리의 부서는 잠그기 전에 읽은 "꺼짐"일 수 있다).
 *       켜져 있으면 DB 에서 바로 끈다: 메모리 값이 이미 꺼짐이면 엔티티 저장은 바뀐 칸이 없다고 보고 쓰지 않기 때문이다.</li>
 * </ul>
 * <p>근거: docs/decisions/2026-10-28-security-review.md L4(팀장 교체가 부서를 먼저 읽어 둔 사이 예전 팀장 저장이 자동 승인을
 * 켜고 커밋하면 교체 뒤에도 켜진 채 남던 틈), 팀장이 바뀌면 자동 승인을 끄는 규칙은
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md. 실제 행 잠금의 기다림은 DB 가 하므로 여기서는 잠금 순서와
 * "메모리는 꺼짐, DB 는 켜짐"인 경우를 흉내 내 확인한다.
 * 조직: 연구소(10) 아래 개발팀(11)·QA(12).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀장 교체의 부서 행 잠금")
class DepartmentLeadSyncLockTest {

    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;

    private DepartmentLeadSync sync;
    private Department lab;
    private Department devTeam;
    private Department qa;

    // 공통 준비: 부서 셋, DB 의 자동 승인은 기본 꺼짐(테스트마다 켬)
    @BeforeEach
    void setUp() {
        sync = new DepartmentLeadSync(auditService, notificationService, employeeRepository, departmentRepository);
        lab = department(10L, "연구소", null);
        devTeam = department(11L, "개발팀", lab);
        qa = department(12L, "QA", lab);
        lenient().when(departmentRepository.isAutoApprovalOn(anyLong())).thenReturn(false);
    }

    // 부서마다 따로 잠그면 "QA 다음 개발팀" 순서가 되어, id 순으로 잠그는 팀 자동 승인 저장과 서로 기다리다 멈출 수 있다.
    @Test
    @DisplayName("바뀔 부서를 맨 앞에서 id 순으로 한 번에 잠근다")
    void locksAffectedDepartmentsFirstInIdOrder() {
        // given: QA(12)를 맡은 팀장에게 개발팀(11)·연구소(10)를 맡기고 QA 는 내려놓게 함
        Employee teamLead = employee(7L, qa);
        teamLead.addTeamLead(qa);

        // when: 맡을 부서를 개발팀·연구소로
        sync.assign(teamLead, List.of(devTeam, lab), false);

        // then: 10·11·12 를 한 번에 잠근 뒤에 부서마다 지금 자동 승인 값을 읽음
        InOrder order = inOrder(departmentRepository);
        order.verify(departmentRepository).lockAllById(List.of(10L, 11L, 12L));
        order.verify(departmentRepository).isAutoApprovalOn(12L);
        assertThat(devTeam.getLead()).isSameAs(teamLead);
        assertThat(qa.getLead()).isNull();
    }

    // L4 의 남은 틈: 교체 쪽이 부서를 "꺼짐"으로 읽어 둔 사이 예전 팀장이 켜고 커밋했다. 메모리 값만 보면 바뀐 칸이 없어 켜진 채 남았다.
    @Test
    @DisplayName("메모리에는 꺼짐이어도 DB에서 켜져 있으면 교체하며 DB에서 끄고 해제를 기록한다")
    void turnsOffInDbAndRecordsWhenDbOnDespiteMemoryOff() {
        // given: 개발팀 팀장 김팀장(메모리의 개발팀은 자동 승인 꺼짐), 잠금을 기다리는 사이 김팀장이 켜고 커밋해 DB 는 켜짐
        Employee kimLead = employee(7L, devTeam);
        kimLead.addTeamLead(devTeam);
        Employee newLead = employee(8L, devTeam);
        when(departmentRepository.isAutoApprovalOn(11L)).thenReturn(true);

        // when: 인사관리자가 개발팀을 박새팀장으로 교체
        sync.assign(newLead, List.of(devTeam), true);

        // then: 잠금 → 지금 값 읽기 → DB 에서 끄기 순서, "자동 승인 해제" 이벤트 로그, 팀장은 박새팀장
        InOrder order = inOrder(departmentRepository);
        order.verify(departmentRepository).lockAllById(List.of(11L));
        order.verify(departmentRepository).isAutoApprovalOn(11L);
        order.verify(departmentRepository).turnOffAutoApproval(11L);
        verify(auditService).record(eq("auto_approve_reset"), eq("departments"), eq("11"),
                contains("개발팀 팀장 변경(직원7 → 직원8)"), eq(true));
        assertThat(devTeam.getLead()).isSameAs(newLead);
        assertThat(devTeam.hasAutoApproval()).isFalse();
    }

    // 꺼져 있는 부서까지 끄는 쿼리를 보내면 필요 없는 쓰기가 생기고, "자동 승인 해제" 로그가 거짓으로 남는다.
    @Test
    @DisplayName("DB에서도 꺼져 있으면 끄는 쿼리도 해제 기록도 없다")
    void noQueryOrRecordWhenAlreadyOffInDb() {
        // given: 개발팀 팀장, 자동 승인은 메모리·DB 모두 꺼짐
        Employee kimLead = employee(7L, devTeam);
        kimLead.addTeamLead(devTeam);

        // when: 자리를 비움
        sync.assign(kimLead, List.of(), false);

        // then: 끄는 쿼리 없음, 해제 로그 없음, 자리 비움 로그는 있음
        verify(departmentRepository, never()).turnOffAutoApproval(anyLong());
        verify(auditService, never()).record(eq("auto_approve_reset"), eq("departments"), eq("11"),
                org.mockito.ArgumentMatchers.anyString(), eq(true));
        verify(auditService).record(eq("lead_vacate"), eq("departments"), eq("11"),
                contains("개발팀 팀장 자리 비움"), eq(true));
    }

    // 퇴사로 맡던 자리를 모두 비울 때도 같은 틈이 있다. 맡던 부서를 id 순으로 잠그고 DB 에서 켜진 것을 끈다.
    @Test
    @DisplayName("퇴사로 자리를 비울 때도 id 순으로 잠그고 켜진 자동 승인을 끈다")
    void resignationLocksInIdOrderAndTurnsOffAutoApproval() {
        // given: QA(12)·개발팀(11)을 맡은 팀장, DB 에서 QA 만 자동 승인 켜짐
        Employee teamLead = employee(7L, qa);
        teamLead.addTeamLead(qa);
        teamLead.addTeamLead(devTeam);
        when(departmentRepository.isAutoApprovalOn(12L)).thenReturn(true);

        // when: 퇴사 처리
        sync.vacateAll(teamLead);

        // then: 11·12 를 한 번에 잠그고, QA 만 DB 에서 끔, 두 부서 모두 팀장 없음
        verify(departmentRepository).lockAllById(List.of(11L, 12L));
        verify(departmentRepository).turnOffAutoApproval(12L);
        verify(departmentRepository, never()).turnOffAutoApproval(11L);
        assertThat(qa.getLead()).isNull();
        assertThat(devTeam.getLead()).isNull();
    }

    // --- helpers ---

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다. */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 사원("직원{id}"). 팀장 줄은 테스트가 붙인다. */
    private static Employee employee(Long id, Department department) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name("직원" + id).passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
