package com.company.leave.notification;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveMessenger;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.AnnouncementMail;
import com.company.leave.mail.AnnouncementMailTemplates;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.mail.AnnouncementMailTemplates.Schedule;
import com.company.leave.mail.LeaveMailTemplates.Handler;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 블랙아웃(연차 사용 금지 기간)·캘린더 일정의 추가·변경·삭제를 받는 사람에게 알림 + 메일로 알린다.
 * <ul>
 *   <li>블랙아웃: 재직 중인 전 직원</li>
 *   <li>전체 일정: 재직 중인 전 직원 / 부서 일정: 그 부서와 하위 부서 소속 재직자(캘린더에서 그 일정을 보는 사람) / 개인 일정: 안 보냄</li>
 *   <li>변경으로 범위가 바뀌면 바뀌기 전·후 받는 사람 모두</li>
 * </ul>
 * 처리한 본인과 퇴사자, 오늘 휴직 중인 직원(로그인할 수 없다, 휴직 결정 7)은 받지 않는다. 관리 전용 계정(admin)은 휴가를 쓰는
 * 직원처럼 다루므로 받는다. 사용자가 직접 고른 사람에게 쓰는 안내 메일({@link #composedMail})은 고른 그대로 보낸다.
 * 메일은 커밋 뒤 숨은 참조로 한 통만 보낸다.
 *
 * <p>"일정 안내 메일 작성" 창을 거친 일정(2026-10-23, V24)은 {@link #eventNotifications}(참석 대상, 없으면 범위에 알림만)과
 * {@link #composedMail}(사용자가 쓴 메일을 고른 팀·사용자에게)로 따로 보낸다. 위의 {@link #event} 는 안내 없이 온 예전 요청용이다.
 */
@Component
public class AnnouncementMessenger {

    /**
     * 일정 내용. 부서 일정이면 departmentId 가 있다.
     */
    public record EventView(String title, LocalDate start, LocalDate end, CalendarEventScope scope,
                            Long departmentId) {
    }

    private static final String ALL_STAFF = "재직 중인 전 직원";

    /** 사용자가 쓴 안내 메일 한 통의 받는 사람 수 상한. 넘으면 저장하지 않고 400 으로 안내한다 */
    public static final int MAX_MAIL_RECIPIENTS = 500;

    private final EmployeeRepository employeeRepository;
    private final DepartmentRepository departmentRepository;
    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;
    /** 오늘 휴직 중인 직원은 자동 안내(블랙아웃·일정 알림·메일)를 받지 않는다(휴직 결정 7, 로그인할 수 없으므로) */
    private final AbsenceStatusLookup absenceLookup;

    /** 휴직을 보지 않는 안내(휴직과 상관없는 테스트용) */
    public AnnouncementMessenger(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository,
                                 NotificationService notificationService, ApplicationEventPublisher eventPublisher,
                                 AccountMailProperties mailProperties) {
        this(employeeRepository, departmentRepository, notificationService, eventPublisher, mailProperties,
                AbsenceStatusLookup.none());
    }

    @Autowired
    public AnnouncementMessenger(EmployeeRepository employeeRepository, DepartmentRepository departmentRepository,
                                 NotificationService notificationService, ApplicationEventPublisher eventPublisher,
                                 AccountMailProperties mailProperties, AbsenceStatusLookup absenceLookup) {
        this.employeeRepository = employeeRepository;
        this.departmentRepository = departmentRepository;
        this.notificationService = notificationService;
        this.eventPublisher = eventPublisher;
        this.mailProperties = mailProperties;
        this.absenceLookup = absenceLookup;
    }

    /** @param before 변경 전(변경일 때만, 아니면 null). 블랙아웃은 범위가 없어 scopeLabel 은 null */
    public void blackout(Change change, Schedule now, Schedule before, Long actorId) {
        if (change == Change.UPDATED && now.equals(before)) {
            return;
        }
        Employee actor = employeeRepository.findById(actorId).orElse(null);
        AnnouncementMailTemplates.Mail mail = AnnouncementMailTemplates.blackout(change, now, before,
                handler(actor), ALL_STAFF, mailProperties.linkBaseUrl());
        deliver(companyWide(), actorId, "BLACKOUT_" + change.name(), AnnouncementMailTemplates.blackoutTitle(change),
                now.name() + " (" + period(now.start(), now.end()) + ")", mail);
    }

    /** @param before 변경 전(변경일 때만, 아니면 null) */
    public void event(Change change, EventView now, EventView before, Long actorId) {
        if (change == Change.UPDATED && now.equals(before)) {
            return;
        }
        Map<Long, Employee> recipients = new LinkedHashMap<>();
        audience(now).forEach(e -> recipients.putIfAbsent(e.getId(), e));
        if (before != null) {
            audience(before).forEach(e -> recipients.putIfAbsent(e.getId(), e));
        }
        if (recipients.isEmpty()) {
            return;
        }
        Schedule nowSchedule = schedule(now);
        Employee actor = employeeRepository.findById(actorId).orElse(null);
        AnnouncementMailTemplates.Mail mail = AnnouncementMailTemplates.event(change, nowSchedule,
                before != null ? schedule(before) : null, handler(actor),
                audienceLabel(now, before), mailProperties.linkBaseUrl());
        deliver(recipients.values(), actorId, "CALENDAR_EVENT_" + change.name(),
                nowSchedule.scopeLabel() + " " + change.label(),
                now.title() + " (" + period(now.start(), now.end()) + ")", mail);
    }

    /**
     * "일정 안내 메일 작성" 창을 거친 일정 저장·삭제의 앱 알림(메일은 {@link #composedMail} 로 따로).
     * 받는 사람은 참석 대상, 참석 대상이 없으면 {@link #event} 와 같이 범위(변경이면 전·후). 처리한 본인과 퇴사자는 뺀다.
     *
     * @param attendees 참석 대상 재직자({@link #resolve}). 비어 있으면 범위 기준
     */
    public void eventNotifications(Change change, EventView now, EventView before, List<Employee> attendees,
                                   Long actorId) {
        Map<Long, Employee> recipients = new LinkedHashMap<>();
        if (attendees != null && !attendees.isEmpty()) {
            attendees.forEach(e -> recipients.putIfAbsent(e.getId(), e));
        } else {
            audience(now).forEach(e -> recipients.putIfAbsent(e.getId(), e));
            if (before != null) {
                audience(before).forEach(e -> recipients.putIfAbsent(e.getId(), e));
            }
        }
        Schedule nowSchedule = schedule(now);
        notifyAll(recipients.values(), actorId, "CALENDAR_EVENT_" + change.name(),
                nowSchedule.scopeLabel() + " " + change.label(),
                now.title() + " (" + period(now.start(), now.end()) + ")");
    }

    /**
     * 사용자가 쓴 일정 안내 메일을 고른 팀(하위 팀 포함)·사용자에게 숨은 참조 한 통으로 보낸다(요청이 커밋된 뒤,
     * {@code AnnouncementMailService}). 퇴사자와 메일 주소가 없는 사람은 뺀다. 고른 사람에 본인이 있으면 본인도 받는다.
     *
     * @return 메일을 받는 사람 수
     * @throws BusinessException 받을 사람이 없거나 {@value #MAX_MAIL_RECIPIENTS}명을 넘을 때(저장도 되돌린다)
     */
    public int composedMail(String subject, String body, Collection<Long> departmentIds,
                            Collection<Long> employeeIds) {
        List<String> bcc = resolve(departmentIds, employeeIds).stream()
                .map(Employee::getEmail)
                .filter(email -> email != null && email.contains("@"))
                .distinct()
                .toList();
        if (bcc.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "메일을 받을 사람이 없습니다. 메일 주소가 있는 재직자를 골라 주세요.");
        }
        if (bcc.size() > MAX_MAIL_RECIPIENTS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "메일은 한 번에 " + MAX_MAIL_RECIPIENTS + "명까지 보낼 수 있습니다. (지금 " + bcc.size() + "명)");
        }
        AnnouncementMailTemplates.Letter letter =
                AnnouncementMailTemplates.composed(subject, body, mailProperties.linkBaseUrl());
        eventPublisher.publishEvent(new AnnouncementMail(bcc, letter.subject(), letter.text(), letter.html()));
        return bcc.size();
    }

    /**
     * 팀(하위 팀 포함, 여러 팀을 맡은 팀장은 맡은 팀 모두에 소속)·사용자 → 재직자. 중복 없이 고른 순서대로, 퇴사자는 뺀다.
     * 없는 팀·사용자는 조용히 건너뛴다.
     */
    public List<Employee> resolve(Collection<Long> departmentIds, Collection<Long> employeeIds) {
        Set<Long> deptIds = new LinkedHashSet<>();
        for (Long id : departmentIds) {
            deptIds.addAll(departmentRepository.findSubtreeIds(id));
        }
        Set<Long> ids = new LinkedHashSet<>();
        if (!deptIds.isEmpty()) {
            ids.addAll(employeeRepository.findIdsByDepartmentIdIn(deptIds));
        }
        ids.addAll(employeeIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        return employeeRepository.findAllById(ids).stream().filter(Employee::isActive).toList();
    }

    private void notifyAll(Collection<Employee> recipients, Long actorId, String type, String title, String message) {
        Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
        recipients.stream()
                .filter(e -> !e.getId().equals(actorId))
                .filter(Employee::isActive)
                .filter(e -> !onAbsence.contains(e.getId()))
                .forEach(e -> notificationService.notify(e.getId(), type, title, message, "/calendar"));
    }

    /** 알림 + 메일. 처리한 본인·퇴사자·오늘 휴직 중인 직원은 뺀다 */
    private void deliver(Collection<Employee> recipients, Long actorId, String type, String title, String message,
                         AnnouncementMailTemplates.Mail mail) {
        Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
        List<Employee> targets = recipients.stream()
                .filter(e -> !e.getId().equals(actorId))
                .filter(Employee::isActive)
                .filter(e -> !onAbsence.contains(e.getId()))
                .toList();
        targets.forEach(e -> notificationService.notify(e.getId(), type, title, message, "/calendar"));
        List<String> bcc = targets.stream()
                .map(Employee::getEmail)
                .filter(email -> email != null && email.contains("@"))
                .distinct()
                .toList();
        if (!bcc.isEmpty()) {
            eventPublisher.publishEvent(new AnnouncementMail(bcc, mail.subject(), mail.content().text(),
                    mail.content().html()));
        }
    }

    private List<Employee> audience(EventView view) {
        return switch (view.scope()) {
            case COMPANY -> companyWide();
            // 부서 일정은 그 부서와 하위 부서 직원이 캘린더에서 본다 → 알림도 같은 사람들에게.
            // 여러 팀을 맡은 팀장은 맡은 팀 모두에 소속이라 함께 받는다(한 번만)
            case DEPARTMENT -> view.departmentId() == null ? List.of()
                    : employeeRepository.findAllById(employeeRepository.findIdsByDepartmentIdIn(
                            departmentRepository.findSubtreeIds(view.departmentId())).stream().distinct().toList());
            case PERSONAL -> List.of();
        };
    }

    /** 메일 표의 수신자 줄: 전체 일정이 끼면 "재직 중인 전 직원", 아니면 "개발팀·QA팀 소속 직원". */
    private String audienceLabel(EventView now, EventView before) {
        List<EventView> views = before != null ? List.of(now, before) : List.of(now);
        if (views.stream().anyMatch(v -> v.scope() == CalendarEventScope.COMPANY)) {
            return ALL_STAFF;
        }
        return views.stream()
                .filter(v -> v.scope() == CalendarEventScope.DEPARTMENT)
                .map(v -> departmentName(v.departmentId()))
                .distinct()
                .collect(Collectors.joining("·")) + "(하위 부서 포함) 소속 직원";
    }

    private List<Employee> companyWide() {
        return employeeRepository.findByStatus(EmployeeStatus.ACTIVE);
    }

    private Schedule schedule(EventView view) {
        String scope = switch (view.scope()) {
            case COMPANY -> "전체 일정";
            case DEPARTMENT -> departmentName(view.departmentId()) + " 일정";
            case PERSONAL -> "개인 일정";
        };
        return new Schedule(view.title(), view.start(), view.end(), scope);
    }

    private String departmentName(Long departmentId) {
        return departmentRepository.findById(Objects.requireNonNullElse(departmentId, -1L))
                .map(Department::getName).orElse("부서");
    }

    private static Handler handler(Employee actor) {
        return actor != null ? LeaveMessenger.handler(actor) : new Handler("관리자", "알 수 없음");
    }

    private static String period(LocalDate start, LocalDate end) {
        return start.equals(end) ? start.toString() : start + " ~ " + end;
    }
}
