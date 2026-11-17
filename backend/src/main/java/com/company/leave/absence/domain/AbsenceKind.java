package com.company.leave.absence.domain;

/** 휴직 기록의 시작 방식: 사원 신청(결재 대기에서 시작) / 인사관리자 강제 등록(처음부터 승인) */
public enum AbsenceKind {
    REQUEST("신청"),
    REGISTER("강제 등록");

    private final String label;

    AbsenceKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
