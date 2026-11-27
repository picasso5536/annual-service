package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.util.ArrayList;
import java.util.List;

/**
 * 휴가 결재 메일 내용. 모양은 {@link MailLayout}(제목 → 안내 문장 → 표 → 바로가기, HTML + 일반 텍스트).
 *
 * <p>결재는 한 번(팀장·인사관리자·시스템 관리자 중 한 명)으로 확정된다. 신청 건 하나에 대화(Thread)가 둘 있다.
 * 각 대화의 첫 메일은 신청 번호로 정한 Message-ID 를 쓰고, 이후 메일은 그 ID 에 답장(RE: 같은 제목)으로 붙는다.
 * <ul>
 *   <li>APPLICANT: 신청 접수(또는 인사관리자 강제 등록) → 승인·반려·취소 결과.
 *       담당 팀장이 아닌 사람이 처리한 결과는 담당 팀장을 참조(CC)로 걸어 한 통으로 보낸다</li>
 *   <li>APPROVER: 결재 요청 → 신청 철회·취소 요청</li>
 * </ul>
 * 제목은 신청 건마다 하나(받는 사람과 대화에 상관없이 같음)이고, 답장의 References 에는 두 대화의 첫 메일 ID 를 모두 넣는다.
 * Gmail 은 제목과 References 가 맞아야 같은 대화로 묶으므로, 참조로 받은 팀장의 메일함에서도 결재 요청 대화에 이어 붙는다.
 * 첫 메일이 보내지지 않은 대화에 답장하면(예: 팀장이 없어 결재 요청이 인사관리자에게 감) 새 대화처럼 보일 뿐 문제는 없다.
 * 표의 수신자 줄은 받는 사람마다 따로 보낼 때 넣는다({@link Content#withRecipient}).
 *
 * <p>묶음 신청(떨어진 날짜를 한 번에 신청, {@link Batch})은 신청 건이 여럿이어도 대화는 묶음 하나에 둘이다. 신청 메일도
 * 건마다 한 통인데, 첫 날짜 메일이 대화의 첫 메일이고 나머지 날짜 메일은 그 답장이다(2026-10-26 사용자 결정: 하나씩 신청할 때
 * 앞 메일에 답장으로 다는 것과 같게). 건마다 나중에 오는 메일(승인·반려·취소 등)도 같은 대화에 답장이다. 표에는 그 건의 날짜만 나온다.
 */
public final class LeaveMailTemplates {

    private static final String PREFIX = "[연차관리] ";
    private static final String MY_LEAVES = "내 휴가 확인하기";
    private static final String APPROVALS = "결재 바로가기";
    private static final String CALENDAR = "캘린더 보기";
    private static final String DONE = "아래 휴가 내역은 승인 완료 상태입니다.";
    /** 자동 처리 메일의 둘째 줄(2026-10-27 사용자 문구) */
    private static final String SEE_BELOW = "자세한 내용은 아래를 참고하세요.";
    private static final String RESTORED = "차감된 연차는 복원되었습니다.";
    /** 본인이 하지 않은 취소(인사관리자 강제 취소·금지 기간 등록 취소)에 붙이는 안내 */
    static final String ASK_MANAGER = "문제가 있을 시 담당자에게 문의하세요.";
    /**
     * 금지 기간으로 반려·취소된 휴가: 금지 기간 밖의 근무일이 오늘부터 있으면 다시 신청 안내, 지난 날만 있으면 인사관리자
     * 등록 안내(직원은 지난 날짜를 신청할 수 없다), 둘 다면 둘 다, 없으면 문의 안내({@link BlackoutLeftover})
     */
    private static final String BLACKOUT_REAPPLY =
            "금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다. (자세한 내용은 관리자에게 문의하세요)";
    private static final String BLACKOUT_ASK_HR_PAST =
            "금지 기간과 겹치지 않는 지난 날짜는 인사관리자에게 등록을 요청해 주시기 바랍니다.";
    private static final String BLACKOUT_REAPPLY_AND_ASK_HR_PAST =
            "금지 기간과 겹치지 않는 날 중 오늘부터의 날짜는 다시 신청하고, 지난 날짜는 인사관리자에게 등록을 요청해 주시기 바랍니다.";
    private static final String BLACKOUT_ASK = "자세한 내용은 관리자에게 문의하세요.";
    /** 휴직으로 반려·취소된 휴가: 휴직 기간 밖의 근무일이 있으면 그 날 다시 신청(휴직 중이면 인사관리자 등록) 안내 */
    private static final String ABSENCE_REAPPLY =
            "휴직 기간과 겹치지 않는 날은 다시 신청하거나 인사관리자에게 등록을 요청해 주시기 바랍니다.";

    private LeaveMailTemplates() {
    }

    /** 메일 대화: 신청자, 결재자, 참조 안내(묶음 신청 자동 승인을 날짜마다 보낼 때) */
    public enum Thread { APPLICANT, APPROVER, CC }

    /**
     * 메일에 쓰는 신청 정보.
     *
     * @param createdEpochMillis 신청 시각. 신청 번호와 함께 Message-ID 에 넣어 DB 를 초기화해도 대화가 섞이지 않게 한다
     * @param leaveLabel         휴가 구분(경조사·공가 규정 포함, 예: "경조사 휴가 (생일)")
     * @param period             기간(예: "2026-10-14 ~ 2026-10-15", 하루면 날짜 하나). 여러 건을 한 통에 담으면 날짜 목록
     *                           ("10/10, 10/14")
     * @param amount             일수·시간(예: "2일", "0.5일", "2시간"). 여러 건이면 합계
     * @param batch              묶음 신청이면 그 대화, 아니면 null
     * @param count              이 메일이 담은 신청 건수. 2건 이상이면 표에 "날짜·건수·합계" 줄을 쓴다
     * @param directRegistered   인사관리자가 직접 등록한 휴가인지. true 면 사유 줄 이름이 "등록 사유"(그 휴가의 모든 메일)
     */
    public record Info(long requestId, long createdEpochMillis, String applicantName, String departmentName,
                       String leaveLabel, String period, String amount, String reason, Batch batch, int count,
                       boolean directRegistered) {

        /** 직원이 신청한 휴가(직접 등록 아님). */
        public Info(long requestId, long createdEpochMillis, String applicantName, String departmentName,
                    String leaveLabel, String period, String amount, String reason, Batch batch, int count) {
            this(requestId, createdEpochMillis, applicantName, departmentName, leaveLabel, period, amount, reason,
                    batch, count, false);
        }

        /** 한 건, 묶음 아님, 직원이 신청한 휴가. */
        public Info(long requestId, long createdEpochMillis, String applicantName, String departmentName,
                    String leaveLabel, String period, String amount, String reason) {
            this(requestId, createdEpochMillis, applicantName, departmentName, leaveLabel, period, amount, reason,
                    null, 1);
        }

        /** 휴가 구분만 바꾼 정보(참조 안내에서 종류를 가릴 때). */
        public Info withLeaveLabel(String label) {
            return new Info(requestId, createdEpochMillis, applicantName, departmentName, label, period, amount,
                    reason, batch, count, directRegistered);
        }

        /** 직접 등록한 휴가로 표시한 정보. */
        public Info asDirectRegistered() {
            return new Info(requestId, createdEpochMillis, applicantName, departmentName, leaveLabel, period, amount,
                    reason, batch, count, true);
        }
    }

    /**
     * 묶음 신청의 대화. 묶음에 속한 신청은 건마다 저장·결재되지만 메일은 모두 이 대화에 붙는다.
     *
     * @param rootId                 묶음의 첫 신청 ID
     * @param rootCreatedEpochMillis 첫 신청 시각(건마다 대화와 같이 Message-ID 에 넣는다)
     * @param dates                  이 메일이 안내하는 건의 날짜("11/17"). 제목에 쓴다(2026-10-26 전에는 묶음 전체 날짜)
     */
    public record Batch(long rootId, long rootCreatedEpochMillis, String dates) {
    }

    /** 참조 안내의 사건 종류: 승인(자동 승인 포함), 인사관리자 등록, 확정 취소. */
    public enum CcEvent { APPROVED, REGISTERED, CANCELLED }

    /** 대화 첫 메일이면 messageId, 답장이면 inReplyTo 와 references(두 대화의 첫 메일 ID)가 채워진다. */
    public record Mail(String subject, Content content, String messageId, String inReplyTo, List<String> references) {

        /** 일반 텍스트 본문(수신자 줄 없이). */
        public String body() {
            return content.text();
        }
    }

    /**
     * 처리한 사람. 메일 표에 "처리자: 홍길동 (팀장)" 으로 들어간다.
     *
     * @param role 처리한 자격(예: "팀장", "인사관리자", "시스템 관리자", "신청자")
     */
    public record Handler(String role, String name) {

        /** 앱 알림에 쓰는 이름: "팀장 홍길동님" */
        public String title() {
            return role + " " + name + "님";
        }

        /** 메일 안내 문장에 쓰는 이름: "홍길동님" (자격은 표의 처리자 줄에 나온다) */
        public String honorific() {
            return name + "님";
        }

        /** 표에 쓰는 이름: "홍길동 (팀장)" */
        public String display() {
            return name + " (" + role + ")";
        }
    }

    // --- 신청자 대화 ---

    /** 결재 진행은 처리 상태 줄("결재 대기")로만 알린다(결재 경로 줄은 처리 상태와 겹쳐 넣지 않는다). */
    public static Mail submitted(Info info, String domain, String baseUrl) {
        Content content = content("휴가 신청 접수 안내",
                List.of("휴가 신청이 접수되었습니다.", "결재가 처리되면 안내 메일이 발송됩니다."),
                null, info, List.of(), "결재 대기", MY_LEAVES, baseUrl, "/my-leaves");
        return root(info, Thread.APPLICANT, domain, content);
    }

    /**
     * 인사관리자가 대신 등록(바로 승인됨). 신청 접수 대신 이 메일이 대화의 첫 메일이 된다.
     * 담당 팀장이 참조로 함께 받을 수 있어 문장은 신청자 이름으로 쓴다(이하 결과 메일 모두 같음).
     */
    public static Mail registered(Info info, String domain, String baseUrl, Handler by) {
        return registered(info, domain, baseUrl, by, true);
    }

    /**
     * @param first 대화의 첫 메일이면 true. 여러 날짜를 한 번에 등록하면(info.batch()) 가장 이른 날짜만 true 이고 나머지는
     *              그 답장이다(2026-10-27 M-08 피드백)
     */
    public static Mail registered(Info info, String domain, String baseUrl, Handler by, boolean first) {
        Content content = content("휴가 등록 안내",
                withBatchNote(info, first, List.of(by.honorific() + "이 " + info.applicantName() + "님의 휴가를 등록했습니다.",
                        DONE)),
                "처리자", by, info, REGISTER_REASON, List.of(), "승인 완료", MY_LEAVES, baseUrl, "/my-leaves");
        return threadMail(info, Thread.APPLICANT, domain, content, first);
    }

    /**
     * 인사관리자가 지난 날짜 휴가를 등록(시작일이 오늘 이전, 2026-10-23 사용자 답변). 직원은 지난 날짜를 신청할 수 없어
     * 결재·승인이 아닌 "등록됨"만 알린다. {@link #registered} 처럼 신청자 대화의 첫 메일이다.
     */
    public static Mail registeredPast(Info info, String domain, String baseUrl, Handler by) {
        return registeredPast(info, domain, baseUrl, by, true);
    }

    /** @param first {@link #registered(Info, String, String, Handler, boolean)} 와 같다 */
    public static Mail registeredPast(Info info, String domain, String baseUrl, Handler by, boolean first) {
        Content content = content("휴가 등록 안내",
                withBatchNote(info, first, List.of(
                        by.honorific() + "이 " + info.applicantName() + "님의 지난 날짜의 휴가 사용을 기록했습니다.",
                        "휴가 내역과 연차 잔여에 반영되었습니다.")),
                "등록한 사람", by, info, REGISTER_REASON, List.of(), "등록 완료", MY_LEAVES, baseUrl, "/my-leaves");
        return threadMail(info, Thread.APPLICANT, domain, content, first);
    }

    /** 묶음 등록의 첫 메일에만 "다른 날짜는 답장으로" 안내를 덧붙인다. 묶음이 아니거나 답장이면 그대로 */
    private static List<String> withBatchNote(Info info, boolean first, List<String> intro) {
        if (info.batch() == null || !first) {
            return intro;
        }
        List<String> lines = new ArrayList<>(intro);
        lines.add("함께 등록한 다른 날짜는 이 메일에 답장으로 한 건씩 안내됩니다.");
        return lines;
    }

    /** 자가 승인도 같은 문장이다(누가 승인했는지는 표의 처리자 줄에 남는다). */
    public static Mail approved(Info info, String domain, String baseUrl, Handler by) {
        return applicantReply(info, domain, baseUrl, "휴가 승인 안내",
                List.of(info.applicantName() + "님의 휴가가 승인되었습니다.", DONE), by, List.of(), "승인 완료");
    }

    public static Mail rejected(Info info, String domain, String baseUrl, Handler by, String reason) {
        return applicantReply(info, domain, baseUrl, "휴가 반려 안내",
                List.of(by.honorific() + "이 휴가 신청을 반려했습니다."), by,
                List.of(Row.of("반려 사유", orNone(reason))), "반려");
    }

    /** 취소 요청 승인(또는 인사관리자의 취소 요청 건 확정). */
    public static Mail cancelApproved(Info info, String domain, String baseUrl, Handler by) {
        return applicantReply(info, domain, baseUrl, "휴가 취소 승인 안내",
                List.of(info.applicantName() + "님의 휴가 취소 요청이 승인되어 휴가가 취소되었습니다.", RESTORED), by,
                List.of(), "취소 완료");
    }

    public static Mail cancelRejected(Info info, String domain, String baseUrl, Handler by, String reason) {
        return applicantReply(info, domain, baseUrl, "휴가 취소 반려 안내",
                List.of(by.honorific() + "이 휴가 취소 요청을 반려했습니다.", "휴가가 승인 상태로 유지됩니다."), by,
                List.of(Row.of("반려 사유", orNone(reason))), "승인 유지");
    }

    /** 결재 대기 중인 신청을 인사관리자가 강제로 취소. */
    public static Mail cancelledByHr(Info info, String domain, String baseUrl, Handler by, String reason) {
        return applicantReply(info, domain, baseUrl, "휴가 신청 강제 취소 안내",
                List.of(info.applicantName() + "님의 휴가 신청이 " + by.honorific() + "에 의해 강제로 취소되었습니다.",
                        ASK_MANAGER), by,
                reason != null && !reason.isBlank() ? List.of(Row.of("취소 사유", reason)) : List.of(), "강제 취소");
    }

    /** 승인된 휴가를 인사관리자가 강제 취소(시작 후 포함). */
    public static Mail forceCancelled(Info info, String domain, String baseUrl, Handler by, String reason) {
        return applicantReply(info, domain, baseUrl, "휴가 강제 취소 안내",
                List.of(info.applicantName() + "님의 휴가가 " + by.honorific() + "에 의해 강제로 취소되었습니다.", RESTORED,
                        ASK_MANAGER), by,
                List.of(Row.of("취소 사유", orNone(reason))), "강제 취소");
    }

    /**
     * 연차 사용 금지 기간을 등록(또는 늘려 수정)해 승인된 휴가가 강제로 취소됨.
     *
     * @param period     금지 기간 "2026-12-24 ~ 2026-12-31"
     * @param reason   사유 "연차 사용 금지 기간 지정 (이름, 기간)"
     * @param leftover 휴가 기간 중 금지 기간 밖에 남는 근무일(다시 신청·인사관리자 등록 안내)
     */
    public static Mail blackoutCancelled(Info info, String domain, String baseUrl, Handler by, String period,
                                         String reason, BlackoutLeftover leftover) {
        return applicantReply(info, domain, baseUrl, "휴가 강제 취소 안내",
                List.of("연차 사용 금지 기간(" + period + ") 등록으로 인해 연차 사용이 강제로 취소되었습니다.", RESTORED,
                        blackoutGuide(leftover)), by,
                List.of(Row.of("취소 사유", orNone(reason))), "강제 취소");
    }

    /**
     * 연차 사용 금지 기간을 등록(또는 늘려 수정)해 결재 대기 신청이 반려됨. 일반 반려 메일에 안내 문장을 더한다.
     *
     * @param reason   사유 "연차 사용 금지 기간 지정 (이름, 기간)"
     * @param leftover 휴가 기간 중 금지 기간 밖에 남는 근무일(다시 신청·인사관리자 등록 안내)
     */
    public static Mail blackoutRejected(Info info, String domain, String baseUrl, Handler by, String reason,
                                        BlackoutLeftover leftover) {
        return applicantReply(info, domain, baseUrl, "휴가 반려 안내",
                List.of(by.honorific() + "이 휴가 신청을 반려했습니다.", blackoutGuide(leftover)), by,
                List.of(Row.of("반려 사유", orNone(reason))), "반려");
    }

    /**
     * 금지 기간으로 반려·취소된 휴가 기간 중, 금지 기간 밖에 남는 근무일이 언제인지. 직원은 오늘부터의 날짜만 신청할 수 있고
     * 지난 날짜는 인사관리자가 직접 등록하므로 안내가 갈린다(2026-11-24 최종 점검 L3: 전에는 지난 날만 남아도 "다시 신청"이라 했다).
     */
    public enum BlackoutLeftover {
        /** 남는 근무일 없음: 문의 안내 */
        NONE,
        /** 오늘부터의 근무일만: 다시 신청 */
        FUTURE,
        /** 지난 근무일만: 인사관리자 등록 요청 */
        PAST,
        /** 둘 다: 오늘부터는 다시 신청, 지난 날짜는 인사관리자 등록 요청 */
        BOTH;

        public static BlackoutLeftover of(boolean future, boolean past) {
            return future ? (past ? BOTH : FUTURE) : (past ? PAST : NONE);
        }
    }

    /** 금지 기간으로 반려·취소된 휴가의 안내 문장(메일·앱 알림 공통). */
    public static String blackoutGuide(BlackoutLeftover leftover) {
        return switch (leftover) {
            case NONE -> BLACKOUT_ASK;
            case FUTURE -> BLACKOUT_REAPPLY;
            case PAST -> BLACKOUT_ASK_HR_PAST;
            case BOTH -> BLACKOUT_REAPPLY_AND_ASK_HR_PAST;
        };
    }

    /**
     * 휴직이 확정돼 겹치는 승인 휴가가 자동 취소됨(휴직 결정 7). 금지 기간 자동 취소({@link #blackoutCancelled})와 같은 모양.
     *
     * @param by         처리자. 팀장 공석 설정의 자동 승인이면 null(처리자 줄 없음)
     * @param type       휴직 종류 이름(예: 육아휴직, 빈 이름은 호출하는 쪽에서 "휴직"). 첫 문장에 쓴다
     * @param period     휴직 기간 "2027-01-04 ~ 2027-06-30"
     * @param reason     사유 "육아휴직 기간(…)과 겹쳐 자동 취소되었습니다."(휴직 종류 이름)
     * @param canReapply 휴가 기간에 휴직 기간 밖의 근무일이 있음(그 날은 다시 신청 안내)
     */
    public static Mail absenceCancelled(Info info, String domain, String baseUrl, Handler by, String type,
                                        String period, String reason, boolean canReapply) {
        return applicantReply(info, domain, baseUrl, "휴가 강제 취소 안내",
                List.of(type + " 기간(" + period + ")이 확정되어 겹치는 휴가가 자동으로 취소되었습니다.", RESTORED,
                        absenceGuide(canReapply)), by,
                List.of(Row.of("취소 사유", orNone(reason))), "강제 취소");
    }

    /** 휴직이 확정돼 겹치는 결재 대기 신청이 자동 반려됨(휴직 결정 7). 첫 문장은 휴직 종류 이름(type)으로 시작한다. */
    public static Mail absenceRejected(Info info, String domain, String baseUrl, Handler by, String type,
                                       String period, String reason, boolean canReapply) {
        return applicantReply(info, domain, baseUrl, "휴가 반려 안내",
                List.of(type + " 기간(" + period + ")이 확정되어 겹치는 휴가 신청이 자동으로 반려되었습니다.",
                        absenceGuide(canReapply)), by,
                List.of(Row.of("반려 사유", orNone(reason))), "반려");
    }

    /** 휴직으로 반려·취소된 휴가의 안내 문장(메일·앱 알림 공통). 휴직 중에는 로그인할 수 없어 인사관리자 등록을 함께 안내한다 */
    public static String absenceGuide(boolean canReapply) {
        return canReapply ? ABSENCE_REAPPLY : BLACKOUT_ASK;
    }

    // --- 결재자 대화 ---

    public static Mail approvalRequest(Info info, String domain, String baseUrl) {
        Content content = content("휴가 결재 요청",
                List.of(info.applicantName() + "님이 휴가를 신청했습니다.", "결재를 부탁드립니다."),
                null, info, List.of(), "결재 대기", APPROVALS, baseUrl, "/approvals");
        return root(info, Thread.APPROVER, domain, content);
    }

    /** @param waiting 이 메일을 받는 결재자의 결재함에 남은 신청 수(취소 요청 포함) */
    public static Mail withdrawn(Info info, String domain, String baseUrl, int waiting) {
        Content content = content("휴가 신청 철회 안내",
                List.of(info.applicantName() + "님이 결재 대기 중이던 휴가 신청을 취소했습니다.",
                        waiting > 0 ? "결재 대기 중인 연차 " + waiting + "건" : "결재 대기 중인 연차 없음"),
                new Handler("신청자", info.applicantName()), info, List.of(), "신청 취소",
                APPROVALS, baseUrl, "/approvals");
        return reply(info, Thread.APPROVER, domain, content);
    }

    public static Mail cancelRequested(Info info, String domain, String baseUrl, String cancelReason) {
        Content content = content("휴가 취소 결재 요청",
                List.of(info.applicantName() + "님이 승인된 휴가의 취소를 요청했습니다.", "결재를 부탁드립니다."),
                null, info, List.of(Row.of("취소 사유", orNone(cancelReason))), "취소 요청",
                APPROVALS, baseUrl, "/approvals");
        return reply(info, Thread.APPROVER, domain, content);
    }

    // --- 담당 팀장에게만 ---

    /**
     * 신청자 본인이 처리한 확정 취소(인사관리자의 본인 휴가 취소 등)를 담당 팀장에게 알린다. 신청자에게 갈 메일이 없어
     * 참조로 걸 수 없을 때만 쓴다. 결재 요청 대화에 답장으로 붙는다.
     */
    public static Mail leadCancelledInfo(Info info, String domain, String baseUrl, Handler by) {
        Content content = content("팀원 휴가 취소 안내", List.of(info.applicantName() + "님의 승인된 휴가가 취소되었습니다."),
                by, info, List.of(), "취소 완료", CALENDAR, baseUrl, "/calendar");
        return reply(info, Thread.APPROVER, domain, content);
    }

    // --- 자동 승인(팀 설정) ---

    /**
     * 신청 자동 승인: 신청자. 접수 안내 없이 바로 승인되므로 이 메일이 신청자 대화의 첫 메일이다.
     *
     * @param setting 따른 설정 이름("홍길동 팀장 설정", 최상위 팀장 본인 신청이면 "경영지원팀 설정")
     */
    public static Mail autoApproved(Info info, String domain, String baseUrl, Handler by, String setting) {
        return autoApproved(info, domain, baseUrl, by, setting, true);
    }

    /**
     * @param atSubmit 신청과 함께 승인되면 true(대화의 첫 메일). 자동 승인을 켤 때 처리한 결재 대기 건은 접수 메일이 이미
     *                 첫 메일이라 false(답장)
     */
    public static Mail autoApproved(Info info, String domain, String baseUrl, Handler by, String setting,
                                    boolean atSubmit) {
        Content content = content("휴가 승인 안내",
                List.of(info.applicantName() + (atSubmit
                        ? "님의 휴가가 자동 승인 설정으로 인해 자동승인 되었습니다."
                        : "님의 결재 대기 중이던 휴가가 자동 승인 설정으로 인해 자동승인 되었습니다."), SEE_BELOW),
                by, info, List.of(Row.of("결재 방식", "자동 승인 (" + setting + ")")), "승인 완료",
                MY_LEAVES, baseUrl, "/my-leaves");
        return threadMail(info, Thread.APPLICANT, domain, content, atSubmit);
    }

    /** 신청 자동 승인: 결재자(결재 요청 대신). 결재자 대화의 첫 메일이다. */
    public static Mail autoApprovedInfo(Info info, String domain, String baseUrl, Handler by, String setting) {
        return autoApprovedInfo(info, domain, baseUrl, by, setting, true);
    }

    /** @param atSubmit {@link #autoApproved(Info, String, String, Handler, String, boolean)} 와 같다 */
    public static Mail autoApprovedInfo(Info info, String domain, String baseUrl, Handler by, String setting,
                                        boolean atSubmit) {
        Content content = content("휴가 자동 승인 안내",
                List.of(atSubmit
                        ? "팀 설정에 따라 " + info.applicantName() + "님의 신청을 자동 승인하였습니다."
                        : "팀 설정에 따라 " + info.applicantName() + "님의 결재 대기 중이던 신청을 자동 승인하였습니다."),
                by, info, List.of(Row.of("결재 방식", "자동 승인 (" + setting + ")")), "승인 완료",
                CALENDAR, baseUrl, "/calendar");
        return threadMail(info, Thread.APPROVER, domain, content, atSubmit);
    }

    /** 본인 결재 대상(인사관리자·최상위 팀장)의 날짜가 지난 결재 대기 신청을 서버 시작 때 자동 취소(OwnApprovalStartup): 신청자. */
    public static Mail expiredPending(Info info, String domain, String baseUrl, Handler by, String reason) {
        return applicantReply(info, domain, baseUrl, "휴가 신청 자동 취소 안내",
                List.of(info.applicantName() + "님의 휴가 신청이 결재 전에 신청한 날짜가 지나 자동으로 취소되었습니다.",
                        "지난 날짜의 휴가는 인사관리자에게 등록을 요청하세요."), by,
                List.of(Row.of("취소 사유", orNone(reason))), "자동 취소");
    }

    /** 취소 자동 승인: 신청자. */
    public static Mail autoCancelApproved(Info info, String domain, String baseUrl, Handler by, String setting) {
        return applicantReply(info, domain, baseUrl, "휴가 취소 승인 안내",
                List.of(info.applicantName() + "님의 휴가 취소가 자동 승인 설정으로 인해 자동승인 되었습니다.",
                        RESTORED, SEE_BELOW), by,
                List.of(Row.of("결재 방식", "취소 자동 승인 (" + setting + ")")), "취소 완료");
    }

    /** 취소 자동 승인: 결재자(취소 요청 대신). */
    public static Mail autoCancelledInfo(Info info, String domain, String baseUrl, Handler by, String setting,
                                         String cancelReason) {
        Content content = content("팀원 휴가 취소 안내",
                List.of("팀 설정에 따라 " + info.applicantName() + "님의 휴가 취소를 자동 승인하였습니다."),
                by, info, List.of(Row.of("취소 사유", orNone(cancelReason)),
                        Row.of("결재 방식", "취소 자동 승인 (" + setting + ")")), "취소 완료",
                CALENDAR, baseUrl, "/calendar");
        return reply(info, Thread.APPROVER, domain, content);
    }

    // --- 묶음 신청(떨어진 날짜를 한 번에 신청) ---
    // 묶음 신청의 건 하나(info 는 그 건, info.batch() 는 묶음 대화)의 신청 메일. 묶음에서 처음 보내는 메일(first, 가장 이른 날짜)이
    // 대화의 첫 메일이고, 나머지 날짜는 그 답장이다(2026-10-26 사용자 결정).

    /** 묶음 신청 접수: 신청자. */
    public static Mail batchSubmitted(Info info, String domain, String baseUrl, boolean first) {
        Content content = content("휴가 신청 접수 안내", first
                        ? List.of("휴가 신청이 접수되었습니다.",
                                "함께 신청한 다른 날짜는 이 메일에 답장으로 한 건씩 안내됩니다. 결재는 건마다 따로 처리됩니다.")
                        : List.of("함께 신청한 휴가가 접수되었습니다.", "결재가 처리되면 이 대화에 답장으로 안내됩니다."),
                null, info, List.of(), "결재 대기", MY_LEAVES, baseUrl, "/my-leaves");
        return threadMail(info, Thread.APPLICANT, domain, content, first);
    }

    /** 묶음 신청 결재 요청: 결재자. 결재함에는 건마다 따로 보인다. */
    public static Mail batchApprovalRequest(Info info, String domain, String baseUrl, boolean first) {
        Content content = content("휴가 결재 요청", first
                        ? List.of(info.applicantName() + "님이 휴가를 신청했습니다.",
                                "함께 신청한 다른 날짜는 이 메일에 답장으로 한 건씩 옵니다. 관리 › 휴가 결재에서 건마다 결재를 부탁드립니다.")
                        : List.of(info.applicantName() + "님이 함께 신청한 휴가입니다.", "관리 › 휴가 결재에서 결재를 부탁드립니다."),
                null, info, List.of(), "결재 대기", APPROVALS, baseUrl, "/approvals");
        return threadMail(info, Thread.APPROVER, domain, content, first);
    }

    /** 묶음 신청 자동 승인: 신청자. */
    public static Mail batchAutoApproved(Info info, String domain, String baseUrl, Handler by, String setting,
                                         boolean first) {
        Content content = content("휴가 승인 안내",
                List.of(info.applicantName() + "님의 휴가가 자동 승인 설정으로 인해 자동승인 되었습니다.", SEE_BELOW),
                by, info, List.of(Row.of("결재 방식", "자동 승인 (" + setting + ")")), "승인 완료",
                MY_LEAVES, baseUrl, "/my-leaves");
        return threadMail(info, Thread.APPLICANT, domain, content, first);
    }

    /** 묶음 신청 자동 승인: 결재자(결재 요청 대신). */
    public static Mail batchAutoApprovedInfo(Info info, String domain, String baseUrl, Handler by, String setting,
                                             boolean first) {
        Content content = content("휴가 자동 승인 안내",
                List.of("팀 설정에 따라 " + info.applicantName() + "님의 신청을 자동 승인하였습니다."),
                by, info, List.of(Row.of("결재 방식", "자동 승인 (" + setting + ")")), "승인 완료",
                CALENDAR, baseUrl, "/calendar");
        return threadMail(info, Thread.APPROVER, domain, content, first);
    }

    // --- 참조 안내(개인 설정 › 휴가 메일 참조) ---

    /** 참조 안내에서 종류를 가릴 때 쓰는 이름(동료 캘린더의 가린 표시와 같다) */
    public static final String HIDDEN_LEAVE_LABEL = "휴가";

    /**
     * 휴가 참조 안내: 신청자가 고른 사람(또는 고르지 않아 재직자 전원)에게 숨은 참조 한 통으로. 결재 대화와 따로 새 메일이다.
     * 제목·문장은 "휴가" 대신 "일정"으로 쓴다(2026-10-27 사용자 문구: 제목 "홍길동님의 일정", 문장 "일정이 추가/취소되었습니다.
     * 자세한 내용은 캘린더를 참고해주세요."). 휴가 종류는 표에만 있고 사유는 넣지 않는다.
     *
     * @param info      휴가 정보. 종류를 가릴 때는 leaveLabel 이 {@link #HIDDEN_LEAVE_LABEL}
     * @param cancelled 확정 취소면 true, 승인·등록이면 false
     * @param startDate 캘린더 바로가기에 쓸 시작일(yyyy-MM-dd)
     */
    public static Mail ccNotice(Info info, boolean cancelled, String startDate, String baseUrl) {
        return ccNotice(info, cancelled, startDate, baseUrl, null, null);
    }

    /**
     * @param by          처리한 사람("처리자: 홍길동 (팀장)" 줄, 2026-10-21 사용자 요청). 없으면 줄을 넣지 않는다
     * @param autoSetting 자동 승인(취소 자동 승인)이면 따른 설정 이름("결재 방식" 줄), 아니면 null
     */
    public static Mail ccNotice(Info info, boolean cancelled, String startDate, String baseUrl,
                                Handler by, String autoSetting) {
        return ccNotice(info, cancelled ? CcEvent.CANCELLED : CcEvent.APPROVED, startDate, baseUrl, by,
                autoSetting);
    }

    /**
     * @param event 승인·등록·취소. 등록(인사관리자 직접 등록)은 지난 날짜 등록일 때만 "등록"으로 쓰고, 그 밖의 등록은 승인과 같다
     *              (2026-10-23 사용자 답변: 오늘 이후 직접 등록은 지금 메일 그대로)
     */
    public static Mail ccNotice(Info info, CcEvent event, String startDate, String baseUrl,
                                Handler by, String autoSetting) {
        boolean cancelled = event == CcEvent.CANCELLED;
        String what = switch (event) {
            case CANCELLED -> "취소";
            case REGISTERED -> "등록";
            case APPROVED -> "승인";
        };
        // 승인·등록은 "추가", 취소는 "취소"(2026-10-27 사용자 선택). 고른 사람·전 직원 모두 같은 문장이다
        List<String> intro = List.of(
                info.applicantName() + "님의 일정이 " + (cancelled ? "취소" : "추가") + "되었습니다.",
                "자세한 내용은 캘린더를 참고해주세요.");
        List<Row> rows = new ArrayList<>(List.of(
                Row.of("대상자", info.applicantName()),
                Row.of("소속", info.departmentName() != null ? info.departmentName() : "-"),
                Row.of("휴가 구분", info.leaveLabel())));
        rows.addAll(periodRows(info));
        if (autoSetting != null) {
            rows.add(Row.of("결재 방식", (cancelled ? "취소 자동 승인 (" : "자동 승인 (") + autoSetting + ")"));
        }
        rows.add(Row.strong("처리 상태", what + " 완료"));
        // 결과 메일과 같이 처리자는 표 맨 위 줄
        List<Row> head = by != null ? List.of(Row.of("처리자", by.display())) : List.of();
        String title = info.applicantName() + "님의 일정";
        Content content = new Content(title, intro, head, rows, CALENDAR,
                MailLayout.url(baseUrl, "/calendar?date=" + startDate));
        // 묶음 신청의 건이면 그 건의 날짜만(rootSubject 와 같다)
        String when = info.batch() != null ? info.batch().dates() : info.period();
        String subject = PREFIX + title + " (" + when + ")";
        return new Mail(subject, content, null, null, List.of());
    }

    /**
     * 묶음 신청 자동 승인의 참조 안내를 날짜마다 보낼 때: 가장 이른 날짜가 새 메일, 나머지는 그 답장("RE: ", 제목은 각자 날짜)
     * (2026-10-26 사용자 결정, 2차 테스트 M-02 피드백: 한 통에 날짜를 모으지 말고 건마다).
     */
    public static Mail ccThreaded(Mail mail, Info info, String domain, boolean first) {
        String id = threadId(info, Thread.CC, domain);
        return first ? new Mail(mail.subject(), mail.content(), id, null, List.of())
                : new Mail("RE: " + mail.subject(), mail.content(), null, id, List.of(id));
    }

    /** 담당 팀장이 참조로 함께 받는 메일에 팀장용 바로가기(캘린더)를 덧붙인다. */
    public static Content withLeadLink(Content content, String baseUrl) {
        return content.withLink(CALENDAR, MailLayout.url(baseUrl, "/calendar"));
    }

    // --- 대화(Thread) 공통 ---

    /**
     * 신청 건의 메일 제목(첫 메일). 답장은 "RE: " 를 붙인다. 받는 사람·대화에 상관없이 같아서, 참조로 함께 받은 메일도
     * 각자의 기존 대화에 붙는다. 예: "[연차관리] 휴가 - 홍길동 연차 2026-10-14"
     * 묶음 신청의 건이면 그 건의 날짜만 쓴다("… 연차 11/17", 다음 날짜는 "RE: … 연차 11/19"). 답장 관계는 Message-ID 로
     * 잇는다(2026-10-26 사용자 결정, M-02 피드백: 건마다 단건처럼. 제목이 달라 Gmail 은 날짜마다 따로 보일 수 있다).
     */
    public static String rootSubject(Info info) {
        String when = info.batch() != null ? info.batch().dates() : info.period();
        return PREFIX + "휴가 - " + info.applicantName() + " " + info.leaveLabel() + " " + when;
    }

    /**
     * 대화의 첫 메일 Message-ID: &lt;leave-{신청번호}-{신청시각}.{대화}@{도메인}&gt;.
     * 묶음 신청이면 &lt;leave-batch-{첫 신청 번호}-{첫 신청 시각}.{대화}@{도메인}&gt;.
     */
    public static String threadId(Info info, Thread thread, String domain) {
        String key = info.batch() != null
                ? "batch-" + info.batch().rootId() + "-" + info.batch().rootCreatedEpochMillis()
                : info.requestId() + "-" + info.createdEpochMillis();
        return "<leave-" + key + "." + thread.name().toLowerCase() + "@" + domain + ">";
    }

    /** 보내는 주소의 도메인(Message-ID 용). 없으면 annual-leave.local */
    public static String domainOf(String from) {
        if (from == null) {
            return "annual-leave.local";
        }
        String address = from.contains("<") ? from.substring(from.indexOf('<') + 1).replace(">", "") : from;
        int at = address.lastIndexOf('@');
        String domain = at >= 0 ? address.substring(at + 1).trim() : "";
        return domain.isEmpty() ? "annual-leave.local" : domain;
    }

    private static Mail applicantReply(Info info, String domain, String baseUrl, String title, List<String> intro,
                                       Handler by, List<Row> extra, String status) {
        return reply(info, Thread.APPLICANT, domain,
                content(title, intro, by, info, extra, status, MY_LEAVES, baseUrl, "/my-leaves"));
    }

    /**
     * 표: [처리자] | 대상자·소속·휴가 구분·기간·사유 + 추가 줄(반려 사유 등) + 처리 상태.
     * 휴가 주인은 "대상자"로 쓴다("신청자"는 처리자 옆에서 반려 등을 요청한 사람처럼 읽혀서. 직접 등록도 같다).
     */
    private static Content content(String title, List<String> intro, Handler by, Info info, List<Row> extra,
                                   String status, String linkLabel, String baseUrl, String path) {
        return content(title, intro, "처리자", by, info, reasonLabel(info), extra, status, linkLabel, baseUrl, path);
    }

    /** 사유 줄 이름: 직접 등록한 휴가면 그 휴가의 모든 메일(취소·강제 취소 포함)에서 "등록 사유" */
    private static String reasonLabel(Info info) {
        return info.directRegistered() ? REGISTER_REASON : REQUEST_REASON;
    }

    /** 사유 줄 이름: 직원이 낸 신청은 "신청 사유", 인사관리자가 직접 등록한 휴가(Info.directRegistered)는 그 휴가의 모든 메일에서 "등록 사유" */
    private static final String REQUEST_REASON = "신청 사유";
    private static final String REGISTER_REASON = "등록 사유";

    /**
     * @param byLabel     처리한 사람 줄의 이름(보통 "처리자", 지난 날짜 등록은 "등록한 사람")
     * @param reasonLabel 사유 줄의 이름({@link #REQUEST_REASON} 또는 {@link #REGISTER_REASON})
     */
    private static Content content(String title, List<String> intro, String byLabel, Handler by, Info info,
                                   String reasonLabel, List<Row> extra, String status, String linkLabel,
                                   String baseUrl, String path) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.of("대상자", info.applicantName()));
        rows.add(Row.of("소속", info.departmentName() != null ? info.departmentName() : "-"));
        rows.add(Row.of("휴가 구분", info.leaveLabel()));
        rows.addAll(periodRows(info));
        rows.add(Row.of(reasonLabel, orNone(info.reason())));
        rows.addAll(extra);
        rows.add(Row.strong("처리 상태", status));
        List<Row> head = by != null ? List.of(Row.of(byLabel, by.display())) : List.of();
        return new Content(title, intro, head, rows, linkLabel, MailLayout.url(baseUrl, path));
    }

    /** 한 건이면 "휴가 기간 | 2026-10-14 (1일)", 여러 건이면 "날짜 | 10/10, 10/14", "건수 | 2건", "합계 | 2일". */
    private static List<Row> periodRows(Info info) {
        if (info.count() <= 1) {
            return List.of(Row.of("휴가 기간", info.period() + " (" + info.amount() + ")"));
        }
        return List.of(Row.of("날짜", info.period()), Row.of("건수", info.count() + "건"),
                Row.of("합계", info.amount()));
    }

    /** 묶음 메일: 그 대화에 처음 보내면 대화의 첫 메일, 아니면 답장. */
    private static Mail threadMail(Info info, Thread thread, String domain, Content content, boolean first) {
        return first ? root(info, thread, domain, content) : reply(info, thread, domain, content);
    }

    private static Mail root(Info info, Thread thread, String domain, Content content) {
        return new Mail(rootSubject(info), content, threadId(info, thread, domain), null, List.of());
    }

    /** 답장: thread 대화의 첫 메일에 붙고, References 에는 두 대화의 첫 메일 ID 를 모두 넣는다. */
    private static Mail reply(Info info, Thread thread, String domain, Content content) {
        return new Mail("RE: " + rootSubject(info), content, null, threadId(info, thread, domain),
                List.of(threadId(info, Thread.APPLICANT, domain), threadId(info, Thread.APPROVER, domain)));
    }

    private static String orNone(String text) {
        return text == null || text.isBlank() ? "미기재" : text;
    }
}
