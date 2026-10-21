package com.company.leave.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 알림 문구 길이. 사유·이름·날짜가 붙어 칸(500자)을 넘으면 저장이 실패해 결재·취소까지 되돌아갔다(오류 분석 M1).
 */
@DisplayName("알림 문구 길이")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class NotificationTest {

    @Test
    void 문구가_500자를_넘으면_500자로_자르고_끝에_말줄임표를_붙인다() {
        Notification n = new Notification(1L, "LEAVE_REJECTED", "휴가 반려", "가".repeat(600), "/my-leaves");

        assertThat(n.getMessage()).hasSize(500).endsWith("…");
    }

    @Test
    void 문구가_500자까지면_그대로_둔다() {
        String message = "가".repeat(500);

        assertThat(new Notification(1L, "INFO", "제목", message, null).getMessage()).isEqualTo(message);
        assertThat(new Notification(1L, "INFO", "제목", null, null).getMessage()).isNull();
    }
}
