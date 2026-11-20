package com.company.leave.absence.domain;

/** 휴직 종류의 최대 기간 단위 */
public enum AbsenceMaxUnit {
    DAYS("일", 3650),
    MONTHS("개월", 120);

    private final String label;
    /**
     * 이 단위로 정할 수 있는 최대 숫자(10년, 2026-11-20 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안).
     * 개월 120 은 한 건 절대 상한({@code LeaveOfAbsenceService.MAX_SPAN_YEARS})과 같고, 일 3650 은 윤일 때문에 그보다
     * 조금 짧다. DB 제약 {@code chk_absence_types_max_amount}(V38)도 1~3650 이다.
     */
    private final int limit;

    AbsenceMaxUnit(String label, int limit) {
        this.label = label;
        this.limit = limit;
    }

    public String label() {
        return label;
    }

    public int limit() {
        return limit;
    }
}
