package com.company.leave.leave.accrual;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 휴직 때문에 달라지는 연차 지급 하나(미리보기, 휴직 결정 8).
 *
 * @param date       지급일: 연차는 그 기간의 기산일, 월차는 그 달 몫이 생기는 날
 * @param kind       연차(기산일 부여) / 월차(입사 1년 미만, 한 달 몫)
 * @param periodYear 그 지급이 들어가는 연차 기간({@link LeavePeriodCalculator#yearOf})
 * @param before     휴직을 반영하기 전 지급 일수(월차는 그 달 몫 0 또는 1, 연차는 장기근속 포상 포함)
 * @param after      휴직을 반영한 뒤 지급 일수
 */
public record AccrualChange(LocalDate date, Kind kind, int periodYear, BigDecimal before, BigDecimal after) {

    public enum Kind { ANNUAL, MONTHLY }

    /** after − before (줄면 음수) */
    public BigDecimal change() {
        return after.subtract(before);
    }
}
