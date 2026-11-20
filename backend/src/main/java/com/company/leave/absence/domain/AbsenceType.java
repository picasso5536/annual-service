package com.company.leave.absence.domain;

import com.company.leave.common.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 휴직 종류(V38, 2026-11-17 결정): 이름 | 구분(법정·약정) | 연차 계산(출근 인정·비율 차감) | 최대 기간 | 사유 필수.
 * 인사관리자가 관리 › 휴직 종류(2026-11-19 시스템 설정에서 옮김)에서 관리한다. 휴직 기록은 신청 시점의 이름·구분·연차 계산을 따로 남기므로,
 * 종류를 바꾸거나 지워도 지난 기록과 계산은 바뀌지 않는다.
 */
@Entity
@Table(name = "absence_types")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AbsenceType extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60, unique = true)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private AbsenceCategory category;

    /** 연차 계산에서 출근 인정(true: 다음 연차가 줄지 않음) / 휴직한 근무일 비율만큼 다음 연차를 줄임(false) */
    @Column(name = "counts_as_attendance", nullable = false)
    private boolean countsAsAttendance;

    /** 한 번 신청할 수 있는 최대 기간의 숫자(일 1~3650, 개월 1~120). 단위와 함께 비면 한 번에 10년까지(2026-11-20 사용자 결정(점검 L1): 모두 10년) */
    @Column(name = "max_amount")
    private Integer maxAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "max_unit", length = 6)
    private AbsenceMaxUnit maxUnit;

    @Column(name = "reason_required", nullable = false)
    private boolean reasonRequired;

    /** 목록 순서(작을수록 위) */
    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public AbsenceType(String name, AbsenceCategory category, boolean countsAsAttendance, Integer maxAmount,
                       AbsenceMaxUnit maxUnit, boolean reasonRequired, int sortOrder) {
        update(name, category, countsAsAttendance, maxAmount, maxUnit, reasonRequired);
        this.sortOrder = sortOrder;
    }

    public void update(String name, AbsenceCategory category, boolean countsAsAttendance, Integer maxAmount,
                       AbsenceMaxUnit maxUnit, boolean reasonRequired) {
        this.name = name;
        this.category = category;
        this.countsAsAttendance = countsAsAttendance;
        this.maxAmount = maxAmount;
        this.maxUnit = maxUnit;
        this.reasonRequired = reasonRequired;
    }

    public void moveTo(int sortOrder) {
        this.sortOrder = sortOrder;
    }
}
