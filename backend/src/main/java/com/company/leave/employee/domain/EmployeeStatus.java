package com.company.leave.employee.domain;

/**
 * 재직 상태. 퇴사 처리로 RESIGNED, 재입사 처리로 ACTIVE 가 되는 것뿐이다.
 * 휴직은 이 상태가 아니라 기간 기록(leave_of_absence, V38)이다: 재직 중 확정된 휴직 기간 안이면 휴직 중
 * ({@code AbsenceStatusLookup}, docs/decisions/2026-11-17-leave-of-absence.md 결정 1).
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
