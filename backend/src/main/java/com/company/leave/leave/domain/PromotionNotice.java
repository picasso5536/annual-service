package com.company.leave.leave.domain;

import com.company.leave.common.crypto.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 연차 사용 촉진 안내 발송 이력 한 건. 사용 기한 전에 남은 연차를 알린 통보 증빙.
 */
@Entity
@Table(name = "promotion_notices")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PromotionNotice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    /** 연차 기간(그 해에 시작한 기간). */
    @Column(name = "balance_year", nullable = false)
    private int balanceYear;

    /** 사용 기한. */
    @Column(name = "period_end", nullable = false)
    private LocalDate periodEnd;

    /** 보낼 때 남은 연차. */
    @Column(name = "remaining_days", nullable = false)
    private BigDecimal remainingDays;

    /** 보낼 때 사용 기한까지 남은 날(D-day). */
    @Column(name = "days_left", nullable = false)
    private int daysLeft;

    /** 메일을 보낸 주소. 없으면 앱 알림만 보냈다. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String email;

    /** 보낸 관리자. 자동 발송이면 null. */
    @Column(name = "sent_by")
    private Long sentBy;

    /** 자동 발송이면 그때의 발송 시기(사용 기한 N개월 전), 수동 발송이면 null. */
    @Column(name = "auto_months")
    private Integer autoMonths;

    @Column(name = "sent_at", nullable = false, updatable = false)
    private Instant sentAt = Instant.now();

    public PromotionNotice(Long employeeId, int balanceYear, LocalDate periodEnd, BigDecimal remainingDays,
                           int daysLeft, String email, Long sentBy, Integer autoMonths) {
        this.employeeId = employeeId;
        this.balanceYear = balanceYear;
        this.periodEnd = periodEnd;
        this.remainingDays = remainingDays;
        this.daysLeft = daysLeft;
        this.email = email;
        this.sentBy = sentBy;
        this.autoMonths = autoMonths;
    }
}
