import { useQuery } from "@tanstack/react-query";
import { Loader2 } from "lucide-react";
import { extractErrorMessage } from "@/api/client";
import { Badge } from "@/components/ui/badge";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { TABLE_HEADER_ROW } from "@/components/ui/table";
import { TEXTAREA_CLASS } from "@/features/award/awardUi";
import { todayString } from "@/lib/dateFormat";
import { formatDays, formatLeaveAmount } from "@/lib/leaveFormat";
import { cn } from "@/lib/utils";
import {
  ABSENCE_ABSOLUTE_MAX_YEARS,
  ABSENCE_CATEGORY_LABEL,
  ABSENCE_DEFAULT_MAX_YEARS,
  ABSENCE_MAX_UNIT_LABEL,
  ABSENCE_STATUS_LABEL,
  LEAVE_STATUS_LABEL,
  type AbsenceAccrualImpact,
  type AbsenceAccrualItem,
  type AbsenceImpact,
  type AbsenceImpactAction,
  type AbsenceImpactItem,
  type AbsenceStatus,
  type AbsenceType,
  type LeaveOfAbsence,
} from "@/types";

/** 휴직 화면들(내 휴가 › 휴직, 관리 › 휴직 결재, 휴직 관리)이 함께 쓰는 표시와 입력 */

/** 사유·반려 사유·취소 사유의 최대 글자 수(서버 AbsenceDtos.REASON_MAX) */
export const ABSENCE_REASON_MAX = 500;

const STATUS_VARIANT: Record<AbsenceStatus, "default" | "success" | "warning" | "destructive" | "secondary"> = {
  PENDING: "warning",
  APPROVED: "success",
  REJECTED: "destructive",
  WITHDRAWN: "secondary",
  CANCELLED: "secondary",
};

/** 상태 배지: 확정은 직접 등록이면 "등록", 자동 승인이면 "자동 승인", 그 밖은 "승인" */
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

/**
 * 최대 기간 표시: "한 번에 최대 18개월". 최대 기간을 비운 종류는 "한 번에 최대 10년(기본)"(2026-11-20 사용자 결정,
 * 서버 LeaveOfAbsenceService.typeMaxEnd)
 */
export function maxPeriodLabel(t: Pick<AbsenceType, "maxAmount" | "maxUnit">): string {
  return t.maxAmount != null && t.maxUnit
    ? `한 번에 최대 ${t.maxAmount}${ABSENCE_MAX_UNIT_LABEL[t.maxUnit]}`
    : `한 번에 최대 ${ABSENCE_DEFAULT_MAX_YEARS}년(기본)`;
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
 * 이 종류로 한 번에 신청할 수 있는 마지막 날(서버 LeaveOfAbsenceService.typeMaxEnd). 최대 기간을 비운 종류는 10년(120개월).
 * 일 N: 시작일 + (N − 1)일. 개월 N: N개월 뒤 같은 날의 전날, 그 달에 같은 날이 없으면 그 달 말일.
 */
export function maxEndOf(t: Pick<AbsenceType, "maxAmount" | "maxUnit">, start: string): string {
  if (t.maxAmount == null || !t.maxUnit) return endAfterMonths(start, ABSENCE_DEFAULT_MAX_YEARS * 12);
  if (t.maxUnit === "DAYS") return addDays(start, t.maxAmount - 1);
  return endAfterMonths(start, t.maxAmount);
}

/**
 * 종류가 지워진 휴직의 마지막 날: 한 건 절대 상한 10년(서버 LeaveOfAbsenceService.requireWithinAbsoluteMax,
 * 2026-11-20 사용자 결정(점검 L1): 모두 10년)
 */
export function absoluteMaxEndOf(start: string): string {
  return endAfterMonths(start, ABSENCE_ABSOLUTE_MAX_YEARS * 12);
}

/** 시작일 포함 months 개월의 마지막 날(서버 maxEndOf 의 개월 계산, 민법 제160조) */
function endAfterMonths(start: string, months: number): string {
  const [y, m, d] = start.split("-").map(Number);
  const monthIndex = m - 1 + months;
  const lastDay = new Date(Date.UTC(y, monthIndex + 1, 0)).getUTCDate();
  if (d > lastDay) return fromUtc(Date.UTC(y, monthIndex, lastDay));
  return addDays(fromUtc(Date.UTC(y, monthIndex, d)), -1);
}

/** 휴직 신청·직접 등록 입력 값 */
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
 * @param minStart 이 날보다 앞선 시작일은 안 된다(사원 신청 = 오늘, 직접 등록 = 입사일)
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
 * 종류·기간·사유 입력(사원 신청 창과 인사관리자 직접 등록 창이 같이 쓴다). 종류를 고르면 구분·최대 기간·연차 계산을,
 * 날짜를 넣으면 기간 일수와 이 시작일로 신청할 수 있는 마지막 날을 바로 보여 준다.
 *
 * @param minStart 시작일 입력의 최소값(사원 신청 = 오늘). 직접 등록은 지난 날짜도 되므로 비운다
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
          )}        </div>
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

// --- 확정되면 겹치는 휴가 처리 미리보기(휴직 결정 7) ---

const IMPACT_ACTION_LABEL: Record<AbsenceImpactAction, string> = {
  REJECT: "자동 반려",
  CANCEL: "자동 취소 · 연차 돌려줌",
  NONE: "그대로 둠",
};

/**
 * 겹치는 휴가 미리보기를 받는다. 키를 ["absences", ...] 아래에 둬 휴직·휴가가 바뀌면(invalidateAbsenceData, 실시간 갱신)
 * 함께 새로 받는다. enabled 가 아니면(날짜를 다 넣기 전 등) 요청하지 않는다.
 */
export function useAbsenceImpact(key: unknown[], fetcher: () => Promise<AbsenceImpact>, enabled: boolean) {
  return useQuery({ queryKey: ["absences", "impact", ...key], queryFn: fetcher, enabled, staleTime: 0 });
}

/** 반려·취소될 휴가 수 */
export function impactCounts(impact: AbsenceImpact | undefined) {
  const affected = impact?.affected ?? [];
  const rejected = affected.filter((i) => i.action === "REJECT").length;
  const cancelled = affected.filter((i) => i.action === "CANCEL").length;
  return { rejected, cancelled, total: rejected + cancelled };
}

/** 확인 창에 덧붙일 한 줄: "겹치는 휴가 3건(반려 1 · 취소 2)을 처리합니다. 취소한 휴가의 연차는 돌려줍니다." */
export function impactConfirmLine(impact: AbsenceImpact | undefined): string | null {
  const { rejected, cancelled, total } = impactCounts(impact);
  if (total === 0) return null;
  return `겹치는 휴가 ${total}건(반려 ${rejected} · 취소 ${cancelled})을 함께 처리합니다. 취소한 휴가의 연차는 돌려줍니다.`;
}

/**
 * 겹치는 휴가 표(AbsenceImpactSection)를 담는 창의 DialogContent 에 붙이는 클래스. 창은 grid 라 열 폭이 안쪽 내용의 최소
 * 폭까지 늘어나서, 표의 한 줄짜리 칸(기간·시간차)이 길면 창 전체가 가로로 밀리고 오른쪽 글·버튼이 잘렸다(UI 점검 S23-09).
 * 열을 창 폭에 고정해 창은 가로로 밀리지 않고 표만 자기 상자 안에서 좌우로 밀리게 한다.
 */
export const IMPACT_DIALOG_GRID = "grid-cols-[minmax(0,1fr)]";

/**
 * 휴직이 확정되면(승인·직접 등록·연장) 겹치는 휴가가 어떻게 되는지: 반려·취소될 휴가 표와, 오늘 전에 시작해 그대로 두는
 * 휴가(이미 지난 휴가) 표. 서버가 실제 처리와 같은 계산으로 준다.
 *
 * @param when "승인하면", "등록하면", "연장하면"
 */
export function AbsenceImpactSection({
  impact,
  loading,
  error,
  when,
}: {
  impact: AbsenceImpact | undefined;
  loading: boolean;
  error?: unknown;
  when: string;
}) {
  if (loading) {
    return (
      <p className="flex items-center gap-2 text-sm text-muted-foreground">
        <Loader2 className="h-4 w-4 animate-spin" /> 겹치는 휴가를 확인하는 중…
      </p>
    );
  }
  if (error) return <p className="text-sm text-destructive">{extractErrorMessage(error)}</p>;
  if (!impact) return null;
  const { rejected, cancelled, total } = impactCounts(impact);
  return (
    <div className="space-y-3">
      <section className="space-y-2">
        <h3 className="text-sm font-semibold">
          {when} 처리되는 휴가 {total}건
          {total > 0 && (
            <span className="ml-2 font-normal text-muted-foreground">
              (자동 반려 {rejected}건 · 자동 취소 {cancelled}건)
            </span>
          )}
        </h3>
        {total === 0 ? (
          <p className="text-sm text-muted-foreground">휴직 기간과 겹쳐 반려·취소될 휴가가 없습니다.</p>
        ) : (
          <>
            <ImpactTable items={impact.affected} />
            <p className="text-xs text-muted-foreground">
              일부 날짜만 겹쳐도 신청 건 전체를 처리하고, 취소한 휴가의 연차는 돌려줍니다. 휴직을 앞당기거나 취소해도 처리한
              휴가는 되살아나지 않습니다. 당사자에게 알림과 메일이 갑니다.
            </p>
          </>
        )}
      </section>
      {impact.kept.length > 0 && (
        <section className="space-y-2">
          <h3 className="text-sm font-semibold">그대로 두는 휴가 (이미 지난 휴가) {impact.kept.length}건</h3>
          <ImpactTable items={impact.kept} />
          <p className="text-xs text-muted-foreground">이미 지난 날짜의 휴가라 그대로 둡니다.</p>
        </section>
      )}
      <AbsenceAccrualSection accrual={impact.accrual} />
    </div>
  );
}

// --- 연차 계산 영향 미리보기(휴직 결정 8) ---

/**
 * 지급 한 줄: "2027-03-01 연차 15일 → 11.935일 (−3.065일)", "2026-12-01 월차 없음",
 * 월차가 다시 생기면 "2026-12-01 월차 1일 (다시 생김)"
 */
export function accrualItemText(i: AbsenceAccrualItem): string {
  if (i.kind === "MONTHLY") {
    return i.after < i.before ? `${i.date} 월차 없음` : `${i.date} 월차 ${formatDays(i.after)}일 (다시 생김)`;
  }
  const sign = i.change < 0 ? "−" : "+";
  return `${i.date} 연차 ${formatDays(i.before)}일 → ${formatDays(i.after)}일 (${sign}${formatDays(Math.abs(i.change))}일)`;
}

/**
 * 휴직 때문에 언제 몇 일씩 연차·월차가 달라지는지(서버가 실제 부여와 같은 계산으로 준다). 비율 차감 종류만 줄고,
 * 출근 인정 종류는 "연차 계산에 영향 없음" 한 줄. accrual 이 없으면(종류를 고르기 전) 아무것도 보이지 않는다.
 */
export function AbsenceAccrualSection({ accrual }: { accrual: AbsenceAccrualImpact | null | undefined }) {
  if (!accrual) return null;
  if (!accrual.reduces) {
    return <p className="text-xs text-muted-foreground">출근 인정 휴직이라 연차 계산에 영향 없음</p>;
  }
  if (accrual.items.length === 0) {
    return <p className="text-xs text-muted-foreground">이 기간으로는 연차·월차 지급이 달라지지 않습니다.</p>;
  }
  return (
    <section className="space-y-1">
      <h3 className="text-sm font-semibold">연차 지급 변화 (비율 차감)</h3>
      <ul className="list-disc space-y-0.5 pl-5 text-sm">
        {accrual.items.map((i) => (
          <li key={`${i.kind}-${i.date}`} className={i.change < 0 ? "text-destructive" : undefined}>
            {accrualItemText(i)}
          </li>
        ))}
      </ul>
      <p className="text-xs text-muted-foreground">
        이미 받은 연차는 줄지 않고 다음 기산일 연차가 휴직한 근무일 비율만큼 줄며, 휴직 근무일이 낀 달은 월차가 없습니다.
        아직 등록되지 않은 앞날 공휴일은 근무일로 셉니다.
      </p>
    </section>
  );
}

function ImpactTable({ items }: { items: AbsenceImpactItem[] }) {
  return (
    // 칸은 늘 한 줄로 두고(PC 에서도 "경조사휴가"가 글자마다 꺾이지 않게), 창보다 넓으면 이 상자 안에서만 좌우로 밀어 본다.
    // 창 자체가 넓어지지 않게 이 표를 담는 창에는 IMPACT_DIALOG_GRID 를 붙인다
    <div className="max-h-48 overflow-auto rounded-md border">
      <table className="w-full whitespace-nowrap text-sm">
        <thead className={cn("sticky top-0 text-xs", TABLE_HEADER_ROW)}>
          <tr>
            <th className="px-3 py-1.5 text-left font-medium">종류</th>
            <th className="px-3 py-1.5 text-left font-medium">기간</th>
            <th className="px-3 py-1.5 text-left font-medium">일수</th>
            <th className="px-3 py-1.5 text-left font-medium">상태</th>
            <th className="px-3 py-1.5 text-left font-medium">처리</th>
          </tr>
        </thead>
        <tbody className="divide-y">
          {items.map((i) => (
            <tr key={i.requestId}>
              <td className="px-3 py-1.5">{i.leaveTypeName}</td>
              <td className="whitespace-nowrap px-3 py-1.5">
                {i.startDate === i.endDate ? i.startDate : `${i.startDate} ~ ${i.endDate}`}
              </td>
              <td className="whitespace-nowrap px-3 py-1.5">{formatLeaveAmount(i)}</td>
              <td className="px-3 py-1.5">{LEAVE_STATUS_LABEL[i.status]}</td>
              <td className="px-3 py-1.5">
                <Badge variant={i.action === "NONE" ? "secondary" : "destructive"}>{IMPACT_ACTION_LABEL[i.action]}</Badge>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
