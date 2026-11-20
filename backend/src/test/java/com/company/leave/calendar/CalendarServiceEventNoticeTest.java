package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventAttendee;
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
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * "일정 안내 메일 작성" 창을 거친 일정 저장·삭제(V24): 참석 대상, 상세 내용(= 안내 메일에 쓴 내용, V28)과 안내(notice).
 * 규칙: 안내가 있으면 앱 알림은 참석 대상(없으면 범위), 메일은 "메일 발송"을 고를 때만 고른 팀·사용자에게 한 통.
 * "메일 없이 저장"은 알림만. 안내가 없는 예전 요청은 예전처럼 범위 전체에 알림·자동 메일(CalendarServiceEventScopesTest).
 *
 * <p>규칙 출처: 2026-10-23 사용자 결정(시안 "일정 안내 메일 작성", 메일 없이 저장 길, 수정·삭제도 같은 창),
 * 2026-10-26 사용자 결정(일정 안내 메일에 쓴 내용을 일정 상세로 저장, 일정을 볼 수 있는 사람은 누구나 본다),
 * docs/policy/policy-overview.md 11장 "일정".
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("일정 안내: 참석 대상 알림과 작성한 메일")
class CalendarServiceEventNoticeTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 5);

    @Mock private CalendarEventRepository events;
    @Mock private HolidayRepository holidays;
    @Mock private DepartmentRepository departments;
    @Mock private LeaveRequestService leaveRequests;
    @Mock private AnnouncementMessenger announcements;
    @Mock private EmployeeRepository employees;
    @Mock private CalendarEventAttendeeRepository attendees;

    private CalendarService service;
    private final UserPrincipal hr = user(10L, Role.HR_ADMIN);
    private final Department devTeam = department(3L, "개발팀");
    private final Employee kimDev = employee(21L, "김개발");
    /** 참석 대상 저장소에 저장된 행(일정 1) */
    private final List<CalendarEventAttendee> saved = new ArrayList<>();

    // 공통 준비: 개발팀(3)·김개발(21)이 있고, 저장하면 일정 ID 1, 참석 대상 저장소는 saved 목록처럼 동작
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees,
                attendees, null, null);
        lenient().when(events.save(any(CalendarEvent.class))).thenAnswer(inv -> {
            CalendarEvent e = inv.getArgument(0);
            ReflectionTestUtils.setField(e, "id", 1L);
            return e;
        });
        lenient().when(departments.findAllById(List.of(3L))).thenReturn(List.of(devTeam));
        lenient().when(employees.findAllById(List.of(21L))).thenReturn(List.of(kimDev));
        lenient().when(attendees.saveAll(anyList())).thenAnswer(inv -> {
            saved.clear();
            saved.addAll(inv.getArgument(0));
            return inv.getArgument(0);
        });
        lenient().when(attendees.findByEventIdOrderByIdAsc(1L)).thenAnswer(inv -> List.copyOf(saved));
        lenient().when(announcements.resolve(List.of(3L), List.of(21L))).thenReturn(List.of(kimDev));
    }

    // "메일 없이 저장"해도 메일 창에 쓴 내용이 일정 상세로 남아야 한다(2026-10-26 사용자 결정: 상세 내용 = 메일 내용).
    // 참석 대상은 팀·사용자 행으로 남아야 수정 창에서 다시 보이고, 보이는 사람·알림 받는 사람을 정할 수 있다.
    @Test
    @DisplayName("메일 없이 저장해도 메일 창에 쓴 내용과 참석 대상이 저장된다")
    void savingWithoutMailStoresNoticeContentAndAttendees() {
        // when: 회의를 개발팀·김개발 참석, 상세 내용과 함께 메일 없이 저장
        service.create(meeting(CalendarDtos.EventNotice.withoutMail()), hr);

        // then: 제목·상세 내용(앞뒤 공백 없이), 참석 대상 두 행(팀·사용자)
        CalendarEvent event = savedEvent();
        assertThat(event.getTitle()).isEqualTo("분기 회의");
        assertThat(event.getContent()).isEqualTo("안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.");
        assertThat(saved).extracting(CalendarEventAttendee::getDepartmentId, CalendarEventAttendee::getEmployeeId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(3L, null),
                        org.assertj.core.groups.Tuple.tuple(null, 21L));
    }

    // "메일 없이 저장"은 앱 알림만 지금처럼 보낸다. 예전 자동 메일(event)도 작성 메일도 나가면 안 된다.
    @Test
    @DisplayName("메일 없이 저장하면 참석 대상에게 알림만 간다")
    void savingWithoutMailOnlyNotifiesAttendees() {
        // when: 메일 없이 저장
        service.create(meeting(CalendarDtos.EventNotice.withoutMail()), hr);

        // then: 참석 대상(김개발)에게 추가 알림, 메일은 없다
        verify(announcements).eventNotifications(eq(Change.CREATED), any(), eq(null), eq(List.of(kimDev)), eq(10L));
        verify(announcements, never()).composedMail(any(), any(), any(), any());
        verify(announcements, never()).event(any(), any(), any(), any());
    }

    // "메일 발송"은 사용자가 고친 받는 사람·제목·내용 그대로 보낸다(참석 대상과 다를 수 있다).
    @Test
    @DisplayName("메일 발송을 고르면 고른 받는 사람에게 쓴 메일을 보낸다")
    void sendMailOptionSendsWrittenMailToChosenRecipients() {
        // given: 받는 사람은 개발팀만, 제목·내용은 사용자가 고쳤다
        CalendarDtos.EventNotice notice = mailNotice(new CalendarDtos.Audience(List.of(3L), List.of()));

        // when: 메일 발송
        service.create(meeting(notice), hr);

        // then: 알림은 참석 대상에게, 메일은 개발팀에게 쓴 제목·내용으로
        verify(announcements).eventNotifications(eq(Change.CREATED), any(), eq(null), eq(List.of(kimDev)), eq(10L));
        verify(announcements).composedMail("[안내] 분기 회의", "안녕하세요.\n회의가 있습니다.", List.of(3L), List.of());
    }

    // 여러 날짜를 골라 일정이 여러 개 생겨도 안내 메일은 한 통이어야 한다(같은 사람에게 묶음 수만큼 가지 않게).
    @Test
    @DisplayName("여러 날짜로 추가해도 알림은 일정마다 메일은 한 통이다")
    void multiDateAddNotifiesPerEventButSendsOneMail() {
        // given: 11-05, 11-07 두 묶음
        CalendarDtos.CreateEvents req = new CalendarDtos.CreateEvents("분기 회의",
                List.of(new DateSpan(DAY, DAY), new DateSpan(DAY.plusDays(2), DAY.plusDays(2))), true,
                CalendarEventScope.COMPANY, null, null, "안녕하세요.", null, null,
                new CalendarDtos.Audience(List.of(3L), List.of(21L)),
                mailNotice(new CalendarDtos.Audience(List.of(3L), List.of())));

        // when: 한 번에 추가
        service.createMany(req, hr);

        // then: 알림 두 번, 메일 한 번
        verify(announcements, times(2)).eventNotifications(eq(Change.CREATED), any(), eq(null), any(), eq(10L));
        verify(announcements, times(1)).composedMail(any(), any(), any(), any());
    }

    // 제목 없는 메일이 나가거나, 메일을 못 보내는데 일정만 저장되면 안 된다: 저장 전에 막는다.
    @Test
    @DisplayName("메일 발송인데 제목이 비면 저장하지 않는다")
    void doesNotSaveWhenMailSubjectIsBlank() {
        // given: 제목이 빈 메일
        CalendarDtos.EventNotice notice = new CalendarDtos.EventNotice(true,
                new CalendarDtos.Audience(List.of(3L), List.of()), " ", "내용");

        // when & then: 입력 오류, 저장·알림 없음
        assertThatThrownBy(() -> service.create(meeting(notice), hr))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("메일 제목을 입력해 주세요.");
                });
        verify(events, never()).save(any());
    }

    // 받는 사람을 다 지운 채 "메일 발송"을 누르면 아무에게도 안 가는데 성공처럼 보인다.
    @Test
    @DisplayName("메일 발송인데 받는 사람이 없으면 거부한다")
    void rejectsMailWithoutRecipients() {
        // given: 받는 사람이 빈 메일
        CalendarDtos.EventNotice notice = mailNotice(CalendarDtos.Audience.EMPTY);

        // when & then: "메일 받는 사람을 골라 주세요."
        assertThatThrownBy(() -> service.create(meeting(notice), hr))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("메일 받는 사람을 골라 주세요."));
    }

    // 지워진 팀을 참석 대상으로 고른 오래된 화면에서 저장하면, 대상 없이 조용히 저장되지 않고 다시 고르라고 알린다.
    @Test
    @DisplayName("없는 팀을 참석 대상으로 고르면 거부한다")
    void rejectsUnknownTeamAsAttendee() {
        // given: 99번 팀은 없다
        when(departments.findAllById(List.of(99L))).thenReturn(List.of());
        CalendarDtos.CreateEvent req = new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true,
                CalendarEventScope.COMPANY, null, null, null, null, null,
                new CalendarDtos.Audience(List.of(99L), List.of()), CalendarDtos.EventNotice.withoutMail());

        // when & then: "참석 대상에 없는 팀이 있습니다…"
        assertThatThrownBy(() -> service.create(req, hr))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).startsWith("참석 대상에 없는 팀이 있습니다."));
    }

    // 저장만 다시 누른 수정은 알림을 보내지 않지만, 사용자가 "메일 발송"을 골랐으면 메일은 보낸다.
    @Test
    @DisplayName("바뀐 것이 없는 수정은 알림 없이 고른 메일만 보낸다")
    void unchangedUpdateSendsOnlyChosenMailWithoutNotification() {
        // given: 저장돼 있는 회의(참석 대상 개발팀·김개발)와 같은 내용으로 수정
        CalendarEvent existing = savedMeeting();
        saved.addAll(List.of(CalendarEventAttendee.department(1L, 3L), CalendarEventAttendee.employee(1L, 21L)));
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 같은 내용 + 메일 발송
        service.update(1L, meeting(mailNotice(new CalendarDtos.Audience(List.of(3L), List.of()))), hr);

        // then: 알림 없음, 메일 한 통
        verify(announcements, never()).eventNotifications(any(), any(), any(), any(), any());
        verify(announcements).composedMail(any(), any(), eq(List.of(3L)), eq(List.of()));
    }

    // 참석 대상만 바뀌어도 바뀐 일정이다(예전 비교는 제목·기간·범위만 봤다). 새로 들어온 사람도 알아야 한다.
    @Test
    @DisplayName("참석 대상만 바뀐 수정도 참석 대상에게 알린다")
    void attendeeOnlyChangeNotifiesAttendees() {
        // given: 저장돼 있는 회의(참석 대상 개발팀), 김개발을 더한 요청
        CalendarEvent existing = savedMeeting();
        saved.add(CalendarEventAttendee.department(1L, 3L));
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 메일 없이 저장
        service.update(1L, meeting(CalendarDtos.EventNotice.withoutMail()), hr);

        // then: 변경 알림
        verify(announcements).eventNotifications(eq(Change.UPDATED), any(), any(), eq(List.of(kimDev)), eq(10L));
    }

    // 상세 내용(예: 장소를 바꾼 안내 글)만 바뀌어도 참석자에게는 바뀐 일정이다.
    @Test
    @DisplayName("상세 내용만 바뀐 수정도 참석 대상에게 알리고 내용을 바꾼다")
    void detailOnlyChangeNotifiesAttendeesAndUpdatesContent() {
        // given: 저장돼 있는 회의(같은 참석 대상), 상세 내용만 바꾼 요청
        CalendarEvent existing = savedMeeting();
        saved.addAll(List.of(CalendarEventAttendee.department(1L, 3L), CalendarEventAttendee.employee(1L, 21L)));
        when(events.findById(1L)).thenReturn(Optional.of(existing));
        CalendarDtos.CreateEvent req = new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true,
                CalendarEventScope.COMPANY, null, null, "장소가 5층으로 바뀌었습니다.", null, null,
                new CalendarDtos.Audience(List.of(3L), List.of(21L)), CalendarDtos.EventNotice.withoutMail());

        // when: 메일 없이 저장
        service.update(1L, req, hr);

        // then: 상세 내용이 바뀌고 변경 알림
        assertThat(existing.getContent()).isEqualTo("장소가 5층으로 바뀌었습니다.");
        verify(announcements).eventNotifications(eq(Change.UPDATED), any(), any(), eq(List.of(kimDev)), eq(10L));
    }

    // 예전 화면·스크립트는 안내(notice) 없이 수정한다. 그때 상세 내용·시각을 지우면 안 된다.
    @Test
    @DisplayName("안내 없는 예전 수정은 상세 내용과 시각을 그대로 둔다")
    void legacyUpdateWithoutNoticeKeepsDetailAndTimes() {
        // given: 저장돼 있는 회의(상세 내용 있음, 14:00 ~ 15:00)
        CalendarEvent existing = savedMeeting();
        existing.updateTimes(LocalTime.of(14, 0), LocalTime.of(15, 0));
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 안내 없이(예전 요청) 제목만 바꾼다
        service.update(1L, new CalendarDtos.CreateEvent("분기 회의(2차)", DAY, DAY, true,
                CalendarEventScope.COMPANY, null, null), hr);

        // then: 상세 내용·시각은 그대로
        assertThat(existing.getContent()).isEqualTo("안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.");
        assertThat(existing.getStartTime()).isEqualTo(LocalTime.of(14, 0));
        assertThat(existing.getEndTime()).isEqualTo(LocalTime.of(15, 0));
    }

    // V30(2026-10-26): 시각은 메일 창에서 정해 저장한다. 시각만 바뀌어도 참석자에게는 바뀐 일정이다.
    @Test
    @DisplayName("시각만 바뀐 수정도 시각을 저장하고 참석 대상에게 알린다")
    void timeOnlyChangeSavesTimesAndNotifiesAttendees() {
        // given: 저장돼 있는 종일 회의(같은 참석 대상)
        CalendarEvent existing = savedMeeting();
        saved.addAll(List.of(CalendarEventAttendee.department(1L, 3L), CalendarEventAttendee.employee(1L, 21L)));
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 시각만 10:00 ~ 11:30 으로 바꿔 메일 없이 저장
        service.update(1L, meetingAt(LocalTime.of(10, 0), LocalTime.of(11, 30)), hr);

        // then: 시각 저장, 변경 알림
        assertThat(existing.getStartTime()).isEqualTo(LocalTime.of(10, 0));
        assertThat(existing.getEndTime()).isEqualTo(LocalTime.of(11, 30));
        verify(announcements).eventNotifications(eq(Change.UPDATED), any(), any(), eq(List.of(kimDev)), eq(10L));
    }

    // 하루 일정에서 끝 시각이 시작 시각과 같거나 빠르면 잘못 고른 것이다. 저장 전에 막는다.
    @Test
    @DisplayName("하루 일정의 끝 시각이 시작 시각보다 빠르면 저장하지 않는다")
    void doesNotSaveOneDayEventEndingBeforeStart() {
        // when & then: 15:00 ~ 14:00 은 입력 오류, 저장 없음
        assertThatThrownBy(() -> service.create(meetingAt(LocalTime.of(15, 0), LocalTime.of(14, 0)), hr))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).isEqualTo("끝 시각은 시작 시각보다 늦어야 합니다."));
        verify(events, never()).save(any());
    }

    // 끝 시각만 있으면 언제 시작하는지 알 수 없다(DB 제약 chk_calendar_events_time 와 같은 규칙).
    @Test
    @DisplayName("끝 시각만 있으면 저장하지 않는다")
    void doesNotSaveWithOnlyEndTime() {
        // when & then: 시작 없이 끝 11:00 은 입력 오류
        assertThatThrownBy(() -> service.create(meetingAt(null, LocalTime.of(11, 0)), hr))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).startsWith("끝 시각만 정할 수 없습니다."));
    }

    // 일정을 지우면 참석 대상 행도 사라지므로, 알림 받을 사람을 지우기 전에 읽어야 한다.
    @Test
    @DisplayName("삭제는 지우기 전에 읽은 참석 대상에게 알린다")
    void deleteNotifiesAttendeesReadBeforeDeletion() {
        // given: 저장돼 있는 회의(참석 대상 개발팀·김개발)
        CalendarEvent existing = savedMeeting();
        saved.addAll(List.of(CalendarEventAttendee.department(1L, 3L), CalendarEventAttendee.employee(1L, 21L)));
        when(events.findById(1L)).thenReturn(Optional.of(existing));

        // when: 메일 없이 삭제
        service.delete(1L, hr, CalendarDtos.EventNotice.withoutMail());

        // then: 참석 대상을 읽고 → 지우고 → 일정 삭제, 김개발에게 삭제 알림
        InOrder order = inOrder(attendees, events);
        order.verify(attendees).findByEventIdOrderByIdAsc(1L);
        order.verify(attendees).deleteByEventId(1L);
        order.verify(events).delete(existing);
        verify(announcements).eventNotifications(eq(Change.DELETED), any(), eq(null), eq(List.of(kimDev)), eq(10L));
    }

    // 수정 창은 참석 대상 이름이 필요하다. 지워진 사용자는 이름을 못 찾아 빠진다.
    @Test
    @DisplayName("상세는 참석 대상 이름을 주고 지워진 대상은 뺀다")
    void detailGivesAttendeeNamesAndSkipsDeleted() {
        // given: 참석 대상 개발팀·김개발·지워진 사용자(99)
        CalendarEvent existing = savedMeeting();
        saved.addAll(List.of(CalendarEventAttendee.department(1L, 3L), CalendarEventAttendee.employee(1L, 21L),
                CalendarEventAttendee.employee(1L, 99L)));
        when(events.findById(1L)).thenReturn(Optional.of(existing));
        when(employees.findAllById(List.of(21L, 99L))).thenReturn(List.of(kimDev));
        when(employees.findAllById(java.util.Set.of(10L))).thenReturn(List.of(employee(10L, "김인사")));

        // when: 상세 조회
        CalendarDtos.EventDetail detail = service.getDetail(1L, hr);

        // then: 개발팀, 김개발 두 개, 등록한 사람과 상세 내용
        assertThat(detail.attendees()).extracting(CalendarDtos.AudienceItem::type, CalendarDtos.AudienceItem::name)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(CalendarDtos.AudienceType.DEPARTMENT, "개발팀"),
                        org.assertj.core.groups.Tuple.tuple(CalendarDtos.AudienceType.EMPLOYEE, "김개발"));
        assertThat(detail.createdByName()).isEqualTo("김인사");
        assertThat(detail.content()).isEqualTo("안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.");
    }

    // 고르기 선택지에 퇴사자나 관리 전용 계정(admin)이 보이면 안 된다(리드 요청 2026-10-23).
    @Test
    @DisplayName("선택지에는 퇴사자와 관리 전용 계정이 없다")
    void optionsExcludeResignedAndSystemAccount() {
        // given: 재직자 조회는 김개발과 관리 전용 계정을 준다(퇴사자는 재직자 조회에 오지 않는다)
        Employee adminAccount = employee(1L, "시스템관리자");
        ReflectionTestUtils.setField(adminAccount, "systemAccount", true);
        when(employees.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(adminAccount, kimDev));
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(devTeam));

        // when: 선택지 조회
        CalendarDtos.AudienceOptions options = service.audienceOptions();

        // then: 팀 하나, 사용자는 김개발만
        assertThat(options.departments()).extracting(CalendarDtos.AudienceDepartment::name).containsExactly("개발팀");
        assertThat(options.employees()).extracting(CalendarDtos.AudienceEmployee::name).containsExactly("김개발");
        verify(employees).findByStatus(EmployeeStatus.ACTIVE);
    }

    // 참석 대상 고르기 창은 팀을 체크하면 그 팀 사람을 함께 체크한다. 소속 부서 id 가 빠지면 아무도 체크되지 않는다.
    @Test
    @DisplayName("선택지의 사용자에는 소속 부서 id가 있다")
    void optionUsersIncludeDepartmentId() {
        // given: 박개발은 개발팀 소속
        Employee developer = Employee.builder().email("e22@company.com").name("박개발").passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).department(devTeam).build();
        ReflectionTestUtils.setField(developer, "id", 22L);
        when(employees.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(developer));
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(devTeam));

        // when: 선택지 조회
        CalendarDtos.AudienceOptions options = service.audienceOptions();

        // then: 박개발의 소속 부서는 개발팀(3)
        assertThat(options.employees()).singleElement()
                .extracting(CalendarDtos.AudienceEmployee::departmentIds).isEqualTo(List.of(3L));
    }

    // --- helpers ---

    // 2026-11-05 전체 일정 "분기 회의"(참석 대상 개발팀·김개발, 상세 내용 = 메일 창에 쓴 내용)
    private static CalendarDtos.CreateEvent meeting(CalendarDtos.EventNotice notice) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, CalendarEventScope.COMPANY, null, null,
                "  안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.  ", null, null,
                new CalendarDtos.Audience(List.of(3L), List.of(21L)), notice);
    }

    // 회의() 와 같고 시각만 정한 것(메일 없이 저장)
    private static CalendarDtos.CreateEvent meetingAt(LocalTime start, LocalTime end) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, CalendarEventScope.COMPANY, null, null,
                "안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.", start, end,
                new CalendarDtos.Audience(List.of(3L), List.of(21L)), CalendarDtos.EventNotice.withoutMail());
    }

    // 사용자가 쓴 메일(제목·내용 고정, 받는 사람만 바꾼다)
    private static CalendarDtos.EventNotice mailNotice(CalendarDtos.Audience recipients) {
        return new CalendarDtos.EventNotice(true, recipients, "[안내] 분기 회의", "안녕하세요.\n회의가 있습니다.");
    }

    // 저장된 "분기 회의"(ID 1, 인사관리자가 등록, 회의() 와 같은 내용)
    private static CalendarEvent savedMeeting() {
        CalendarEvent e = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.ADMIN_EVENT).createdBy(10L).build();
        e.updateContent("안녕하세요.\n3층 회의실에서 분기 회의가 있습니다.");
        ReflectionTestUtils.setField(e, "id", 1L);
        return e;
    }

    private CalendarEvent savedEvent() {
        org.mockito.ArgumentCaptor<CalendarEvent> captor = org.mockito.ArgumentCaptor.forClass(CalendarEvent.class);
        verify(events).save(captor.capture());
        return captor.getValue();
    }

    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Employee employee(Long id, String name) {
        Employee e = Employee.builder().email("e" + id + "@company.com").name(name).passwordHash("h")
                .hireDate(LocalDate.of(2024, 1, 1)).build();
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
