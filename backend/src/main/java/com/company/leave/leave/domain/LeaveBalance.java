package com.company.leave.leave.domain;

import com.company.leave.common.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.Getter;

/**
 * 사용자의 연도별 연차 잔액.
 * remaining = granted + awarded + carried_over - used - expired
 */
@Entity
@Table(name = "leave_balances")
@Getter
public class LeaveBalance extends BaseTimeEntity {

    /** 일수 칸(NUMERIC(6,3))에 담을 수 있는 가장 큰 값. 넘으면 DB 가 저장을 거부한다(2026-10-28 보안 점검 M3). */
    public static final BigDecimal MAX_DAYS = new BigDecimal("999.999");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(nullable = false)
    private int year;

    @Column(nullable = false)
    private BigDecimal granted = BigDecimal.ZERO;

    /**
     * 이 기간에 더한 일반 포상 일수(승인·지급 − 회수, V25). 부여(granted)와 따로 둔다: 매일 연차 부여가 granted 를
     * 다시 계산해 덮어쓴다. 기간이 끝나면 남은 연차와 함께 소멸한다.
     */
    @Column(nullable = false)
    private BigDecimal awarded = BigDecimal.ZERO;

    /**
     * used 중 포상(awarded)에서 나간 일수(V31). 휴가를 쓰면 남은 포상부터 차감하고, 취소로 돌려줄 때도 포상부터 돌려준다
     * (2026-10-27 사용자 요청). 잔여 계산에는 쓰지 않는다: 포상과 부여 연차는 같은 날 함께 소멸해 합계는 같다.
     */
    @Column(name = "award_used", nullable = false)
    private BigDecimal awardUsed = BigDecimal.ZERO;

    @Column(nullable = false)
    private BigDecimal used = BigDecimal.ZERO;

    @Column(name = "carried_over", nullable = false)
    private BigDecimal carriedOver = BigDecimal.ZERO;

    @Column(nullable = false)
    private BigDecimal expired = BigDecimal.ZERO;

    /** 낙관적 락: 동시 승인/차감 시 갱신 유실(lost update) 방지. */
    @Getter(AccessLevel.NONE)
    @Version
    @Column(nullable = false)
    private long version;

    protected LeaveBalance() {
    }

    public LeaveBalance(Long employeeId, int year) {
        this.employeeId = employeeId;
        this.year = year;
    }

    public BigDecimal remaining() {
        return granted.add(awarded).add(carriedOver).subtract(used).subtract(expired);
    }

    /** 쓸 수 있던 연차 = 부여 + 포상 + carriedOver(당겨쓴 연차 차감, 0 이하). 사용률의 분모. */
    public BigDecimal usable() {
        return granted.add(awarded).add(carriedOver);
    }

    /** 일반 포상을 더한다(승인·지급). */
    public void addAwarded(BigDecimal days) {
        this.awarded = this.awarded.add(days);
    }

    /**
     * 일반 포상을 뺀다(회수). 이미 써서 모자라면 잔여가 마이너스가 된다(2026-10-23 사용자 결정: 그대로 허용).
     * 회수로 줄어든 포상보다 많이 쓴 몫은 부여 연차에서 쓴 것이 된다.
     */
    public void revokeAwarded(BigDecimal days) {
        this.awarded = this.awarded.subtract(days);
        this.awardUsed = this.awardUsed.min(this.awarded.max(BigDecimal.ZERO));
    }

    /** 아직 쓰지 않은 포상 일수 */
    public BigDecimal awardLeft() {
        return awarded.subtract(awardUsed).max(BigDecimal.ZERO);
    }

    /** 부여 일수를 설정(재계산 시 덮어씀). */
    public void setGranted(BigDecimal granted) {
        this.granted = granted;
    }

    /** 사용분을 더한다. 남은 포상이 있으면 그만큼은 포상에서 먼저 나간다. */
    public void addUsed(BigDecimal days) {
        this.awardUsed = this.awardUsed.add(days.min(awardLeft()).max(BigDecimal.ZERO));
        this.used = this.used.add(days);
    }

    /** 사용분을 돌려준다(취소·공휴일 재계산). 포상에서 쓴 몫부터 돌려준다. */
    public void restoreUsed(BigDecimal days) {
        BigDecimal back = days.min(this.used).max(BigDecimal.ZERO);
        this.awardUsed = this.awardUsed.subtract(back.min(this.awardUsed));
        this.used = this.used.subtract(days);
        if (this.used.signum() < 0) {
            this.used = BigDecimal.ZERO;
        }
    }

    public void setCarriedOver(BigDecimal carriedOver) {
        this.carriedOver = carriedOver;
    }

    /** 기간이 끝나 남은 연차 중 days 만큼 소멸(결재 대기 몫을 뺀 나머지). */
    public void expire(BigDecimal days) {
        this.expired = this.expired.add(days);
    }

    /** 기간 정리 때 소멸시킨 연차 중 days 만큼 되살림(정리된 지난 기간 날짜의 휴가를 늦게 등록할 때). */
    public void reclaimExpired(BigDecimal days) {
        this.expired = this.expired.subtract(days);
    }

    /** 남은 연차 전부 소멸(오래된 기간 정리). */
    public void expireRemaining() {
        expire(remaining());
    }

    /** 남은 연차 소멸(예전 규칙의 병가 등 연차 소진 후 쓰는 종류 승인 시. 2026-10-27 부터는 소멸시키지 않고 예전 기록·테스트만 쓴다). */
    public void forfeit(BigDecimal days) {
        this.expired = this.expired.add(days);
    }

    /** 소멸 되돌림(소멸을 일으킨 병가 등이 취소될 때). */
    public void restoreForfeit(BigDecimal days) {
        this.expired = this.expired.subtract(days);
        if (this.expired.signum() < 0) {
            this.expired = BigDecimal.ZERO;
        }
    }
}
