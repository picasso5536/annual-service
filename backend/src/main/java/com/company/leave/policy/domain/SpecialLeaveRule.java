package com.company.leave.policy.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 경조사·공가처럼 "연차와 무관" 휴가 종류에 붙는 사유별 규정(사유별 부여 일수). 어느 종류의 규정인지는 {@link #leaveTypeCode}.
 * 예) 경조사: 본인 결혼 5일, 배우자 출산 10일, 부모상 5일. 공가: 예비군 1일.
 */
@Entity
@Table(name = "special_leave_rules")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SpecialLeaveRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(nullable = false)
    private BigDecimal days;

    /** 연결되는 휴가 종류 코드 (예: CONDOLENCE) */
    @Column(name = "leave_type_code", length = 40)
    private String leaveTypeCode;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    /** 연간 사용 횟수(달력 연도, 휴가 시작일 기준). null 이면 제한 없음. 예: 생일 반차 1회 */
    @Column(name = "annual_limit")
    private Integer annualLimit;

    /** 규정 일수를 세는 기준(근무일·달력일). 기본은 근무일 기준 */
    @Enumerated(EnumType.STRING)
    @Column(name = "day_basis", nullable = false, length = 20)
    private SpecialRuleDayBasis dayBasis = SpecialRuleDayBasis.WORKDAYS;

    public SpecialLeaveRule(String name, BigDecimal days, String leaveTypeCode, int sortOrder) {
        this(name, days, leaveTypeCode, sortOrder, null);
    }

    public SpecialLeaveRule(String name, BigDecimal days, String leaveTypeCode, int sortOrder, Integer annualLimit) {
        this(name, days, leaveTypeCode, sortOrder, annualLimit, SpecialRuleDayBasis.WORKDAYS);
    }

    /** @param dayBasis null 이면 근무일 기준 */
    public SpecialLeaveRule(String name, BigDecimal days, String leaveTypeCode, int sortOrder, Integer annualLimit,
                            SpecialRuleDayBasis dayBasis) {
        this.name = name;
        this.days = days;
        this.leaveTypeCode = leaveTypeCode;
        this.sortOrder = sortOrder;
        this.annualLimit = annualLimit;
        this.dayBasis = dayBasis != null ? dayBasis : SpecialRuleDayBasis.WORKDAYS;
    }

    /** @param dayBasis null 이면 지금 기준 그대로 */
    public void update(String name, BigDecimal days, String leaveTypeCode, int sortOrder, Integer annualLimit,
                       SpecialRuleDayBasis dayBasis) {
        this.name = name;
        this.days = days;
        this.leaveTypeCode = leaveTypeCode;
        this.sortOrder = sortOrder;
        this.annualLimit = annualLimit;
        if (dayBasis != null) {
            this.dayBasis = dayBasis;
        }
    }

    /** 달력일 기준(주말·공휴일도 센다) 규정인지 */
    public boolean isCalendarDays() {
        return dayBasis == SpecialRuleDayBasis.CALENDAR_DAYS;
    }
}
