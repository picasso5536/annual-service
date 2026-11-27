import { DAY_BASIS_LABEL, HALF_DAY_LABEL, type HalfDayPart, type LeavePortion, type SpecialRuleDayBasis } from "@/types";

/** 신청·등록·반려·취소 사유의 최대 글자 수. 서버 LeaveRequestDtos.REASON_MAX 와 같게 맞춘다(2026-10-21, 500 → 200). */
export const REASON_MAX = 200;

/**
 * 이번 기간 부여 안내: "이번 기간 부여 15일". 남은 연차 이월은 없다. 더하는 몫은 "+", 빼는 몫은 "-"로 잇는다(S11-08:
 * "·"로만 이으면 차감도 더하는 것처럼 읽혔다). 예: "이번 기간 부여 16일 + 포상 4일 - 당겨쓴 연차 차감 3일".
 * 지난 기간에 당겨쓴 연차(carriedOver 가 음수)는 새 기간이 시작될 때 갚은 몫이다.
 */
export function formatGrantSummary(b: { granted: number; awarded?: number; carriedOver: number }): string {
  const carried = b.carriedOver ?? 0;
  const awarded = b.awarded ?? 0;
  let text = `이번 기간 부여 ${formatDays(b.granted)}일`;
  // 일반 포상으로 더한 일수(2026-10-23). 회수로 음수가 되면 빼는 몫으로 쓴다
  if (awarded > 0) text += ` + 포상 ${formatDays(awarded)}일`;
  if (awarded < 0) text += ` - 포상 ${formatDays(-awarded)}일`;
  return carried < 0 ? `${text} - 당겨쓴 연차 차감 ${formatDays(-carried)}일` : text;
}

/** 일수를 소수 셋째 자리까지, 불필요한 0 은 제거해 표시한다(0.125 → "0.125"). */
export function formatDays(n: number | null | undefined): string {
  return String(Number((n ?? 0).toFixed(3)));
}

/**
 * 신청 건의 수량 표시: 시간차는 "시간차 2시간 (10:00~12:00)"(시각이 없는 예전 시간차는 시각 없이),
 * 종일 종류의 반차 신청은 "0.5일 · 오전 반차", 그 외는 "N일".
 */
export function formatLeaveAmount(r: {
  days: number;
  portion?: LeavePortion;
  hours?: number | null;
  halfDayPart?: HalfDayPart | null;
  timeRange?: string | null;
}): string {
  if (r.portion === "HOURLY" && r.hours != null) {
    return `시간차 ${r.hours}시간${r.timeRange ? ` (${r.timeRange})` : ""}`;
  }
  if (r.halfDayPart) {
    return `${formatDays(r.days)}일 · ${HALF_DAY_LABEL[r.halfDayPart]} 반차`;
  }
  return `${formatDays(r.days)}일`;
}

/** 기산일을 걸친 휴가의 기간별 차감: "이번 기간 1일 · 다음 기간 2일", 걸치지 않으면 null. */
export function formatPeriodSplit(r: { currentPeriodDays?: number; nextPeriodDays?: number }): string | null {
  if (!r.nextPeriodDays || r.nextPeriodDays <= 0) return null;
  return `이번 기간 ${formatDays(r.currentPeriodDays ?? 0)}일 · 다음 기간 ${formatDays(r.nextPeriodDays)}일`;
}

/**
 * 자동 처리 종류: 승인·취소대기는 APPROVED, 취소는 CANCELLED(취소가 설정에 따라 바로 승인됨). 아니면 null.
 * 화면 동작은 이 값으로 가르고, 글자는 {@link autoApprovalLabel} 로만 만든다.
 */
export function autoApprovalKind(r: { autoApproved?: boolean; status: string }): "APPROVED" | "CANCELLED" | null {
  if (!r.autoApproved) return null;
  if (r.status === "APPROVED" || r.status === "CANCEL_REQUESTED") return "APPROVED";
  if (r.status === "CANCELLED") return "CANCELLED";
  return null;
}

/**
 * 자동 승인 표시: 승인·취소대기는 "자동 승인", 취소는 "자동 취소"(취소가 설정에 따라 바로 승인됨). 아니면 null.
 */
export function autoApprovalLabel(r: { autoApproved?: boolean; status: string }): string | null {
  const kind = autoApprovalKind(r);
  if (kind === "APPROVED") return "자동 승인";
  if (kind === "CANCELLED") return "자동 취소";
  return null;
}

/** 목록의 처리자 칸: 이름, 없으면 "-". */
export function approverText(r: { approverName: string | null }): string {
  return r.approverName ?? "-";
}

/**
 * 경조사·공가 규정으로 신청한 건의 표시: "· 본인 결혼(규정 5일)", 달력일 기준이면 "· 부모상(규정 달력일 5일)".
 * 규정이 없으면 빈 문자열. 기준 안내 전체 문구는 {@link specialRuleTitle}(마우스 올림).
 */
export function formatSpecialRule(r: {
  specialRuleName?: string | null;
  specialRuleDays?: number | null;
  specialRuleDayBasis?: SpecialRuleDayBasis | null;
}): string {
  if (!r.specialRuleName) return "";
  const basis = r.specialRuleDayBasis === "CALENDAR_DAYS" ? "달력일 " : "";
  return r.specialRuleDays != null
    ? `· ${r.specialRuleName}(규정 ${basis}${formatDays(r.specialRuleDays)}일)`
    : `· ${r.specialRuleName}`;
}

/** 규정 이름에 마우스를 올리면 보이는 일수 기준: "근무일 기준(주말·공휴일 제외)". 기준을 모르면 undefined */
export function specialRuleTitle(r: { specialRuleDayBasis?: SpecialRuleDayBasis | null }): string | undefined {
  return r.specialRuleDayBasis ? DAY_BASIS_LABEL[r.specialRuleDayBasis] : undefined;
}
