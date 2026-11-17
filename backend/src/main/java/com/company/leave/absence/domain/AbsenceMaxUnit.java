package com.company.leave.absence.domain;

/** 휴직 종류의 최대 기간 단위 */
public enum AbsenceMaxUnit {
    DAYS("일", 3650),
    MONTHS("개월", 120);

    private final String label;
    /** 이 단위로 정할 수 있는 최대 숫자(10년) */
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
