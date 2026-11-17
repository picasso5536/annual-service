package com.company.leave.auth.password.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 비밀번호 재설정 1회용 토큰. 원문은 메일로만 나가고 DB 에는 SHA-256 hex 만 저장한다. */
@Entity
@Table(name = "password_reset_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PasswordResetToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Getter(AccessLevel.NONE)
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public PasswordResetToken(Long employeeId, String tokenHash, Instant createdAt, Instant expiresAt) {
        this.employeeId = employeeId;
        this.tokenHash = tokenHash;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public boolean isUsable(Instant now) {
        return usedAt == null && now.isBefore(expiresAt);
    }

    /**
     * 매일 정리 작업이 지우는 토큰인지: 이미 썼거나 만료 시각이 지났다. 실제 삭제는 같은 조건의 DELETE 문
     * ({@code PasswordResetTokenRepository#deleteUsedOrExpired})이 한다. 만료 시각과 같은 순간은 쓸 수 없지만
     * (isUsable false) 아직 지우지 않고 다음 날 지운다.
     */
    public boolean isDisposable(Instant now) {
        return usedAt != null || expiresAt.isBefore(now);
    }
}
