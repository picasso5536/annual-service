package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.MailLayout.Row;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 일반 포상 승인·지급 메일의 안내 문구: 지급 일수, 사용 기한(더한 연차 기간의 마지막 날), 기한이 지나면 소멸,
 * 연차 신청 때 포상휴가가 먼저 차감된다는 안내. 기한이 며칠 남았든 늘 같은 문구다(2026-10-27 사용자 요청).
 * 근거: docs/policy/policy-overview.md "일반 포상".
 */
@DisplayName("포상 메일 안내 문구")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AwardMailTemplatesTest {

    private static final LocalDate 기한 = LocalDate.of(2027, 3, 1);
    private static final AwardMailTemplates.Info 정보 = new AwardMailTemplates.Info("홍길동", "플랫폼팀", "프로젝트 완성",
            null, "2일", null);
    private static final String 안내 = "포상휴가 2일이 지급되었습니다. 사용 기한은 2027-03-01까지이며, 기한이 지나면 소멸됩니다. "
            + "연차 신청 시 포상휴가가 먼저 차감됩니다. 자세한 사항은 인사담당자에게 문의하세요.";

    // 사용자가 정해 준 문장 그대로여야 한다(알림 내용에도 같은 문장을 쓴다)
    @Test
    void 안내_문구는_일수와_사용_기한을_넣은_정해진_문장이다() {
        // when & then: 2일, 기한 2027-03-01 이면 요청 문장 그대로. 반일 단위 일수도 그대로 들어간다
        assertThat(AwardMailTemplates.notice("2일", 기한)).isEqualTo(안내);
        assertThat(AwardMailTemplates.notice("0.5일", 기한)).startsWith("포상휴가 0.5일이 지급되었습니다.");
    }

    // 지급·승인·자동 승인 메일 모두 둘째 문장이 안내 문구이고, 표에도 사용 기한 줄이 있다(받는 사람이 어느 길로 받든 같은 안내)
    @Test
    void 지급_승인_자동_승인_메일_모두_안내_문구와_사용_기한을_담는다() {
        // when: 세 가지 메일을 만든다
        var 지급 = AwardMailTemplates.granted(정보, "http://x", "이인사 (인사관리자)", 기한).content();
        var 승인 = AwardMailTemplates.approved(정보, "http://x", "이인사 (인사관리자)", 기한).content();
        var 자동 = AwardMailTemplates.autoApproved(정보, "http://x", 기한).content();

        // then: 둘째 문장은 안내 문구, 표에 "사용 기한 2027-03-01"
        for (var content : java.util.List.of(지급, 승인, 자동)) {
            assertThat(content.intro().get(1)).isEqualTo(안내);
            assertThat(content.rows()).contains(Row.of("사용 기한", "2027-03-01"));
        }
    }
}
