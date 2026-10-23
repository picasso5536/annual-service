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
  source: "LEAVE_REQUEST" | "ADMIN_EVENT" | "HOLIDAY";
  colorHex: string;
  departmentId: number | null;
  /** 휴가 일정이면 휴가를 낸 직원, 그 외 null */
  employeeId: number | null;
  editable: boolean;
  /** 등록 일정이면 등록한 사람 이름(마우스를 올리면 보임), 그 외·못 찾으면 null */
  createdByName: string | null;
}

export interface CalendarEventInput {
  title: string;
  startDate: string;
  endDate: string;
  allDay: boolean;
  scope: "COMPANY" | "DEPARTMENT";
  departmentId?: number | null;
  colorHex?: string;
}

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
  /** 종일 종류를 반차로 신청한 경우의 오전·오후(0.5일 경조사 규정), 그 외 null */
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
  remove: (id: number) => unwrap<void>(api.delete(`/calendar/events/${id}`)),
};
