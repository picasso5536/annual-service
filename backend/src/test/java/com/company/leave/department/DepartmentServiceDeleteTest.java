package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEventAttendee;
import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 부서 삭제({@link DepartmentService#delete}): 하위 부서·소속 직원이 있으면 지울 수 없고, 지울 때는 그 부서 전용 일정과
 * 참석 대상이 그 부서뿐인 일정만 함께 지운다.
 * <p>예전에는 부서를 지우면 그 부서에 걸린 지난 휴가 일정까지 캘린더에서 사라졌다(커밋 bccb0f2). 휴가 일정은 남기고 부서 칸만 비운다.
 * 근거: docs/policy/policy-overview.md 13장(부서와 팀장), Fable 점검 2026-11-12 L8(참석 대상이 사라진 일정이 전체 일정이 됨).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("부서 삭제")
class DepartmentServiceDeleteTest {

    @Mock private DepartmentRepository departments;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventRepository events;
    @Mock private CalendarEventAttendeeRepository attendees;

    private DepartmentService service;
    private final Department oldDept = new Department("옛부서", null, 0);

    /** 5번 부서로 "옛부서"를 찾을 수 있게 둔다. */
    @BeforeEach
    void setUp() {
        service = new DepartmentService(departments, employees, events, attendees);
        when(departments.findById(5L)).thenReturn(Optional.of(oldDept));
    }

    // Fable 점검 2026-11-12 L8: 부서를 지우면 DB 가 그 부서의 참석 대상 줄을 같이 지운다. 참석 대상이 그 부서뿐이던 일정은
    // "참석 대상 없음 = 전체 일정"이 되어 전 직원에게 보이고 알림도 전원에게 갔다. 다른 참석 대상이 남는 일정은 지우면 안 된다.
    @Test
    @DisplayName("참석 대상이 지우는 부서뿐인 일정은 함께 지우고 다른 참석 대상이 남는 일정은 둔다")
    void deletingDepartmentRemovesEventsAttendedOnlyByIt() {
        // given: 하위 부서·소속 직원이 없는 5번 부서. 100번 일정은 참석 대상이 5번 부서뿐, 101번 일정은 5번 부서와 13번 직원
        when(departments.existsByParentId(5L)).thenReturn(false);
        when(employees.countByDepartmentId(5L)).thenReturn(0L);
        when(attendees.findByDepartmentId(5L)).thenReturn(List.of(
                CalendarEventAttendee.department(100L, 5L), CalendarEventAttendee.department(101L, 5L)));
        when(attendees.findByEventIdIn(List.of(100L, 101L))).thenReturn(List.of(
                CalendarEventAttendee.department(100L, 5L),
                CalendarEventAttendee.department(101L, 5L), CalendarEventAttendee.employee(101L, 13L)));

        // when: 삭제
        service.delete(5L);

        // then: 100번 일정만 지우고(101번은 5번 부서만 빠진 채 남는다) 부서를 지운다
        verify(events).deleteAllByIdInBatch(List.of(100L));
        verify(departments).delete(oldDept);
    }

    // 휴가 일정까지 지우면 지난 휴가 기록이 캘린더에서 사라진다(커밋 bccb0f2 에서 고친 문제).
    // 휴가 일정을 남기는 것은 deleteDepartmentEvents 쿼리(관리자 일정 중 부서 범위만 지움)가 정하므로 DB 없이는 볼 수 없다.
    // 이 테스트는 삭제할 때 그 부서 전용 일정 삭제를 부르고 부서를 지우는지만 본다.
    @Test
    @DisplayName("부서를 지우면 그 부서 전용 일정을 함께 지운다")
    void deletingDepartmentRemovesOnlyItsEventsNotLeaveEvents() {
        // given: 하위 부서·소속 직원이 없는 부서
        when(departments.existsByParentId(5L)).thenReturn(false);
        when(employees.countByDepartmentId(5L)).thenReturn(0L);

        // when: 삭제
        service.delete(5L);

        // then: 그 부서 일정을 지우고 부서를 지운다
        verify(events).deleteDepartmentEvents(5L);
        verify(departments).delete(oldDept);
    }

    // 직원이 남은 부서를 지우면 그 직원들의 결재 경로가 끊긴다. 거부할 때는 일정도 먼저 지워 버리면 안 된다.
    @Test
    @DisplayName("직원이 남은 부서는 지우지 않고 일정도 건드리지 않는다")
    void departmentWithEmployeesIsNotDeletedNorItsEvents() {
        // given: 하위 부서는 없고 직원이 2명 남은 부서
        when(departments.existsByParentId(5L)).thenReturn(false);
        when(employees.countByDepartmentId(5L)).thenReturn(2L);

        // when & then: "소속 사용자가 있어 삭제할 수 없음"으로 거부되고, 일정·부서 삭제는 부르지 않는다
        assertThatThrownBy(() -> service.delete(5L)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_HAS_MEMBERS));
        verify(events, never()).deleteDepartmentEvents(anyLong());
        verify(departments, never()).delete(oldDept);
    }
}
