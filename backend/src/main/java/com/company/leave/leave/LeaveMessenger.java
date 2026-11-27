package com.company.leave.leave;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveCcMail;
import com.company.leave.mail.LeaveMail;
import com.company.leave.mail.LeaveMailTemplates;
import com.company.leave.mail.LeaveMailTemplates.CcEvent;
import com.company.leave.mail.LeaveMailTemplates.Handler;
import com.company.leave.mail.LeaveMailTemplates.Info;
import com.company.leave.mail.MailLayout;
import com.company.leave.notification.NotificationService;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 휴가 결재 단계별 앱 알림 + 메일 발송. 받는 사람은 결재 규칙을 아는 {@link LeaveRequestService} 가 정해서 넘긴다.
 * 메일은 이벤트로 발행되어 트랜잭션 커밋 뒤 보내진다(실패해도 결재에 영향 없음).
 * 알림은 모든 받는 사람에게, 메일은 이메일 주소가 있는 사람에게만(관리 전용 계정 제외) 간다.
 * <p>승인·직접 등록·강제 취소·취소 요청 승인 결과는 담당 팀장이 아닌 사람이 처리하면 신청자에게 한 통을 보내며
 * 담당 팀장을 참조(CC)로 건다. 담당 팀장 본인이 처리했거나 담당 팀장이 없으면 신청자에게만 간다(lead == null).
 * 앱 알림은 지금처럼 신청자·팀장에게 따로 간다.
 * <p>묶음 신청(떨어진 날짜를 한 번에 신청)은 알림도 메일도 건마다다. 신청 메일은 첫 날짜 메일이 묶음 대화의 첫 메일이고 나머지
 * 날짜는 그 답장이다({@link BatchMail}). 건마다 나중에 오는 메일도 묶음 대화에 답장으로 붙는다(신청 건의 batch_root_id 로
 * 묶음의 첫 건을 읽어 Message-ID 를 맞춘다). 제목에는 그 건의 날짜만 쓴다(2026-10-26, M-02 피드백).
 */
@Component
@RequiredArgsConstructor
public class LeaveMessenger {

    private final NotificationService notificationService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountMailProperties mailProperties;
    /** 휴가 메일 참조(개인 설정). 없으면(단위 테스트) 참조 안내를 보내지 않는다 */
    private final MailCcService mailCc;
    /** 묶음 신청의 다른 건 조회(묶음 대화 제목·Message-ID). 없으면(단위 테스트) 묶음이어도 건마다 대화로 보낸다 */
    private final LeaveRequestRepository requestRepository;

    /**
     * 묶음 신청(떨어진 날짜를 한 번에 신청) 한 번의 메일 모음. 앱 알림은 건마다 바로 보내고, 메일은 여기 모았다가
     * {@link #sendBatch} 에서 건마다 보낸다: 첫 날짜가 대화의 첫 메일, 나머지는 그 답장(2026-10-26 사용자 결정, 그 전에는
     * 묶음 한 통). 묶음을 다 저장해 묶음 대화의 제목(모든 날짜)이 정해진 뒤 보내야 해서 모은다.
     */
    public static final class BatchMail {
        private Long rootId;
        private final List<LeaveRequest> submitted = new ArrayList<>();
        private final List<LeaveRequest> autoApproved = new ArrayList<>();
        private Collection<Employee> approvers = List.of();
        private Handler by;
        private String setting;
        /** 인사관리자 묶음 등록(registerMany)의 건들과 등록한 사람 */
        private final List<Registered> registered = new ArrayList<>();
        private Employee registrar;

        /** 이 건이 들어갈 묶음의 첫 신청 ID. 처음 부르면 그 건이 첫 신청이다(저장해 ID 가 생긴 뒤 부른다). */
        public Long rootIdFor(LeaveRequest r) {
            if (rootId == null) {
                rootId = r.getId();
            }
            return rootId;
        }
    }

    /** 묶음 등록의 건 하나: 결과를 참조로 받을 담당 팀장(없으면 null)과 지난 날짜 등록인지 */
    private record Registered(LeaveRequest request, Employee lead, boolean past) {
    }

    /** 신청 접수: 신청자에게 접수 안내, 결재자에게 결재 요청. */
    public void submitted(LeaveRequest r, List<Employee> approvers, String route) {
        submitted(r, approvers, route, null);
    }

    /** 묶음 신청이면(batch) 알림만 보내고 메일은 {@link #sendBatch} 로 미룬다. */
    public void submitted(LeaveRequest r, List<Employee> approvers, String route, BatchMail batch) {
        if (batch != null) {
            notify(r.getEmployee(), "LEAVE_SUBMITTED", "휴가 신청이 접수되었습니다.", summary(r) + " · " + route,
                    "/my-leaves");
            notifyAll(approvers, "LEAVE_REQUESTED", "새 휴가 결재 요청", withApplicant(r), "/approvals");
            batch.submitted.add(r);
            batch.approvers = approvers;
            return;
        }
        Info info = info(r);
        deliver(List.of(r.getEmployee()), "LEAVE_SUBMITTED", "휴가 신청이 접수되었습니다.",
                summary(r) + " · " + route, "/my-leaves",
                LeaveMailTemplates.submitted(info, domain(), baseUrl()));
        deliver(approvers, "LEAVE_REQUESTED", "새 휴가 결재 요청", withApplicant(r), "/approvals",
                LeaveMailTemplates.approvalRequest(info, domain(), baseUrl()));
    }

    /**
     * 묶음 신청의 메일을 날짜순으로 건마다 보낸다: 결재 대기 건은 신청자에게 접수 안내·결재자에게 결재 요청, 자동 승인된 건은
     * 신청자에게 승인 안내·결재자에게 자동 승인 안내. 대화마다 가장 이른 날짜 메일이 첫 메일이고 나머지는 그 답장이다
     * (2026-10-26 사용자 결정). 참조 안내도 자동 승인된 건마다 한 통이고, 가장 이른 날짜 안내에 나머지가 답장으로 붙는다
     * (2026-10-26 M-02 피드백: 예전에는 날짜를 모아 한 통이었다).
     */
    public void sendBatch(BatchMail batch) {
        if (!batch.registered.isEmpty()) {
            sendRegisteredBatch(batch);
            return;
        }
        List<LeaveRequest> all = new ArrayList<>(batch.submitted);
        all.addAll(batch.autoApproved);
        if (all.isEmpty()) {
            return;
        }
        all.sort(Comparator.comparing(LeaveRequest::getStartDate));
        Employee applicant = all.get(0).getEmployee();
        boolean first = true;
        for (LeaveRequest r : all) {
            Info info = info(r, batchOf(all, r), period(r), amount(r), 1);
            boolean root = first;
            if (batch.autoApproved.contains(r)) {
                mailWithLeadCc(applicant, null,
                        LeaveMailTemplates.batchAutoApproved(info, domain(), baseUrl(), batch.by, batch.setting, root));
                mailEach(batch.approvers, e -> LeaveMailTemplates.batchAutoApprovedInfo(info, domain(), baseUrl(),
                        batch.by, batch.setting, root));
            } else {
                mailWithLeadCc(applicant, null, LeaveMailTemplates.batchSubmitted(info, domain(), baseUrl(), root));
                mailEach(batch.approvers, e -> LeaveMailTemplates.batchApprovalRequest(info, domain(), baseUrl(), root));
            }
            first = false;
        }
        boolean firstCc = true;
        for (LeaveRequest r : all) {
            if (batch.autoApproved.contains(r)) {
                autoCcNotice(r, info(r, batchOf(all, r), period(r), amount(r), 1), CcEvent.APPROVED, batch.approvers,
                        batch.by, batch.setting, firstCc);
                firstCc = false;
            }
        }
    }

    /**
     * 인사관리자 묶음 등록의 메일: 날짜순으로 건마다 직원에게(담당 팀장 참조) 등록 안내, 가장 이른 날짜가 대화의 첫 메일이고
     * 나머지는 그 답장. 참조 안내도 날짜마다 한 통이고 둘째부터 답장(직원 묶음 신청과 같다, 2026-10-27 M-08 피드백).
     */
    private void sendRegisteredBatch(BatchMail batch) {
        List<Registered> items = batch.registered.stream()
                .sorted(Comparator.comparing(i -> i.request().getStartDate())).toList();
        List<LeaveRequest> all = items.stream().map(Registered::request).toList();
        Handler by = handler(batch.registrar);
        boolean first = true;
        for (Registered i : items) {
            LeaveRequest r = i.request();
            Info info = info(r, batchOf(all, r), period(r), amount(r), 1);
            mailWithLeadCc(r.getEmployee(), i.lead(), i.past()
                    ? LeaveMailTemplates.registeredPast(info, domain(), baseUrl(), by, first)
                    : LeaveMailTemplates.registered(info, domain(), baseUrl(), by, first));
            ccNotice(r, info, i.past() ? CcEvent.REGISTERED : CcEvent.APPROVED, i.lead(), batch.registrar, by, null,
                    first);
            first = false;
        }
    }

    /** 승인: 신청자, 담당 팀장(결재한 사람이 아니면)은 참조. */
    public void approved(LeaveRequest r, Employee approver, Employee lead) {
        Handler by = handler(approver);
        notify(r.getEmployee(), "LEAVE_APPROVED", "휴가가 승인되었습니다.",
                summary(r) + " · " + by.title(), "/my-leaves");
        notify(lead, "LEAVE_APPROVED_INFO", "팀원 휴가 승인",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + by.title() + " 승인", "/calendar");
        mailWithLeadCc(r.getEmployee(), lead, LeaveMailTemplates.approved(info(r), domain(), baseUrl(), by));
        ccNotice(r, CcEvent.APPROVED, lead, approver, by, null);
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
     * @param leftover 휴가 기간 중 금지 기간 밖에 남는 근무일(오늘부터는 다시 신청, 지난 날짜는 인사관리자 등록 안내)
     */
    public void blackoutRejected(LeaveRequest r, Employee actor, String reason,
                                 LeaveMailTemplates.BlackoutLeftover leftover) {
        Handler by = handler(actor);
        deliver(List.of(r.getEmployee()), "LEAVE_REJECTED", "휴가가 반려되었습니다.",
                summary(r) + " · " + by.title() + " · " + reason + " · " + LeaveMailTemplates.blackoutGuide(leftover),
                "/my-leaves", LeaveMailTemplates.blackoutRejected(info(r), domain(), baseUrl(), by, reason, leftover));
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
        ccNotice(r, CcEvent.CANCELLED, lead, approver, by, null);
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
        ccNotice(r, CcEvent.CANCELLED, lead, actor, by, null);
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
        ccNotice(r, CcEvent.CANCELLED, lead, hr, by, null);
    }

    /**
     * 연차 사용 금지 기간 등록으로 승인된 휴가가 강제로 취소됨: 신청자, 담당 팀장은 참조.
     *
     * @param period   금지 기간 "2026-12-24 ~ 2026-12-31"
     * @param leftover 휴가 기간 중 금지 기간 밖에 남는 근무일(다시 신청·인사관리자 등록 안내)
     */
    public void blackoutCancelled(LeaveRequest r, Employee actor, String period, String reason,
                                  LeaveMailTemplates.BlackoutLeftover leftover, Employee lead) {
        Handler by = handler(actor);
        notify(r.getEmployee(), "LEAVE_FORCE_CANCELLED", "휴가가 강제로 취소되었습니다.",
                summary(r) + " · 연차 사용 금지 기간(" + period + ") 등록으로 강제 취소"
                        + " · " + LeaveMailTemplates.blackoutGuide(leftover), "/my-leaves");
        notify(lead, "LEAVE_CANCELLED_INFO", "팀원 휴가 강제 취소",
                r.getEmployee().getName() + "님의 " + summary(r) + " · 연차 사용 금지 기간(" + period + ") 등록으로 강제 취소",
                "/calendar");
        mailWithLeadCc(r.getEmployee(), lead,
                LeaveMailTemplates.blackoutCancelled(info(r), domain(), baseUrl(), by, period, reason, leftover));
        ccNotice(r, CcEvent.CANCELLED, lead, actor, by, null);
    }

    /**
     * 휴직이 확정돼(승인·자동 승인·직접 등록·연장) 겹치는 결재 대기 신청이 자동 반려됨: 신청자(휴직 결정 7).
     * 금지 기간 자동 반려({@link #blackoutRejected})와 같은 모양이고 안내 문장만 휴직에 맞춘다.
     *
     * @param by         처리자(결재자·인사관리자). 팀장 공석 설정의 자동 승인이면 null(메일에 처리자 줄 없음)
     * @param type       휴직 종류 이름(예: 육아휴직). 빈 이름은 호출하는 쪽에서 "휴직"으로 바꿔 넘긴다
     * @param period     휴직 기간 "2027-01-04 ~ 2027-06-30"
     * @param canReapply 휴가 기간에 휴직 기간 밖의 근무일이 있음
     */
    public void absenceRejected(LeaveRequest r, Handler by, String type, String period, String reason,
                                boolean canReapply) {
        deliver(List.of(r.getEmployee()), "LEAVE_REJECTED", "휴가가 반려되었습니다.",
                summary(r) + " · " + type + " 기간(" + period + ") 확정으로 자동 반려 · "
                        + LeaveMailTemplates.absenceGuide(canReapply),
                "/my-leaves", LeaveMailTemplates.absenceRejected(info(r), domain(), baseUrl(), by, type, period,
                        reason, canReapply));
    }

    /**
     * 휴직이 확정돼 겹치는 승인 휴가(취소 요청 중 포함)가 자동 취소되고 연차를 돌려받음: 신청자, 담당 팀장은 참조
     * (금지 기간 자동 취소 {@link #blackoutCancelled} 와 같다). 휴가 메일 참조 안내도 보낸다.
     *
     * @param actor 처리한 사람(참조 안내에서 뺀다). 팀장 공석 설정의 자동 승인이면 null
     * @param by    처리자 표시. actor 가 null 이면 null
     * @param type  휴직 종류 이름(예: 육아휴직). 빈 이름은 호출하는 쪽에서 "휴직"으로 바꿔 넘긴다
     */
    public void absenceCancelled(LeaveRequest r, Employee actor, Handler by, String type, String period,
                                 String reason, boolean canReapply, Employee lead) {
        notify(r.getEmployee(), "LEAVE_FORCE_CANCELLED", "휴가가 강제로 취소되었습니다.",
                summary(r) + " · " + type + " 기간(" + period + ") 확정으로 자동 취소 · 연차는 돌려받았습니다. · "
                        + LeaveMailTemplates.absenceGuide(canReapply), "/my-leaves");
        notify(lead, "LEAVE_CANCELLED_INFO", "팀원 휴가 강제 취소",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + type + " 기간(" + period
                        + ") 확정으로 자동 취소",
                "/calendar");
        mailWithLeadCc(r.getEmployee(), lead, LeaveMailTemplates.absenceCancelled(info(r), domain(), baseUrl(), by,
                type, period, reason, canReapply));
        ccNotice(r, CcEvent.CANCELLED, lead, actor, by, null);
    }

    /** 인사관리자 강제 등록(바로 승인): 신청자, 담당 팀장은 참조. */
    public void registered(LeaveRequest r, Employee hr, Employee lead) {
        registered(r, hr, lead, false);
    }

    /**
     * @param past 시작일이 오늘 이전(지난 날짜 등록). 승인 안내 대신 등록 전용 메일을 보내고, 참조 안내도 "등록"으로 쓴다
     *             (2026-10-23 사용자 답변)
     */
    public void registered(LeaveRequest r, Employee hr, Employee lead, boolean past) {
        registered(r, hr, lead, past, null);
    }

    /** @param batch 여러 날짜를 한 번에 등록하면 알림만 보내고 메일은 {@link #sendBatch} 로 미룬다 */
    public void registered(LeaveRequest r, Employee hr, Employee lead, boolean past, BatchMail batch) {
        Handler by = handler(hr);
        notify(r.getEmployee(), "LEAVE_REGISTERED", "휴가가 등록되었습니다.",
                summary(r) + " · " + by.title() + " 등록", "/my-leaves");
        notify(lead, "LEAVE_APPROVED_INFO", "팀원 휴가 등록",
                r.getEmployee().getName() + "님의 " + summary(r) + " · " + by.title() + " 등록", "/calendar");
        if (batch != null) {
            batch.registered.add(new Registered(r, lead, past));
            batch.registrar = hr;
            return;
        }
        mailWithLeadCc(r.getEmployee(), lead, past
                ? LeaveMailTemplates.registeredPast(info(r), domain(), baseUrl(), by)
                : LeaveMailTemplates.registered(info(r), domain(), baseUrl(), by));
        ccNotice(r, past ? CcEvent.REGISTERED : CcEvent.APPROVED, lead, hr, by, null);
    }

    /**
     * 휴가 참조 안내(개인 설정 › 휴가 메일 참조): 캘린더가 바뀌는 일(승인·등록·확정 취소·강제 취소·금지 기간 자동 취소)에만
     * 부른다. 신청자가 고른 사람(없으면 재직자 전원)에게 숨은 참조 한 통. 결과 메일을 이미 받는 담당 팀장과 처리한 사람은 뺀다.
     * "동료에게 종류 숨기기" 종류는 고르지 않아 전원에게 갈 때만 "휴가"로 쓴다(직접 고른 사람에게는 그대로).
     */
    private void ccNotice(LeaveRequest r, CcEvent event, Employee lead, Employee actor, Handler by,
                          String autoSetting) {
        if (mailCc != null) {
            ccNotice(r, info(r), event, lead, actor, by, autoSetting, null);
        }
    }

    /**
     * @param info    안내할 휴가 한 건
     * @param ccFirst 묶음 신청 자동 승인으로 날짜마다 보낼 때 가장 이른 날짜면 true(새 메일), 나머지 false(답장).
     *                한 통만 보내면 null
     */
    private void ccNotice(LeaveRequest r, Info info, CcEvent event, Employee lead, Employee actor, Handler by,
                          String autoSetting, Boolean ccFirst) {
        ccNoticeExcluding(r, info, event, Arrays.asList(lead, actor), by, autoSetting, ccFirst);
    }

    /**
     * 자동 승인·취소 자동 승인의 참조 안내: 자동 승인 안내를 이미 받은 결재자 모두를 뺀다. 결재자는 팀장 한 명이거나
     * (최상위 부서 팀장 공석 설정이면) 인사관리자 여럿이다(2026-10-28).
     */
    private void autoCcNotice(LeaveRequest r, Info info, CcEvent event, Collection<Employee> approvers, Handler by,
                              String autoSetting, Boolean ccFirst) {
        ccNoticeExcluding(r, info, event, approvers, by, autoSetting, ccFirst);
    }

    /** @param excluded 참조 안내에서 뺄 사람(결과 메일을 이미 받는 담당 팀장·결재자, 처리한 사람). null 은 건너뛴다 */
    private void ccNoticeExcluding(LeaveRequest r, Info info, CcEvent event, Collection<Employee> excluded, Handler by,
                                   String autoSetting, Boolean ccFirst) {
        if (mailCc == null) {
            return;
        }
        Set<Long> exclude = excluded.stream().filter(Objects::nonNull).map(Employee::getId)
                .collect(Collectors.toCollection(HashSet::new));
        MailCcService.Recipients recipients = mailCc.recipientsFor(r.getEmployee(), exclude);
        if (recipients.people().isEmpty()) {
            return;
        }
        if (!recipients.chosen() && r.getLeaveType().isHiddenFromCoworkers()) {
            info = info.withLeaveLabel(LeaveMailTemplates.HIDDEN_LEAVE_LABEL);
        }
        // 누가 처리했는지(처리자 줄)와 자동 승인이면 따른 설정도 함께 알린다(2026-10-21 사용자 요청)
        LeaveMailTemplates.Mail mail = LeaveMailTemplates.ccNotice(info, event,
                r.getStartDate().toString(), baseUrl(), by, autoSetting);
        if (ccFirst != null) {
            mail = LeaveMailTemplates.ccThreaded(mail, info, domain(), ccFirst);
        }
        eventPublisher.publishEvent(new LeaveCcMail(recipients.people().stream().map(Employee::getEmail).toList(),
                mail.subject(), mail.content().text(), mail.content().html(), mail.messageId(), mail.inReplyTo()));
    }

    /**
     * 신청 자동 승인(팀 설정): 신청자에게는 승인 안내(접수 안내 대신 이 메일이 대화의 첫 메일), 결재자에게는 결재 요청 대신
     * 자동 승인 안내. 결재자가 팀장이면 그 팀장, 최상위 팀장 본인 신청(자기 부서 설정)이면 없음, 최상위 부서 팀장 공석
     * 설정이면 인사관리자 전원(결재함에서 결재했을 사람들).
     *
     * @param by      처리자(결재자: 팀장, 최상위 팀장 본인 신청이면 본인). 팀장 공석 설정이면 null(메일에 처리자 줄 없음)
     * @param setting 따른 설정 이름("홍길동 팀장 설정" 등)
     */
    public void autoApproved(LeaveRequest r, Handler by, String setting, Collection<Employee> approvers) {
        autoApproved(r, by, setting, approvers, null, true);
    }

    /**
     * @param batch    묶음 신청이면 알림만 보내고 메일은 {@link #sendBatch} 로 미룬다
     * @param atSubmit 신청과 함께 승인(이 메일이 대화의 첫 메일). 스위치를 켤 때·기동 때 처리한 결재 대기 건은 접수 메일이 이미
     *                 첫 메일이라 답장으로 보낸다(같은 Message-ID 를 두 번 쓰면 받는 쪽이 뒤 메일을 버릴 수 있다)
     */
    public void autoApproved(LeaveRequest r, Handler by, String setting, Collection<Employee> approvers,
                             BatchMail batch, boolean atSubmit) {
        notify(r.getEmployee(), "LEAVE_APPROVED", "휴가가 승인되었습니다.",
                summary(r) + " · 자동 승인(" + setting + ")", "/my-leaves");
        String infoMessage = withApplicant(r) + " · 자동 승인(" + setting + ")";
        if (batch != null) {
            notifyAll(approvers, "LEAVE_APPROVED_INFO", "팀원 휴가 자동 승인", infoMessage, "/calendar");
            batch.autoApproved.add(r);
            batch.approvers = approvers;
            batch.by = by;
            batch.setting = setting;
            return;
        }
        Info info = info(r);
        mailWithLeadCc(r.getEmployee(), null,
                LeaveMailTemplates.autoApproved(info, domain(), baseUrl(), by, setting, atSubmit));
        deliver(approvers, "LEAVE_APPROVED_INFO", "팀원 휴가 자동 승인", infoMessage, "/calendar",
                LeaveMailTemplates.autoApprovedInfo(info, domain(), baseUrl(), by, setting, atSubmit));
        if (mailCc != null) {
            autoCcNotice(r, info, CcEvent.APPROVED, approvers, by, setting, null);
        }
    }

    /**
     * 서버가 켜질 때 본인 결재 처리({@code OwnApprovalStartup})에서 날짜가 지난 결재 대기 신청을 자동 취소함: 신청자.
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
        if (mailCc != null) {
            autoCcNotice(r, info, CcEvent.CANCELLED, approvers, by, setting, null);
        }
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
        notifyAll(recipients, type, title, message, link);
        mailEach(recipients, mailFor);
    }

    /** 앱 알림을 받는 사람마다 한 건(같은 사람은 한 번). */
    private void notifyAll(Collection<Employee> recipients, String type, String title, String message, String link) {
        unique(recipients).forEach(e -> notificationService.notify(e.getId(), type, title, message, link));
    }

    /** 메일을 받는 사람마다 한 통(같은 주소는 한 번, 메일을 받을 수 없는 사람은 뺌). 표에 수신자 줄을 넣는다. */
    private void mailEach(Collection<Employee> recipients, Function<Employee, LeaveMailTemplates.Mail> mailFor) {
        Set<String> sent = new HashSet<>();
        unique(recipients).stream()
                .filter(LeaveMessenger::mailable)
                .filter(e -> sent.add(e.getEmail()))
                .forEach(e -> {
                    LeaveMailTemplates.Mail mail = mailFor.apply(e);
                    publish(List.of(e.getEmail()), List.of(), mail, mail.content().withRecipient(e.getName()));
                });
    }

    private static Collection<Employee> unique(Collection<Employee> recipients) {
        Map<Long, Employee> unique = new LinkedHashMap<>();
        recipients.stream().filter(Objects::nonNull).forEach(e -> unique.putIfAbsent(e.getId(), e));
        return unique.values();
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

    /** 한 건의 메일 정보. 묶음 신청의 건이면 묶음 대화(Message-ID)에 붙도록 묶음의 다른 건을 읽는다. */
    private Info info(LeaveRequest r) {
        LeaveMailTemplates.Batch batch = null;
        if (r.getBatchRootId() != null && requestRepository != null) {
            List<LeaveRequest> all = requestRepository.findByBatchRootIdOrderByStartDateAsc(r.getBatchRootId());
            batch = all.isEmpty() ? null : batchOf(all, r);
        }
        return info(r, batch, period(r), amount(r), 1);
    }

    private static Info info(LeaveRequest r, LeaveMailTemplates.Batch batch, String period, String amount,
                             int count) {
        Employee e = r.getEmployee();
        String label = r.getLeaveType().getName()
                + (r.getSpecialRuleName() != null ? " (" + r.getSpecialRuleName() + ")" : "");
        return new Info(r.getId() != null ? r.getId() : 0L, createdMillis(r), e.getName(),
                e.getTeamNames(),
                label, period, amount, r.getReason(), batch, count, r.isDirectRegistered());
    }

    /**
     * 묶음 대화: 첫 신청(묶음 ID 의 건, 없으면 가장 이른 건)으로 Message-ID 를 잇고, 제목에는 그 건(item)의 날짜만
     * ("11/17", 2026-10-26 M-02 피드백: 예전에는 묶음 전체 날짜 "11/17, 11/19").
     */
    private static LeaveMailTemplates.Batch batchOf(List<LeaveRequest> all, LeaveRequest item) {
        Long rootId = all.get(0).getBatchRootId();
        LeaveRequest root = all.stream().filter(r -> Objects.equals(r.getId(), rootId)).findFirst()
                .orElse(all.get(0));
        return new LeaveMailTemplates.Batch(rootId != null ? rootId : 0L, createdMillis(root), dates(List.of(item)));
    }

    private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M/d");
    private static final DateTimeFormatter YEAR_MONTH_DAY = DateTimeFormatter.ofPattern("yyyy/M/d");

    /** "10/10, 10/14 ~ 10/15". 연도가 섞이면(12월·1월) 연도를 붙인다. */
    private static String dates(List<LeaveRequest> requests) {
        boolean oneYear = requests.stream().map(r -> r.getStartDate().getYear()).distinct().count() == 1
                && requests.stream().allMatch(r -> r.getEndDate().getYear() == r.getStartDate().getYear());
        DateTimeFormatter f = oneYear ? MONTH_DAY : YEAR_MONTH_DAY;
        return requests.stream()
                .map(r -> r.getStartDate().equals(r.getEndDate())
                        ? r.getStartDate().format(f)
                        : r.getStartDate().format(f) + " ~ " + r.getEndDate().format(f))
                .collect(Collectors.joining(", "));
    }

    private static long createdMillis(LeaveRequest r) {
        return r.getCreatedAt() != null ? r.getCreatedAt().toEpochMilli() : 0L;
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
            // 달력일 기준 경조사·공가 규정: 일수에 주말·공휴일이 들어 있다고 알린다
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
