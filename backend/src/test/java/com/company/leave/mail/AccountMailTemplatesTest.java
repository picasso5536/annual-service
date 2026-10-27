package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 계정 메일(계정 생성·비밀번호 재설정·연차 소멸) 제목과 본문, 링크 주소.
 * 메일 문구는 사용자가 그대로 읽는 안내라 정확한 문장과 링크 모양을 고정해 둔다.
 * 근거: docs/developer/developer-guide.md 5장(재설정 링크 30분·1회), docs/policy/policy-overview.md 5장(병가 승인 시 남은 연차 소멸).
 */
@DisplayName("계정 메일 문구")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AccountMailTemplatesTest {

    // 첫 로그인에 필요한 세 가지(로그인 주소·임시 비밀번호·바꿔야 한다는 안내)가 빠지면 직원이 로그인할 수 없다
    @Test
    void 계정_생성_메일에는_로그인_주소와_임시_비밀번호와_변경_안내가_들어간다() {
        // when: 홍길동 계정 생성 메일을 만든다
        AccountMailTemplates.Mail mail = AccountMailTemplates.accountCreated("http://localhost:5173", "홍길동", "Tmp-1234");

        // then: 정해진 제목과, 인사·로그인 주소·임시 비밀번호·변경 안내가 든 본문
        assertThat(mail.subject()).isEqualTo("[연차관리] 계정이 생성되었습니다");
        assertThat(mail.body())
                .startsWith("홍길동님, 연차관리 시스템 계정이 생성되었습니다.")
                .contains("로그인 주소: http://localhost:5173/login")
                .contains("임시 비밀번호: Tmp-1234")
                .contains("첫 로그인 시 비밀번호를 변경해야 합니다.");
    }

    // 설정의 기준 주소 끝에 / 가 있어도 "//login" 링크가 되면 안 된다
    @Test
    void 기본_주소_끝의_슬래시는_한_번만_쓴다() {
        // when & then: 끝에 / 가 붙은 기준 주소로 만들어도 /login 앞 슬래시는 하나
        assertThat(AccountMailTemplates.accountCreated("http://localhost:5173/", "홍길동", "x").body())
                .contains("로그인 주소: http://localhost:5173/login")
                .doesNotContain("5173//login");
    }

    // 링크의 제한(30분·한 번)과, 링크를 쓰기 전에는 기존 비밀번호가 그대로라는 점을 알려 놀라지 않게 한다(개발 문서 5장)
    @Test
    void 비밀번호_재설정_메일에는_토큰_링크와_유효_시간을_넣는다() {
        // when: 토큰 abc123 재설정 메일을 만든다
        AccountMailTemplates.Mail mail = AccountMailTemplates.passwordReset("http://localhost:5173", "홍길동", "abc123");

        // then: 정해진 제목과, 토큰 링크·30분·한 번·기존 비밀번호 유지 안내
        assertThat(mail.subject()).isEqualTo("[연차관리] 비밀번호 재설정 안내");
        assertThat(mail.body())
                .contains("http://localhost:5173/reset-password?token=abc123")
                .contains("링크는 30분 동안 유효하며 한 번만 사용할 수 있습니다.")
                .contains("기존 비밀번호는 바뀌지 않습니다.");
    }

    /** 토큰은 Base64URL 이라 '-'·'_'가 들어간다. 바꾸거나 인코딩하면 링크가 깨진다. 토큰 바로 뒤가 줄바꿈이라 뒤에 글자가 붙지 않는 것도 본다. */
    @Test
    void Base64URL_토큰의_하이픈과_밑줄은_그대로_링크에_들어간다() {
        // when: '-'·'_'가 든 토큰으로 재설정 메일 본문을 만든다
        String body = AccountMailTemplates.passwordReset("http://localhost:5173", "홍길동", "Ab-_9xZ").body();

        // then: 토큰이 그대로 링크에 들어가고 바로 줄이 바뀐다
        assertThat(body).contains("/reset-password?token=Ab-_9xZ\n");
    }
}
