package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 일정 등록·수정·삭제 권한과 입력 검사(범위 선택지·공지는 CalendarServiceEventScopesTest).
 * 규칙: 전사 일정은 인사관리자·시스템 관리자만, 부서 일정은 지금 그 부서(하위 포함)를 맡은 팀장과 관리자만,
 * 개인 일정은 누구도 API 로 만들 수 없다. 휴가로 생긴 일정은 직접 고칠 수 없다.
 * 근거: docs/policy/policy-overview.md 11장(일정 추가·수정·삭제), BUG-L11(개인 일정 거절)·BUG-L12(수정·삭제는 지금 맡은 팀장 기준).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 일정 등록·수정·삭제 권한")
class CalendarServiceAuthorizationTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 14);
    private static final Long HR = 10L;
    private static final Long LEAD = 20L;
    private static final Long OTHER_LEAD = 21L;

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;

    private CalendarService service;

    // 저장소·알림을 모두 가짜로 둔 CalendarService(직원 저장소 없음: 등록자 이름은 비운다)
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, null, null, null, null);
    }

    /** 새 일정 등록 때의 범위 권한과 입력 검사. */
    @Nested
    @DisplayName("등록")
    class Create {

        // 전사 일정은 회사 전원에게 보이므로 관리자만 만들 수 있다(정책 11장)
        @Test
        @DisplayName("팀장은 전사 일정을 등록할 수 없다")
        void leadCannotCreateCompanyEvent() {
            // when & then: 팀장이 전사 일정을 등록하면 FORBIDDEN
            assertThatThrownBy(() -> service.create(request(CalendarEventScope.COMPANY, null), user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            // then: 저장되지 않았다
            verify(events, never()).save(any());
        }

        /** 맡은 부서 바로 그 부서뿐 아니라 하위 부서도 허용돼야 하고, 수정 권한 판단에 쓰는 만든 사람·출처가 남아야 한다. */
        @Test
        @DisplayName("팀장은 맡은 부서의 하위 부서 일정을 등록할 수 있고 만든 사람으로 남는다")
        void leadCanCreateChildDepartmentEventAndIsRecordedAsCreator() {
            // given: 팀장은 부서 2를 맡고, 하위는 3·4
            leads(LEAD, 2L, List.of(2L, 3L, 4L));

            // when: 하위 부서 3의 일정을 등록한다
            CalendarDtos.EventResponse created =
                    service.create(request(CalendarEventScope.DEPARTMENT, 3L), user(LEAD, Role.TEAM_LEAD));

            // then: 부서 3, 만든 사람은 팀장, 출처는 등록 일정으로 저장되고 응답은 수정 가능으로 표시된다
            CalendarEvent saved = savedEvent();
            assertThat(saved.getDepartmentId()).isEqualTo(3L);
            assertThat(saved.getCreatedBy()).isEqualTo(LEAD);
            assertThat(saved.getSource()).isEqualTo(CalendarEventSource.ADMIN_EVENT);
            assertThat(created.editable()).isTrue();
        }

        // 전사 일정에 부서 ID 가 남으면 부서 일정처럼 걸러질 수 있다. 화면이 색을 보내지 않을 때 기본 색도 정해져 있어야 한다
        @Test
        @DisplayName("전사 일정은 부서를 비우고 색을 주지 않으면 기본 색으로 저장한다")
        void companyEventHasNoDepartmentAndDefaultColor() {
            // when: 인사관리자가 부서 ID 5 가 섞인 전사 일정을 색 없이 등록한다
            service.create(request(CalendarEventScope.COMPANY, 5L), user(HR, Role.HR_ADMIN));

            // then: 부서 ID 는 비우고 기본 색(#4f46e5)으로 저장한다
            CalendarEvent saved = savedEvent();
            assertThat(saved.getDepartmentId()).isNull();
            assertThat(saved.getColorHex()).isEqualTo("#4f46e5");
        }

        /** 개인 일정은 저장해도 본인 표시용 employeeId 가 비어 아무에게도 안 보이는 일정이 됐다(BUG-L11). 역할과 관계없이 거절한다. */
        @Test
        @DisplayName("개인 일정은 관리자라도 API로 등록할 수 없다")
        void personalEventCannotBeCreatedViaApiEvenByAdmin() {
            for (UserPrincipal who : List.of(user(HR, Role.HR_ADMIN), user(LEAD, Role.TEAM_LEAD), user(30L, Role.EMPLOYEE))) {
                // when & then: 인사관리자·팀장·직원 누구든 개인 일정 등록은 INVALID_INPUT
                assertThatThrownBy(() -> service.create(request(CalendarEventScope.PERSONAL, null), who))
                        .isInstanceOfSatisfying(BusinessException.class,
                                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
            }
            // then: 하나도 저장되지 않았다
            verify(events, never()).save(any());
        }

        // 부서 없는 부서 일정은 아무에게도 보이지 않는다. 관리자라도 입력 오류로 막는다
        @Test
        @DisplayName("부서를 고르지 않은 부서 일정은 등록할 수 없다")
        void departmentEventRequiresDepartment() {
            // when & then: 부서 ID 없이 부서 일정을 등록하면 INVALID_INPUT
            assertThatThrownBy(() -> service.create(request(CalendarEventScope.DEPARTMENT, null), user(HR, Role.HR_ADMIN)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
            // then: 저장되지 않았다
            verify(events, never()).save(any());
        }

        // 날짜가 뒤바뀐 일정은 캘린더 기간 조회에 걸리지 않아 사라진 것처럼 보인다
        @Test
        @DisplayName("종료일이 시작일보다 빠르면 등록할 수 없다")
        void rejectsEndDateBeforeStartDate() {
            // given: 종료일이 시작일 하루 전인 전사 일정
            CalendarDtos.CreateEvent req = new CalendarDtos.CreateEvent("워크숍", DAY, DAY.minusDays(1), true,
                    CalendarEventScope.COMPANY, null, null);

            // when & then: INVALID_INPUT
            assertThatThrownBy(() -> service.create(req, user(HR, Role.HR_ADMIN)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
            // then: 저장되지 않았다
            verify(events, never()).save(any());
        }
    }

    /**
     * 기존 일정의 수정·삭제 권한. 부서 일정은 만든 사람이 아니라 지금 그 부서(하위 포함)를 맡은 팀장과 관리자 기준이다(BUG-L12).
     * 근거: docs/policy/policy-overview.md 11장(일정 수정·삭제).
     */
    @Nested
    @DisplayName("수정·삭제")
    class UpdateDelete {

        // 다른 팀장이 맡은 부서 일정을 고치면 남의 팀 공지를 바꿀 수 있게 된다
        @Test
        @DisplayName("관리자가 아니면 맡지 않은 부서의 일정은 수정할 수 없다")
        void nonAdminCannotUpdateEventOfUnledDepartment() {
            // given: 다른 팀장이 만든 부서 3의 일정, 이 팀장은 맡은 부서가 없다
            CalendarEvent othersEvent = adminEvent(1L, OTHER_LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(othersEvent));

            // when & then: 수정하면 FORBIDDEN
            assertThatThrownBy(() -> service.update(1L, request(CalendarEventScope.DEPARTMENT, 3L), user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            // then: 제목이 바뀌지 않았다
            assertThat(othersEvent.getTitle()).isEqualTo("기존 일정");
        }

        // 삭제도 수정과 같은 기준이어야 한다
        @Test
        @DisplayName("관리자가 아니면 맡지 않은 부서의 일정은 삭제할 수 없다")
        void nonAdminCannotDeleteEventOfUnledDepartment() {
            // given: 다른 팀장이 만든 부서 3의 일정, 이 팀장은 맡은 부서가 없다
            CalendarEvent othersEvent = adminEvent(1L, OTHER_LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(othersEvent));

            // when & then: 삭제하면 FORBIDDEN
            assertThatThrownBy(() -> service.delete(1L, user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            // then: 지워지지 않았다
            verify(events, never()).delete(any());
        }

        // 가장 흔한 경우(자기 부서에 자기가 만든 일정)가 막히지 않는지 본다
        @Test
        @DisplayName("부서를 맡은 팀장은 자기 일정을 삭제할 수 있다")
        void departmentLeadCanDeleteOwnEvent() {
            // given: 팀장이 만든 부서 3의 일정, 팀장은 지금도 부서 3을 맡는다
            CalendarEvent ownEvent = adminEvent(1L, LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(ownEvent));
            leads(LEAD, 3L, List.of(3L));

            // when: 삭제한다
            service.delete(1L, user(LEAD, Role.TEAM_LEAD));

            // then: 지워졌다
            verify(events).delete(ownEvent);
        }

        /** 예전에는 만든 사람이면 부서를 떠나도 고칠 수 있었다(BUG-L12). 팀장 교체·부서 이동 뒤에는 권한이 없어야 한다. */
        @Test
        @DisplayName("만든 팀장이라도 그 부서를 더 맡지 않으면 수정도 삭제도 할 수 없다")
        void creatorLeadNoLongerLeadingDepartmentCannotUpdateOrDelete() {
            // given: 이 팀장이 예전에 만든 부서 3의 일정, 지금은 맡은 부서가 없다
            CalendarEvent formerEvent = adminEvent(1L, LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(formerEvent));
            when(departments.findByLeadId(LEAD)).thenReturn(List.of());

            // when & then: 수정도 삭제도 FORBIDDEN
            assertThatThrownBy(() -> service.update(1L, request(CalendarEventScope.DEPARTMENT, 3L), user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            assertThatThrownBy(() -> service.delete(1L, user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            // then: 일정은 그대로 남아 있다
            assertThat(formerEvent.getTitle()).isEqualTo("기존 일정");
            verify(events, never()).delete(any());
        }

        // BUG-L12 의 반대쪽: 새 팀장은 전임자가 만든 일정을 이어서 관리할 수 있어야 한다
        @Test
        @DisplayName("지금 그 부서를 맡은 팀장은 남이 만든 일정도 고칠 수 있다")
        void currentLeadCanUpdateEventCreatedByOthers() {
            // given: 전임 팀장이 만든 부서 3의 일정, 지금은 이 팀장이 부서 3을 맡는다
            CalendarEvent predecessorEvent = adminEvent(1L, OTHER_LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(predecessorEvent));
            leads(LEAD, 3L, List.of(3L));
            Department team3 = new Department("제품개발팀", null, 0);
            ReflectionTestUtils.setField(team3, "id", 3L);
            when(departments.findAllById(List.of(3L))).thenReturn(List.of(team3));

            // when: 화면처럼 범위 없이 부서 3을 참석 대상으로 두고 제목을 "워크숍"으로 고친다
            service.update(1L, new CalendarDtos.CreateEvent("워크숍", DAY, DAY, true, null, null, null, null, null,
                    null, new CalendarDtos.Audience(List.of(3L), List.of()), null), user(LEAD, Role.TEAM_LEAD));

            // then: 바뀌었다
            assertThat(predecessorEvent.getTitle()).isEqualTo("워크숍");
        }

        // 상위 부서 팀장은 하위 부서 일정도 보고 고칠 수 있다(등록 기준과 같음, 정책 11장)
        @Test
        @DisplayName("상위 부서 팀장은 하위 부서 일정을 지울 수 있다")
        void parentLeadCanDeleteChildDepartmentEvent() {
            // given: 다른 사람이 만든 부서 3의 일정, 이 팀장은 상위 부서 2(하위 3·4)를 맡는다
            CalendarEvent childDeptEvent = adminEvent(1L, OTHER_LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(childDeptEvent));
            leads(LEAD, 2L, List.of(2L, 3L, 4L));

            // when: 삭제한다
            service.delete(1L, user(LEAD, Role.TEAM_LEAD));

            // then: 지워졌다
            verify(events).delete(childDeptEvent);
        }

        // 인사관리자는 맡은 부서와 관계없이 모든 등록 일정을 관리한다
        @Test
        @DisplayName("관리자는 남이 만든 일정도 삭제할 수 있다")
        void adminCanDeleteEventCreatedByOthers() {
            // given: 팀장이 만든 부서 3의 일정
            CalendarEvent leadEvent = adminEvent(1L, LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(leadEvent));

            // when: 인사관리자가 삭제한다
            service.delete(1L, user(HR, Role.HR_ADMIN));

            // then: 지워졌다
            verify(events).delete(leadEvent);
        }

        // 지금 일정을 고칠 권한과 별개로, 옮겨 갈 부서도 맡은 범위여야 한다. 2026-11-12 점검 M1 뒤로는 팀장이 범위를 보내는
        // 수정 자체가 403 이라, 맡지 않은 부서로 옮기는 길도 함께 닫혀 있는지 본다
        @Test
        @DisplayName("팀장은 자기 일정이라도 맡지 않은 부서로 옮길 수 없다")
        void leadCannotMoveOwnEventToUnledDepartment() {
            // given: 팀장이 만든 부서 3의 일정, 팀장은 부서 2(하위 3·4)를 맡는다
            CalendarEvent ownEvent = adminEvent(1L, LEAD, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(ownEvent));
            leads(LEAD, 2L, List.of(2L, 3L, 4L));

            // when & then: 맡지 않은 부서 5로 옮기면 FORBIDDEN
            assertThatThrownBy(() -> service.update(1L, request(CalendarEventScope.DEPARTMENT, 5L), user(LEAD, Role.TEAM_LEAD)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            // then: 부서는 3 그대로다
            assertThat(ownEvent.getDepartmentId()).isEqualTo(3L);
        }

        // 개인 일정 등록만 막고 수정을 열어 두면 기존 일정을 개인 일정으로 바꿔 같은 문제가 생긴다(BUG-L11)
        @Test
        @DisplayName("등록된 일정을 개인 일정으로 바꿀 수 없다")
        void cannotChangeEventToPersonal() {
            // given: 인사관리자가 만든 부서 3의 일정
            CalendarEvent deptEvent = adminEvent(1L, HR, 3L);
            when(events.findById(1L)).thenReturn(Optional.of(deptEvent));

            // when & then: 개인 일정으로 수정하면 INVALID_INPUT
            assertThatThrownBy(() -> service.update(1L, request(CalendarEventScope.PERSONAL, null), user(HR, Role.HR_ADMIN)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
            // then: 일정은 부서 일정 그대로다
            assertThat(deptEvent.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        }

        // 휴가 일정은 휴가 신청·취소로만 바뀌어야 한다. 직접 고치면 휴가 기록과 캘린더가 어긋난다
        @Test
        @DisplayName("휴가에서 만든 일정은 관리자라도 직접 수정할 수 없다")
        void leaveGeneratedEventCannotBeEditedEvenByAdmin() {
            // given: 휴가 신청에서 만들어진 일정
            CalendarEvent leaveEvent = CalendarEvent.builder().title("홍길동 - 연차").startDate(DAY).endDate(DAY)
                    .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.LEAVE_REQUEST).build();
            when(events.findById(1L)).thenReturn(Optional.of(leaveEvent));

            // when & then: 인사관리자가 수정해도 CONFLICT
            assertThatThrownBy(() -> service.update(1L, request(CalendarEventScope.COMPANY, null), user(HR, Role.HR_ADMIN)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
            // then: 제목이 그대로다
            assertThat(leaveEvent.getTitle()).isEqualTo("홍길동 - 연차");
        }

        // 다른 탭에서 지운 일정을 고치려 하면 500 이 아니라 "없는 일정"으로 안내해야 한다
        @Test
        @DisplayName("없는 일정은 수정할 수 없다")
        void cannotUpdateMissingEvent() {
            // given: ID 99 일정이 없다
            when(events.findById(99L)).thenReturn(Optional.empty());

            // when & then: CALENDAR_EVENT_NOT_FOUND
            assertThatThrownBy(() -> service.update(99L, request(CalendarEventScope.COMPANY, null), user(HR, Role.HR_ADMIN)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CALENDAR_EVENT_NOT_FOUND));
        }
    }

    // 팀장(leadId)이 부서 하나를 맡고, 그 부서의 하위(자기 포함)가 subtree 가 되게 한다
    private void leads(Long leadId, Long departmentId, List<Long> subtree) {
        Department led = new Department("제품개발팀", null, 0);
        ReflectionTestUtils.setField(led, "id", departmentId);
        when(departments.findByLeadId(leadId)).thenReturn(List.of(led));
        when(departments.findSubtreeIds(departmentId)).thenReturn(subtree);
    }

    // 저장소에 넘긴 일정을 꺼낸다(한 번 저장됐어야 한다)
    private CalendarEvent savedEvent() {
        ArgumentCaptor<CalendarEvent> captor = ArgumentCaptor.forClass(CalendarEvent.class);
        verify(events).save(captor.capture());
        return captor.getValue();
    }

    // 2026-10-14 하루짜리 "워크숍" 등록·수정 요청(색 없음)
    private static CalendarDtos.CreateEvent request(CalendarEventScope scope, Long departmentId) {
        return new CalendarDtos.CreateEvent("워크숍", DAY, DAY, true, scope, departmentId, null);
    }

    // 이미 저장된 부서 일정 "기존 일정"(만든 사람·부서 지정)
    private static CalendarEvent adminEvent(Long id, Long createdBy, Long departmentId) {
        CalendarEvent e = CalendarEvent.builder().title("기존 일정").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.DEPARTMENT).source(CalendarEventSource.ADMIN_EVENT)
                .departmentId(departmentId).createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 주어진 역할의 로그인 사용자(부서 없음)
    private static UserPrincipal user(Long id, Role role) {
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1)).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return UserPrincipal.from(e);
    }
}
