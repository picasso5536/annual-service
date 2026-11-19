package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 일반 포상 메일 내용(신청 → 인사관리자, 승인·반려·지급·회수 → 받는 사람). 모양은 {@link MailLayout}.
 * 휴가 결재 메일과 달리 대화(Message-ID)로 묶지 않는다: 포상은 건마다 한두 통이라 따로 와도 찾기 쉽다.
 */
public final class AwardMailTemplates {

    private static final String PREFIX = "[연차관리] ";
    private static final String MY_AWARDS = "내 포상 확인하기";
    private static final String APPROVALS = "결재 바로가기";
    /** 내 휴가 › 포상 탭 */
    public static final String MY_AWARDS_PATH = "/my-leaves?tab=awards";
    /** 관리 › 포상 결재(예전 결재함 탭, 인사관리자·시스템 관리자, 2026-10-27 포상 관리에서 옮김) */
    public static final String APPROVALS_PATH = "/approvals?tab=award";
    /** 포상 관리 › 기록 · 회수 탭(자동 승인 안내) */
    public static final String HISTORY_PATH = "/admin/awards?tab=history";

    private AwardMailTemplates() {
    }

    /**
     * 메일에 쓰는 포상 정보.
     *
     * @param days   "2일"처럼 단위를 붙인 일수
     * @param reason 신청·지급 사유(없으면 null)
     */
    public record Info(String employeeName, String teamNames, String itemName, String itemDescription,
                       String days, String reason) {
    }

    public record Mail(String subject, Content content) {
    }

    /** 신청: 인사관리자에게 결재 요청 */
    public static Mail requested(Info info, String baseUrl) {
        return mail("포상 신청 결재 요청", info,
                List.of(info.employeeName() + "님이 포상을 신청했습니다.", "관리 › 포상 결재에서 결재를 부탁드립니다."),
                null, List.of(), "결재 대기", APPROVALS, baseUrl, APPROVALS_PATH);
    }

    /**
     * 승인·지급 안내 문구(2026-10-27 사용자 요청 문장 그대로, 기한이 며칠 남았든 늘 같다). 알림 내용과 메일 본문에 쓴다.
     *
     * @param days   "2일"처럼 단위를 붙인 일수
     * @param expiry 사용 기한(더한 연차 기간의 마지막 날)
     */
    public static String notice(String days, LocalDate expiry) {
        return "포상휴가 " + days + "이 지급되었습니다. 사용 기한은 " + expiry + "까지이며, 기한이 지나면 소멸됩니다. "
                + "연차 신청 시 포상휴가가 먼저 차감됩니다. 자세한 사항은 인사담당자에게 문의하세요.";
    }

    /** 승인(사람이 승인). by 는 "이인사 (인사관리자)" */
    public static Mail approved(Info info, String baseUrl, String by, LocalDate expiry) {
        return mail("포상 승인 안내", info,
                List.of(info.employeeName() + "님의 포상 신청이 승인되었습니다.", notice(info.days(), expiry)),
                by, List.of(Row.of("사용 기한", expiry.toString())), "승인 완료", MY_AWARDS, baseUrl, MY_AWARDS_PATH);
    }

    /** 자동 승인 설정으로 신청과 함께 승인 */
    public static Mail autoApproved(Info info, String baseUrl, LocalDate expiry) {
        return mail("포상 승인 안내", info,
                List.of(info.employeeName() + "님의 포상 신청이 자동 승인 설정으로 인해 자동승인 되었습니다.",
                        notice(info.days(), expiry)),
                null, List.of(Row.of("사용 기한", expiry.toString()), Row.of("결재 방식", "자동 승인")), "승인 완료",
                MY_AWARDS, baseUrl, MY_AWARDS_PATH);
    }

    public static Mail rejected(Info info, String baseUrl, String by, String reason) {
        return mail("포상 반려 안내", info, List.of(info.employeeName() + "님의 포상 신청이 반려되었습니다."),
                by, List.of(Row.of("반려 사유", orNone(reason))), "반려", MY_AWARDS, baseUrl, MY_AWARDS_PATH);
    }

    /** 인사관리자 지급(신청 없이) */
    public static Mail granted(Info info, String baseUrl, String by, LocalDate expiry) {
        return mail("포상 지급 안내", info,
                List.of(info.employeeName() + "님에게 포상이 지급되었습니다.", notice(info.days(), expiry)),
                by, List.of(Row.of("사용 기한", expiry.toString())), "지급 완료", MY_AWARDS, baseUrl, MY_AWARDS_PATH);
    }

    /** 회수. remaining 은 회수 뒤 그 기간 잔여("−1일"이면 마이너스 안내를 덧붙인다) */
    public static Mail revoked(Info info, String baseUrl, String by, String reason, String remaining,
                               boolean negative) {
        List<String> intro = new ArrayList<>(List.of(info.employeeName() + "님의 포상이 회수되었습니다.",
                info.days() + "이 연차 잔여에서 빠졌습니다."));
        if (negative) {
            intro.add("이미 사용한 연차가 있어 남은 연차가 0일 아래로 내려갔습니다(당겨쓴 연차). 다음 기간에서 갚게 됩니다.");
        }
        return mail("포상 회수 안내", info, intro, by,
                List.of(Row.of("회수 사유", orNone(reason)), Row.of("남은 연차", remaining)), "회수",
                MY_AWARDS, baseUrl, MY_AWARDS_PATH);
    }

    /**
     * 표: [처리자] | 대상자·소속·포상 항목·설명·일수·사유 + 추가 줄 + 처리 상태. 제목에는 항목 이름을 넣는다.
     */
    private static Mail mail(String title, Info info, List<String> intro, String by, List<Row> extra,
                             String status, String linkLabel, String baseUrl, String path) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.of("대상자", info.employeeName()));
        rows.add(Row.of("소속", info.teamNames() != null ? info.teamNames() : "-"));
        rows.add(Row.of("포상 항목", info.itemName()));
        if (info.itemDescription() != null && !info.itemDescription().isBlank()) {
            rows.add(Row.of("설명", info.itemDescription()));
        }
        rows.add(Row.of("일수", info.days()));
        if (info.reason() != null && !info.reason().isBlank()) {
            rows.add(Row.of("사유", info.reason()));
        }
        rows.addAll(extra);
        rows.add(Row.strong("처리 상태", status));
        List<Row> head = by != null ? List.of(Row.of("처리자", by)) : List.of();
        Content content = new Content(title, intro, head, rows, linkLabel, MailLayout.url(baseUrl, path));
        return new Mail(PREFIX + title + " - " + info.employeeName() + " " + info.itemName() + " " + info.days(),
                content);
    }

    private static String orNone(String text) {
        return text == null || text.isBlank() ? "미기재" : text;
    }
}
