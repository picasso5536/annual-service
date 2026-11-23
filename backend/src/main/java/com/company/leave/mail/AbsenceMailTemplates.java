package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 휴직 메일 내용(2026-11-17 결정 3·5): 신청 → 결재자, 승인·반려·직접 등록·기간 변경(조기 복직·연장)·취소 → 본인.
 * 모양은 {@link MailLayout}(텍스트 본문과 HTML 본문을 같은 {@link Content} 로 만든다).
 * 확정·기간 변경·취소는 직원이 고른 메일 참조자에게도 일정 공유 메일({@link #ccNotice})로 알린다(2026-11-19 사용자 결정,
 * 고른 사람이 없으면 보내지 않는다).
 * 휴가 결재 메일과 달리 대화(Message-ID)로 묶지 않는다: 휴직은 건마다 한두 통이다.
 */
public final class AbsenceMailTemplates {

    private static final String PREFIX = "[연차관리] ";
    private static final String MY_ABSENCES = "내 휴직 확인하기";
    private static final String APPROVALS = "결재 바로가기";
    private static final String HOME = "연차관리 바로가기";
    /** 내 휴가 › 휴직 탭(화면은 다음 단계에서 만든다) */
    public static final String MY_ABSENCES_PATH = "/my-leaves?tab=absence";
    /**
     * 관리 › 휴직 결재를 결재 대기 보기로(결재 요청). 예전 "휴직 결재"(?tab=absence)를 휴직 목록에 합쳤고(2026-11-19 사용자 결정),
     * 같은 날 그 목록 이름을 "휴직 결재"로 바꿨다(사용자 요청, 주소는 그대로). 예전 주소가 담긴 알림·메일도 화면이 이 주소로 바꿔 연다.
     */
    public static final String APPROVALS_PATH = "/approvals?tab=absence-list&status=pending";
    /**
     * 관리 › 휴직 관리(휴직 관리 탭, 상태 보기 "전체"). 인사관리자·시스템 관리자만 볼 수 있다. 철회·자동 승인처럼 결재할 것이
     * 남지 않은 알림을 그들에게 보낼 때 쓴다. 휴직 결재(?tab=absence-list)는 2026-11-23부터 결재 대기만 보여 줘서 처리된 건이
     * 없다(2026-11-23 정적 점검 L14).
     */
    public static final String MANAGE_PATH = "/admin/absences";
    /** 캘린더: 확정된 휴직의 시작일·종료일이 표시된다. 휴직 관리를 볼 수 없는 팀장에게 확정 알림을 보낼 때 */
    public static final String CALENDAR_PATH = "/calendar";

    private AbsenceMailTemplates() {
    }

    /**
     * 메일에 쓰는 휴직 정보.
     *
     * @param period "2027-01-15 ~ 2028-07-14 (547일)"처럼 기간과 달력일 수
     * @param reason 사유(없으면 null)
     */
    public record Info(String employeeName, String teamNames, String typeName, String period, String reason) {
    }

    public record Mail(String subject, Content content) {
    }

    /** 신청: 결재자에게 결재 요청. route 는 "팀장 홍길동님 승인(인사관리자도 승인 가능)" 같은 결재 경로 */
    public static Mail requested(Info info, String baseUrl, String route) {
        return mail("휴직 신청 결재 요청", info,
                List.of(info.employeeName() + "님이 휴직을 신청했습니다.", "관리 › 휴직 결재에서 결재를 부탁드립니다."),
                null, List.of(Row.of("결재 경로", route)), "결재 대기", APPROVALS, baseUrl, APPROVALS_PATH);
    }

    /** 승인(사람이 승인). by 는 "이인사 (인사관리자)" */
    public static Mail approved(Info info, String baseUrl, String by) {
        return mail("휴직 승인 안내", info, List.of(info.employeeName() + "님의 휴직 신청이 승인되었습니다."),
                by, List.of(), "승인 완료", MY_ABSENCES, baseUrl, MY_ABSENCES_PATH);
    }

    /** 자동 승인(부서 자동 승인·본인 결재). label 은 "담당자 | 홍길동 (개발팀)"·"본인 결재"·"회사, 팀장 공석" */
    public static Mail autoApproved(Info info, String baseUrl, String label) {
        return mail("휴직 승인 안내", info,
                List.of(info.employeeName() + "님의 휴직 신청이 자동 승인 설정으로 인해 자동승인 되었습니다."),
                null, List.of(Row.of("결재 방식", "자동 승인(" + label + ")")), "승인 완료", MY_ABSENCES, baseUrl,
                MY_ABSENCES_PATH);
    }

    public static Mail rejected(Info info, String baseUrl, String by, String reason) {
        return mail("휴직 반려 안내", info, List.of(info.employeeName() + "님의 휴직 신청이 반려되었습니다."),
                by, List.of(Row.of("반려 사유", orNone(reason))), "반려", MY_ABSENCES, baseUrl, MY_ABSENCES_PATH);
    }

    /** 인사관리자 직접 등록(결재 없이 확정) */
    public static Mail registered(Info info, String baseUrl, String by) {
        return mail("휴직 등록 안내", info, List.of("인사관리자가 " + info.employeeName() + "님의 휴직을 등록했습니다."),
                by, List.of(), "등록 완료", MY_ABSENCES, baseUrl, MY_ABSENCES_PATH);
    }

    /** 조기 복직: 종료일을 앞당김. 복직일은 새 종료일 다음 날 */
    public static Mail shortened(Info info, String baseUrl, String by, LocalDate oldEnd, LocalDate newEnd) {
        return mail("휴직 기간 변경(조기 복직) 안내", info,
                List.of(info.employeeName() + "님의 휴직 종료일이 앞당겨졌습니다.",
                        newEnd.plusDays(1) + "부터 복직합니다."),
                by, List.of(Row.of("이전 종료일", oldEnd.toString()), Row.of("새 종료일", newEnd.toString())),
                "기간 변경", MY_ABSENCES, baseUrl, MY_ABSENCES_PATH);
    }

    /** 연장: 종료일을 늦춤(인사관리자, 종류의 최대 기간 안에서). 복직일은 새 종료일 다음 날 */
    public static Mail extended(Info info, String baseUrl, String by, LocalDate oldEnd, LocalDate newEnd) {
        return mail("휴직 기간 변경(연장) 안내", info,
                List.of(info.employeeName() + "님의 휴직 종료일이 늦춰졌습니다.",
                        newEnd.plusDays(1) + "부터 복직합니다."),
                by, List.of(Row.of("이전 종료일", oldEnd.toString()), Row.of("새 종료일", newEnd.toString())),
                "기간 변경", MY_ABSENCES, baseUrl, MY_ABSENCES_PATH);
    }

    /** 일정 공유 메일이 알리는 일 */
    public enum CcEvent {
        /** 승인·자동 승인 */
        APPROVED("휴직이 확정되었습니다.", "승인 완료"),
        /** 인사관리자 직접 등록 */
        REGISTERED("휴직이 등록되었습니다.", "등록 완료"),
        /** 조기 복직·연장 */
        END_CHANGED("휴직 기간이 변경되었습니다.", "기간 변경"),
        /** 확정된 휴직 취소 */
        CANCELLED("휴직이 취소되었습니다.", "취소 완료");

        private final String sentence;
        private final String status;

        CcEvent(String sentence, String status) {
            this.sentence = sentence;
            this.status = status;
        }
    }

    /**
     * 일정 공유 메일(직원이 고른 메일 참조자에게 숨은 참조 한 통, 2026-11-19 사용자 결정). 휴가 참조 안내처럼 제목은
     * "홍길동님의 휴직 일정", 표에는 대상자·소속·휴직 종류·기간만 넣고 사유는 넣지 않는다. 캘린더에는 휴직을 표시하지 않으므로
     * 바로가기는 첫 화면이다.
     *
     * @param info   휴직 정보(사유는 쓰지 않는다)
     * @param by     처리한 사람("이인사 (인사관리자)"). 최상위 부서 팀장 공석 설정의 자동 승인이면 null(처리자 줄 없음)
     * @param oldEnd 기간 변경이면 바뀌기 전 종료일, 그 밖은 null
     */
    public static Mail ccNotice(Info info, CcEvent event, String baseUrl, String by, LocalDate oldEnd) {
        List<Row> rows = new ArrayList<>(List.of(
                Row.of("대상자", info.employeeName()),
                Row.of("소속", info.teamNames() != null ? info.teamNames() : "-"),
                Row.of("휴직 종류", info.typeName()),
                Row.of("기간", info.period())));
        if (oldEnd != null) {
            rows.add(Row.of("이전 종료일", oldEnd.toString()));
        }
        rows.add(Row.strong("처리 상태", event.status));
        List<Row> head = by != null ? List.of(Row.of("처리자", by)) : List.of();
        String title = info.employeeName() + "님의 휴직 일정";
        Content content = new Content(title, List.of(info.employeeName() + "님의 " + event.sentence), head, rows,
                HOME, MailLayout.url(baseUrl, "/"));
        return new Mail(PREFIX + title + " (" + info.period() + ")", content);
    }

    /** 확정된 휴직 취소(인사관리자) */
    public static Mail cancelled(Info info, String baseUrl, String by, String reason) {
        return mail("휴직 취소 안내", info, List.of(info.employeeName() + "님의 휴직이 취소되었습니다."),
                by, List.of(Row.of("취소 사유", orNone(reason))), "취소 완료", MY_ABSENCES, baseUrl,
                MY_ABSENCES_PATH);
    }

    /** 표: [처리자] | 대상자·소속·휴직 종류·기간·사유 + 추가 줄 + 처리 상태. 제목에는 종류와 기간을 넣는다. */
    private static Mail mail(String title, Info info, List<String> intro, String by, List<Row> extra,
                             String status, String linkLabel, String baseUrl, String path) {
        List<Row> rows = new ArrayList<>();
        rows.add(Row.of("대상자", info.employeeName()));
        rows.add(Row.of("소속", info.teamNames() != null ? info.teamNames() : "-"));
        rows.add(Row.of("휴직 종류", info.typeName()));
        rows.add(Row.of("기간", info.period()));
        if (info.reason() != null && !info.reason().isBlank()) {
            rows.add(Row.of("사유", info.reason()));
        }
        rows.addAll(extra);
        rows.add(Row.strong("처리 상태", status));
        List<Row> head = by != null ? List.of(Row.of("처리자", by)) : List.of();
        Content content = new Content(title, intro, head, rows, linkLabel, MailLayout.url(baseUrl, path));
        return new Mail(PREFIX + title + " - " + info.employeeName() + " " + info.typeName(), content);
    }

    private static String orNone(String text) {
        return text == null || text.isBlank() ? "미기재" : text;
    }
}
