package com.company.leave.absence;

import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.LeaveMessenger;
import com.company.leave.mail.AbsenceMailTemplates;
import com.company.leave.mail.AbsenceMailTemplates.CcEvent;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 휴직 알림·메일(2026-11-17 결정 3). 신청 → 결재자(휴가와 같은 {@code ApprovalRouting#approversToNotify}),
 * 승인·반려·기간 변경(조기 복직·연장)·취소 → 본인, 직접 등록 → 본인. 자동 승인이면 결재자에게는 알림만 간다.
 * <p>메일은 이벤트로 발행되어 트랜잭션 커밋 뒤 보내진다(휴가 메일과 같은 {@link LeaveMail}, 실패해도 처리에 영향 없음).
 * 알림은 모든 받는 사람에게, 메일은 이메일 주소가 있는 사람에게만 간다.
 * <p><b>일정 공유 메일</b>(2026-11-19 사용자 결정): 휴직이 확정되거나(승인·자동 승인·직접 등록) 종료일이 바뀌거나 취소되면
 * 직원이 고른 메일 참조자(개인 설정 › 휴가 메일 참조)에게 숨은 참조 한 통을 보낸다. 휴가와 달리 아무도 고르지 않았으면
 * 아무에게도 보내지 않는다({@link MailCcService#chosenRecipientsFor}). 본인과 처리한 사람(결재자·인사관리자)은 뺀다.
 * 결재 대기 신청·반려·철회에는 보내지 않는다.
 */
@Component
@RequiredArgsConstructor
public class AbsenceMessenger {

    /** 알림 종류: 화면 종 아이콘이 제목 색과 버튼을 정한다 */
    static final String REQUESTED = "ABSENCE_REQUESTED";
    static final String WITHDRAWN = "ABSENCE_WITHDRAWN";
    static final String APPROVED = "ABSENCE_APPROVED";
    static final String APPROVED_INFO = "ABSENCE_APPROVED_INFO";
    static final String REJECTED = "ABSENCE_REJECTED";
    static final String REGISTERED = "ABSENCE_REGISTERED";
    static final String SHORTENED = "ABSENCE_SHORTENED";
    static final String EXTENDED = "ABSENCE_EXTENDED";
    static final String CANCELLED = "ABSENCE_CANCELLED";
    static final String NO_APPROVER = "ABSENCE_NO_APPROVER";

    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;
    private final MailCcService mailCc;

    /** 신청: 결재자들에게 결재 요청. route 는 결재 경로 문구 */
    public void requested(LeaveOfAbsence a, Collection<Employee> approvers, String route) {
        AbsenceMailTemplates.Mail mail = AbsenceMailTemplates.requested(info(a), baseUrl(), route);
        for (Employee approver : approvers) {
            notificationService.notify(approver.getId(), REQUESTED, "휴직 신청 결재 요청",
                    a.getEmployee().getName() + " - " + summary(a), AbsenceMailTemplates.APPROVALS_PATH);
            send(approver, mail);
        }
    }

    /** 결재할 사람이 아무도 없음: 신청자에게 안내 */
    public void noApprover(LeaveOfAbsence a, String warning) {
        notificationService.notify(a.getEmployee().getId(), NO_APPROVER, "휴직 결재 안내", warning,
                AbsenceMailTemplates.MY_ABSENCES_PATH);
    }

    /** 결재 대기 철회: 결재자들에게 알림만 */
    public void withdrawn(LeaveOfAbsence a, Collection<Employee> approvers) {
        for (Employee approver : approvers) {
            notificationService.notify(approver.getId(), WITHDRAWN, "휴직 신청 철회",
                    a.getEmployee().getName() + " - " + summary(a) + " · 신청자가 철회함",
                    processedLink(approver, false));
        }
    }

    /**
     * 결재할 것이 남지 않은 휴직 알림(철회·자동 승인)을 결재자에게 보낼 때의 주소(2026-11-23 정적 점검 L14). 휴직 결재 화면은
     * 결재 대기만 보여 주므로 처리된 건은 받는 사람이 그 건을 볼 수 있는 곳으로 보낸다.
     * <ul>
     *   <li>인사관리자·시스템 관리자: 휴직 관리(상태 보기 "전체")</li>
     *   <li>팀장: 휴직 관리를 볼 수 없다. 확정된 휴직은 캘린더에 시작일·종료일이 보이므로 캘린더로, 철회처럼 확정되지 않은 건은
     *       볼 수 있는 화면이 없어 주소 없이(알림 문장에 이름·종류·기간이 다 있다)</li>
     * </ul>
     *
     * @param confirmed 휴직이 확정됐는지(자동 승인)
     */
    static String processedLink(Employee recipient, boolean confirmed) {
        if (recipient.hasRole(Role.HR_ADMIN)) {
            return AbsenceMailTemplates.MANAGE_PATH;
        }
        return confirmed ? AbsenceMailTemplates.CALENDAR_PATH : null;
    }

    /** 승인: 본인에게 결과, 고른 참조자에게 일정 공유(승인한 사람은 뺀다) */
    public void approved(LeaveOfAbsence a, Employee by) {
        String handler = LeaveMessenger.handler(by).display();
        notificationService.notify(a.getEmployee().getId(), APPROVED, "휴직이 승인되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title(), AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.approved(info(a), baseUrl(), handler));
        ccNotice(a, CcEvent.APPROVED, by, null);
    }

    /**
     * 자동 승인: 신청자에게 승인 안내, 결재 대기였다면 결재했을 사람들에게는 알림만(따로 결재할 필요 없음), 고른 참조자에게
     * 일정 공유(자동 승인으로 기록된 결재자 {@code a.getDecidedBy()} 는 뺀다).
     *
     * @param label 자동 승인 설정 이름("담당자 | 홍길동 (개발팀)"·"본인 결재"·"회사, 팀장 공석")
     */
    public void autoApproved(LeaveOfAbsence a, String label, Collection<Employee> approvers) {
        notificationService.notify(a.getEmployee().getId(), APPROVED, "휴직이 승인되었습니다.",
                summary(a) + " · 자동 승인(" + label + ")", AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.autoApproved(info(a), baseUrl(), label));
        for (Employee approver : approvers) {
            notificationService.notify(approver.getId(), APPROVED_INFO, "휴직 자동 승인",
                    a.getEmployee().getName() + " - " + summary(a) + " · 자동 승인",
                    processedLink(approver, true));
        }
        ccNotice(a, CcEvent.APPROVED, a.getDecidedBy(), null);
    }

    public void rejected(LeaveOfAbsence a, Employee by, String reason) {
        notificationService.notify(a.getEmployee().getId(), REJECTED, "휴직 신청이 반려되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title() + " · " + reason,
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.rejected(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason));
    }

    /**
     * 직접 등록: 본인에게(인사관리자가 자기 휴직을 등록했으면 본인 안내는 보내지 않는다), 고른 참조자에게 일정 공유
     * (등록한 사람은 뺀다).
     */
    public void registered(LeaveOfAbsence a, Employee by) {
        if (!by.getId().equals(a.getEmployee().getId())) {
            notificationService.notify(a.getEmployee().getId(), REGISTERED, "휴직이 등록되었습니다.",
                    summary(a) + " · " + LeaveMessenger.handler(by).title(), AbsenceMailTemplates.MY_ABSENCES_PATH);
            send(a.getEmployee(), AbsenceMailTemplates.registered(info(a), baseUrl(),
                    LeaveMessenger.handler(by).display()));
        }
        ccNotice(a, CcEvent.REGISTERED, by, null);
    }

    /** 조기 복직: 본인에게, 고른 참조자에게 일정 공유. a 는 이미 새 종료일 */
    public void shortened(LeaveOfAbsence a, Employee by, LocalDate oldEnd) {
        notificationService.notify(a.getEmployee().getId(), SHORTENED, "휴직 기간이 변경되었습니다.",
                summary(a) + " · 종료일 " + oldEnd + " → " + a.getEndDate() + " · " + LeaveMessenger.handler(by).title(),
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.shortened(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                oldEnd, a.getEndDate()));
        ccNotice(a, CcEvent.END_CHANGED, by, oldEnd);
    }

    /** 연장: 본인에게, 고른 참조자에게 일정 공유. a 는 이미 새 종료일 */
    public void extended(LeaveOfAbsence a, Employee by, LocalDate oldEnd) {
        notificationService.notify(a.getEmployee().getId(), EXTENDED, "휴직 기간이 연장되었습니다.",
                summary(a) + " · 종료일 " + oldEnd + " → " + a.getEndDate() + " · " + LeaveMessenger.handler(by).title(),
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.extended(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                oldEnd, a.getEndDate()));
        ccNotice(a, CcEvent.END_CHANGED, by, oldEnd);
    }

    public void cancelled(LeaveOfAbsence a, Employee by, String reason) {
        notificationService.notify(a.getEmployee().getId(), CANCELLED, "휴직이 취소되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title() + " · 사유: " + reason,
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.cancelled(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason));
        ccNotice(a, CcEvent.CANCELLED, by, null);
    }

    /**
     * 일정 공유 메일: 직원이 고른 참조자에게 숨은 참조 한 통. 고른 사람이 없거나 모두 빠지면 보내지 않는다.
     * 사유는 넣지 않는다.
     *
     * @param by     처리한 사람(받는 사람에서 빼고, 메일의 처리자 줄에 쓴다). 최상위 부서 팀장 공석 설정의 자동 승인이면 null
     * @param oldEnd 기간 변경이면 바뀌기 전 종료일
     */
    private void ccNotice(LeaveOfAbsence a, CcEvent event, Employee by, LocalDate oldEnd) {
        List<Employee> people = mailCc.chosenRecipientsFor(a.getEmployee(),
                by != null ? Set.of(by.getId()) : Set.of());
        if (people.isEmpty()) {
            return;
        }
        AbsenceMailTemplates.Info info = info(a);
        AbsenceMailTemplates.Mail mail = AbsenceMailTemplates.ccNotice(info, event, baseUrl(),
                by != null ? LeaveMessenger.handler(by).display() : null, oldEnd);
        eventPublisher.publishEvent(new LeaveCcMail(people.stream().map(Employee::getEmail).toList(),
                mail.subject(), mail.content().text(), mail.content().html()));
    }

    private void send(Employee to, AbsenceMailTemplates.Mail mail) {
        if (to.getEmail() == null || !to.getEmail().contains("@")) {
            return; // 관리 전용 계정 등 메일 주소가 없는 사람
        }
        var content = mail.content().withRecipient(to.getName());
        eventPublisher.publishEvent(new LeaveMail(List.of(to.getEmail()), mail.subject(), content.text(),
                content.html(), null, null));
    }

    private static AbsenceMailTemplates.Info info(LeaveOfAbsence a) {
        Employee e = a.getEmployee();
        return new AbsenceMailTemplates.Info(e.getName(), e.getTeamNames(), a.getTypeName(), period(a),
                a.getReason());
    }

    /** 알림 문장: "육아휴직 2027-01-15 ~ 2028-07-14" */
    static String summary(LeaveOfAbsence a) {
        return a.getTypeName() + " " + a.getStartDate() + " ~ " + a.getEndDate();
    }

    private static String period(LeaveOfAbsence a) {
        return a.getStartDate() + " ~ " + a.getEndDate() + " (" + a.calendarDays() + "일)";
    }

    private String baseUrl() {
        return mailProperties.linkBaseUrl() != null ? mailProperties.linkBaseUrl() : "";
    }
}
