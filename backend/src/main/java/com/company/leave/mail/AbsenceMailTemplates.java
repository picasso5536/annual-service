package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 휴직 메일 내용(2026-11-17 결정 3·5): 신청 → 결재자, 승인·반려·강제 등록·조기 복직·취소 → 본인. 모양은 {@link MailLayout}
 * (텍스트 본문과 HTML 본문을 같은 {@link Content} 로 만든다).
 * 직원이 고른 메일 참조자에게는 보내지 않는다(회사 답이 오기 전까지, 결정 문서 "회사 답 대기").
 * 휴가 결재 메일과 달리 대화(Message-ID)로 묶지 않는다: 휴직은 건마다 한두 통이다.
 */
public final class AbsenceMailTemplates {

    private static final String PREFIX = "[연차관리] ";
    private static final String MY_ABSENCES = "내 휴직 확인하기";
    private static final String APPROVALS = "결재함 바로가기";
    /** 내 휴가 › 휴직 탭(화면은 다음 단계에서 만든다) */
    public static final String MY_ABSENCES_PATH = "/my-leaves?tab=absence";
    /** 결재함 › 휴직 결재 탭(화면은 다음 단계에서 만든다) */
    public static final String APPROVALS_PATH = "/approvals?tab=absence";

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
                List.of(info.employeeName() + "님이 휴직을 신청했습니다.", "결재함에서 결재를 부탁드립니다."),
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

    /** 인사관리자 강제 등록(결재 없이 확정) */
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
