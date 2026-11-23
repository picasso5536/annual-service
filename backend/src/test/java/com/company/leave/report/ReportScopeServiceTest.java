package com.company.leave.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 리포트 범위: 인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서마다 하위 부서까지 펼친 부서와 그 소속 직원(동시 소속 포함).
 * 리포트의 모든 탭(연차현황표 엑셀, 회사 현황)이 이 범위로 거른다.
 * 그 팀장보다 위에 있는 사람(맡은 부서의 상위 부서 중 범위 밖 부서의 팀장)은 뺀다(docs/decisions/2026-10-28-security-review.md M2).
 * <p>근거: 2026-10-23 사용자 요청("팀장도 리포트를 팀 단위로 스코프를 제한해서"), policy-overview 12장, developer-guide 20장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("리포트 범위")
class ReportScopeServiceTest {

    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    private ReportScopeService service;

    // 저장소는 가짜로 두고 범위 계산만 본다
    @BeforeEach
    void setUp() {
        service = new ReportScopeService(employeeRepository, departmentRepository);
    }

    // 인사관리자가 팀장을 겸해도(2026-10-23 매핑 테이블) 인사관리자 권한이 우선이다. 맡은 팀으로 줄이면 인사 업무를 못 한다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 전체다")
    void hrAndSystemAdminGetFullScope() {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자 1번, 개발팀(2) 팀장도 겸함
            Employee manager = employee(1L, role);
            department(2L).assignLead(manager);
            when(employeeRepository.findById(1L)).thenReturn(Optional.of(manager));

            // when: 범위를 구한다
            ReportScope scope = service.of(1L);

            // then: 팀장 줄이 있어도 전체
            assertThat(manager.isTeamLead()).as(role.name() + " 팀장 겸직").isTrue();
            assertThat(scope.all()).as(role.name()).isTrue();
        }
        // then: 맡은 부서를 찾지도 않았다
        verify(departmentRepository, never()).findByLeadId(anyLong());
    }

    // 하위 부서 팀원도 팀장이 보는 사람이다(결재함·사용자 조회와 같은 범위). 여러 팀을 맡으면 모두 합친다.
    @Test
    @DisplayName("팀장은 맡은 부서마다 하위 부서까지 펼치고 그 소속 직원만이다")
    void leadScopeExpandsLedDepartmentsToMembers() {
        // given: 7번 팀장이 개발팀(2, 하위 3)과 QA(5)를 맡음, 그 부서들 소속은 7·8·9번
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(employee(7L, Role.TEAM_LEAD)));
        when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(department(2L), department(5L)));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));
        when(employeeRepository.findIdsByDepartmentIdIn(Set.of(2L, 3L, 5L))).thenReturn(List.of(7L, 8L, 9L));

        // when: 범위를 구한다
        ReportScope scope = service.of(7L);

        // then: 부서 2·3·5, 직원 7·8·9. 8번은 들어가고 10번은 빠진다
        assertThat(scope.all()).isFalse();
        assertThat(scope.departmentIds()).containsExactlyInAnyOrder(2L, 3L, 5L);
        assertThat(scope.employeeIds()).containsExactlyInAnyOrder(7L, 8L, 9L);
        assertThat(scope.includes(employee(8L, Role.EMPLOYEE))).isTrue();
        assertThat(scope.includes(employee(10L, Role.EMPLOYEE))).isFalse();
        assertThat(scope.covers(List.of(3L), List.of(9L))).isTrue();
        assertThat(scope.covers(List.of(4L), List.of())).as("범위 밖 부서").isFalse();
        assertThat(scope.covers(List.of(), List.of(10L))).as("범위 밖 사용자").isFalse();
    }

    // 맡은 부서가 없으면(팀장 해제 직후 등) 아무도 보이지 않아야 한다. 빈 범위를 "제한 없음"으로 읽으면 전체가 나간다.
    @Test
    @DisplayName("맡은 부서가 없으면 빈 범위다")
    void emptyScopeWithoutLedDepartments() {
        // given: 맡은 부서 없는 7번
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(employee(7L, Role.TEAM_LEAD)));
        when(departmentRepository.findByLeadId(7L)).thenReturn(List.of());

        // when: 범위를 구한다
        ReportScope scope = service.of(7L);

        // then: 전체가 아니고 부서·직원 모두 비었다, 직원 조회도 하지 않았다
        assertThat(scope.all()).isFalse();
        assertThat(scope.departmentIds()).isEmpty();
        assertThat(scope.employeeIds()).isEmpty();
        verify(employeeRepository, never()).findIdsByDepartmentIdIn(any());
    }

    // 보안 점검 2026-10-28 M2: 연구소장이 연구소와 손자 팀(개발1파트)을 함께 맡으면 손자 팀 소속으로 플랫폼실장의 범위에 들어가
    // 플랫폼실장이 연구소장의 연차를 리포트로 봤다. 맡은 부서의 상위 부서(범위 밖)를 맡은 사람은 빼야 한다.
    @Test
    @DisplayName("중간 팀장의 리포트에는 손자 팀을 함께 맡은 상위 팀장이 빠진다")
    void midLeadReportExcludesUpperLeadAlsoLeadingGrandchild() {
        // given: 연구소(2) ⊃ 플랫폼실(3) ⊃ 개발1파트(4). 연구소장(20)이 연구소·개발1파트, 플랫폼실장(30)이 플랫폼실을 맡음
        Department lab = department(2L);
        Department platformOffice = childDepartment(3L, lab);
        Department dev1Part = childDepartment(4L, platformOffice);
        Employee labHead = employee(20L, Role.TEAM_LEAD);
        lab.assignLead(labHead);
        dev1Part.assignLead(labHead);
        when(employeeRepository.findById(30L)).thenReturn(Optional.of(employee(30L, Role.TEAM_LEAD)));
        when(departmentRepository.findByLeadId(30L)).thenReturn(List.of(platformOffice));
        when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));
        // 플랫폼실·개발1파트 소속(동시 소속 포함): 플랫폼실장 30, 개발1파트원 31, 연구소장 20
        when(employeeRepository.findIdsByDepartmentIdIn(Set.of(3L, 4L))).thenReturn(List.of(30L, 31L, 20L));

        // when: 플랫폼실장의 범위
        ReportScope scope = service.of(30L);

        // then: 연구소장은 빠지고, 고르면 범위 밖(403)이다. 진짜 팀원은 그대로
        assertThat(scope.employeeIds()).containsExactlyInAnyOrder(30L, 31L);
        assertThat(scope.includes(labHead)).isFalse();
        assertThat(scope.covers(List.of(), List.of(20L))).as("상위 팀장을 고르면 범위 밖").isFalse();
        assertThat(scope.departmentIds()).containsExactlyInAnyOrder(3L, 4L);
    }

    // M2 의 반대쪽: 위에 있는 연구소장의 리포트에는 아래 플랫폼실장이 그대로 들어간다(맡은 손자 팀 때문에 빼지 않는다).
    @Test
    @DisplayName("상위 팀장의 리포트에는 아래 중간 팀장이 그대로 들어간다")
    void upperLeadReportIncludesMidLead() {
        // given: 같은 조직에서 연구소장(20)의 범위, 소속은 연구소장·플랫폼실장(30)·개발1파트원(31)
        Department lab = department(2L);
        Department platformOffice = childDepartment(3L, lab);
        Department dev1Part = childDepartment(4L, platformOffice);
        Employee labHead = employee(20L, Role.TEAM_LEAD);
        Employee officeHead = employee(30L, Role.TEAM_LEAD);
        lab.assignLead(labHead);
        dev1Part.assignLead(labHead);
        platformOffice.assignLead(officeHead);
        when(employeeRepository.findById(20L)).thenReturn(Optional.of(labHead));
        when(departmentRepository.findByLeadId(20L)).thenReturn(List.of(lab, dev1Part));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L, 4L));
        when(departmentRepository.findSubtreeIds(4L)).thenReturn(List.of(4L));
        when(employeeRepository.findIdsByDepartmentIdIn(Set.of(2L, 3L, 4L))).thenReturn(List.of(20L, 30L, 31L));

        // when: 연구소장의 범위
        ReportScope scope = service.of(20L);

        // then: 플랫폼실장까지 모두 들어간다
        assertThat(scope.employeeIds()).containsExactlyInAnyOrder(20L, 30L, 31L);
    }

    // 주어진 권한의 직원
    private static Employee employee(Long id, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .role(role).systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 이름만 있는 최상위 부서
    private static Department department(Long id) {
        return childDepartment(id, null);
    }

    // 상위 부서 아래의 부서
    private static Department childDepartment(Long id, Department parent) {
        Department d = new Department("부서" + id, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
