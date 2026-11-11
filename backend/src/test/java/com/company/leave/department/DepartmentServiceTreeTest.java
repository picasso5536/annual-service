package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.dto.DepartmentResponse;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서 트리 조회({@link DepartmentService}): 부서 관리 화면의 트리·평면 목록. 인원은 하위 부서까지 합치고 직속 인원은 따로 준다.
 * <p>근거: docs/policy/policy-overview.md 13장(부서와 팀장), docs/decisions/2026-10-23-department-role-mapping.md(최상위 부서 하나).
 * <p>부서 관리의 다른 기능: DepartmentServiceCreateUpdateTest(생성·수정), DepartmentServiceMoveTest(이동), DepartmentServiceDeleteTest(삭제).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 트리 조회")
class DepartmentServiceTreeTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventRepository events;

    @InjectMocks private DepartmentService service;

    // DB 는 평면 목록으로 주므로 상위 id 로 묶어 트리를 만들어야 한다. 인원이 없는 부서는 0 으로 보여야 한다.
    @Test
    @DisplayName("상위 부서 아래에 하위 부서를 넣고 인원수와 팀장 이름을 붙인다")
    void nestsChildrenUnderParentWithHeadcountAndLeadName() {
        // given: 본사 › 개발팀(김팀장, 4명), 본사 › 경영지원팀(0명)
        Department headOffice = department(1L, "본사", null);
        Department devTeam = department(2L, "개발팀", headOffice);
        devTeam.assignLead(employee(20L, "김팀장"));
        Department supportTeam = department(3L, "경영지원팀", headOffice);
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(headOffice, devTeam, supportTeam));
        List<Object[]> counts = List.<Object[]>of(new Object[] {2L, 4L});
        when(employees.countGroupByDepartment()).thenReturn(counts);

        // when: 트리 조회
        List<DepartmentResponse> tree = service.getTree();

        // then: 최상위는 본사 하나, 그 아래 개발팀(팀장 이름·인원 4)과 경영지원팀(0)
        assertThat(tree).extracting(DepartmentResponse::name).containsExactly("본사");
        List<DepartmentResponse> children = tree.get(0).children();
        assertThat(children).extracting(DepartmentResponse::name).containsExactly("개발팀", "경영지원팀");
        DepartmentResponse devResponse = children.get(0);
        assertThat(devResponse.leadName()).isEqualTo("김팀장");
        assertThat(devResponse.memberCount()).isEqualTo(4L);
        assertThat(children.get(1).memberCount()).isZero();
    }

    // 정책 13장: 부서 인원은 하위 부서까지 합친 수, 마우스를 올리면 직속 인원. 손자 부서(1팀 파트)까지 더해야 하고
    // 다른 갈래(연구소)에는 더하면 안 된다. 평면 목록도 같은 합계를 써야 한다.
    @Test
    @DisplayName("부서 인원은 하위 부서까지 합치고 직속 인원은 따로 준다")
    void headcountIncludesSubtreeAndDirectCountIsSeparate() {
        // given: 회사(0) › 경영지원팀(2) › 1팀(3) › 1팀 파트(1), 경영지원팀 › 2팀(4), 회사 › 연구소(6)
        Department company = department(10L, "회사", null);
        Department supportTeam = department(1L, "경영지원팀", company);
        Department team1 = department(2L, "1팀", supportTeam);
        Department team2 = department(3L, "2팀", supportTeam);
        Department team1Part = department(4L, "1팀 파트", team1);
        Department lab = department(5L, "연구소", company);
        when(departments.findAllByOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(company, supportTeam, team1, team2, team1Part, lab));
        when(employees.countGroupByDepartment()).thenReturn(List.<Object[]>of(
                new Object[] {1L, 2L}, new Object[] {2L, 3L}, new Object[] {3L, 4L}, new Object[] {4L, 1L},
                new Object[] {5L, 6L}));

        // when: 트리 조회
        List<DepartmentResponse> tree = service.getTree();

        // then: 회사 16, 경영지원팀 합계 10·직속 2, 1팀 합계 4·직속 3, 2팀 4, 연구소 6, 평면 목록도 같은 합계
        DepartmentResponse companyResponse = tree.get(0);
        assertThat(companyResponse.memberCount()).isEqualTo(16L);
        DepartmentResponse supportResponse = companyResponse.children().get(0);
        assertThat(supportResponse.memberCount()).isEqualTo(10L); // 2 + 1팀(3 + 파트 1) + 2팀 4
        assertThat(supportResponse.directMemberCount()).isEqualTo(2L);
        assertThat(supportResponse.children()).extracting(DepartmentResponse::memberCount).containsExactly(4L, 4L);
        assertThat(supportResponse.children().get(0).directMemberCount()).isEqualTo(3L);
        assertThat(companyResponse.children().get(1).memberCount()).isEqualTo(6L); // 다른 갈래에는 더하지 않는다
        assertThat(service.getFlat()).extracting(DepartmentResponse::memberCount)
                .containsExactly(16L, 10L, 4L, 4L, 1L, 6L);
    }

    // 상위가 목록에 없으면 트리 어디에도 붙지 못해 화면에서 부서가 사라진다. 잃어버리지 않게 최상위에 보여 준다.
    @Test
    @DisplayName("상위 부서를 찾을 수 없는 부서는 최상위에 보인다")
    void departmentWithMissingParentShowsAtTop() {
        // given: 목록에 없는 상위를 가리키는 부서 하나
        Department missingParent = department(9L, "사라진 상위", null);
        Department orphan = department(2L, "고아 부서", missingParent);
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(orphan));
        when(employees.countGroupByDepartment()).thenReturn(List.of());

        // when & then: 최상위 목록에 "고아 부서"
        assertThat(service.getTree()).extracting(DepartmentResponse::name).containsExactly("고아 부서");
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다(정렬 순서 0). */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 부서장으로 지정할 팀장 한 명. */
    private static Employee employee(Long id, String name) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name(name)
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).role(Role.TEAM_LEAD).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
