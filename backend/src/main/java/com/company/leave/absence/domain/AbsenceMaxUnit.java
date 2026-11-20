package com.company.leave.absence.domain;

/** 휴직 종류의 최대 기간 단위 */
public enum AbsenceMaxUnit {
    DAYS("일", 36500),
    MONTHS("개월", 1200);

    private final String label;
    /**
     * 이 단위로 정할 수 있는 최대 숫자(100년, 2026-11-20 사용자 결정. 그 전에는 10년). 개월 1200 은 한 건 절대 상한
     * ({@code LeaveOfAbsenceService.MAX_SPAN_YEARS})과 같고, 일 36500 은 윤일 때문에 그보다 조금 짧다. DB 제약
     * {@code chk_absence_types_max_amount}(V39)도 1~36500 이다.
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
