package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 일정 안내 메일의 받는 사람 범위: 팀장은 참석 대상과 같은 기준으로 맡은 팀(하위 포함)과 그 소속 사람에게만 메일을 보낼 수
 * 있고, 넘으면 403(참석 대상과 같은 오류). 인사관리자·시스템 관리자는 제한 없다. 일정 등록·묶음 등록·수정·삭제 모두 같다.
 * "메일 없이 저장"은 메일이 나가지 않으므로 받는 사람을 보지 않는다.
 *
 * <p>규칙 출처: docs/decisions/2026-10-28-security-review.md M4(팀장이 받는 사람에 최상위 부서를 넣어 직접 쓴 메일을 재직자
 * 전원에게 보냄), 2026-10-28 사용자 결정(팀장은 받는 사람도 맡은 팀만), docs/decisions/2026-10-26-event-attendee-visibility.md,
 * docs/policy/policy-overview.md "일정".
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("일정 안내 메일: 팀장은 맡은 팀에게만 보낸다")
class CalendarServiceNoticeRecipientScopeTest {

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
    private final Department dev1Part = department(5L, "개발1파트", devTeam);
    private final Employee kimDev = employee(21L, "김개발", devTeam);
    private final Employee parkSales = employee(22L, "박영업", salesTeam);
    private final Employee leePart = employee(23L, "이파트", dev1Part);
    private final UserPrincipal hr = user(10L, Role.HR_ADMIN);
    private final UserPrincipal devLead = user(30L, Role.TEAM_LEAD);

    // 공통 준비: 개발팀장은 개발팀(3)과 그 하위 개발1파트(5)를 맡는다. 저장하면 일정 ID 1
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
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L, 5L));
        lenient().when(departments.findAllById(List.of(1L))).thenReturn(List.of(headOffice));
        lenient().when(departments.findAllById(List.of(3L))).thenReturn(List.of(devTeam));
        lenient().when(departments.findAllById(List.of(5L))).thenReturn(List.of(dev1Part));
        lenient().when(employees.findAllById(List.of(21L))).thenReturn(List.of(kimDev));
        lenient().when(employees.findAllById(List.of(22L))).thenReturn(List.of(parkSales));
        lenient().when(employees.findAllById(List.of(23L))).thenReturn(List.of(leePart));
    }

    // M4 의 바로 그 경우: 화면 기본값 "전 직원" 칩(최상위 부서)을 받는 사람으로 보내면 재직자 전원에게 메일이 나갔다.
    @Test
    @DisplayName("팀장이 최상위 부서를 받는 사람에 넣어 등록하면 막는다")
    void blocksLeadAddingTopDepartmentAsRecipient() {
        // when & then: 개발팀장이 김개발 참석 일정을 본사(최상위) 받는 사람 메일과 함께 등록하면 403
        assertThatThrownBy(() -> service.create(eventRequest(mailNotice(team(1L))), devLead))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("맡은 팀")
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정 저장도, 알림·메일도 없다
        verify(events, never()).save(any());
        verifyNoInteractions(announcements);
    }

    // 팀 대신 사람을 하나씩 넣어 우회하지 못해야 한다(참석 대상 검사와 같은 "소속 사람만" 기준).
    @Test
    @DisplayName("팀장이 맡은 팀 밖 사람을 받는 사람에 넣으면 막는다")
    void blocksLeadAddingPersonOutsideLedTeams() {
        // when & then: 받는 사람에 영업팀 박영업을 넣으면 403
        assertThatThrownBy(() -> service.create(eventRequest(mailNotice(person(22L))), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 메일이 나가지 않는다
        verify(announcements, never()).composedMail(any(), any(), any(), any());
    }

    // 맡은 팀 하나만 섞여 있어도 안 된다: 한 명이라도 범위 밖이면 전부 막는다(일부만 보내지 않는다).
    @Test
    @DisplayName("팀장이 맡은 팀과 다른 팀을 섞어 넣어도 막는다")
    void blocksLeadMixingLedAndOtherTeams() {
        // when & then: 받는 사람 개발팀 + 영업팀이면 403
        assertThatThrownBy(() -> service.create(eventRequest(mailNotice(new CalendarDtos.Audience(List.of(3L, 4L), List.of()))),
                devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 저장 안 함
        verify(events, never()).save(any());
    }

    // 고친 뒤에도 정상 사용(맡은 팀과 그 사람에게 메일)은 그대로 되어야 한다.
    @Test
    @DisplayName("팀장은 맡은 팀과 소속 사람에게 메일을 보낸다")
    void leadMailsLedTeamAndItsMembers() {
        // when: 개발팀장이 받는 사람 개발팀 + 김개발로 메일 발송
        service.create(eventRequest(mailNotice(new CalendarDtos.Audience(List.of(3L), List.of(21L)))), devLead);

        // then: 고른 그대로 한 통
        verify(announcements).composedMail(eq("[안내] 분기 회의"), any(), eq(List.of(3L)), eq(List.of(21L)));
    }

    // 맡은 팀은 하위 포함(참석 대상과 같은 기준): 하위 파트·그 소속 사람도 받는 사람이 될 수 있다.
    @Test
    @DisplayName("팀장은 맡은 팀의 하위 팀과 그 소속 사람에게도 보낸다")
    void leadAlsoMailsSubTeamsAndTheirMembers() {
        // when: 받는 사람 개발1파트(개발팀 하위) + 이파트
        service.create(eventRequest(mailNotice(new CalendarDtos.Audience(List.of(5L), List.of(23L)))), devLead);

        // then: 메일 발송
        verify(announcements).composedMail(any(), any(), eq(List.of(5L)), eq(List.of(23L)));
    }

    // 인사관리자 이상은 지금처럼 제한이 없다(사용자 결정). 전 직원 안내가 막히면 안 된다.
    @Test
    @DisplayName("인사관리자는 최상위 부서에게 메일을 보낸다")
    void hrMailsTopDepartment() {
        // when: 인사관리자가 본사(전 직원)로 메일 발송
        service.create(eventRequest(mailNotice(team(1L))), hr);

        // then: 메일 발송
        verify(announcements).composedMail(any(), any(), eq(List.of(1L)), eq(List.of()));
    }

    // "메일 없이 저장"은 메일이 나가지 않으므로, 화면에 남은 받는 사람 값이 범위 밖이어도 저장을 막지 않는다.
    @Test
    @DisplayName("메일 없이 저장하면 받는 사람은 보지 않는다")
    void savingWithoutMailIgnoresRecipients() {
        // given: 메일 발송은 끄고 받는 사람 칸에 본사가 남아 있다
        CalendarDtos.EventNotice noMailNotice = new CalendarDtos.EventNotice(false, team(1L), null, null);

        // when: 개발팀장이 저장
        service.create(eventRequest(noMailNotice), devLead);

        // then: 저장되고 메일은 없다
        verify(events).save(any());
        verify(announcements, never()).composedMail(any(), any(), any(), any());
    }

    // 묶음 등록(여러 날짜)도 같은 검사를 거쳐야 한다: 메일은 끝에 한 통이라 검사가 빠지기 쉬운 길이다.
    @Test
    @DisplayName("팀장이 묶음 등록에서 최상위 부서에게 메일을 보내려 하면 막는다")
    void blocksLeadMailingTopDepartmentInBatchCreate() {
        // given: 두 날짜 묶음, 받는 사람 본사
        CalendarDtos.CreateEvents req = new CalendarDtos.CreateEvents("분기 회의",
                List.of(new DateSpan(DAY, DAY), new DateSpan(DAY.plusDays(1), DAY.plusDays(1))), true, null, null,
                null, "회의가 있습니다.", null, null, person(21L), mailNotice(team(1L)));

        // when & then: 403
        assertThatThrownBy(() -> service.createMany(req, devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 하나도 저장되지 않는다
        verify(events, never()).save(any());
    }

    // 수정 안내 메일도 같은 범위다. 일정을 불러오기 전에 막으므로 일정 내용도 그대로다.
    @Test
    @DisplayName("팀장이 수정 안내 메일을 최상위 부서에게 보내려 하면 막는다")
    void blocksLeadMailingTopDepartmentOnUpdate() {
        // when & then: 일정 1 수정 + 본사 받는 사람이면 403
        assertThatThrownBy(() -> service.update(1L, eventRequest(mailNotice(team(1L))), devLead))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정·참석 대상을 건드리지 않고 메일도 없다
        verify(events, never()).findById(any());
        verifyNoInteractions(attendees, announcements);
    }

    // 삭제 안내 메일도 같은 범위다. 막히면 일정도 지워지지 않아야 한다(메일만 빼고 지우지 않는다).
    @Test
    @DisplayName("팀장이 삭제 안내 메일을 최상위 부서에게 보내려 하면 막고 지우지 않는다")
    void blocksLeadMailingTopDepartmentOnDeleteAndKeepsEvent() {
        // when & then: 일정 1 삭제 + 본사 받는 사람이면 403
        assertThatThrownBy(() -> service.delete(1L, devLead, mailNotice(team(1L))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 지우지 않음, 메일 없음
        verify(events, never()).delete(any());
        verifyNoInteractions(announcements);
    }

    // 맡은 팀에게 보내는 삭제 안내는 그대로 된다(만든 사람이 자기 일정을 지우며 참석 팀에 알림).
    @Test
    @DisplayName("팀장은 자기 일정을 지우며 맡은 팀에게 안내 메일을 보낸다")
    void leadDeletesOwnEventAndMailsLedTeam() {
        // given: 개발팀장이 만든 일정
        CalendarEvent existingEvent = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY).allDay(true)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.ADMIN_EVENT).colorHex("#0f766e")
                .createdBy(30L).build();
        ReflectionTestUtils.setField(existingEvent, "id", 1L);
        lenient().when(events.findById(1L)).thenReturn(Optional.of(existingEvent));

        // when: 개발팀 받는 사람으로 삭제 안내
        service.delete(1L, devLead, mailNotice(team(3L)));

        // then: 지우고 메일 한 통
        verify(events).delete(existingEvent);
        verify(announcements).composedMail(any(), any(), eq(List.of(3L)), eq(List.of()));
    }

    // --- helpers ---

    // 2026-11-05 범위 없는 "분기 회의"(참석 대상 김개발)
    private static CalendarDtos.CreateEvent eventRequest(CalendarDtos.EventNotice notice) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, null, null, null,
                "회의가 있습니다.", null, null, person(21L), notice);
    }

    // 사용자가 쓴 안내 메일(받는 사람만 바꾼다)
    private static CalendarDtos.EventNotice mailNotice(CalendarDtos.Audience recipients) {
        return new CalendarDtos.EventNotice(true, recipients, "[안내] 분기 회의", "안녕하세요.\n회의가 있습니다.");
    }

    private static CalendarDtos.Audience team(Long id) {
        return new CalendarDtos.Audience(List.of(id), List.of());
    }

    private static CalendarDtos.Audience person(Long id) {
        return new CalendarDtos.Audience(List.of(), List.of(id));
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
