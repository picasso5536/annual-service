package com.company.leave.absence;

import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveMessenger;
import com.company.leave.mail.AbsenceMailTemplates;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 휴직 알림·메일(2026-11-17 결정 3). 신청 → 결재자(휴가와 같은 {@code ApprovalRouting#approversToNotify}),
 * 승인·반려·조기 복직·취소 → 본인, 강제 등록 → 본인. 자동 승인이면 결재자에게는 알림만 간다.
 * <p>메일은 이벤트로 발행되어 트랜잭션 커밋 뒤 보내진다(휴가 메일과 같은 {@link LeaveMail}, 실패해도 처리에 영향 없음).
 * 알림은 모든 받는 사람에게, 메일은 이메일 주소가 있는 사람에게만 간다. 직원이 고른 메일 참조자에게는 보내지 않는다
 * (결정 문서 "회사 답 대기": 답 전에는 결재자·본인만).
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
    static final String CANCELLED = "ABSENCE_CANCELLED";
    static final String NO_APPROVER = "ABSENCE_NO_APPROVER";

    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;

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
                    AbsenceMailTemplates.APPROVALS_PATH);
        }
    }

    public void approved(LeaveOfAbsence a, Employee by) {
        String handler = LeaveMessenger.handler(by).display();
        notificationService.notify(a.getEmployee().getId(), APPROVED, "휴직이 승인되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title(), AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.approved(info(a), baseUrl(), handler));
    }

    /**
     * 자동 승인: 신청자에게 승인 안내, 결재 대기였다면 결재했을 사람들에게는 알림만(따로 결재할 필요 없음).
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
                    AbsenceMailTemplates.APPROVALS_PATH);
        }
    }

    public void rejected(LeaveOfAbsence a, Employee by, String reason) {
        notificationService.notify(a.getEmployee().getId(), REJECTED, "휴직 신청이 반려되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title() + " · " + reason,
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.rejected(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason));
    }

    /** 강제 등록: 본인에게(인사관리자가 자기 휴직을 등록했으면 보내지 않는다) */
    public void registered(LeaveOfAbsence a, Employee by) {
        if (by.getId().equals(a.getEmployee().getId())) {
            return;
        }
        notificationService.notify(a.getEmployee().getId(), REGISTERED, "휴직이 등록되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title(), AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.registered(info(a), baseUrl(), LeaveMessenger.handler(by).display()));
    }

    /** 조기 복직: 본인에게. a 는 이미 새 종료일 */
    public void shortened(LeaveOfAbsence a, Employee by, LocalDate oldEnd) {
        notificationService.notify(a.getEmployee().getId(), SHORTENED, "휴직 기간이 변경되었습니다.",
                summary(a) + " · 종료일 " + oldEnd + " → " + a.getEndDate() + " · " + LeaveMessenger.handler(by).title(),
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.shortened(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                oldEnd, a.getEndDate()));
    }

    public void cancelled(LeaveOfAbsence a, Employee by, String reason) {
        notificationService.notify(a.getEmployee().getId(), CANCELLED, "휴직이 취소되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title() + " · 사유: " + reason,
                AbsenceMailTemplates.MY_ABSENCES_PATH);
        send(a.getEmployee(), AbsenceMailTemplates.cancelled(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason));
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
