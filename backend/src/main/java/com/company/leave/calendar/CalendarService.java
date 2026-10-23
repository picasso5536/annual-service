package com.company.leave.calendar;

import com.company.leave.common.dto.DateSpan;
import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.notification.AnnouncementMessenger.EventView;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CalendarService {

    private final CalendarEventRepository eventRepository;
    private final HolidayRepository holidayRepository;
    private final DepartmentRepository departmentRepository;
    private final LeaveRequestService leaveRequestService;
    private final AnnouncementMessenger announcementMessenger;

    /** 등록 일정의 등록자 이름 조회용. 없으면(단위 테스트) 이름을 비워 둔다 */
    private final EmployeeRepository employeeRepository;

    public CalendarService(CalendarEventRepository eventRepository,
                           HolidayRepository holidayRepository,
                           DepartmentRepository departmentRepository,
                           LeaveRequestService leaveRequestService,
                           AnnouncementMessenger announcementMessenger) {
        this(eventRepository, holidayRepository, departmentRepository, leaveRequestService, announcementMessenger,
                null);
    }

    @Autowired
    public CalendarService(CalendarEventRepository eventRepository,
                           HolidayRepository holidayRepository,
                           DepartmentRepository departmentRepository,
                           LeaveRequestService leaveRequestService,
                           AnnouncementMessenger announcementMessenger,
                           EmployeeRepository employeeRepository) {
        this.eventRepository = eventRepository;
        this.holidayRepository = holidayRepository;
        this.departmentRepository = departmentRepository;
        this.leaveRequestService = leaveRequestService;
        this.announcementMessenger = announcementMessenger;
        this.employeeRepository = employeeRepository;
    }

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

        List<CalendarEvent> visible = eventRepository.findBetween(start, end).stream()
                .filter(e -> isVisible(e, user, admin, myDepts))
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
            CalendarDtos.EventResponse event = CalendarDtos.EventResponse.fromEvent(e, editable, creatorOf(e, creators));
            String hiddenTitle = e.getLeaveRequestId() != null ? hiddenTitles.get(e.getLeaveRequestId()) : null;
            result.add(hiddenTitle != null ? event.withHiddenType(hiddenTitle) : event);
        }

        holidayRepository.findByDateBetweenOrderByDateAsc(start, end).forEach(h ->
                result.add(CalendarDtos.EventResponse.holiday(h.getId(), h.getName(), h.getDate())));

        return result;
    }

    /**
     * 날짜 상세: 그날의 휴가(보이는 범위는 {@link LeaveRequestService#leavesOnDay}), 볼 수 있는 등록 일정, 공휴일 이름.
     */
    @Transactional(readOnly = true)
    public CalendarDtos.DayDetail getDay(LocalDate date, UserPrincipal user) {
        boolean admin = isAdmin(user);
        Set<Long> myDepts = visibleDeptIds(user, admin);
        List<CalendarEvent> dayEvents = eventRepository.findBetween(date, date).stream()
                .filter(e -> e.getSource() == CalendarEventSource.ADMIN_EVENT && isVisible(e, user, admin, myDepts))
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

    @Transactional
    public List<CalendarDtos.EventResponse> createMany(CalendarDtos.CreateEvents req, UserPrincipal user) {
        List<DateSpan> spans = DateSpan.normalize(req.spans());
        List<CalendarDtos.EventResponse> created = new ArrayList<>();
        for (DateSpan span : spans) {
            try {
                created.add(create(req.toCreate(span), user));
            } catch (BusinessException ex) {
                throw span.label(ex, spans.size());
            }
        }
        return created;
    }

    @Transactional
    public CalendarDtos.EventResponse create(CalendarDtos.CreateEvent req, UserPrincipal user) {
        if (req.scope() == CalendarEventScope.DEPARTMENT && req.departmentId() == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "부서 일정은 부서를 지정해야 합니다.");
        }
        if (req.endDate().isBefore(req.startDate())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종료일이 시작일보다 빠릅니다.");
        }
        authorizeScope(user, req.scope(), req.departmentId());
        CalendarEvent event = CalendarEvent.builder()
                .title(req.title())
                .startDate(req.startDate())
                .endDate(req.endDate())
                .allDay(req.allDay())
                .scope(req.scope())
                .source(CalendarEventSource.ADMIN_EVENT)
                .colorHex(req.colorHex() != null ? req.colorHex() : "#4f46e5")
                .departmentId(req.scope() == CalendarEventScope.DEPARTMENT ? req.departmentId() : null)
                .createdBy(user.getId())
                .build();
        eventRepository.save(event);
        announcementMessenger.event(Change.CREATED, view(event), null, user.getId());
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

    @Transactional
    public CalendarDtos.EventResponse update(Long id, CalendarDtos.CreateEvent req, UserPrincipal user) {
        if (req.scope() == CalendarEventScope.DEPARTMENT && req.departmentId() == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "부서 일정은 부서를 지정해야 합니다.");
        }
        if (req.endDate().isBefore(req.startDate())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종료일이 시작일보다 빠릅니다.");
        }
        CalendarEvent event = getEditableAdminEvent(id, user);
        authorizeScope(user, req.scope(), req.departmentId());
        EventView before = view(event);
        event.update(req.title(), req.startDate(), req.endDate(), req.allDay(),
                req.scope(),
                req.colorHex() != null ? req.colorHex() : event.getColorHex(),
                req.scope() == CalendarEventScope.DEPARTMENT ? req.departmentId() : null);
        announcementMessenger.event(Change.UPDATED, view(event), before, user.getId());
        return CalendarDtos.EventResponse.fromEvent(event, true);
    }

    @Transactional
    public void delete(Long id, UserPrincipal user) {
        CalendarEvent event = getEditableAdminEvent(id, user);
        eventRepository.delete(event);
        announcementMessenger.event(Change.DELETED, view(event), null, user.getId());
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

    /** 부서 일정은 {@link #visibleDeptIds} 의 부서 것만 보인다. */
    private boolean isVisible(CalendarEvent e, UserPrincipal user, boolean admin, Set<Long> myDepts) {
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

    private Set<Long> ledDeptIds(Long leadId) {
        Set<Long> ids = new HashSet<>();
        for (Department led : departmentRepository.findByLeadId(leadId)) {
            ids.addAll(departmentRepository.findSubtreeIds(led.getId()));
        }
        return ids;
    }
}
