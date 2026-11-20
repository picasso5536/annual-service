import { api, unwrap } from "./client";
import type { HalfDayPart, LeaveBalance, LeaveRequest, LeaveRequestStatus, LeaveType, Page } from "@/types";
import { spanParam, type DateSpan } from "@/lib/dateSpans";

export interface LeaveRequestCreate {
  leaveTypeId: number;
  startDate: string;
  endDate: string;
  reason?: string;
  /** 시간차(1~3)일 때만 전송 */
  hours?: number;
  /** 종류에 경조사·공가 규정이 있으면 필수 */
  specialRuleId?: number;
  /** 0.5일 경조사·공가 규정(예: 생일)이면 필수인 오전·오후 */
  halfDayPart?: HalfDayPart;
  /** 시간차의 시작 시각 "HH:mm"(시간차면 필수). 끝 시각 = 시작 + 시간 수(서버가 정한다) */
  startTime?: string;
}

/** 인사관리자·시스템 관리자의 강제 등록: 바로 승인 상태로 등록(지난 날짜 가능, 시작일은 근무일만) */
export interface LeaveRegister {
  employeeId: number;
  leaveTypeId: number;
  startDate: string;
  endDate: string;
  reason?: string;
  /** 시간차(1~3)일 때만 전송 */
  hours?: number;
  /** 종류에 경조사·공가 규정이 있으면 필수 */
  specialRuleId?: number;
  /** 0.5일 경조사·공가 규정(예: 생일)이면 필수인 오전·오후 */
  halfDayPart?: HalfDayPart;
  /** 경조사·공가 규정의 연간 사용 횟수나 당겨쓰기 상한을 넘는 등록임을 확인함(넘을 때 서버가 확인을 요구) */
  limitAcknowledged?: boolean;
  /** 시간차의 시작 시각 "HH:mm"(시간차면 필수) */
  startTime?: string;
}

export interface LeaveEligibility {
  allowed: boolean;
  reason: string | null;
  remainingDays: number | null;
  /** 미리보기(종료일까지 준 경우)에서만 채워짐: 기간 근무일 수 */
  workdays: number | null;
  /** 미리보기: 이번 신청의 연차 차감 예정 */
  deduction: number | null;
  /** 미리보기: 결재 대기 중인 다른 신청의 차감 예정 합계 */
  pendingDays: number | null;
  /** 미리보기: 신청 후 잔여(잔여 − 대기 − 이번 차감(시작일 기간 몫)) */
  remainingAfter: number | null;
  /** 미리보기: 시작일이 속한 연차 기간 */
  periodStart: string | null;
  periodEnd: string | null;
  /** 미리보기: 차감 중 다음 연차 기간(periodEnd 다음 날부터)에서 뺄 몫 */
  nextPeriodDeduction: number | null;
  /** 미리보기: 시간차 시각 "11:00~14:00"(시작 시각을 보냈을 때만) */
  timeRange: string | null;
}

/** 달력에서 여러 날짜를 골라 신청: 이어진 묶음마다 신청 한 건(하나라도 걸리면 아무것도 신청하지 않음) */
export type LeaveRequestCreateMany = Omit<LeaveRequestCreate, "startDate" | "endDate"> & { spans: DateSpan[] };
export type LeaveRegisterMany = Omit<LeaveRegister, "startDate" | "endDate"> & { spans: DateSpan[] };

/** 여러 묶음 미리보기: 묶음마다 미리보기(앞 묶음 차감을 결재 대기에 더해 계산). 걸린 묶음에서 멈추고 reason 에 날짜를 붙인다 */
export interface LeaveManyEligibility {
  allowed: boolean;
  reason: string | null;
  items: LeaveEligibility[];
}

export interface LeaveManyPreviewParams {
  leaveTypeId: number;
  spans: DateSpan[];
  hours?: number;
  specialRuleId?: number;
  halfDayPart?: HalfDayPart;
  /** 시간차 시작 시각 "HH:mm"(비우면 시각 검사 없이 미리보기) */
  startTime?: string;
}

export interface LeavePreviewParams {
  leaveTypeId: number;
  startDate: string;
  endDate: string;
  hours?: number;
  specialRuleId?: number;
  halfDayPart?: HalfDayPart;
}

/**
 * 신청자의 결재 경로. 한 명이 승인하면 확정되고, 어느 경우든 인사관리자도 결재할 수 있다.
 * LEAD = 결재 팀장(leadName), HR = 결재 팀장이 없어 인사관리자, SELF = 본인 자가 승인 가능
 */
export interface ApprovalRoute {
  approverKind: "LEAD" | "HR" | "SELF";
  leadName: string | null;
}

export interface LeaveSearchParams {
  keyword?: string;
  /** 비면 전체 상태 */
  statuses?: LeaveRequestStatus[];
  /** 휴가 기간이 from~to 와 겹치는 것 */
  from?: string;
  to?: string;
  /** 부서 트리에서 체크한 부서(그 부서 소속만). 비면 조건 없음 */
  departmentIds?: number[];
  page?: number;
  size?: number;
}

export const leaveApi = {
  activeTypes: () =>
    unwrap<LeaveType[]>(api.get("/leave-types", { params: { includeInactive: false } })),

  approvalRoute: () => unwrap<ApprovalRoute>(api.get("/leave-requests/approval-route")),

  /**
   * 끝나지 않은 휴가 수(결재 대기·승인·취소 요청 중이면서 종료일이 오늘이나 그 뒤, 진행 중 포함). employeeId 를 주면 그 직원만,
   * 없으면 모든 직원. 부여 기준·회계연도 시작일·입사일을 바꾸기 전 경고용(인사관리자 이상, Fable 점검 2026-11-12 L10)
   */
  futureCount: (employeeId?: number) =>
    unwrap<number>(api.get("/leave-requests/future-count", { params: { employeeId } })),

  eligibility: (leaveTypeId: number, startDate?: string) =>
    unwrap<LeaveEligibility>(
      api.get("/leave-requests/eligibility", { params: { leaveTypeId, startDate } }),
    ),

  /** 신청 미리보기: 신청과 같은 계산으로 근무일·차감·신청 후 잔여와 불가 사유(저장 안 함) */
  preview: (params: LeavePreviewParams) =>
    unwrap<LeaveEligibility>(api.get("/leave-requests/eligibility", { params })),

  create: (body: LeaveRequestCreate) =>
    unwrap<LeaveRequest>(api.post("/leave-requests", body)),

  createMany: (body: LeaveRequestCreateMany) =>
    unwrap<LeaveRequest[]>(api.post("/leave-requests/batch", body)),

  registerMany: (body: LeaveRegisterMany) =>
    unwrap<LeaveRequest[]>(api.post("/leave-requests/batch/register", body)),

  previewMany: ({ spans, ...params }: LeaveManyPreviewParams) =>
    unwrap<LeaveManyEligibility>(
      api.get("/leave-requests/eligibility/batch", { params: { ...params, spans: spans.map(spanParam).join(",") } }),
    ),

  register: (body: LeaveRegister) =>
    unwrap<LeaveRequest>(api.post("/leave-requests/register", body)),

  /** includePast=false 면 이미 지나간 휴가(끝나는 날이 어제 이전)는 빼고 */
  myRequests: (page = 0, size = 20, includePast = true) =>
    unwrap<Page<LeaveRequest>>(api.get("/leave-requests/me", { params: { page, size, includePast } })),

  pending: () => unwrap<LeaveRequest[]>(api.get("/leave-requests/pending")),

  /** 관리 › 휴가 관리 › 휴가 목록: 팀장은 맡은 부서(하위 포함)만, 인사관리자·시스템 관리자는 전체. 신청한 때 최신순 */
  search: (params: LeaveSearchParams) =>
    unwrap<Page<LeaveRequest>>(
      api.get("/leave-requests", {
        params: {
          ...params,
          statuses: params.statuses?.join(",") || undefined,
          departmentIds: params.departmentIds?.join(",") || undefined,
        },
      }),
    ),

  approve: (id: number) => unwrap<LeaveRequest>(api.post(`/leave-requests/${id}/approve`)),
  reject: (id: number, reason: string) =>
    unwrap<LeaveRequest>(api.post(`/leave-requests/${id}/reject`, { reason })),
  /** force: 관리자의 강제 취소 창에서만 true(본인 휴가도 강제 취소) */
  cancel: (id: number, reason?: string, force?: boolean) =>
    unwrap<LeaveRequest>(api.post(`/leave-requests/${id}/cancel`, { reason, force })),
  approveCancel: (id: number) =>
    unwrap<LeaveRequest>(api.post(`/leave-requests/${id}/cancel/approve`)),
  rejectCancel: (id: number, reason: string) =>
    unwrap<LeaveRequest>(api.post(`/leave-requests/${id}/cancel/reject`, { reason })),

  myBalance: (year?: number) =>
    unwrap<LeaveBalance>(api.get("/leave-requests/balances/me", { params: { year } })),
  myBalanceHistory: () =>
    unwrap<LeaveBalance[]>(api.get("/leave-requests/balances/me/history")),

  /** 직원의 지금 연차 기간 잔액(인사관리자·시스템 관리자, 퇴사 처리 경고 등) */
  employeeBalance: (employeeId: number) =>
    unwrap<LeaveBalance>(api.get(`/leave-requests/balances/${employeeId}`)),
};

export const notificationApi = {
  list: (limit = 20) =>
    unwrap<
      {
        id: number;
        type: string;
        title: string;
        message: string | null;
        link: string | null;
        read: boolean;
        createdAt: string;
      }[]
    >(api.get("/notifications", { params: { limit } })),
  unreadCount: () => unwrap<{ count: number }>(api.get("/notifications/unread-count")),
  readAll: () => unwrap<void>(api.post("/notifications/read-all")),
};
