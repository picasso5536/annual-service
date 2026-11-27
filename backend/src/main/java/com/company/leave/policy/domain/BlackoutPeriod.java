package com.company.leave.policy.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 연차 사용 금지(블랙아웃) 기간. 이 기간과 겹치는 신청은 차단된다.
 */
@Entity
@Table(name = "blackout_periods")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BlackoutPeriod {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(nullable = false, length = 100)
    private String name;

    public BlackoutPeriod(LocalDate startDate, LocalDate endDate, String name) {
        this.startDate = startDate;
        this.endDate = endDate;
        this.name = trimmed(name);
    }

    public void update(LocalDate startDate, LocalDate endDate, String name) {
        this.startDate = startDate;
        this.endDate = endDate;
        this.name = trimmed(name);
    }

    /** 이름 앞뒤 공백은 저장하지 않는다: "결산"을 "결산 "으로 저장해도 바뀐 것으로 보아 전 직원에게 변경 안내가 나갔다(2026-11-27 최종 점검 R5) */
    private static String trimmed(String name) {
        return name == null ? null : name.strip();
    }
}
