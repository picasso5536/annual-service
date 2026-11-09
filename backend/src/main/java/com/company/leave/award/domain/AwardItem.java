package com.company.leave.award.domain;

import com.company.leave.common.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 일반 포상 항목(관리자 정의): 이름 | 설명 | 일수. 예: "프로젝트 완성" | "OO 프로젝트 마감으로 야근이 많아 지급" | 2일.
 * 직원은 이 항목을 골라 신청하고, 인사관리자는 이 항목으로 지급한다. 장기근속 포상(ServiceAwardRule)과는 따로다.
 */
@Entity
@Table(name = "award_items")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AwardItem extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(length = 500)
    private String description;

    /** 더해 줄 일수(0.5일 단위 0.5~30) */
    @Column(nullable = false)
    private BigDecimal days;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public AwardItem(String name, String description, BigDecimal days, int sortOrder) {
        update(name, description, days, sortOrder);
    }

    public void update(String name, String description, BigDecimal days, int sortOrder) {
        this.name = name;
        this.description = description;
        this.days = days;
        this.sortOrder = sortOrder;
    }
}
