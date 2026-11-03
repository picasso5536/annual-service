package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.dto.DepartmentRequests;
import com.company.leave.department.dto.DepartmentResponse;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서 관리({@link DepartmentService}): 트리 조회(인원은 하위 부서까지 합산), 생성·수정(부서장은 부서 API 로 바뀌지 않음),
 * 이동(자기 자신·하위 부서 아래로 옮기면 고리라 거부), 최상위 부서 하나(상위 없이 만들기·최상위로 빼기 거부).
 * <p>근거: docs/policy/policy-overview.md 13장(부서와 팀장), docs/decisions/2026-10-23-department-role-mapping.md(최상위 부서 하나). 동시 이동은 DepartmentMoveConcurrencyIntegrationTest(SEC-M3)에서 본다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 트리 조회·생성·수정·이동")
class DepartmentServiceTreeAndMoveTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventRepository events;

    @InjectMocks private DepartmentService service;

    /** 부서 관리 화면의 트리·평면 목록. */
    @Nested
    @DisplayName("트리 조회")
    class Tree {

        // DB 는 평면 목록으로 주므로 상위 id 로 묶어 트리를 만들어야 한다. 인원이 없는 부서는 0 으로 보여야 한다.
        @Test
        @DisplayName("상위 부서 아래에 하위 부서를 넣고 인원수와 팀장 이름을 붙인다")
        void nestsChildrenUnderParentWithHeadcountAndLeadName() {
            // given: 본사 › 개발팀(김팀장, 4명), 최상위 경영지원팀(0명)
            Department headOffice = department(1L, "본사", null);
            Department devTeam = department(2L, "개발팀", headOffice);
            devTeam.assignLead(employee(20L, "김팀장"));
            Department supportTeam = department(3L, "경영지원팀", null);
            when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(headOffice, devTeam, supportTeam));
            List<Object[]> counts = List.<Object[]>of(new Object[] {2L, 4L});
            when(employees.countGroupByDepartment()).thenReturn(counts);

            // when: 트리 조회
            List<DepartmentResponse> tree = service.getTree();

            // then: 최상위는 본사·경영지원팀, 개발팀은 본사 아래에 팀장 이름·인원 4 와 함께, 경영지원팀은 0
            assertThat(tree).extracting(DepartmentResponse::name).containsExactly("본사", "경영지원팀");
            DepartmentResponse devResponse = tree.get(0).children().get(0);
            assertThat(devResponse.name()).isEqualTo("개발팀");
            assertThat(devResponse.leadName()).isEqualTo("김팀장");
            assertThat(devResponse.memberCount()).isEqualTo(4L);
            assertThat(tree.get(1).memberCount()).isZero();
        }

        // 정책 13장: 부서 인원은 하위 부서까지 합친 수, 마우스를 올리면 직속 인원. 손자 부서(1팀 파트)까지 더해야 하고
        // 다른 트리(연구소)에는 더하면 안 된다. 평면 목록도 같은 합계를 써야 한다.
        @Test
        @DisplayName("부서 인원은 하위 부서까지 합치고 직속 인원은 따로 준다")
        void headcountIncludesSubtreeAndDirectCountIsSeparate() {
            // given: 경영지원팀(2) › 1팀(3) › 1팀 파트(1), 경영지원팀 › 2팀(4), 따로 연구소(6)
            Department supportTeam = department(1L, "경영지원팀", null);
            Department team1 = department(2L, "1팀", supportTeam);
            Department team2 = department(3L, "2팀", supportTeam);
            Department team1Part = department(4L, "1팀 파트", team1);
            Department lab = department(5L, "연구소", null);
            when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(supportTeam, team1, team2, team1Part, lab));
            when(employees.countGroupByDepartment()).thenReturn(List.<Object[]>of(
                    new Object[] {1L, 2L}, new Object[] {2L, 3L}, new Object[] {3L, 4L}, new Object[] {4L, 1L},
                    new Object[] {5L, 6L}));

            // when: 트리 조회
            List<DepartmentResponse> tree = service.getTree();

            // then: 경영지원팀 합계 10·직속 2, 1팀 합계 4·직속 3, 2팀 4, 연구소 6, 평면 목록도 같은 합계
            DepartmentResponse supportResponse = tree.get(0);
            assertThat(supportResponse.memberCount()).isEqualTo(10L); // 2 + 1팀(3 + 파트 1) + 2팀 4
            assertThat(supportResponse.directMemberCount()).isEqualTo(2L);
            assertThat(supportResponse.children()).extracting(DepartmentResponse::memberCount).containsExactly(4L, 4L);
            assertThat(supportResponse.children().get(0).directMemberCount()).isEqualTo(3L);
            assertThat(tree.get(1).memberCount()).isEqualTo(6L); // 다른 트리에는 더하지 않는다
            assertThat(service.getFlat()).extracting(DepartmentResponse::memberCount).containsExactly(10L, 4L, 4L, 1L, 6L);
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
    }

    /** 부서 만들기·이름 고치기. 부서장은 사용자 관리(DepartmentLeadSync)에서만 정해진다. */
    @Nested
    @DisplayName("생성·수정")
    class CreateUpdate {

        // 부서장을 부서 API 로 정하면 "부서장은 늘 그 부서 소속 팀장" 규칙이 깨진다(정책 13장).
        @Test
        @DisplayName("상위 부서를 지정해 만들고 부서장은 비워 두며 정렬순서가 없으면 0으로 둔다")
        void createsUnderParentWithNoLeadAndDefaultSortOrderZero() {
            // given: 본사가 있다
            Department headOffice = department(1L, "본사", null);
            when(departments.findById(1L)).thenReturn(Optional.of(headOffice));
            when(departments.save(any(Department.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 본사 아래에 개발팀 생성(정렬 순서 없음)
            DepartmentResponse created = service.create(new DepartmentRequests.Create("개발팀", 1L, null));

            // then: 상위 본사, 부서장 없음, 정렬 순서 0
            assertThat(created.name()).isEqualTo("개발팀");
            assertThat(created.parentId()).isEqualTo(1L);
            assertThat(created.leadId()).isNull(); // 부서장은 사용자 관리에서만 정해진다
            assertThat(created.sortOrder()).isZero();
        }

        // 없는 상위로 만들면 위의 "고아 부서"가 생긴다. 저장 전에 막는다.
        @Test
        @DisplayName("없는 상위 부서로는 만들 수 없다")
        void cannotCreateUnderMissingParent() {
            // given: 99번 부서는 없다
            when(departments.findById(99L)).thenReturn(Optional.empty());

            // when & then: DEPARTMENT_NOT_FOUND, 저장하지 않는다
            assertThatThrownBy(() -> service.create(new DepartmentRequests.Create("개발팀", 99L, null)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_NOT_FOUND));
            verify(departments, never()).save(any());
        }

        // 최상위 부서는 하나만 둔다(2026-10-26 사용자 결정): 인사관리자·시스템관리자 줄이 최상위에 붙고, 인사 화면은
        // 최상위를 회사로 본다. 상위 없이 만들면 최상위가 둘이 된다.
        @Test
        @DisplayName("최상위 부서가 있으면 상위 부서 없이는 만들 수 없다")
        void cannotCreateWithoutParentWhenTopExists() {
            // given: 최상위 본사가 있다
            when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(department(1L, "본사", null)));

            // when & then: 상위 없이 영업팀 생성 → DEPARTMENT_PARENT_REQUIRED, 저장하지 않는다
            assertThatThrownBy(() -> service.create(new DepartmentRequests.Create("영업팀", null, null)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_PARENT_REQUIRED));
            verify(departments, never()).save(any());
        }

        // 부서가 하나도 없는 DB(첫 실행 초기 데이터 전)에서는 첫 부서가 최상위가 되어야 한다.
        @Test
        @DisplayName("부서가 하나도 없으면 첫 부서는 최상위로 만든다")
        void firstDepartmentBecomesTop() {
            // given: 부서 없음
            when(departments.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of());
            when(departments.save(any(Department.class))).thenAnswer(inv -> inv.getArgument(0));

            // when: 상위 없이 MLsoft 생성
            DepartmentResponse created = service.create(new DepartmentRequests.Create("MLsoft", null, null));

            // then: 최상위로 만들어진다
            assertThat(created.parentId()).isNull();
        }

        // 부서장이 바뀌면 자동 승인도 꺼지므로, 이름만 고쳤는데 부서장이 비면 결재·자동 승인이 함께 깨진다.
        @Test
        @DisplayName("이름만 고치면 부서장과 정렬순서는 그대로 둔다")
        void renameKeepsLeadAndSortOrder() {
            // given: 정렬 순서 3, 부서장 김팀장인 개발팀
            Department devTeam = new Department("개발팀", null, 3);
            ReflectionTestUtils.setField(devTeam, "id", 2L);
            devTeam.assignLead(employee(20L, "김팀장"));
            when(departments.findById(2L)).thenReturn(Optional.of(devTeam));

            // when: 이름만 플랫폼팀으로(정렬 순서 없음)
            DepartmentResponse updated = service.update(2L, new DepartmentRequests.Update("플랫폼팀", null));

            // then: 이름만 바뀌고 부서장·정렬 순서는 그대로
            assertThat(updated.name()).isEqualTo("플랫폼팀");
            assertThat(updated.leadId()).isEqualTo(20L); // 부서 수정으로는 부서장이 바뀌지 않는다
            assertThat(updated.sortOrder()).isEqualTo(3);
        }
    }

    /** 부서를 다른 부서 아래로 옮기기. 고리가 생기는 이동은 DEPARTMENT_CYCLE, 최상위로 빼기는 DEPARTMENT_PARENT_REQUIRED 로 거부한다. */
    @Nested
    @DisplayName("이동")
    class Move {

        // 고리 검사가 정상 이동까지 막지 않는지 본다(새 상위 1 은 개발팀의 하위 2·5 에 없다).
        @Test
        @DisplayName("다른 부서 아래로 옮긴다")
        void movesUnderAnotherDepartment() {
            // given: 최상위 개발팀(하위 5), 최상위 본사
            Department devTeam = department(2L, "개발팀", null);
            Department headOffice = department(1L, "본사", null);
            when(departments.findById(2L)).thenReturn(Optional.of(devTeam));
            when(departments.findById(1L)).thenReturn(Optional.of(headOffice));
            when(departments.findSubtreeIds(2L)).thenReturn(List.of(2L, 5L));

            // when: 개발팀을 본사 아래로
            DepartmentResponse moved = service.move(2L, new DepartmentRequests.Move(1L));

            // then: 상위가 본사
            assertThat(moved.parentId()).isEqualTo(1L);
        }

        // 최상위 부서는 하나만 둔다(2026-10-26 사용자 결정). 최상위로 빼면 인사관리자 줄이 붙을 최상위가 둘이 된다.
        @Test
        @DisplayName("하위 부서를 최상위로 뺄 수는 없다")
        void cannotMoveChildToTop() {
            // given: 본사 › 개발팀
            Department headOffice = department(1L, "본사", null);
            Department devTeam = department(2L, "개발팀", headOffice);
            when(departments.findById(2L)).thenReturn(Optional.of(devTeam));

            // when & then: 상위 없이 이동 → DEPARTMENT_PARENT_REQUIRED, 상위는 본사 그대로
            assertThatThrownBy(() -> service.move(2L, new DepartmentRequests.Move(null)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_PARENT_REQUIRED));
            assertThat(devTeam.getParentId()).isEqualTo(1L);
        }

        // 이미 최상위인 부서를 최상위로 두는 요청은 바뀌는 것이 없어 오류로 보지 않는다.
        @Test
        @DisplayName("최상위 부서를 최상위로 두는 요청은 그대로 둔다")
        void movingTopToTopIsNoOp() {
            // given: 최상위 본사
            Department headOffice = department(1L, "본사", null);
            when(departments.findById(1L)).thenReturn(Optional.of(headOffice));

            // when: 상위 없이 이동
            DepartmentResponse moved = service.move(1L, new DepartmentRequests.Move(null));

            // then: 그대로 최상위, 하위 부서 조회는 하지 않는다
            assertThat(moved.parentId()).isNull();
            verify(departments, never()).findSubtreeIds(any());
        }

        // 자기 자신을 상위로 두면 한 칸짜리 고리가 된다(정책 13장 "부서를 자기 하위로 옮길 수 없다").
        @Test
        @DisplayName("자기 자신 아래로는 옮길 수 없다")
        void cannotMoveUnderItself() {
            // given: 최상위 개발팀
            Department devTeam = department(2L, "개발팀", null);
            when(departments.findById(2L)).thenReturn(Optional.of(devTeam));

            // when & then: 개발팀 → 개발팀 아래 이동은 DEPARTMENT_CYCLE, 상위는 그대로
            assertThatThrownBy(() -> service.move(2L, new DepartmentRequests.Move(2L)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_CYCLE));
            assertThat(devTeam.getParentId()).isNull();
        }

        // 손자 부서(6) 아래로 옮겨도 고리다. 바로 아래 하위만 보면 놓친다. 새 상위는 조회하기 전에 거부한다.
        @Test
        @DisplayName("자기 하위 부서 아래로는 옮길 수 없다")
        void cannotMoveUnderOwnDescendant() {
            // given: 개발팀의 하위 부서 id 가 2·5·6
            Department devTeam = department(2L, "개발팀", null);
            when(departments.findById(2L)).thenReturn(Optional.of(devTeam));
            when(departments.findSubtreeIds(2L)).thenReturn(List.of(2L, 5L, 6L));

            // when & then: 6 아래로 이동 → DEPARTMENT_CYCLE, 상위 그대로, 6번 부서는 조회하지 않는다
            assertThatThrownBy(() -> service.move(2L, new DepartmentRequests.Move(6L)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_CYCLE));
            assertThat(devTeam.getParentId()).isNull();
            verify(departments, never()).findById(6L);
        }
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
