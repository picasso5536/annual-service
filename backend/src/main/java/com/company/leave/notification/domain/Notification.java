package com.company.leave.notification.domain;

import com.company.leave.common.crypto.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "notifications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(nullable = false, length = 30)
    private String type;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private String title;

    static final int MAX_MESSAGE = 500;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String message;

    @Column(length = 200)
    private String link;

    @Column(name = "is_read", nullable = false)
    private boolean read = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public Notification(Long employeeId, String type, String title, String message, String link) {
        this.employeeId = employeeId;
        this.type = type;
        this.title = title;
        // 안내 문구에 사유·이름·날짜가 붙어 칸(500자)을 넘으면 저장이 실패해 결재·취소까지 되돌아갔다(오류 분석 M1). 넘치면 자른다
        this.message = message != null && message.length() > MAX_MESSAGE
                ? message.substring(0, MAX_MESSAGE - 1) + "…" : message;
        this.link = link;
    }

    public void markRead() {
        this.read = true;
    }
}
