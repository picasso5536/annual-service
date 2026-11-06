package com.company.leave.calendar.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 일정의 참석 대상 하나: 팀(부서) 또는 사용자(V24). 팀이면 그 팀과 하위 팀 소속 재직자가 대상이다.
 * 참석 대상이 앱 알림을 받고, 안내 메일 받는 사람의 기본값이 된다. 캘린더에 보이는 범위는 일정 범위(전사·부서)로 따로 정한다.
 */
@Entity
@Table(name = "calendar_event_attendees")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CalendarEventAttendee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "employee_id")
    private Long employeeId;

    private CalendarEventAttendee(Long eventId, Long departmentId, Long employeeId) {
        this.eventId = eventId;
        this.departmentId = departmentId;
        this.employeeId = employeeId;
    }

    public static CalendarEventAttendee department(Long eventId, Long departmentId) {
        return new CalendarEventAttendee(eventId, departmentId, null);
    }

    public static CalendarEventAttendee employee(Long eventId, Long employeeId) {
        return new CalendarEventAttendee(eventId, null, employeeId);
    }
}
