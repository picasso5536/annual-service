import { useEffect, useId, useMemo, useState } from "react";
import { useMutation, useQueries, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import {
  leaveApi,
  type ApprovalRoute,
  type LeaveEligibility,
  type LeaveManyEligibility,
  type LeaveRequestCreateMany,
} from "@/api/leave";
import { DAY_BASIS_LABEL, HALF_DAY_LABEL, type HalfDayPart, type LeaveType } from "@/types";
import { Label } from "@/components/ui/label";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import TimeSelect from "@/components/TimeSelect";
import { extractErrorMessage } from "@/api/client";
import { formatDays, REASON_MAX } from "@/lib/leaveFormat";
import { spanParam, useSpecialRuleAutoDates, type DateSpan } from "@/lib/dateSpans";
import { cn } from "@/lib/utils";
import { TEXTAREA_CLASS } from "@/features/award/awardUi";
import { useAuthStore } from "@/store/auth";

/**
 * 캘린더 패널에서 마지막으로 고른 휴가 종류(id 만 저장). 직원마다 따로 기억한다: 브라우저에 하나만 두면 공용 PC 에서
 * 다음 사람의 신청 칸에 앞사람이 고른 종류(예: 병가)가 미리 골라져 보인다(2026-10-30).
 */
const LAST_TYPE_KEY_PREFIX = "annualLeave.lastLeaveTypeId";

function lastTypeKey(employeeId: number): string {
  return `${LAST_TYPE_KEY_PREFIX}.${employeeId}`;
}

function readLastTypeId(employeeId: number | undefined): string {
  try {
    // 예전에 사람 구분 없이 남긴 값은 누구 것인지 모르므로 지운다
    localStorage.removeItem(LAST_TYPE_KEY_PREFIX);
    return employeeId == null ? "" : (localStorage.getItem(lastTypeKey(employeeId)) ?? "");
  } catch {
    return "";
  }
}

function writeLastTypeId(employeeId: number | undefined, id: string) {
  if (employeeId == null) return;
  try {
    localStorage.setItem(lastTypeKey(employeeId), id);
  } catch {
    // 저장소를 쓸 수 없는 환경(사생활 보호 모드 등)이면 기억하지 않는다
  }
}

/** 마지막 글자에 받침이 있는지(한글이 아니면 받침 없음으로 본다). */
function hasFinalConsonant(word: string): boolean {
  const code = word.charCodeAt(word.length - 1) - 0xac00;
  return code >= 0 && code <= 11171 && code % 28 !== 0;
}
const topicParticle = (word: string) => (hasFinalConsonant(word) ? "은" : "는");
const objectParticle = (word: string) => (hasFinalConsonant(word) ? "을" : "를");

/**
 * 신청 화면의 결재 안내. 어느 경우든 인사관리자도 결재할 수 있지만 화면에는 담당자만 적는다(2026-10-22 사용자 요청).
 */
function approvalRouteText(route: ApprovalRoute): string {
  switch (route.approverKind) {
    case "LEAD":
      return `결재 담당: 팀장 ${route.leadName ?? "-"}님`;
    case "HR":
      return "결재 담당: 인사관리자";
    case "SELF":
      return "결재 담당: 본인 승인 가능(자가 승인)";
  }
}

/** 0.5일 경조사·공가 규정(예: 생일)의 오전·오후 선택. 휴가 직접 등록 창도 같이 쓴다. */
export function HalfDayPartSelect({
  value,
  onChange,
}: {
  value: HalfDayPart | "";
  onChange: (v: HalfDayPart) => void;
}) {
  const id = useId();
  return (
    <div className="space-y-2">
      <Label htmlFor={id}>오전·오후</Label>
      <Select value={value} onValueChange={(v) => onChange(v as HalfDayPart)}>
        <SelectTrigger id={id}>
          <SelectValue placeholder="오전·오후 선택" />
        </SelectTrigger>
        <SelectContent>
          {(["AM", "PM"] as HalfDayPart[]).map((p) => (
            <SelectItem key={p} value={p}>
              {HALF_DAY_LABEL[p]} 반차
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
    </div>
  );
}

export interface LeaveRequestFormOptions {
  /** 고른 날짜의 이어진 묶음(묶음마다 신청 한 건). 반차·시간차는 첫 날짜 하나만 보낸다 */
  spans: DateSpan[];
  /** 마지막으로 고른 휴가 종류를 브라우저에 기억해 기본값으로 쓴다(캘린더 패널) */
  rememberType?: boolean;
  /** warning: 신청은 됐지만 결재할 인사관리자가 없는 경우 등의 안내(없으면 null) */
  onSaved: (warning?: string | null) => void;
  /** 경조사·공가 규정을 처음 고를 때 시작일부터 규정 일수만큼 근무일을 자동으로 고른다: 고른 날짜를 호출하는 쪽에 넣는다 */
  onAutoDates?: (dates: string[], spans: DateSpan[]) => void;
}

export type LeaveRequestFormState = ReturnType<typeof useLeaveRequestForm>;

/**
 * 휴가 신청 입력·검증 상태. "내 휴가" 신청 다이얼로그와 캘린더 신청 패널이 함께 쓴다.
 * 날짜(이어진 묶음)는 호출하는 쪽이 관리하고, 부분 휴가(반차·시간차)면 첫 날짜 하나만 보낸다.
 * 묶음이 여럿이면 신청이 여러 건 생기고, 하나라도 규칙에 걸리면 아무것도 신청하지 않는다(서버).
 */
export function useLeaveRequestForm({ spans, rememberType, onSaved, onAutoDates }: LeaveRequestFormOptions) {
  const start = spans[0]?.startDate ?? "";
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const { data: types = [] } = useQuery({ queryKey: ["leaveTypes", "active"], queryFn: leaveApi.activeTypes });
  const employeeId = useAuthStore((s) => s.user?.id);
  const [typeId, setTypeIdState] = useState<string>(() => (rememberType ? readLastTypeId(employeeId) : ""));
  const [reason, setReason] = useState("");
  const [hours, setHours] = useState<string>("");
  // 시간차 시작 시각 "HH:mm"(2026-10-23). 끝 시각은 서버가 정해 미리보기로 알려 준다
  const [startTime, setStartTime] = useState<string>("");
  const [specialRuleId, setSpecialRuleId] = useState<string>("");
  const [halfDayPart, setHalfDayPart] = useState<HalfDayPart | "">("");

  const setTypeId = (id: string) => {
    setTypeIdState(id);
    if (rememberType && id) writeLastTypeId(employeeId, id);
  };

  const { data: route } = useQuery({ queryKey: ["approvalRoute"], queryFn: leaveApi.approvalRoute });

  const usableTypes = useMemo(() => types.filter((t) => t.policyEnabled), [types]);
  const selectedType: LeaveType | undefined = useMemo(
    () => usableTypes.find((t) => String(t.id) === typeId),
    [usableTypes, typeId],
  );
  // 경조사·공가 규정이 연결된 종류는 규정 하나를 반드시 선택해야 한다
  const specialRules = selectedType?.specialRules ?? [];
  const needsRule = specialRules.length > 0;
  // 1일 미만 규정(예: 생일 0.5일)은 오전·오후 반차로만 신청한다
  const selectedRule = specialRules.find((r) => String(r.id) === specialRuleId);
  const halfDayRule = !!selectedRule && selectedRule.days < 1;
  const calendarRule = selectedRule?.dayBasis === "CALENDAR_DAYS";
  useSpecialRuleAutoDates(start, specialRuleId, selectedRule?.days, spans, onAutoDates, calendarRule);
  // 종일이 아닌 종류(반차·시간차)와 반일 규정은 하루만 신청할 수 있다
  const isPartial = (!!selectedType && selectedType.portion !== "FULL") || halfDayRule;
  const isHourly = selectedType?.portion === "HOURLY";
  const sendSpans: DateSpan[] = isPartial ? (start ? [{ startDate: start, endDate: start }] : []) : spans;
  const spansKey = sendSpans.map(spanParam).join(",");
  const sentHalfDay = halfDayRule && halfDayPart ? halfDayPart : undefined;

  // 기억해 둔 종류가 더 이상 쓸 수 없는 종류면(정책 변경 등) 선택하지 않은 상태로 둔다
  useEffect(() => {
    if (types.length > 0 && typeId && !selectedType) setTypeIdState("");
  }, [types.length, typeId, selectedType]);

  // 병가처럼 잔여 연차 소진 후 쓰는 종류는 목록을 열기 전에 신청 가능 여부를 미리 조회해,
  // 불가하면 드롭다운에서 회색으로 표시하고 선택할 수 없게 한다.
  const restrictedTypes = useMemo(() => usableTypes.filter((t) => t.requiresAnnualExhausted), [usableTypes]);
  const restrictedEligibility = useQueries({
    queries: restrictedTypes.map((t) => ({
      queryKey: ["eligibility", String(t.id), start],
      queryFn: () => leaveApi.eligibility(t.id, start || undefined),
    })),
  });
  const blockedReasons = new Map<number, string>();
  const blockedNames: string[] = [];
  let blockedRemaining: number | null = null;
  restrictedTypes.forEach((t, i) => {
    const e = restrictedEligibility[i]?.data;
    if (e && !e.allowed) {
      blockedReasons.set(t.id, e.reason ?? "지금은 신청할 수 없습니다.");
      blockedNames.push(t.name);
      blockedRemaining = e.remainingDays;
    }
  });
  // 불가 사유는 종류마다 같은 조건이라 한 줄로 합쳐 보여 준다(예: "병가는 …")
  const blockedHint = (() => {
    if (blockedNames.length === 0) return null;
    const names = blockedNames.join("·");
    if (blockedRemaining !== null && blockedRemaining >= 1) {
      return `${names}${topicParticle(names)} 잔여 연차를 1일 미만으로 모두 사용한 뒤 신청할 수 있습니다. (현재 잔여 ${formatDays(blockedRemaining)}일)`;
    }
    return `결재 대기 중인 연차·반차 신청이 있어 ${names}${objectParticle(names)} 신청할 수 없습니다. 대기 중인 신청이 처리된 뒤 신청해 주세요.`;
  })();

  // 신청 미리보기: 신청과 같은 계산으로 근무일·차감·신청 후 잔여와 불가 사유를 받는다.
  // 시간차는 시간을 고르기 전에도 가장 짧은 1시간으로 미리 물어 날짜 때문에 안 되는 경우(겹침 등)를 바로 알려 준다.
  // 1시간에 안 되면 더 긴 시간도 안 된다. 차감 요약은 시간을 고른 뒤에만 보여 준다.
  const previewHours = isHourly ? Number(hours || "1") : undefined;
  // 시작 시각을 고르기 전에는 시각 없이 묻고(날짜 겹침만), 고른 뒤에는 반차·다른 시간차와 시각이 겹치는지까지 본다
  const sentStartTime = isHourly && startTime ? startTime : undefined;
  const previewEnabled = !!selectedType && sendSpans.length > 0 && (!halfDayRule || !!halfDayPart);
  const { data: preview, isFetching: previewLoading } = useQuery({
    queryKey: ["leavePreview", typeId, spansKey, previewHours, specialRuleId, sentHalfDay, sentStartTime],
    queryFn: () =>
      leaveApi.previewMany({
        leaveTypeId: Number(typeId),
        spans: sendSpans,
        hours: previewHours,
        specialRuleId: specialRuleId ? Number(specialRuleId) : undefined,
        halfDayPart: sentHalfDay,
        startTime: sentStartTime,
      }),
    enabled: previewEnabled,
    placeholderData: (prev) => prev,
  });
  const eligibility = previewEnabled ? preview : undefined;
  const notAllowed = !!eligibility && !eligibility.allowed;

  // 시작일을 바꿔(연도가 달라지는 등) 선택해 둔 종류가 불가해지면 선택을 해제한다
  const selectedBlocked = !!selectedType && blockedReasons.has(selectedType.id);
  useEffect(() => {
    if (selectedBlocked) setTypeIdState("");
  }, [selectedBlocked]);

  // 종류를 바꾸면 규정 선택을, 규정을 바꾸면 오전·오후 선택을 초기화한다
  useEffect(() => {
    setSpecialRuleId("");
  }, [typeId]);
  useEffect(() => {
    setHalfDayPart("");
  }, [typeId, specialRuleId]);

  const save = useMutation({
    mutationFn: () => {
      const body: LeaveRequestCreateMany = {
        leaveTypeId: Number(typeId),
        spans: sendSpans,
        reason: reason || undefined,
        hours: isHourly ? Number(hours) : undefined,
        specialRuleId: needsRule ? Number(specialRuleId) : undefined,
        halfDayPart: sentHalfDay,
        startTime: sentStartTime,
      };
      return leaveApi.createMany(body);
    },
    onSuccess: (created) => {
      const warning = created.find((r) => r.requestWarning)?.requestWarning ?? null;
      // 팀 자동 승인 설정이 켜져 있으면 신청과 함께 승인된다(승인 검사에 걸린 건은 결재 대기로 남음)
      const autoCount = created.filter((r) => r.autoApproved).length;
      const autoNote =
        autoCount === 0
          ? null
          : autoCount === created.length
            ? "자동 승인 설정으로 인해 자동승인 되었습니다."
            : `${autoCount}건은 자동 승인 설정으로 인해 자동승인 되었고, 나머지는 결재 대기입니다.`;
      toast({
        title: created.length > 1 ? `휴가 ${created.length}건을 신청했습니다.` : "휴가를 신청했습니다.",
        description: [autoNote, warning].filter(Boolean).join(" ") || undefined,
        variant: warning ? "default" : "success",
      });
      // 신청한 화면(내 휴가·대시보드·캘린더)과 상관없이 같은 목록을 새로 받는다
      invalidateLeaveData(qc);
      onSaved(warning);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  // 규정 최대 일수보다 적게 고르면 신청 전에 한 번 더 묻는다(2026-11-27 사용자 요청). 같거나 넘으면(넘으면 서버가 막음) 바로 신청
  const submit = async () => {
    const requested = shortOfRule(selectedRule, halfDayRule, eligibility);
    if (selectedRule && requested != null) {
      const ok = await confirm({
        title: "신청 일수 확인",
        warning: `${selectedRule.name} 규정의 최대 휴가일은 ${formatDays(selectedRule.days)}일입니다. 정말 ${formatDays(requested)}일만 신청하시겠습니까?`,
        confirmText: "신청",
        cancelText: "돌아가기",
      });
      if (!ok) return;
    }
    save.mutate();
  };

  const canSubmit =
    !!selectedType &&
    sendSpans.length > 0 &&
    !save.isPending &&
    !previewLoading &&
    !!eligibility &&
    !notAllowed &&
    (!isHourly || (!!hours && !!startTime)) &&
    (!needsRule || !!specialRuleId) &&
    (!halfDayRule || !!halfDayPart);

  return {
    sendSpans,
    usableTypes,
    typeId,
    setTypeId,
    selectedType,
    isPartial,
    isHourly,
    blockedReasons,
    blockedHint,
    specialRules,
    needsRule,
    specialRuleId,
    setSpecialRuleId,
    selectedRule,
    calendarRule,
    halfDayRule,
    halfDayPart,
    setHalfDayPart,
    hours,
    setHours,
    startTime,
    setStartTime,
    reason,
    setReason,
    eligibility,
    notAllowed,
    route,
    canSubmit,
    isSaving: save.isPending,
    submit,
  };
}

/**
 * 경조사·공가 규정의 최대 일수보다 적게 고른 신청이면 그 일수, 아니면 null(확인 없이 신청).
 * 일수는 서버 미리보기 값(근무일 기준 규정은 근무일, 달력일 기준은 주말·공휴일 포함)이고, 0.5일 규정은 늘 규정 일수와 같다.
 */
function shortOfRule(
  rule: { days: number } | undefined,
  halfDayRule: boolean,
  eligibility: LeaveManyEligibility | undefined,
): number | null {
  if (!rule || halfDayRule || !eligibility?.allowed) return null;
  const requested = eligibility.items.reduce((s, e) => s + (e.workdays ?? 0), 0);
  return requested > 0 && requested < rule.days ? requested : null;
}

/**
 * 휴가 신청 입력 칸. 날짜 영역은 화면마다 달라(다이얼로그는 날짜 입력, 캘린더 패널은 선택 요약) dates 로 받는다.
 */
export function LeaveRequestFields({ form, dates }: { form: LeaveRequestFormState; dates: React.ReactNode }) {
  const {
    usableTypes,
    typeId,
    setTypeId,
    blockedReasons,
    blockedHint,
    needsRule,
    specialRules,
    specialRuleId,
    setSpecialRuleId,
    selectedRule,
    halfDayRule,
    halfDayPart,
    setHalfDayPart,
    isHourly,
    hours,
    setHours,
    startTime,
    setStartTime,
    eligibility,
    notAllowed,
    reason,
    setReason,
    route,
  } = form;
  // 신청할 수 없는(회색) 종류는 맨 아래로. 같은 묶음 안에서는 원래 순서를 지킨다
  const orderedTypes = [
    ...usableTypes.filter((t) => !blockedReasons.has(t.id)),
    ...usableTypes.filter((t) => blockedReasons.has(t.id)),
  ];
  const id = useId();

  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <Label htmlFor={`${id}-type`}>휴가 종류</Label>
        <Select value={typeId} onValueChange={setTypeId}>
          <SelectTrigger id={`${id}-type`}>
            <SelectValue placeholder="종류 선택" />
          </SelectTrigger>
          <SelectContent>
            {orderedTypes.map((t) => (
              <SelectItem key={t.id} value={String(t.id)} disabled={blockedReasons.has(t.id)}>
                {t.name} ({formatDays(t.deductDays)}일 차감)
                {blockedReasons.has(t.id) && " · 선택 불가"}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        {blockedHint && <p className="text-xs text-muted-foreground">{blockedHint}</p>}
      </div>
      {needsRule && (
        <div className="space-y-2">
          <Label htmlFor={`${id}-rule`}>사유(규정)</Label>
          <Select value={specialRuleId} onValueChange={setSpecialRuleId}>
            <SelectTrigger id={`${id}-rule`}>
              <SelectValue placeholder="규정 선택" />
            </SelectTrigger>
            <SelectContent>
              {specialRules.map((r) => (
                // 마우스를 올리면 일수 기준(근무일·달력일)이 보인다(2026-10-23 사용자 요청)
                <SelectItem key={r.id} value={String(r.id)} title={DAY_BASIS_LABEL[r.dayBasis]}>
                  {r.name} ({r.dayBasis === "CALENDAR_DAYS" ? "달력일 " : ""}최대 {formatDays(r.days)}일)
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
          <p className="text-xs text-muted-foreground">
            {halfDayRule
              ? "반차(0.5일)로 신청합니다. 오전·오후를 골라 주세요."
              : selectedRule
                ? `${DAY_BASIS_LABEL[selectedRule.dayBasis]} 최대 ${formatDays(selectedRule.days)}일까지 신청할 수 있습니다.`
                : "규정마다 정한 기준(근무일·달력일)으로 규정 일수까지 신청할 수 있습니다."}
          </p>
        </div>
      )}
      {halfDayRule && <HalfDayPartSelect value={halfDayPart} onChange={setHalfDayPart} />}
      {dates}
      {isHourly && (
        <div className="space-y-2">
          <Label htmlFor={`${id}-hours`}>시간</Label>
          <Select value={hours} onValueChange={setHours}>
            <SelectTrigger id={`${id}-hours`}>
              <SelectValue placeholder="시간 선택 (1~3시간)" />
            </SelectTrigger>
            <SelectContent>
              {[1, 2, 3].map((h) => (
                <SelectItem key={h} value={String(h)}>
                  {h}시간
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
      )}
      {isHourly && (
        <div className="space-y-2">
          <Label htmlFor={`${id}-start-time`}>시작 시각</Label>
          <TimeSelect id={`${id}-start-time`} value={startTime} onChange={setStartTime} label="시작 시각" />
          <p className="text-xs text-muted-foreground">
            {eligibility?.items[0]?.timeRange
              ? eligibility.items[0].timeRange
              : "같은 날 반차와 시각이 겹치면 신청할 수 없습니다(오전 반차 = 12시 전, 오후 반차 = 12시부터)."}
          </p>
        </div>
      )}
      {notAllowed && eligibility?.reason && (
        <p className="text-sm text-destructive">{eligibility.reason}</p>
      )}
      {eligibility?.allowed && (!isHourly || (!!hours && !!startTime)) && <DeductionSummary form={form} />}
      <div className="space-y-2">
        <Label htmlFor={`${id}-reason`}>사유 (선택)</Label>
        {/* 사유는 여러 줄 입력칸(2026-11-25 사용자 요청 디자인) */}
        <textarea
          id={`${id}-reason`}
          rows={3}
          value={reason}
          maxLength={REASON_MAX}
          onChange={(e) => setReason(e.target.value)}
          placeholder="예: 개인 사유"
          className={cn(TEXTAREA_CLASS, "resize-y")}
        />
      </div>
      {route && <p className="text-sm text-muted-foreground">{approvalRouteText(route)}</p>}
    </div>
  );
}

/**
 * 차감 요약: "근무일 3일 · 연차 3일 차감 (2건)" + 연차 기간마다 "2026-07-05 ~ 2027-07-04 기간 잔여 15일 (대기 1일) → 신청 후 12일".
 * 여러 묶음이면 합계를 보이고, 잔여·대기는 그 기간 첫 묶음, 신청 후는 마지막 묶음 값(앞 묶음 차감이 이미 들어감)이다.
 * 휴가가 기산일을 걸치면 기산일부터의 날짜분은 다음 연차 기간에서 빠진다고 따로 알려 준다.
 */
function DeductionSummary({ form }: { form: LeaveRequestFormState }) {
  const { eligibility, selectedType, isPartial, calendarRule } = form;
  const items = eligibility?.items ?? [];
  if (items.length === 0 || !selectedType) return null;
  const sum = (pick: (e: LeaveEligibility) => number | null) => items.reduce((s, e) => s + (pick(e) ?? 0), 0);
  const deduction = sum((e) => e.deduction);
  const workdays = sum((e) => e.workdays);
  const nextPart = sum((e) => e.nextPeriodDeduction);
  const nextFrom = items.find((e) => (e.nextPeriodDeduction ?? 0) > 0)?.periodEnd;
  const groups = new Map<string, LeaveEligibility[]>();
  for (const e of items) {
    const key = `${e.periodStart ?? ""}~${e.periodEnd ?? ""}`;
    groups.set(key, [...(groups.get(key) ?? []), e]);
  }
  return (
    <div className="space-y-1 rounded-md border bg-muted/40 p-3 text-sm">
      <p>
        {/* 달력일 기준 규정이면 서버가 주말·공휴일을 포함한 달력일 수를 준다 */}
        {!isPartial && (calendarRule ? <>달력일 {workdays}일(주말·공휴일 포함) · </> : <>근무일 {workdays}일 · </>)}
        {deduction > 0 ? `연차 ${formatDays(deduction)}일 차감` : "연차 차감 없음"}
        {items.length > 1 && <span className="text-muted-foreground"> ({items.length}건)</span>}
      </p>
      {deduction > 0 &&
        [...groups.values()].map((group) => {
          const first = group[0];
          const last = group[group.length - 1];
          const pending = first.pendingDays ?? 0;
          const after = last.remainingAfter ?? 0;
          const period = first.periodStart && first.periodEnd ? `${first.periodStart} ~ ${first.periodEnd} 기간 ` : "";
          return (
            <p key={`${first.periodStart}`} className="text-muted-foreground">
              {period}잔여 {formatDays(first.remainingDays)}일
              {pending > 0 && ` (대기 ${formatDays(pending)}일)`} → 신청 후{" "}
              <span className={cn("font-semibold", after < 0 ? "text-destructive" : "text-foreground")}>
                {formatDays(after)}일
              </span>
            </p>
          );
        })}
      {nextPart > 0 && nextFrom && (
        <p className="text-muted-foreground">
          그중 {formatDays(nextPart)}일은 다음 연차 기간({nextDay(nextFrom)}부터)에서 차감됩니다.
        </p>
      )}
    </div>
  );
}

/** "2027-07-04" → "2027-07-05" */
function nextDay(isoDate: string): string {
  const d = new Date(`${isoDate}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().slice(0, 10);
}
