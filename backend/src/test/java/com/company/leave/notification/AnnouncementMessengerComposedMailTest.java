package com.company.leave.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.AnnouncementMail;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.notification.AnnouncementMessenger.EventView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자가 쓴 일정 안내 메일과 참석 대상 알림(AnnouncementMessenger#composedMail·eventNotifications·resolve).
 * 규칙: 팀은 하위 팀까지(팀장은 맡은 팀 모두에 소속), 퇴사자·메일 주소 없는 사람 제외, 숨은 참조 한 통, 한 통에 500명까지.
 * 사용자 입력이라 HTML 에는 이스케이프해 넣는다.
 *
 * <p>규칙 출처: 2026-10-23 사용자 결정("일정 안내 메일 작성"), 리드 요청(받는 사람 상한·커밋 뒤 발송),
 * docs/policy/policy-overview.md 11장 "일정", docs/developer/developer-guide.md 12장 메일.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("작성한 일정 안내 메일과 참석 대상 알림")
class AnnouncementMessengerComposedMailTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 5);

    @Mock private EmployeeRepository employees;
    @Mock private DepartmentRepository departments;
    @Mock private NotificationService notifications;
    @Mock private ApplicationEventPublisher publisher;

    private AnnouncementMessenger messenger;
    private final Department devTeam = department(3L, "개발팀");
    private final Department backendPart = department(4L, "백엔드파트");
    private final List<Employee> members = new ArrayList<>();

    // 공통 준비: 개발팀(3) 아래 백엔드파트(4), 소속 조회는 members 목록으로 답한다
    @BeforeEach
    void setUp() {
        messenger = new AnnouncementMessenger(employees, departments, notifications, publisher,
                new AccountMailProperties("no-reply@company.com", "http://localhost"));
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));
        lenient().when(departments.findSubtreeIds(4L)).thenReturn(List.of(4L));
        lenient().when(employees.findIdsByDepartmentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return members.stream().filter(e -> e.belongsToAny(ids)).map(Employee::getId).toList();
        });
        lenient().when(employees.findAllById(anyIterable())).thenAnswer(inv -> {
            List<Long> ids = new ArrayList<>();
            ((Iterable<Long>) inv.getArgument(0)).forEach(ids::add);
            return members.stream().filter(e -> ids.contains(e.getId())).toList();
        });
    }

    // 팀을 고르면 하위 팀도 받는다(부서 일정을 하위 팀도 보는 규칙과 같게). 따로 고른 사용자도 함께, 중복 없이.
    @Test
    @DisplayName("팀은 하위 팀까지 사용자는 따로 받고 퇴사자와 주소 없는 사람은 뺀다")
    void teamsIncludeSubteamsAndUsersExcludingResignedOrNoEmail() {
        // given: 개발팀 1명, 하위 백엔드파트 1명(메일 없음 1명 포함), 퇴사자 1명, 다른 팀 사용자 1명
        Employee dev = employee(11L, devTeam, "dev@company.com");
        Employee backend = employee(12L, backendPart, "be@company.com");
        Employee noMail = employee(13L, backendPart, null);
        Employee resigned = employee(14L, devTeam, "gone@company.com");
        ReflectionTestUtils.setField(resigned, "status", EmployeeStatus.RESIGNED);
        Employee otherTeam = employee(21L, null, "other@company.com");
        members.addAll(List.of(dev, backend, noMail, resigned, otherTeam));

        // when: 개발팀 + 다른팀 사용자 + 개발팀 사람을 또 고른 메일
        int count = messenger.composedMail("[안내] 회의", "내용", List.of(3L), List.of(21L, 11L));

        // then: 세 명에게 숨은 참조 한 통
        assertThat(count).isEqualTo(3);
        assertThat(sentMail().bcc()).containsExactlyInAnyOrder("dev@company.com", "be@company.com", "other@company.com");
    }

    // 사용자가 쓴 글에 태그를 넣어도 메일 HTML 에는 글자로만 들어가야 한다(줄바꿈만 살린다).
    @Test
    @DisplayName("메일 내용은 이스케이프하고 줄바꿈만 살린다")
    void escapesMailContentKeepingLineBreaks() {
        // given: 받는 사람 한 명
        members.add(employee(11L, devTeam, "dev@company.com"));

        // when: 태그가 섞인 두 줄 내용으로 보낸다
        messenger.composedMail("회의 <안내>", "안녕하세요.\n<script>alert(1)</script>", List.of(), List.of(11L));

        // then: HTML 은 이스케이프 + <br>, 글자 본문과 제목은 쓴 그대로, 캘린더 링크
        AnnouncementMail mail = sentMail();
        assertThat(mail.html()).contains("안녕하세요.<br>&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain("<script>").contains("http://localhost/calendar");
        assertThat(mail.text()).contains("안녕하세요.\n<script>alert(1)</script>").contains("캘린더 보기: http://localhost/calendar");
        assertThat(mail.subject()).isEqualTo("회의 <안내>");
    }

    // 본문이 "안녕하세요"로 시작해서 제목을 안 보면 무슨 메일인지 모른다(2026-10-26 사용자 요청): 맨 위에 제목을 크게 넣는다.
    @Test
    @DisplayName("메일 본문 맨 위에 메일 제목이 큰 제목으로 들어간다")
    void mailBodyStartsWithSubjectAsHeading() {
        // given: 받는 사람 한 명
        members.add(employee(11L, devTeam, "dev@company.com"));

        // when: 제목 "[변경] 분기 회의 <2차>"로 보낸다
        messenger.composedMail("[변경] 분기 회의 <2차>", "안녕하세요.", List.of(), List.of(11L));

        // then: HTML 은 이스케이프한 제목이 h1 으로 본문보다 먼저, 글자 본문도 제목 줄로 시작
        AnnouncementMail mail = sentMail();
        assertThat(mail.html()).contains("[변경] 분기 회의 &lt;2차&gt;</h1>");
        assertThat(mail.html().indexOf("<h1")).isLessThan(mail.html().indexOf("안녕하세요."));
        assertThat(mail.text()).startsWith("[변경] 분기 회의 <2차>\n\n안녕하세요.");
    }

    // 한 통에 너무 많은 사람을 넣으면 메일 서버가 거부하거나 스팸으로 묶인다(리드 요청: 500명까지, 넘으면 400).
    @Test
    @DisplayName("받는 사람이 500명을 넘으면 거부한다")
    void rejectsOver500Recipients() {
        // given: 메일 주소가 있는 501명
        LongStream.rangeClosed(1, 501).forEach(id -> members.add(employee(id, null, "u" + id + "@company.com")));
        List<Long> ids = members.stream().map(Employee::getId).toList();

        // when & then: 입력 오류(400), 메일은 나가지 않는다
        assertThatThrownBy(() -> messenger.composedMail("제목", "내용", List.of(), ids))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo("메일은 한 번에 500명까지 보낼 수 있습니다. (지금 501명)");
                });
        verify(publisher, never()).publishEvent(any());
    }

    // 고른 사람이 모두 메일 주소가 없으면 아무에게도 안 가는데 "보냈다"고 보이면 안 된다.
    @Test
    @DisplayName("메일 주소가 있는 사람이 없으면 거부한다")
    void rejectsWhenNoRecipientHasEmail() {
        // given: 메일 주소 없는 한 명
        members.add(employee(13L, devTeam, null));

        // when & then: "메일을 받을 사람이 없습니다…"
        assertThatThrownBy(() -> messenger.composedMail("제목", "내용", List.of(), List.of(13L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).startsWith("메일을 받을 사람이 없습니다."));
    }

    // 참석 대상이 있으면 알림은 참석 대상에게만(범위 전체가 아니라). 처리한 본인은 받지 않는다.
    @Test
    @DisplayName("참석 대상이 있으면 알림은 참석 대상에게만 가고 메일은 없다")
    void withAttendeesNotifiesOnlyAttendeesWithoutMail() {
        // given: 참석 대상 두 명(그중 한 명이 처리한 본인)
        Employee self = employee(10L, devTeam, "me@company.com");
        Employee attendee = employee(11L, devTeam, "dev@company.com");

        // when: 전체 일정 추가 알림
        messenger.eventNotifications(Change.CREATED, new EventView("회의", DAY, DAY, CalendarEventScope.COMPANY, null),
                null, List.of(self, attendee), 10L);

        // then: 참석자에게만 "전체 일정 추가", 재직자 전체 조회·메일 없음
        verify(notifications).notify(eq(11L), eq("CALENDAR_EVENT_CREATED"), eq("전체 일정 추가"), anyString(), eq("/calendar"));
        verify(notifications, never()).notify(eq(10L), anyString(), anyString(), anyString(), anyString());
        verify(employees, never()).findByStatus(any());
        verify(publisher, never()).publishEvent(any());
    }

    // 참석 대상을 비우면 예전처럼 범위(부서 일정은 그 부서와 하위 부서)가 알림을 받는다.
    @Test
    @DisplayName("참석 대상이 없으면 범위 소속에게 알린다")
    void withoutAttendeesNotifiesScopeMembers() {
        // given: 개발팀 소속 한 명
        members.add(employee(11L, devTeam, "dev@company.com"));
        when(departments.findById(3L)).thenReturn(java.util.Optional.of(devTeam));

        // when: 개발팀 일정 추가 알림(참석 대상 없음)
        messenger.eventNotifications(Change.CREATED, new EventView("회의", DAY, DAY, CalendarEventScope.DEPARTMENT, 3L),
                null, List.of(), 1L);

        // then: 개발팀 소속에게 "개발팀 일정 추가"
        verify(notifications).notify(eq(11L), eq("CALENDAR_EVENT_CREATED"), eq("개발팀 일정 추가"), anyString(), eq("/calendar"));
    }

    // --- helpers ---

    private AnnouncementMail sentMail() {
        ArgumentCaptor<AnnouncementMail> captor = ArgumentCaptor.forClass(AnnouncementMail.class);
        verify(publisher).publishEvent(captor.capture());
        return captor.getValue();
    }

    private static Department department(Long id, String name) {
        Department d = new Department(name, null, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 이름이 "직원{id}"인 재직자(부서·메일 지정)
    private static Employee employee(Long id, Department department, String email) {
        Employee e = Employee.builder().email(email).passwordHash("h").name("직원" + id).department(department).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
