package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 모든 안내 메일이 쓰는 공통 틀(MailLayout): 제목 → 안내 문장 → 머리 칸(수신자·처리자) → 내용 표 → 바로가기 링크.
 * 일반 텍스트와 HTML 을 같은 내용으로 만들고, HTML 에서는 사용자가 입력한 값(사유 등)을 이스케이프한다.
 * HTML 은 사용자 시안 모양(회사 머리·상태 표시·큰 제목·안내 상자·둥근 표·알약·파란 버튼, 2026-10-27)이고 색은 처리 상태로 정한다.
 * 근거: docs/developer/developer-reference.html 11-1장(메일 공통 틀).
 */
@DisplayName("안내 메일 모양")
class MailLayoutTest {

    // 휴가 등록 안내: 안내 두 줄, 처리자 머리 칸, 표 세 줄(사유에 HTML 특수문자, 처리 상태는 굵게), 내 휴가 링크
    private final Content content = new Content("휴가 등록 안내",
            List.of("인사과장님이 휴가를 등록했습니다.", "아래 휴가 내역은 승인 완료 상태입니다."),
            List.of(Row.of("처리자", "인사과장 (인사관리자)")),
            List.of(Row.of("신청자", "연구소장"), Row.of("신청 사유", "<b>가족</b> & 여행"),
                    Row.strong("처리 상태", "승인 완료")),
            "내 휴가 확인하기", "http://localhost:5173/my-leaves");

    /** HTML 을 못 그리는 메일 프로그램에서도 같은 순서로 읽혀야 한다. 일반 텍스트에는 이스케이프 없이 입력한 글자 그대로 나온다. */
    @Test
    @DisplayName("일반 텍스트는 제목 안내 수신자와 처리자 내용 링크 순서다")
    void plainTextOrderIsTitleIntroRecipientsContentLink() {
        // when & then: 수신자를 넣은 일반 텍스트 본문이 아래 모양과 글자 하나까지 같다
        assertThat(content.withRecipient("연구소장").text()).isEqualTo("""
                휴가 등록 안내

                인사과장님이 휴가를 등록했습니다.
                아래 휴가 내역은 승인 완료 상태입니다.

                수신자: 연구소장
                처리자: 인사과장 (인사관리자)

                신청자: 연구소장
                신청 사유: <b>가족</b> & 여행
                처리 상태: 승인 완료

                내 휴가 확인하기: http://localhost:5173/my-leaves
                """);
    }

    // 사유 같은 입력값이 HTML 로 해석되면 메일 모양이 깨지거나 가짜 링크를 넣을 수 있다. 엑셀 내려받기 사유(사용자가 쓴 글)·
    // 금지 기간 이름(관리자가 쓴 글)처럼 메일마다 표 칸에 들어가는 값은 모두 이 공통 틀의 이스케이프를 거친다
    @Test
    @DisplayName("HTML 은 표와 링크로 그리고 값은 이스케이프한다")
    void htmlUsesTablesAndLinksAndEscapesValues() {
        // when: 수신자를 넣은 HTML 본문을 만든다
        String html = content.withRecipient("연구소장").html();

        // then: 회사 머리, 큰 제목(" 안내" 뗌)과 부제, 안내 상자(이름 강조), 수신자 칸, 이스케이프된 사유, 파란 버튼과 주소 줄
        assertThat(html)
                .contains(">MLsoft</span>").contains(">연차관리 시스템</span>")
                .contains(">휴가 등록</h1>").contains(">아래와 같이 휴가를 등록했습니다.</div>")
                .contains("<strong style=\"color:#15803d;\">인사과장</strong>님이 휴가를 등록했습니다.")
                .contains(">아래 휴가 내역은 승인 완료 상태입니다.</div>")
                .contains(">수신자</th>")
                .contains("&lt;b&gt;가족&lt;/b&gt; &amp; 여행")
                .doesNotContain("<b>가족</b>")
                .contains("<a href=\"http://localhost:5173/my-leaves\"")
                .contains(">내 휴가 확인하기 &nbsp;›</a>")
                .contains("버튼이 눌리지 않으면 주소를 복사해 여세요: http://localhost:5173/my-leaves");
        // then: 처리 상태는 초록 알약, 내용 첫 줄(신청자)은 위 칸(수신자·처리자)과 굵은 선으로 나뉜다
        assertThat(html).containsPattern("background:#ecf8f1;color:#15803d;font-weight:700;.*>승인 완료</span></span>");
        assertThat(html).containsPattern("border-top:2px solid #d8dee8;[^>]*>신청자</th>");
        // then: 버튼 색은 처리 상태와 상관없이 모든 메일이 #20529c 하나다(2026-11-05 사용자 요청)
        assertThat(html).containsPattern("background:#20529c;\"><a href=\"http://localhost:5173/my-leaves\"");
        // then: 지메일·아웃룩에서 지워지는 SVG·flex 는 쓰지 않는다
        assertThat(html).doesNotContain("<svg").doesNotContain("display:flex");
    }

    // 색은 처리 상태로 정한다(사용자 시안: 승인 초록, 대기 주황, 반려 빨강, 취소 회색, 그 밖 파랑)
    @Test
    @DisplayName("처리 상태에 따라 색과 표시가 정해진다")
    void statusDeterminesColorAndMark() {
        // when & then: 상태마다 색·표시, 상태가 없으면 제목으로(실패 빨강), 그 밖은 파란 안내
        assertThat(MailLayout.lookOf("승인 완료", "휴가 승인 안내"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.GREEN, MailLayout.Mark.CHECK));
        assertThat(MailLayout.lookOf("결재 대기", "휴가 결재 요청"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.AMBER, MailLayout.Mark.CLOCK));
        assertThat(MailLayout.lookOf("반려", "휴가 반려 안내"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.RED, MailLayout.Mark.X));
        assertThat(MailLayout.lookOf("취소 완료", "휴가 취소 안내"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.SLATE, MailLayout.Mark.UNDO));
        assertThat(MailLayout.lookOf(null, "자동 백업 실패 안내"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.RED, MailLayout.Mark.ALERT));
        assertThat(MailLayout.lookOf(null, "비밀번호 재설정 안내"))
                .isEqualTo(new MailLayout.Look(MailLayout.Tone.BLUE, MailLayout.Mark.INFO));
    }

    // 시안의 "포상 승인 완료"처럼 큰 제목은 결과를 말하고, 부제는 이름을 뺀 첫 문장이다
    @Test
    @DisplayName("큰 제목은 안내를 떼고 승인은 완료를 붙이며 부제는 이름을 뺀 첫 문장이다")
    void headingDropsIntroAddsDoneForApprovalAndSubtitleIsFirstSentence() {
        // when & then: 제목
        assertThat(MailLayout.heading("포상 승인 안내")).isEqualTo("포상 승인 완료");
        assertThat(MailLayout.heading("휴가 반려 안내")).isEqualTo("휴가 반려");
        assertThat(MailLayout.heading("홍길동님의 일정")).isEqualTo("홍길동님의 일정");
        // when & then: 부제. 이름으로 시작하지 않는 긴 문장은 "아래 내용을 확인해 주세요."
        assertThat(MailLayout.subtitle("홍길동님의 포상 신청이 승인되었습니다.")).isEqualTo("아래와 같이 포상 신청이 승인되었습니다.");
        assertThat(MailLayout.subtitle("팀 설정에 따라 홍길동님의 신청을 자동 승인하였습니다.")).isEqualTo("아래 내용을 확인해 주세요.");
        assertThat(MailLayout.subtitle(null)).isEqualTo("아래 내용을 확인해 주세요.");
    }
}
