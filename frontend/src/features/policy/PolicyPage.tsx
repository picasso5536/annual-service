import { useState } from "react";
import { createPortal } from "react-dom";
import { Navigate, useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import { AlertTriangle, Ban, CalendarRange, CheckCircle2, FileText, Info, Pencil, Plus, Save, Trash2, PlayCircle } from "lucide-react";
import {
  automationApi,
  policyApi,
  leaveTypeApi,
  leaveAdminApi,
  policyRulesApi,
  type Policy,
  type GrantBasis,
  type LeaveTypeInput,
  type SpecialRule,
  type Blackout,
  type BlackoutConflictMode,
  type PolicyInput,
  BLACKOUT_CONFLICT_LABEL,
} from "@/api/policy";
import {
  ANNUAL_DEDUCTION_LABEL,
  DAY_BASIS_LABEL,
  DAY_BASIS_SHORT_LABEL,
  SICK_LEAVE_CODE,
  type AnnualDeductionMode,
  type LeavePortion,
  type LeaveType,
} from "@/types";
import { formatDays } from "@/lib/leaveFormat";
import { useTableSort, type SortValue } from "@/lib/useTableSort";
import { useServerForm } from "@/lib/useServerForm";
import { futureLeaveWarning } from "@/lib/futureLeaveWarning";
import { POLICY_TABS, movedPolicyTabPath, sectionOf } from "@/lib/pageSections";
import { policyTabMeta } from "./policyNav";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Switch } from "@/components/ui/switch";
import { Badge } from "@/components/ui/badge";
import { Tabs, TabsContent } from "@/components/ui/tabs";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import {
  SortableTableHead,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  TABLE_SCROLL_BOX,
  TABLE_FIXED_BOX,
  TABLE_STICKY_HEADER,
} from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import { cn } from "@/lib/utils";
import HolidayTab from "./HolidayTab";
import PromotionTab from "./PromotionTab";
import SpecialRuleEditDialog from "./SpecialRuleEditDialog";
import BlackoutSaveDialog from "./BlackoutSaveDialog";
import DateRangePickerDialog from "@/features/calendar/DateRangePickerDialog";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";
import AutomationTab from "./AutomationTab";
import BackupTab from "./BackupTab";
import AwardItemsCard from "@/features/award/AwardItemsCard";
import PositionTab from "./PositionTab";

const PORTION_LABEL: Record<LeavePortion, string> = {
  FULL: "종일",
  HALF: "반차",
  HOURLY: "시간차",
};

const DEDUCTION_MODES: AnnualDeductionMode[] = ["DEDUCT", "EXHAUST_FIRST", "NONE"];

const DEDUCTION_MODE_DESC: Record<AnnualDeductionMode, string> = {
  DEDUCT: "쓴 일수만큼 연차에서 뺍니다. 예: 연차·반차·시간차",
  EXHAUST_FIRST: "남은 연차를 다 쓴 뒤(1일 미만)에만 신청할 수 있습니다. 남은 1일 미만 연차는 그대로 남습니다. 예: 병가",
  NONE: "연차와 상관없이 신청하고 연차에서 빼지 않습니다. 연차 사용 금지 기간에도 신청할 수 있습니다. 예: 경조사·공가",
};

export default function PolicyPage() {
  // 운영 › 관리로 옮긴 탭의 예전 주소(?tab=types|absence|rules|blackout, 알림·메일·즐겨찾기)는 새 화면으로 바꾼다
  // (2026-11-19 사용자 요청). 방문 기록에는 예전 주소를 남기지 않는다
  const [params] = useSearchParams();
  const moved = movedPolicyTabPath(params.get("tab"));
  if (moved) return <Navigate to={moved} replace />;
  return <PolicyTabs />;
}

function PolicyTabs() {
  // ?tab=backup 처럼 주소로 탭을 열 수 있다(알림의 "백업 확인하기"). 탭 이름은 상단 위치 표시와 같이 쓴다
  const [params] = useSearchParams();
  const tab = sectionOf(POLICY_TABS, params.get("tab")).value;
  // 한 번 연 탭은 다른 탭으로 옮겨도 숨기기만 하고 그대로 둔다: 저장하지 않은 입력이 탭을 옮기는 순간 사라졌다
  const [visited, setVisited] = useState<Set<string>>(() => new Set([tab]));
  if (!visited.has(tab)) setVisited(new Set(visited).add(tab));
  const panel = (value: string, content: React.ReactNode) =>
    visited.has(value) && (
      <TabsContent value={value} forceMount className="data-[state=inactive]:hidden">
        {content}
      </TabsContent>
    );
  return (
    <div className="space-y-6">
      {/* 탭 목록은 두 번째 사이드바(PolicySideNav, 1280px 미만은 화면 위 가로 탭 SystemNavTabs)라 고른 탭 이름·설명을 제목으로.
          사용자·부서 관리와 같은 목록에서 고르므로 화면 안의 가로 탭은 없앴다(2026-11-20) */}
      {/* 제목 줄 오른쪽 주 버튼 자리는 휴가 종류 탭만 썼다: 그 탭이 관리 › 휴가 관리 › 휴가 종류로 옮겨 가며 그 화면으로(2026-11-19) */}
      <div>
        <h1 className="text-2xl font-bold">{sectionOf(POLICY_TABS, tab).label}</h1>
        <p className="text-sm text-muted-foreground">{policyTabMeta(tab).description}</p>
      </div>
      <Tabs value={tab}>
        {panel("policy", <PolicyTab />)}
        {panel("positions", <PositionTab />)}
        {panel("holidays", <HolidayTab />)}
        {panel("promotion", <PromotionTab />)}
        {panel("automation", <AutomationTab />)}
        {panel("backup", <BackupTab />)}
      </Tabs>
    </div>
  );
}

/**
 * 정책 화면 입력: 서버 값에서 id 와 촉진 자동 발송 설정을 뺀 것.
 * 촉진 설정은 촉진 · 미사용 › 자동 설정에서 따로 저장하므로, 넣어 두면 다른 관리자가 그 설정만 바꿔도
 * 이 화면에 "다른 사람이 바꿨습니다"가 잘못 뜬다.
 */
function policyForm(p: Policy): PolicyInput {
  const { id: _id, promotionEnabled: _enabled, promotionMonths: _months, ...rest } = p;
  void _id;
  void _enabled;
  void _months;
  return rest;
}

/**
 * 연차 정책 숫자 칸의 범위. 서버 PolicyDtos.UpdateRequest 의 범위·안내 문구와 같다(2026-10-28 보안 점검 L2).
 * 입력 칸의 min/max 도 이 값을 쓴다. 월차 상한은 화면에서 숨긴 칸이지만 저장된 값을 그대로 보내므로 같이 본다.
 */
const POLICY_RANGES = {
  fiscalStartMonth: { min: 1, max: 12, message: "회계 시작 월은 1~12월 사이로 정해 주세요." },
  fiscalStartDay: { min: 1, max: 31, message: "회계 시작 일은 1~31일 사이로 정해 주세요." },
  baseAnnualDays: { min: 0, max: 99.5, message: "기본 연차는 0~99.5일 사이로 정해 주세요." },
  maxAnnualDays: { min: 15, max: 99.5, message: "상한(최대 연차)은 15~99.5일 사이로 정해 주세요." },
  seniorityStepYears: { min: 1, max: 50, message: "가산 주기는 1~50년 사이로 정해 주세요." },
  seniorityIncrementDays: { min: 0, max: 99.5, message: "가산량은 0~99.5일 사이로 정해 주세요." },
  monthlyAccrualMax: { min: 0, max: 11, message: "1년 미만 월차 상한은 0~11일 사이로 정해 주세요." },
  minTeamStaff: { min: 0, max: 999, message: "팀 최소 보류 인원은 0~999명 사이로 정해 주세요." },
  minAdvanceDays: { min: 0, max: 365, message: "최소 며칠 전까지 신청은 0~365일 사이로 정해 주세요." },
  maxConsecutiveDays: { min: 0, max: 365, message: "연속 사용 한도는 0~365일 사이로 정해 주세요." },
} as const satisfies Partial<Record<keyof PolicyInput, { min: number; max: number; message: string }>>;

/** 범위를 벗어난 첫 칸의 안내(없으면 null). 저장 전에 보여 주고, 서버도 같은 범위로 다시 본다 */
function policyRangeError(form: PolicyInput): string | null {
  for (const [key, r] of Object.entries(POLICY_RANGES) as [keyof typeof POLICY_RANGES, (typeof POLICY_RANGES)[keyof typeof POLICY_RANGES]][]) {
    const v = Number(form[key]);
    if (!Number.isFinite(v) || v < r.min || v > r.max) return r.message;
  }
  return null;
}

function PolicyTab() {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const { data, error, refetch } = useQuery({ queryKey: ["policy"], queryFn: policyApi.get });
  const { form, setForm, dirty, changedElsewhere, reload, reset } = useServerForm(data ? policyForm(data) : undefined);

  const set = <K extends keyof PolicyInput>(k: K, v: PolicyInput[K]) =>
    setForm((f) => (f ? { ...f, [k]: v } : f));

  const save = useMutation({
    mutationFn: (sent: PolicyInput) => policyApi.update(sent),
    onSuccess: (saved, sent) => {
      reset(policyForm(saved), sent);
      toast({ title: "정책이 저장되었습니다.", variant: "success" });
      void qc.invalidateQueries({ queryKey: ["policy"] });
      // 연차 부여 시각이 자동화 탭(실행 시각)과 자동 백업 설정의 겹침 안내에 쓰인다
      void qc.invalidateQueries({ queryKey: ["automation"] });
      void qc.invalidateQueries({ queryKey: ["backupSettings"] });
      void qc.invalidateQueries({ queryKey: ["backupCronPreview"] });
      // 반차·시간차 허용, 사전 신청 기한 등이 신청 미리보기와 잔여 연차에 바로 반영되게.
      // 휴가 종류 목록(신청 창)도 정책에 따라 쓸 수 있는 종류가 바뀐다(오류 분석 M9)
      void qc.invalidateQueries({ queryKey: ["leaveTypes"] });
      invalidateLeaveData(qc);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  /**
   * 부여 기준, 또는 회계연도 기준에서 시작일을 바꾸면 이미 낸 휴가의 연차 기간은 다시 계산하지 않는다(Fable 점검 2026-11-12 L10).
   * 그런 변경이고 끝나지 않은 휴가(진행 중 포함)가 있으면 저장 확인 창에 경고를 붙인다(막지 않음)
   */
  const periodWarning = (f: PolicyInput): Promise<string | undefined> => {
    if (!data) return Promise.resolve(undefined);
    const basisChanged = f.grantBasis !== data.grantBasis;
    const fiscalStartChanged =
      f.grantBasis === "FISCAL_YEAR"
      && (f.fiscalStartMonth !== data.fiscalStartMonth || f.fiscalStartDay !== data.fiscalStartDay);
    return basisChanged || fiscalStartChanged ? futureLeaveWarning() : Promise.resolve(undefined);
  };

  // 화면을 나갈 때 "저장"을 고르면 확인 창 없이 바로 저장한다(나가기 확인 창이 이미 물었다).
  // 다만 연차 기간을 다시 계산하지 않는 휴가가 있으면 그 경고만은 보여 주고 확인받는다(취소하면 머문다)
  useUnsavedChanges("연차 정책", dirty, async () => {
    if (!form) return false;
    const rangeError = policyRangeError(form);
    if (rangeError) {
      toast({ title: rangeError, variant: "destructive" });
      return false;
    }
    const warning = await periodWarning(form);
    if (warning && !(await confirm({ title: "정책을 저장할까요?", warning, confirmText: "저장" }))) {
      return false;
    }
    return save.mutateAsync(form).then(() => true, () => false);
  });

  const grant = useMutation({
    mutationFn: () => leaveAdminApi.grantAll(),
    onSuccess: (r) => {
      if (r.failed.length > 0) {
        // 나머지는 부여됐다. 실패한 직원은 다음 자동 작업(정책 시각)이 다시 맞춘다(자동화 탭에도 실패로 남는다)
        toast({
          title: `${r.granted}명 부여, ${r.failed.length}명 실패`,
          description: `실패: ${r.failed.join(", ")}. 잠시 뒤 다시 실행하거나 다음 자동 작업(매일 ${data?.grantRunTime ?? "01:00"})을 기다려 주세요.`,
          variant: "destructive",
        });
      } else {
        toast({ title: `${r.granted}명 연차 부여/재계산 완료`, variant: "success" });
      }
      invalidateLeaveData(qc);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  if (!form) {
    if (error) return <QueryError error={error} onRetry={() => void refetch()} />;
    return <p className="text-sm text-muted-foreground">불러오는 중…</p>;
  }

  // 분류마다 번호 붙은 상자(부여 기준 · 사용 규칙 · 근속 가산 · 사용 통제)를 위에서 아래로 늘어놓는다.
  // 아주 넓은 화면(1536px 이상)은 오른쪽에 저장된 정책 요약, 그보다 좁으면 요약이 입력 아래로(2026-10-28 사용자 그림)
  return (
    <div className="grid gap-6 2xl:grid-cols-[minmax(0,64rem)_minmax(18rem,22rem)] 2xl:items-start">
    <div className="min-w-0 space-y-4">
      {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
      <PolicyCard step={1} title="부여 기준" desc="연차 부여 기준과 계산일을 설정합니다.">
        <div className="grid gap-4 md:grid-cols-2">
          <div className="space-y-4">
            <div className="space-y-2">
              <Label htmlFor="policy-grant-basis">연차 부여 기준</Label>
              <Select value={form.grantBasis} onValueChange={(v) => set("grantBasis", v as GrantBasis)}>
                <SelectTrigger id="policy-grant-basis">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="HIRE_DATE">입사일 기준 (근로기준법 원칙)</SelectItem>
                  <SelectItem value="FISCAL_YEAR">회계연도 기준 (일괄 부여)</SelectItem>
                </SelectContent>
              </Select>
            </div>
            {form.grantBasis === "FISCAL_YEAR" && (
              <div className="grid grid-cols-2 gap-3">
                <div className="space-y-2">
                  <Label htmlFor="policy-fiscal-month">회계 시작 월</Label>
                  <UnitInput
                    id="policy-fiscal-month"
                    unit="월"
                    type="number"
                    min={1}
                    max={12}
                    value={form.fiscalStartMonth}
                    onChange={(e) => set("fiscalStartMonth", Number(e.target.value))}
                  />
                </div>
                <div className="space-y-2">
                  <Label htmlFor="policy-fiscal-day">회계 시작 일</Label>
                  <UnitInput
                    id="policy-fiscal-day"
                    unit="일"
                    type="number"
                    min={1}
                    max={31}
                    value={form.fiscalStartDay}
                    onChange={(e) => set("fiscalStartDay", Number(e.target.value))}
                  />
                </div>
              </div>
            )}
          </div>
          <GrantRunTimeField value={form.grantRunTime} onChange={(v) => set("grantRunTime", v)} />
        </div>
        <GrantRunTimeNote value={form.grantRunTime} />
      </PolicyCard>

      <PolicyCard step={2} title="사용 규칙" desc="연차 사용과 신청에 대한 규칙을 설정합니다.">
        <div className="grid gap-4 md:grid-cols-2 md:gap-6">
          {/* 반차는 늘 쓰는 휴가라 실수로 끄는 쪽이 더 위험해 스위치를 뺐다(2026-10-28 사용자 결정). 서버 값(켜짐)은 그대로 */}
          <div className="space-y-4">
            <ToggleRow
              label="시간차 사용"
              desc="1시간(0.125일) 단위, 한 건 1~3시간, 기본 꺼짐"
              checked={form.hourlyEnabled}
              onChange={(v) => set("hourlyEnabled", v)}
            />
            <ToggleRow
              label="연차 당겨쓰기 허용"
              desc="잔여 연차보다 더 신청 가능(당겨쓰기 한도까지, 다음 기간에서 갚음)"
              checked={form.allowNegative}
              onChange={(v) => set("allowNegative", v)}
            />
          </div>
          {/* 오른쪽: 당겨쓰기 한도(켰을 때만). 넓은 화면에서는 세로줄로 나눈다.
              다음 연차 기간 예약은 몇 달 앞 여행 준비처럼 늘 쓰는 신청이라 스위치를 뺐다(2026-10-28 사용자 결정). 서버 값(켜짐)은 그대로 */}
          {form.allowNegative && (
            <div className="border-t pt-4 md:border-l md:border-t-0 md:pl-6 md:pt-0">
              <NegativeLimitField value={form.negativeLimitDays} onChange={(v) => set("negativeLimitDays", v)} />
            </div>
          )}
        </div>
      </PolicyCard>

      <PolicyCard step={3} title="근속 가산 연차" desc="근속에 따른 추가 연차를 설정합니다.">
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div className="space-y-2">
            <Label htmlFor="policy-base-annual">기본 연차(1년 이상)</Label>
            <UnitInput id="policy-base-annual" unit="일" type="number" step="0.5" value={form.baseAnnualDays}
              min={POLICY_RANGES.baseAnnualDays.min} max={POLICY_RANGES.baseAnnualDays.max}
              onChange={(e) => set("baseAnnualDays", Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="policy-max-annual">상한(최대 연차)</Label>
            <UnitInput id="policy-max-annual" unit="일" type="number" step="0.5" value={form.maxAnnualDays}
              min={POLICY_RANGES.maxAnnualDays.min} max={POLICY_RANGES.maxAnnualDays.max}
              onChange={(e) => set("maxAnnualDays", Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="policy-seniority-step">가산 주기</Label>
            <UnitInput id="policy-seniority-step" unit="년" type="number" value={form.seniorityStepYears}
              min={POLICY_RANGES.seniorityStepYears.min} max={POLICY_RANGES.seniorityStepYears.max}
              onChange={(e) => set("seniorityStepYears", Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="policy-seniority-increment">가산량</Label>
            <UnitInput id="policy-seniority-increment" unit="일" type="number" step="0.5" value={form.seniorityIncrementDays}
              min={POLICY_RANGES.seniorityIncrementDays.min} max={POLICY_RANGES.seniorityIncrementDays.max}
              onChange={(e) => set("seniorityIncrementDays", Number(e.target.value))} />
          </div>
        </div>
        <p className="text-xs text-muted-foreground">
          예) 기본 15 · 주기 2년 · 가산 1일 · 상한 25 → 3년차 16일, 5년차 17일 … (근로기준법 기본값)
        </p>
        {/* 1년 미만 월차는 법으로 정해진 값이라 끄거나 상한을 바꾸는 칸을 뺐다(2026-10-28 사용자 결정). 서버 값(켜짐, 11일)은 그대로 */}
        <p className="flex items-start gap-2 rounded-md bg-primary/5 px-3 py-2.5 text-xs text-muted-foreground">
          <Info className="mt-0.5 h-4 w-4 shrink-0 text-primary" />
          <span>
            입사 1년 미만(입사일 기준)은 1개월 만근 시 1일, 최대 11일을 지급합니다. 결근 기록은 보지 않아 한 달이 지날 때마다
            1일씩 늘어나지만, 비율 차감 휴직 근무일이 하루라도 낀 달은 지급하지 않습니다.
          </span>
        </p>
      </PolicyCard>

      <PolicyCard step={4} title="사용 통제" desc="연차 신청 제한 및 사용 가능 인원을 설정합니다.">
        <div className="grid gap-4 md:grid-cols-3">
          <div className="space-y-2">
            <Label htmlFor="policy-min-team-staff">팀 최소 보류 인원</Label>
            <UnitInput id="policy-min-team-staff" unit="명" type="number" value={form.minTeamStaff}
              min={POLICY_RANGES.minTeamStaff.min} max={POLICY_RANGES.minTeamStaff.max}
              aria-describedby="policy-min-team-staff-desc"
              onChange={(e) => set("minTeamStaff", Number(e.target.value))} />
            <p id="policy-min-team-staff-desc" className="text-xs text-muted-foreground">
              부서에 남아 있어야 하는 최소 인원을 설정합니다. 0이면 제한 없음.
            </p>
          </div>
          <div className="space-y-2">
            <Label htmlFor="policy-min-advance">최소 며칠 전까지 신청</Label>
            <UnitInput id="policy-min-advance" unit="일" type="number" value={form.minAdvanceDays}
              min={POLICY_RANGES.minAdvanceDays.min} max={POLICY_RANGES.minAdvanceDays.max}
              aria-describedby="policy-min-advance-desc"
              onChange={(e) => set("minAdvanceDays", Number(e.target.value))} />
            <p id="policy-min-advance-desc" className="text-xs text-muted-foreground">
              휴가 시작 며칠 전까지 신청해야 하는지 설정합니다. 0이면 제한 없음.
            </p>
          </div>
          <div className="space-y-2">
            <Label htmlFor="policy-max-consecutive">연속 사용 한도</Label>
            <UnitInput id="policy-max-consecutive" unit="일" type="number" value={form.maxConsecutiveDays}
              min={POLICY_RANGES.maxConsecutiveDays.min} max={POLICY_RANGES.maxConsecutiveDays.max}
              aria-describedby="policy-max-consecutive-desc"
              onChange={(e) => set("maxConsecutiveDays", Number(e.target.value))} />
            <p id="policy-max-consecutive-desc" className="text-xs text-muted-foreground">
              연차를 이어서 쓸 수 있는 최대 일수입니다(금·토·일·월 = 2일 연속 사용). 0이면 제한 없음.
            </p>
          </div>
        </div>
      </PolicyCard>
      {/* 5번 "사용 금지 기간을 등록할 때 겹치는 기존 휴가"는 블랙아웃 화면(지금은 관리 › 블랙아웃)으로 옮겼다(2026-11-19 사용자 요청, BlackoutConflictCard).
          값은 이 폼에도 그대로 들어 있어 정책 저장 때 함께 보낸다 */}
    </div>
    {/* 정책 요약 아래에 정책 저장·전 직원 부여를 한 줄씩 꽉 차게 쌓는다(2026-10-28 사용자 그림). 넓은 화면에서는 요약과 함께
        오른쪽에 붙어 스크롤해도 보인다 */}
    <div className="max-w-3xl space-y-3 2xl:sticky 2xl:top-24 2xl:max-w-none">
      {data && <PolicySummary policy={data} />}
      <div className="grid gap-2">
        <Button
          className="w-full"
          onClick={async () => {
            const rangeError = policyRangeError(form);
            if (rangeError) {
              toast({ title: rangeError, variant: "destructive" });
              return;
            }
            const ok = await confirm({
              title: "정책을 저장할까요?",
              description: "저장하면 이후 연차 계산에 바로 적용됩니다.",
              warning: await periodWarning(form),
              confirmText: "저장",
            });
            if (ok) save.mutate(form);
          }}
          disabled={save.isPending}
        >
          <Save className="h-4 w-4" /> 정책 저장
        </Button>
        <Button
          variant="outline"
          className="w-full"
          onClick={async () => {
            // 전 직원 잔액을 다시 계산하는 큰 작업이라 백업 복원처럼 글자를 입력해야 실행한다(2026-10-21 사용자 요청).
            // 무엇을 기준으로 다시 계산하는지, 부여 기준을 바꿨을 때 크게 바뀐다는 것을 함께 알린다(2026-10-22 사용자 요청)
            const ok = await confirm({
              title: "전 직원 연차를 부여/재계산할까요?",
              description:
                "저장된 연차 정책(부여 기준·기본 일수·근속 가산·상한)으로 재직 중인 전 직원의 지금 연차 기간 부여 일수를 다시 계산합니다. " +
                "기간이 끝난 직원은 남은 연차가 소멸됩니다. 사용한 일수와 신청 내역은 바뀌지 않습니다.\n\n" +
                "주의: 부여 기준을 입사일 기준 ↔ 회계연도(새해) 기준으로 바꾼 뒤 실행하면 연차 기간 자체가 달라져 결과가 가장 크게 바뀝니다.",
              confirmText: "부여/재계산",
              requireText: "연차 부여/재계산",
            });
            if (ok) grant.mutate();
          }}
          disabled={grant.isPending}
        >
          <PlayCircle className="h-4 w-4" /> 전 직원 연차 부여/재계산
        </Button>
      </div>
      <p className="text-xs text-muted-foreground">
        전 직원 연차 부여/재계산은 저장된 연차 정책 기준으로 다시 계산합니다. 정책을 바꿨다면 먼저 저장하세요.
      </p>
    </div>
    </div>
  );
}

const GRANT_BASIS_SUMMARY: Record<GrantBasis, { main: string; sub: string }> = {
  HIRE_DATE: { main: "입사일 기준", sub: "(근로기준법 원칙)" },
  FISCAL_YEAR: { main: "회계연도 기준", sub: "(일괄 부여)" },
};

/**
 * 정책 요약: 저장된(서버) 정책의 주요 값. 고치는 중인 값은 저장해야 바뀐다(2026-10-21 사용자 결정).
 * 넓은 화면은 오른쪽에 붙어 스크롤해도 보이고, 좁으면 입력 아래에 온다.
 */
function PolicySummary({ policy }: { policy: Policy }) {
  const basis = GRANT_BASIS_SUMMARY[policy.grantBasis];
  const days = (n: number) => `${formatDays(n)}일`;
  const rows: { label: string; value: React.ReactNode; on?: boolean }[] = [
    {
      label: "부여 기준",
      value: (
        <span className="text-center leading-tight">
          {basis.main}
          <span className="block text-xs text-muted-foreground">{basis.sub}</span>
        </span>
      ),
    },
    { label: "기본 연차(1년 이상)", value: days(policy.baseAnnualDays) },
    { label: "상한(최대 연차)", value: days(policy.maxAnnualDays) },
    { label: "가산 주기", value: `${policy.seniorityStepYears}년` },
    { label: "가산량", value: days(policy.seniorityIncrementDays) },
    { label: "시간차 사용", value: null, on: policy.hourlyEnabled },
    // 켜져 있으면 "사용함" 대신 당겨쓰기 한도를 보인다
    {
      label: "연차 당겨쓰기 허용",
      value: policy.allowNegative ? `최대 ${days(policy.negativeLimitDays)}` : null,
      on: policy.allowNegative,
    },
  ];
  return (
    <Card>
      <CardHeader className="pb-3">
        <CardTitle className="flex items-center gap-2 text-base">
          <FileText className="h-5 w-5 text-primary" /> 정책 요약
        </CardTitle>
        <p className="text-sm text-muted-foreground">현재 설정된 연차 정책의 주요 내용을 요약합니다.</p>
      </CardHeader>
      <CardContent>
        <dl className="divide-y border-t">
          {rows.map((r) => (
            <div key={r.label} className="flex items-center justify-between gap-3 py-2.5 text-sm">
              <dt>{r.label}</dt>
              <dd
                className={cn(
                  "shrink-0 rounded-md px-2.5 py-1 text-sm",
                  r.on === undefined
                    ? "bg-muted"
                    : r.on
                      ? "bg-primary/10 font-medium text-primary"
                      : "bg-muted text-muted-foreground",
                )}
              >
                {r.on === undefined ? r.value : r.on ? (r.value ?? "사용함") : "사용 안 함"}
              </dd>
            </div>
          ))}
        </dl>
      </CardContent>
    </Card>
  );
}

/** 당겨쓰기 상한으로 받을 수 있는 값: 0.5일 단위 0.5~25일(서버 LeavePolicy.changeNegativeLimitDays 와 같은 범위) */
function isValidNegativeLimit(text: string) {
  const n = Number(text);
  return text.trim() !== "" && Number.isFinite(n) && n >= 0.5 && n <= 25 && Number.isInteger(n * 2);
}

/**
 * 연차 당겨쓰기 허용 아래의 당겨쓰기 한도(일). 차감 뒤 잔여가 −상한 아래로 가는 신청·승인을 서버가 막는다(2026-10-21).
 * 입력 중 범위를 벗어나면 저장할 값은 그대로 두고 칸만 빨갛게 표시한다(백업 보관 기간 입력과 같은 방식).
 */
function NegativeLimitField({ value, onChange }: { value: number; onChange: (v: number) => void }) {
  const [text, setText] = useState<string | null>(null);
  const invalid = text !== null && !isValidNegativeLimit(text);
  return (
    <div className="space-y-2">
      <Label htmlFor="policy-negative-limit">당겨쓰기 한도</Label>
      <div className="flex items-center gap-1.5">
        <span className="text-sm">최대</span>
        <Input
          id="policy-negative-limit"
          type="number"
          min={0.5}
          max={25}
          step="0.5"
          className="w-24"
          value={text ?? value}
          aria-invalid={invalid}
          aria-describedby="policy-negative-limit-desc"
          onChange={(e) => {
            setText(e.target.value);
            if (isValidNegativeLimit(e.target.value)) onChange(Number(e.target.value));
          }}
          onBlur={() => setText(null)}
        />
        <span className="text-sm">일 (0.5일 단위, 0.5~25)</span>
      </div>
      <p id="policy-negative-limit-desc" className={cn("text-xs", invalid ? "text-destructive" : "text-muted-foreground")}>
        {invalid
          ? "0.5일 단위로 0.5~25일 사이에서 정해 주세요."
          : "차감 뒤 잔여가 −한도 아래로 내려가는 신청·승인을 막습니다. 기산일을 걸친 휴가 중 다음 기간에 해당하는 일수와 다음 기간 예약도 같습니다. 인사관리자 직접 등록은 막지 않고 확인만 받습니다."}
      </p>
    </div>
  );
}

const HOURS =Array.from({ length: 24 }, (_, i) => String(i).padStart(2, "0"));
const MINUTES = Array.from({ length: 60 }, (_, i) => String(i).padStart(2, "0"));

/**
 * 연차 부여·소멸 작업을 매일 돌리는 시각(한국 시각, "HH:mm"). 시·분을 고른다(2026-10-21 사용자 결정: cron 화면 아님).
 * 공휴일 동기화·촉진 발송·자동 백업과 같은 시각이면 백업 설정 화면처럼 경고만 한다(저장은 막지 않음).
 */
function GrantRunTimeField({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  const [hour, minute] = value.split(":");
  return (
    <div className="space-y-2">
      <Label htmlFor="policy-grant-hour">연차 부여·소멸 실행 시각 (매일)</Label>
      <div className="flex items-center gap-1.5">
        <Select value={hour} onValueChange={(h) => onChange(`${h}:${minute}`)}>
          <SelectTrigger id="policy-grant-hour" className="w-20" aria-label="시">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {HOURS.map((h) => (
              <SelectItem key={h} value={h}>
                {h}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        <span className="text-sm">시</span>
        <Select value={minute} onValueChange={(m) => onChange(`${hour}:${m}`)}>
          <SelectTrigger className="w-20" aria-label="분">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {MINUTES.map((m) => (
              <SelectItem key={m} value={m}>
                {m}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        <span className="text-sm">분</span>
      </div>
    </div>
  );
}

/** 부여 기준 상자 아래 안내 상자: 실행 시각이 하는 일과, 다른 작업과 시각이 겹칠 때의 경고 */
function GrantRunTimeNote({ value }: { value: string }) {
  const warnings = useQuery({
    queryKey: ["grantTimeWarnings", value],
    queryFn: () => automationApi.grantTimeWarnings(value),
    staleTime: 60_000,
  });
  return (
    <div className="space-y-2">
      <p className="flex items-start gap-2 rounded-md bg-primary/5 px-3 py-2.5 text-xs text-muted-foreground">
        <Info className="mt-0.5 h-4 w-4 shrink-0 text-primary" />
        <span>
          직원마다 지금 기간 연차를 부여·재계산하고, 기산일이 지난 직원은 지난 기간 잔여를 소멸합니다(한국 시각, 기본 01:00).
          늦게 잡으면 그날 기산일인 직원은 그 시각까지 지난 기간 잔여가 보입니다.
        </span>
      </p>
      {warnings.data?.map((w) => (
        <p key={w} className="flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-800">
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" /> {w}
        </p>
      ))}
    </div>
  );
}

/** 연차 정책의 한 분류 상자: 번호 동그라미 + 제목 + 한 줄 설명 */
function PolicyCard({
  step,
  title,
  titleId,
  desc,
  children,
}: {
  step: number;
  title: string;
  titleId?: string;
  desc: string;
  children: React.ReactNode;
}) {
  return (
    <Card>
      <section aria-label={title}>
        <CardHeader className="flex-row items-start gap-3 space-y-0 pb-4">
          <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-primary text-sm font-semibold text-primary-foreground">
            {step}
          </span>
          <div>
            <h2 id={titleId} className="text-base font-semibold leading-7">
              {title}
            </h2>
            <p className="text-sm text-muted-foreground">{desc}</p>
          </div>
        </CardHeader>
        <CardContent className="space-y-4">{children}</CardContent>
      </section>
    </Card>
  );
}

/** 숫자 칸 안 오른쪽에 단위(일·년·명)를 붙인 입력 */
function UnitInput({ unit, className, ...props }: React.ComponentProps<typeof Input> & { unit: string }) {
  return (
    <div className={cn("relative", className)}>
      <Input {...props} className="pr-9" />
      <span className="pointer-events-none absolute inset-y-0 right-3 flex items-center text-sm text-muted-foreground">
        {unit}
      </span>
    </div>
  );
}

function ToggleRow({
  label,
  desc,
  checked,
  onChange,
}: {
  label: string;
  desc?: string;
  checked: boolean;
  onChange: (v: boolean) => void;
}) {
  return (
    <div className="flex items-center justify-between gap-4">
      <div>
        <p className="text-sm font-medium">{label}</p>
        {desc && <p className="text-xs text-muted-foreground">{desc}</p>}
      </div>
      <Switch checked={checked} onCheckedChange={onChange} aria-label={label} />
    </div>
  );
}

/**
 * 관리 › 휴가 관리 › 휴가 종류 탭(ManagedSettingPages, 2026-11-19 사용자 요청으로 시스템 설정 탭에서 옮김).
 * @param headerActions 넓은 화면 제목 줄 오른쪽 자리(이 탭을 보고 있을 때만). 있으면 "휴가 종류 추가"를 거기에 띄운다 */
export function LeaveTypeTab({ headerActions }: { headerActions?: HTMLElement | null }) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const { data: types = [] } = useQuery({
    queryKey: ["leaveTypes", "all"],
    queryFn: () => leaveTypeApi.list(true),
  });
  const [editing, setEditing] = useState<LeaveType | null>(null);
  const [creating, setCreating] = useState(false);
  const { sorted, sort, toggle } = useTableSort(types, {
    name: (t) => t.name,
    code: (t) => t.code,
    deduct: (t) => t.deductDays,
    portion: (t) => PORTION_LABEL[t.portion],
    annual: (t) => DEDUCTION_MODES.indexOf(t.annualDeductionMode),
    hidden: (t) => t.hiddenFromCoworkers,
    active: (t) => t.active,
  });

  // 종류의 이름·색·숨김·단위가 바뀌면 캘린더·신청 미리보기도 새로 받는다(오류 분석 L9)
  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: ["leaveTypes"] });
    invalidateLeaveData(qc);
  };

  // 휴가 종류는 지우지 않고 비활성화 / 활성화한다(2026-10-27 사용자 결정: 지난 휴가가 그 종류를 가리킨다)
  const setActive = useMutation({
    mutationFn: ({ t, active }: { t: LeaveType; active: boolean }) =>
      leaveTypeApi.update(t.id, {
        name: t.name,
        deductDays: t.deductDays,
        paid: t.paid,
        portion: t.portion,
        annualDeductionMode: t.annualDeductionMode,
        hiddenFromCoworkers: t.hiddenFromCoworkers,
        colorHex: t.colorHex,
        sortOrder: t.sortOrder,
        active,
      }),
    onSuccess: (_, { active }) => {
      toast({ title: active ? "활성화했습니다." : "비활성화했습니다.", variant: "success" });
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const addButton = (
    <Button onClick={() => setCreating(true)}>
      <Plus className="h-4 w-4" /> 휴가 종류 추가
    </Button>
  );
  return (
    <div className="space-y-4">
      {/* 넓은 화면은 화면 제목 줄 오른쪽에, 좁은 화면은 표 위 오른쪽에 */}
      {headerActions && createPortal(addButton, headerActions)}
      <div className="flex justify-end xl:hidden">{addButton}</div>
      <Card>
        <CardContent className="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="name" sort={sort} onSort={toggle}>이름</SortableTableHead>
                <SortableTableHead sortKey="code" sort={sort} onSort={toggle}>코드</SortableTableHead>
                <SortableTableHead sortKey="deduct" sort={sort} onSort={toggle}>차감</SortableTableHead>
                <SortableTableHead sortKey="portion" sort={sort} onSort={toggle}>단위</SortableTableHead>
                <SortableTableHead sortKey="annual" sort={sort} onSort={toggle}>연차 차감 방식</SortableTableHead>
                <SortableTableHead sortKey="hidden" sort={sort} onSort={toggle}>동료에게</SortableTableHead>
                <SortableTableHead sortKey="active" sort={sort} onSort={toggle}>상태</SortableTableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {sorted.map((t) => (
                <TableRow key={t.id}>
                  <TableCell>
                    <span className="inline-flex items-center gap-2">
                      <span
                        className="inline-block h-3 w-3 rounded-full"
                        style={{ backgroundColor: t.colorHex }}
                      />
                      {t.name}
                    </span>
                  </TableCell>
                  <TableCell className="text-muted-foreground">{t.code}</TableCell>
                  <TableCell>{formatDays(t.deductDays)}일</TableCell>
                  <TableCell>{PORTION_LABEL[t.portion] ?? "-"}</TableCell>
                  <TableCell>{ANNUAL_DEDUCTION_LABEL[t.annualDeductionMode] ?? "-"}</TableCell>
                  <TableCell>{t.hiddenFromCoworkers ? "종류 숨김" : "-"}</TableCell>
                  <TableCell>
                    <Badge variant={t.active ? "success" : "outline"}>
                      {t.active ? "활성" : "비활성"}
                    </Badge>
                  </TableCell>
                  <TableCell>
                    {/* 수정은 다른 표처럼 연필 단추, 비활성화·활성화는 테두리 단추에 아이콘·색을 달리해 구분(2026-10-27 U-07 피드백) */}
                    <div className="flex items-center justify-end gap-1">
                      <Button size="icon" variant="ghost" title="수정" aria-label={`${t.name} 수정`} onClick={() => setEditing(t)}>
                        <Pencil className="h-4 w-4" />
                      </Button>
                      <Button
                        size="sm"
                        variant="outline"
                        className={cn(
                          "w-24 gap-1",
                          t.active ? "text-destructive hover:text-destructive" : "text-emerald-700 hover:text-emerald-700",
                        )}
                        disabled={setActive.isPending}
                        onClick={async () => {
                          if (t.active) {
                            const ok = await confirm({
                              title: `'${t.name}' 휴가 종류를 비활성화할까요?`,
                              description: "새로 신청·등록할 때 고를 수 없게 됩니다. 이미 낸 휴가와 기록은 그대로 남고, 언제든 다시 활성화할 수 있습니다.",
                              confirmText: "비활성화",
                            });
                            if (!ok) return;
                          }
                          setActive.mutate({ t, active: !t.active });
                        }}
                      >
                        {t.active ? <Ban className="h-4 w-4" /> : <CheckCircle2 className="h-4 w-4" />}
                        {t.active ? "비활성화" : "활성화"}
                      </Button>
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </CardContent>
      </Card>
      {(creating || editing) && (
        <LeaveTypeDialog
          type={editing}
          onClose={() => {
            setCreating(false);
            setEditing(null);
          }}
          onSaved={() => {
            setCreating(false);
            setEditing(null);
            invalidate();
          }}
        />
      )}
    </div>
  );
}

function LeaveTypeDialog({
  type,
  onClose,
  onSaved,
}: {
  type: LeaveType | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const isEdit = !!type;
  const [form, setForm] = useState<LeaveTypeInput>({
    code: type?.code ?? "",
    name: type?.name ?? "",
    deductDays: type?.deductDays ?? 1,
    paid: type?.paid ?? true,
    portion: type?.portion ?? "FULL",
    annualDeductionMode: type?.annualDeductionMode ?? "DEDUCT",
    hiddenFromCoworkers: type?.hiddenFromCoworkers ?? false,
    colorHex: type?.colorHex ?? "#20529c",
    sortOrder: type?.sortOrder ?? 0,
    active: type?.active ?? true,
  });
  const set = <K extends keyof LeaveTypeInput>(k: K, v: LeaveTypeInput[K]) =>
    setForm((f) => ({ ...f, [k]: v }));
  // 병가는 회사 규칙상 종일로만 쓴다(2026-10-28, 서버 LeaveTypeService 도 반차·시간차를 거부)
  const isSick = form.code === SICK_LEAVE_CODE;
  const portion: LeavePortion = isSick ? "FULL" : form.portion;

  const save = useMutation({
    mutationFn: () => {
      const body = { ...form, portion };
      return isEdit && type ? leaveTypeApi.update(type.id, body) : leaveTypeApi.create(body);
    },
    onSuccess: () => {
      toast({ title: "저장되었습니다.", variant: "success" });
      onSaved();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    // 공용 창: 바깥 클릭·Esc 로 닫힘
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle className="text-base">{isEdit ? "휴가 종류 수정" : "휴가 종류 추가"}</DialogTitle>
          <DialogDescription className="sr-only">휴가 종류의 이름·차감 일수·단위·연차 차감 방식을 정합니다.</DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="grid grid-cols-2 gap-3">
            <div className="space-y-2">
              <Label htmlFor="leave-type-name">이름</Label>
              <Input id="leave-type-name" value={form.name} maxLength={60} onChange={(e) => set("name", e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label htmlFor="leave-type-code">코드</Label>
              <Input
                id="leave-type-code"
                value={form.code}
                maxLength={40}
                disabled={isEdit}
                onChange={(e) => set("code", e.target.value.toUpperCase())}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="leave-type-deduct">차감 일수</Label>
              <Input
                id="leave-type-deduct"
                type="number"
                step="0.125"
                value={form.deductDays}
                onChange={(e) => set("deductDays", Number(e.target.value))}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="leave-type-color">색상</Label>
              <Input id="leave-type-color" type="color" value={form.colorHex} onChange={(e) => set("colorHex", e.target.value)} />
            </div>
          </div>
          <ToggleRow label="유급" checked={form.paid} onChange={(v) => set("paid", v)} />
          <div className="space-y-2">
            <Label htmlFor="leave-type-portion">단위</Label>
            <Select value={portion} disabled={isSick} onValueChange={(v) => set("portion", v as LeavePortion)}>
              <SelectTrigger id="leave-type-portion" aria-describedby={isSick ? "leave-type-portion-sick" : undefined}>
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {(Object.keys(PORTION_LABEL) as LeavePortion[]).map((p) => (
                  <SelectItem key={p} value={p}>
                    {PORTION_LABEL[p]}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            {isSick && (
              <p id="leave-type-portion-sick" className="text-xs text-muted-foreground">
                병가는 회사 규칙상 종일로만 씁니다.
              </p>
            )}
          </div>
          <div className="space-y-2">
            <Label id="leave-type-deduction-mode">연차 차감 방식</Label>
            {/* 설명 길이와 상관없이 세 칸 높이를 같게(가장 긴 칸에 맞춤, 2026-10-26 2차 테스트 피드백) */}
            <div className="grid auto-rows-fr gap-2" role="radiogroup" aria-labelledby="leave-type-deduction-mode">
              {DEDUCTION_MODES.map((m) => (
                <button
                  key={m}
                  type="button"
                  role="radio"
                  aria-checked={form.annualDeductionMode === m}
                  onClick={() => set("annualDeductionMode", m)}
                  className={`w-full rounded-md border p-3 text-left transition-colors ${
                    form.annualDeductionMode === m ? "border-primary bg-primary/5" : "hover:bg-muted/50"
                  }`}
                >
                  <p className="text-sm font-medium">{ANNUAL_DEDUCTION_LABEL[m]}</p>
                  <p className="text-xs text-muted-foreground">{DEDUCTION_MODE_DESC[m]}</p>
                </button>
              ))}
            </div>
          </div>
          <ToggleRow
            label="동료에게 휴가 종류 비공개"
            desc="본인·결재자(맡은 팀장·인사관리자)에게는 그대로 보이고, 동료의 캘린더·대시보드에는 '휴가'로만 보입니다. 예: 병가·경조사 휴가"
            checked={form.hiddenFromCoworkers}
            onChange={(v) => set("hiddenFromCoworkers", v)}
          />
          {isEdit && (
            <ToggleRow label="활성화" checked={form.active ?? true} onChange={(v) => set("active", v)} />
          )}
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button
            onClick={async () => {
              const ok = await confirm({
                title: isEdit ? `'${form.name}' 휴가 종류를 저장할까요?` : `'${form.name}' 휴가 종류를 추가할까요?`,
                confirmText: isEdit ? "저장" : "추가",
              });
              if (ok) save.mutate();
            }}
            disabled={save.isPending || !form.name.trim() || (!isEdit && !form.code?.trim())}
          >
            저장
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 관리 › 휴가 관리 › 포상 · 경조사 · 공가 탭(ManagedSettingPages, 2026-11-19 사용자 요청으로 시스템 설정 탭에서 옮김) */
export function RulesTab() {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const { data: awards = [] } = useQuery({ queryKey: ["awardRules"], queryFn: policyRulesApi.awards });
  const { data: specials = [] } = useQuery({ queryKey: ["specialRules"], queryFn: policyRulesApi.specials });
  const { data: types = [] } = useQuery({ queryKey: ["leaveTypes", "all"], queryFn: () => leaveTypeApi.list(true) });
  // 규정을 붙일 수 있는 종류: 연차와 무관한 휴가(경조사·공가 등). 종류마다 카드를 따로 둔다
  const ruleTypes = types.filter((t) => t.annualDeductionMode === "NONE" && t.active);
  // 종류가 꺼졌거나 연차 차감으로 바뀌어 카드가 없는 규정도 고치거나 지울 수 있게 따로 모아 보여 준다
  const orphans = specials.filter((r) => !ruleTypes.some((t) => t.code === r.leaveTypeCode));
  const typeName = (code: string | null) => types.find((t) => t.code === code)?.name ?? code ?? "-";

  /** 장기근속 포상 추가 창 */
  const [addingAward, setAddingAward] = useState(false);

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  const delAward = useMutation({
    mutationFn: (id: number) => policyRulesApi.removeAward(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["awardRules"] }),
    onError: err,
  });

  return (
    // 칸(카드)이 안의 표 너비만큼 늘어나 화면 밖으로 나가지 않게 min-w-0: 표는 카드 안에서 좌우로 밀린다.
    // auto-rows-fr: 카드 높이를 모두 가장 큰 카드에 맞춘다(2026-11-19 사용자 요청: 박스 크기 항상 같게).
    // 표 상자는 TABLE_FIXED_BOX 로 높이 고정이라 데이터가 늘어도 카드가 커지지 않고 상자 안에서 스크롤한다(같은 날 후속 요청).
    // 두 칸은 칸 하나가 34.5rem(카드 안 표가 관리 칸까지 다 들어가는 폭) 이상일 때만, 아니면 한 칸에 하나씩 넓게 쌓는다:
    // 화면 폭(lg)으로 나누던 때는 메뉴와 두 번째 사이드바를 다 펼친 1280~1440px 화면에서 카드가 좁아 관리 칸이 스크롤 안에
    // 숨었다(2026-11-23). 넓어도 세 칸은 되지 않게 칸 최소 폭은 절반 이상
    <div className="grid auto-rows-fr grid-cols-[repeat(auto-fit,minmax(min(100%,max(34.5rem,calc((100%_-_1.5rem)/2))),1fr))] gap-6 [&>*]:min-w-0">
      {/* 카드 안 표 상자는 테두리를 두르고 카드 아래까지 채운다(2026-11-19 사용자 요청: 일반 포상휴가 카드와 같은 모양, 크기 맞춤) */}
      <Card className="flex flex-col">
        <CardHeader>
          <div className="flex items-start justify-between gap-3">
            <CardTitle className="text-base">장기근속 포상휴가</CardTitle>
            <Button size="sm" onClick={() => setAddingAward(true)} aria-label="장기근속 포상 추가">
              <Plus className="h-4 w-4" /> 추가
            </Button>
          </div>
        </CardHeader>
        <CardContent className="flex flex-1 flex-col">
          <div className="flex-1 overflow-hidden rounded-md border">
          <RuleTable rows={awards.map((a) => ({ id: a.id, cells: [`${a.years}년`, `${a.bonusDays}일`, a.name ?? "-"], values: [a.years, a.bonusDays, a.name] }))}
            containerClassName={TABLE_FIXED_BOX}
            headers={["근속", "포상", "명칭"]} deleting={delAward.isPending} onDelete={async (id) => {
              const ok = await confirm({ title: "포상휴가 규칙을 삭제할까요?", confirmText: "삭제", destructive: true });
              if (ok) delAward.mutate(id);
            }} />
          </div>
        </CardContent>
        {addingAward && <AwardRuleAddDialog onClose={() => setAddingAward(false)} />}
      </Card>

      {/* 일반 포상 항목(2026-10-23): 장기근속 포상 옆. 신청 자동 승인 스위치는 포상 관리 › 자동 승인 탭에 있다(2026-11-19) */}
      <AwardItemsCard fixedHeight />

      {ruleTypes.map((t) => (
        <SpecialRuleCard key={t.code} typeCode={t.code} typeName={t.name}
          rules={specials.filter((r) => r.leaveTypeCode === t.code)} />
      ))}
      {orphans.length > 0 && <SpecialRuleCard typeName="그 밖의" rules={orphans} typeNameOf={typeName} />}
    </div>
  );
}

/** 장기근속 포상 규칙 추가 창(2026-10-26 사용자 요청: 추가는 창에서 입력에만 집중) */
function AwardRuleAddDialog({ onClose }: { onClose: () => void }) {
  const { toast } = useToast();
  const qc = useQueryClient();
  const [years, setYears] = useState(5);
  const [days, setDays] = useState(3);
  const [name, setName] = useState("");
  const add = useMutation({
    mutationFn: () => policyRulesApi.createAward({ years, bonusDays: days, name: name.trim() || null }),
    onSuccess: () => {
      toast({ title: "포상휴가 규칙을 추가했습니다.", variant: "success" });
      void qc.invalidateQueries({ queryKey: ["awardRules"] });
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-sm">
        <DialogHeader>
          <DialogTitle>장기근속 포상 추가</DialogTitle>
          <DialogDescription>근속 {years}년이 되는 연차 기간에 {days}일을 더해 부여합니다.</DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor="award-years">근속(년)</Label>
            <Input id="award-years" type="number" min={1} className="w-28" value={years} autoFocus
              onChange={(e) => setYears(Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="award-days">포상(일)</Label>
            <Input id="award-days" type="number" step="0.5" className="w-28" value={days}
              onChange={(e) => setDays(Number(e.target.value))} />
          </div>
          <div className="space-y-2">
            <Label htmlFor="award-name">명칭</Label>
            <Input id="award-name" value={name} maxLength={60} onChange={(e) => setName(e.target.value)} placeholder="예: 5년 근속 포상" />
          </div>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button onClick={() => add.mutate()} disabled={add.isPending}>
            추가
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 경조사·공가처럼 연차와 무관한 휴가 종류 하나의 규정: "추가" 버튼(창) + 목록. 규정이 있으면 신청할 때 하나를 골라야 한다 */
function SpecialRuleCard({
  typeCode,
  typeName,
  rules,
  typeNameOf,
}: {
  /** 규정을 추가할 휴가 종류. 없으면 목록만(신청에 쓰이지 않는 규정 모음) */
  typeCode?: string;
  typeName: string;
  rules: SpecialRule[];
  /** 여러 종류가 섞인 목록이면 종류 열을 보여 준다 */
  typeNameOf?: (code: string | null) => string;
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<SpecialRule | null>(null);
  /** 추가 창(2026-10-26 사용자 요청: 추가는 창에서 입력에만 집중) */
  const [adding, setAdding] = useState(false);
  const reasonLabel = typeCode === "CONDOLENCE" ? "사유/관계" : "사유";

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  // 신청 창의 규정 목록은 휴가 종류에 붙어 온다: 함께 새로 받아야 지운 규정을 고르지 않는다(오류 분석 L7, 수정 창과 같음)
  const invalidateSpecials = () => {
    void qc.invalidateQueries({ queryKey: ["specialRules"] });
    void qc.invalidateQueries({ queryKey: ["leaveTypes"] });
  };
  const remove = useMutation({
    mutationFn: (id: number) => policyRulesApi.removeSpecial(id),
    onSuccess: invalidateSpecials,
    onError: err,
  });

  return (
    <Card className="flex flex-col">
      <CardHeader>
        <div className="flex items-start justify-between gap-3">
          <CardTitle className="text-base">{typeName} 규정</CardTitle>
          {typeCode && (
            <Button size="sm" onClick={() => setAdding(true)} aria-label={`${typeName} 규정 추가`}>
              <Plus className="h-4 w-4" /> 추가
            </Button>
          )}
        </div>
        {/* 부가 설명은 없앴다(2026-11-19 사용자 요청). 쓰이지 않는 규정이 된 경우의 안내만 남긴다 */}
        {!typeCode && (
          <p className="text-xs text-muted-foreground">
            휴가 종류가 꺼졌거나 연차에서 빼는 방식으로 바뀌어, 신청할 때 쓰이지 않는 규정입니다.
          </p>
        )}
      </CardHeader>
      <CardContent className="flex flex-1 flex-col">
        <div className="flex-1 overflow-hidden rounded-md border">
        <RuleTable
          containerClassName={TABLE_FIXED_BOX}
          rows={rules.map((r) => {
            const basis = DAY_BASIS_LABEL[r.dayBasis];
            const cells = [r.name, `${r.days}일`, DAY_BASIS_SHORT_LABEL[r.dayBasis],
              r.annualLimit != null ? `${r.annualLimit}회` : "제한 없음"];
            const values: SortValue[] = [r.name, r.days, r.dayBasis, r.annualLimit ?? Number.MAX_SAFE_INTEGER];
            // 사유·일수·기준 칸에 마우스를 올리면 일수 기준 전체 안내가 보인다(2026-10-23 사용자 요청)
            const titles = [basis, basis, basis, undefined];
            return typeNameOf
              ? { id: r.id, cells: [typeNameOf(r.leaveTypeCode), ...cells], values: [typeNameOf(r.leaveTypeCode), ...values],
                  titles: [undefined, ...titles] }
              : { id: r.id, cells, values, titles };
          })}
          headers={typeNameOf ? ["종류", "사유", "일수", "기준", "연간 횟수"] : [reasonLabel, "일수", "기준", "연간 횟수"]}
          onEdit={(id) => setEditing(rules.find((r) => r.id === id) ?? null)}
          deleting={remove.isPending}
          onDelete={async (id) => {
            const ok = await confirm({ title: `${typeName} 규정을 삭제할까요?`, confirmText: "삭제", destructive: true });
            if (ok) remove.mutate(id);
          }} />
        </div>
      </CardContent>
      {editing && <SpecialRuleEditDialog rule={editing} onClose={() => setEditing(null)} />}
      {adding && typeCode && (
        <SpecialRuleEditDialog create={{ typeCode, typeName }} onClose={() => setAdding(false)} />
      )}
    </Card>
  );
}

/** 관리 › 블랙아웃 화면(ManagedSettingPages, 2026-11-19 사용자 요청으로 시스템 설정 탭에서 옮김) */
export function BlackoutTab() {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const { data: rows = [] } = useQuery({ queryKey: ["blackouts"], queryFn: policyRulesApi.blackouts });
  /** 달력에서 고른 날짜와 그 이어진 묶음(묶음마다 금지 기간 하나) */
  const [dates, setDates] = useState<string[]>([]);
  const [spans, setSpans] = useState<DateSpan[]>([]);
  const [name, setName] = useState("");
  /** 일정만 보이는 달력에서 날짜 고르기 */
  const [picking, setPicking] = useState(false);
  /** 추가·수정 확인 창: 저장 전에 겹치는 휴가와 처리 결과를 보여 준다 */
  const [saving, setSaving] = useState<{ editing?: Blackout; initial?: { spans: DateSpan[]; name: string } } | null>(null);
  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });

  const del = useMutation({
    mutationFn: (id: number) => policyRulesApi.removeBlackout(id),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["blackouts"] });
      // 풀린 날짜가 신청 미리보기·캘린더에 바로 보이게(오류 분석 L9, 저장 때와 같음)
      invalidateLeaveData(qc);
    },
    onError: err,
  });

  return (
    // 금지 기간 표 아래에 겹치는 기존 휴가 처리 방식(2026-11-19 사용자 요청: 연차 정책 탭 5번에서 옮김)
    <div className="max-w-3xl space-y-4">
    <Card>
      <CardHeader><CardTitle className="text-base">연차 사용 금지 기간 (블랙아웃)</CardTitle></CardHeader>
      <CardContent className="space-y-3">
        <div className="flex flex-wrap items-end gap-2">
          <div className="space-y-1">
            <span className="text-xs font-medium">날짜</span>
            {/* 고른 날짜는 버튼 글자로 보인다(고르기 전엔 "달력에서 고르기", 2026-11-19 사용자 요청) */}
            <div className="flex h-9 items-center">
              {/* 너비 고정: 날짜를 골라 글자가 길어져도 명칭 칸이 밀리지 않는다 */}
              <Button size="sm" variant="outline" className="w-60 justify-start" onClick={() => setPicking(true)}
                title={spans.length > 0 ? formatSpans(spans) : undefined}>
                <CalendarRange className="h-4 w-4 shrink-0" />
                <span className="min-w-0 truncate">{spans.length > 0 ? formatSpans(spans) : "달력에서 고르기"}</span>
              </Button>
            </div>
          </div>
          <div className="space-y-1 flex-1"><Label htmlFor="blackout-name" className="text-xs">명칭</Label>
            <Input id="blackout-name" value={name} maxLength={100} onChange={(e) => setName(e.target.value)} placeholder="예: 연말 결산 기간" /></div>
          <Button
            size="sm"
            onClick={() => setSaving({ initial: { spans, name: name.trim() } })}
            disabled={!name.trim() || spans.length === 0}
          ><Plus className="h-4 w-4" /> 추가</Button>
        </div>
        {/* 표 상자는 테두리를 두르고 높이를 고정한다: 항목 수와 상관없이 카드 크기가 늘 같고, 많으면 상자 안에서 스크롤
            (2026-11-19 사용자 요청: 포상·경조사·공가 카드처럼) */}
        <div className="overflow-hidden rounded-md border">
        <RuleTable rows={rows.map((b) => ({ id: b.id, cells: [`${b.startDate} ~ ${b.endDate}`, b.name], values: [`${b.startDate} ${b.endDate}`, b.name] }))}
          containerClassName={TABLE_FIXED_BOX}
          headers={["기간", "명칭"]}
          onEdit={(id) => {
            const editing = rows.find((b) => b.id === id);
            if (editing) setSaving({ editing });
          }}
          deleting={del.isPending}
          onDelete={async (id) => {
            const ok = await confirm({ title: "사용 금지 기간을 삭제할까요?", confirmText: "삭제", destructive: true });
            if (ok) del.mutate(id);
          }} />
        </div>
      </CardContent>
      {picking && (
        <DateRangePickerDialog
          title="금지 기간 선택"
          initialDates={dates}
          bridge="workday"
          onPick={(picked, pickedSpans) => {
            setDates(picked);
            setSpans(pickedSpans);
            setPicking(false);
          }}
          onClose={() => setPicking(false)}
        />
      )}
      {saving && (
        <BlackoutSaveDialog
          editing={saving.editing}
          initial={saving.initial}
          // 취소·닫기로 돌아오면 입력한 명칭을 그대로 둔다
          onSaved={() => {
            if (saving.initial) {
              setName("");
              setDates([]);
              setSpans([]);
            }
          }}
          onClose={() => setSaving(null)}
        />
      )}
    </Card>
    <BlackoutConflictCard />
    </div>
  );
}

/**
 * 금지 기간을 등록·늘려 수정할 때 겹치는 기존 휴가 처리 방식. 예전엔 연차 정책 탭 5번 상자였고, 2026-11-19 사용자 요청으로
 * 블랙아웃 탭 금지 기간 표 아래로 옮겼다(그 탭은 같은 날 관리 › 블랙아웃으로). 이 화면에는 저장 버튼이 없어 고르는 즉시 저장한다(값은 연차 정책 한 줄의 칸이라
 * 지금 정책 전체에 이 칸만 바꿔 보낸다. 연차 정책 탭에 저장 안 한 입력이 있으면 그 탭이 "다른 곳에서 바뀜"을 알린다).
 */
function BlackoutConflictCard() {
  const { toast } = useToast();
  const qc = useQueryClient();
  const { data: policy } = useQuery({ queryKey: ["policy"], queryFn: policyApi.get });
  const save = useMutation({
    mutationFn: (mode: BlackoutConflictMode) => {
      if (!policy) throw new Error("정책을 불러오지 못했습니다.");
      return policyApi.update({ ...policyForm(policy), blackoutConflictMode: mode });
    },
    onSuccess: (saved) => {
      toast({ title: `겹치는 기존 휴가: ${BLACKOUT_CONFLICT_LABEL[saved.blackoutConflictMode]}(으)로 저장했습니다.`, variant: "success" });
      void qc.invalidateQueries({ queryKey: ["policy"] });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  const current = save.isPending && save.variables ? save.variables : policy?.blackoutConflictMode;

  return (
    <Card>
      <CardHeader>
        <CardTitle id="policy-blackout-conflict" className="text-base">사용 금지 기간을 등록할 때 겹치는 기존 휴가</CardTitle>
        <p className="text-xs text-muted-foreground">
          금지 기간을 새로 등록하거나 고칠 때, 그 기간과 겹치는 휴가를 어떻게 처리할지 정합니다. 고르면 바로 저장됩니다.
        </p>
      </CardHeader>
      <CardContent className="space-y-3">
        <div className="grid gap-2 md:grid-cols-2" role="radiogroup" aria-labelledby="policy-blackout-conflict">
          {(Object.keys(BLACKOUT_CONFLICT_LABEL) as BlackoutConflictMode[]).map((mode) => (
            <label
              key={mode}
              className={cn(
                "flex cursor-pointer gap-3 rounded-md border p-3 text-sm",
                current === mode && "border-primary bg-primary/5",
              )}
            >
              <input
                type="radio"
                name="blackoutConflictMode"
                className="mt-0.5"
                checked={current === mode}
                disabled={!policy || save.isPending}
                onChange={() => save.mutate(mode)}
              />
              {/* 선택지 이름을 감싸개 span 에 바로 두어 label 의 글자로 바로 읽히게(설명은 굵기를 되돌린다) */}
              <span className="font-medium">
                {BLACKOUT_CONFLICT_LABEL[mode]}
                {mode === "KEEP_APPROVED" && " (기본)"}
                <span className="block text-xs font-normal text-muted-foreground">
                  {mode === "KEEP_APPROVED"
                    ? "승인된 휴가(취소 요청 중 포함)는 그대로 두고, 결재 대기 휴가만 자동 반려합니다."
                    : "승인된 휴가(취소 요청 중 포함)도 자동 취소하고 연차를 돌려주며, 결재 대기 휴가는 자동 반려합니다."}
                </span>
              </span>
            </label>
          ))}
        </div>
        <p className="text-xs text-muted-foreground">
          경조사·공가처럼 연차와 무관인 종류(금지 기간에도 신청 가능)는 처리하지 않습니다. 처리된 휴가마다 당사자에게 메일과 알림이
          갑니다. 바꿔도 이미 등록된 금지 기간의 휴가는 다시 처리하지 않습니다.
        </p>
      </CardContent>
    </Card>
  );
}

function RuleTable({
  headers,
  rows,
  onEdit,
  onDelete,
  deleting = false,
  containerClassName = TABLE_SCROLL_BOX,
}: {
  headers: string[];
  /** 표 스크롤 상자 클래스. 기본은 높이 상한(TABLE_SCROLL_BOX), 포상 · 경조사 · 공가·블랙아웃 카드들은 높이 고정(TABLE_FIXED_BOX) */
  containerClassName?: string;
  /** values: 열마다 정렬에 쓸 값(숫자·날짜 등). 없으면 화면 글자로 정렬 */
  rows: { id: number; cells: string[]; values?: SortValue[]; titles?: (string | undefined)[] }[];
  /** 있으면 줄마다 수정 버튼 */
  onEdit?: (id: number) => void;
  onDelete: (id: number) => void;
  /** 삭제 요청이 처리 중이면 삭제 버튼을 막는다(두 번 눌러 오류 알림이 나지 않게) */
  deleting?: boolean;
}) {
  const accessors = Object.fromEntries(
    headers.map((_, i) => [String(i), (r: (typeof rows)[number]) => (r.values ?? r.cells)[i]]),
  );
  const { sorted, sort, toggle } = useTableSort(rows, accessors);
  return (
    // 한 줄로 두고 좁으면 좌우로 민다(화면을 줄이면 글자가 아래로 꺾여 줄이 높아지던 것). 규정이 많아지면 상자 안에서 스크롤
    <Table className="whitespace-nowrap" containerClassName={containerClassName}>
      <TableHeader className={TABLE_STICKY_HEADER}>
        <TableRow>
          {headers.map((h, i) => (
            <SortableTableHead key={h} sortKey={String(i)} sort={sort} onSort={toggle}>
              {h}
            </SortableTableHead>
          ))}
          <TableHead className="text-right">관리</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {sorted.length > 0 ? sorted.map((r) => (
          <TableRow key={r.id}>
            {r.cells.map((c, i) => <TableCell key={i} title={r.titles?.[i]}>{c}</TableCell>)}
            <TableCell className="text-right">
              {onEdit && (
                <Button size="icon" variant="ghost" aria-label={`${r.cells.join(" ")} 수정`} onClick={() => onEdit(r.id)}>
                  <Pencil className="h-4 w-4" />
                </Button>
              )}
              <Button size="icon" variant="ghost" aria-label={`${r.cells.join(" ")} 삭제`} onClick={() => onDelete(r.id)}
                disabled={deleting}>
                <Trash2 className="h-4 w-4 text-destructive" />
              </Button>
            </TableCell>
          </TableRow>
        )) : (
          <TableRow><TableCell colSpan={headers.length + 1} className="py-6 text-center text-muted-foreground">등록된 항목이 없습니다.</TableCell></TableRow>
        )}
      </TableBody>
    </Table>
  );
}
