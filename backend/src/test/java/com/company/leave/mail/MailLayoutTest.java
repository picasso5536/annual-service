package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.MailLayout.Content;
import com.company.leave.mail.MailLayout.Row;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 모든 안내 메일이 쓰는 공통 틀(MailLayout): 제목 → 안내 문장 → 머리 칸(수신자·처리자) → 내용 표 → 바로가기 링크.
 * 일반 텍스트와 HTML 을 같은 내용으로 만들고, HTML 에서는 사용자가 입력한 값(사유 등)을 이스케이프한다.
 * 근거: docs/developer/developer-guide.md 12장(메일 공통 틀).
 */
@DisplayName("안내 메일 모양")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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
    void 일반_텍스트는_제목_안내_수신자와_처리자_내용_링크_순서다() {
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

    // 사유 같은 입력값이 HTML 로 해석되면 메일 모양이 깨지거나 가짜 링크를 넣을 수 있다
    @Test
    void HTML_은_표와_링크로_그리고_값은_이스케이프한다() {
        // when: 수신자를 넣은 HTML 본문을 만든다
        String html = content.withRecipient("연구소장").html();

        // then: 제목·안내(<br> 줄바꿈)·수신자 칸·이스케이프된 사유·링크 버튼이 있고, 사유의 <b> 는 태그로 남지 않는다
        assertThat(html)
                .contains(">휴가 등록 안내</h1>")
                .contains("인사과장님이 휴가를 등록했습니다.<br>아래 휴가 내역은 승인 완료 상태입니다.")
                .contains(">수신자</th>")
                .contains("&lt;b&gt;가족&lt;/b&gt; &amp; 여행")
                .doesNotContain("<b>가족</b>")
                .contains("<a href=\"http://localhost:5173/my-leaves\"")
                .contains(">내 휴가 확인하기</a>");
        // then: 처리 상태는 굵게, 내용 첫 줄(신청자)은 위 칸(수신자·처리자)과 굵은 선으로 나뉜다
        assertThat(html).containsPattern("font-weight:700;[^>]*>승인 완료</td>");
        assertThat(html).containsPattern("border-top:2px solid #cbd5e1;[^>]*>신청자</th>");
    }
}
