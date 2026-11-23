package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서장(결재 팀장) 지정({@link TeamLeadAssigner}) 테스트.
 * <p>부서장은 사용자 관리에서 고른 "팀장을 맡은 부서"대로 팀장 줄을 맞춰 정한다. 한 사람이 여러 부서의 팀장일 수 있고,
 * 한 부서에 팀장은 한 명이다. 퇴사하면 맡던 부서의 팀장 자리를 비운다(다른 팀장으로 자동으로 채우지 않는다).
 * 부서장이 바뀌면 그 부서의 자동 승인 스위치가 꺼진다.
 * <p>근거: docs/decisions/2026-10-23-department-role-mapping.md, docs/policy/policy-overview.md 13장(부서와 팀장),
 * 6장 "자동 승인"의 "팀장이 바뀌면", docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서장 지정")
class TeamLeadAssignerTest {

    @Mock private AuditService auditService;
    @Mock private NotificationService notificationService;
    @Mock private EmployeeRepository employeeRepository;
    /** 부서 잠금·자동 승인 칸은 DB 가 없으니 가짜(잠금은 하는 일 없음, 자동 승인은 꺼짐으로 답함) */
    @Mock private DepartmentRepository departmentRepository;

    private TeamLeadAssigner sync;
    private Department lab;
    private Department devTeam;
    private Department qa;

    /** 연구소 아래 개발팀·QA 를 둔다. */
    @BeforeEach
    void setUp() {
        sync = new TeamLeadAssigner(auditService, notificationService, employeeRepository, departmentRepository);
        lab = department(10L, "연구소", null);
        devTeam = department(11L, "개발팀", lab);
        qa = department(12L, "QA", lab);
    }

    // 연구소장처럼 상위 부서 사람이 아래 팀 둘을 맡는 경우(2026-10-23 회사 요구). 맡은 팀 모두의 부서장이고 모두에 소속된다.
    @Test
    @DisplayName("한 사람이 여러 부서의 팀장을 맡고 맡은 부서 모두에 소속된다")
    void onePersonLeadsSeveralDepartmentsAndBelongsToAll() {
        // given: 연구소 소속 사원
        Employee labHead = employee(1L, lab, Role.EMPLOYEE);

        // when: 연구소·개발팀·QA 를 맡긴다
        sync.assign(labHead, List.of(lab, devTeam, qa), false);

        // then: 세 부서의 부서장이고, 소속 표시는 대표 소속(연구소)부터 "연구소, 개발팀, QA"
        assertThat(lab.getLead()).isSameAs(labHead);
        assertThat(devTeam.getLead()).isSameAs(labHead);
        assertThat(qa.getLead()).isSameAs(labHead);
        assertThat(labHead.getMemberDepartmentIds()).containsExactly(10L, 11L, 12L);
        assertThat(labHead.getTeamNames()).isEqualTo("연구소, 개발팀, QA");
        assertThat(labHead.getRole()).isEqualTo(Role.TEAM_LEAD);
    }

    // 맡은 부서 목록에서 뺀 부서만 비워야 한다. 나머지까지 비우면 그 팀 결재자가 사라진다.
    @Test
    @DisplayName("맡은 부서에서 뺀 부서만 팀장 자리를 비운다")
    void vacatesOnlyRemovedDepartments() {
        // given: 개발팀·QA 팀장
        Employee teamLead = employee(1L, devTeam, Role.EMPLOYEE);
        sync.assign(teamLead, List.of(devTeam, qa), false);

        // when: 개발팀만 맡게 바꾼다
        sync.assign(teamLead, List.of(devTeam), false);

        // then: 개발팀은 그대로, QA 는 비었다
        assertThat(devTeam.getLead()).isSameAs(teamLead);
        assertThat(qa.getLead()).isNull();
        assertThat(teamLead.getMemberDepartmentIds()).containsExactly(11L);
    }

    // 사원으로 내리면 맡던 부서가 모두 비고, 줄이 없으니 사원이다(EMPLOYEE 줄은 만들지 않는다).
    @Test
    @DisplayName("빈 목록이면 팀장이 아니고 소속은 대표 소속 하나만 남는다")
    void emptyListMeansNotLeadAndOnlyPrimaryMembership() {
        // given: 개발팀·QA 팀장
        Employee teamLead = employee(1L, devTeam, Role.EMPLOYEE);
        sync.assign(teamLead, List.of(devTeam, qa), false);

        // when: 맡은 부서를 비운다
        sync.assign(teamLead, List.of(), false);

        // then: 두 부서 모두 비었고, 사원이며 소속은 개발팀 하나
        assertThat(devTeam.getLead()).isNull();
        assertThat(qa.getLead()).isNull();
        assertThat(teamLead.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(teamLead.getMemberDepartmentIds()).containsExactly(11L);
    }

    // 2026-10-22 테스트 B2: 같은 부서에 팀장이 둘이면 먼저 등록된 사람만 결재자가 됐다. 하나라도 걸리면 아무것도 바꾸지 않는다.
    @Test
    @DisplayName("다른 팀장이 있는 부서가 하나라도 있으면 막고 아무것도 바꾸지 않는다")
    void blocksWithoutChangesIfAnyDepartmentHasOtherLead() {
        // given: QA 팀장 김큐에이, 개발팀만 맡은 이개발
        Employee kimQa = employee(2L, qa, Role.EMPLOYEE);
        sync.assign(kimQa, List.of(qa), false);
        Employee leeDev = employee(3L, devTeam, Role.EMPLOYEE);
        sync.assign(leeDev, List.of(devTeam), false);

        // when & then: 이개발에게 개발팀·QA 를 맡기면 409, 개발팀은 그대로 이개발, QA 는 그대로 김큐에이
        assertThatThrownBy(() -> sync.assign(leeDev, List.of(devTeam, qa), false))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_LEAD_EXISTS);
                    assertThat(ex.getMessage()).isEqualTo("QA에는 이미 팀장 직원2님이 있습니다. 한 부서에는 팀장을 한 명만 둘 수 있습니다.");
                });
        assertThat(devTeam.getLead()).isSameAs(leeDev);
        assertThat(qa.getLead()).isSameAs(kimQa);
    }

    // 퇴사한 팀장이 부서장으로 남으면 팀원 신청이 결재할 수 없는 사람에게 쌓인다. 새 팀장은 사용자 관리에서 정한다.
    @Test
    @DisplayName("퇴사하면 맡던 부서를 모두 비우고 인사관리자 줄은 남긴다")
    void resignationVacatesLedDepartmentsButKeepsHrRow() {
        // given: 인사관리자이면서 개발팀·QA 팀장
        Employee teamLead = employee(1L, devTeam, Role.HR_ADMIN);
        sync.assign(teamLead, List.of(devTeam, qa), false);

        // when: 퇴사로 팀장 자리를 비운다
        sync.vacateAll(teamLead);

        // then: 두 부서가 비고, 인사관리자 줄만 남는다
        assertThat(devTeam.getLead()).isNull();
        assertThat(qa.getLead()).isNull();
        assertThat(teamLead.getRoles()).containsExactly(Role.HR_ADMIN);
    }

    // 인사관리자는 팀장 기능을 포함하지만, 이제는 팀장 줄이 따로 있어야 부서장이다(예전 자동 지정 없음).
    // 부서장은 그 부서의 TEAM_LEAD 줄만 본다: 같은 부서에 인사관리자 줄이 있어도 부서장으로 세지 않는다.
    @Test
    @DisplayName("부서에 인사관리자 줄만 있으면 그 부서의 부서장은 비어 있다")
    void hrWithoutLeadRowIsNotDepartmentLead() {
        // given: 개발팀에 인사관리자 줄을 가진 직원(팀장 줄 없음)
        Employee hr = employee(1L, devTeam, Role.HR_ADMIN);

        // when & then: 줄은 개발팀에 있지만 개발팀 부서장은 비어 있고, 이 사람도 부서장이 아니다
        assertThat(hr.getRoleAssignments()).singleElement()
                .satisfies(r -> assertThat(r.getDepartment()).isSameAs(devTeam));
        assertThat(devTeam.getLead()).isNull();
        assertThat(hr.isTeamLead()).isFalse();
    }

    // --- 팀장 교체(2026-10-26 사용자 결정: 화면에서 "팀장이 A → B님으로 교체됩니다"를 확인받으면 교체) ---

    // 교체 전에는 기존 팀장을 먼저 빼고 새 팀장을 넣는 두 번의 수정이 필요했다. 확인받은 요청이면 한 번에 바꾼다.
    // 기존 팀장이 그 부서만 맡았다면 팀장 권한이 빠지고 소속은 그 부서에 남는다.
    @Test
    @DisplayName("교체를 확인받으면 기존 팀장은 사원이 되고 소속은 그대로 남는다")
    void confirmedReplacementMakesOldLeadEmployeeKeepingMembership() {
        // given: QA 팀장 김큐에이(QA 하나만 맡음), QA 소속 사원 박새팀장
        Employee kimQa = employee(2L, qa, Role.EMPLOYEE);
        sync.assign(kimQa, List.of(qa), false);
        Employee parkNewLead = employee(3L, qa, Role.EMPLOYEE);

        // when: 박새팀장에게 QA 를 교체로 맡긴다
        sync.assign(parkNewLead, List.of(qa), true);

        // then: QA 팀장은 박새팀장, 김큐에이는 사원이고 소속은 QA, 이벤트 로그에 "팀장 교체"
        assertThat(qa.getLead()).isSameAs(parkNewLead);
        assertThat(kimQa.getRole()).isEqualTo(Role.EMPLOYEE);
        assertThat(kimQa.getMemberDepartmentIds()).containsExactly(12L);
        verify(auditService).record(eq("lead_replace"), eq("departments"), eq("12"),
                eq("QA 팀장 교체: 직원2 → 직원3 (직원2님은 맡은 부서가 없어 팀장 권한이 빠졌습니다)"), eq(true));
    }

    // 2026-10-26 사용자 결정: 팀장이 바뀌면 그 부서 팀원에게 앱 알림만 보낸다(메일 없음). 새·기존 팀장도 받는다.
    @Test
    @DisplayName("교체하면 그 부서 팀원과 새 기존 팀장에게 앱 알림을 보낸다")
    void replacementNotifiesMembersAndNewAndOldLeads() {
        // given: QA 팀장 김큐에이, QA 팀원 한팀원, 새 팀장 박새팀장
        Employee kimQa = employee(2L, qa, Role.EMPLOYEE);
        sync.assign(kimQa, List.of(qa), false);
        Employee hanMember = employee(6L, qa, Role.EMPLOYEE);
        Employee parkNewLead = employee(3L, lab, Role.EMPLOYEE);
        when(employeeRepository.findIdsByDepartmentIdIn(List.of(12L))).thenReturn(List.of(2L, 6L));
        when(employeeRepository.findAllById(List.of(2L, 6L))).thenReturn(List.of(kimQa, hanMember));

        // when: 박새팀장에게 QA 를 교체로 맡긴다
        sync.assign(parkNewLead, List.of(qa), true);

        // then: 세 사람에게 같은 "팀장 변경" 알림
        String message = "QA 팀장이 직원2님에서 직원3님으로 바뀌었습니다. 이제 휴가 결재는 직원3님이 합니다.";
        for (Long id : List.of(2L, 6L, 3L)) {
            verify(notificationService).notify(id, "LEAD_CHANGED", "팀장 변경", message, null);
        }
    }

    // 예전에는 퇴사·맡을 부서 빼기가 "사용자 퇴사 처리"·"사용자 정보 수정"으로만 남아 누가 어느 부서 팀장이었는지 몰랐다.
    @Test
    @DisplayName("팀장 자리가 생기거나 비면 이벤트 로그에 부서와 이름을 남긴다")
    void auditsDepartmentAndNameWhenLeadSetOrVacated() {
        // given: 개발팀·QA 를 맡은 직원7
        Employee teamLead = employee(7L, devTeam, Role.EMPLOYEE);
        sync.assign(teamLead, List.of(devTeam, qa), false);

        // when: QA 를 빼고, 그 뒤 퇴사
        sync.assign(teamLead, List.of(devTeam), false);
        sync.vacateAll(teamLead);

        // then: 지정 두 줄, QA 는 맡을 부서 변경으로, 개발팀은 퇴사로 비움
        verify(auditService).record("lead_assign", "departments", "11", "개발팀 팀장 지정: 직원7", true);
        verify(auditService).record("lead_assign", "departments", "12", "QA 팀장 지정: 직원7", true);
        verify(auditService).record("lead_vacate", "departments", "12", "QA 팀장 해제: 직원7(팀장 권한·맡을 부서 변경)", true);
        verify(auditService).record("lead_vacate", "departments", "11", "개발팀 팀장 해제: 직원7(퇴사)", true);
    }

    // 여러 팀을 맡은 팀장은 교체된 부서만 빠진다. 대표 소속이 그 부서였으면 남은 맡은 부서로 옮겨야 "팀장 소속 = 맡은 팀"이 유지된다.
    @Test
    @DisplayName("여러 부서를 맡은 팀장은 교체된 부서만 빠지고 대표 소속은 남은 부서로 옮긴다")
    void multiLeadLosesOnlyReplacedDepartmentAndPrimaryMoves() {
        // given: 개발팀이 대표 소속인 이개발이 개발팀·QA 팀장, 연구소 소속 최신임
        Employee leeDev = employee(4L, devTeam, Role.EMPLOYEE);
        sync.assign(leeDev, List.of(devTeam, qa), false);
        Employee choiNewcomer = employee(5L, lab, Role.EMPLOYEE);

        // when: 최신임에게 개발팀을 교체로 맡긴다
        sync.assign(choiNewcomer, List.of(devTeam), true);

        // then: 개발팀은 최신임, 이개발은 QA 팀장 그대로이고 소속도 QA 로
        assertThat(devTeam.getLead()).isSameAs(choiNewcomer);
        assertThat(qa.getLead()).isSameAs(leeDev);
        assertThat(leeDev.isTeamLead()).isTrue();
        assertThat(leeDev.getMemberDepartmentIds()).containsExactly(12L);
    }

    // 교체도 팀장이 바뀌는 것이다. 예전 팀장이 켠 자동 승인이 새 팀장 모르게 이어지면 안 된다.
    @Test
    @DisplayName("교체하면 그 부서의 자동 승인이 꺼진다")
    void replacementTurnsOffAutoApproval() {
        // given: 개발팀 팀장 이개발이 자동 승인을 켜 둠
        Employee leeDev = employee(4L, devTeam, Role.EMPLOYEE);
        sync.assign(leeDev, List.of(devTeam), false);
        devTeam.changeAutoApproval(true, true);
        Employee choiNewcomer = employee(5L, devTeam, Role.EMPLOYEE);

        // when: 최신임에게 교체로 맡긴다
        sync.assign(choiNewcomer, List.of(devTeam), true);

        // then: 두 스위치가 꺼진다
        assertThat(devTeam.isAutoApproveRequests()).isFalse();
        assertThat(devTeam.isAutoApproveCancellations()).isFalse();
    }

    // --- 팀장이 바뀌면 자동 승인 설정을 끈다(2026-10-20 사용자 결정) ---

    // 자동 승인은 그 팀장이 켠 것이다. 새 팀장이 모르는 채로 팀원 휴가가 자동 승인되면 안 되고, 팀원 신청이 왜 다시
    // 결재 대기로 가는지 이벤트 로그로 찾을 수 있어야 한다.
    @Test
    @DisplayName("팀장이 자리를 내려놓으면 자동 승인이 꺼지고 이벤트 로그에 남는다")
    void leadStepDownTurnsOffAutoApprovalAndAudits() {
        // given: 개발팀 팀장이 신청·취소 자동 승인을 켜 둠
        Employee teamLead = employee(7L, devTeam, Role.EMPLOYEE);
        sync.assign(teamLead, List.of(devTeam), false);
        devTeam.changeAutoApproval(true, true);

        // when: 맡은 부서를 비운다
        sync.assign(teamLead, List.of(), false);

        // then: 두 스위치가 꺼지고 "자동 승인 해제" 로그가 남는다
        assertThat(devTeam.isAutoApproveRequests()).isFalse();
        assertThat(devTeam.isAutoApproveCancellations()).isFalse();
        verify(auditService).record(eq("auto_approve_reset"), eq("departments"), eq("11"),
                contains("개발팀 팀장 변경(직원7 → 없음)"), eq(true));
    }

    // 예전 값이 DB 에 남아 있어도 새 팀장은 자기가 켜기 전까지 자동 승인되지 않아야 한다.
    @Test
    @DisplayName("비어 있던 부서에 새 팀장이 오면 꺼진 상태로 시작한다")
    void newLeadOnVacantDepartmentStartsWithAutoApprovalOff() {
        // given: 부서장이 빈 개발팀에 스위치가 켜진 값이 남아 있음
        devTeam.changeAutoApproval(true, true);
        Employee kangHyeonu = employee(9L, devTeam, Role.EMPLOYEE);

        // when: 강현우에게 개발팀을 맡긴다
        sync.assign(kangHyeonu, List.of(devTeam), false);

        // then: 부서장이 되면서 자동 승인은 꺼진다
        assertThat(devTeam.getLead()).isSameAs(kangHyeonu);
        assertThat(devTeam.isAutoApproveRequests()).isFalse();
    }

    // 팀장 이름·전화만 고쳐도 스위치가 꺼지면 팀장이 매번 다시 켜야 한다. "바뀌었을 때만" 꺼야 한다.
    @Test
    @DisplayName("같은 부서를 그대로 맡으면 다시 저장해도 자동 승인이 유지되고 이벤트 로그도 없다")
    void resavingSameDepartmentsKeepsAutoApprovalWithoutAudit() {
        // given: 개발팀 팀장이 두 스위치를 켜 둠
        Employee teamLead = employee(7L, devTeam, Role.EMPLOYEE);
        sync.assign(teamLead, List.of(devTeam), false);
        devTeam.changeAutoApproval(true, true);
        org.mockito.Mockito.clearInvocations(auditService); // 처음 지정할 때의 "팀장 지정" 기록은 빼고 본다

        // when: 같은 부서로 다시 저장하고, 같은 사람을 부서장으로 다시 지정
        sync.assign(teamLead, List.of(devTeam), false);
        devTeam.assignLead(teamLead);

        // then: 스위치는 켜진 채이고 이벤트 로그도 없다
        assertThat(devTeam.isAutoApproveRequests()).isTrue();
        assertThat(devTeam.isAutoApproveCancellations()).isTrue();
        verifyNoInteractions(auditService);
    }

    /** id 를 붙인 부서. */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 직원. 인사관리자면 소속 부서에 인사관리자 줄(테스트용, 실제로는 최상위 부서), 사원이면 줄 없음. */
    private static Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name("직원" + id).passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
