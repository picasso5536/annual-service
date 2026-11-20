package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.notification.AnnouncementMessenger.EventView;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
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
 * 캘린더 일정 등록 범위(전체·부서) 선택지와 저장 시 범위 검사, 일정 변경 공지를 검증한다.
 * 규칙: 인사관리자·시스템 관리자는 전체 일정과 모든 부서, 팀장은 맡은 부서(하위 포함)만. 선택지는 부서 관리 트리 순서다.
 * 근거: docs/policy/policy-overview.md 11장(일정 추가·수정·삭제), CalendarService#eventScopes·authorizeScope.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 일정 등록 범위")
class CalendarServiceEventScopesTest {

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;

    private CalendarService service;

    // 트리: 제품개발팀(정렬 0) ─ 서비스파트·플랫폼파트(정렬 0), 경영지원팀(정렬 1)
    private Department product;
    private Department service2;
    private Department platform;
    private Department support;

    // 위 트리의 부서 네 개를 만들고, 저장소가 트리 순서가 아닌 정렬순서·이름순 목록을 돌려주게 한다
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, null, null, null, null);
        product = department(2L, "제품개발팀", null, 0);
        platform = department(3L, "플랫폼파트", product, 0);
        service2 = department(4L, "서비스파트", product, 0);
        support = department(5L, "경영지원팀", null, 1);
        // 저장소는 정렬순서·이름순의 평평한 목록을 준다(저장 검사 테스트는 목록을 쓰지 않아 lenient)
        lenient().when(departments.findAllByOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(service2, product, platform, support));
    }

    /**
     * 저장소 목록(서비스파트가 먼저)을 그대로 쓰면 하위 부서가 상위보다 먼저 나온다.
     * 부서 관리 화면과 같이 상위 다음 하위 순서로 다시 세우는지, 관리자는 맡은 부서를 조회하지 않는지 본다.
     */
    @Test
    @DisplayName("관리자는 전체 일정과 모든 부서를 부서 관리 트리 순서로 받는다")
    void adminGetsCompanyScopeAndAllDepartmentsInTreeOrder() {
        // when: 인사관리자가 범위 선택지를 받는다
        List<CalendarDtos.EventScopeOption> options = service.eventScopes(user(10L, Role.HR_ADMIN));

        // then: 전체 일정이 맨 앞, 이어서 제품개발팀 → 서비스파트 → 플랫폼파트 → 경영지원팀(트리 깊이 우선)
        assertThat(options)
                .extracting(CalendarDtos.EventScopeOption::scope, CalendarDtos.EventScopeOption::departmentId,
                        CalendarDtos.EventScopeOption::label)
                .containsExactly(
                        tuple(CalendarEventScope.COMPANY, null, "전체 일정"),
                        tuple(CalendarEventScope.DEPARTMENT, 2L, "제품개발팀 일정"),
                        tuple(CalendarEventScope.DEPARTMENT, 4L, "서비스파트 일정"),
                        tuple(CalendarEventScope.DEPARTMENT, 3L, "플랫폼파트 일정"),
                        tuple(CalendarEventScope.DEPARTMENT, 5L, "경영지원팀 일정"));
        // then: 관리자는 모든 부서를 받으므로 맡은 부서를 찾지 않는다
        verify(departments, never()).findByLeadId(any());
    }

    // 시스템 관리자(admin 계정)는 결재·일정에서 인사관리자처럼 동작해야 한다(CLAUDE.md 역할 규칙)
    @Test
    @DisplayName("시스템 관리자도 관리자와 같은 목록을 받는다")
    void systemAdminGetsSameListAsAdmin() {
        // when: 시스템 관리자가 범위 선택지를 받는다
        List<CalendarDtos.EventScopeOption> options = service.eventScopes(user(1L, Role.SYSTEM_ADMIN));

        // then: 전체 일정 + 부서 네 개, 맨 앞은 전체 일정
        assertThat(options).hasSize(5);
        assertThat(options.get(0).scope()).isEqualTo(CalendarEventScope.COMPANY);
    }

    /** 팀장은 전체 일정을 만들 수 없고, 맡은 부서의 하위 부서까지만 고를 수 있다. 맡지 않은 경영지원팀은 빠져야 한다. */
    @Test
    @DisplayName("팀장은 전체 일정 없이 맡은 부서와 그 하위 부서만 받는다")
    void leadGetsOnlyLedDepartmentsAndChildrenWithoutCompanyScope() {
        // given: 팀장(20)은 제품개발팀을 맡고, 그 하위는 플랫폼파트·서비스파트
        when(departments.findByLeadId(20L)).thenReturn(List.of(product));
        when(departments.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L, 4L));

        // when: 팀장이 범위 선택지를 받는다
        List<CalendarDtos.EventScopeOption> options = service.eventScopes(user(20L, Role.TEAM_LEAD));

        // then: 제품개발팀과 하위 두 부서만 트리 순서로, 전체 일정은 없다
        assertThat(options)
                .extracting(CalendarDtos.EventScopeOption::departmentId, CalendarDtos.EventScopeOption::label)
                .containsExactly(tuple(2L, "제품개발팀 일정"), tuple(4L, "서비스파트 일정"), tuple(3L, "플랫폼파트 일정"));
        assertThat(options).allMatch(o -> o.scope() == CalendarEventScope.DEPARTMENT);
    }

    // 팀장 역할이지만 아직 부서를 맡지 않은 경우: 전체 일정이 끼어들거나 오류가 나면 안 된다
    @Test
    @DisplayName("맡은 부서가 없는 팀장은 빈 목록을 받는다")
    void leadWithoutDepartmentsGetsEmptyList() {
        // given: 팀장(21)이 맡은 부서가 없다
        when(departments.findByLeadId(21L)).thenReturn(List.of());

        // when & then: 선택지가 비어 있다
        assertThat(service.eventScopes(user(21L, Role.TEAM_LEAD))).isEmpty();
    }

    /** 화면 선택지만 막으면 API 를 직접 불러 우회할 수 있다. 저장 때도 같은 기준으로 다시 검사해야 한다. */
    @Test
    @DisplayName("팀장이 맡지 않은 부서로 일정을 저장하면 거부된다")
    void rejectsLeadSavingEventToUnledDepartment() {
        // given: 팀장(20)은 제품개발팀(하위 포함)만 맡는다
        when(departments.findByLeadId(20L)).thenReturn(List.of(product));
        when(departments.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L, 4L));

        // when & then: 맡지 않은 경영지원팀(5) 일정 등록은 FORBIDDEN
        assertThatThrownBy(() -> service.create(event(CalendarEventScope.DEPARTMENT, 5L), user(20L, Role.TEAM_LEAD)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        // then: 저장되지 않았다
        verify(events, never()).save(any());
    }

    /** 부서 없는 부서 일정은 누구에게도 보이지 않는 일정이 된다. 입력 오류로 막고, 기존 일정을 읽기도 전에 끝나야 한다. */
    @Test
    @DisplayName("부서를 고르지 않은 부서 일정은 수정할 수 없다")
    void departmentEventWithoutDepartmentCannotBeSaved() {
        // when & then: 관리자라도 부서 ID 없이 부서 일정으로 바꾸면 INVALID_INPUT
        assertThatThrownBy(() -> service.update(1L, event(CalendarEventScope.DEPARTMENT, null), user(10L, Role.HR_ADMIN)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        // then: 일정 조회까지 가지 않았다
        verify(events, never()).findById(any());
    }

    /**
     * 일정이 바뀌면 그 일정을 보는 사람에게 알림·메일이 간다. 변경 공지는 바뀌기 전 내용도 함께 보내야
     * "무엇이 무엇으로 바뀌었는지" 쓸 수 있다. 근거: docs/policy/policy-overview.md 11장(부서 일정 알림).
     */
    @Test
    @DisplayName("일정을 추가 변경 삭제하면 변경 전후 내용으로 공지한다")
    void announcesBeforeAndAfterOnCreateUpdateDelete() {
        // given: 저장된 전체 일정 "워크숍"(2026-10-14), 인사관리자로 처리
        LocalDate day = LocalDate.of(2026, 10, 14);
        CalendarEvent saved = CalendarEvent.builder().title("워크숍").startDate(day).endDate(day)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.ADMIN_EVENT).createdBy(10L).build();
        when(events.findById(1L)).thenReturn(Optional.of(saved));
        UserPrincipal hr = user(10L, Role.HR_ADMIN);

        // when: 전체 일정을 추가하고, 저장된 일정을 경영지원팀 일정으로 바꾼 뒤 지운다
        service.create(event(CalendarEventScope.COMPANY, null), hr);
        service.update(1L, event(CalendarEventScope.DEPARTMENT, 5L), hr);
        service.delete(1L, hr);

        // then: 추가는 새 내용만, 변경은 새 내용(경영지원팀)과 이전 내용(전체), 삭제는 지운 내용으로 공지한다
        EventView company = new EventView("워크숍", day, day, CalendarEventScope.COMPANY, null);
        EventView support = new EventView("워크숍", day, day, CalendarEventScope.DEPARTMENT, 5L);
        verify(announcements).event(Change.CREATED, company, null, 10L);
        verify(announcements).event(Change.UPDATED, support, company, 10L);
        verify(announcements).event(Change.DELETED, support, null, 10L);
    }

    // 2026-10-14 하루짜리 "워크숍" 등록 요청(범위·부서만 바꿔 쓴다)
    private CalendarDtos.CreateEvent event(CalendarEventScope scope, Long departmentId) {
        LocalDate day = LocalDate.of(2026, 10, 14);
        return new CalendarDtos.CreateEvent("워크숍", day, day, true, scope, departmentId, null);
    }

    // ID 를 정해 둔 부서(상위 부서·정렬순서 지정)
    private Department department(Long id, String name, Department parent, int sortOrder) {
        Department d = new Department(name, parent, sortOrder);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 주어진 역할의 로그인 사용자(부서 없음, 시스템 관리자면 시스템 계정)
    private UserPrincipal user(Long id, Role role) {
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1))
                .systemAccount(role == Role.SYSTEM_ADMIN).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return UserPrincipal.from(e);
    }
}
