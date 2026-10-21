package com.company.leave.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 알림 문구 길이. 사유·이름·날짜가 붙어 칸(500자)을 넘으면 저장이 실패해 결재·취소까지 되돌아갔다(오류 분석 M1).
 * 사유는 이제 200자로 막지만, 예전에 저장된 긴 사유로도 처리가 막히지 않게 알림 문구는 저장 직전에 자른다(BUG-M1).
 */
@DisplayName("알림 문구 길이")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NotificationTest {

    // 칸보다 긴 문구 때문에 반려·취소 자체가 실패하던 문제(BUG-M1)를 막는다. 잘린 것을 알 수 있게 끝에 …를 붙이고 그것까지 500자 안이어야 한다
    @Test
    void 문구가_500자를_넘으면_500자로_자르고_끝에_말줄임표를_붙인다() {
        // when: 600자 문구로 알림을 만든다
        Notification n = new Notification(1L, "LEAVE_REJECTED", "휴가 반려", "가".repeat(600), "/my-leaves");

        // then: 500자이고 …로 끝난다
        assertThat(n.getMessage()).hasSize(500).endsWith("…");
    }

    // 경계: 정확히 500자는 자르지 않는다. 문구 없는 알림(null)도 오류 없이 그대로 둔다
    @Test
    void 문구가_500자까지면_그대로_둔다() {
        // given: 정확히 500자 문구
        String message = "가".repeat(500);

        // when & then: 500자는 그대로, null 은 null
        assertThat(new Notification(1L, "INFO", "제목", message, null).getMessage()).isEqualTo(message);
        assertThat(new Notification(1L, "INFO", "제목", null, null).getMessage()).isNull();
    }
}
