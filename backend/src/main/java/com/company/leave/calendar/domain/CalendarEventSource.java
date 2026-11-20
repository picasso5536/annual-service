package com.company.leave.calendar.domain;

public enum CalendarEventSource {
    /** 승인된 휴가에서 자동 생성 */
    LEAVE_REQUEST,
    /** 관리자/팀장이 직접 등록 */
    ADMIN_EVENT,
    /** 공휴일 */
    HOLIDAY,
    /**
     * 확정(승인)된 휴직(2026-11-20 사용자 요청). 일정 표에 저장하지 않고 조회할 때 휴직 기록에서 바로 만든다
     * ({@code CalendarService#getEvents}). 갱신 시작일·종료일 표시처럼 시작일·종료일에 하루짜리 표시(기간 막대로 긋지 않는다)
     */
    ABSENCE
}
