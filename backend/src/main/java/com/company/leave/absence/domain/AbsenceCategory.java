package com.company.leave.absence.domain;

/** 휴직 구분: 법에서 정한 휴직(육아휴직·업무상 재해·가족돌봄) / 회사와 약정한 휴직(개인 질병·개인 사정 등) */
public enum AbsenceCategory {
    STATUTORY("법정"),
    CONTRACTUAL("약정");

    private final String label;

    AbsenceCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
