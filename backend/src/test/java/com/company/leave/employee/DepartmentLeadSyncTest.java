package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;

import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서장(결재 팀장) 자동 지정({@link DepartmentLeadSync}) 테스트.
 * <p>부서장은 사용자 관리에서 직원을 저장할 때만 정해진다. 팀장 권한 이상(팀장·인사관리자) 재직자는 부서장이 빈
 * 자기 부서의 부서장이 되고, 권한이 빠지거나 부서를 옮기거나 퇴사하면 같은 부서의 다른 팀장으로 바뀌거나 비워진다.
 * 부서장이 바뀌면 그 부서의 자동 승인 스위치가 꺼진다.
 * <p>근거: docs/policy/policy-overview.md 13장(부서와 팀장), 6장 "자동 승인"의 "팀장이 바뀌면",
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서장 자동 지정")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DepartmentLeadSyncTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private com.company.leave.audit.AuditService auditService;

    private DepartmentLeadSync sync;
    private final List<Employee> all = new ArrayList<>();
    private Department 일팀;
    private Department 이팀;

    /** 1팀·2팀 두 부서를 두고, 저장소 조회는 메모리의 부서·직원 목록(all)에서 부서장·소속으로 찾아 돌려준다. */
    @BeforeEach
    void setUp() {
        sync = new DepartmentLeadSync(departments, employees, auditService);
        일팀 = 부서(30L, "1팀");
        이팀 = 부서(31L, "2팀");
        lenient().when(departments.findByLeadId(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return List.of(일팀, 이팀).stream()
                    .filter(d -> d.getLead() != null && d.getLead().getId().equals(id)).toList();
        });
        lenient().when(employees.findByDepartmentId(anyLong())).thenAnswer(inv -> {
            Long deptId = inv.getArgument(0);
            return all.stream().filter(e -> deptId.equals(e.getDepartmentId())).toList();
        });
    }

    // 결재 요청은 부서장 지정(departments.lead_id)을 따라가므로, 팀장을 등록하기만 하면 결재자가 생겨야 한다.
    @Test
    void 팀장_권한이_있으면_부서장이_빈_자기_부서의_부서장이_된다() {
        // given: 부서장이 빈 1팀에 팀장 권한 직원
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);

        // when: 새로 등록(이전 부서 없음, 이전 팀장 아님)
        sync.afterSave(박서연, null, false);

        // then: 1팀 부서장이 된다
        assertThat(일팀.getLead()).isSameAs(박서연);
    }

    // 권한은 한 사람당 하나이고 위 권한이 아래 권한을 포함하므로, TEAM_LEAD 를 직접 갖지 않은 인사관리자도 팀장으로 쳐야 한다.
    @Test
    void 인사관리자도_팀장_기능을_쓰므로_부서장이_빈_자기_부서의_부서장이_된다() {
        // given: 부서장이 빈 1팀에 인사관리자
        Employee 인사 = 직원(11L, 일팀, Role.HR_ADMIN);

        // when: 새로 등록
        sync.afterSave(인사, null, false);

        // then: 1팀 부서장이 된다
        assertThat(일팀.getLead()).isSameAs(인사);
    }

    // 한 부서에 팀장이 여럿이어도 먼저 자리 잡은 부서장을 뺏으면 안 된다.
    @Test
    void 부서장이_이미_있으면_바꾸지_않는다() {
        // given: 1팀 부서장 박서연, 같은 부서에 팀장 강현우 추가
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);
        Employee 강현우 = 직원(9L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);

        // when: 강현우 저장
        sync.afterSave(강현우, null, false);

        // then: 부서장은 그대로 박서연
        assertThat(일팀.getLead()).isSameAs(박서연);
    }

    // 부서장이 빈 채로 남으면 결재 요청이 엉뚱한 사람에게 가므로, 같은 부서의 남은 팀장으로 바로 채운다.
    @Test
    void 팀장_권한이_빠지면_부서장을_다른_팀장으로_바꾼다() {
        // given: 1팀에 팀장 둘, 부서장은 박서연
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        Employee 강현우 = 직원(9L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);

        // when: 박서연을 사원으로 내려 저장
        박서연.changeRole(Role.EMPLOYEE);
        sync.afterSave(박서연, 일팀.getId(), true);

        // then: 남은 팀장 강현우가 부서장
        assertThat(일팀.getLead()).isSameAs(강현우);
    }

    // 부서를 옮긴 팀장이 예전 부서의 결재를 계속 받으면 안 되고, 새 부서의 빈자리는 채워야 한다.
    @Test
    void 다른_부서로_옮기면_떠난_부서는_비우고_새_부서가_비어_있으면_부서장이_된다() {
        // given: 1팀 부서장 박서연(1팀에 다른 팀장 없음), 2팀 부서장 없음
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);

        // when: 2팀으로 옮겨 저장
        박서연.assignDepartment(이팀);
        sync.afterSave(박서연, 일팀.getId(), true);

        // then: 1팀은 비고, 2팀 부서장이 된다
        assertThat(일팀.getLead()).isNull();
        assertThat(이팀.getLead()).isSameAs(박서연);
    }

    // 퇴사자가 부서장으로 남으면 결재 요청이 퇴사자에게 간다.
    @Test
    void 퇴사하면_맡던_부서를_다른_팀장에게_넘기고_없으면_비운다() {
        // given: 1팀 부서장 박서연, 1팀에 다른 팀장 없음
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);

        // when: 퇴사 처리 후 저장
        박서연.resign(LocalDate.of(2026, 10, 1));
        sync.afterSave(박서연, 일팀.getId(), true);

        // then: 넘길 팀장이 없어 부서장이 빈다
        assertThat(일팀.getLead()).isNull();
    }

    @Test
    void 팀장_권한이_없는_사람은_부서장으로_지정하지_않는다() {
        // given: 부서장이 빈 1팀에 사원
        Employee 사원 = 직원(13L, 일팀, Role.EMPLOYEE);

        // when: 새로 등록
        sync.afterSave(사원, null, false);

        // then: 부서장은 계속 비어 있다
        assertThat(일팀.getLead()).isNull();
    }

    // 맡은 부서를 비우는 것은 권한이 빠지거나 부서를 떠날 때뿐이다. 소속과 다른 부서의 부서장으로 걸려 있는 경우
    // (지금은 부서장을 사용자 관리로만 정하지만, 예전에 부서 관리에서 직접 지정하던 시절의 데이터가 남을 수 있다)도
    // 단순 정보 수정으로 풀리면 안 된다.
    @Test
    void 소속과_다른_부서의_부서장은_이름_수정으로_풀리지_않는다() {
        // given: 2팀 소속 인사관리자가 1팀 부서장으로 걸려 있음
        Employee 인사과장 = 직원(2L, 이팀, Role.EMPLOYEE, Role.TEAM_LEAD, Role.HR_ADMIN);
        일팀.assignLead(인사과장); // 소속은 2팀이지만 1팀 부서장(예전 데이터)

        // when: 부서·권한을 그대로 두고 저장
        sync.afterSave(인사과장, 이팀.getId(), true); // 부서·권한 변화 없는 저장

        // then: 1팀 부서장은 그대로
        assertThat(일팀.getLead()).isSameAs(인사과장);
    }

    // --- 팀장이 바뀌면 자동 승인 설정을 끈다(2026-10-20 사용자 결정) ---

    // 자동 승인은 그 팀장이 켠 것이다. 새 팀장이 모르는 채로 팀원 휴가가 자동 승인되면 안 되고, 팀원 신청이 왜 다시
    // 결재 대기로 가는지 이벤트 로그로 찾을 수 있어야 한다.
    @Test
    void 팀장_권한이_빠져_다른_팀장으로_바뀌면_자동_승인이_꺼지고_이벤트_로그에_남는다() {
        // given: 1팀에 팀장 둘, 부서장 박서연이 신청·취소 자동 승인을 켜 둠
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        직원(9L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);
        일팀.changeAutoApproval(true, true);

        // when: 박서연을 사원으로 내려 저장(부서장이 직원9로 바뀜)
        박서연.changeRole(Role.EMPLOYEE);
        sync.afterSave(박서연, 일팀.getId(), true);

        // then: 두 스위치가 꺼지고 "자동 승인 해제" 로그가 한 번 남는다. 먼저 비운 뒤 채우므로 로그 문구는 "→ 없음"이다
        assertThat(일팀.isAutoApproveRequests()).isFalse();
        assertThat(일팀.isAutoApproveCancellations()).isFalse();
        org.mockito.Mockito.verify(auditService).record(org.mockito.ArgumentMatchers.eq("auto_approve_reset"),
                org.mockito.ArgumentMatchers.eq("departments"), org.mockito.ArgumentMatchers.eq("30"),
                org.mockito.ArgumentMatchers.contains("1팀 팀장 변경(직원7 → 없음)"),
                org.mockito.ArgumentMatchers.eq(true));
    }

    // 팀장이 아예 없어지는 경우도 "팀장 변경"이다. 비어 있는 동안 남은 스위치가 켜져 있으면 안 된다.
    @Test
    void 퇴사하거나_부서를_옮겨_팀장이_비면_자동_승인이_꺼진다() {
        // given: 1팀 부서장 박서연이 신청 자동 승인을 켜 둠, 1팀에 다른 팀장 없음
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);
        일팀.changeAutoApproval(true, false);

        // when: 박서연이 2팀으로 옮김
        박서연.assignDepartment(이팀);
        sync.afterSave(박서연, 일팀.getId(), true);

        // then: 1팀은 부서장이 비고 자동 승인도 꺼진다
        assertThat(일팀.getLead()).isNull();
        assertThat(일팀.isAutoApproveRequests()).isFalse();
    }

    // 예전 값이 DB 에 남아 있어도 새 팀장은 자기가 켜기 전까지 자동 승인되지 않아야 한다.
    @Test
    void 비어_있던_부서에_새_팀장이_오면_꺼진_상태로_시작한다() {
        // given: 부서장이 빈 1팀에 스위치가 켜진 값이 남아 있음
        일팀.changeAutoApproval(true, true); // 팀장이 없을 때 남아 있던 값
        Employee 강현우 = 직원(9L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);

        // when: 팀장 강현우 등록
        sync.afterSave(강현우, null, false);

        // then: 부서장이 되면서 자동 승인은 꺼진다
        assertThat(일팀.getLead()).isSameAs(강현우);
        assertThat(일팀.isAutoApproveRequests()).isFalse();
    }

    // 팀장 이름·전화만 고쳐도 스위치가 꺼지면 팀장이 매번 다시 켜야 한다. "바뀌었을 때만" 꺼야 한다.
    @Test
    void 같은_팀장이_그대로면_다시_저장해도_자동_승인이_유지되고_이벤트_로그도_없다() {
        // given: 1팀 부서장 박서연이 두 스위치를 켜 둠
        Employee 박서연 = 직원(7L, 일팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        일팀.assignLead(박서연);
        일팀.changeAutoApproval(true, true);

        // when: 부서·권한 변화 없이 저장하고, 같은 사람을 부서장으로 다시 지정
        sync.afterSave(박서연, 일팀.getId(), true); // 이름·전화만 바꾼 저장
        일팀.assignLead(박서연); // 같은 사람을 다시 지정

        // then: 스위치는 켜진 채이고 이벤트 로그도 없다
        assertThat(일팀.isAutoApproveRequests()).isTrue();
        assertThat(일팀.isAutoApproveCancellations()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(auditService);
    }

    /** 최상위 부서 하나를 id 를 붙여 만든다. */
    private Department 부서(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 직원을 만들어 all 목록에 넣는다. 권한을 여러 개 주면 가장 높은 하나만 갖는다(한 사람당 권한 하나). */
    private Employee 직원(Long id, Department department, Role... roles) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name("직원" + id).passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).role(Role.highest(roles)).build();
        ReflectionTestUtils.setField(e, "id", id);
        all.add(e);
        return e;
    }
}
