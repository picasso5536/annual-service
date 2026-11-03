package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.mail.MailLayout.Row;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연차 사용 촉진 메일: 제목, 첫 문장(결재 대기 유무), 소멸 문구, 발송자 줄, 표 순서·굵은 줄, D-day, 바로가기.
 * 사용 기한이 다가오는 직원에게 남은 연차와 기한, 기한이 지나면 소멸된다는 것을 알리는 메일이다(근로기준법 촉진 시기).
 * 근거: docs/policy/policy-overview.md 9장(연차 사용 촉진)·3장(소멸).
 */
@DisplayName("연차 사용 촉진 메일 문구")
class PromotionMailTemplatesTest {

    private static final LocalDate DEADLINE = LocalDate.of(2026, 11, 30);

    // 메일 목록에서 열어 보지 않아도 남은 연차와 기한이 보이게 제목에 넣는다
    @Test
    @DisplayName("제목에 남은 연차와 사용 기한을 넣는다")
    void subjectHasRemainingDaysAndDeadline() {
        // when: 남은 11일, 기한 2026-11-30 촉진 메일을 만든다
        PromotionMailTemplates.Mail mail = mail("0", "김인사 (인사관리자)");

        // then: 제목에 남은 연차·기한, 본문 제목은 "연차 사용 촉진 안내"
        assertThat(mail.subject()).isEqualTo("[연차관리] 연차 사용 촉진 안내 - 남은 연차 11일 (사용 기한 2026-11-30)");
        assertThat(mail.content().title()).isEqualTo("연차 사용 촉진 안내");
    }

    // 이미 신청해 결재 대기 중인 휴가가 있으면 "아직 안 썼다"는 안내만으로는 억울하다. 대기 일수를 함께 보여 준다. 시간차 때문에 소수 셋째 자리까지 나올 수 있다
    @Test
    @DisplayName("결재 대기가 있으면 첫 문장에 대기 일수를 덧붙인다")
    void firstSentenceAddsPendingDays() {
        // when & then: 대기 2.125일이면 괄호로 덧붙이고, 0이면 붙이지 않는다
        assertThat(mail("2.125", null).content().intro().get(0))
                .isEqualTo("홍길동님, 사용하지 않은 연차가 11일 남아 있습니다. (결재 대기 중인 휴가 2.125일)");
        assertThat(mail("0", null).content().intro().get(0))
                .isEqualTo("홍길동님, 사용하지 않은 연차가 11일 남아 있습니다.");
    }

    // 남은 연차는 다음 기간으로 넘어가지 않고 소멸한다(정책 3장). 촉진 메일의 핵심 안내다
    @Test
    @DisplayName("사용 기한이 지나면 남은 연차는 소멸된다고 안내한다")
    void statesRemainingLeaveExpiresAfterDeadline() {
        // when & then: 두 번째 문장은 기한과 소멸 안내
        assertThat(mail("0", null).content().intro().get(1))
                .isEqualTo("사용 기한(2026-11-30)이 지나면 남은 연차는 소멸됩니다. 사용 계획을 세워 휴가를 신청해 주세요.");
    }

    // 수동 발송은 보낸 관리자, 자동 발송은 몇 개월 전 안내인지가 발송자 줄로 남는다. 발송자를 모르면 빈 줄을 만들지 않는다
    @Test
    @DisplayName("발송자가 있으면 머리줄에 넣고 없으면 넣지 않는다")
    void headerLineIncludesSenderOnlyWhenPresent() {
        // when & then: 발송자가 있으면 머리 칸에 "발송자" 한 줄, 없으면 머리 칸이 비어 있다
        assertThat(mail("0", "자동 발송 (사용 기한 2개월 전 안내)").content().head())
                .containsExactly(Row.of("발송자", "자동 발송 (사용 기한 2개월 전 안내)"));
        assertThat(mail("0", null).content().head()).isEmpty();
    }

    // 표의 순서와 값 모양(일수 "일", 기한 뒤 남은 기간·D-day)을 고정해 둔다. 가장 중요한 두 줄은 굵게
    @Test
    @DisplayName("표는 정해진 순서이고 남은 연차와 사용 기한을 굵게 표시한다")
    void tableHasFixedOrderAndBoldsRemainingAndDeadline() {
        // when: 결재 대기 2.125일인 촉진 메일의 표를 만든다
        MailLayout.Content content = mail("2.125", null).content();

        // then: 여덟 줄이 정해진 순서, 굵은 줄은 남은 연차·사용 기한, 값은 아래와 같다
        assertThat(content.rows()).extracting(Row::label).containsExactly(
                "이름", "소속", "연차 사용 기간", "부여 연차", "사용 연차", "결재 대기", "남은 연차", "사용 기한");
        assertThat(content.rows()).filteredOn(Row::strong).extracting(Row::label)
                .containsExactly("남은 연차", "사용 기한");
        assertThat(content.rows()).extracting(Row::value).containsExactly(
                "홍길동", "개발팀", "2025-12-01 ~ 2026-11-30", "15일", "4일", "2.125일", "11일",
                "2026-11-30 (1개월 28일 남음, D-59)");
    }

    // 부서가 없는 직원(관리 계정 등)도 촉진 대상이 될 수 있다. "null"이 보이거나 오류가 나면 안 된다
    @Test
    @DisplayName("소속이 없으면 하이픈으로 표시한다")
    void showsHyphenWithoutDepartment() {
        // given: 소속이 null 인 촉진 대상
        PromotionMailTemplates.Notice n = new PromotionMailTemplates.Notice("홍길동", null, LocalDate.of(2025, 12, 1),
                DEADLINE, new BigDecimal("15"), new BigDecimal("4"), new BigDecimal("11"), BigDecimal.ZERO, "1개월 28일", 59);

        // when & then: 표의 소속 칸은 "-"
        assertThat(PromotionMailTemplates.promotion(n, null, "http://localhost:5173").content().rows())
                .contains(Row.of("소속", "-"));
    }

    // 남은 날이 0일 때 "D-0" 대신 흔히 쓰는 "D-day"로 쓴다
    @Test
    @DisplayName("사용 기한 당일은 D day 로 표시한다")
    void showsDDayOnDeadline() {
        // when & then: 0일은 "D-day", 59일은 "D-59"
        assertThat(PromotionMailTemplates.dDay(0)).isEqualTo("D-day");
        assertThat(PromotionMailTemplates.dDay(59)).isEqualTo("D-59");
    }

    // 메일을 받은 직원이 바로 휴가를 신청·확인할 수 있게 내 휴가 화면으로 보낸다
    @Test
    @DisplayName("바로가기는 내 휴가 화면이다")
    void linkGoesToMyLeavePage() {
        // when: 촉진 메일을 만든다
        MailLayout.Content content = mail("0", null).content();

        // then: 링크 이름은 "내 휴가 확인하기", 주소는 /my-leaves
        assertThat(content.linkLabel()).isEqualTo("내 휴가 확인하기");
        assertThat(content.linkUrl()).isEqualTo("http://localhost:5173/my-leaves");
    }

    // 홍길동(개발팀), 2025-12-01 ~ 2026-11-30 기간, 부여 15·사용 4·남은 11일, 기한까지 1개월 28일(D-59)인 촉진 메일(결재 대기·발송자 지정)
    private static PromotionMailTemplates.Mail mail(String pending, String sender) {
        PromotionMailTemplates.Notice n = new PromotionMailTemplates.Notice("홍길동", "개발팀", LocalDate.of(2025, 12, 1),
                DEADLINE, new BigDecimal("15"), new BigDecimal("4"), new BigDecimal("11"), new BigDecimal(pending),
                "1개월 28일", 59);
        return PromotionMailTemplates.promotion(n, sender, "http://localhost:5173");
    }
}
