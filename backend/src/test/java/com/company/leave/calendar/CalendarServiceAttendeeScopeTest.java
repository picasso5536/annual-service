package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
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
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 *
 * <p>규칙 출처: 2026-10-26 사용자 결정(범위 없애기, 색 자동, 개인 탭에 참석 일정, 팀장은 맡은 팀 사람만),
 * docs/decisions/2026-10-26-event-attendee-visibility.md "저장 방식", 2026-10-28 보안 점검 M1(예전 형식 요청이 참석 대상
 * 검사를 건너뜀).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("범위 없는 일정: 참석 대상이 보이는 사람을 정한다")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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
    private final Department 본사 = 부서(1L, "본사", null);
    private final Department 개발팀 = 부서(3L, "개발팀", 본사);
    private final Department 영업팀 = 부서(4L, "영업팀", 본사);
    private final Employee 김개발 = 직원(21L, "김개발", 개발팀);
    private final Employee 박영업 = 직원(22L, "박영업", 영업팀);
    private final UserPrincipal hr = user(10L, Role.HR_ADMIN);
    private final UserPrincipal 개발팀장 = user(30L, Role.TEAM_LEAD);

    // 공통 준비: 저장하면 일정 ID 1, 개발팀장은 개발팀(3)만 맡는다
    @BeforeEach
    void setUp() {
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees,
                attendees);
        lenient().when(events.save(any(CalendarEvent.class))).thenAnswer(inv -> {
            CalendarEvent e = inv.getArgument(0);
            ReflectionTestUtils.setField(e, "id", 1L);
            return e;
        });
        lenient().when(departments.findByLeadId(30L)).thenReturn(List.of(개발팀));
        lenient().when(departments.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(employees.findAllById(List.of(21L))).thenReturn(List.of(김개발));
        lenient().when(employees.findAllById(List.of(22L))).thenReturn(List.of(박영업));
        lenient().when(attendees.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
    }

    // 범위를 보내지 않으면 "전체"로 저장하고 부서는 비운다. 보이는 사람은 참석 대상이 정한다.
    @Test
    void 범위_없이_저장하면_전체로_두고_참석_대상을_남긴다() {
        // given: 같은 날 다른 일정 없음
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 인사관리자가 김개발 참석으로 저장
        service.create(일정(사람(21L)), hr);

        // then: 전체 범위·부서 없음, 참석 대상 한 줄
        CalendarEvent saved = 저장된_일정();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.COMPANY);
        assertThat(saved.getDepartmentId()).isNull();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CalendarEventAttendee>> rows = ArgumentCaptor.forClass(List.class);
        verify(attendees).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(CalendarEventAttendee::getEmployeeId).containsExactly(21L);
    }

    // 색상 칸을 없앴으므로 같은 기간 일정끼리 색이 겹치지 않게 서버가 고른다.
    @Test
    void 색은_같은_기간_다른_일정이_덜_쓴_색으로_고른다() {
        // given: 같은 날 첫째 색 일정이 이미 있다(대문자로 저장돼 있어도 같은 색)
        CalendarEvent 기존 = 등록_일정(2L, 10L);
        ReflectionTestUtils.setField(기존, "colorHex", CalendarService.EVENT_COLORS.get(0).toUpperCase());
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(기존));

        // when: 색 없이 저장
        service.create(일정(사람(21L)), hr);

        // then: 둘째 색
        assertThat(저장된_일정().getColorHex()).isEqualTo(CalendarService.EVENT_COLORS.get(1));
    }

    // 2026-10-27 사용자 요청: 일정 색이 휴가 종류 색과 겹치면 휴가 막대로 헷갈린다. 종류 색과 비슷한 후보는 건너뛴다.
    @Test
    void 자동_색은_사용_중인_휴가_종류_색과_비슷한_색을_건너뛴다() {
        // given: 사용 중인 휴가 종류가 첫째 후보 색과 거의 같은 색(#0f766f)
        LeaveTypeRepository types = org.mockito.Mockito.mock(LeaveTypeRepository.class);
        LeaveType 비슷한_종류 = new LeaveType("TEAL", "청록 휴가", BigDecimal.ONE, true, false, true, "#0f766f", 9);
        when(types.findByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(비슷한_종류));
        service = new CalendarService(events, holidays, departments, leaveRequests, announcements, employees,
                attendees, types);
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 같은 날 다른 일정 없이 색 없이 저장
        service.create(일정(사람(21L)), hr);

        // then: 첫째 후보는 건너뛰고 둘째 후보
        assertThat(저장된_일정().getColorHex()).isEqualTo(CalendarService.EVENT_COLORS.get(1));
    }

    // 기본 휴가 종류 색(파랑·초록·청록·하늘·주황·빨강·보라)과 후보 색이 모두 충분히 떨어져 있어야 기본 설치에서 하나도 빠지지 않는다
    // (2026-10-28 연차 색을 로고 파랑 #20529c 로 바꿔 후보 셋을 바꿨다).
    @Test
    void 일정_색_후보는_기본_휴가_종류_색과_모두_멀다() {
        // given: 기본 휴가 종류 색
        List<String> 기본_종류_색 = List.of("#20529c", "#22c55e", "#06b6d4", "#0ea5e9", "#f59e0b", "#ef4444", "#8b5cf6");

        // when & then: 모든 후보가 모든 종류 색과 기준 거리 이상
        for (String c : CalendarService.EVENT_COLORS) {
            for (String t : 기본_종류_색) {
                assertThat(CalendarService.colorDistance(c, t)).as(c + " vs " + t)
                        .isGreaterThanOrEqualTo(CalendarService.MIN_COLOR_DISTANCE);
            }
        }
    }

    // 수정할 때 색을 보내지 않으면 원래 색 그대로다(다른 일정이 생겼다고 색이 바뀌면 헷갈린다).
    @Test
    void 수정할_때_색을_비우면_그대로_둔다() {
        // given: 인사관리자가 만든 초록 일정
        CalendarEvent 기존 = 등록_일정(1L, 10L);
        ReflectionTestUtils.setField(기존, "colorHex", "#059669");
        when(events.findById(1L)).thenReturn(Optional.of(기존));

        // when: 색 없이 제목만 바꿔 저장
        service.update(1L, 일정(사람(21L)), hr);

        // then: 초록 그대로
        assertThat(기존.getColorHex()).isEqualTo("#059669");
    }

    // 전체 일정(참석 대상 비우기)은 전 직원 알림이 가므로 인사관리자 이상만(2026-10-26 사용자 결정).
    @Test
    void 팀장은_참석_대상을_비워_전체_일정을_만들_수_없다() {
        // when & then: 참석 대상 없이 저장하면 403, 저장 안 함
        assertThatThrownBy(() -> service.create(일정(CalendarDtos.Audience.EMPTY), 개발팀장))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        verify(events, never()).save(any());
    }

    // 팀장은 맡은 팀(하위 포함) 사람만 부를 수 있다(2026-10-26 사용자 결정 "맡은 팀 사람만").
    @Test
    void 팀장은_맡은_팀_밖_사람을_참석_대상으로_고를_수_없다() {
        // when & then: 개발팀장이 영업팀 박영업을 넣으면 403
        assertThatThrownBy(() -> service.create(일정(사람(22L)), 개발팀장))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("맡은 팀");
        verify(events, never()).save(any());
    }

    // 맡은 팀 사람만 고르면 저장된다(팀장도 범위 없이 일정을 만든다).
    @Test
    void 팀장은_맡은_팀_사람으로_일정을_만든다() {
        // given: 같은 날 다른 일정 없음
        when(events.findBetween(DAY, DAY)).thenReturn(List.of());

        // when: 개발팀장이 김개발 참석으로 저장
        service.create(일정(사람(21L)), 개발팀장);

        // then: 저장됨
        assertThat(저장된_일정().getCreatedBy()).isEqualTo(30L);
    }

    // 참석 대상이 있는 일정은 참석 대상이 아닌 직원에게 보이면 안 된다(범위 대신 참석 대상).
    @Test
    void 참석_대상이_아닌_직원에게는_보이지_않는다() {
        // given: 김개발만 참석하는 일정, 박영업이 캘린더를 연다
        캘린더(등록_일정(1L, 10L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(22L)).thenReturn(Optional.of(박영업));

        // when: 박영업의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(22L, Role.EMPLOYEE));

        // then: 보이지 않음
        assertThat(result).isEmpty();
    }

    // 참석 대상 본인에게는 보이고 "개인" 탭에 들어가도록 attending 이 켜진다(1명만 고른 일정도 같다).
    @Test
    void 참석_대상_본인에게는_보이고_참석으로_표시된다() {
        // given: 김개발만 참석하는 일정
        캘린더(등록_일정(1L, 10L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(21L)).thenReturn(Optional.of(김개발));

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
    void 상위_부서가_참석_팀이면_하위_팀_직원도_참석_대상이다() {
        // given: 본사 팀 참석 일정, 김개발(개발팀 ⊂ 본사)이 연다
        캘린더(등록_일정(1L, 10L), CalendarEventAttendee.department(1L, 1L));
        when(employees.findById(21L)).thenReturn(Optional.of(김개발));

        // when: 김개발의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(21L, Role.EMPLOYEE));

        // then: 보이고 참석 표시
        assertThat(result).singleElement().satisfies(e -> assertThat(e.attending()).isTrue());
    }

    // 만든 사람은 자기를 참석 대상에 넣지 않아도 자기 일정을 보고 고칠 수 있어야 한다.
    @Test
    void 만든_사람은_참석_대상이_아니어도_본다() {
        // given: 개발팀장이 만들고 김개발만 참석
        캘린더(등록_일정(1L, 30L), CalendarEventAttendee.employee(1L, 21L));
        when(employees.findById(30L)).thenReturn(Optional.empty());

        // when: 개발팀장의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, 개발팀장);

        // then: 보이고 고칠 수 있지만 참석 표시는 없음(개인 탭에는 안 나옴)
        assertThat(result).singleElement().satisfies(e -> {
            assertThat(e.editable()).isTrue();
            assertThat(e.attending()).isFalse();
        });
    }

    // 참석 대상이 없는 일정은 전체 일정이라 누구에게나 보인다(참석 표시는 없다).
    @Test
    void 참석_대상이_없으면_모두에게_보인다() {
        // given: 참석 대상 없는 일정
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(등록_일정(1L, 10L)));
        when(attendees.findByEventIdIn(List.of(1L))).thenReturn(List.of());

        // when: 박영업의 캘린더
        List<CalendarDtos.EventResponse> result = service.getEvents(DAY, DAY, user(22L, Role.EMPLOYEE));

        // then: 보이고 참석 표시 없음
        assertThat(result).singleElement().satisfies(e -> assertThat(e.attending()).isFalse());
    }

    // 고르기 창은 팀장에게 맡은 팀만 보여 줘야 저장 때 403 을 만나지 않는다.
    @Test
    void 선택지는_팀장에게_맡은_팀만_고를_수_있다고_알려_준다() {
        // given: 부서 목록·재직자는 비어 있어도 된다
        when(departments.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of());

        // when: 팀장과 인사관리자의 선택지
        CalendarDtos.AudienceOptions forLead = service.audienceOptions(개발팀장);
        CalendarDtos.AudienceOptions forHr = service.audienceOptions(hr);

        // then: 팀장은 개발팀(3)만, 인사관리자는 제한 없음
        assertThat(forLead.attendeeDepartmentIds()).containsExactly(3L);
        assertThat(forHr.attendeeDepartmentIds()).isNull();
    }

    // 2026-10-28 보안 점검 M1: 예전 형식은 범위만 검사해서, 맡은 부서 범위로 최상위 부서를 참석 대상에 넣으면
    // 전 직원에게 보이는 일정과 전 직원 앱 알림이 생겼다.
    @Test
    void 팀장이_예전_형식으로_맡지_않은_부서를_참석_대상에_넣어_등록하면_막는다() {
        // when & then: 개발팀장이 개발팀 범위 + 본사(최상위) 참석으로 등록하면 403
        assertThatThrownBy(() -> service.create(예전_일정(3L, 팀(1L)), 개발팀장))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정·참석 대상 저장도, 알림도 없다
        verify(events, never()).save(any());
        verify(attendees, never()).saveAll(anyList());
        verifyNoInteractions(announcements);
    }

    // 2026-10-28 보안 점검 M1: 수정(PUT)도 같은 구조라 이미 있는 부서 일정의 참석 대상을 최상위로 바꿀 수 있었다.
    @Test
    void 팀장이_예전_형식으로_맡지_않은_부서를_참석_대상에_넣어_수정하면_막는다() {
        // given: 개발팀장이 고칠 수 있는 개발팀 일정
        CalendarEvent 기존 = 부서_일정(1L, 3L, 30L);
        when(events.findById(1L)).thenReturn(Optional.of(기존));

        // when & then: 개발팀 범위 그대로, 참석 대상만 본사(최상위)로 바꾸면 403
        assertThatThrownBy(() -> service.update(1L, 예전_일정(3L, 팀(1L)), 개발팀장))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // then: 일정 내용·참석 대상 그대로, 알림 없음
        assertThat(기존.getTitle()).isEqualTo("분기 회의");
        verify(attendees, never()).deleteByEventId(any());
        verify(attendees, never()).saveAll(anyList());
        verifyNoInteractions(announcements);
    }

    // 2026-10-28 보안 점검 M1 수정이 정상 요청까지 막지 않는지: 맡은 팀 안의 참석 대상은 예전 형식이어도 된다.
    @Test
    void 팀장이_예전_형식으로_맡은_팀을_참석_대상에_넣으면_등록된다() {
        // given: 개발팀이 있는 팀이다
        when(departments.findAllById(List.of(3L))).thenReturn(List.of(개발팀));

        // when: 개발팀장이 개발팀 범위 + 개발팀 참석으로 등록
        service.create(예전_일정(3L, 팀(3L)), 개발팀장);

        // then: 개발팀 부서 일정으로 저장되고 참석 대상도 개발팀
        CalendarEvent saved = 저장된_일정();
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
    void 팀장이_예전_형식으로_참석_대상_없이_등록하면_예전처럼_된다() {
        // when: 개발팀장이 개발팀 범위로, 참석 대상 없이 등록
        service.create(예전_일정(3L, null), 개발팀장);

        // then: 개발팀 부서 일정으로 저장, 참석 대상 저장 없음, 범위 알림(예전 방식)
        CalendarEvent saved = 저장된_일정();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(saved.getDepartmentId()).isEqualTo(3L);
        verify(attendees, never()).saveAll(anyList());
        verify(announcements).event(any(), any(), any(), any());
    }

    // 위와 같은 경계: 참석 대상을 빈 목록으로 보내도 예전 형식이면 막지 않는다.
    @Test
    void 팀장이_예전_형식으로_빈_참석_대상을_보내도_예전처럼_된다() {
        // when: 개발팀장이 개발팀 범위 + 빈 참석 대상으로 등록
        service.create(예전_일정(3L, CalendarDtos.Audience.EMPTY), 개발팀장);

        // then: 개발팀 부서 일정으로 저장
        CalendarEvent saved = 저장된_일정();
        assertThat(saved.getScope()).isEqualTo(CalendarEventScope.DEPARTMENT);
        assertThat(saved.getDepartmentId()).isEqualTo(3L);
    }

    // --- helpers ---

    // 2026-11-05 범위(부서)를 보내는 예전 형식 "팀 회의"(안내 없음)
    private static CalendarDtos.CreateEvent 예전_일정(Long departmentId, CalendarDtos.Audience who) {
        return new CalendarDtos.CreateEvent("팀 회의", DAY, DAY, true, CalendarEventScope.DEPARTMENT, departmentId,
                null, null, null, null, who, null);
    }

    private static CalendarDtos.Audience 팀(Long id) {
        return new CalendarDtos.Audience(List.of(id), List.of());
    }

    // 부서 범위 등록 일정(2026-11-05)
    private static CalendarEvent 부서_일정(Long id, Long departmentId, Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY).allDay(true)
                .scope(CalendarEventScope.DEPARTMENT).departmentId(departmentId)
                .source(CalendarEventSource.ADMIN_EVENT).colorHex("#4f46e5").createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    // 2026-11-05 범위 없는 "분기 회의"(색 없음)
    private static CalendarDtos.CreateEvent 일정(CalendarDtos.Audience who) {
        return new CalendarDtos.CreateEvent("분기 회의", DAY, DAY, true, null, null, null,
                null, null, null, who, CalendarDtos.EventNotice.withoutMail());
    }

    private static CalendarDtos.Audience 사람(Long id) {
        return new CalendarDtos.Audience(List.of(), List.of(id));
    }

    // 기간 조회에 일정 하나와 그 참석 대상을 준다
    private void 캘린더(CalendarEvent event, CalendarEventAttendee... rows) {
        when(events.findBetween(DAY, DAY)).thenReturn(List.of(event));
        when(attendees.findByEventIdIn(List.of(event.getId()))).thenReturn(List.of(rows));
    }

    private CalendarEvent 저장된_일정() {
        ArgumentCaptor<CalendarEvent> captor = ArgumentCaptor.forClass(CalendarEvent.class);
        verify(events).save(captor.capture());
        return captor.getValue();
    }

    // 전체 범위 등록 일정(2026-11-05)
    private static CalendarEvent 등록_일정(Long id, Long createdBy) {
        CalendarEvent e = CalendarEvent.builder().title("분기 회의").startDate(DAY).endDate(DAY).allDay(true)
                .scope(CalendarEventScope.COMPANY).source(CalendarEventSource.ADMIN_EVENT).colorHex("#4f46e5")
                .createdBy(createdBy).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    private static Department 부서(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Employee 직원(Long id, String name, Department department) {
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
