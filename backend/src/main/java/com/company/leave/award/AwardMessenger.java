package com.company.leave.award;

import com.company.leave.award.domain.LeaveAward;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveMessenger;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.AwardMailTemplates;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 일반 포상 알림·메일. 신청 → 인사관리자들, 승인·반려·지급·회수 → 받는 사람(2026-10-23 사용자 결정).
 * 메일은 이벤트로 발행되어 트랜잭션 커밋 뒤 보내진다(휴가 메일과 같은 {@link LeaveMail}, 실패해도 처리에 영향 없음).
 * 알림은 모든 받는 사람에게, 메일은 이메일 주소가 있는 사람에게만 간다.
 * 승인·지급 안내는 사용 기한과 "포상휴가가 먼저 차감된다"는 문구({@link AwardMailTemplates#notice})를 담는다
 * (2026-10-27 사용자 요청: 기한이 하루 남아도 늘 같은 문구).
 */
@Component
public class AwardMessenger {

    /** 알림 종류: 화면 종 아이콘이 제목 색과 버튼을 정한다 */
    static final String REQUESTED = "AWARD_REQUESTED";
    static final String APPROVED = "AWARD_APPROVED";
    static final String REJECTED = "AWARD_REJECTED";
    static final String GRANTED = "AWARD_GRANTED";
    static final String REVOKED = "AWARD_REVOKED";
    static final String WITHDRAWN = "AWARD_WITHDRAWN";
    static final String APPROVED_INFO = "AWARD_APPROVED_INFO";

    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;

    public AwardMessenger(NotificationService notificationService, ApplicationEventPublisher eventPublisher,
                          AccountMailProperties mailProperties) {
        this.notificationService = notificationService;
        this.eventPublisher = eventPublisher;
        this.mailProperties = mailProperties;
    }

    /** 신청: 인사관리자들에게 결재 요청 */
    public void requested(LeaveAward a, Collection<Employee> hrs) {
        AwardMailTemplates.Mail mail = AwardMailTemplates.requested(info(a), baseUrl());
        for (Employee hr : hrs) {
            notificationService.notify(hr.getId(), REQUESTED, "포상 신청 결재 요청",
                    a.getEmployee().getName() + " - " + summary(a), AwardMailTemplates.APPROVALS_PATH);
            send(hr, mail);
        }
    }

    /** 결재 대기 철회: 인사관리자들에게 알림만 */
    public void withdrawn(LeaveAward a, Collection<Employee> hrs) {
        for (Employee hr : hrs) {
            notificationService.notify(hr.getId(), WITHDRAWN, "포상 신청 철회",
                    a.getEmployee().getName() + " - " + summary(a) + " · 신청자가 철회함", AwardMailTemplates.APPROVALS_PATH);
        }
    }

    /** @param expiry 사용 기한(더한 연차 기간의 마지막 날) */
    public void approved(LeaveAward a, Employee by, LocalDate expiry) {
        String handler = LeaveMessenger.handler(by).display();
        notificationService.notify(a.getEmployee().getId(), APPROVED, "포상이 승인되었습니다.",
                AwardMailTemplates.notice(days(a.getDays()), expiry), AwardMailTemplates.MY_AWARDS_PATH);
        send(a.getEmployee(), AwardMailTemplates.approved(info(a), baseUrl(), handler, expiry));
    }

    /** 자동 승인: 받는 사람에게 승인 안내, 인사관리자들에게는 알림만(따로 결재할 필요 없음) */
    public void autoApproved(LeaveAward a, Collection<Employee> hrs, LocalDate expiry) {
        notificationService.notify(a.getEmployee().getId(), APPROVED, "포상이 승인되었습니다.",
                AwardMailTemplates.notice(days(a.getDays()), expiry), AwardMailTemplates.MY_AWARDS_PATH);
        send(a.getEmployee(), AwardMailTemplates.autoApproved(info(a), baseUrl(), expiry));
        for (Employee hr : hrs) {
            notificationService.notify(hr.getId(), APPROVED_INFO, "포상 자동 승인",
                    a.getEmployee().getName() + " - " + summary(a) + " · 자동 승인", AwardMailTemplates.HISTORY_PATH);
        }
    }

    public void rejected(LeaveAward a, Employee by, String reason) {
        notificationService.notify(a.getEmployee().getId(), REJECTED, "포상 신청이 반려되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title()
                        + (reason != null && !reason.isBlank() ? " · " + reason.trim() : ""),
                AwardMailTemplates.MY_AWARDS_PATH);
        send(a.getEmployee(), AwardMailTemplates.rejected(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason));
    }

    /** @param expiry 사용 기한(더한 연차 기간의 마지막 날) */
    public void granted(LeaveAward a, Employee by, LocalDate expiry) {
        notificationService.notify(a.getEmployee().getId(), GRANTED, "포상이 지급되었습니다.",
                AwardMailTemplates.notice(days(a.getDays()), expiry), AwardMailTemplates.MY_AWARDS_PATH);
        send(a.getEmployee(), AwardMailTemplates.granted(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                expiry));
    }

    /** @param remaining 회수 뒤 그 기간 잔여 */
    public void revoked(LeaveAward a, Employee by, String reason, BigDecimal remaining) {
        boolean negative = remaining.signum() < 0;
        notificationService.notify(a.getEmployee().getId(), REVOKED, "포상이 회수되었습니다.",
                summary(a) + " · " + LeaveMessenger.handler(by).title() + " · 사유: " + reason
                        + (negative ? " · 당겨쓴 연차가 생겼습니다(다음 기간에서 갚음)." : ""),
                AwardMailTemplates.MY_AWARDS_PATH);
        send(a.getEmployee(), AwardMailTemplates.revoked(info(a), baseUrl(), LeaveMessenger.handler(by).display(),
                reason, days(remaining), negative));
    }

    private void send(Employee to, AwardMailTemplates.Mail mail) {
        if (to.getEmail() == null || !to.getEmail().contains("@")) {
            return; // 관리 전용 계정 등 메일 주소가 없는 사람
        }
        var content = mail.content().withRecipient(to.getName());
        eventPublisher.publishEvent(new LeaveMail(List.of(to.getEmail()), mail.subject(), content.text(),
                content.html(), null, null));
    }

    private static AwardMailTemplates.Info info(LeaveAward a) {
        Employee e = a.getEmployee();
        return new AwardMailTemplates.Info(e.getName(), e.getTeamNames(), a.getItemName(), a.getItemDescription(),
                days(a.getDays()), a.getReason());
    }

    /** 알림 문장: "포상 프로젝트 완성 2일" */
    private static String summary(LeaveAward a) {
        return "포상 " + a.getItemName() + " " + days(a.getDays());
    }

    static String days(BigDecimal d) {
        return d.stripTrailingZeros().toPlainString() + "일";
    }

    private String baseUrl() {
        return mailProperties.linkBaseUrl() != null ? mailProperties.linkBaseUrl() : "";
    }
}
