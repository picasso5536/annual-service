package com.company.leave.leave;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.mail.LeaveMail;
import com.company.leave.mail.LeaveMailTemplates;
import com.company.leave.mail.LeaveMailTemplates.Handler;
import com.company.leave.mail.LeaveMailTemplates.Info;
import com.company.leave.mail.MailLayout;
import com.company.leave.notification.NotificationService;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 휴가 결재 단계별 앱 알림 + 메일 발송. 받는 사람은 결재 규칙을 아는 {@link LeaveRequestService} 가 정해서 넘긴다.
 * 메일은 이벤트로 발행되어 트랜잭션 커밋 뒤 보내진다(실패해도 결재에 영향 없음).
 * 알림은 모든 받는 사람에게, 메일은 이메일 주소가 있는 사람에게만(관리 전용 계정 제외) 간다.
 * <p>승인·직접 등록·강제 취소·취소 요청 승인 결과는 담당 팀장이 아닌 사람이 처리하면 신청자에게 한 통을 보내며
 * 담당 팀장을 참조(CC)로 건다. 담당 팀장 본인이 처리했거나 담당 팀장이 없으면 신청자에게만 간다(lead == null).
 * 앱 알림은 지금처럼 신청자·팀장에게 따로 간다.
 */
@Component
public class LeaveMessenger {

    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;
    /** 휴가 메일 참조(개인 설정). 없으면(단위 테스트) 참조 안내를 보내지 않는다 */
    private final MailCcService mailCc;

    public LeaveMessenger(NotificationService notificationService, ApplicationEventPublisher eventPublisher,
                          AccountMailProperties mailProperties) {
        this(notificationService, eventPublisher, mailProperties, null);
    }

    @Autowired
    public LeaveMessenger(NotificationService notificationService, ApplicationEventPublisher eventPublisher,
                          AccountMailProperties mailProperties, MailCcService mailCc) {
        this.notificationService = notificationService;
        this.eventPublisher = eventPublisher;
        this.mailProperties = mailProperties;
        this.mailCc = mailCc;
    }

    /** 신청 접수: 신청자에게 접수 안내, 결재자에게 결재 요청. */
    public void submitted(LeaveRequest r, List<Employee> approvers, String route) {
        Info info = info(r);
        deliver(List.of(r.getEmployee()), "LEAVE_SUBMITTED", "휴가 신청이 접수되었습니다.",
                summary(r) + " · " + route, "/my-leaves",
                LeaveMailTemplates.submitted(info, domain(), baseUrl()));
        deliver(approvers, "LEAVE_REQUESTED", "새 휴가 결재 요청", withApplicant(r), "/approvals",
                LeaveMailTemplates.approvalRequest(info, domain(), baseUrl()));
    }

    /** 승인: 신청자, 담당 팀장(결재한 사람이 아니면)은 참조. */
    public void approved(LeaveRequest r, Employee approver, Employee lead) {
        Handler by = handler(approver);
        notify(r.getEmployee(), "LEAVE_APPROVED", "휴가가 승인되었습니다.",
                summary(r) + " · " + by.title(), "/my-leaves");
        notify(lead, "LEAVE_APPROVED_INFO", "팀원 휴가 승인",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + by.title() + " 승인", "/calendar");
        mailWithLeadCc(r.getEmployee(), lead, LeaveMailTemplates.approved(info(r), domain(), baseUrl(), by));
        ccNotice(r, false, lead, approver, by, null);
    }

    /** 반려: 신청자. */
    public void rejected(LeaveRequest r, Employee rejector, String reason) {
        Handler by = handler(rejector);
        deliver(List.of(r.getEmployee()), "LEAVE_REJECTED", "휴가가 반려되었습니다.",
                summary(r) + " · " + by.title() + " · " + orNone(reason), "/my-leaves",
                LeaveMailTemplates.rejected(info(r), domain(), baseUrl(), by, reason));
    }

    /**
     * 연차 사용 금지 기간 등록으로 결재 대기 신청이 자동 반려됨: 신청자.
     *
     * @param canReapply 휴가 기간에 금지 기간 밖의 근무일이 있음(그 날로 다시 신청하라고 안내)
     */
    public void blackoutRejected(LeaveRequest r, Employee actor, String reason, boolean canReapply) {
        Handler by = handler(actor);
        deliver(List.of(r.getEmployee()), "LEAVE_REJECTED", "휴가가 반려되었습니다.",
                summary(r) + " · " + by.title() + " · " + reason + " · " + LeaveMailTemplates.blackoutGuide(canReapply),
                "/my-leaves", LeaveMailTemplates.blackoutRejected(info(r), domain(), baseUrl(), by, reason, canReapply));
    }

    /**
     * 결재 대기 중 신청자가 철회: 결재 요청을 받았던 사람.
     *
     * @param waiting 결재자마다 결재함에 남은 신청 수(이 신청은 빠진 뒤). 메일에 "결재 대기 중인 연차 N건"으로 쓴다
     */
    public void withdrawn(LeaveRequest r, Collection<Employee> approvers, ToIntFunction<Employee> waiting) {
        Info info = info(r);
        deliver(approvers, "LEAVE_WITHDRAWN", "휴가 신청 취소", withApplicant(r) + " · 신청자가 취소함", "/approvals",
                e -> LeaveMailTemplates.withdrawn(info, domain(), baseUrl(), waiting.applyAsInt(e)));
    }

    /** 결재 대기 중인 신청을 인사관리자가 강제로 취소: 신청자. */
    public void cancelledByHr(LeaveRequest r, Employee hr, String reason) {
        Handler by = handler(hr);
        deliver(List.of(r.getEmployee()), "LEAVE_CANCELLED_BY_HR", "휴가 신청이 강제로 취소되었습니다.",
                summary(r) + " · " + by.title() + "에 의해 강제 취소"
                        + (reason != null && !reason.isBlank() ? " · 사유: " + reason.trim() : "")
                        + " · 문제가 있을 시 담당자에게 문의하세요.", "/my-leaves",
                LeaveMailTemplates.cancelledByHr(info(r), domain(), baseUrl(), by, reason));
    }

    /** 승인된 휴가의 취소 요청: 결재자. */
    public void cancelRequested(LeaveRequest r, List<Employee> approvers) {
        deliver(approvers, "LEAVE_CANCEL_REQUESTED", "휴가 취소 요청", withApplicant(r), "/approvals",
                LeaveMailTemplates.cancelRequested(info(r), domain(), baseUrl(), r.getCancelReason()));
    }

    /** 취소 요청 승인(또는 인사관리자의 취소 요청 건 확정): 신청자, 담당 팀장(처리한 사람이 아니면)은 참조. */
    public void cancelApproved(LeaveRequest r, Employee approver, Employee lead) {
        Handler by = handler(approver);
        notify(r.getEmployee(), "LEAVE_CANCEL_APPROVED", "휴가 취소가 승인되었습니다.",
                summary(r) + " · " + by.title(), "/my-leaves");
        notify(lead, "LEAVE_CANCELLED_INFO", "팀원 휴가 취소", cancelledInfo(r, by), "/calendar");
        mailWithLeadCc(r.getEmployee(), lead, LeaveMailTemplates.cancelApproved(info(r), domain(), baseUrl(), by));
        ccNotice(r, true, lead, approver, by, null);
    }

    /** 취소 요청 반려: 신청자. */
    public void cancelRejected(LeaveRequest r, Employee rejector, String reason) {
        Handler by = handler(rejector);
        deliver(List.of(r.getEmployee()), "LEAVE_CANCEL_REJECTED", "휴가 취소 요청이 반려되었습니다.",
                by.title() + " · " + orNone(reason), "/my-leaves",
                LeaveMailTemplates.cancelRejected(info(r), domain(), baseUrl(), by, reason));
    }

    /**
     * 신청자 본인이 처리한 확정 취소(신청자에게 갈 메일이 없음): 담당 팀장에게만 안내(팀장이 없으면 null).
     * 캘린더가 바뀌므로 참조 안내는 팀장이 없어도 보낸다.
     */
    public void leadCancelledInfo(LeaveRequest r, Employee lead, Employee actor) {
        Handler by = handler(actor);
        deliver(java.util.Collections.singletonList(lead), "LEAVE_CANCELLED_INFO", "팀원 휴가 취소", cancelledInfo(r, by),
                "/calendar", LeaveMailTemplates.leadCancelledInfo(info(r), domain(), baseUrl(), by));
        ccNotice(r, true, lead, actor, by, null);
    }

    /** 인사관리자 강제 취소: 신청자, 담당 팀장은 참조. */
    public void forceCancelled(LeaveRequest r, Employee hr, String reason, Employee lead) {
        Handler by = handler(hr);
        notify(r.getEmployee(), "LEAVE_FORCE_CANCELLED", "휴가가 강제로 취소되었습니다.",
                summary(r) + " · " + by.title() + "에 의해 강제 취소 · 사유: " + reason
                        + " · 문제가 있을 시 담당자에게 문의하세요.", "/my-leaves");
        notify(lead, "LEAVE_CANCELLED_INFO", "팀원 휴가 강제 취소",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + by.title() + "에 의해 강제 취소", "/calendar");
        mailWithLeadCc(r.getEmployee(), lead,
                LeaveMailTemplates.forceCancelled(info(r), domain(), baseUrl(), by, reason));
        ccNotice(r, true, lead, hr, by, null);
    }

    /**
     * 연차 사용 금지 기간 등록으로 승인된 휴가가 강제로 취소됨: 신청자, 담당 팀장은 참조.
     *
     * @param period 금지 기간 "2026-12-24 ~ 2026-12-31"
     */
    public void blackoutCancelled(LeaveRequest r, Employee actor, String period, String reason, boolean canReapply,
                                  Employee lead) {
        Handler by = handler(actor);
        notify(r.getEmployee(), "LEAVE_FORCE_CANCELLED", "휴가가 강제로 취소되었습니다.",
                summary(r) + " · 연차 사용 금지 기간(" + period + ") 등록으로 강제 취소"
                        + " · " + LeaveMailTemplates.blackoutGuide(canReapply), "/my-leaves");
        notify(lead, "LEAVE_CANCELLED_INFO", "팀원 휴가 강제 취소",
                r.getEmployee().getName() + "님의 " + summary(r) + " · 연차 사용 금지 기간(" + period + ") 등록으로 강제 취소",
                "/calendar");
        mailWithLeadCc(r.getEmployee(), lead,
                LeaveMailTemplates.blackoutCancelled(info(r), domain(), baseUrl(), by, period, reason, canReapply));
        ccNotice(r, true, lead, actor, by, null);
    }

    /** 인사관리자 강제 등록(바로 승인): 신청자, 담당 팀장은 참조. */
    public void registered(LeaveRequest r, Employee hr, Employee lead) {
        Handler by = handler(hr);
        notify(r.getEmployee(), "LEAVE_REGISTERED", "휴가가 등록되었습니다.",
                summary(r) + " · " + by.title() + " 등록", "/my-leaves");
        notify(lead, "LEAVE_APPROVED_INFO", "팀원 휴가 등록",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + by.title() + " 등록", "/calendar");
        mailWithLeadCc(r.getEmployee(), lead, LeaveMailTemplates.registered(info(r), domain(), baseUrl(), by));
        ccNotice(r, false, lead, hr, by, null);
    }

    /**
     * 휴가 참조 안내(개인 설정 › 휴가 메일 참조): 캘린더가 바뀌는 일(승인·등록·확정 취소·강제 취소·금지 기간 자동 취소)에만
     * 부른다. 신청자가 고른 사람(없으면 재직자 전원)에게 숨은 참조 한 통. 결과 메일을 이미 받는 담당 팀장과 처리한 사람은 뺀다.
     * "동료에게 종류 숨기기" 종류는 고르지 않아 전원에게 갈 때만 "휴가"로 쓴다(직접 고른 사람에게는 그대로).
     */
    private void ccNotice(LeaveRequest r, boolean cancelled, Employee lead, Employee actor, Handler by,
                          String autoSetting) {
        if (mailCc == null) {
            return;
        }
        Set<Long> exclude = new HashSet<>();
        if (lead != null) {
            exclude.add(lead.getId());
        }
        if (actor != null) {
            exclude.add(actor.getId());
        }
        MailCcService.Recipients recipients = mailCc.recipientsFor(r.getEmployee(), exclude);
        if (recipients.people().isEmpty()) {
            return;
        }
        Info info = info(r);
        if (!recipients.chosen() && r.getLeaveType().isHiddenFromCoworkers()) {
            info = new Info(info.requestId(), info.createdEpochMillis(), info.applicantName(), info.departmentName(),
                    LeaveMailTemplates.HIDDEN_LEAVE_LABEL, info.period(), info.amount(), null);
        }
        // 누가 처리했는지(처리자 줄)와 자동 승인이면 따른 설정도 함께 알린다(2026-10-21 사용자 요청)
        LeaveMailTemplates.Mail mail = LeaveMailTemplates.ccNotice(info, cancelled, recipients.chosen(),
                r.getStartDate().toString(), baseUrl(), by, autoSetting);
        eventPublisher.publishEvent(new LeaveCcMail(recipients.people().stream().map(Employee::getEmail).toList(),
                mail.subject(), mail.content().text(), mail.content().html()));
    }

    /**
     * 신청 자동 승인(팀 설정): 신청자에게는 승인 안내(접수 안내 대신 이 메일이 대화의 첫 메일), 결재자에게는 결재 요청 대신
     * 자동 승인 안내. 결재자가 팀장이면 그 팀장, 최상위 팀장 본인 신청(자기 부서 설정)이면 없음.
     *
     * @param by      처리자(결재자: 팀장, 최상위 팀장 본인 신청이면 본인)
     * @param setting 따른 설정 이름("홍길동 팀장 설정" 등)
     */
    public void autoApproved(LeaveRequest r, Handler by, String setting, Collection<Employee> approvers) {
        Info info = info(r);
        notify(r.getEmployee(), "LEAVE_APPROVED", "휴가가 승인되었습니다.",
                summary(r) + " · 자동 승인(" + setting + ")", "/my-leaves");
        mailWithLeadCc(r.getEmployee(), null, LeaveMailTemplates.autoApproved(info, domain(), baseUrl(), by, setting));
        deliver(approvers, "LEAVE_APPROVED_INFO", "팀원 휴가 자동 승인",
                withApplicant(r) + " · 자동 승인(" + setting + ")", "/calendar",
                LeaveMailTemplates.autoApprovedInfo(info, domain(), baseUrl(), by, setting));
        Employee decider = deciderOf(approvers);
        ccNotice(r, false, decider, decider, by, setting);
    }

    /**
     * 자동 승인·취소 자동 승인의 결재자: 안내를 받는 팀장(최상위 팀장 본인 신청이면 없음). 참조 안내에서 빼는 담당 팀장이자 처리한 사람이다.
     * 팀장 없는 부서는 자동 승인이 없어 결재자는 많아야 한 명이다.
     */
    private static Employee deciderOf(Collection<Employee> approvers) {
        return approvers.stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * 자동 승인을 켤 때 날짜가 지난 결재 대기 신청을 승인하지 않고 자동 취소함: 신청자.
     * 지난 날짜는 인사관리자에게 등록을 요청하라고 안내한다(직원은 지난 날짜를 신청할 수 없다).
     *
     * @param by 처리자 표시("자동 취소 (담당자 | 홍길동 (플랫폼파트, 파트장))")
     */
    public void expiredPending(LeaveRequest r, Handler by, String reason) {
        deliver(List.of(r.getEmployee()), "LEAVE_EXPIRED", "휴가 신청이 자동 취소되었습니다.",
                summary(r) + " · " + reason + " · 지난 날짜는 인사관리자에게 등록을 요청하세요.", "/my-leaves",
                LeaveMailTemplates.expiredPending(info(r), domain(), baseUrl(), by, reason));
    }

    /**
     * 취소 자동 승인(팀 설정): 신청자에게 취소 승인 안내, 결재자에게는 취소 요청 대신 취소 안내.
     * 받는 결재자는 {@link #autoApproved} 와 같다.
     */
    public void autoCancelApproved(LeaveRequest r, Handler by, String setting, Collection<Employee> approvers) {
        Info info = info(r);
        notify(r.getEmployee(), "LEAVE_CANCEL_APPROVED", "휴가 취소가 승인되었습니다.",
                summary(r) + " · 자동 승인(" + setting + ")", "/my-leaves");
        mailWithLeadCc(r.getEmployee(), null,
                LeaveMailTemplates.autoCancelApproved(info, domain(), baseUrl(), by, setting));
        deliver(approvers, "LEAVE_CANCELLED_INFO", "팀원 휴가 취소",
                r.getEmployee().getName() + "님의 " + r.getLeaveType().getName() + "(" + period(r)
                        + ") 사용이 취소되었습니다. · 취소 자동 승인(" + setting + ")", "/calendar",
                LeaveMailTemplates.autoCancelledInfo(info, domain(), baseUrl(), by, setting, r.getCancelReason()));
        Employee decider = deciderOf(approvers);
        ccNotice(r, true, decider, decider, by, setting);
    }

    // --- 공통 ---

    /**
     * 처리한 사람: 자격(시스템 관리자·인사관리자·팀장) + 이름. 권한은 하나라 그 권한 이름 그대로 쓴다.
     * 메일 표에는 "홍길동 (팀장)", 문장·알림에는 "팀장 홍길동님" 으로 쓴다.
     */
    public static Handler handler(Employee e) {
        String role = switch (e.getRole()) {
            case SYSTEM_ADMIN -> "시스템 관리자";
            case HR_ADMIN -> "인사관리자";
            default -> "팀장"; // 결재·처리는 팀장 이상만 한다(최상위 부서장 자가 승인 포함)
        };
        return new Handler(role, e.getName());
    }

    /** 알림은 받는 사람 모두, 메일은 표의 수신자 줄이 사람마다 달라 한 사람씩 따로 보낸다. */
    private void deliver(Collection<Employee> recipients, String type, String title, String message, String link,
                         LeaveMailTemplates.Mail mail) {
        deliver(recipients, type, title, message, link, e -> mail);
    }

    /** 받는 사람마다 내용이 다른 메일(결재자별 남은 건수 등). */
    private void deliver(Collection<Employee> recipients, String type, String title, String message, String link,
                         Function<Employee, LeaveMailTemplates.Mail> mailFor) {
        Map<Long, Employee> unique = new LinkedHashMap<>();
        recipients.stream().filter(Objects::nonNull).forEach(e -> unique.putIfAbsent(e.getId(), e));
        if (unique.isEmpty()) {
            return;
        }
        unique.values().forEach(e -> notificationService.notify(e.getId(), type, title, message, link));
        Set<String> sent = new HashSet<>();
        unique.values().stream()
                .filter(LeaveMessenger::mailable)
                .filter(e -> sent.add(e.getEmail()))
                .forEach(e -> {
                    LeaveMailTemplates.Mail mail = mailFor.apply(e);
                    publish(List.of(e.getEmail()), List.of(), mail, mail.content().withRecipient(e.getName()));
                });
    }

    /** 앱 알림 한 건(받는 사람이 없으면 생략). */
    private void notify(Employee recipient, String type, String title, String message, String link) {
        if (recipient != null) {
            notificationService.notify(recipient.getId(), type, title, message, link);
        }
    }

    /**
     * 결과 메일 한 통: 받는 사람 신청자, 참조 담당 팀장. 팀장이 없거나 메일을 받을 수 없으면(이메일 없음·관리 전용 계정)
     * 신청자에게만. 신청자가 메일을 받을 수 없으면 팀장에게만 보낸다. 메일 표에는 수신자 줄만 넣는다(참조 줄은 없다).
     */
    private void mailWithLeadCc(Employee applicant, Employee lead, LeaveMailTemplates.Mail mail) {
        Employee to = mailable(applicant) ? applicant : null;
        Employee cc = lead != null && mailable(lead) && (to == null || !lead.getEmail().equals(to.getEmail()))
                ? lead : null;
        if (to == null) {
            to = cc;
            cc = null;
        }
        if (to == null) {
            return;
        }
        MailLayout.Content content = mail.content().withRecipient(to.getName());
        if (cc != null) {
            content = LeaveMailTemplates.withLeadLink(content, baseUrl());
        }
        publish(List.of(to.getEmail()), cc != null ? List.of(cc.getEmail()) : List.of(), mail, content);
    }

    private void publish(List<String> to, List<String> cc, LeaveMailTemplates.Mail mail, MailLayout.Content content) {
        eventPublisher.publishEvent(new LeaveMail(to, cc, mail.subject(), content.text(), content.html(),
                mail.messageId(), mail.inReplyTo(), mail.references()));
    }

    private static boolean mailable(Employee e) {
        return e.getEmail() != null && e.getEmail().contains("@");
    }

    private static String cancelledInfo(LeaveRequest r, Handler by) {
        return r.getEmployee().getName() + "님의 " + r.getLeaveType().getName() + "(" + period(r) + ") 사용이 취소되었습니다. · "
                + by.title();
    }

    private Info info(LeaveRequest r) {
        Employee e = r.getEmployee();
        String label = r.getLeaveType().getName()
                + (r.getSpecialRuleName() != null ? " (" + r.getSpecialRuleName() + ")" : "");
        long created = r.getCreatedAt() != null ? r.getCreatedAt().toEpochMilli() : 0L;
        return new Info(r.getId() != null ? r.getId() : 0L, created, e.getName(),
                e.getTeamNames(),
                label, period(r), amount(r), r.getReason());
    }

    private static String summary(LeaveRequest r) {
        return r.getLeaveType().getName() + " " + period(r);
    }

    private static String withApplicant(LeaveRequest r) {
        return r.getEmployee().getName() + " - " + summary(r);
    }

    private static String period(LeaveRequest r) {
        return r.getStartDate().equals(r.getEndDate())
                ? r.getStartDate().toString()
                : r.getStartDate() + " ~ " + r.getEndDate();
    }

    private static String amount(LeaveRequest r) {
        if (r.getLeaveType().getPortion() == DayPortion.HOURLY) {
            // 시각을 고른 시간차(2026-10-23~)는 "2시간 (10:00~12:00)"
            return WorkdayCalculator.hoursOf(r.getDays()) + "시간"
                    + (r.timeRange() != null ? " (" + r.timeRange() + ")" : "");
        }
        String days = r.getDays().stripTrailingZeros().toPlainString() + "일";
        if (r.countsCalendarDays()) {
            // 달력일 기준 경조사 규정: 일수에 주말·공휴일이 들어 있다고 알린다
            return days + ", 주말·공휴일 포함";
        }
        return r.getHalfDayPart() != null ? days + ", " + r.getHalfDayPart().label() + " 반차" : days;
    }

    private static String orNone(String text) {
        return text != null && !text.isBlank() ? text : "사유 미기재";
    }

    private String domain() {
        return LeaveMailTemplates.domainOf(mailProperties.from());
    }

    private String baseUrl() {
        return mailProperties.linkBaseUrl() != null ? mailProperties.linkBaseUrl() : "";
    }
}
