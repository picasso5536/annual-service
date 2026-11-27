package com.company.leave.mail;

import com.company.leave.mail.LeaveMailTemplates.Handler;
import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 공지 메일 내용: 연차 사용 금지 기간(블랙아웃)과 캘린더 일정의 추가·변경·삭제.
 * 모양은 {@link MailLayout}. 받는 사람이 여럿이라 한 통을 숨은 참조로 보내므로({@link AnnouncementMailService})
 * 표의 수신자 줄에는 이름 대신 받는 범위(예: "재직 중인 전 직원")를 넣는다.
 */
public final class AnnouncementMailTemplates {

    private static final String PREFIX = "[연차관리] ";

    private AnnouncementMailTemplates() {
    }

    public enum Change {
        CREATED("추가"), UPDATED("변경"), DELETED("삭제");

        private final String label;

        Change(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 메일에 쓰는 기간 정보.
     *
     * @param scopeLabel 일정 범위(예: "전체 일정", "QA팀 일정"). 블랙아웃은 null
     */
    public record Schedule(String name, LocalDate start, LocalDate end, String scopeLabel) {

        String period() {
            return start.equals(end) ? start.toString() : start + " ~ " + end;
        }
    }

    public record Mail(String subject, Content content) {

        /** 일반 텍스트 본문. */
        public String body() {
            return content.text();
        }
    }

    /**
     * @param before    변경 전 내용(변경일 때만)
     * @param audience  받는 범위(예: "재직 중인 전 직원")
     */
    public static Mail blackout(Change change, Schedule now, Schedule before, Handler by, String audience,
                                String baseUrl) {
        List<String> intro = switch (change) {
            case CREATED -> List.of("연차 사용 금지 기간이 추가되었습니다.", "이 기간에는 연차를 신청할 수 없습니다.");
            case UPDATED -> List.of("연차 사용 금지 기간의 내용이 변경되었습니다.", "이 기간에는 연차를 신청할 수 없습니다.");
            case DELETED -> List.of("연차 사용 금지 기간이 삭제되었습니다.", "이 기간에도 연차를 신청할 수 있습니다.");
        };
        List<Row> rows = new ArrayList<>();
        // 변경이면 바뀐 칸만 "전 → 후"로 보인다(예: 이름 "테스트 1234 → 연말", 기간 "2027-01-06 → 2026-12-31")
        boolean updated = change == Change.UPDATED && before != null;
        rows.add(Row.of("이름", updated ? changed(before.name(), now.name()) : now.name()));
        rows.add(Row.of("기간", updated ? changedPeriod(before, now) : now.period()));
        rows.add(Row.strong("연차 신청", change == Change.DELETED ? "가능" : "불가"));
        return mail(blackoutTitle(change), now, blackoutTitle(change) + " 안내", intro, by, audience, rows, baseUrl);
    }

    /** 값이 바뀌었으면 "전 → 후", 같으면 그대로 */
    private static String changed(String before, String now) {
        return before.equals(now) ? now : before + " → " + now;
    }

    /**
     * 기간의 "전 → 후". 둘 다 하루면 "2027-01-06 → 2026-12-31", 둘 다 여러 날이면 "A ~ B → C ~ D".
     * 하루와 여러 날이 섞이면 하루 쪽도 "2026-12-28 ~ 2026-12-28"로 쓴다: "2026-12-28 → 2026-12-28 ~ 2026-12-31"은
     * 바뀌지 않은 것처럼 읽혔다(2026-11-27 최종 점검 R4).
     */
    private static String changedPeriod(Schedule before, Schedule now) {
        boolean beforeOneDay = before.start().equals(before.end());
        boolean nowOneDay = now.start().equals(now.end());
        if (beforeOneDay == nowOneDay) {
            return changed(before.period(), now.period());
        }
        return changed(before.start() + " ~ " + before.end(), now.start() + " ~ " + now.end());
    }

    /**
     * 금지 기간 알림·메일 제목. 변경은 이름만 바꾸든 기간을 바꾸든 늘 "연차 사용 금지 기간 내용 변경"이다.
     * 일정 메일은 {@link Change#label()} 의 "변경"을 그대로 쓴다.
     */
    public static String blackoutTitle(Change change) {
        return change == Change.UPDATED ? "연차 사용 금지 기간 내용 변경" : "연차 사용 금지 기간 " + change.label();
    }

    /**
     * @param before    변경 전 내용(변경일 때만)
     * @param audience  받는 범위(예: "QA팀 소속 직원")
     */
    public static Mail event(Change change, Schedule now, Schedule before, Handler by, String audience,
                             String baseUrl) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.of("일정", now.name()));
        rows.add(Row.of("기간", now.period()));
        rows.add(Row.of("범위", now.scopeLabel()));
        if (change == Change.UPDATED && before != null) {
            rows.add(Row.of("변경 전 일정", before.name()));
            rows.add(Row.of("변경 전 기간", before.period()));
            rows.add(Row.of("변경 전 범위", before.scopeLabel()));
        }
        rows.add(Row.strong("처리 상태", change.label() + "됨"));
        return mail("일정 " + change.label(), now, "일정 " + change.label() + " 안내",
                List.of(now.scopeLabel() + "이 " + change.label() + "되었습니다."), by, audience, rows, baseUrl);
    }

    /** 사용자가 쓴 안내 메일(일정 안내 메일 작성 창). 제목·내용은 쓴 그대로, HTML 은 이스케이프한 글에 줄바꿈만 넣는다 */
    public record Letter(String subject, String text, String html) {
    }

    /**
     * 사용자가 쓴 일정 안내 메일. 맨 위에 메일 제목을 큰 제목으로, 아래에 캘린더 바로가기를 붙인다. 내용은 사용자 입력이라
     * HTML 에는 이스케이프해 넣는다({@link MailLayout#letterHtml}).
     */
    public static Letter composed(String subject, String body, String baseUrl) {
        String url = MailLayout.url(baseUrl, "/calendar");
        String title = subject.strip();
        String text = title + "\n\n" + body.strip() + "\n\n캘린더 보기: " + url + "\n";
        return new Letter(title, text, MailLayout.letterHtml(title, body.strip(), "캘린더 보기", url));
    }

    private static Mail mail(String what, Schedule now, String title, List<String> intro, Handler by, String audience,
                             List<Row> rows, String baseUrl) {
        Content content = new Content(title, intro,
                List.of(Row.of("수신자", audience), Row.of("처리자", by.display())), rows,
                "캘린더 보기", MailLayout.url(baseUrl, "/calendar"));
        return new Mail(PREFIX + what + " - " + now.name() + " (" + now.period() + ")", content);
    }
}
