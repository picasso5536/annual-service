import { useId, useState } from "react";
import { createPortal } from "react-dom";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import { AlertTriangle, CalendarRange, FileText, Pencil, Plus, Save, Trash2, PlayCircle } from "lucide-react";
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
  type WorkHours,
} from "@/api/policy";
import {
  ANNUAL_DEDUCTION_LABEL,
  DAY_BASIS_LABEL,
  DAY_BASIS_SHORT_LABEL,
  type AnnualDeductionMode,
  type LeavePortion,
  type LeaveType,
  type SpecialRuleDayBasis,
} from "@/types";
import { formatDays } from "@/lib/leaveFormat";
import { useTableSort, type SortValue } from "@/lib/useTableSort";
import { useServerForm } from "@/lib/useServerForm";
import { POLICY_TABS, sectionOf } from "@/lib/pageSections";
import { policyTabMeta } from "./policyNav";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Switch } from "@/components/ui/switch";
import { Badge } from "@/components/ui/badge";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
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
} from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import TimeSelect from "@/components/TimeSelect";
import { useConfirm } from "@/components/ui/confirm";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import { cn } from "@/lib/utils";
import HolidayTab from "./HolidayTab";
import PromotionTab from "./PromotionTab";
import SpecialRuleEditDialog from "./SpecialRuleEditDialog";
import DayBasisSelect from "./DayBasisSelect";
import BlackoutSaveDialog from "./BlackoutSaveDialog";
import DateRangePickerDialog from "@/features/calendar/DateRangePickerDialog";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";
import AutomationTab from "./AutomationTab";
import BackupTab from "./BackupTab";
import AwardItemsCard from "@/features/award/AwardItemsCard";

const PORTION_LABEL: Record<LeavePortion, string> = {
  FULL: "종일",
  HALF: "반차",
  HOURLY: "시간차",
};

const DEDUCTION_MODES: AnnualDeductionMode[] = ["DEDUCT", "EXHAUST_FIRST", "NONE"];

const DEDUCTION_MODE_DESC: Record<AnnualDeductionMode, string> = {
  DEDUCT: "쓴 일수만큼 연차에서 뺍니다. 예: 연차·반차·시간차",
  EXHAUST_FIRST: "남은 연차를 다 쓴 뒤(1일 미만)에만 신청할 수 있고, 승인되면 남은 연차(1일 미만)는 소멸됩니다. 예: 병가",
  NONE: "연차와 상관없이 신청하고 연차에서 빼지 않습니다. 예: 경조사·공가",
};

export default function PolicyPage() {
  // ?tab=backup 처럼 주소로 탭을 열 수 있다(알림의 "백업 확인하기"). 탭 이름은 상단 위치 표시와 같이 쓴다
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(POLICY_TABS, params.get("tab")).value;
  const changeTab = (v: string) => setParams(v === "policy" ? {} : { tab: v }, { replace: true });
  // 한 번 연 탭은 다른 탭으로 옮겨도 숨기기만 하고 그대로 둔다: 저장하지 않은 입력이 탭을 옮기는 순간 사라졌다
  const [visited, setVisited] = useState<Set<string>>(() => new Set([tab]));
  if (!visited.has(tab)) setVisited(new Set(visited).add(tab));
  /** 넓은 화면 제목 줄 오른쪽 자리: 고른 탭이 주 버튼을 여기에 띄운다 */
  const [headerActions, setHeaderActions] = useState<HTMLDivElement | null>(null);
  const panel = (value: string, content: React.ReactNode) =>
    visited.has(value) && (
      <TabsContent value={value} forceMount className="data-[state=inactive]:hidden">
        {content}
      </TabsContent>
    );
  return (
    <div className="space-y-6">
      {/* 1280px 미만: 화면 제목 + 가로 탭. 그 이상: 탭 목록은 두 번째 사이드바(PolicySideNav)라 고른 탭 이름·설명을 제목으로 */}
      <div className="xl:hidden">
        <h1 className="text-2xl font-bold">시스템 설정</h1>
        <p className="text-sm text-muted-foreground">연차 운영 정책과 휴가 종류를 설정합니다.</p>
      </div>
      <div className="hidden items-end justify-between gap-4 xl:flex">
        <div>
          <h1 className="text-2xl font-bold">{sectionOf(POLICY_TABS, tab).label}</h1>
          <p className="text-sm text-muted-foreground">{policyTabMeta(tab).description}</p>
        </div>
        {/* 탭의 주 버튼(예: 휴가 종류 추가)을 제목과 같은 줄 오른쪽에 둔다(2026-10-21 사용자 요청) */}
        <div ref={setHeaderActions} className="shrink-0" />
      </div>
      <Tabs value={tab} onValueChange={changeTab}>
        <TabsList className="h-auto flex-wrap xl:hidden">
          {POLICY_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        {panel("policy", <PolicyTab />)}
        {panel("types", <LeaveTypeTab headerActions={tab === "types" ? headerActions : null} />)}
        {panel("rules", <RulesTab />)}
        {panel("blackout", <BlackoutTab />)}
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
 * 촉진 설정은 자동화 탭에서 따로 저장하므로, 넣어 두면 다른 관리자가 자동화 탭만 바꿔도
 * 이 화면에 "다른 사람이 바꿨습니다"가 잘못 뜬다.
 */
function policyForm(p: Policy): PolicyInput {
  const { id: _id, promotionEnabled: _enabled, promotionMonths: _months, ...rest } = p;
  void _id;
  void _enabled;
  void _months;
  return rest;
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
  // 화면을 나갈 때 "저장"을 고르면 확인 창 없이 바로 저장한다(나가기 확인 창이 이미 물었다)
  useUnsavedChanges("연차 정책", dirty, () =>
    form ? save.mutateAsync(form).then(() => true, () => false) : Promise.resolve(false));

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

  // 한 상자 안에 분류(부여 기준 · 사용 규칙 · 근속 가산 · 사용 통제)를 위에서 아래로 늘어놓고 가로줄로 나눈다.
  // 아주 넓은 화면(1536px 이상)은 오른쪽에 저장된 정책 요약, 그보다 좁으면 요약이 입력 아래로(2026-10-21 사용자 요청)
  return (
    <div className="grid gap-6 2xl:grid-cols-[minmax(0,48rem)_minmax(18rem,22rem)] 2xl:items-start">
    <div className="min-w-0 space-y-4">
      {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
      <Card>
        <CardContent className="pt-6">
          <PolicySection title="부여 기준" first>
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
                  <Input
                    id="policy-fiscal-month"
                    type="number"
                    min={1}
                    max={12}
                    value={form.fiscalStartMonth}
                    onChange={(e) => set("fiscalStartMonth", Number(e.target.value))}
                  />
                </div>
                <div className="space-y-2">
                  <Label htmlFor="policy-fiscal-day">회계 시작 일</Label>
                  <Input
                    id="policy-fiscal-day"
                    type="number"
                    min={1}
                    max={31}
                    value={form.fiscalStartDay}
                    onChange={(e) => set("fiscalStartDay", Number(e.target.value))}
                  />
                </div>
              </div>
            )}
            <GrantRunTimeField value={form.grantRunTime} onChange={(v) => set("grantRunTime", v)} />
          </PolicySection>

          <PolicySection title="사용 규칙">
            <ToggleRow
              label="반차 사용 허용"
              checked={form.halfDayEnabled}
              onChange={(v) => set("halfDayEnabled", v)}
            />
            <ToggleRow
              label="시간차 사용"
              desc="1시간(0.125일) 단위, 한 건 1~3시간, 기본 꺼짐"
              checked={form.hourlyEnabled}
              onChange={(v) => set("hourlyEnabled", v)}
            />
            {(form.halfDayEnabled || form.hourlyEnabled) && form.workHours && (
              <WorkHoursField value={form.workHours} onChange={(v) => set("workHours", v)} />
            )}
            <ToggleRow
              label="연차 선사용 허용"
              desc="잔여 연차를 초과해 신청 가능(아래 상한까지)"
              checked={form.allowNegative}
              onChange={(v) => set("allowNegative", v)}
            />
            {form.allowNegative && (
              <NegativeLimitField value={form.negativeLimitDays} onChange={(v) => set("negativeLimitDays", v)} />
            )}
            <ToggleRow
              label="다음 연차 기간 예약 허용"
              desc="다음 기산일 이후 날짜도 신청(그 기간 예상 부여 일수 안에서, 다음 기간 끝까지)"
              checked={form.nextPeriodReservationEnabled}
              onChange={(v) => set("nextPeriodReservationEnabled", v)}
            />
          </PolicySection>

          <PolicySection title="근속 가산 연차">
            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-2">
                <Label htmlFor="policy-base-annual">기본 연차(1년 이상)</Label>
                <Input id="policy-base-annual" type="number" step="0.5" value={form.baseAnnualDays}
                  onChange={(e) => set("baseAnnualDays", Number(e.target.value))} />
              </div>
              <div className="space-y-2">
                <Label htmlFor="policy-max-annual">상한(최대 연차)</Label>
                <Input id="policy-max-annual" type="number" step="0.5" value={form.maxAnnualDays}
                  onChange={(e) => set("maxAnnualDays", Number(e.target.value))} />
              </div>
              <div className="space-y-2">
                <Label htmlFor="policy-seniority-step">가산 주기(년)</Label>
                <Input id="policy-seniority-step" type="number" min={1} value={form.seniorityStepYears}
                  onChange={(e) => set("seniorityStepYears", Number(e.target.value))} />
              </div>
              <div className="space-y-2">
                <Label htmlFor="policy-seniority-increment">가산량(일)</Label>
                <Input id="policy-seniority-increment" type="number" step="0.5" value={form.seniorityIncrementDays}
                  onChange={(e) => set("seniorityIncrementDays", Number(e.target.value))} />
              </div>
            </div>
            <p className="text-xs text-muted-foreground">
              예) 기본 15 · 주기 2년 · 가산 1일 · 상한 25 → 3년차 16일, 5년차 17일 … (근로기준법 기본값)
            </p>
            <ToggleRow label="1년 미만 월차 부여" desc="1개월 개근 시 1일" checked={form.monthlyAccrualEnabled}
              onChange={(v) => set("monthlyAccrualEnabled", v)} />
            {form.monthlyAccrualEnabled && (
              <div className="space-y-2">
                <Label htmlFor="policy-monthly-max">월차 상한(일)</Label>
                <Input id="policy-monthly-max" type="number" min={0} value={form.monthlyAccrualMax}
                  onChange={(e) => set("monthlyAccrualMax", Number(e.target.value))} />
              </div>
            )}
          </PolicySection>

          <PolicySection title="사용 통제">
            <div className="space-y-2">
              <Label htmlFor="policy-min-team-staff">팀 최소 보류 인원</Label>
              <Input id="policy-min-team-staff" type="number" min={0} value={form.minTeamStaff}
                aria-describedby="policy-min-team-staff-desc"
                onChange={(e) => set("minTeamStaff", Number(e.target.value))} />
              <p id="policy-min-team-staff-desc" className="text-xs text-muted-foreground">
                휴가 날마다 같은 부서에 최소 몇 명은 남아 있어야 하는지(명). 0이면 제한 없음. 모자라도 신청은 되고, 결재할 때
                경고합니다.
              </p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="policy-min-advance">최소 며칠 전까지 신청</Label>
              <Input id="policy-min-advance" type="number" min={0} value={form.minAdvanceDays}
                aria-describedby="policy-min-advance-desc"
                onChange={(e) => set("minAdvanceDays", Number(e.target.value))} />
              <p id="policy-min-advance-desc" className="text-xs text-muted-foreground">
                휴가 시작일 며칠 전까지 신청해야 하는지(일). 0이면 제한 없음. 연차처럼 차감하는 휴가에만 적용합니다.
              </p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="policy-max-consecutive">연속 사용 한도</Label>
              <Input id="policy-max-consecutive" type="number" min={0} value={form.maxConsecutiveDays}
                aria-describedby="policy-max-consecutive-desc"
                onChange={(e) => set("maxConsecutiveDays", Number(e.target.value))} />
              <p id="policy-max-consecutive-desc" className="text-xs text-muted-foreground">
                한 번에 이어서 쓸 수 있는 최대 일수(일). 0이면 제한 없음. 연차처럼 차감하는 휴가에만 적용합니다.
              </p>
            </div>
            <div className="space-y-2">
              <Label id="policy-blackout-conflict">사용 금지 기간을 등록할 때 겹치는 기존 휴가</Label>
              <div className="grid gap-2" role="radiogroup" aria-labelledby="policy-blackout-conflict">
                {(Object.keys(BLACKOUT_CONFLICT_LABEL) as BlackoutConflictMode[]).map((mode) => (
                  <label
                    key={mode}
                    className={cn(
                      "flex cursor-pointer gap-3 rounded-md border p-3 text-sm",
                      form.blackoutConflictMode === mode && "border-primary bg-primary/5",
                    )}
                  >
                    <input
                      type="radio"
                      name="blackoutConflictMode"
                      className="mt-0.5"
                      checked={form.blackoutConflictMode === mode}
                      onChange={() => set("blackoutConflictMode", mode)}
                    />
                    <span>
                      <span className="font-medium">
                        {BLACKOUT_CONFLICT_LABEL[mode]}
                        {mode === "KEEP_APPROVED" && " (기본)"}
                      </span>
                      <span className="block text-xs text-muted-foreground">
                        {mode === "KEEP_APPROVED"
                          ? "승인된 휴가(취소 요청 중 포함)는 그대로 두고, 결재 대기 휴가만 자동 반려합니다."
                          : "승인된 휴가(취소 요청 중 포함)도 자동 취소하고 연차를 돌려주며, 결재 대기 휴가는 자동 반려합니다."}
                      </span>
                    </span>
                  </label>
                ))}
              </div>
              <p className="text-xs text-muted-foreground">
                경조사·공가처럼 금지 기간에도 신청할 수 있는 종류는 처리하지 않습니다. 처리된 휴가마다 당사자에게 메일과 알림이
                갑니다. 정책을 바꿔도 이미 등록된 금지 기간의 휴가는 다시 처리하지 않습니다.
              </p>
            </div>
          </PolicySection>
        </CardContent>
      </Card>

    </div>
    {/* 정책 저장·전 직원 부여는 정책 요약 아래 한 줄(2026-10-21 사용자 요청). 넓은 화면에서는 요약과 함께 오른쪽에 붙어
        스크롤해도 보인다 */}
    <div className="max-w-3xl space-y-3 2xl:sticky 2xl:top-24 2xl:max-w-none">
      {data && <PolicySummary policy={data} />}
      <div className="flex flex-wrap gap-2">
        <Button
          className="flex-1"
          onClick={async () => {
            const ok = await confirm({
              title: "정책을 저장할까요?",
              description: "저장하면 이후 연차 계산에 바로 적용됩니다.",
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
          className="flex-1"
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
    { label: "반차 사용 허용", value: null, on: policy.halfDayEnabled },
    { label: "시간차 사용", value: null, on: policy.hourlyEnabled },
    // 켜져 있으면 "사용함" 대신 선사용 한도를 보인다
    {
      label: "연차 선사용 허용",
      value: policy.allowNegative ? `최대 ${days(policy.negativeLimitDays)}` : null,
      on: policy.allowNegative,
    },
    { label: "다음 연차 기간 예약 허용", value: null, on: policy.nextPeriodReservationEnabled },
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
 * 마이너스 연차 허용 아래의 당겨쓰기 상한(일). 차감 뒤 잔여가 −상한 아래로 가는 신청·승인을 서버가 막는다(2026-10-21).
 * 입력 중 범위를 벗어나면 저장할 값은 그대로 두고 칸만 빨갛게 표시한다(백업 보관 기간 입력과 같은 방식).
 */
function NegativeLimitField({ value, onChange }: { value: number; onChange: (v: number) => void }) {
  const [text, setText] = useState<string | null>(null);
  const invalid = text !== null && !isValidNegativeLimit(text);
  return (
    <div className="space-y-2">
      <Label htmlFor="policy-negative-limit">선사용 한도</Label>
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
/** 근무 시간: 반차 시각(오전 = 출근~경계, 오후 = 경계~퇴근)과 시간차 시각 계산 기준. 순서는 서버가 확인한다 */
function WorkHoursField({ value, onChange }: { value: WorkHours; onChange: (v: WorkHours) => void }) {
  const field = (key: keyof WorkHours, label: string) => (
    <div className="space-y-1">
      <Label htmlFor={`policy-work-${key}`} className="text-xs">
        {label}
      </Label>
      <TimeSelect
        id={`policy-work-${key}`}
        value={value[key]}
        onChange={(v) => onChange({ ...value, [key]: v })}
        fromHour={0}
        toHour={23}
        label={label}
      />
    </div>
  );
  return (
    <div className="space-y-2 rounded-md border p-3">
      <p className="text-sm font-medium">근무 시간 (반차·시간차 시각 기준)</p>
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        {field("workStart", "출근")}
        {field("workEnd", "퇴근")}
        {field("lunchStart", "점심 시작")}
        {field("lunchEnd", "점심 끝")}
        {field("halfDaySplit", "오전·오후 반차 경계")}
      </div>
      <p className="text-xs text-muted-foreground">
        오전 반차 {value.workStart}~{value.halfDaySplit}, 오후 반차 {value.halfDaySplit}~{value.workEnd}. 시간차는 점심시간을
        지나면 그만큼 늦게 끝나고, 같은 날 반차와 시각이 겹치면 신청할 수 없습니다.
      </p>
    </div>
  );
}

function GrantRunTimeField({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  const [hour, minute] = value.split(":");
  const warnings = useQuery({
    queryKey: ["grantTimeWarnings", value],
    queryFn: () => automationApi.grantTimeWarnings(value),
    staleTime: 60_000,
  });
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
      <p className="text-xs text-muted-foreground">
        직원마다 지금 기간 연차를 부여·재계산하고, 기산일이 지난 직원은 지난 기간 잔여를 소멸합니다(한국 시각, 기본 01:00).
        늦게 잡으면 그날 기산일인 직원은 그 시각까지 지난 기간 잔여가 보입니다.
      </p>
      {warnings.data?.map((w) => (
        <p key={w} className="flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-800">
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" /> {w}
        </p>
      ))}
    </div>
  );
}

/** 연차 정책 상자 안의 한 분류. 첫 분류가 아니면 위에 가로줄을 긋는다 */
function PolicySection({ title, first, children }: { title: string; first?: boolean; children: React.ReactNode }) {
  return (
    <section className={cn("space-y-4", !first && "mt-6 border-t pt-6")} aria-label={title}>
      <h2 className="text-base font-semibold">{title}</h2>
      {children}
    </section>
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
    <div className="flex items-center justify-between">
      <div>
        <p className="text-sm font-medium">{label}</p>
        {desc && <p className="text-xs text-muted-foreground">{desc}</p>}
      </div>
      <Switch checked={checked} onCheckedChange={onChange} aria-label={label} />
    </div>
  );
}

/** @param headerActions 넓은 화면 제목 줄 오른쪽 자리(이 탭을 보고 있을 때만). 있으면 "휴가 종류 추가"를 거기에 띄운다 */
function LeaveTypeTab({ headerActions }: { headerActions?: HTMLElement | null }) {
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
    blackout: (t) => t.allowedDuringBlackout,
    hidden: (t) => t.hiddenFromCoworkers,
    active: (t) => t.active,
  });

  // 종류의 이름·색·숨김·단위가 바뀌면 캘린더·신청 미리보기도 새로 받는다(오류 분석 L9)
  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: ["leaveTypes"] });
    invalidateLeaveData(qc);
  };

  const remove = useMutation({
    mutationFn: (id: number) => leaveTypeApi.remove(id),
    onSuccess: () => {
      toast({ title: "삭제되었습니다.", variant: "success" });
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
                <SortableTableHead sortKey="blackout" sort={sort} onSort={toggle}>금지 기간 신청</SortableTableHead>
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
                  <TableCell>{t.allowedDuringBlackout ? "가능" : "-"}</TableCell>
                  <TableCell>{t.hiddenFromCoworkers ? "종류 숨김" : "-"}</TableCell>
                  <TableCell>
                    <Badge variant={t.active ? "success" : "outline"}>
                      {t.active ? "사용" : "미사용"}
                    </Badge>
                  </TableCell>
                  <TableCell>
                    <div className="flex justify-end gap-1">
                      <Button size="sm" variant="ghost" aria-label={`${t.name} 수정`} onClick={() => setEditing(t)}>
                        수정
                      </Button>
                      <Button
                        size="icon"
                        variant="ghost"
                        aria-label={`${t.name} 삭제`}
                        onClick={async () => {
                          const ok = await confirm({
                            title: `'${t.name}' 휴가 종류를 삭제할까요?`,
                            confirmText: "삭제",
                            destructive: true,
                          });
                          if (ok) remove.mutate(t.id);
                        }}
                      >
                        <Trash2 className="h-4 w-4 text-destructive" />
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
    allowedDuringBlackout: type?.allowedDuringBlackout ?? false,
    hiddenFromCoworkers: type?.hiddenFromCoworkers ?? false,
    colorHex: type?.colorHex ?? "#4f46e5",
    sortOrder: type?.sortOrder ?? 0,
    active: type?.active ?? true,
  });
  const set = <K extends keyof LeaveTypeInput>(k: K, v: LeaveTypeInput[K]) =>
    setForm((f) => ({ ...f, [k]: v }));

  const save = useMutation({
    mutationFn: () => (isEdit && type ? leaveTypeApi.update(type.id, form) : leaveTypeApi.create(form)),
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
              <Input id="leave-type-name" value={form.name} onChange={(e) => set("name", e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label htmlFor="leave-type-code">코드</Label>
              <Input
                id="leave-type-code"
                value={form.code}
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
            <Select value={form.portion} onValueChange={(v) => set("portion", v as LeavePortion)}>
              <SelectTrigger id="leave-type-portion">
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
          </div>
          <div className="space-y-2">
            <Label id="leave-type-deduction-mode">연차 차감 방식</Label>
            <div className="space-y-2" role="radiogroup" aria-labelledby="leave-type-deduction-mode">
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
            label="연차 사용 금지 기간에도 신청 가능"
            desc="켜면 금지 기간에도 신청할 수 있습니다. 예: 경조사 휴가·공가"
            checked={form.allowedDuringBlackout}
            onChange={(v) => set("allowedDuringBlackout", v)}
          />
          <ToggleRow
            label="동료에게 휴가 종류 비공개"
            desc="본인·결재자(맡은 팀장·인사관리자)에게는 그대로 보이고, 동료의 캘린더·대시보드에는 '휴가'로만 보입니다. 예: 병가·경조사 휴가"
            checked={form.hiddenFromCoworkers}
            onChange={(v) => set("hiddenFromCoworkers", v)}
          />
          {isEdit && (
            <ToggleRow label="사용" checked={form.active ?? true} onChange={(v) => set("active", v)} />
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

function RulesTab() {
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

  const [aYears, setAYears] = useState(5);
  const [aDays, setADays] = useState(3);
  const [aName, setAName] = useState("");

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  const addAward = useMutation({
    mutationFn: () => policyRulesApi.createAward({ years: aYears, bonusDays: aDays, name: aName || null }),
    onSuccess: () => { setAName(""); qc.invalidateQueries({ queryKey: ["awardRules"] }); },
    onError: err,
  });
  const delAward = useMutation({
    mutationFn: (id: number) => policyRulesApi.removeAward(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["awardRules"] }),
    onError: err,
  });

  return (
    // 칸(카드)이 안의 표 너비만큼 늘어나 화면 밖으로 나가지 않게 min-w-0: 표는 카드 안에서 좌우로 밀린다
    <div className="grid gap-6 lg:grid-cols-2 [&>*]:min-w-0">
      <Card>
        <CardHeader><CardTitle className="text-base">장기근속 포상휴가</CardTitle></CardHeader>
        <CardContent className="space-y-3">
          <div className="flex flex-wrap items-end gap-2">
            <div className="space-y-1"><Label htmlFor="award-years" className="text-xs">근속(년)</Label>
              <Input id="award-years" type="number" min={1} className="w-20" value={aYears} onChange={(e) => setAYears(Number(e.target.value))} /></div>
            <div className="space-y-1"><Label htmlFor="award-days" className="text-xs">포상(일)</Label>
              <Input id="award-days" type="number" step="0.5" className="w-20" value={aDays} onChange={(e) => setADays(Number(e.target.value))} /></div>
            <div className="space-y-1 flex-1"><Label htmlFor="award-name" className="text-xs">명칭</Label>
              <Input id="award-name" value={aName} onChange={(e) => setAName(e.target.value)} placeholder="예: 5년 근속 포상" /></div>
            <Button
              size="sm"
              onClick={async () => {
                const ok = await confirm({
                  title: "포상휴가 규칙을 추가할까요?",
                  description: `근속 ${aYears}년 도달 시 ${aDays}일을 부여하는 규칙을 추가합니다.`,
                  confirmText: "추가",
                });
                if (ok) addAward.mutate();
              }}
            ><Plus className="h-4 w-4" /> 추가</Button>
          </div>
          <RuleTable rows={awards.map((a) => ({ id: a.id, cells: [`${a.years}년`, `${a.bonusDays}일`, a.name ?? "-"], values: [a.years, a.bonusDays, a.name] }))}
            headers={["근속", "포상", "명칭"]} onDelete={async (id) => {
              const ok = await confirm({ title: "포상휴가 규칙을 삭제할까요?", confirmText: "삭제", destructive: true });
              if (ok) delAward.mutate(id);
            }} />
        </CardContent>
      </Card>

      {/* 일반 포상(항목·자동 승인, 2026-10-23): 장기근속 포상 옆 */}
      <AwardItemsCard />

      {ruleTypes.map((t) => (
        <SpecialRuleCard key={t.code} typeCode={t.code} typeName={t.name}
          rules={specials.filter((r) => r.leaveTypeCode === t.code)} />
      ))}
      {orphans.length > 0 && <SpecialRuleCard typeName="그 밖의" rules={orphans} typeNameOf={typeName} />}
    </div>
  );
}

/** 경조사·공가처럼 연차와 무관한 휴가 종류 하나의 규정: 추가 칸 + 목록. 규정이 있으면 신청할 때 하나를 골라야 한다 */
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
  const [name, setName] = useState("");
  const [days, setDays] = useState(1);
  /** 연간 사용 횟수: 비우면 제한 없음 */
  const [limit, setLimit] = useState("");
  /** 일수 기준: 기본은 근무일(기존 규정과 같음) */
  const [dayBasis, setDayBasis] = useState<SpecialRuleDayBasis>("WORKDAYS");
  const [editing, setEditing] = useState<SpecialRule | null>(null);
  const limitValue = limit.trim() === "" ? null : Number(limit);
  const limitInvalid = limitValue != null && (!Number.isInteger(limitValue) || limitValue < 1);
  const reasonLabel = typeCode === "CONDOLENCE" ? "사유/관계" : "사유";
  const id = useId();

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  // 신청 창의 규정 목록은 휴가 종류에 붙어 온다: 함께 새로 받아야 지운 규정을 고르지 않는다(오류 분석 L7, 수정 창과 같음)
  const invalidateSpecials = () => {
    void qc.invalidateQueries({ queryKey: ["specialRules"] });
    void qc.invalidateQueries({ queryKey: ["leaveTypes"] });
  };
  const add = useMutation({
    mutationFn: () =>
      policyRulesApi.createSpecial({
        name,
        days,
        leaveTypeCode: typeCode!,
        sortOrder: 0,
        annualLimit: limitValue,
        dayBasis,
      }),
    onSuccess: () => {
      setName("");
      setLimit("");
      invalidateSpecials();
    },
    onError: err,
  });
  const remove = useMutation({
    mutationFn: (id: number) => policyRulesApi.removeSpecial(id),
    onSuccess: invalidateSpecials,
    onError: err,
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">{typeName} 규정</CardTitle>
        <p className="text-xs text-muted-foreground">
          {typeCode
            ? "신청할 때 규정 하나를 골라야 하고, 규정 일수까지 쓸 수 있습니다(연차에서 빼지 않음)."
            : "휴가 종류가 꺼졌거나 연차에서 빼는 방식으로 바뀌어, 신청할 때 쓰이지 않는 규정입니다."}
        </p>
      </CardHeader>
      <CardContent className="space-y-3">
        {typeCode && (
          <div className="flex flex-wrap items-end gap-2">
            <div className="space-y-1 flex-1"><Label htmlFor={`${id}-name`} className="text-xs">{reasonLabel}</Label>
              <Input id={`${id}-name`} value={name} onChange={(e) => setName(e.target.value)} aria-label={`${typeName} ${reasonLabel}`}
                placeholder={typeCode === "CONDOLENCE" ? "예: 본인 결혼" : typeCode === "OFFICIAL" ? "예: 예비군" : "예: 사유"} /></div>
            <div className="space-y-1"><Label htmlFor={`${id}-days`} className="text-xs">일수</Label>
              <Input id={`${id}-days`} type="number" step="0.5" className="w-20" value={days} onChange={(e) => setDays(Number(e.target.value))}
                aria-label={`${typeName} 일수`} /></div>
            <div className="space-y-1"><Label htmlFor={`${id}-basis`} className="text-xs">일수 기준</Label>
              <DayBasisSelect id={`${id}-basis`} className="w-24" value={dayBasis} onChange={setDayBasis}
                ariaLabel={`${typeName} 일수 기준`} /></div>
            <div className="space-y-1"><Label htmlFor={`${id}-limit`} className="text-xs">연간 횟수</Label>
              <Input id={`${id}-limit`} type="number" min={1} className="w-28" value={limit} placeholder="제한 없음"
                onChange={(e) => setLimit(e.target.value)} aria-label={`${typeName} 연간 횟수`} /></div>
            <Button
              size="sm"
              onClick={async () => {
                const ok = await confirm({
                  title: `${typeName} '${name}' 규정을 추가할까요?`,
                  description: `${DAY_BASIS_LABEL[dayBasis]} ${days}일이 부여되는 규정으로 추가합니다.` +
                    (limitValue != null ? ` 1년(1~12월)에 ${limitValue}회까지 쓸 수 있습니다.` : ""),
                  confirmText: "추가",
                });
                if (ok) add.mutate();
              }}
              disabled={!name.trim() || limitInvalid}
            ><Plus className="h-4 w-4" /> 추가</Button>
          </div>
        )}
        {limitInvalid && <p className="text-xs text-destructive">연간 횟수는 1 이상의 정수로 입력해 주세요.</p>}
        <RuleTable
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
          onDelete={async (id) => {
            const ok = await confirm({ title: `${typeName} 규정을 삭제할까요?`, confirmText: "삭제", destructive: true });
            if (ok) remove.mutate(id);
          }} />
      </CardContent>
      {editing && <SpecialRuleEditDialog rule={editing} onClose={() => setEditing(null)} />}
    </Card>
  );
}

function BlackoutTab() {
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
    <Card className="max-w-3xl">
      <CardHeader><CardTitle className="text-base">연차 사용 금지 기간 (블랙아웃)</CardTitle></CardHeader>
      <CardContent className="space-y-3">
        <div className="flex flex-wrap items-end gap-2">
          <div className="space-y-1">
            <span className="text-xs font-medium">날짜</span>
            <div className="flex h-9 items-center gap-2">
              <span className="text-sm">{spans.length > 0 ? formatSpans(spans) : "고른 날짜 없음"}</span>
              <Button size="sm" variant="outline" onClick={() => setPicking(true)}>
                <CalendarRange className="h-4 w-4" /> 달력에서 고르기
              </Button>
            </div>
          </div>
          <div className="space-y-1 flex-1"><Label htmlFor="blackout-name" className="text-xs">명칭</Label>
            <Input id="blackout-name" value={name} onChange={(e) => setName(e.target.value)} placeholder="예: 연말 결산 기간" /></div>
          <Button
            size="sm"
            onClick={() => setSaving({ initial: { spans, name: name.trim() } })}
            disabled={!name.trim() || spans.length === 0}
          ><Plus className="h-4 w-4" /> 추가</Button>
        </div>
        <p className="text-xs text-muted-foreground">
          추가하거나 기간을 늘리면 겹치는 기존 휴가를 정책(연차 정책 탭 › 사용 통제)대로 처리합니다. 저장 전에 명단을 보여
          드립니다. 떨어진 날짜를 고르면 같은 명칭으로 나눠서 등록합니다(사이에 주말·공휴일만 있으면 이어서 하나).
        </p>
        <RuleTable rows={rows.map((b) => ({ id: b.id, cells: [`${b.startDate} ~ ${b.endDate}`, b.name], values: [`${b.startDate} ${b.endDate}`, b.name] }))}
          headers={["기간", "명칭"]}
          onEdit={(id) => {
            const editing = rows.find((b) => b.id === id);
            if (editing) setSaving({ editing });
          }}
          onDelete={async (id) => {
            const ok = await confirm({ title: "사용 금지 기간을 삭제할까요?", confirmText: "삭제", destructive: true });
            if (ok) del.mutate(id);
          }} />
      </CardContent>
      {picking && (
        <DateRangePickerDialog
          title="금지 기간 고르기"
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
  );
}

function RuleTable({
  headers,
  rows,
  onEdit,
  onDelete,
}: {
  headers: string[];
  /** values: 열마다 정렬에 쓸 값(숫자·날짜 등). 없으면 화면 글자로 정렬 */
  rows: { id: number; cells: string[]; values?: SortValue[]; titles?: (string | undefined)[] }[];
  /** 있으면 줄마다 수정 버튼 */
  onEdit?: (id: number) => void;
  onDelete: (id: number) => void;
}) {
  const accessors = Object.fromEntries(
    headers.map((_, i) => [String(i), (r: (typeof rows)[number]) => (r.values ?? r.cells)[i]]),
  );
  const { sorted, sort, toggle } = useTableSort(rows, accessors);
  return (
    <Table>
      <TableHeader>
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
              <Button size="icon" variant="ghost" aria-label={`${r.cells.join(" ")} 삭제`} onClick={() => onDelete(r.id)}>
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
