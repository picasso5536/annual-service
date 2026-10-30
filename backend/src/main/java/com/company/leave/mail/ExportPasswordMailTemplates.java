package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 엑셀 파일 비밀번호 안내 메일(2026-10-30 사용자 요구: 내려받을 때마다 새 비밀번호, 메일로만 알린다).
 * 받는 사람은 내려받은 사람 본인이고, 본인에게 메일 주소가 없으면(관리 전용 계정) 화면에서 고른 재직자다.
 * 제목에는 비밀번호를 넣지 않는다: 제목은 이벤트 로그(메일 발송 기록)에 남는다.
 */
public final class ExportPasswordMailTemplates {

    private static final String PREFIX = "[연차관리] ";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private ExportPasswordMailTemplates() {
    }

    public record Mail(String subject, Content content) {
    }

    /**
     * @param fileLabel     무슨 파일인지(예: "연차현황표 엑셀")
     * @param fileName      내려받은 파일 이름
     * @param downloader    내려받은 사람 이름
     * @param recipient     메일 받는 사람 이름(본인이면 downloader 와 같다)
     * @param at            내려받은 시각
     * @param reason        내려받는 사유
     * @param password      파일 비밀번호
     * @param baseUrl       화면 주소(APP_ORIGIN)
     * @param path          바로가기 화면 경로(예: /admin/reports)
     */
    public static Mail password(String fileLabel, String fileName, String downloader, String recipient,
                                LocalDateTime at, String reason, String password, String baseUrl, String path) {
        boolean self = downloader.equals(recipient);
        List<String> intro = new ArrayList<>();
        intro.add(self ? "내려받은 엑셀 파일을 여는 비밀번호를 알려 드립니다."
                : downloader + "님이 내려받은 엑셀 파일의 비밀번호를 대신 받으셨습니다.");
        intro.add("비밀번호는 이 파일에만 쓰입니다. 파일을 다시 내려받으면 새 비밀번호가 메일로 갑니다.");
        intro.add("파일과 이 메일을 다른 사람에게 전달하지 마세요.");
        if (!self) {
            intro.add("내려받은 사람에게 비밀번호를 직접 전해 주세요.");
        }
        Content content = new Content("엑셀 파일 비밀번호 안내", intro,
                List.of(Row.of("수신자", recipient), Row.of("내려받은 사람", downloader)),
                List.of(Row.of("파일", fileLabel + " (" + fileName + ")"),
                        Row.of("내려받은 시각", at.format(TIME)),
                        Row.of("사유", reason),
                        Row.strong("비밀번호", password)),
                "연차관리 열기", MailLayout.url(baseUrl, path));
        return new Mail(PREFIX + "엑셀 파일 비밀번호 안내 (" + fileLabel + ", " + at.format(TIME) + ")", content);
    }
}
