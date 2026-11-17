package com.company.leave.employee.domain;

/**
 * 재직 상태. 퇴사 처리로 RESIGNED, 재입사 처리로 ACTIVE 가 되는 것뿐이다.
 * 휴직 상태는 두지 않는다(2026-11-12 사용자 결정: 휴직 기능이 없고, 회사 답은 "휴직은 있으면 퇴직처럼").
 */
public enum EmployeeStatus {
    /** 재직 */
    ACTIVE("재직"),
    /** 퇴사 */
    RESIGNED("퇴사");

    private final String label;

    EmployeeStatus(String label) {
        this.label = label;
    }

    /** 화면 표시 이름(목록 검색에도 쓴다). */
    public String label() {
        return label;
    }
}
