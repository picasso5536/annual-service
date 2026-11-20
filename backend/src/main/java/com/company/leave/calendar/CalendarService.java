package com.company.leave.calendar;

import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventAttendee;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveTypeRepository;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.notification.AnnouncementMessenger.EventView;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CalendarService {

    private final CalendarEventRepository eventRepository;
    private final HolidayRepository holidayRepository;
    private final DepartmentRepository departmentRepository;
    private final LeaveRequestService leaveRequestService;
    private final AnnouncementMessenger announcementMessenger;

    /** 등록 일정의 등록자 이름 조회용. 없으면(단위 테스트) 이름을 비워 둔다 */
    private final EmployeeRepository employeeRepository;

    /** 참석 대상(V24). 없으면(예전 단위 테스트) 참석 대상을 저장·조회하지 않는다 */
    private final CalendarEventAttendeeRepository attendeeRepository;

    /** 일정 자동 색에서 피할 휴가 종류 색. 없으면(단위 테스트) 피하지 않는다 */
    private final LeaveTypeRepository leaveTypeRepository;

    /** 캘린더에 그릴 확정 휴직(2026-11-20). 없으면(예전 단위 테스트) 휴직을 그리지 않는다 */
    private final LeaveOfAbsenceRepository absenceRepository;

    /**
     * 등록 일정(관리자·팀장이 만든 일정)의 등록자 이름: 직원 ID → 이름. 캘린더에서 마우스를 올리면 보인다
     * (2026-10-21 사용자 요청). 휴가·공휴일은 해당 없음. 퇴사한 직원도 이름은 그대로 보인다.
     */
    private Map<Long, String> creatorNames(Collection<CalendarEvent> events) {
        if (employeeRepository == null) {
            return Map.of();
        }
        Set<Long> ids = events.stream()
                .filter(e -> e.getSource() == CalendarEventSource.ADMIN_EVENT && e.getCreatedBy() != null)
                .map(CalendarEvent::getCreatedBy)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Employee::getName, (a, b) -> a));
    }

    /** 등록 일정이면 등록자 이름, 휴가·공휴일 등은 null(휴가는 등록자가 아니라 휴가를 낸 사람이 제목에 있다). */
    private static String creatorOf(CalendarEvent e, Map<Long, String> creators) {
        return e.getSource() == CalendarEventSource.ADMIN_EVENT && e.getCreatedBy() != null
                ? creators.get(e.getCreatedBy()) : null;
    }

    /** 기간 내 사용자가 볼 수 있는 모든 일정(휴가/관리자이벤트/공휴일). */
    @Transactional(readOnly = true)
    public List<CalendarDtos.EventResponse> getEvents(LocalDate start, LocalDate end, UserPrincipal user) {
        boolean admin = isAdmin(user);
        Set<Long> myDepts = visibleDeptIds(user, admin);
        List<CalendarDtos.EventResponse> result = new ArrayList<>();

        List<CalendarEvent> inRange = eventRepository.findBetween(start, end);
        Attendance attendance = attendance(inRange, user);
        List<CalendarEvent> visible = inRange.stream()
                .filter(e -> isVisible(e, user, admin, myDepts, attendance))
                .toList();
        // 동료에게 숨긴 종류(병가·경조사 등)는 가린다(본인·관리자·맡은 팀장은 그대로)
        Map<Long, String> hiddenTitles = leaveRequestService.hiddenLeaveTitles(user.getId(), visible.stream()
                .filter(e -> e.getSource() == CalendarEventSource.LEAVE_REQUEST && e.getLeaveRequestId() != null)
                .map(CalendarEvent::getLeaveRequestId)
                .toList());
        Set<Long> ledDepts = admin ? Set.of() : ledDeptIds(user.getId());
        Map<Long, String> creators = creatorNames(visible);
        for (CalendarEvent e : visible) {
            boolean editable = e.getSource() == CalendarEventSource.ADMIN_EVENT && canEdit(e, user, admin, ledDepts);
            CalendarDtos.EventResponse event = CalendarDtos.EventResponse.fromEvent(e, editable, creatorOf(e, creators),
                    attendance.attending(e), attendance.departmentIds(e));
            String hiddenTitle = e.getLeaveRequestId() != null ? hiddenTitles.get(e.getLeaveRequestId()) : null;
            result.add(hiddenTitle != null ? event.withHiddenType(hiddenTitle) : event);
        }

        holidayRepository.findByDateBetweenOrderByDateAsc(start, end).forEach(h ->
                result.add(CalendarDtos.EventResponse.holiday(h.getId(), h.getName(), h.getDate())));

        result.addAll(absenceEvents(start, end, user, admin));
        return result;
    }

    /**
     * 기간과 겹치는 확정(승인) 휴직을 갱신 시작일·종료일 표시처럼 시작일·종료일 하루짜리 표시로(2026-11-20 사용자 요청: 기간 막대로 긋지 않는다).
     * 조회 범위 안에 든 날만 보낸다. 대기·반려·취소는 그리지 않는다. 휴가처럼 누구나 보지만 휴직 종류(육아휴직 등)는 본인과
     * 인사관리자·시스템 관리자에게만 보인다: 동료에게는 "이름 - 휴직 시작".
     */
    private List<CalendarDtos.EventResponse> absenceEvents(LocalDate start, LocalDate end, UserPrincipal user,
                                                           boolean admin) {
        if (absenceRepository == null) {
            return List.of();
        }
        List<CalendarDtos.EventResponse> events = new ArrayList<>();
        for (LeaveOfAbsence a : absenceRepository.findApprovedBetween(start, end)) {
            Employee employee = a.getEmployee();
            boolean showType = admin || employee.getId().equals(user.getId());
            String type = showType ? "(" + a.getTypeName() + ")" : "";
            if (!a.getStartDate().isBefore(start) && !a.getStartDate().isAfter(end)) {
                events.add(CalendarDtos.EventResponse.absenceMark("A" + a.getId() + "-start",
                        employee.getName() + " - 휴직 시작" + type, a.getStartDate(), employee.getDepartmentId(),
                        employee.getId()));
            }
            if (!a.getEndDate().equals(a.getStartDate())
                    && !a.getEndDate().isBefore(start) && !a.getEndDate().isAfter(end)) {
                events.add(CalendarDtos.EventResponse.absenceMark("A" + a.getId() + "-end",
                        employee.getName() + " - 휴직 종료" + type, a.getEndDate(), employee.getDepartmentId(),
                        employee.getId()));
            }
        }
        return events;
    }

    /**
     * 날짜 상세: 그날의 휴가(보이는 범위는 {@link LeaveRequestService#leavesOnDay}), 볼 수 있는 등록 일정, 공휴일 이름.
     */
    @Transactional(readOnly = true)
    public CalendarDtos.DayDetail getDay(LocalDate date, UserPrincipal user) {
        boolean admin = isAdmin(user);
        Set<Long> myDepts = visibleDeptIds(user, admin);
        List<CalendarEvent> inDay = eventRepository.findBetween(date, date);
        Attendance attendance = attendance(inDay, user);
        List<CalendarEvent> dayEvents = inDay.stream()
                .filter(e -> e.getSource() == CalendarEventSource.ADMIN_EVENT
                        && isVisible(e, user, admin, myDepts, attendance))
                .toList();
        Map<Long, String> creators = creatorNames(dayEvents);
        List<CalendarDtos.DayEvent> events = dayEvents.stream()
                .map(e -> CalendarDtos.DayEvent.from(e, creatorOf(e, creators)))
                .toList();
        List<String> holidayNames = holidayRepository.findByDateBetweenOrderByDateAsc(date, date).stream()
                .map(Holiday::getName)
                .toList();
        return new CalendarDtos.DayDetail(date,
                holidayNames.isEmpty() ? null : String.join(", ", holidayNames),
                leaveRequestService.leavesOnDay(user.getId(), date),
                events);
    }

    /**
     * 여러 묶음 일정 추가. 앱 알림은 묶음(일정)마다, 안내 메일(notice.sendMail)은 끝에 한 통만 보낸다.
     * 하나라도 걸리면 아무것도 저장하지 않는다(메일도 커밋 뒤에만 나간다).
     */
    @Transactional
    public List<CalendarDtos.EventResponse> createMany(CalendarDtos.CreateEvents req, UserPrincipal user) {
        validateNotice(req.notice(), user);
        List<DateSpan> spans = DateSpan.normalize(req.spans());
        List<CalendarDtos.EventResponse> created = new ArrayList<>();
        for (DateSpan span : spans) {
            try {
                created.add(save(req.toCreate(span), user, req.notice()));
            } catch (BusinessException ex) {
                throw span.label(ex, spans.size());
            }
        }
        sendMail(req.notice());
        return created;
    }

    /**
     * 일정 추가. notice 와 참석 대상이 모두 없으면 예전처럼 범위 전체에 알림·자동 메일, 참석 대상만 있으면 참석 대상에게 알림만, notice 가 있으면 참석 대상(없으면 범위)에 알림 +
     * 고르면 사용자가 쓴 안내 메일({@link #sendMail}).
     */
    @Transactional
    public CalendarDtos.EventResponse create(CalendarDtos.CreateEvent req, UserPrincipal user) {
        validateNotice(req.notice(), user);
        CalendarDtos.EventResponse created = save(req, user, req.notice());
        sendMail(req.notice());
        return created;
    }

    /** 등록 한 건: 검사 → 저장(제목·기간·시각·상세 내용·참석 대상) → 앱 알림. 메일은 부르는 쪽이 보낸다 */
    private CalendarDtos.EventResponse save(CalendarDtos.CreateEvent req, UserPrincipal user,
                                            CalendarDtos.EventNotice notice) {
        boolean legacy = req.scope() != null;
        if (legacy && req.scope() == CalendarEventScope.DEPARTMENT && req.departmentId() == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "부서 일정은 부서를 지정해야 합니다.");
        }
        if (req.endDate().isBefore(req.startDate())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종료일이 시작일보다 빠릅니다.");
        }
        validateTimes(req.startDate(), req.endDate(), req.startTime(), req.endTime());
        if (legacy) {
            authorizeScope(user, req.scope(), req.departmentId());
            authorizeLegacyAttendees(user, req.attendees());
        } else {
            authorizeAttendees(user, req.attendees());
        }
        validateAudience(req.attendees(), "참석 대상");
        // 범위 없는 요청(2026-10-26 화면)은 "전체"로 두고 참석 대상이 보이는 사람을 정한다(isVisible)
        CalendarEventScope scope = legacy ? req.scope() : CalendarEventScope.COMPANY;
        String color = req.colorHex() != null ? req.colorHex()
                : legacy ? DEFAULT_COLOR : autoColor(req.startDate(), req.endDate());
        CalendarEvent event = CalendarEvent.builder()
                .title(req.title())
                .startDate(req.startDate())
                .endDate(req.endDate())
                .allDay(req.allDay())
                .scope(scope)
                .source(CalendarEventSource.ADMIN_EVENT)
                .colorHex(color)
                .departmentId(scope == CalendarEventScope.DEPARTMENT ? req.departmentId() : null)
                .createdBy(user.getId())
                .build();
        event.updateContent(req.content());
        event.updateTimes(req.startTime(), req.endTime());
        eventRepository.save(event);
        replaceAttendees(event, req.attendees());
        announce(Change.CREATED, view(event), null, req.attendees(), notice, true, user.getId());
        return CalendarDtos.EventResponse.fromEvent(event, true);
    }

    /**
     * 일정 등록 화면의 범위 선택지(개인 일정 제외).
     * 관리자는 "전체 일정" + 모든 부서, 팀장은 맡은 부서(하위 포함)만. 부서는 부서 관리 트리 순서(상위 다음 하위,
     * 같은 단계는 정렬순서·이름순). 팀장의 부서 범위는 저장 시 검사({@link #authorizeScope})와 같은 기준이다.
     */
    @Transactional(readOnly = true)
    public List<CalendarDtos.EventScopeOption> eventScopes(UserPrincipal user) {
        boolean admin = isAdmin(user);
        Set<Long> allowed = admin ? null : ledDeptIds(user.getId());
        List<CalendarDtos.EventScopeOption> options = new ArrayList<>();
        if (admin) {
            options.add(new CalendarDtos.EventScopeOption(CalendarEventScope.COMPANY, null, "전체 일정"));
        }
        for (Department d : departmentsInTreeOrder()) {
            if (allowed == null || allowed.contains(d.getId())) {
                options.add(new CalendarDtos.EventScopeOption(
                        CalendarEventScope.DEPARTMENT, d.getId(), d.getName() + " 일정"));
            }
        }
        return options;
    }

    /** 부서 관리 트리와 같은 순서: 최상위부터 깊이 우선, 같은 부모 아래는 정렬순서·이름순. */
    private List<Department> departmentsInTreeOrder() {
        List<Department> sorted = departmentRepository.findAllByOrderBySortOrderAscNameAsc();
        Map<Long, List<Department>> children = new HashMap<>();
        List<Department> roots = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        sorted.forEach(d -> ids.add(d.getId()));
        for (Department d : sorted) {
            Long parentId = d.getParentId();
            if (parentId == null || !ids.contains(parentId)) {
                roots.add(d);
            } else {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(d);
            }
        }
        List<Department> ordered = new ArrayList<>(sorted.size());
        Deque<Department> stack = new ArrayDeque<>();
        for (int i = roots.size() - 1; i >= 0; i--) {
            stack.push(roots.get(i));
        }
        while (!stack.isEmpty()) {
            Department d = stack.pop();
            ordered.add(d);
            List<Department> kids = children.getOrDefault(d.getId(), List.of());
            for (int i = kids.size() - 1; i >= 0; i--) {
                stack.push(kids.get(i));
            }
        }
        return ordered;
    }

    /**
     * 일정 수정. 범위(scope)를 보내는 예전 요청은 인사관리자 이상만 쓸 수 있다(화면은 범위를 보내지 않는다).
     * 팀장의 예전 요청을 받으면, 참석 대상이 있어 "전체"로 저장된 자기 일정을 맡은 부서 범위 + 빈 참석 대상으로 고쳐
     * 알림이 바뀌기 전 범위(전체)로 나가, 재직자 전원에게 팀장이 쓴 제목의 알림·회사 양식 메일을 보낼 수 있었다(2026-11-12 점검 M1).
     */
    @Transactional
    public CalendarDtos.EventResponse update(Long id, CalendarDtos.CreateEvent req, UserPrincipal user) {
        boolean legacy = req.scope() != null;
        if (legacy && req.scope() == CalendarEventScope.DEPARTMENT && req.departmentId() == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "부서 일정은 부서를 지정해야 합니다.");
        }
        if (req.endDate().isBefore(req.startDate())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종료일이 시작일보다 빠릅니다.");
        }
        validateNotice(req.notice(), user);
        CalendarEvent event = getEditableAdminEvent(id, user);
        if (legacy && !isAdmin(user)) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "범위를 정해 일정을 고치는 것은 인사관리자만 할 수 있습니다. 화면을 새로 고친 뒤 참석 대상을 골라 저장해 주세요.");
        }
        if (legacy) {
            authorizeScope(user, req.scope(), req.departmentId());
            authorizeLegacyAttendees(user, req.attendees());
        } else {
            authorizeAttendees(user, req.attendees() != null ? req.attendees() : attendeesOf(event));
        }
        validateAudience(req.attendees(), "참석 대상");
        EventView before = view(event);
        Snapshot beforeAll = snapshot(event);
        CalendarEventScope scope = legacy ? req.scope() : CalendarEventScope.COMPANY;
        event.update(req.title(), req.startDate(), req.endDate(), req.allDay(),
                scope,
                req.colorHex() != null ? req.colorHex() : event.getColorHex(),
                scope == CalendarEventScope.DEPARTMENT ? req.departmentId() : null);
        // 예전 요청(안내 없음)은 상세 내용·시각을 건드리지 않는다. 안내 창을 거친 요청은 메일 창의 내용·시각을 늘 보낸다
        if (req.notice() != null) {
            validateTimes(req.startDate(), req.endDate(), req.startTime(), req.endTime());
            event.updateContent(req.content());
            event.updateTimes(req.startTime(), req.endTime());
        }
        replaceAttendees(event, req.attendees());
        // 알림은 바뀐 뒤 참석 대상(없으면 범위 전·후)에게. 바뀐 것이 없으면 알림은 보내지 않는다(고른 메일은 보낸다)
        announce(Change.UPDATED, view(event), before, attendeesOf(event), req.notice(),
                !beforeAll.equals(snapshot(event)), user.getId());
        sendMail(req.notice());
        return CalendarDtos.EventResponse.fromEvent(event, true);
    }

    /** 일정 삭제(예전 요청: 범위 전체에 알림·자동 메일). */
    @Transactional
    public void delete(Long id, UserPrincipal user) {
        delete(id, user, null);
    }

    /**
     * 일정 삭제. notice 가 있으면 참석 대상(없으면 범위)에 알림 + 고르면 사용자가 쓴 삭제 안내 메일.
     * 참석 대상은 일정과 함께 지워지므로 지우기 전에 읽는다.
     */
    @Transactional
    public void delete(Long id, UserPrincipal user, CalendarDtos.EventNotice notice) {
        validateNotice(notice, user);
        CalendarEvent event = getEditableAdminEvent(id, user);
        CalendarDtos.Audience attendees = attendeesOf(event);
        if (attendeeRepository != null) {
            attendeeRepository.deleteByEventId(event.getId());
        }
        eventRepository.delete(event);
        announce(Change.DELETED, view(event), null, attendees, notice, true, user.getId());
        sendMail(notice);
    }

    /**
     * 일정 상세(상세 내용·등록한 사람·참석 대상 이름). 등록 일정이고 캘린더에서 볼 수 있는 일정만 준다.
     * 일정을 누르면 보는 창과 수정 창이 함께 쓴다(2026-10-26: 일정을 볼 수 있는 사람은 누구나 상세 내용을 본다).
     */
    @Transactional(readOnly = true)
    public CalendarDtos.EventDetail getDetail(Long id, UserPrincipal user) {
        CalendarEvent e = eventRepository.findById(id)
                .filter(ev -> ev.getSource() == CalendarEventSource.ADMIN_EVENT)
                .orElseThrow(() -> new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND));
        boolean admin = isAdmin(user);
        if (!isVisible(e, user, admin, visibleDeptIds(user, admin), attendance(List.of(e), user))) {
            throw new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND);
        }
        boolean editable = canEdit(e, user, admin, admin ? Set.of() : ledDeptIds(user.getId()));
        String createdByName = e.getCreatedBy() == null ? null : creatorNames(List.of(e)).get(e.getCreatedBy());
        return new CalendarDtos.EventDetail("E" + e.getId(), e.getTitle(), e.getStartDate(), e.getEndDate(),
                e.getStartTime(), e.getEndTime(), e.getContent(), createdByName, e.getScope(),
                e.getDepartmentId(), e.getColorHex(), e.isAllDay(), editable, attendeeItems(e));
    }

    /**
     * 참석 대상·메일 받는 사람 고르기 선택지: 모든 부서(트리 순서)와 재직자(퇴사자·관리 전용 계정 제외, 이름순).
     * 이름·팀·직위와 소속 부서 id 만 준다(이메일 없음).
     */
    @Transactional(readOnly = true)
    public CalendarDtos.AudienceOptions audienceOptions() {
        return audienceOptions(null);
    }

    /**
     * {@link #audienceOptions()} + 참석 대상으로 고를 수 있는 부서: 팀장은 맡은 부서와 하위({@link #authorizeAttendees} 와 같은
     * 기준), 인사관리자 이상이거나 user 가 없으면 제한 없음(null).
     */
    @Transactional(readOnly = true)
    public CalendarDtos.AudienceOptions audienceOptions(UserPrincipal user) {
        List<CalendarDtos.AudienceDepartment> departments = departmentsInTreeOrder().stream()
                .map(d -> new CalendarDtos.AudienceDepartment(d.getId(), d.getName(), d.getParentId()))
                .toList();
        List<CalendarDtos.AudienceEmployee> employees = employeeRepository == null ? List.of()
                : employeeRepository.findByStatus(EmployeeStatus.ACTIVE).stream()
                        .filter(e -> !e.isSystemAccount())
                        .sorted(Comparator.comparing(Employee::getName))
                        .map(e -> new CalendarDtos.AudienceEmployee(e.getId(), e.getName(), e.getTeamNames(),
                                e.getPosition(), e.getMemberDepartmentIds()))
                        .toList();
        List<Long> attendeeDepartmentIds = user == null || isAdmin(user) ? null
                : ledDeptIds(user.getId()).stream().sorted().toList();
        return new CalendarDtos.AudienceOptions(departments, employees, attendeeDepartmentIds);
    }

    // --- V24: 참석 대상·안내 ---

    /** 변경 알림을 보낼지 가리는 전체 내용(제목·기간·범위 + 시각·상세 내용 + 참석 대상) */
    private record Snapshot(EventView view, LocalTime startTime, LocalTime endTime, String content,
                            Set<Long> departmentIds, Set<Long> employeeIds) {
    }

    private Snapshot snapshot(CalendarEvent e) {
        CalendarDtos.Audience a = attendeesOf(e);
        return new Snapshot(view(e), e.getStartTime(), e.getEndTime(), e.getContent(),
                Set.copyOf(a.departments()), Set.copyOf(a.employees()));
    }

    /** 시각: 끝 시각만은 안 되고, 하루 일정이면 끝 시각이 시작 시각보다 늦어야 한다(V30) */
    private static void validateTimes(LocalDate startDate, LocalDate endDate, LocalTime startTime, LocalTime endTime) {
        if (endTime != null && startTime == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "끝 시각만 정할 수 없습니다. 시작 시각을 먼저 골라 주세요.");
        }
        if (startTime != null && endTime != null && startDate.equals(endDate) && !endTime.isAfter(startTime)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "끝 시각은 시작 시각보다 늦어야 합니다.");
        }
    }

    /**
     * 알림 보내기. 참석 대상이 없고 notice 도 없으면 예전 범위 요청이라 {@link AnnouncementMessenger#event}(범위 전체에
     * 알림·자동 메일, 내용이 같으면 안 보냄). 그 밖에는 참석 대상(없으면 범위)에 앱 알림만(changed 일 때). 메일은 {@link #sendMail}.
     * <p>참석 대상이 있으면 notice 가 없어도 참석 대상에게만 알린다. 범위 없는 일정은 "전체"로 저장되므로, 예전처럼 범위로
     * 보내면 팀장이 API 로 notice 를 빼고 팀원 한 명 참석 일정을 만들어 재직자 전원에게 알림·메일을 보낼 수 있었다
     * (2026-11-10 점검 M1). 참석 대상이 정해졌는데 받을 사람이 없으면(퇴사자뿐 등) 범위로 넓히지 않고 보내지 않는다.
     */
    private void announce(Change change, EventView now, EventView before, CalendarDtos.Audience attendees,
                          CalendarDtos.EventNotice notice, boolean changed, Long actorId) {
        boolean hasAttendees = attendees != null && !attendees.isEmpty();
        if (notice == null && !hasAttendees) {
            announcementMessenger.event(change, now, before, actorId);
            return;
        }
        if (!changed) {
            return;
        }
        List<Employee> people = hasAttendees
                ? announcementMessenger.resolve(attendees.departments(), attendees.employees())
                : List.of();
        if (hasAttendees && people.isEmpty()) {
            return;
        }
        announcementMessenger.eventNotifications(change, now, before, people, actorId);
    }

    /** 사용자가 쓴 안내 메일(notice.sendMail). 저장과 같은 트랜잭션이 커밋된 뒤 숨은 참조 한 통으로 나간다 */
    private void sendMail(CalendarDtos.EventNotice notice) {
        if (notice == null || !notice.sendMail()) {
            return;
        }
        announcementMessenger.composedMail(notice.subject(), notice.body(), notice.recipients().departments(),
                notice.recipients().employees());
    }

    /**
     * 메일을 보내기로 했으면 제목·내용·받는 사람이 있어야 한다. 저장보다 먼저 본다.
     * 팀장은 받는 사람도 참석 대상과 같이 맡은 팀(하위 포함)과 그 소속 사람만 고를 수 있다: 팀·사용자가 있는지만 보면
     * 팀장이 최상위 부서를 받는 사람에 넣어 직접 쓴 메일을 회사 메일 서식으로 재직자 전원에게 보낼 수 있었다
     * (2026-10-28 보안 점검 M4, 사용자 결정). 인사관리자 이상은 제한 없다.
     */
    private void validateNotice(CalendarDtos.EventNotice notice, UserPrincipal user) {
        if (notice == null || !notice.sendMail()) {
            return;
        }
        if (notice.subject() == null || notice.subject().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "메일 제목을 입력해 주세요.");
        }
        if (notice.body() == null || notice.body().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "메일 내용을 입력해 주세요.");
        }
        if (notice.recipients() == null || notice.recipients().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "메일 받는 사람을 골라 주세요.");
        }
        if (!isAdmin(user)) {
            requireLedTeams(user, notice.recipients(), "맡은 팀(하위 포함) 사람에게만 안내 메일을 보낼 수 있습니다.");
        }
        validateAudience(notice.recipients(), "메일 받는 사람");
    }

    /** 없는 팀·사용자를 고른 요청은 막는다(지워진 뒤 열려 있던 화면 등) */
    private void validateAudience(CalendarDtos.Audience audience, String what) {
        if (audience == null || audience.isEmpty()) {
            return;
        }
        List<Long> deptIds = audience.departments();
        if (!deptIds.isEmpty() && departmentRepository.findAllById(deptIds).size() != deptIds.size()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    what + "에 없는 팀이 있습니다. 화면을 새로 고친 뒤 다시 골라 주세요.");
        }
        List<Long> empIds = audience.employees();
        if (employeeRepository != null && !empIds.isEmpty()
                && employeeRepository.findAllById(empIds).size() != empIds.size()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    what + "에 없는 사용자가 있습니다. 화면을 새로 고친 뒤 다시 골라 주세요.");
        }
    }

    /** 참석 대상을 요청 내용으로 바꾼다. attendees 가 null 이면(예전 요청) 그대로 둔다 */
    private void replaceAttendees(CalendarEvent event, CalendarDtos.Audience attendees) {
        if (attendeeRepository == null || attendees == null) {
            return;
        }
        attendeeRepository.deleteByEventId(event.getId());
        List<CalendarEventAttendee> rows = new ArrayList<>();
        attendees.departments().forEach(d -> rows.add(CalendarEventAttendee.department(event.getId(), d)));
        attendees.employees().forEach(e -> rows.add(CalendarEventAttendee.employee(event.getId(), e)));
        attendeeRepository.saveAll(rows);
    }

    private CalendarDtos.Audience attendeesOf(CalendarEvent event) {
        if (attendeeRepository == null || event.getId() == null) {
            return CalendarDtos.Audience.EMPTY;
        }
        List<CalendarEventAttendee> rows = attendeeRepository.findByEventIdOrderByIdAsc(event.getId());
        return new CalendarDtos.Audience(
                rows.stream().map(CalendarEventAttendee::getDepartmentId).filter(Objects::nonNull).toList(),
                rows.stream().map(CalendarEventAttendee::getEmployeeId).filter(Objects::nonNull).toList());
    }

    /** 참석 대상 이름(팀 → 사용자 순, 저장한 순서). 지운 팀·사용자는 빠진다 */
    private List<CalendarDtos.AudienceItem> attendeeItems(CalendarEvent event) {
        CalendarDtos.Audience a = attendeesOf(event);
        List<CalendarDtos.AudienceItem> items = new ArrayList<>();
        if (!a.departments().isEmpty()) {
            Map<Long, String> deptNames = departmentRepository.findAllById(a.departments()).stream()
                    .collect(Collectors.toMap(Department::getId, Department::getName, (x, y) -> x));
            a.departments().stream().filter(deptNames::containsKey).forEach(id -> items.add(
                    new CalendarDtos.AudienceItem(CalendarDtos.AudienceType.DEPARTMENT, id, deptNames.get(id))));
        }
        if (employeeRepository != null && !a.employees().isEmpty()) {
            Map<Long, String> names = employeeRepository.findAllById(a.employees()).stream()
                    .collect(Collectors.toMap(Employee::getId, Employee::getName, (x, y) -> x));
            a.employees().stream().filter(names::containsKey).forEach(id -> items.add(
                    new CalendarDtos.AudienceItem(CalendarDtos.AudienceType.EMPLOYEE, id, names.get(id))));
        }
        return items;
    }

    private CalendarEvent getEditableAdminEvent(Long id, UserPrincipal user) {
        CalendarEvent event = eventRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND));
        if (event.getSource() != CalendarEventSource.ADMIN_EVENT) {
            throw new BusinessException(ErrorCode.CONFLICT, "휴가/공휴일 일정은 직접 수정할 수 없습니다.");
        }
        boolean admin = isAdmin(user);
        if (!canEdit(event, user, admin, admin ? Set.of() : ledDeptIds(user.getId()))) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return event;
    }

    /**
     * 등록 일정을 고치거나 지울 수 있는지. 부서 일정은 지금 그 부서를 맡은 팀장(상위 부서 팀장 포함)과 관리자만:
     * 등록 검사({@link #authorizeScope})와 같은 기준이라, 만든 사람이라도 그 부서를 더 맡지 않으면 못 고친다(오류 분석 L12).
     * 전사·개인 일정은 관리자와 만든 사람.
     */
    private static boolean canEdit(CalendarEvent e, UserPrincipal user, boolean admin, Set<Long> ledDepts) {
        if (admin) {
            return true;
        }
        if (e.getScope() == CalendarEventScope.DEPARTMENT) {
            return e.getDepartmentId() != null && ledDepts.contains(e.getDepartmentId());
        }
        return e.getCreatedBy() != null && e.getCreatedBy().equals(user.getId());
    }

    /** 일정 추가·변경·삭제 알림·메일에 쓰는 내용(받는 사람은 범위로 정해진다). */
    private static EventView view(CalendarEvent e) {
        return new EventView(e.getTitle(), e.getStartDate(), e.getEndDate(), e.getScope(), e.getDepartmentId());
    }

    /**
     * 부서 일정을 볼 수 있는 부서: 내 부서와 그 위 상위 부서들(예: 1팀 → 1팀·경영지원팀·회사).
     * 팀장은 맡은 부서(여러 팀이면 모두, 동시 소속)와 그 상위 부서, 하위 부서도 본다: 하위 부서에 등록한 일정을 본인이 보고
     * 고칠 수 있어야 한다.
     */
    private Set<Long> visibleDeptIds(UserPrincipal user, boolean admin) {
        Set<Long> ids = selfAndAncestorDeptIds(user);
        if (!admin) {
            for (Department led : departmentRepository.findByLeadId(user.getId())) {
                led.selfAndAncestors().forEach(d -> ids.add(d.getId()));
            }
            ids.addAll(ledDeptIds(user.getId()));
        }
        return ids;
    }

    /**
     * 참석 대상이 있는 등록 일정은 참석 대상(팀은 하위 포함)·만든 사람·관리자에게만 보인다(2026-10-26 사용자 결정: 범위 대신
     * 참석 대상). 그 밖은 범위로 본다: 전체 일정은 모두, 부서 일정은 {@link #visibleDeptIds} 의 부서 것만.
     */
    private boolean isVisible(CalendarEvent e, UserPrincipal user, boolean admin, Set<Long> myDepts,
                              Attendance attendance) {
        if (e.getSource() == CalendarEventSource.ADMIN_EVENT && attendance.has(e)) {
            return admin || user.getId().equals(e.getCreatedBy()) || attendance.attending(e);
        }
        return switch (e.getScope()) {
            case COMPANY -> true;
            case DEPARTMENT -> admin || myDepts.contains(e.getDepartmentId());
            case PERSONAL -> admin
                    || (e.getEmployeeId() != null && e.getEmployeeId().equals(user.getId()));
        };
    }

    private boolean isAdmin(UserPrincipal user) {
        return user.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SYSTEM_ADMIN")
                        || a.getAuthority().equals("ROLE_HR_ADMIN"));
    }

    /**
     * 일정 scope 등록/수정 권한 검증.
     * - 개인(PERSONAL): 누구도 등록·변경할 수 없다. 화면에 없는 선택지이고, 저장해도 본인 표시에 쓰는 employeeId 를
     *   채우지 않아 본인에게조차 보이지 않는다(오류 분석 L11).
     * - 관리자: 전사·부서 허용
     * - 팀장 등 비관리자: 전사(COMPANY) 금지, 부서(DEPARTMENT)는 본인이 리드하는 부서(하위 포함)만
     */
    private void authorizeScope(UserPrincipal user, CalendarEventScope scope, Long departmentId) {
        if (scope == CalendarEventScope.PERSONAL) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "개인 일정은 등록할 수 없습니다. 전사 또는 부서 일정을 골라 주세요.");
        }
        if (isAdmin(user)) {
            return;
        }
        switch (scope) {
            case COMPANY -> throw new BusinessException(ErrorCode.FORBIDDEN,
                    "전사 일정은 관리자만 등록할 수 있습니다.");
            case DEPARTMENT -> {
                if (departmentId == null || !ledDeptIds(user.getId()).contains(departmentId)) {
                    throw new BusinessException(ErrorCode.FORBIDDEN,
                            "담당(하위 포함) 부서의 일정만 등록할 수 있습니다.");
                }
            }
            case PERSONAL -> { /* 위에서 막았다 */ }
        }
    }

    /** 해당 사용자가 리드하는 부서 + 그 하위 부서 id 집합. */
    /** 내 부서와 상위 부서 id(순환이 있어도 멈춘다). 부서가 없으면 빈 집합. */
    private Set<Long> selfAndAncestorDeptIds(UserPrincipal user) {
        Set<Long> ids = new HashSet<>();
        if (user.getDepartmentId() == null) {
            return ids;
        }
        Department d = departmentRepository.findById(user.getDepartmentId()).orElse(null);
        while (d != null && ids.add(d.getId())) {
            d = d.getParent();
        }
        return ids;
    }

    /** 예전 요청(범위 있음)에서 색을 비웠을 때의 색 */
    static final String DEFAULT_COLOR = "#4f46e5";

    /** 자동으로 고르는 일정 색(공휴일 빨강과 겹치지 않는 진한 색). 앞에 있을수록 먼저 쓴다 */
    /**
     * 일정 자동 색 후보. 기본 휴가 종류 색(파랑·초록·하늘·주황·빨강·보라)과 멀리 떨어진 진한 색들이다
     * (2026-10-27 사용자 요청: 예전 목록은 연차와 같은 #4f46e5 를 첫 색으로 써서 휴가 막대와 헷갈렸다.
     * 2026-10-28 연차 기본 색을 로고 파랑 #20529c 로 바꾸면서 가까워진 청록·남색·회청색을 짙은 청록·짙은 보라·짙은 회색으로).
     */
    static final List<String> EVENT_COLORS = List.of(
            "#134e4a", "#c026d3", "#a16207", "#581c87", "#be123c", "#65a30d", "#374151", "#78350f");

    /** 휴가 종류 색과 이보다 가까우면(redmean 색 거리) 비슷해 보인다고 보고 일정 색으로 쓰지 않는다 */
    static final double MIN_COLOR_DISTANCE = 120;

    /**
     * 새 일정 색: 사용 중인 휴가 종류 색과 비슷한 색은 빼고(인사관리자가 종류 색을 바꿔도 따라간다, 다 빠지면 전체 후보),
     * 같은 기간에 걸친 다른 등록 일정이 가장 적게 쓴 색(같으면 목록 앞쪽). 달력에서 나란히 놓인 일정끼리, 그리고 휴가
     * 막대와 색이 겹치지 않게 한다(2026-10-26 사용자 요청: 색상 칸을 없애고 자동, 2026-10-27: 휴가 종류와 안 겹치게).
     */
    private String autoColor(LocalDate start, LocalDate end) {
        Map<String, Long> used = eventRepository.findBetween(start, end).stream()
                .filter(e -> e.getSource() == CalendarEventSource.ADMIN_EVENT && e.getColorHex() != null)
                .collect(Collectors.groupingBy(e -> e.getColorHex().toLowerCase(), Collectors.counting()));
        List<String> typeColors = leaveTypeRepository == null ? List.of()
                : leaveTypeRepository.findByActiveTrueOrderBySortOrderAscIdAsc().stream()
                        .map(LeaveType::getColorHex).filter(Objects::nonNull).toList();
        List<String> apart = EVENT_COLORS.stream()
                .filter(c -> typeColors.stream().allMatch(t -> colorDistance(c, t) >= MIN_COLOR_DISTANCE))
                .toList();
        return (apart.isEmpty() ? EVENT_COLORS : apart).stream()
                .min(Comparator.comparingLong(c -> used.getOrDefault(c, 0L)))
                .orElse(DEFAULT_COLOR);
    }

    /** 두 색(#rrggbb)의 redmean 거리: 사람 눈에 비슷해 보이는 정도를 RGB 로 어림한다. 형식이 틀리면 아주 먼 것으로 본다 */
    static double colorDistance(String a, String b) {
        int[] x = rgb(a);
        int[] y = rgb(b);
        if (x == null || y == null) {
            return Double.MAX_VALUE;
        }
        double rm = (x[0] + y[0]) / 2.0;
        int dr = x[0] - y[0];
        int dg = x[1] - y[1];
        int db = x[2] - y[2];
        return Math.sqrt((2 + rm / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rm) / 256) * db * db);
    }

    private static int[] rgb(String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) {
            return null;
        }
        return new int[] {Integer.parseInt(hex.substring(1, 3), 16), Integer.parseInt(hex.substring(3, 5), 16),
                Integer.parseInt(hex.substring(5, 7), 16)};
    }

    /**
     * 범위 없는 요청(과 참석 대상이 있는 예전 요청, {@link #authorizeLegacyAttendees})의 참석 대상 권한. 인사관리자 이상은 누구든(비우면 전체 일정), 팀장은 맡은 부서(하위 포함)의 팀과
     * 그 소속 사람만 고를 수 있고 비울 수 없다(2026-10-26 사용자 결정).
     */
    private void authorizeAttendees(UserPrincipal user, CalendarDtos.Audience attendees) {
        if (isAdmin(user)) {
            return;
        }
        if (attendees == null || attendees.isEmpty()) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "전체 일정은 인사관리자만 등록할 수 있습니다. 참석 대상을 골라 주세요.");
        }
        requireLedTeams(user, attendees, "맡은 팀(하위 포함) 사람만 참석 대상으로 고를 수 있습니다.");
    }

    /**
     * 고른 팀이 모두 맡은 부서(하위 포함)이고 고른 사람이 모두 그 부서 중 한 곳에 속하는지. 아니면 403(message).
     * 참석 대상({@link #authorizeAttendees})과 메일 받는 사람({@link #validateNotice})이 같은 기준으로 쓴다.
     * 없는 사용자는 여기서 빠지고 {@link #validateAudience} 가 "새로 고친 뒤 다시" 안내로 막는다.
     */
    private void requireLedTeams(UserPrincipal user, CalendarDtos.Audience audience, String message) {
        Set<Long> led = ledDeptIds(user.getId());
        boolean outside = audience.departments().stream().anyMatch(d -> !led.contains(d));
        if (!outside && employeeRepository != null && !audience.employees().isEmpty()) {
            outside = employeeRepository.findAllById(audience.employees()).stream()
                    .anyMatch(emp -> emp.getMemberDepartmentIds().stream().noneMatch(led::contains));
        }
        if (outside) {
            throw new BusinessException(ErrorCode.FORBIDDEN, message);
        }
    }

    /**
     * 범위 있는 예전 요청의 참석 대상 권한. 참석 대상이 있으면 범위 없는 요청과 같이 맡은 팀(하위 포함)만 고를 수 있다:
     * 범위 검사만 하면 팀장이 맡은 부서 범위로 최상위 부서를 참석 대상에 넣어 전 직원 일정·알림을 만들 수 있었다
     * (2026-10-28 보안 점검 M1). 참석 대상이 없거나 비었으면 예전처럼 범위 검사({@link #authorizeScope})만 한다.
     */
    private void authorizeLegacyAttendees(UserPrincipal user, CalendarDtos.Audience attendees) {
        if (attendees != null && !attendees.isEmpty()) {
            authorizeAttendees(user, attendees);
        }
    }

    /**
     * 기간 일정들의 참석 대상과, 보는 사람이 참석 대상인지. 팀 참석 대상은 하위 팀까지라 내 소속 부서(팀장은 맡은 부서 모두)나
     * 그 상위 부서가 참석 팀이면 참석 대상이다.
     */
    private Attendance attendance(Collection<CalendarEvent> events, UserPrincipal user) {
        List<Long> ids = events.stream()
                .filter(e -> e.getSource() == CalendarEventSource.ADMIN_EVENT && e.getId() != null)
                .map(CalendarEvent::getId)
                .toList();
        if (attendeeRepository == null || ids.isEmpty()) {
            return Attendance.NONE;
        }
        Map<Long, List<CalendarEventAttendee>> byEvent = attendeeRepository.findByEventIdIn(ids).stream()
                .collect(Collectors.groupingBy(CalendarEventAttendee::getEventId));
        if (byEvent.isEmpty()) {
            return Attendance.NONE;
        }
        List<Long> attendeeEmployees = byEvent.values().stream().flatMap(List::stream)
                .map(CalendarEventAttendee::getEmployeeId).filter(Objects::nonNull).distinct().toList();
        Map<Long, List<Long>> memberDepts = employeeRepository == null || attendeeEmployees.isEmpty() ? Map.of()
                : employeeRepository.findAllById(attendeeEmployees).stream()
                        .collect(Collectors.toMap(Employee::getId, Employee::getMemberDepartmentIds, (a, b) -> a));
        return new Attendance(byEvent, memberDepts, user.getId(), myDeptChain(user));
    }

    /** 내 소속 부서(팀장은 맡은 부서 모두)와 그 상위 부서 id. 직원 저장소가 없으면(단위 테스트) 대표 부서와 상위 */
    private Set<Long> myDeptChain(UserPrincipal user) {
        Employee me = employeeRepository == null ? null : employeeRepository.findById(user.getId()).orElse(null);
        if (me == null) {
            return selfAndAncestorDeptIds(user);
        }
        Set<Long> ids = new HashSet<>();
        me.getMemberDepartments().forEach(d -> d.selfAndAncestors().forEach(a -> ids.add(a.getId())));
        return ids;
    }

    /** {@link #attendance} 결과: 일정 id → 참석 대상 줄, 참석한 사람 → 소속 부서, 보는 사람과 그 부서·상위 부서 */
    private record Attendance(Map<Long, List<CalendarEventAttendee>> byEvent, Map<Long, List<Long>> memberDepts,
                              Long me, Set<Long> myDeptChain) {
        static final Attendance NONE = new Attendance(Map.of(), Map.of(), null, Set.of());

        boolean has(CalendarEvent e) {
            return byEvent.containsKey(e.getId());
        }

        /** 보는 사람이 이 일정의 참석 대상인지(사람으로, 또는 내 부서·상위 부서가 참석 팀) */
        boolean attending(CalendarEvent e) {
            return byEvent.getOrDefault(e.getId(), List.of()).stream().anyMatch(a ->
                    (a.getEmployeeId() != null && a.getEmployeeId().equals(me))
                            || (a.getDepartmentId() != null && myDeptChain.contains(a.getDepartmentId())));
        }

        /** 참석 대상의 부서: 참석 팀 + 참석한 사람의 소속 부서(중복 없이). 캘린더 "부서" 탭이 쓴다 */
        List<Long> departmentIds(CalendarEvent e) {
            Set<Long> ids = new LinkedHashSet<>();
            for (CalendarEventAttendee a : byEvent.getOrDefault(e.getId(), List.of())) {
                if (a.getDepartmentId() != null) {
                    ids.add(a.getDepartmentId());
                } else if (a.getEmployeeId() != null) {
                    ids.addAll(memberDepts.getOrDefault(a.getEmployeeId(), List.of()));
                }
            }
            return List.copyOf(ids);
        }
    }

    private Set<Long> ledDeptIds(Long leadId) {
        Set<Long> ids = new HashSet<>();
        for (Department led : departmentRepository.findByLeadId(leadId)) {
            ids.addAll(departmentRepository.findSubtreeIds(led.getId()));
        }
        return ids;
    }
}
