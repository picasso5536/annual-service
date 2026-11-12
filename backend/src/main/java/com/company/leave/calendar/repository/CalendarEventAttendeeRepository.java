package com.company.leave.calendar.repository;

import com.company.leave.calendar.domain.CalendarEventAttendee;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CalendarEventAttendeeRepository extends JpaRepository<CalendarEventAttendee, Long> {

    List<CalendarEventAttendee> findByEventIdOrderByIdAsc(Long eventId);

    /** 캘린더 한 화면(기간)의 일정들의 참석 대상을 한 번에 읽는다(보이는지·"개인"·"부서" 탭 판단) */
    List<CalendarEventAttendee> findByEventIdIn(Collection<Long> eventIds);

    /** 이 부서가 참석 팀인 줄. 부서를 지울 때 참석 대상이 이 부서뿐인 일정을 찾는 데 쓴다 */
    List<CalendarEventAttendee> findByDepartmentId(Long departmentId);

    /** 참석 대상을 바꿀 때 지금 것을 지운다(일정이 지워지면 DB 가 함께 지운다). */
    @Modifying
    @Query("delete from CalendarEventAttendee a where a.eventId = :eventId")
    void deleteByEventId(@Param("eventId") Long eventId);
}
