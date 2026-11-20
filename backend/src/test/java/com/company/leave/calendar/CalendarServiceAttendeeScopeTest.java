package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveTypeRepository;
import java.math.BigDecimal;
import com.company.leave.calendar.domain.CalendarEventAttendee;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 범위 없는 일정(2026-10-26 화면): 범위 칸을 없애고 참석 대상이 캘린더에 보이는 사람·알림 받는 사람을 정한다.
 * 규칙: 참석 대상이 있으면 참석 대상(팀은 하위 포함)·만든 사람·인사관리자 이상에게만 보이고, 없으면 전체 일정.
 * 전체 일정(비우기)은 인사관리자 이상만, 팀장은 맡은 팀(하위 포함)의 팀·사람만 고른다. 색은 같은 기간 다른 일정이 덜 쓴 색.
 * 범위를 보내는 예전 요청은 예전 규칙 그대로다(CalendarServiceEventScopesTest·CalendarServiceVisibilityTest).
 * 다만 예전 요청이어도 참석 대상을 함께 보내면 그 참석 대상은 같은 "맡은 팀만" 규칙으로 검사한다(등록·수정 모두).
 * 안내(notice) 없이 보내도 참석 대상이 있으면 알림은 참석 대상에게만 간다(전체 알림·자동 메일 없음).
 * 범위를 보내는 예전 형식의 수정은 인사관리자 이상만 쓸 수 있다(팀장은 403).
 *
 * <p>규칙 출처: 2026-11-12 점검 M1(팀장이 예전 형식 수정으로 전체 알림을 보냄),2026-10-26 사용자 결정(범위 없애기, 색 자동, 개인 탭에 참석 일정, 팀장은 맡은 팀 사람만),
 * docs/decisions/2026-10-26-event-attendee-visibility.md "저장 방식", 2026-10-28 보안 점검 M1(예전 형식 요청이 참석 대상
 * 검사를 건너뜀), 2026-11-10 점검 M1(안내 없는 참석 대상 일정이 전체 알림으로 나감).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("범위 없는 일정: 참석 대상이 보이는 사람을 정한다")
class CalendarServiceAttendeeScopeTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 5);

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventAttendeeRepository attendees;

    private CalendarService service;
    private final Department headOffice = department(1L, "본사", null);
    private final Department devTeam = department(3L, "개발팀", headOffice);
    private final Department salesTeam = department(4L, "영업팀", headOffice);
    private final Employee kimDev = employee(21L, "김개발", devTeam);
    private final Employee parkSales = employee(22L, "박영업", salesTeam);
    private final UserPrincipal hr = user(10L, Role.HR_ADMIN);
    private final UserPrincipal devLead = user(30L, Role.TEAM_LEAD);

    // 공통 준비: 저장하면 일정 ID 1, 개발팀장은 개발팀(3)만 맡는다
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees,
                attendees, null, null);
        lenient().when(events.save(any(CalendarEvent.class))).thenAnswer(inv -> {
            CalendarEvent e = inv.getArgument(0);
            ReflectionTestUtils.setField(e, "id", 1L);
            return e;
        });
        lenient().when(departments.findByLeadId(30L)).thenReturn(List.of(devTeam));
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(employees.findAllById(List.of(21L))).thenReturn(List.of(kimDev));
        lenient().when(employees.findAllById(List.of(22L))).thenReturn(List.of(parkSales));
        lenient().when(attendees.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
    }

    // 범위를 보내지 않으면 "전체"로 저장하고 부서는 비운다. 보이는 사람은 참석 대상이 정한다.
    @Test
    @DisplayName("범위 없이 저장하면 전체로 두고 참석 대상을 남긴다")
    void savingWithoutScopeMakesItCompanyWideAndKeepsAttendees() {
        // given: 같은 날 다른 일정 없음
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 인사관리자가 김개발 참석으로 저장
        service.create(event(person(21L)), hr);

        // then: 전체 범위·부서 없음, 참석 대상 한 줄
        CalendarEvent saved = savedEvent();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.COMPANY);
        assertThat(saved.getDepartmentId()).isNull();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CalendarEventAttendee>> rows = ArgumentCaptor.forClass(List.class);
        verify(attendees).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(CalendarEventAttendee::getEmployeeId).containsExactly(21L);
    }

    // 색상 칸을 없앴으므로 같은 기간 일정끼리 색이 겹치지 않게 서버가 고른다.
    @Test
    @DisplayName("색은 같은 기간 다른 일정이 덜 쓴 색으로 고른다")
    void picksColorLeastUsedByOtherEventsInSamePeriod() {
        // given: 같은 날 첫째 색 일정이 이미 있다(대문자로 저장돼 있어도 같은 색)
        CalendarEvent existing = registeredEvent(2L, 10L);
        ReflectionTestUtils.setField(existing, "colorHex", CalendarService.EVENT_COLORS.get(0).toUpperCase());
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(existing));

        // when: 색 없이 저장
        service.create(event(person(21L)), hr);

        // then: 둘째 색
        assertThat(savedEvent().getColorHex()).isEqualTo(CalendarService.EVENT_COLORS.get(1));
    }

    // 2026-10-27 사용자 요청: 일정 색이 휴가 종류 색과 겹치면 휴가 막대로 헷갈린다. 종류 색과 비슷한 후보는 건너뛴다.
    @Test
    @DisplayName("자동 색은 사용 중인 휴가 종류 색과 비슷한 색을 건너뛴다")
    void autoColorSkipsColorsSimilarToLeaveTypeColors() {
        // given: 사용 중인 휴가 종류가 첫째 후보와 같은 색(후보 목록이 바뀌어도 따라가게 목록에서 가져온다)
        LeaveTypeRepository types = org.mockito.Mockito.mock(LeaveTypeRepository.class);
        LeaveType similarType = new LeaveType("TEAL", "청록 휴가", BigDecimal.ONE, true, false, true,
                CalendarService.EVENT_COLORS.get(0), 9);
        when(types.findByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(similarType));
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees,
                attendees, types, null);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 같은 날 다른 일정 없이 색 없이 저장
        service.create(event(person(21L)), hr);

        // then: 첫째 후보는 건너뛰고 둘째 후보
        assertThat(savedEvent().getColorHex()).isEqualTo(CalendarService.EVENT_COLORS.get(1));
    }

    // 기본 휴가 종류 색(파랑·초록·청록·하늘·주황·빨강·보라)과 후보 색이 모두 충분히 떨어져 있어야 기본 설치에서 하나도 빠지지 않는다
    // (2026-10-28 연차 색을 로고 파랑 #20529c 로 바꿔 후보 셋을 바꿨다).
    @Test
    @DisplayName("일정 색 후보는 기본 휴가 종류 색과 모두 멀다")
    void eventColorCandidatesAreFarFromDefaultLeaveTypeColors() {
        // given: 기본 휴가 종류 색
        List<String> defaultTypeColors = List.of("#20529c", "#22c55e", "#06b6d4", "#0ea5e9", "#f59e0b", "#ef4444", "#8b5cf6");

        // when & then: 모든 후보가 모든 종류 색과 기준 거리 이상
        for (String c : CalendarService.EVENT_COLORS) {
            for (String t : defaultTypeColors) {
                assertThat(CalendarService.colorDistance(c, t)).as(c + " vs " + t)
                        .isGreaterThanOrEqualTo(CalendarService.MIN_COLOR_DISTANCE);
            }
        }
    }

    // 수정할 때 색을 보내지 않으면 원래 색 그대로다(다른 일정이 생겼다고 색이 바뀌면 헷갈린다).
    @Test
    @DisplayName("수정할 때 색을 비우면 그대로 둔다")
    void updateWithBlankColorKeepsColor() {
        // given: 인사관리자가 만든 초록 일정
        CalendarEvent existing = registeredEvent(1L, 10L);
        ReflectionTestUtils.setField(existing, "colorHex", "#059669");
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 색을 비운 채 다시 저장
        service.update(1L, event(person(21L)), hr);

        // then: 초록 그대로
        assertThat(existing.getColorHex()).isEqualTo("#059669");
    }

    // 전체 일정(참석 대상 비우기)은 전 직원 알림이 가므로 인사관리자 이상만(2026-10-26 사용자 결정).
    @Test
    @DisplayName("팀장은 참석 대상을 비워 전체 일정을 만들 수 없다")
    void teamLeadCannotCreateCompanyWideEventWithoutAttendees() {
        // when & then: 참석 대상 없이 저장하면 403, 저장 안 함
        assertThatThrownBy(() -> service.create(event(CalendarDtos.Audience.EMPTY), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verify(events, never()).save(any());
    }

    // 팀장은 맡은 팀(하위 포함) 사람만 부를 수 있다(2026-10-26 사용자 결정 "맡은 팀 사람만").
    @Test
    @DisplayName("팀장은 맡은 팀 밖 사람을 참석 대상으로 고를 수 없다")
    void teamLeadCannotPickAttendeeOutsideLedTeams() {
        // when & then: 개발팀장이 영업팀 박영업을 넣으면 403
        assertThatThrownBy(() -> service.create(event(person(22L)), devLead))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("맡은 팀");
        verify(events, never()).save(any());
    }

    // 맡은 팀 사람만 고르면 저장된다(팀장도 범위 없이 일정을 만든다).
    @Test
    @DisplayName("팀장은 맡은 팀 사람으로 일정을 만든다")
    void teamLeadCreatesEventWithLedTeamMembers() {
        // given: 같은 날 다른 일정 없음
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 개발팀장이 김개발 참석으로 저장
        service.create(event(person(21L)), devLead);

        // then: 저장됨
        assertThat(savedEvent().getCreatedBy()).isEqualTo(30L);
    }

    // 참석 대상이 있는 일정은 참석 대상이 아닌 직원에게 보이면 안 된다(범위 대신 참석 대상).
    @Test
    @DisplayName("참석 대상이 아닌 직원에게는 보이지 않는다")
    void hiddenFromEmployeesWhoAreNotAttendees() {
        // given: 김개발만 참석하는 일정, 박영업이 캘린더를 연다
        stubCalendar(registeredEvent(1L, 10L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(22L)).thenReturn(Optional.of(parkSales));

        // when: 박영업의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(22L, Role.EMPLOYEE));

        // then: 보이지 않음
        assertThat(result).isEmpty();
    }

    // 참석 대상 본인에게는 보이고 "개인" 탭에 들어가도록 attending 이 켜진다(1명만 고른 일정도 같다).
    @Test
    @DisplayName("참석 대상 본인에게는 보이고 참석으로 표시된다")
    void visibleToAttendeeAndMarkedAttending() {
        // given: 김개발만 참석하는 일정
        stubCalendar(registeredEvent(1L, 10L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(21L)).thenReturn(Optional.of(kimDev));

        // when: 김개발의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(21L, Role.EMPLOYEE));

        // then: 보이고 참석 표시, 부서 탭용 부서는 김개발의 개발팀
        assertThat(result).singleElement().satisfies(e -> {
            assertThat(e.attending()).isTrue();
            assertThat(e.attendeeDepartmentIds()).containsExactly(3L);
        });
    }

    // 팀 참석 대상은 하위 팀까지라 상위 부서(본사)를 고르면 개발팀 사람도 참석 대상이다.
    @Test
    @DisplayName("상위 부서가 참석 팀이면 하위 팀 직원도 참석 대상이다")
    void childTeamMembersAttendWhenParentDepartmentIsAttendee() {
        // given: 본사 팀 참석 일정, 김개발(개발팀 ⊂ 본사)이 연다
        stubCalendar(registeredEvent(1L, 10L), CalendarEventAttendee.department(1L, 1L));
        when(employees.findById(21L)).thenReturn(Optional.of(kimDev));

        // when: 김개발의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(21L, Role.EMPLOYEE));

        // then: 보이고 참석 표시
        assertThat(result).singleElement().satisfies(e -> assertThat(e.attending()).isTrue());
    }

    // 만든 사람은 자기를 참석 대상에 넣지 않아도 자기 일정을 보고 고칠 수 있어야 한다.
    @Test
    @DisplayName("만든 사람은 참석 대상이 아니어도 본다")
    void creatorSeesEventEvenIfNotAttendee() {
        // given: 개발팀장이 만들고 김개발만 참석
        stubCalendar(registeredEvent(1L, 30L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(30L)).thenReturn(Optional.empty());

        // when: 개발팀장의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, devLead);

        // then: 보이고 고칠 수 있지만 참석 표시는 없음(개인 탭에는 안 나옴)
        assertThat(result).singleElement().satisfies(e -> {
            assertThat(e.editable()).isTrue();
            assertThat(e.attending()).isFalse();
        });
    }

    // 참석 대상이 없는 일정은 전체 일정이라 누구에게나 보인다(참석 표시는 없다).
    @Test
    @DisplayName("참석 대상이 없으면 모두에게 보인다")
    void visibleToEveryoneWithoutAttendees() {
        // given: 참석 대상 없는 일정
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(registeredEvent(1L, 10L)));
        when(attendees.findByEventIdIn(List.of(1L))).thenReturn(List.of());

        // when: 박영업의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(22L, Role.EMPLOYEE));

        // then: 보이고 참석 표시 없음
        assertThat(result).singleElement().satisfies(e -> assertThat(e.attending()).isFalse());
    }

    // 고르기 창은 팀장에게 맡은 팀만 보여 줘야 저장 때 403 을 만나지 않는다.
    @Test
    @DisplayName("선택지는 팀장에게 맡은 팀만 고를 수 있다고 알려 준다")
    void optionsTellTeamLeadOnlyLedTeamsArePickable() {
        // given: 부서 목록·재직자는 비어 있어도 된다
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of());

        // when: 팀장과 인사관리자의 선택지
        CalendarDtos.AudienceOptions forLead = service.audienceOptions(devLead);
        CalendarDtos.AudienceOptions forHr = service.audienceOptions(hr);

        // then: 팀장은 개발팀(3)만, 인사관리자는 제한 없음
        assertThat(forLead.attendeeDepartmentIds()).containsExactly(3L);
        assertThat(forHr.attendeeDepartmentIds()).isNull();
    }

    // 2026-10-28 보안 점검 M1: 예전 형식은 범위만 검사해서, 맡은 부서 범위로 최상위 부서를 참석 대상에 넣으면
    // 전 직원에게 보이는 일정과 전 직원 앱 알림이 생겼다.
    @Test
    @DisplayName("팀장이 예전 형식으로 맡지 않은 부서를 참석 대상에 넣어 등록하면 막는다")
    void blocksTeamLeadLegacyCreateWithUnledDepartment() {
        // when & then: 개발팀장이 개발팀 범위 + 본사(최상위) 참석으로 등록하면 403
        assertThatThrownBy(() -> service.create(legacyEvent(3L, team(1L)), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정·참석 대상 저장도, 알림도 없다
        verify(events, never()).save(any());
        verify(attendees, never()).saveAll(anyList());
        verifyNoInteractions(announcements);
    }

    // 2026-10-28 보안 점검 M1: 수정(PUT)도 같은 구조라 이미 있는 부서 일정의 참석 대상을 최상위로 바꿀 수 있었다.
    @Test
    @DisplayName("팀장이 예전 형식으로 맡지 않은 부서를 참석 대상에 넣어 수정하면 막는다")
    void blocksTeamLeadLegacyUpdateWithUnledDepartment() {
        // given: 개발팀장이 고칠 수 있는 개발팀 일정
        CalendarEvent existing = departmentEvent(1L, 3L, 30L);
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when & then: 개발팀 범위 그대로, 참석 대상만 본사(최상위)로 바꾸면 403
        assertThatThrownBy(() -> service.update(1L, legacyEvent(3L, team(1L)), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정 내용·참석 대상 그대로, 알림 없음
        assertThat(existing.getTitle()).isEqualTo("분기 회의");
        verify(attendees, never()).deleteByEventId(any());
        verify(attendees, never()).saveAll(anyList());
        verifyNoInteractions(announcements);
    }

    // 2026-10-28 보안 점검 M1 수정이 정상 요청까지 막지 않는지: 맡은 팀 안의 참석 대상은 예전 형식이어도 된다.
    @Test
    @DisplayName("팀장이 예전 형식으로 맡은 팀을 참석 대상에 넣으면 등록된다")
    void teamLeadLegacyCreateWithLedTeamSucceeds() {
        // given: 개발팀이 있는 팀이다
        when(departments.findAllById(List.of(3L))).thenReturn(List.of(devTeam));

        // when: 개발팀장이 개발팀 범위 + 개발팀 참석으로 등록
        service.create(legacyEvent(3L, team(3L)), devLead);

        // then: 개발팀 부서 일정으로 저장되고 참석 대상도 개발팀
        CalendarEvent saved = savedEvent();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(saved.getDepartmentId()).isEqualTo(3L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CalendarEventAttendee>> rows = ArgumentCaptor.forClass(List.class);
        verify(attendees).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(CalendarEventAttendee::getDepartmentId).containsExactly(3L);
    }

    // 2026-10-28 보안 점검 M1 수정은 참석 대상이 있을 때만 검사한다. 참석 대상을 보내지 않는 예전 요청은 범위 규칙만 본다
    // (빈 참석 대상을 "전체 일정"으로 보는 새 형식 규칙이 예전 요청에 번지면 팀장의 부서 일정이 막힌다).
    @Test
    @DisplayName("팀장이 예전 형식으로 참석 대상 없이 등록하면 예전처럼 된다")
    void teamLeadLegacyCreateWithoutAttendeesWorksAsBefore() {
        // when: 개발팀장이 개발팀 범위로, 참석 대상 없이 등록
        service.create(legacyEvent(3L, null), devLead);

        // then: 개발팀 부서 일정으로 저장, 참석 대상 저장 없음, 범위 알림(예전 방식)
        CalendarEvent saved = savedEvent();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(saved.getDepartmentId()).isEqualTo(3L);
        verify(attendees, never()).saveAll(anyList());
        verify(announcements).event(any(), any(), any(), any());
    }

    // 위와 같은 경계: 참석 대상을 빈 목록으로 보내도 예전 형식이면 막지 않는다.
    @Test
    @DisplayName("팀장이 예전 형식으로 빈 참석 대상을 보내도 예전처럼 된다")
    void teamLeadLegacyCreateWithEmptyAttendeesWorksAsBefore() {
        // when: 개발팀장이 개발팀 범위 + 빈 참석 대상으로 등록
        service.create(legacyEvent(3L, CalendarDtos.Audience.EMPTY), devLead);

        // then: 개발팀 부서 일정으로 저장
        CalendarEvent saved = savedEvent();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(saved.getDepartmentId()).isEqualTo(3L);
    }

    // --- 안내(notice) 없이 보낸 참석 대상 일정(2026-11-10 점검 M1) ---

    // 범위 없는 일정은 "전체"로 저장된다. 예전에는 notice 를 빼면 범위(전체)로 알림·자동 메일이 나가, 팀장이 API 로
    // 팀원 한 명 참석 일정을 만들어 재직자 전원에게 알릴 수 있었다. 참석 대상이 있으면 참석 대상에게만 알린다.
    @Test
    @DisplayName("팀장이 안내 없이 참석 대상 일정을 등록하면 참석 대상에게만 알리고 전체 알림·자동 메일은 없다")
    void teamLeadCreateWithoutNoticeNotifiesOnlyAttendees() {
        // given: 김개발(개발팀) 한 명이 참석 대상
        when(announcements.resolve(List.of(), List.of(21L))).thenReturn(List.of(kimDev));

        // when: 개발팀장이 범위·안내 없이 김개발 참석 일정을 등록
        service.create(eventWithoutNotice(person(21L)), devLead);

        // then: 김개발에게만 추가 알림, 범위 전체 알림·자동 메일(event)은 없다
        verify(announcements).eventNotifications(eq(Change.CREATED), any(), eq(null), eq(List.of(kimDev)), eq(30L));
        verify(announcements, never()).event(any(), any(), any(), any());
    }

    // 삭제도 같은 길이다. 안내 없이 지워도 지우기 전 참석 대상에게만 알린다.
    @Test
    @DisplayName("안내 없이 참석 대상 일정을 지우면 참석 대상에게만 알린다")
    void deleteWithoutNoticeNotifiesOnlyAttendees() {
        // given: 개발팀장이 만든 김개발 참석 일정
        when(events.findById(1L)).thenReturn(Optional.of(registeredEvent(1L, 30L)));
        when(attendees.findByEventIdOrderByIdAsc(1L)).thenReturn(List.of(CalendarEventAttendee.employee(1L, 21L)));
        when(announcements.resolve(List.of(), List.of(21L))).thenReturn(List.of(kimDev));

        // when: 안내 없이 삭제
        service.delete(1L, devLead);

        // then: 김개발에게만 삭제 알림, 범위 전체 알림은 없다
        verify(announcements).eventNotifications(eq(Change.DELETED), any(), eq(null), eq(List.of(kimDev)), eq(30L));
        verify(announcements, never()).event(any(), any(), any(), any());
    }

    // 참석 대상이 정해졌는데 받을 사람이 없을 때(퇴사자뿐 등) 범위(전체)로 넓혀 보내면 같은 빈틈이 다시 생긴다.
    @Test
    @DisplayName("참석 대상 중 받을 사람이 없으면 범위로 넓히지 않고 알리지 않는다")
    void attendeesWithNoRecipientsAreNotWidenedToScope() {
        // given: 참석 대상 김개발이 알림 받을 사람으로 풀리지 않는다(퇴사 등)
        when(announcements.resolve(List.of(), List.of(21L))).thenReturn(List.of());

        // when: 개발팀장이 안내 없이 김개발 참석 일정을 등록
        service.create(eventWithoutNotice(person(21L)), devLead);

        // then: 알림도 자동 메일도 없다
        verify(announcements, never()).eventNotifications(any(), any(), any(), any(), any());
        verify(announcements, never()).event(any(), any(), any(), any());
    }

    // --- 범위(scope)를 보내는 수정은 인사관리자 이상만(2026-11-12 점검 M1) ---

    // 참석 대상이 있는 일정은 "전체"로 저장된다. 팀장이 이 일정을 맡은 부서 범위 + 빈 참석 대상으로 고치면
    // 범위·참석 대상 검사를 모두 지나고, 알림이 바뀌기 전 범위(전체)로 나가 재직자 전원이 알림·메일을 받았다.
    @Test
    @DisplayName("팀장이 범위를 보내 일정을 수정하면 막고 알림을 보내지 않는다")
    void teamLeadLegacyUpdateIsRejectedWithoutNotification() {
        // given: 개발팀장이 만든 김개발 참석 일정(전체 범위로 저장됨)
        CalendarEvent existing = registeredEvent(1L, 30L);
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when & then: 개발팀 범위 + 빈 참석 대상으로 고치면 403
        assertThatThrownBy(() -> service.update(1L, legacyEvent(3L, CalendarDtos.Audience.EMPTY), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 범위·제목 그대로, 참석 대상도 지우지 않았고 알림·메일은 없다
        assertThat(existing.getScope()).isEqualTo(CalendarEventScope.COMPANY);
        assertThat(existing.getTitle()).isEqualTo("분기 회의");
        verify(attendees, never()).deleteByEventId(any());
        verifyNoInteractions(announcements);
    }

    // 막는 것은 팀장의 예전 요청뿐이다. 인사관리자는 범위를 정할 권한이 있으므로 예전 요청도 그대로 받는다.
    @Test
    @DisplayName("인사관리자는 범위를 보내 일정을 수정할 수 있다")
    void hrAdminLegacyUpdateStillWorks() {
        // given: 인사관리자가 만든 전체 일정
        CalendarEvent existing = registeredEvent(1L, 10L);
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 개발팀 범위, 참석 대상 없이 "팀 회의"로 고친다
        service.update(1L, legacyEvent(3L, CalendarDtos.Audience.EMPTY), hr);

        // then: 개발팀 부서 일정으로 바뀌고, 예전 방식대로 범위(전·후)에 변경 알림
        assertThat(existing.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(existing.getDepartmentId()).isEqualTo(3L);
        assertThat(existing.getTitle()).isEqualTo("팀 회의");
        verify(announcements).event(eq(Change.UPDATED), any(), any(), eq(10L));
    }

    // --- helpers ---

    // 2026-11-05 범위(부서)를 보내는 예전 형식 "팀 회의"(안내 없음)
    private static CalendarDtos.CreateEvent legacyEvent(Long departmentId, CalendarDtos.Audience who) {
        return new CalendarDtos.CreateEvent("팀 회의", DAY, DAY, true, CalendarEventScope.DEPARTMENT, departmentId,
                null, null, null, null, who, null);
    }

    private static CalendarDtos.Audience team(Long id) {
        return new CalendarDtos.Audience(List.of(id), List.of());
    }

    // 부서 범위 등록 일정(2026-11-05)
    private static CalendarEvent departmentEvent(Long id, Long departmentId, Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY).allDay(true)
                .scope(CalendarEventScope.DEPARTMENT).departmentId(departmentId)
                .source(CalendarEventSource.ADMIN_EVENT).colorHex("#4f46e5").createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 2026-11-05 범위 없는 "분기 회의"(색 없음)
    private static CalendarDtos.CreateEvent event(CalendarDtos.Audience who) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, null, null, null,
                null, null, null, who, CalendarDtos.EventNotice.withoutMail());
    }

    // 2026-11-10 범위·안내 없이 API 로 보낸 "분기 회의"(화면은 늘 안내를 보낸다)
    private static CalendarDtos.CreateEvent eventWithoutNotice(CalendarDtos.Audience who) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, null, null, null,
                null, null, null, who, null);
    }

    private static CalendarDtos.Audience person(Long id) {
        return new CalendarDtos.Audience(List.of(), List.of(id));
    }

    // 기간 조회에 일정 하나와 그 참석 대상을 준다
    private void stubCalendar(CalendarEvent event, CalendarEventAttendee... rows) {
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(event));
        when(attendees.findByEventIdIn(List.of(event.getId()))).thenReturn(List.of(rows));
    }

    private CalendarEvent savedEvent() {
        ArgumentCaptor<CalendarEvent> captor = ArgumentCaptor.forClass(CalendarEvent.class);
        verify(events).save(captor.capture());
        return captor.getValue();
    }

    // 전체 범위 등록 일정(2026-11-05)
    private static CalendarEvent registeredEvent(Long id, Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY).allDay(true)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.ADMIN_EVENT).colorHex("#4f46e5")
                .createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Employee employee(Long id, String name, Department department) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name(name).passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(department).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 주어진 역할의 로그인 사용자(부서 없음)
    private static UserPrincipal user(Long id, Role role) {
        Employee e = Employee.builder().email("user" + id + "@company.com").name("직원")
                .passwordHash("hash").hireDate(LocalDate.of(2024, 1, 1))
                .systemAccount(role == Role.SYSTEM_ADMIN).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return UserPrincipal.from(e);
    }
}
