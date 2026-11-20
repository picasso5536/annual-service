import { api, unwrap } from "./client";
import type { DateSpan } from "@/lib/dateSpans";
import type { HalfDayPart, LeavePortion, LeaveRequestStatus } from "@/types";

export interface CalendarEventDto {
  id: string;
  title: string;
  start: string;
  end: string;
  allDay: boolean;
  scope: "COMPANY" | "DEPARTMENT" | "PERSONAL";
  /** ABSENCE: 확정된 휴직의 시작일·종료일 하루짜리 표시(2026-11-20) */
  source: "LEAVE_REQUEST" | "ADMIN_EVENT" | "HOLIDAY" | "ABSENCE";
  colorHex: string;
  departmentId: number | null;
  /** 휴가 일정이면 휴가를 낸 직원, 그 외 null */
  employeeId: number | null;
  editable: boolean;
  /** 등록 일정이면 등록한 사람 이름(마우스를 올리면 보임), 그 외·못 찾으면 null */
  createdByName: string | null;
  /** 등록 일정이면 내가 참석 대상인지("개인" 탭), 그 외 false */
  attending: boolean;
  /** 등록 일정의 참석 대상 부서(참석 팀 + 참석한 사람의 소속 부서, "부서" 탭). 참석 대상이 없으면 빈 목록 */
  attendeeDepartmentIds: number[];
  /** 등록 일정의 시작·끝 시각("HH:mm", V30). 비면 종일. 달력은 날짜 막대로 그리고 마우스를 올리면 보인다 */
  startTime: string | null;
  endTime: string | null;
}

/** 팀·사용자 목록(참석 대상, 메일 받는 사람). 팀은 하위 팀까지 포함한다 */
export interface Audience {
  departmentIds: number[];
  employeeIds: number[];
}

/**
 * 일정 저장·삭제와 함께 보내는 안내("일정 안내 메일 작성" 창). 앱 알림은 언제나 참석 대상(없으면 범위 전체)에게,
 * 메일은 sendMail 일 때만 고른 받는 사람에게 숨은 참조 한 통.
 */
export interface EventNotice {
  sendMail: boolean;
  recipients?: Audience;
  subject?: string;
  body?: string;
}

export interface CalendarEventInput {
  title: string;
  startDate: string;
  endDate: string;
  allDay: boolean;
  /**
   * 예전 요청의 범위. 비우면(2026-10-26 화면) 참석 대상이 보이는 사람·알림 받는 사람을 정하고, 참석 대상이 없으면 전체 일정이다.
   * 색도 비우면 서버가 같은 기간 다른 일정과 겹치지 않게 고른다(수정은 그대로)
   */
  scope?: "COMPANY" | "DEPARTMENT";
  departmentId?: number | null;
  colorHex?: string;
  /** 상세 내용(V28) = 안내 메일 창에 쓴 메일 내용. "메일 없이 저장"해도 보낸다 */
  content?: string | null;
  /** 시작·끝 시각("HH:mm", V30). 시작을 비우면 종일, 끝은 시작이 있을 때만 */
  startTime?: string | null;
  endTime?: string | null;
  attendees?: Audience;
  notice?: EventNotice;
}

export type AudienceType = "DEPARTMENT" | "EMPLOYEE";

export interface AudienceItem {
  type: AudienceType;
  id: number;
  name: string;
}

/**
 * 일정 상세(일정을 누른 창·수정 창). endDate 는 포함(마지막 날). 일정을 볼 수 있는 사람이면 누구나 받는다.
 * 상세 내용은 일정 안내 메일 창에 쓴 내용이다(V28, 2026-10-26). 시각은 V30(비면 종일).
 */
export interface CalendarEventDetail {
  id: string;
  title: string;
  startDate: string;
  endDate: string;
  startTime: string | null;
  endTime: string | null;
  content: string | null;
  createdByName: string | null;
  scope: "COMPANY" | "DEPARTMENT" | "PERSONAL";
  departmentId: number | null;
  colorHex: string;
  allDay: boolean;
  editable: boolean;
  attendees: AudienceItem[];
}

/** 참석 대상·받는 사람 고르기 선택지(재직자, 퇴사자·관리 전용 계정 제외). 이메일은 없다 */
export interface AudienceOptions {
  departments: { id: number; name: string; parentId: number | null }[];
  /** departmentIds: 소속 부서(팀장은 맡은 부서 모두). 팀을 체크하면 그 팀 사람을 함께 체크하는 데 쓴다 */
  employees: { id: number; name: string; teamNames: string | null; position: string | null; departmentIds: number[] }[];
  /** 참석 대상으로 고를 수 있는 부서(팀장: 맡은 부서와 하위). null 이면 제한 없음(인사관리자 이상) */
  attendeeDepartmentIds: number[] | null;
}

/** 서버 CalendarDtos 의 길이 제한과 같게(메일 내용 = 일정 상세 내용) */
export const EVENT_LIMITS = { mailSubject: 200, mailBody: 5000 };

/** 날짜 상세의 휴가 한 건(사유 없음). 결재 대기 건은 본인·결재자에게만 온다. */
export interface DayLeaveDto {
  id: number;
  employeeId: number;
  employeeName: string;
  departmentId: number | null;
  departmentName: string | null;
  leaveTypeName: string;
  leaveTypeColor: string;
  portion: LeavePortion;
  hours: number | null;
  /** 시간차 시각 "10:00~12:00"(시각이 없는 예전 시간차·다른 단위는 null) */
  timeRange?: string | null;
  startDate: string;
  endDate: string;
  status: LeaveRequestStatus;
  mine: boolean;
  /** 종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사·공가 규정), 그 외 null */
  halfDayPart: HalfDayPart | null;
}

export interface DayEventDto {
  id: string;
  title: string;
  /** 포함 범위(마지막 날) */
  start: string;
  end: string;
  scope: "COMPANY" | "DEPARTMENT" | "PERSONAL";
  colorHex: string;
  /** 등록한 사람 이름(못 찾으면 null) */
  createdByName: string | null;
  /** 시작·끝 시각("HH:mm", 비면 종일) */
  startTime: string | null;
  endTime: string | null;
}

export interface DayDetailDto {
  date: string;
  holidayName: string | null;
  leaves: DayLeaveDto[];
  events: DayEventDto[];
}

/** 일정 등록 범위 선택지: 관리자는 "전체 일정" + 모든 부서, 팀장은 맡은 부서(하위 포함) */
export interface EventScopeOption {
  scope: "COMPANY" | "DEPARTMENT";
  departmentId: number | null;
  label: string;
}

export const calendarApi = {
  eventScopes: () => unwrap<EventScopeOption[]>(api.get("/calendar/event-scopes")),
  events: (start: string, end: string) =>
    unwrap<CalendarEventDto[]>(api.get("/calendar/events", { params: { start, end } })),
  day: (date: string) => unwrap<DayDetailDto>(api.get("/calendar/day", { params: { date } })),
  create: (body: CalendarEventInput) =>
    unwrap<CalendarEventDto>(api.post("/calendar/events", body)),
  /** 달력에서 여러 날짜를 골라 추가: 이어진 묶음마다 일정 하나(하나라도 걸리면 아무것도 저장하지 않음) */
  createMany: (body: Omit<CalendarEventInput, "startDate" | "endDate"> & { spans: DateSpan[] }) =>
    unwrap<CalendarEventDto[]>(api.post("/calendar/events/batch", body)),
  update: (id: number, body: CalendarEventInput) =>
    unwrap<CalendarEventDto>(api.put(`/calendar/events/${id}`, body)),
  /** notice 를 주면 그 선택대로 알림·삭제 안내 메일, 없으면 예전처럼 범위 전체에 알림·자동 메일 */
  remove: (id: number, notice?: EventNotice) =>
    unwrap<void>(api.delete(`/calendar/events/${id}`, notice ? { data: notice } : undefined)),
  detail: (id: number) => unwrap<CalendarEventDetail>(api.get(`/calendar/events/${id}`)),
  audienceOptions: () => unwrap<AudienceOptions>(api.get("/calendar/audience-options")),
};

/** 일정 시각 표시: "14:00 ~ 15:30", 시작만 있으면 "14:00", 없으면 "" (종일) */
export function eventTimeText(e: { startTime: string | null; endTime: string | null }): string {
  if (!e.startTime) return "";
  return e.endTime ? `${e.startTime} ~ ${e.endTime}` : e.startTime;
}
