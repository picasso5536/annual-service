package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 일반 포상 승인·지급 메일의 안내 문구: 지급 일수, 사용 기한(더한 연차 기간의 마지막 날), 기한이 지나면 소멸,
 * 연차 신청 때 포상휴가가 먼저 차감된다는 안내. 기한이 며칠 남았든 늘 같은 문구다(2026-10-27 사용자 요청).
 * 포상 신청 결재 요청 메일은 관리 › 포상 결재(예전 결재함 탭)로 보낸다(2026-10-27 사용자 결정, 2026-11-19 메뉴 이름 변경).
 * 근거: docs/policy/policy-overview.md "일반 포상", docs/decisions/2026-10-27-award-approvals-in-inbox.md.
 */
@DisplayName("포상 메일 안내 문구")
class AwardMailTemplatesTest {

    private static final LocalDate DEADLINE = LocalDate.of(2027, 3, 1);
    private static final AwardMailTemplates.Info INFO = new AwardMailTemplates.Info("홍길동", "플랫폼팀", "프로젝트 완성",
            null, "2일", null);
    private static final String NOTICE_TEXT = "포상휴가 2일이 지급되었습니다. 사용 기한은 2027-03-01까지이며, 기한이 지나면 소멸됩니다. "
            + "연차 신청 시 포상휴가가 먼저 차감됩니다. 자세한 사항은 인사담당자에게 문의하세요.";

    // 사용자가 정해 준 문장 그대로여야 한다(알림 내용에도 같은 문장을 쓴다)
    @Test
    @DisplayName("안내 문구는 일수와 사용 기한을 넣은 정해진 문장이다")
    void noticeIsFixedSentenceWithDaysAndDeadline() {
        // when & then: 2일, 기한 2027-03-01 이면 요청 문장 그대로. 반일 단위 일수도 그대로 들어간다
        assertThat(AwardMailTemplates.notice("2일", DEADLINE)).isEqualTo(NOTICE_TEXT);
        assertThat(AwardMailTemplates.notice("0.5일", DEADLINE)).startsWith("포상휴가 0.5일이 지급되었습니다.");
    }

    // 지급·승인·자동 승인 메일 모두 둘째 문장이 안내 문구이고, 표에도 사용 기한 줄이 있다(받는 사람이 어느 길로 받든 같은 안내)
    @Test
    @DisplayName("지급 승인 자동 승인 메일 모두 안내 문구와 사용 기한을 담는다")
    void grantApprovalAndAutoApprovalMailsIncludeNoticeAndDeadline() {
        // when: 세 가지 메일을 만든다
        var grantedContent = AwardMailTemplates.granted(INFO, "http://x", "이인사 (인사관리자)", DEADLINE).content();
        var approvedContent = AwardMailTemplates.approved(INFO, "http://x", "이인사 (인사관리자)", DEADLINE).content();
        var autoApprovedContent = AwardMailTemplates.autoApproved(INFO, "http://x", DEADLINE).content();

        // then: 둘째 문장은 안내 문구, 표에 "사용 기한 2027-03-01"
        for (var content : java.util.List.of(grantedContent, approvedContent, autoApprovedContent)) {
            assertThat(content.intro().get(1)).isEqualTo(NOTICE_TEXT);
            assertThat(content.rows()).contains(Row.of("사용 기한", "2027-03-01"));
        }
    }

    // 2026-10-27 포상 결재를 포상 관리에서 결재 화면의 포상 결재로 옮겼다(2026-11-19 메뉴는 관리 › 포상 결재). 결재 요청 메일이 예전 화면(지급 탭)으로 보내면 안 된다.
    @Test
    @DisplayName("포상 신청 결재 요청 메일은 관리 포상 결재로 보낸다")
    void awardApprovalRequestMailLinksToAwardApprovalTab() {
        // when: 결재 요청 메일
        var requestedContent = AwardMailTemplates.requested(INFO, "http://x").content();

        // then: 안내 문장은 관리 › 포상 결재, 바로가기는 포상 결재 주소
        assertThat(requestedContent.intro()).contains("관리 › 포상 결재에서 결재를 부탁드립니다.");
        assertThat(requestedContent.linkLabel()).isEqualTo("결재 바로가기");
        assertThat(requestedContent.linkUrl()).isEqualTo("http://x/approvals?tab=award");
    }
}
