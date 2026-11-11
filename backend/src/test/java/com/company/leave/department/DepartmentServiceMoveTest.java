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
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 부서 이동({@link DepartmentService}): 부서를 다른 부서 아래로 옮기기. 고리가 생기는 이동(자기 자신·하위 부서 아래)은 DEPARTMENT_CYCLE,
 * 최상위로 빼기는 DEPARTMENT_PARENT_REQUIRED 로 거부한다.
 * <p>근거: docs/policy/policy-overview.md 13장(부서와 팀장), docs/decisions/2026-10-23-department-role-mapping.md(최상위 부서 하나). 동시 이동은 DepartmentMoveConcurrencyIntegrationTest(SEC-M3)에서 본다.
 * <p>부서 관리의 다른 기능: DepartmentServiceTreeTest(트리 조회), DepartmentServiceCreateUpdateTest(생성·수정), DepartmentServiceDeleteTest(삭제).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 이동")
class DepartmentServiceMoveTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventRepository events;

    @InjectMocks private DepartmentService service;

    // 고리 검사가 정상 이동까지 막지 않는지 본다(새 상위 3 은 개발팀의 하위 2·5 에 없다).
    @Test
    @DisplayName("다른 부서 아래로 옮긴다")
    void movesUnderAnotherDepartment() {
        // given: 최상위 본사 아래 개발팀(하위 5)과 플랫폼실
        Department headOffice = department(1L, "본사", null);
        Department devTeam = department(2L, "개발팀", headOffice);
        Department platformOffice = department(3L, "플랫폼실", headOffice);
        when(departments.findById(2L)).thenReturn(Optional.of(devTeam));
        when(departments.findById(3L)).thenReturn(Optional.of(platformOffice));
        when(departments.findSubtreeIds(2L)).thenReturn(List.of(2L, 5L));

        // when: 개발팀을 플랫폼실 아래로
        DepartmentResponse moved = service.move(2L, new DepartmentRequests.Move(3L));

        // then: 상위가 플랫폼실
        assertThat(moved.parentId()).isEqualTo(3L);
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

    // 손자 부서(6) 아래로 옮겨도 고리다. 서비스는 저장소가 준 하위 부서 전체(손자 포함, findSubtreeIds)에 새 상위가 있으면
    // DEPARTMENT_CYCLE 로 거부하고, 새 상위는 조회하기 전에 거부한다(하위 전체를 모으는 쿼리 자체는 통합 테스트가 본다).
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

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다(정렬 순서 0). */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
