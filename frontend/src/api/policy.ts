import { api, unwrap } from "./client";
import { spanParam, type DateSpan } from "@/lib/dateSpans";
import type { AnnualDeductionMode, LeavePortion, LeaveRequestStatus, LeaveType, SpecialRuleDayBasis } from "@/types";

export type GrantBasis = "HIRE_DATE" | "FISCAL_YEAR";

export interface Policy {
  id: number;
  grantBasis: GrantBasis;
  fiscalStartMonth: number;
  fiscalStartDay: number;
  baseAnnualDays: number;
  seniorityStepYears: number;
  seniorityIncrementDays: number;
  maxAnnualDays: number;
  monthlyAccrualEnabled: boolean;
  monthlyAccrualMax: number;
  allowNegative: boolean;
  /** 당겨쓰기 상한(일, 0.5일 단위 0.5~25, 기본 5). 마이너스 연차 허용이 켜져 있을 때만 쓴다 */
  negativeLimitDays: number;
  halfDayEnabled: boolean;
  hourlyEnabled: boolean;
  /** 팀 최소 보류 인원: 휴가 날마다 같은 부서에 남아 있어야 할 재직 인원(0 = 제한 없음, 모자라면 결재할 때 경고) */
  minTeamStaff: number;
  minAdvanceDays: number;
  maxConsecutiveDays: number;
  /** 연차 촉진 자동 발송 ON/OFF (자동화 탭에서 따로 저장, 연차 정책 저장에는 반영되지 않음) */
  promotionEnabled: boolean;
  /** 자동 발송 시기: 사용 기한 몇 개월 전(큰 값부터) */
  promotionMonths: number[];
  /** 다음 연차 기간(다음 기산일 이후) 날짜의 연차 신청 허용 */
  nextPeriodReservationEnabled: boolean;
  /** 금지 기간을 등록·늘려 수정할 때 겹치는 기존 휴가 처리 방식 */
  blackoutConflictMode: BlackoutConflictMode;
  /** 연차 부여·소멸 작업을 매일 돌리는 시각 "HH:mm"(한국 시각, 기본 "01:00") */
  grantRunTime: string;
  /** 근무 시간(반차·시간차 시각 기준, 2026-10-23) */
  workHours: WorkHours;
}

/**
 * 근무 시간 "HH:mm". 오전 반차 = 출근~경계, 오후 반차 = 경계~퇴근. 시간차는 점심시간을 지나면 그만큼 늦게 끝나고,
 * 같은 날 반차와 시각이 겹치는 시간차는 막는다. 순서: 출근 < 점심 시작 ≤ 점심 끝 < 퇴근, 경계는 점심시간 밖.
 */
export interface WorkHours {
  workStart: string;
  lunchStart: string;
  lunchEnd: string;
  workEnd: string;
  halfDaySplit: string;
}

/** 금지 기간 등록 시 기존 휴가 처리: 승인된 휴가만 유지(기본) / 모두 취소. 결재 대기는 둘 다 자동 반려 */
export type BlackoutConflictMode = "KEEP_APPROVED" | "CANCEL_ALL";

export const BLACKOUT_CONFLICT_LABEL: Record<BlackoutConflictMode, string> = {
  KEEP_APPROVED: "승인된 휴가만 유지",
  CANCEL_ALL: "모두 취소",
};

/** 금지 기간 등록·수정 전 미리보기의 휴가 한 건. action: 자동 반려 / 자동 취소 / 유지 */
export interface BlackoutImpactItem {
  requestId: number;
  employeeName: string;
  departmentName: string | null;
  leaveTypeName: string;
  startDate: string;
  endDate: string;
  days: number;
  status: LeaveRequestStatus;
  action: "REJECT" | "CANCEL" | "KEEP";
}

/** 저장하면 affected 를 처리하고 kept 는 그대로 둔다. extended: 기간을 늘려 수정하는 경우 */
export interface BlackoutImpact {
  mode: BlackoutConflictMode;
  extended: boolean;
  affected: BlackoutImpactItem[];
  kept: BlackoutImpactItem[];
}

/** 연차 정책 저장 값. 촉진 자동 발송 설정은 자동화 탭에서 따로 저장하므로 뺀다 */
export type PolicyInput = Omit<Policy, "id" | "promotionEnabled" | "promotionMonths">;

export const policyApi = {
  get: () => unwrap<Policy>(api.get("/policy")),
  update: (body: PolicyInput) => unwrap<Policy>(api.put("/policy", body)),
};

// --- 정책 규칙 (포상 / 경조사 / 블랙아웃) ---
export interface AwardRule {
  id: number;
  years: number;
  bonusDays: number;
  name: string | null;
}
export interface SpecialRule {
  id: number;
  name: string;
  days: number;
  leaveTypeCode: string | null;
  sortOrder: number;
  /** 연간 사용 횟수(1~12월, 휴가 시작일 기준). null 이면 제한 없음. 예: 생일 반차 1회 */
  annualLimit: number | null;
  /** 일수 기준: 근무일(주말·공휴일 제외, 기본) / 달력일(주말·공휴일 포함) */
  dayBasis: SpecialRuleDayBasis;
}
export interface Blackout {
  id: number;
  startDate: string;
  endDate: string;
  name: string;
}

export const policyRulesApi = {
  awards: () => unwrap<AwardRule[]>(api.get("/policy/award-rules")),
  createAward: (b: Omit<AwardRule, "id">) => unwrap<AwardRule>(api.post("/policy/award-rules", b)),
  removeAward: (id: number) => unwrap<void>(api.delete(`/policy/award-rules/${id}`)),

  specials: () => unwrap<SpecialRule[]>(api.get("/policy/special-rules")),
  createSpecial: (b: Omit<SpecialRule, "id">) =>
    unwrap<SpecialRule>(api.post("/policy/special-rules", b)),
  updateSpecial: (id: number, b: Omit<SpecialRule, "id">) =>
    unwrap<SpecialRule>(api.put(`/policy/special-rules/${id}`, b)),
  removeSpecial: (id: number) => unwrap<void>(api.delete(`/policy/special-rules/${id}`)),

  blackouts: () => unwrap<Blackout[]>(api.get("/policy/blackouts")),
  createBlackout: (b: Omit<Blackout, "id">) => unwrap<Blackout>(api.post("/policy/blackouts", b)),
  updateBlackout: (id: number, b: Omit<Blackout, "id">) =>
    unwrap<Blackout>(api.put(`/policy/blackouts/${id}`, b)),
  removeBlackout: (id: number) => unwrap<void>(api.delete(`/policy/blackouts/${id}`)),
  /** 등록·수정 전 미리보기(저장하지 않음). id: 수정하는 금지 기간 */
  blackoutImpact: (startDate: string, endDate: string, id?: number) =>
    unwrap<BlackoutImpact>(api.get("/policy/blackouts/impact", { params: { startDate, endDate, id } })),
  /** 달력에서 여러 날짜를 골라 새로 등록: 이어진 묶음마다 금지 기간 하나(같은 명칭) */
  createBlackouts: (spans: DateSpan[], name: string) =>
    unwrap<Blackout[]>(api.post("/policy/blackouts/batch", { spans, name })),
  blackoutsImpact: (spans: DateSpan[]) =>
    unwrap<BlackoutImpact>(api.get("/policy/blackouts/impact/batch", { params: { spans: spans.map(spanParam).join(",") } })),
};

/** 촉진 대상: 사용 기한이 N개월 안이고 남은 연차가 있는 재직자 */
export interface PromotionTarget {
  employeeId: number;
  name: string;
  department: string | null;
  hasEmail: boolean;
  /** 연차 기간(그 해에 시작한 기간) */
  year: number;
  periodStart: string;
  /** 사용 기한 */
  periodEnd: string;
  /** 부여(지난 기간에 당겨쓴 연차를 갚았으면 그만큼 뺀 값) */
  granted: number;
  used: number;
  /** 결재 대기 중인 차감 예정(남은 연차에서 아직 빼지 않음) */
  pending: number;
  remaining: number;
  /** 사용 기한까지 남은 날(기한 당일 0) */
  daysLeft: number;
  /** "2개월 29일" (서버 계산) */
  timeLeft: string;
  /** 이번 연차 기간에 보낸 횟수 */
  noticeCount: number;
  lastNotifiedAt: string | null;
}

export interface PromotionSendResult {
  sent: number;
  mailed: number;
  /** 그 사이 대상이 아니게 돼 건너뛴 인원 */
  skipped: number;
}

export const promotionApi = {
  /** keyword: 이름·부서 검색(공백으로 나눈 단어 모두, 상위 부서로 찾으면 하위 부서 포함) */
  /** departmentIds: 부서 트리에서 체크한 부서(그 부서 소속만), 비면 조건 없음 */
  targets: (months: number, keyword?: string, departmentIds: number[] = []) =>
    unwrap<PromotionTarget[]>(
      api.get("/leave/promotion/targets", {
        params: { months, keyword: keyword || undefined, departmentIds: departmentIds.join(",") || undefined },
      }),
    ),
  send: (employeeIds: number[]) =>
    unwrap<PromotionSendResult>(api.post("/leave/promotion/send", { employeeIds })),
};

/** 자동 작업 상태: 항상 실행 / 켜짐 / 꺼짐 / 설정 없음(실행해도 건너뜀) */
export type AutomationJobState = "ALWAYS" | "ON" | "OFF" | "NOT_CONFIGURED";

export interface AutomationJob {
  key: string;
  name: string;
  description: string;
  /** "매일 01:00"(연차 부여·소멸은 정책에서 정한 시각) */
  schedule: string;
  state: AutomationJobState;
  lastStartedAt: string | null;
  lastFinishedAt: string | null;
  /** 성공 true, 실패 false, 건너뜀 null */
  lastSuccess: boolean | null;
  lastMessage: string | null;
}

/** 지금 자동 발송을 돌리면 보낼 직원 */
export interface AutoPromotionTarget {
  employeeId: number;
  name: string;
  department: string | null;
  periodEnd: string;
  timeLeft: string;
  /** 이번에 보낼 발송 시기(사용 기한 N개월 전) */
  stageMonths: number;
}

export interface AutomationOverview {
  promotionEnabled: boolean;
  promotionMonths: number[];
  promotionPreview: AutoPromotionTarget[];
  jobs: AutomationJob[];
}

export const automationApi = {
  get: () => unwrap<AutomationOverview>(api.get("/policy/automation")),
  updatePromotion: (promotionEnabled: boolean, promotionMonths: number[]) =>
    unwrap<AutomationOverview>(api.put("/policy/automation/promotion", { promotionEnabled, promotionMonths })),
  /** 연차 부여·소멸 시각을 고를 때 다른 자동 작업과 같은 시각이면 안내 문장(막지 않음, 저장하지 않음) */
  grantTimeWarnings: (time: string) =>
    unwrap<string[]>(api.get("/policy/automation/grant-time/warnings", { params: { time } })),
  /** 저장 전 발송 시기로 보낼 대상 미리보기 */
  previewPromotion: (months: number[]) =>
    unwrap<AutoPromotionTarget[]>(
      api.get("/policy/automation/promotion/preview", { params: { months: months.join(",") } }),
    ),
};

export interface LeaveTypeInput {
  code?: string;
  name: string;
  deductDays: number;
  paid: boolean;
  portion: LeavePortion;
  annualDeductionMode: AnnualDeductionMode;
  allowedDuringBlackout: boolean;
  hiddenFromCoworkers: boolean;
  colorHex: string;
  sortOrder?: number;
  active?: boolean;
}

export const leaveTypeApi = {
  list: (includeInactive = true) =>
    unwrap<LeaveType[]>(api.get("/leave-types", { params: { includeInactive } })),
  create: (body: LeaveTypeInput) => unwrap<LeaveType>(api.post("/leave-types", body)),
  update: (id: number, body: LeaveTypeInput) =>
    unwrap<LeaveType>(api.put(`/leave-types/${id}`, body)),
  remove: (id: number) => unwrap<void>(api.delete(`/leave-types/${id}`)),
};

export const leaveAdminApi = {
  /** 일부 직원만 실패해도 200: 나머지는 부여된 채이고 failed 에 실패한 직원 이름이 온다 */
  grantAll: (year?: number) =>
    unwrap<{ year?: number; granted: number; failed: string[] }>(
      api.post("/leave/admin/grant", null, { params: { year } }),
    ),
};
