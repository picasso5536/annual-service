package com.company.leave.position;

import com.company.leave.common.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 직급(V32): 인사관리자가 시스템 설정에서 만들고, 사용자 관리에서 사용자에게 하나를 부여한다(2026-10-27 사용자 결정).
 * 이름은 겹치지 않고, 쓰는 사용자가 있으면 지울 수 없다(이름 바꾸기는 그 사람들에게 바로 반영).
 */
@Entity
@Table(name = "positions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Position extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50, unique = true)
    private String name;

    /** 목록 순서(작을수록 위) */
    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    public Position(String name, int sortOrder) {
        this.name = name;
        this.sortOrder = sortOrder;
    }

    public void rename(String name) {
        this.name = name;
    }

    public void moveTo(int sortOrder) {
        this.sortOrder = sortOrder;
    }
}
