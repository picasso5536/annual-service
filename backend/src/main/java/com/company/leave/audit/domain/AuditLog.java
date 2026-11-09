package com.company.leave.audit.domain;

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
@Table(name = "audit_logs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuditLog {

    /**
     * 원문 길이 상한. 저장 전에 AuditService 가 이 길이에 맞춰 자른다. actor_name·detail 은 암호문이 길어 칸이 TEXT 지만(V33)
     * 원문은 예전 칸 길이(V1__baseline)대로 자른다
     */
    public static final int ACTOR_NAME_LENGTH = 100;
    public static final int ACTION_LENGTH = 60;
    public static final int ENTITY_TYPE_LENGTH = 60;
    public static final int ENTITY_ID_LENGTH = 60;
    public static final int DETAIL_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_id")
    private Long actorId;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "actor_name", columnDefinition = "text")
    private String actorName;

    @Column(nullable = false, length = ACTION_LENGTH)
    private String action;

    @Column(name = "entity_type", length = ENTITY_TYPE_LENGTH)
    private String entityType;

    @Column(name = "entity_id", length = ENTITY_ID_LENGTH)
    private String entityId;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String detail;

    @Column(nullable = false)
    private boolean success = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public AuditLog(Long actorId, String actorName, String action,
                    String entityType, String entityId, String detail, boolean success) {
        this.actorId = actorId;
        this.actorName = actorName;
        this.action = action;
        this.entityType = entityType;
        this.entityId = entityId;
        this.detail = detail;
        this.success = success;
    }
}
