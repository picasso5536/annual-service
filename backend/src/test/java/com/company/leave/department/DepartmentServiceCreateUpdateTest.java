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
 * 부서 생성·수정({@link DepartmentService}): 부서 만들기·이름 고치기. 부서장은 부서 API 로 바뀌지 않고 사용자 관리(TeamLeadAssigner)에서만 정해진다.
 * 최상위 부서는 하나라서, 최상위가 있으면 상위 없이 만들 수 없다.
 * <p>근거: docs/policy/policy-overview.md 13장(부서와 팀장), docs/decisions/2026-10-23-department-role-mapping.md(최상위 부서 하나).
 * <p>부서 관리의 다른 기능: DepartmentServiceTreeTest(트리 조회), DepartmentServiceMoveTest(이동), DepartmentServiceDeleteTest(삭제).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 생성·수정")
class DepartmentServiceCreateUpdateTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventRepository events;

    @InjectMocks private DepartmentService service;

    // 새 부서는 고른 상위 아래에 붙어야 하고, 정렬 순서를 비워 보내도 저장이 실패하지 않게 0으로 둔다.
    // (부서장은 생성 요청에 칸이 없어 이 API 로는 정할 수 없다: 정하면 "부서장은 늘 그 부서 소속 팀장" 규칙이 깨진다, 정책 13장.)
    @Test
    @DisplayName("상위 부서를 지정해 만들고 정렬순서가 없으면 0으로 둔다")
    void createsUnderParentWithDefaultSortOrderZero() {
        // given: 본사가 있다
        Department headOffice = department(1L, "본사", null);
        when(departments.findById(1L)).thenReturn(Optional.of(headOffice));
        when(departments.save(any(Department.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 본사 아래에 개발팀 생성(정렬 순서 없음)
        DepartmentResponse created = service.create(new DepartmentRequests.Create("개발팀", 1L, null));

        // then: 상위 본사, 정렬 순서 0
        assertThat(created.name()).isEqualTo("개발팀");
        assertThat(created.parentId()).isEqualTo(1L);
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

    // 이름만 고치려고 정렬 순서를 비워 보냈는데 0으로 바뀌면 부서 목록 순서가 몰래 흐트러진다.
    // (부서장은 수정 요청에 칸이 없어 이 API 로 바뀌지 않는다.)
    @Test
    @DisplayName("이름만 고치면 정렬순서는 그대로 둔다")
    void renameKeepsSortOrder() {
        // given: 정렬 순서 3인 개발팀
        Department devTeam = new Department("개발팀", null, 3);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        when(departments.findById(2L)).thenReturn(Optional.of(devTeam));

        // when: 이름만 플랫폼팀으로(정렬 순서 없음)
        DepartmentResponse updated = service.update(2L, new DepartmentRequests.Update("플랫폼팀", null));

        // then: 이름만 바뀌고 정렬 순서는 그대로
        assertThat(updated.name()).isEqualTo("플랫폼팀");
        assertThat(updated.sortOrder()).isEqualTo(3);
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다(정렬 순서 0). */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
