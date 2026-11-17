package com.company.leave.absence.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * 휴직 상태(V38). 결재 대기 → 승인·반려·철회(사원이 대기 중에), 승인 → 취소(인사관리자).
 * 한 사람의 결재 대기·승인 휴직끼리는 겹칠 수 없다({@link #ACTIVE}).
 */
public enum AbsenceStatus {
    PENDING("결재 대기"),
    APPROVED("승인"),
    REJECTED("반려"),
    WITHDRAWN("철회"),
    CANCELLED("취소");

    /** 겹침을 세는 상태: 결재 대기와 승인(확정). 반려·철회·취소는 없던 일로 본다 */
    public static final Set<AbsenceStatus> ACTIVE = EnumSet.of(PENDING, APPROVED);

    private final String label;

    AbsenceStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
