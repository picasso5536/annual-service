package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 엑셀 파일 비밀번호 안내 메일({@link ExportPasswordMailTemplates}): 무슨 파일인지·언제·사유·비밀번호를 텍스트와 HTML 에 같이 싣고,
 * 제목에는 비밀번호를 넣지 않는다(제목은 이벤트 로그의 메일 발송 기록에 남는다).
 * <p>근거: docs/decisions/2026-10-30-encrypted-excel-export.md, MailLayout(텍스트·HTML 같은 내용).
 */
@DisplayName("엑셀 비밀번호 안내 메일")
class ExportPasswordMailTemplatesTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 30, 14, 5);

    // 받는 사람이 파일을 열려면 비밀번호와 무슨 파일인지가 보여야 한다. HTML 을 못 여는 메일 앱도 같은 내용을 본다.
    @Test
    @DisplayName("본문에는 파일 시각 사유 비밀번호가 있고 제목에는 비밀번호가 없다")
    void bodyHasFileTimeReasonPasswordButSubjectHasNoPassword() {
        // when: 본인이 내려받은 연차현황표의 비밀번호 메일
        var mail = ExportPasswordMailTemplates.password("연차현황표 엑셀", "연차_사용현황_2026.xlsx", "홍길동", "홍길동",
                AT, "연말 점검", "Abc23defGHJk", "https://leave.company.com", "/admin/reports");

        // then: 텍스트·HTML 모두 파일·시각·사유·비밀번호
        assertThat(mail.content().text()).contains("파일: 연차현황표 엑셀 (연차_사용현황_2026.xlsx)",
                "내려받은 시각: 2026-10-30 14:05", "사유: 연말 점검", "비밀번호: Abc23defGHJk",
                "https://leave.company.com/admin/reports");
        assertThat(mail.content().html()).contains("연차현황표 엑셀", "2026-10-30 14:05", "연말 점검", "Abc23defGHJk");
        // then: 제목에는 파일 종류·시각만
        assertThat(mail.subject()).isEqualTo("[연차관리] 엑셀 파일 비밀번호 안내 (연차현황표 엑셀, 2026-10-30 14:05)")
                .doesNotContain("Abc23defGHJk");
    }

    // admin 대신 받은 사람은 왜 이 메일이 왔는지 알아야 내려받은 사람에게 전해 준다.
    @Test
    @DisplayName("대신 받는 사람에게는 누가 내려받았는지와 전해 달라는 안내가 간다")
    void proxyRecipientIsToldWhoDownloadedAndToPassItOn() {
        // when: 관리자가 내려받고 김재직이 대신 받는다
        var mail = ExportPasswordMailTemplates.password("사용자 엑셀", "employees.xlsx", "관리자", "김재직",
                AT, "감사 자료", "Abc23defGHJk", "https://leave.company.com", "/admin/employees");

        // then: 대신 받았다는 문장, 수신자·내려받은 사람, 전해 달라는 안내
        assertThat(mail.content().text()).contains("관리자님이 내려받은 엑셀 파일의 비밀번호를 대신 받으셨습니다.",
                "수신자: 김재직", "내려받은 사람: 관리자", "내려받은 사람에게 비밀번호를 직접 전해 주세요.");
    }

    // 사유는 사용자가 적은 글이다. HTML 에 태그로 들어가면 메일 앱에서 다른 내용이 보일 수 있다.
    @Test
    @DisplayName("사유의 태그는 HTML에서 글자로 보인다")
    void reasonTagsAreEscapedInHtml() {
        // when: 태그가 섞인 사유
        var mail = ExportPasswordMailTemplates.password("사용자 엑셀", "employees.xlsx", "홍길동", "홍길동",
                AT, "<b>급함</b>", "Abc23defGHJk", "https://leave.company.com", "/admin/employees");

        // then: 이스케이프되어 태그가 그대로 들어가지 않는다
        assertThat(mail.content().html()).contains("&lt;b&gt;급함&lt;/b&gt;").doesNotContain("<b>급함</b>");
    }
}
