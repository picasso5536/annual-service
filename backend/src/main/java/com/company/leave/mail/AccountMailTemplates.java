package com.company.leave.mail;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.util.List;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 계정 메일(계정 생성, 비밀번호 재설정, 첫 비밀번호 변경 전 비밀번호 찾기 안내). 다른 메일과 같은 {@link MailLayout} 모양(머리·큰 제목·안내 상자·표·파란 버튼)으로
 * 글자 본문과 HTML 본문을 함께 만든다. 2026-11-05 전에는 표 없는 글자 메일이었다(사용자 요청: 메일 견본의 "예시" 모양으로).
 */
public final class AccountMailTemplates {

    /** 재설정 링크 유효 시간(분). 3단계 PasswordResetService 의 만료 시간과 같아야 한다. */
    public static final int RESET_LINK_VALID_MINUTES = 30;

    private static final String PREFIX = "[연차관리] ";

    private AccountMailTemplates() {
    }

    public record Mail(String subject, Content content) {
    }

    /** 계정 생성: 로그인 아이디(이메일)와 임시 비밀번호, 첫 로그인 때 바꿔야 한다는 안내. */
    public static Mail accountCreated(String baseUrl, String email, String name, String temporaryPassword) {
        Content content = new Content("계정 생성 안내",
                List.of(name + "님의 연차관리 시스템 계정이 생성되었습니다.",
                        "첫 로그인 시 비밀번호를 변경해야 합니다.",
                        "본인이 요청하지 않은 계정이라면 인사 담당자에게 알려 주세요."),
                List.of(Row.of("수신자", name)),
                List.of(Row.strong("로그인 아이디", email), Row.strong("임시 비밀번호", temporaryPassword),
                        Row.of(MailLayout.STATUS_LABEL, "계정 생성")),
                "로그인하기", MailLayout.url(baseUrl, "/login"));
        return new Mail(PREFIX + "계정이 생성되었습니다", content);
    }

    /**
     * 첫 비밀번호 변경 전 비밀번호 찾기: 재설정 링크 없이, 계정 생성 메일의 임시 비밀번호로 먼저 로그인해 바꾸라는 안내.
     * 그 메일을 잃어버렸으면 인사관리자에게 재설정 메일(관리자 초기화, 링크가 간다)을 요청하게 한다(2026-11-23 UI 테스트 피드백).
     */
    public static Mail firstPasswordGuide(String baseUrl, String name) {
        Content content = new Content("비밀번호 찾기 안내",
                List.of(name + "님의 비밀번호 재설정 요청을 받았습니다.",
                        "아직 첫 비밀번호를 바꾸지 않은 계정이라 재설정 링크 대신 이 안내를 보냅니다.",
                        "계정을 만들 때 메일로 받은 임시 비밀번호로 먼저 로그인해 비밀번호를 바꾸세요.",
                        "임시 비밀번호 메일을 찾을 수 없으면 인사관리자에게 재설정 메일을 요청하세요.",
                        "요청하지 않았다면 이 메일을 무시하세요. 기존 비밀번호는 바뀌지 않습니다."),
                List.of(Row.of("수신자", name)),
                List.of(Row.of(MailLayout.STATUS_LABEL, "첫 비밀번호 변경 전")),
                "로그인하기", MailLayout.url(baseUrl, "/login"));
        return new Mail(PREFIX + "임시 비밀번호로 먼저 로그인하세요", content);
    }

    /** 비밀번호 재설정: 1회용 토큰 링크(30분), 요청하지 않았으면 무시해도 된다는 안내. */
    public static Mail passwordReset(String baseUrl, String name, String resetToken) {
        String link = UriComponentsBuilder.fromUriString(MailLayout.url(baseUrl, "/reset-password"))
                .queryParam("token", resetToken)
                .encode()
                .toUriString();
        Content content = new Content("비밀번호 재설정 안내",
                List.of(name + "님의 비밀번호 재설정 요청을 받았습니다.",
                        "아래 \"새 비밀번호 설정하기\"를 눌러 새 비밀번호를 설정하세요.",
                        "요청하지 않았다면 이 메일을 무시하세요. 기존 비밀번호는 바뀌지 않습니다."),
                List.of(Row.of("수신자", name)),
                List.of(Row.of("유효 시간", RESET_LINK_VALID_MINUTES + "분 (한 번만 사용 가능)"),
                        Row.of(MailLayout.STATUS_LABEL, "재설정 요청")),
                "새 비밀번호 설정하기", link);
        return new Mail(PREFIX + "비밀번호 재설정 안내", content);
    }
}
