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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 리포트 범위: 인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서마다 하위 부서까지 펼친 부서와 그 소속 직원(동시 소속 포함).
 * 리포트의 모든 탭(연차현황표 엑셀, 회사 현황)이 이 범위로 거른다.
 * <p>근거: 2026-10-23 사용자 요청("팀장도 리포트를 팀 단위로 스코프를 제한해서"), policy-overview 12장, developer-guide 20장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("리포트 범위")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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
    void 인사관리자와_시스템_관리자는_전체다() {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자 1번
            when(employeeRepository.findById(1L)).thenReturn(Optional.of(직원(1L, role)));

            // when: 범위를 구한다
            ReportScope scope = service.of(1L);

            // then: 전체
            assertThat(scope.all()).as(role.name()).isTrue();
        }
        // then: 맡은 부서를 찾지도 않았다
        verify(departmentRepository, never()).findByLeadId(anyLong());
    }

    // 하위 부서 팀원도 팀장이 보는 사람이다(결재함·사용자 조회와 같은 범위). 여러 팀을 맡으면 모두 합친다.
    @Test
    void 팀장은_맡은_부서마다_하위_부서까지_펼치고_그_소속_직원만이다() {
        // given: 7번 팀장이 개발팀(2, 하위 3)과 QA(5)를 맡음, 그 부서들 소속은 7·8·9번
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(직원(7L, Role.TEAM_LEAD)));
        when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(부서(2L), 부서(5L)));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));
        when(employeeRepository.findIdsByDepartmentIdIn(Set.of(2L, 3L, 5L))).thenReturn(List.of(7L, 8L, 9L));

        // when: 범위를 구한다
        ReportScope scope = service.of(7L);

        // then: 부서 2·3·5, 직원 7·8·9. 8번은 들어가고 10번은 빠진다
        assertThat(scope.all()).isFalse();
        assertThat(scope.departmentIds()).containsExactlyInAnyOrder(2L, 3L, 5L);
        assertThat(scope.employeeIds()).containsExactlyInAnyOrder(7L, 8L, 9L);
        assertThat(scope.includes(직원(8L, Role.EMPLOYEE))).isTrue();
        assertThat(scope.includes(직원(10L, Role.EMPLOYEE))).isFalse();
        assertThat(scope.covers(List.of(3L), List.of(9L))).isTrue();
        assertThat(scope.covers(List.of(4L), List.of())).as("범위 밖 부서").isFalse();
        assertThat(scope.covers(List.of(), List.of(10L))).as("범위 밖 사용자").isFalse();
    }

    // 맡은 부서가 없으면(팀장 해제 직후 등) 아무도 보이지 않아야 한다. 빈 범위를 "제한 없음"으로 읽으면 전체가 나간다.
    @Test
    void 맡은_부서가_없으면_빈_범위다() {
        // given: 맡은 부서 없는 7번
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(직원(7L, Role.TEAM_LEAD)));
        when(departmentRepository.findByLeadId(7L)).thenReturn(List.of());

        // when: 범위를 구한다
        ReportScope scope = service.of(7L);

        // then: 전체가 아니고 부서·직원 모두 비었다, 직원 조회도 하지 않았다
        assertThat(scope.all()).isFalse();
        assertThat(scope.departmentIds()).isEmpty();
        assertThat(scope.employeeIds()).isEmpty();
        verify(employeeRepository, never()).findIdsByDepartmentIdIn(any());
    }

    // 주어진 권한의 직원
    private static Employee 직원(Long id, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .role(role).systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 이름만 있는 최상위 부서
    private static Department 부서(Long id) {
        Department d = new Department("부서" + id, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
