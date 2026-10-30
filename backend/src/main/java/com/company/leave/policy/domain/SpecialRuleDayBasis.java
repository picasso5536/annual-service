package com.company.leave.policy.domain;

/**
 * 경조사·공가 규정의 일수를 세는 기준. 규정마다 정한다(기존 규정은 근무일 기준).
 * <ul>
 *   <li>WORKDAYS: 근무일 기준. 기간의 주말·공휴일은 세지 않는다(금~화 = 3일)</li>
 *   <li>CALENDAR_DAYS: 달력일 기준. 기간의 주말·공휴일도 센다(금~화 = 5일)</li>
 * </ul>
 */
public enum SpecialRuleDayBasis {
    WORKDAYS("근무일", "근무일 기준(주말·공휴일 제외)"),
    CALENDAR_DAYS("달력일", "달력일 기준(주말·공휴일 포함)");

    private final String shortLabel;
    private final String label;

    SpecialRuleDayBasis(String shortLabel, String label) {
        this.shortLabel = shortLabel;
        this.label = label;
    }

    /** "근무일" / "달력일" */
    public String shortLabel() {
        return shortLabel;
    }

    /** "근무일 기준(주말·공휴일 제외)" / "달력일 기준(주말·공휴일 포함)": 화면 안내와 같은 문구 */
    public String label() {
        return label;
    }
}
