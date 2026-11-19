import { Badge } from "@/components/ui/badge";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { TEXTAREA_CLASS } from "@/features/award/awardUi";
import { todayString } from "@/lib/dateFormat";
import {
  ABSENCE_CATEGORY_LABEL,
  ABSENCE_MAX_UNIT_LABEL,
  ABSENCE_STATUS_LABEL,
  type AbsenceStatus,
  type AbsenceType,
  type LeaveOfAbsence,
} from "@/types";

/** 휴직 화면들(내 휴가 › 휴직, 결재함 › 휴직 결재, 휴직 관리)이 함께 쓰는 표시와 입력 */

/** 사유·반려 사유·취소 사유의 최대 글자 수(서버 AbsenceDtos.REASON_MAX) */
export const ABSENCE_REASON_MAX = 500;

const STATUS_VARIANT: Record<AbsenceStatus, "default" | "success" | "warning" | "destructive" | "secondary"> = {
  PENDING: "warning",
  APPROVED: "success",
  REJECTED: "destructive",
  WITHDRAWN: "secondary",
  CANCELLED: "secondary",
};

/** 상태 배지: 확정은 강제 등록이면 "등록", 자동 승인이면 "자동 승인", 그 밖은 "승인" */
export function AbsenceStatusBadge({ absence }: { absence: LeaveOfAbsence }) {
  const label =
    absence.status === "APPROVED"
      ? absence.kind === "REGISTER"
        ? "등록"
        : absence.autoApproved
          ? "자동 승인"
          : ABSENCE_STATUS_LABEL.APPROVED
      : ABSENCE_STATUS_LABEL[absence.status];
  return (
    <Badge variant={STATUS_VARIANT[absence.status]} className="shrink-0">
      {label}
    </Badge>
  );
}

/** 종류 이름과 법정·약정 배지 한 줄 */
export function AbsenceTypeCell({ absence }: { absence: LeaveOfAbsence }) {
  return (
    <span className="flex min-w-0 items-center gap-2">
      <span className="truncate" title={absence.typeName}>
        {absence.typeName}
      </span>
      <Badge variant={absence.category === "STATUTORY" ? "default" : "secondary"} className="shrink-0">
        {ABSENCE_CATEGORY_LABEL[absence.category]}
      </Badge>
    </span>
  );
}

/** 처리 내용 한 줄: 누가 승인·반려·등록·취소했는지와 사유 */
export function absenceHandling(a: LeaveOfAbsence): string {
  switch (a.status) {
    case "CANCELLED":
      return `${a.cancelledByName ?? "-"} 취소${a.cancelReason ? ` · ${a.cancelReason}` : ""}`;
    case "REJECTED":
      return `${a.decidedByName ?? "-"} 반려${a.rejectReason ? ` · ${a.rejectReason}` : ""}`;
    case "APPROVED":
      if (a.kind === "REGISTER") return `${a.decidedByName ?? a.createdByName ?? "-"} 등록`;
      if (a.autoApproved) return "자동 승인";
      return `${a.decidedByName ?? "-"} 승인`;
    case "WITHDRAWN":
      return "신청자 철회";
    default:
      return "결재 대기";
  }
}

/** "2027-01-15 ~ 2028-07-14" (하루면 그 날짜만) */
export function absencePeriod(a: Pick<LeaveOfAbsence, "startDate" | "endDate">): string {
  return a.startDate === a.endDate ? a.startDate : `${a.startDate} ~ ${a.endDate}`;
}

/** 확인창용 요약: "홍길동 · 육아휴직 2027-01-15 ~ 2028-07-14 (547일)" */
export function absenceSummary(a: LeaveOfAbsence): string {
  return `${a.employeeName} · ${a.typeName} ${absencePeriod(a)} (${a.days}일)`;
}

/**
 * 일수 칸: "30일"과, 최대 기간이 "일"인 종류(가족돌봄휴직 연 90일)면 같은 해 같은 종류 합계
 * "올해 같은 종류 45일 사용"(서버가 결재 대기·휴직 목록에서만 보낸다. 이 휴직 제외, 결재 대기 포함).
 */
export function AbsenceDaysCell({ absence }: { absence: LeaveOfAbsence }) {
  const total = absence.sameTypeDaysInYear;
  if (total == null) return <>{absence.days}일</>;
  const year = absence.startDate.slice(0, 4);
  const label = `${year === todayString().slice(0, 4) ? "올해" : `${year}년`} 같은 종류 ${total}일 사용`;
  return (
    <span className="flex min-w-0 items-baseline gap-2">
      <span className="shrink-0">{absence.days}일</span>
      <span
        className="truncate text-xs text-muted-foreground"
        title={`${label} (이 휴직 제외, 결재 대기 포함, ${year}년 1월 1일 ~ 12월 31일)`}
      >
        {label}
      </span>
    </span>
  );
}

/** 최대 기간 표시: "한 번에 최대 18개월", "제한 없음" */
export function maxPeriodLabel(t: Pick<AbsenceType, "maxAmount" | "maxUnit">): string {
  return t.maxAmount != null && t.maxUnit ? `한 번에 최대 ${t.maxAmount}${ABSENCE_MAX_UNIT_LABEL[t.maxUnit]}` : "제한 없음";
}

// --- 날짜 계산(서버와 같은 규칙). 시간대 영향이 없게 UTC 자정으로 계산한다 ---

const DAY_MS = 24 * 60 * 60 * 1000;
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

function toUtc(date: string): number {
  const [y, m, d] = date.split("-").map(Number);
  return Date.UTC(y, m - 1, d);
}

function fromUtc(ms: number): string {
  return new Date(ms).toISOString().slice(0, 10);
}

/** 날짜 입력이 다 채워졌는지(입력 중인 빈 값·이상한 값이 아닌지) */
export function isDate(text: string): boolean {
  return DATE_RE.test(text) && !Number.isNaN(toUtc(text));
}

export function addDays(date: string, days: number): string {
  return fromUtc(toUtc(date) + days * DAY_MS);
}

/** 시작일·종료일을 포함한 달력일 수 */
export function calendarDays(start: string, end: string): number {
  return Math.round((toUtc(end) - toUtc(start)) / DAY_MS) + 1;
}

/**
 * 한 번 신청의 마지막 날(서버 LeaveOfAbsenceService.maxEndOf). 제한 없으면 null.
 * 일 N: 시작일 + (N − 1)일. 개월 N: N개월 뒤 같은 날의 전날, 그 달에 같은 날이 없으면 그 달 말일.
 */
export function maxEndOf(t: Pick<AbsenceType, "maxAmount" | "maxUnit">, start: string): string | null {
  if (t.maxAmount == null || !t.maxUnit) return null;
  if (t.maxUnit === "DAYS") return addDays(start, t.maxAmount - 1);
  const [y, m, d] = start.split("-").map(Number);
  const monthIndex = m - 1 + t.maxAmount;
  const lastDay = new Date(Date.UTC(y, monthIndex + 1, 0)).getUTCDate();
  if (d > lastDay) return fromUtc(Date.UTC(y, monthIndex, lastDay));
  return addDays(fromUtc(Date.UTC(y, monthIndex, d)), -1);
}

/** 휴직 신청·강제 등록 입력 값 */
export interface AbsenceFormValues {
  typeId: string;
  startDate: string;
  endDate: string;
  reason: string;
}

export const EMPTY_ABSENCE_FORM: AbsenceFormValues = { typeId: "", startDate: "", endDate: "", reason: "" };

/**
 * 보내기 전에 화면에서 막을 것(서버도 같은 검사를 한다). 문제가 없으면 null.
 *
 * @param minStart 이 날보다 앞선 시작일은 안 된다(사원 신청 = 오늘, 강제 등록 = 입사일)
 */
export function absenceFormProblem(
  values: AbsenceFormValues,
  type: AbsenceType | undefined,
  minStart: { date: string; message: string } | null,
): string | null {
  if (!type) return "휴직 종류를 고르세요.";
  if (!isDate(values.startDate) || !isDate(values.endDate)) return "시작일과 종료일을 입력하세요.";
  if (minStart && values.startDate < minStart.date) return minStart.message;
  if (values.endDate < values.startDate) return "종료일은 시작일과 같거나 뒤여야 합니다.";
  const maxEnd = maxEndOf(type, values.startDate);
  if (maxEnd && values.endDate > maxEnd) {
    return `${type.name}은(는) ${maxPeriodLabel(type)}까지 신청할 수 있습니다(${maxEnd}까지).`;
  }
  if (type.reasonRequired && !values.reason.trim()) return `${type.name}은(는) 사유를 입력해야 합니다.`;
  return null;
}

/**
 * 종류·기간·사유 입력(사원 신청 창과 인사관리자 강제 등록 창이 같이 쓴다). 종류를 고르면 구분·최대 기간·연차 계산을,
 * 날짜를 넣으면 기간 일수와 이 시작일로 신청할 수 있는 마지막 날을 바로 보여 준다.
 *
 * @param minStart 시작일 입력의 최소값(사원 신청 = 오늘). 강제 등록은 지난 날짜도 되므로 비운다
 */
export function AbsenceFields({
  idPrefix,
  types,
  values,
  onChange,
  minStart,
}: {
  idPrefix: string;
  types: AbsenceType[];
  values: AbsenceFormValues;
  onChange: (next: AbsenceFormValues) => void;
  minStart?: string;
}) {
  const type = types.find((t) => String(t.id) === values.typeId);
  const set = (patch: Partial<AbsenceFormValues>) => onChange({ ...values, ...patch });
  const datesReady = isDate(values.startDate) && isDate(values.endDate);
  const maxEnd = type && isDate(values.startDate) ? maxEndOf(type, values.startDate) : null;
  const overMax = !!maxEnd && datesReady && values.endDate > maxEnd;
  const reversed = datesReady && values.endDate < values.startDate;

  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <Label htmlFor={`${idPrefix}-type`}>휴직 종류</Label>
        {types.length === 0 ? (
          <p className="text-sm text-muted-foreground">휴직 종류가 없습니다. 인사관리자에게 문의하세요.</p>
        ) : (
          <Select value={values.typeId} onValueChange={(v) => set({ typeId: v })}>
            <SelectTrigger id={`${idPrefix}-type`}>
              <SelectValue placeholder="종류를 고르세요" />
            </SelectTrigger>
            <SelectContent>
              {types.map((t) => (
                <SelectItem key={t.id} value={String(t.id)}>
                  {t.name} ({ABSENCE_CATEGORY_LABEL[t.category]} · {maxPeriodLabel(t)})
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        )}
        {type && (
          <p className="text-xs text-muted-foreground">
            {type.countsAsAttendance
              ? "휴직 기간도 출근으로 보아 다음 연차가 줄지 않습니다."
              : "휴직한 근무일 비율만큼 다음 연차가 줄어듭니다."}
          </p>
        )}
      </div>

      <div className="space-y-2">
        <Label id={`${idPrefix}-period`}>기간</Label>
        <div role="group" aria-labelledby={`${idPrefix}-period`} className="flex items-center gap-2">
          <Input
            type="date"
            aria-label="시작일"
            min={minStart}
            value={values.startDate}
            onChange={(e) => set({ startDate: e.target.value })}
          />
          <span className="text-muted-foreground">~</span>
          <Input
            type="date"
            aria-label="종료일(마지막 휴직일)"
            min={values.startDate || minStart}
            max={maxEnd ?? undefined}
            value={values.endDate}
            onChange={(e) => set({ endDate: e.target.value })}
          />
        </div>
        <div className="space-y-0.5 text-xs">
          {datesReady && !reversed && (
            <p className={overMax ? "text-destructive" : "text-muted-foreground"}>
              {calendarDays(values.startDate, values.endDate)}일 (시작일·종료일 포함, 주말·공휴일 포함) · 복직일{" "}
              {addDays(values.endDate, 1)}
            </p>
          )}
          {reversed && <p className="text-destructive">종료일은 시작일과 같거나 뒤여야 합니다.</p>}
          {type && maxEnd && (
            <p className={overMax ? "text-destructive" : "text-muted-foreground"}>
              {maxPeriodLabel(type)}: 이 시작일이면 {maxEnd}까지 신청할 수 있습니다.
            </p>
          )}
          {type && !maxEnd && <p className="text-muted-foreground">최대 기간 제한이 없는 종류입니다.</p>}
        </div>
      </div>

      <div className="space-y-2">
        <Label htmlFor={`${idPrefix}-reason`}>
          사유{" "}
          {type?.reasonRequired ? <span className="text-destructive">*</span> : <span className="text-muted-foreground">(선택)</span>}
        </Label>
        <textarea
          id={`${idPrefix}-reason`}
          rows={3}
          maxLength={ABSENCE_REASON_MAX}
          value={values.reason}
          onChange={(e) => set({ reason: e.target.value })}
          className={TEXTAREA_CLASS}
        />
      </div>
    </div>
  );
}
