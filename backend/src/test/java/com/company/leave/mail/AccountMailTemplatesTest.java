package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 계정 메일(계정 생성·비밀번호 재설정) 제목과 본문, 링크 주소.
 * 메일 문구는 사용자가 그대로 읽는 안내라 정확한 문장과 링크 모양을 고정해 둔다. 2026-11-05 부터 다른 메일과 같은 모양
 * (MailLayout: 큰 제목·안내 상자·표·버튼)이며 글자 본문과 HTML 본문을 함께 만든다.
 * 근거: docs/developer/developer-reference.html 6-4(재설정 링크 30분·1회), 11장(메일 모양).
 */
@DisplayName("계정 메일 문구")
class AccountMailTemplatesTest {

    // 첫 로그인에 필요한 것(로그인 주소·아이디·임시 비밀번호·바꿔야 한다는 안내)이 빠지면 직원이 로그인할 수 없다
    @Test
    @DisplayName("계정 생성 메일에는 로그인 주소와 아이디와 임시 비밀번호와 변경 안내가 들어간다")
    void accountCreatedMailHasLoginUrlIdTempPasswordAndChangeNotice() {
        // when: 홍길동 계정 생성 메일을 만든다
        AccountMailTemplates.Mail mail = AccountMailTemplates.accountCreated("http://localhost:5173",
                "hong@company.com", "홍길동", "Tmp-1234");

        // then: 정해진 제목과, 안내 문장·아이디·임시 비밀번호·처리 상태·로그인 바로가기가 든 글자 본문
        assertThat(mail.subject()).isEqualTo("[연차관리] 계정이 생성되었습니다");
        assertThat(mail.content().text())
                .startsWith("계정 생성 안내\n\n홍길동님의 연차관리 시스템 계정이 생성되었습니다.\n첫 로그인 시 비밀번호를 변경해야 합니다.")
                .contains("로그인 아이디: hong@company.com")
                .contains("임시 비밀번호: Tmp-1234")
                .contains("처리 상태: 계정 생성")
                .contains("로그인하기: http://localhost:5173/login");
    }

    // 예전에는 글자만 있는 메일이라 다른 메일과 모양이 달랐다(2026-11-05 사용자 요청). HTML 본문에도 같은 값이 보여야 한다
    @Test
    @DisplayName("계정 생성 메일은 HTML 본문에도 큰 제목과 임시 비밀번호와 로그인 버튼을 넣는다")
    void accountCreatedMailHtmlHasHeadingPasswordAndButton() {
        // when: 계정 생성 메일의 HTML 본문을 만든다
        String html = AccountMailTemplates.accountCreated("http://localhost:5173", "hong@company.com", "홍길동",
                "Tmp-1234").content().html();

        // then: 큰 제목 "계정 생성", 임시 비밀번호 값, 로그인 주소로 가는 버튼
        assertThat(html).contains(">계정 생성</h1>").contains("Tmp-1234")
                .contains("href=\"http://localhost:5173/login\"").contains("로그인하기");
    }

    // 설정의 기준 주소 끝에 / 가 있어도 "//login" 링크가 되면 안 된다. 운영 설정에 기준 주소를 "…/"로 적는 경우가 있고,
    // 재설정 링크("//reset-password")도 같은 주소 붙이기(MailLayout.url)를 쓴다
    @Test
    @DisplayName("기본 주소 끝의 슬래시는 한 번만 쓴다")
    void baseUrlTrailingSlashIsWrittenOnce() {
        // when & then: 끝에 / 가 붙은 기준 주소로 만들어도 /login 앞 슬래시는 하나
        assertThat(AccountMailTemplates.accountCreated("http://localhost:5173/", "a@company.com", "홍길동", "x")
                .content().text())
                .contains("로그인하기: http://localhost:5173/login")
                .doesNotContain("5173//login");
    }

    // 링크의 제한(30분·한 번)과, 링크를 쓰기 전에는 기존 비밀번호가 그대로라는 점을 알려 놀라지 않게 한다.
    // 요청하지 않은 사람이 받았을 때 무시하면 된다는 안내도 있어야 한다
    @Test
    @DisplayName("비밀번호 재설정 메일에는 토큰 링크와 유효 시간을 넣는다")
    void resetMailHasTokenLinkAndValidity() {
        // when: 토큰 abc123 재설정 메일을 만든다
        AccountMailTemplates.Mail mail = AccountMailTemplates.passwordReset("http://localhost:5173", "홍길동", "abc123");

        // then: 정해진 제목과, 토큰 링크·30분·한 번·무시 안내·기존 비밀번호 유지 안내·처리 상태
        assertThat(mail.subject()).isEqualTo("[연차관리] 비밀번호 재설정 안내");
        assertThat(mail.content().text())
                .contains("새 비밀번호 설정하기: http://localhost:5173/reset-password?token=abc123")
                .contains("유효 시간: 30분 (한 번만 사용 가능)")
                .contains("요청하지 않았다면 이 메일을 무시하세요. 기존 비밀번호는 바뀌지 않습니다.")
                .contains("처리 상태: 재설정 요청");
        assertThat(mail.content().html()).contains("href=\"http://localhost:5173/reset-password?token=abc123\"");
    }

    // 2026-11-23 UI 테스트 피드백: 첫 비밀번호를 바꾸기 전인 직원이 비밀번호 찾기를 하면 링크 대신 이 안내가 간다.
    // 임시 비밀번호로 먼저 로그인하라는 것과, 그 메일이 없으면 인사관리자에게 요청하라는 다음 할 일이 빠지면 안 되고, 링크는 없어야 한다
    @Test
    @DisplayName("첫 비밀번호 변경 전 안내 메일은 임시 비밀번호로 로그인하라고 알리고 재설정 링크는 넣지 않는다")
    void firstPasswordGuideMailTellsToUseTemporaryPasswordWithoutResetLink() {
        // when: 홍길동에게 갈 안내 메일을 만든다
        AccountMailTemplates.Mail mail = AccountMailTemplates.firstPasswordGuide("http://localhost:5173", "홍길동");

        // then: 정해진 제목과, 임시 비밀번호 로그인·인사관리자 요청 안내, 로그인 바로가기가 든 두 본문. 재설정 링크는 없다
        assertThat(mail.subject()).isEqualTo("[연차관리] 임시 비밀번호로 먼저 로그인하세요");
        assertThat(mail.content().text())
                .startsWith("비밀번호 찾기 안내\n\n홍길동님의 계정은 최초 가입 설정을 아직 마치지 않았습니다. "
                        + "비밀번호를 재설정하기 전에 가입할 때 받은 임시 비밀번호로 먼저 로그인하세요.")
                .contains("임시 비밀번호 메일을 찾을 수 없으면 인사관리자에게 재설정 메일을 요청하세요.")
                .contains("처리 상태: 첫 비밀번호 변경 전")
                .contains("로그인하기: http://localhost:5173/login")
                .doesNotContain("reset-password");
        assertThat(mail.content().html()).contains("href=\"http://localhost:5173/login\"")
                .contains("임시 비밀번호로 먼저 로그인하세요.").doesNotContain("reset-password");
    }

    /** 토큰은 Base64URL 이라 '-'·'_'가 들어간다. 바꾸거나 인코딩하면 링크가 깨진다. 토큰 바로 뒤가 줄바꿈이라 뒤에 글자가 붙지 않는 것도 본다. */
    @Test
    @DisplayName("Base64URL 토큰의 하이픈과 밑줄은 그대로 링크에 들어간다")
    void base64UrlTokenHyphenAndUnderscoreStayInLink() {
        // when: '-'·'_'가 든 토큰으로 재설정 메일 본문을 만든다
        String body = AccountMailTemplates.passwordReset("http://localhost:5173", "홍길동", "Ab-_9xZ").content().text();

        // then: 토큰이 그대로 링크에 들어가고 바로 줄이 바뀐다
        assertThat(body).contains("/reset-password?token=Ab-_9xZ\n");
    }
}
