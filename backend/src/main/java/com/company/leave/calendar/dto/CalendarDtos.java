package com.company.leave.calendar.dto;

import com.company.leave.common.validation.SingleLine;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.Valid;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.domain.CalendarEventScope;
import com.company.leave.calendar.domain.CalendarEventSource;
import com.company.leave.leave.dto.LeaveRequestDtos;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

public final class CalendarDtos {

    private CalendarDtos() {
    }

    /**
     * FullCalendar 이벤트 형식. allDay 이벤트의 end 는 배타적(다음 날)으로 내려준다.
     *
     * @param employeeId    휴가 일정이면 휴가를 낸 직원(캘린더 "개인" 탭에서 내 휴가를 고를 때 씀), 그 외 null
     * @param createdByName 등록 일정이면 등록한 사람 이름(마우스를 올리면 보인다, 2026-10-21 사용자 요청), 그 외·못 찾으면 null
     * @param attending      등록 일정이면 내가 참석 대상인지(캘린더 "개인" 탭), 그 외 false
     * @param attendeeDepartmentIds 등록 일정의 참석 대상 부서(팀 줄 + 사람의 소속 부서, 캘린더 "부서" 탭). 참석 대상이 없으면 빈 목록
     * @param startTime     등록 일정의 시작 시각(V30, 비우면 종일). 달력은 날짜 막대로 그리고 마우스를 올리면 보인다
     * @param endTime       등록 일정의 끝 시각
     */
    public record EventResponse(
            String id,
            String title,
            LocalDate start,
            LocalDate end,
            boolean allDay,
            CalendarEventScope scope,
            CalendarEventSource source,
            String colorHex,
            Long departmentId,
            Long employeeId,
            boolean editable,
            String createdByName,
            boolean attending,
            List<Long> attendeeDepartmentIds,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime startTime,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime endTime) {

        public static EventResponse fromEvent(CalendarEvent e, boolean editable) {
            return fromEvent(e, editable, null);
        }

        public static EventResponse fromEvent(CalendarEvent e, boolean editable, String createdByName) {
            return fromEvent(e, editable, createdByName, false, List.of());
        }

        public static EventResponse fromEvent(CalendarEvent e, boolean editable, String createdByName,
                                              boolean attending, List<Long> attendeeDepartmentIds) {
            return new EventResponse(
                    "E" + e.getId(),
                    e.getTitle(),
                    e.getStartDate(),
                    e.isAllDay() ? e.getEndDate().plusDays(1) : e.getEndDate(),
                    e.isAllDay(),
                    e.getScope(),
                    e.getSource(),
                    e.getColorHex(),
                    e.getDepartmentId(),
                    e.getEmployeeId(),
                    editable,
                    createdByName,
                    attending,
                    attendeeDepartmentIds,
                    e.getStartTime(),
                    e.getEndTime());
        }

        /** 휴가 종류(동료에게 숨긴 종류: 병가·경조사 등)를 가린 같은 일정. 제목은 "이름 - 휴가", 색은 중립 색. */
        public EventResponse withHiddenType(String hiddenTitle) {
            return new EventResponse(id, hiddenTitle, start, end, allDay, scope, source,
                    LeaveRequestDtos.HIDDEN_TYPE_COLOR, departmentId, employeeId, editable, createdByName,
                    attending, attendeeDepartmentIds, startTime, endTime);
        }

        /** 휴직 막대 색(회색 계열: 휴가 종류 색과 겹치지 않게) */
        public static final String ABSENCE_COLOR = "#64748b";

        /**
         * 휴직의 하루짜리 표시(시작일 또는 종료일, 고칠 수 없음). key 는 응답 id("A{휴직 id}-start" 등). 누구나 보는 휴가처럼
         * 범위는 회사 전체이고, 부서·개인 탭은 부서 id·직원 id 로 거른다
         */
        public static EventResponse absenceMark(String key, String title, LocalDate date, Long departmentId,
                                                Long employeeId) {
            return new EventResponse(
                    key,
                    title,
                    date,
                    date.plusDays(1),
                    true,
                    CalendarEventScope.COMPANY,
                    CalendarEventSource.ABSENCE,
                    ABSENCE_COLOR,
                    departmentId,
                    employeeId,
                    false,
                    null,
                    false,
                    List.of(),
                    null,
                    null);
        }

        public static EventResponse holiday(Long id, String name, LocalDate date) {
            return new EventResponse(
                    "H" + id,
                    name,
                    date,
                    date.plusDays(1),
                    true,
                    CalendarEventScope.COMPANY,
                    CalendarEventSource.HOLIDAY,
                    "#ef4444",
                    null,
                    null,
                    false,
                    null,
                    false,
                    List.of(),
                    null,
                    null);
        }
    }

    /**
     * 캘린더 날짜 상세(휴가·일정이 몰린 날 확인용).
     *
     * @param holidayName 공휴일이면 이름(여러 개면 ", " 로 연결), 아니면 null
     * @param leaves      그날에 걸친 휴가(부서·이름 순, 사유 없음)
     * @param events      관리자·팀장이 등록한 일정(휴가·공휴일 제외)
     */
    public record DayDetail(
            LocalDate date,
            String holidayName,
            List<LeaveRequestDtos.DayLeave> leaves,
            List<DayEvent> events) {
    }

    /** 날짜 상세의 등록 일정. end 는 포함(마지막 날). */
    /** @param createdByName 등록한 사람 이름(못 찾으면 null). startTime·endTime 은 비울 수 있다(종일, V30) */
    public record DayEvent(
            String id,
            String title,
            LocalDate start,
            LocalDate end,
            CalendarEventScope scope,
            String colorHex,
            String createdByName,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime startTime,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime endTime) {

        public static DayEvent from(CalendarEvent e) {
            return from(e, null);
        }

        public static DayEvent from(CalendarEvent e, String createdByName) {
            return new DayEvent("E" + e.getId(), e.getTitle(), e.getStartDate(), e.getEndDate(),
                    e.getScope(), e.getColorHex(), createdByName, e.getStartTime(), e.getEndTime());
        }
    }

    /**
     * 일정 등록 화면의 범위 선택지. 전사면 departmentId 가 null.
     *
     * @param label 화면 표시용("전체 일정", "{부서명} 일정")
     */
    public record EventScopeOption(CalendarEventScope scope, Long departmentId, String label) {
    }

    /**
     * 달력에서 여러 날짜를 골라 일정 추가: 이어진 묶음(spans, 달력 날짜가 바로 이어진 것끼리)마다 일정 하나.
     * 하나라도 걸리면 아무것도 저장하지 않는다. 다른 칸은 {@link CreateEvent}.
     */
    public record CreateEvents(
            @NotBlank @Size(max = 200) @SingleLine(label = "일정 제목") String title,
            @NotEmpty @Size(max = DateSpan.MAX_SPANS) List<@Valid @NotNull DateSpan> spans,
            boolean allDay,
            CalendarEventScope scope,
            Long departmentId,
            @Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "색은 #RRGGBB 형식이어야 합니다.") String colorHex,
            @Size(max = MAIL_BODY_MAX) String content,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime startTime,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime endTime,
            @Valid Audience attendees,
            @Valid EventNotice notice) {

        public CreateEvents(String title, List<DateSpan> spans, boolean allDay, CalendarEventScope scope,
                            Long departmentId, String colorHex) {
            this(title, spans, allDay, scope, departmentId, colorHex, null, null, null, null, null);
        }

        /**
         * 묶음 하나의 등록 요청. 안내(notice)는 묶음마다 보내지 않고 {@code CalendarService#createMany} 가 끝에 한 번 보낸다.
         */
        public CreateEvent toCreate(DateSpan span) {
            return new CreateEvent(title, span.startDate(), span.endDate(), allDay, scope, departmentId, colorHex,
                    content, startTime, endTime, attendees, null);
        }
    }

    /**
     * 일정 등록·수정 요청. 상세 내용·참석 대상·안내(notice)는 비워도 된다.
     *
     * @param content   상세 내용(V28) = 안내 메일 창에 쓴 메일 내용. "메일 없이 저장"해도 보낸다.
     *                  수정에서는 안내(notice)가 있는 요청만 바꾼다(예전 요청은 그대로 둔다)
     * @param startTime 시작 시각("HH:mm", V30). 비우면 종일 일정. 수정에서는 content 처럼 안내가 있는 요청만 바꾼다
     * @param endTime   끝 시각(종료일의 시각). 시작 시각이 있을 때만
     * @param scope     예전 요청의 범위. 비우면(2026-10-26 화면) 범위 없이 참석 대상이 보이는 사람·알림 받는 사람을 정한다:
     *                  참석 대상이 있으면 그 사람들(+ 만든 사람·인사관리자), 없으면 전체 일정
     * @param colorHex  비우면 추가할 때 같은 기간 다른 일정과 겹치지 않는 색을 고르고, 수정할 때는 그대로 둔다
     * @param attendees 참석 대상(팀·사용자). 예전 요청에서 비우면 범위 전체가 참석 대상이다
     * @param notice    저장하면서 보낼 안내(일정 안내 메일 작성 화면). 비우면 참석 대상이 있으면 참석 대상에게 알림만, 없으면 예전처럼 범위 전체에 알림·자동 메일
     */
    public record CreateEvent(
            @NotBlank @Size(max = 200) @SingleLine(label = "일정 제목") String title,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            boolean allDay,
            CalendarEventScope scope,
            Long departmentId,
            @Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "색은 #RRGGBB 형식이어야 합니다.") String colorHex,
            @Size(max = MAIL_BODY_MAX) String content,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime startTime,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime endTime,
            @Valid Audience attendees,
            @Valid EventNotice notice) {

        public CreateEvent(String title, LocalDate startDate, LocalDate endDate, boolean allDay,
                           CalendarEventScope scope, Long departmentId, String colorHex) {
            this(title, startDate, endDate, allDay, scope, departmentId, colorHex, null, null, null, null, null);
        }
    }

    /** 팀·사용자 목록(참석 대상, 메일 받는 사람). 팀은 하위 팀까지 포함한다. */
    public record Audience(
            @Size(max = MAX_AUDIENCE_IDS) List<@NotNull Long> departmentIds,
            @Size(max = MAX_AUDIENCE_IDS) List<@NotNull Long> employeeIds) {

        public static final Audience EMPTY = new Audience(List.of(), List.of());

        public List<Long> departments() {
            return departmentIds == null ? List.of() : departmentIds.stream().distinct().toList();
        }

        public List<Long> employees() {
            return employeeIds == null ? List.of() : employeeIds.stream().distinct().toList();
        }

        public boolean isEmpty() {
            return departments().isEmpty() && employees().isEmpty();
        }
    }

    /**
     * 일정 저장·삭제와 함께 보내는 안내("일정 안내 메일 작성" 창).
     * 앱 알림은 언제나 참석 대상(없으면 범위 전체)에게 간다. sendMail 이면 고른 팀·사용자에게 쓴 메일을 숨은 참조 한 통으로,
     * 아니면("메일 없이 저장") 메일을 보내지 않는다. 제목·내용은 사용자가 쓴 그대로 보내고 저장하지 않는다.
     */
    public record EventNotice(
            boolean sendMail,
            @Valid Audience recipients,
            @Size(max = MAIL_SUBJECT_MAX) @SingleLine(label = "메일 제목") String subject,
            @Size(max = MAIL_BODY_MAX) String body) {

        public static EventNotice withoutMail() {
            return new EventNotice(false, null, null, null);
        }
    }

    /**
     * 일정 상세(일정을 누른 창·수정 창). endDate 는 포함(마지막 날). 일정을 볼 수 있는 사람이면 누구나 받는다.
     *
     * @param startTime     시작 시각(V30), 없으면 종일
     * @param endTime       끝 시각, 없으면 null
     * @param content       상세 내용(= 일정 안내 메일에 쓴 내용), 없으면 null
     * @param createdByName 등록한 사람 이름(못 찾으면 null)
     * @param attendees     참석 대상(이름 포함, 지운 팀·사용자는 빠진다)
     */
    public record EventDetail(
            String id,
            String title,
            LocalDate startDate,
            LocalDate endDate,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime startTime,
            @JsonFormat(pattern = TIME_PATTERN) LocalTime endTime,
            String content,
            String createdByName,
            CalendarEventScope scope,
            Long departmentId,
            String colorHex,
            boolean allDay,
            boolean editable,
            List<AudienceItem> attendees) {
    }

    /** 참석 대상·받는 사람 하나. type 은 DEPARTMENT(팀, 하위 팀 포함) 또는 EMPLOYEE */
    public record AudienceItem(AudienceType type, Long id, String name) {
    }

    public enum AudienceType { DEPARTMENT, EMPLOYEE }

    /**
     * 참석 대상·받는 사람 고르기 선택지: 모든 부서와 재직자(퇴사자·관리 전용 계정 제외). 이름과 팀만 주고 이메일은 주지 않는다.
     * 메일 받는 사람은 팀장도 다른 팀을 고를 수 있어야 해서 사용자 검색(팀장은 담당 부서만)과 따로 둔다.
     *
     * @param attendeeDepartmentIds 참석 대상으로 고를 수 있는 부서(팀장: 맡은 부서와 하위). null 이면 제한 없음(인사관리자 이상).
     *                              사람은 소속 부서가 이 안에 있을 때만 고를 수 있다
     */
    public record AudienceOptions(List<AudienceDepartment> departments, List<AudienceEmployee> employees,
                                  List<Long> attendeeDepartmentIds) {
        public AudienceOptions(List<AudienceDepartment> departments, List<AudienceEmployee> employees) {
            this(departments, employees, null);
        }
    }

    /** @param parentId 상위 부서(최상위면 null). 화면에서 들여쓰기에 쓴다 */
    public record AudienceDepartment(Long id, String name, Long parentId) {
    }

    /**
     * @param teamNames 소속 팀(팀장은 맡은 팀 모두, 예: "1팀, 2팀"). 없으면 null
     * @param departmentIds 소속 부서 id(팀장은 맡은 부서 모두). 화면이 팀을 체크하면 그 팀(하위 포함) 사람을 함께 체크하는 데 쓴다
     */
    public record AudienceEmployee(Long id, String name, String teamNames, String position, List<Long> departmentIds) {
    }

    /** 일정 시각 형식(시간차와 같은 "HH:mm") */
    public static final String TIME_PATTERN = "HH:mm";
    public static final int MAIL_SUBJECT_MAX = 200;
    public static final int MAIL_BODY_MAX = 5000;
    /** 요청 하나에 고르는 팀·사용자 수 상한(각각). 실제 받는 사람 수 상한은 {@code AnnouncementMessenger#MAX_MAIL_RECIPIENTS} */
    public static final int MAX_AUDIENCE_IDS = 200;
}
