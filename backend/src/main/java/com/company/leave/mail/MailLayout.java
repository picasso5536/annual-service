package com.company.leave.mail;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 안내 메일 공통 모양: 제목 → 안내 문장 → 표(수신자·처리자 | 내용) → 바로가기 링크.
 * 같은 내용을 HTML(메일 앱 표시용)과 일반 텍스트(HTML 을 못 여는 메일 앱용)로 함께 만든다.
 * HTML 은 메일 앱이 &lt;style&gt; 을 지우는 경우가 많아 모든 스타일을 태그에 직접 넣고, 값은 모두 이스케이프한다.
 *
 * <p>HTML 모양(2026-10-27 사용자 시안 "포상 승인 완료", 메일 견본 그대로): 회사 이름 머리 → 둥근 상태 표시·큰 제목·부제 →
 * 옅은 색 안내 상자 → 둥근 표(처리 상태는 알약 모양) → 파란 버튼과 주소 한 줄. 색은 처리 상태로 정한다(승인·지급 초록,
 * 대기 주황, 반려·강제 취소·회수·실패 빨강, 취소 회색, 그 밖은 파랑). 메일 앱(지메일은 SVG, 아웃룩은 flex 를 지운다)에서도
 * 깨지지 않게 배치는 표로만 하고, 아이콘은 글자(✓ ✕ … ↺ i !)로 그린다.
 */
public final class MailLayout {

    private static final String FONT = "'Noto Sans KR',-apple-system,BlinkMacSystemFont,'Apple SD Gothic Neo',"
            + "'Malgun Gothic','맑은 고딕',sans-serif";
    /** 머리의 회사 이름(사용자 시안) */
    static final String BRAND = "MLsoft";
    static final String STATUS_LABEL = "처리 상태";
    private static final String LINE = "#e5e7eb";
    private static final String BUTTON = "#20529c";

    /** 상태 색: 글자색, 옅은 바탕, 상자 테두리, 둥근 표시 바탕 */
    enum Tone {
        GREEN("#15803d", "#ecf8f1", "#cdebd9", "#e3f3ea"),
        RED("#dc2626", "#fdf1f1", "#f5d3d3", "#fbe5e5"),
        AMBER("#b45309", "#fff7e8", "#f3e0b6", "#fdefd2"),
        SLATE("#475569", "#f1f5f9", "#dbe3ec", "#e8edf3"),
        BLUE("#1d4ed8", "#eef4ff", "#d3e0fb", "#e2ebfd");

        final String fg;
        final String soft;
        final String border;
        final String ring;

        Tone(String fg, String soft, String border, String ring) {
            this.fg = fg;
            this.soft = soft;
            this.border = border;
            this.ring = ring;
        }
    }

    /** 상태 표시 글자 */
    enum Mark {
        CHECK("✓"), X("✕"), CLOCK("…"), UNDO("↺"), INFO("i"), ALERT("!");

        final String glyph;

        Mark(String glyph) {
            this.glyph = glyph;
        }
    }

    /** 색과 표시 */
    record Look(Tone tone, Mark mark) {
    }

    private static final Map<String, Look> STATUS_LOOK = Map.ofEntries(
            Map.entry("승인 완료", new Look(Tone.GREEN, Mark.CHECK)),
            Map.entry("지급 완료", new Look(Tone.GREEN, Mark.CHECK)),
            Map.entry("등록 완료", new Look(Tone.GREEN, Mark.CHECK)),
            Map.entry("승인 유지", new Look(Tone.GREEN, Mark.CHECK)),
            Map.entry("결재 대기", new Look(Tone.AMBER, Mark.CLOCK)),
            Map.entry("취소 요청", new Look(Tone.AMBER, Mark.CLOCK)),
            Map.entry("반려", new Look(Tone.RED, Mark.X)),
            Map.entry("강제 취소", new Look(Tone.RED, Mark.X)),
            Map.entry("회수", new Look(Tone.RED, Mark.UNDO)),
            Map.entry("취소 완료", new Look(Tone.SLATE, Mark.UNDO)),
            Map.entry("신청 취소", new Look(Tone.SLATE, Mark.UNDO)),
            Map.entry("자동 취소", new Look(Tone.SLATE, Mark.UNDO)),
            Map.entry("삭제됨", new Look(Tone.SLATE, Mark.UNDO)),
            // 계정 메일(2026-11-05): 생성은 파란 안내, 재설정 요청은 30분 안에 해야 하는 일이라 노란 대기
            Map.entry("계정 생성", new Look(Tone.BLUE, Mark.INFO)),
            Map.entry("재설정 요청", new Look(Tone.AMBER, Mark.CLOCK)));

    /** 처리 상태 → 색과 표시. 처리 상태가 없으면 제목으로(실패 빨강, 복원 완료 초록), 그 밖은 파란 안내 */
    static Look lookOf(String status, String title) {
        if (status != null && STATUS_LOOK.containsKey(status)) {
            return STATUS_LOOK.get(status);
        }
        if (title.contains("실패")) {
            return new Look(Tone.RED, Mark.ALERT);
        }
        if (title.contains("복원 완료")) {
            return new Look(Tone.GREEN, Mark.CHECK);
        }
        return new Look(Tone.BLUE, Mark.INFO);
    }

    /** 큰 제목: "휴가 승인 안내" → "휴가 승인 완료", "휴가 결재 요청 안내" → "휴가 결재 요청". "OOO님의 일정"은 그대로 */
    static String heading(String title) {
        if (title.endsWith("님의 일정")) {
            return title;
        }
        String t = title.endsWith(" 안내") ? title.substring(0, title.length() - 3) : title;
        return t.endsWith("승인") ? t + " 완료" : t;
    }

    private static final Pattern SUBJECT_SENTENCE = Pattern.compile("^\\S+님(?:의|이|에게) (.+니다\\.)$");

    /** 부제: "홍길동님의 휴가가 승인되었습니다." → "아래와 같이 휴가가 승인되었습니다.", 그 밖은 "아래 내용을 확인해 주세요." */
    static String subtitle(String first) {
        String fallback = "아래 내용을 확인해 주세요.";
        if (first == null) {
            return fallback;
        }
        var m = SUBJECT_SENTENCE.matcher(first);
        if (m.matches()) {
            return "아래와 같이 " + m.group(1);
        }
        if (first.endsWith("니다.") && first.length() <= 40 && !first.contains("님")) {
            return "아래와 같이 " + first;
        }
        return fallback;
    }

    private static final Pattern NAME = Pattern.compile("^(\\S+?)님");
    private static final Pattern VERB = Pattern.compile("(승인|반려|취소|지급|회수|접수|추가|변경|실패)(?=되|했|하|를|을|가| )");
    private static final Pattern FIGURE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d+(?:\\.\\d+)?일)");

    /** 안내 문장 강조: 첫 줄은 이름과 처리 낱말을 상태 색으로, 나머지 줄은 날짜·일수를 굵게(이스케이프한 뒤에 감싼다) */
    static String emphasize(String line, Tone tone, boolean first) {
        String h = escape(line);
        if (first) {
            String strong = "<strong style=\"color:" + tone.fg + ";\">$1</strong>";
            h = NAME.matcher(h).replaceFirst(strong + "님");
            return VERB.matcher(h).replaceFirst(strong);
        }
        return FIGURE.matcher(h).replaceAll("<strong style=\"color:#111827;\">$1</strong>");
    }

    private MailLayout() {
    }

    /** 바로가기 링크 하나. */
    public record Link(String label, String url) {
    }

    /** 표 한 줄. strong 이면 값을 굵게(처리 상태 등). */
    public record Row(String label, String value, boolean strong) {

        public static Row of(String label, String value) {
            return new Row(label, value, false);
        }

        public static Row strong(String label, String value) {
            return new Row(label, value, true);
        }
    }

    /**
     * 메일 내용.
     *
     * @param title     맨 위 큰 제목(예: "휴가 등록 안내")
     * @param intro     안내 문장(줄마다 한 줄)
     * @param head      표 윗부분(수신자·처리자). 아래 내용과 굵은 선으로 나뉜다
     * @param rows      표 내용
     * @param linkLabel 바로가기 문구(예: "내 휴가 확인하기")
     * @param linkUrl   바로가기 주소
     * @param moreLinks 바로가기 아래에 덧붙이는 링크(한 통을 여럿이 받을 때 각자의 화면). 보통 비어 있다
     */
    public record Content(String title, List<String> intro, List<Row> head, List<Row> rows,
                          String linkLabel, String linkUrl, List<Link> moreLinks) {

        public Content(String title, List<String> intro, List<Row> head, List<Row> rows,
                       String linkLabel, String linkUrl) {
            this(title, intro, head, rows, linkLabel, linkUrl, List.of());
        }

        /** 표 맨 위에 수신자 줄을 넣은 사본. */
        public Content withRecipient(String recipient) {
            return withTop(List.of(Row.of("수신자", recipient)));
        }

        /** 바로가기 링크를 하나 더 붙인 사본. */
        public Content withLink(String label, String url) {
            List<Link> links = new ArrayList<>(moreLinks);
            links.add(new Link(label, url));
            return new Content(title, intro, head, rows, linkLabel, linkUrl, List.copyOf(links));
        }

        private Content withTop(List<Row> top) {
            List<Row> merged = new ArrayList<>(top);
            merged.addAll(head);
            return new Content(title, intro, merged, rows, linkLabel, linkUrl, moreLinks);
        }

        public String text() {
            StringBuilder sb = new StringBuilder(title).append("\n\n");
            intro.forEach(line -> sb.append(line).append('\n'));
            sb.append('\n');
            if (!head.isEmpty()) {
                head.forEach(r -> sb.append(r.label()).append(": ").append(r.value()).append('\n'));
                sb.append('\n');
            }
            rows.forEach(r -> sb.append(r.label()).append(": ").append(r.value()).append('\n'));
            sb.append('\n').append(linkLabel).append(": ").append(linkUrl).append('\n');
            moreLinks.forEach(l -> sb.append(l.label()).append(": ").append(l.url()).append('\n'));
            return sb.toString();
        }

        public String html() {
            String status = rows.stream().filter(r -> STATUS_LABEL.equals(r.label())).map(Row::value)
                    .findFirst().orElse(null);
            Look look = lookOf(status, title);
            StringBuilder sb = open();
            hero(sb, look, heading(title), subtitle(intro.isEmpty() ? null : intro.get(0)));
            if (!intro.isEmpty()) {
                List<String> lines = new ArrayList<>();
                for (int i = 0; i < intro.size(); i++) {
                    lines.add(emphasize(intro.get(i), look.tone(), i == 0));
                }
                callout(sb, look, lines);
            }
            sb.append("<tr><td style=\"padding:0;\"><table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" ")
                    .append("width=\"100%\" style=\"width:100%;border-collapse:separate;border-spacing:0;border:1px solid ")
                    .append(LINE).append(";border-radius:10px;overflow:hidden;font-size:15px;\">");
            List<Row> all = new ArrayList<>(head);
            all.addAll(rows);
            for (int i = 0; i < all.size(); i++) {
                // 위 칸(수신자·처리자)과 내용은 굵은 선으로 나눈다
                String top = i == 0 ? "" : !head.isEmpty() && i == head.size()
                        ? "border-top:2px solid #d8dee8;" : "border-top:1px solid " + LINE + ";";
                row(sb, all.get(i), top, look);
            }
            sb.append("</table></td></tr>");
            List<Link> links = new ArrayList<>();
            links.add(new Link(linkLabel, linkUrl));
            links.addAll(moreLinks);
            buttons(sb, links);
            return close(sb);
        }

        private static void row(StringBuilder sb, Row r, String top, Look look) {
            boolean status = STATUS_LABEL.equals(r.label());
            sb.append("<tr><th scope=\"row\" style=\"width:26%;padding:12px 18px;background:#f5f7fa;border-right:1px solid ")
                    .append(LINE).append(";").append(top)
                    .append("text-align:left;font-weight:500;color:#374151;white-space:nowrap;vertical-align:top;\">")
                    .append(escape(r.label())).append("</th>")
                    .append("<td style=\"padding:").append(status ? "8px" : "12px").append(" 18px;").append(top)
                    .append(r.strong() && !status ? "font-weight:700;color:#111827;" : "color:#1f2937;").append("\">");
            if (status) {
                pill(sb, look, r.value());
            } else {
                sb.append(escape(r.value()).replace("\n", "<br>"));
            }
            sb.append("</td></tr>");
        }
    }

    /**
     * 사용자가 쓴 글 한 편(일정 안내 메일): 큰 제목 → 본문 → 바로가기(표 없음). 본문은 "안녕하세요"로 시작하므로 무슨 메일인지
     * 바로 보이게 맨 위에 제목을 크게 둔다(2026-10-26 사용자 요청). 제목·본문은 이스케이프하고 본문 줄바꿈만 &lt;br&gt; 로 바꾼다.
     * 사용자 입력이라 태그·링크를 그대로 넣지 않는다.
     */
    static String letterHtml(String heading, String body, String linkLabel, String linkUrl) {
        Look look = new Look(Tone.BLUE, Mark.INFO);
        StringBuilder sb = open();
        // 다른 시스템 메일과 같은 머리·큰 제목. 제목은 사용자가 쓴 그대로(" 안내"를 떼지 않는다), 본문은 안내 상자에
        hero(sb, look, heading, "아래 내용을 확인해 주세요.");
        callout(sb, look, List.of(escape(body).replace("\r\n", "\n").replace("\n", "<br>")));
        buttons(sb, List.of(new Link(linkLabel, linkUrl)));
        return close(sb);
    }

    /** 문서 시작과 회사 이름 머리. 본문은 가운데 680px 표 한 칸씩(tr) 쌓는다 */
    private static StringBuilder open() {
        return new StringBuilder()
                .append("<!doctype html><html lang=\"ko\"><head><meta charset=\"UTF-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>")
                .append("<body style=\"margin:0;padding:0;background:#ffffff;\">")
                .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" width=\"100%\" ")
                .append("style=\"width:100%;max-width:680px;margin:0 auto;font-family:").append(FONT)
                .append(";color:#1f2937;\"><tr><td style=\"padding:28px 24px 36px;\">")
                .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" width=\"100%\" style=\"width:100%;\">")
                .append("<tr><td style=\"padding:0 0 16px;border-bottom:1px solid ").append(LINE).append(";\">")
                .append("<span style=\"font-size:22px;font-weight:800;letter-spacing:-0.01em;color:#111827;\">")
                .append(BRAND).append("</span>")
                .append("<span style=\"display:inline-block;width:1px;height:18px;background:#d1d5db;margin:0 14px;")
                .append("vertical-align:-2px;\"></span>")
                .append("<span style=\"font-size:14px;color:#4b5563;\">연차관리 시스템</span></td></tr>");
    }

    private static String close(StringBuilder sb) {
        return sb.append("</table></td></tr></table></body></html>").toString();
    }

    /** 둥근 상태 표시 + 큰 제목(h1) + 부제 */
    private static void hero(StringBuilder sb, Look look, String heading, String subtitle) {
        sb.append("<tr><td style=\"padding:26px 0 22px;\"><table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\">")
                .append("<tr><td width=\"84\" height=\"84\" style=\"width:84px;height:84px;border-radius:50%;background:")
                .append(look.tone().ring).append(";text-align:center;vertical-align:middle;font-size:40px;font-weight:700;")
                .append("line-height:84px;color:").append(look.tone().fg).append(";\">").append(look.mark().glyph)
                .append("</td><td style=\"padding-left:22px;vertical-align:middle;\">")
                .append("<h1 style=\"margin:0;font-size:30px;font-weight:800;letter-spacing:-0.02em;color:#111827;")
                .append("line-height:1.25;word-break:break-word;\">").append(escape(heading)).append("</h1>")
                .append("<div style=\"margin-top:6px;font-size:16px;color:#4b5563;\">").append(escape(subtitle))
                .append("</div></td></tr></table></td></tr>");
    }

    /** 옅은 색 안내 상자. lines 는 이미 이스케이프(강조)한 HTML 줄 */
    private static void callout(StringBuilder sb, Look look, List<String> lines) {
        Mark mark = look.mark() == Mark.CHECK ? Mark.INFO : look.mark();
        sb.append("<tr><td style=\"padding:0 0 18px;\"><table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" ")
                .append("width=\"100%\" style=\"width:100%;background:").append(look.tone().soft).append(";border:1px solid ")
                .append(look.tone().border).append(";border-radius:10px;\"><tr>")
                .append("<td width=\"30\" style=\"width:30px;padding:18px 0 18px 20px;vertical-align:top;\">")
                .append("<div style=\"width:30px;height:30px;border-radius:50%;background:").append(look.tone().fg)
                .append(";color:#ffffff;text-align:center;font-size:16px;font-weight:700;line-height:30px;\">")
                .append(mark.glyph).append("</div></td>")
                .append("<td style=\"padding:18px 20px 18px 16px;font-size:15px;line-height:1.75;color:#1f2937;")
                .append("word-break:break-word;\">");
        for (int i = 0; i < lines.size(); i++) {
            sb.append("<div style=\"").append(i == 0 ? "font-size:16px;" : "").append("\">").append(lines.get(i))
                    .append("</div>");
        }
        sb.append("</td></tr></table></td></tr>");
    }

    /** 처리 상태 알약 */
    private static void pill(StringBuilder sb, Look look, String value) {
        Mark mark = look.mark() == Mark.INFO ? Mark.CHECK : look.mark();
        sb.append("<span style=\"display:inline-block;padding:5px 14px 5px 6px;border-radius:999px;background:")
                .append(look.tone().soft).append(";color:").append(look.tone().fg).append(";font-weight:700;\">")
                .append("<span style=\"display:inline-block;width:22px;height:22px;border-radius:50%;background:")
                .append(look.tone().fg).append(";color:#ffffff;text-align:center;font-size:13px;line-height:22px;")
                .append("margin-right:8px;vertical-align:middle;\">").append(mark.glyph).append("</span>")
                .append("<span style=\"vertical-align:middle;\">").append(escape(value)).append("</span></span>");
    }

    /** 첫 링크는 파란 버튼, 나머지는 테두리 버튼. 아래에 첫 링크 주소 한 줄 */
    private static void buttons(StringBuilder sb, List<Link> links) {
        sb.append("<tr><td style=\"padding:28px 0 0;\" align=\"center\">");
        for (int i = 0; i < links.size(); i++) {
            Link l = links.get(i);
            boolean main = i == 0;
            sb.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" width=\"100%\" ")
                    .append("style=\"width:100%;max-width:420px;margin:0 auto 10px;\"><tr><td align=\"center\" style=\"")
                    .append("border-radius:8px;").append(main ? "background:" + BUTTON + ";" : "border:1px solid #c9d6f2;")
                    .append("\"><a href=\"").append(escape(l.url())).append("\" style=\"display:block;padding:")
                    .append(main ? "15px" : "12px").append(" 20px;border-radius:8px;color:")
                    .append(main ? "#ffffff;font-size:17px;font-weight:700;" : BUTTON + ";font-size:15px;font-weight:600;")
                    .append("text-decoration:none;\">").append(escape(l.label())).append(" &nbsp;›</a></td></tr></table>");
        }
        sb.append("<div style=\"font-size:12px;color:#9ca3af;text-align:center;word-break:break-all;\">")
                .append("버튼이 눌리지 않으면 주소를 복사해 여세요: ").append(escape(links.get(0).url()))
                .append("</div></td></tr>");
    }

    static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String url(String baseUrl, String path) {
        String base = baseUrl == null ? "" : baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return base + path;
    }
}
