import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Save } from "lucide-react";
import {
  teamApi,
  type AutoApprovalSwitches,
  type TeamSettings,
  type TeamSettingsSaveResult,
  type WaitingAbsence,
  type WaitingApproval,
} from "@/api/team";
import { formatDays } from "@/lib/leaveFormat";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { invalidateAbsenceData, invalidateLeaveData } from "@/lib/invalidate";
import { useServerForm } from "@/lib/useServerForm";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Switch } from "@/components/ui/switch";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";

const REQUESTS_HELP = "새 신청을 저장하면서 결재자 이름으로 바로 승인합니다. 잔여 연차·겹침 등 승인 검사에 걸리면 결재 대기로 남습니다.";
const CANCELLATIONS_HELP = "승인된 휴가를 본인이 시작 전에 취소하면 취소 요청 없이 바로 취소하고 연차를 돌려줍니다.";

/** 켜는 순간 처리되는 것: 이미 들어온 결재 대기 신청·취소 요청 */
function turnedOn(before: AutoApprovalSwitches | null, after: AutoApprovalSwitches | null) {
  return {
    requests: !!after?.requests && !before?.requests,
    cancellations: !!after?.cancellations && !before?.cancellations,
  };
}

/** "홍길동 · 연차 · 2026-10-19 (1일)" */
function waitingLine(w: WaitingApproval) {
  const period = w.startDate === w.endDate ? w.startDate : `${w.startDate} ~ ${w.endDate}`;
  return `· ${w.employeeName} · ${w.leaveTypeName} · ${period} (${formatDays(w.days)})`;
}

/** 확인 창이 너무 길어지지 않게 앞 15건만 보이고 나머지는 "외 N건" */
function waitingLines(list: WaitingApproval[]) {
  const shown = list.slice(0, 15).map(waitingLine);
  return list.length > 15 ? [...shown, `· 외 ${list.length - 15}건`] : shown;
}

/** "· 홍길동 · 휴직(육아휴직) · 2026-12-01 ~ 2027-05-31" */
function waitingAbsenceLines(list: WaitingAbsence[]) {
  const shown = list.slice(0, 15).map((w) => `· ${w.employeeName} · 휴직(${w.typeName}) · ${w.startDate} ~ ${w.endDate}`);
  return list.length > 15 ? [...shown, `· 외 ${list.length - 15}건`] : shown;
}

function resultMessage(r: TeamSettingsSaveResult): { title: string; description?: string } {
  const parts: string[] = [];
  if (r.approvedAbsences > 0) parts.push(`휴직 ${r.approvedAbsences}건 자동 승인`);
  if (r.approved > 0) parts.push(`결재 대기 ${r.approved}건 자동 승인`);
  if (r.cancelled > 0) parts.push(`취소 ${r.cancelled}건 확정`);
  if (r.leftPending > 0) parts.push(`${r.leftPending}건은 결재자가 처리하도록 남음`);
  return {
    title: "자동 승인 설정을 저장했습니다.",
    description: parts.length > 0
      ? `${parts.join(" · ")}${r.leftReasons.length > 0 ? `\n${r.leftReasons.join("\n")}` : ""}`
      : undefined,
  };
}

/** 맡은 부서 카드의 안내 */
const LEAD_DESCRIPTION =
  "이 부서 팀장이 결재하는 신청에 적용됩니다: 이 부서 팀원, 팀장이 없는 하위 부서 팀원, 하위 부서 팀장. 팀장이 바뀌면 자동으로 꺼집니다.";
/** 팀장 공석인 최상위 부서 카드의 안내(인사관리자·시스템 관리자에게만 보인다, 2026-10-28) */
const VACANT_TOP_DESCRIPTION =
  "팀장 공석: 위로 끝까지 결재할 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장이 없는 부서 사원 휴가)에 적용됩니다. 결재자는 인사관리자이고, 꺼 두면 지금처럼 관리 › 결재 대기에서 처리합니다. 이 부서에 팀장을 지정하면 자동으로 꺼집니다.";

/**
 * 팀 › 설정: 맡은 부서마다 신청·취소 자동 승인. 위에 결재할 팀장이 없는 최상위 팀장은 내 휴가도 자기 소속 부서 설정을
 * 따른다(그 부서 카드에 안내).
 * 인사관리자·시스템 관리자에게는 팀장 공석인 최상위 부서 카드도 보인다: 위로 끝까지 팀장이 없는 신청은 이 설정을 따르고,
 * 꺼져 있으면 인사관리자가 결재함에서 결재한다(2026-10-28).
 * 꺼져 있던 스위치를 켜면 이미 들어온 결재도 함께 처리한다.
 */
export default function TeamSettingsTab() {
  const { data, isLoading, error, refetch } = useQuery({ queryKey: ["team", "settings"], queryFn: teamApi.settings });

  if (error && !data) return <QueryError error={error} onRetry={() => void refetch()} />;
  if (isLoading || !data) return <p className="text-sm text-muted-foreground">불러오는 중…</p>;
  return <SettingsForm saved={data} />;
}

function SettingsForm({ saved }: { saved: TeamSettings }) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  // 실시간 갱신으로 서버 값이 바뀌어도 고치는 중이면 입력을 지우지 않고 알린다
  const { form, setForm, changedElsewhere, reload, reset } = useServerForm(saved);
  const current = form ?? saved;
  const dirty = JSON.stringify(current) !== JSON.stringify(saved);
  const nothing = current.departments.length === 0;

  const setDepartment = (id: number, patch: Partial<AutoApprovalSwitches>) =>
    setForm((f) => {
      const base = f ?? saved;
      return {
        ...base,
        departments: base.departments.map((d) => (d.departmentId === id ? { ...d, ...patch } : d)),
      };
    });

  const save = useMutation({
    mutationFn: (sent: TeamSettings) =>
      teamApi.save({
        departments: sent.departments.map(({ departmentId, requests, cancellations }) => ({
          departmentId,
          requests,
          cancellations,
        })),
      }),
    onSuccess: (r, sent) => {
      reset(r.settings, sent);
      qc.setQueryData(["team", "settings"], r.settings);
      void qc.invalidateQueries({ queryKey: ["team", "members"] });
      // 켜면서 처리한 결재가 있으면 결재함·내 휴가·캘린더도 새로 받는다
      // 휴직을 승인했으면 겹치는 휴가도 반려·취소됐을 수 있어 휴직·휴가를 함께 새로 받는다
      if (r.approvedAbsences > 0) invalidateAbsenceData(qc);
      else if (r.approved + r.cancelled > 0) invalidateLeaveData(qc);
      const msg = resultMessage(r);
      toast({ ...msg, variant: r.leftPending > 0 ? "default" : "success" });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  /**
   * 꺼져 있던 스위치를 켜면 이미 들어온 결재도 처리되므로 저장 전에 한 번 묻는다. 누구의 휴가가 처리되는지 부서마다
   * 보여 준다(2026-10-26 사용자 요청). 목록은 서버가 처리할 때와 같은 기준으로 준다(waitingRequests·waitingCancellations).
   */
  const confirmTurnOn = async () => {
    const lines: string[] = [];
    for (const d of current.departments) {
      const before = saved.departments.find((s) => s.departmentId === d.departmentId) ?? null;
      const on = turnedOn(before, d);
      if (on.requests) {
        const list = before?.waitingRequests ?? [];
        lines.push(list.length > 0
          ? `${d.departmentName} 신청 자동 승인: 아래 결재 대기 ${list.length}건을 지금 승인합니다(날짜가 지난 것 포함, 잔여 연차 등 승인 검사에 걸리면 결재 대기로 남음).`
          : `${d.departmentName} 신청 자동 승인: 지금 결재 대기 중인 신청은 없습니다.`);
        lines.push(...waitingLines(list));
        // 결재 대기 휴직도 함께 승인한다(휴직 먼저, 겹치는 휴가는 반려·취소, 휴직 결정 7)
        const absences = before?.waitingAbsences ?? [];
        if (absences.length > 0) {
          lines.push(
            `${d.departmentName} 휴직 ${absences.length}건도 지금 승인합니다. 휴직 기간과 겹치는 그 직원의 휴가는 반려·취소되고 연차는 돌려받습니다.`,
          );
          lines.push(...waitingAbsenceLines(absences));
        }
      }
      if (on.cancellations) {
        const list = before?.waitingCancellations ?? [];
        lines.push(list.length > 0
          ? `${d.departmentName} 취소 자동 승인: 아래 취소 요청 ${list.length}건을 지금 확정하고 연차를 돌려줍니다.`
          : `${d.departmentName} 취소 자동 승인: 지금 확정할 취소 요청은 없습니다.`);
        lines.push(...waitingLines(list));
        lines.push("이미 시작한 휴가의 취소 요청은 결재 대기에 그대로 남습니다.");
      }
    }
    if (lines.length === 0) return true;
    return confirm({
      title: "자동 승인을 켤까요?",
      description: lines.join("\n"),
      confirmText: "켜고 저장",
    });
  };

  const onSave = async () => {
    if (!(await confirmTurnOn())) return;
    save.mutate(current);
  };

  useUnsavedChanges("팀 자동 승인 설정", dirty, async () => {
    if (!(await confirmTurnOn())) return false;
    return save.mutateAsync(current).then(() => true, () => false);
  });

  if (nothing) {
    return (
      <Card>
        <CardContent className="py-8 text-center text-sm text-muted-foreground">
          다룰 수 있는 자동 승인 설정이 없습니다. 부서장으로 지정된 부서가 있어야 부서 설정이 보입니다(인사관리자는 최상위
          부서 팀장이 공석일 때 최상위 부서 설정도 보입니다).
        </CardContent>
      </Card>
    );
  }

  return (
    <div className="space-y-4">
      {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}

      {current.departments.map((d) => (
        <SwitchCard
          key={d.departmentId}
          title={d.vacantTop ? `${d.departmentName} (팀장 공석)` : d.departmentName}
          description={d.vacantTop ? VACANT_TOP_DESCRIPTION : LEAD_DESCRIPTION}
          value={d}
          onChange={(patch) => setDepartment(d.departmentId, patch)}
          labels={["신청 자동 승인", "취소 자동 승인"]}
        />
      ))}

      <div className="rounded-md border bg-muted/40 p-4 text-sm text-muted-foreground">
        <ul className="list-disc space-y-1 pl-5">
          <li>자동 승인되면 신청자에게는 승인 안내가, 결재자에게는 결재 요청 대신 자동 승인 안내가 갑니다.</li>
          <li>
            휴직 신청도 "신청 자동 승인" 설정을 똑같이 따릅니다. 스위치를 켤 때 이미 결재 대기 중인 휴직도 함께 승인하고(휴가보다
            먼저), 휴직 기간과 겹치는 그 직원의 휴가는 반려·취소하고 연차를 돌려줍니다.
          </li>
          <li>
            꺼져 있던 스위치를 켜면 그 설정이 적용되는 결재 대기 신청·취소 요청도 바로 처리합니다. 켜기 전에 처리될
            휴가를 보여 줍니다. 신청한 날짜가 지난 결재 대기도 승인하고, 이미 시작한 휴가의 취소 요청은 결재 대기에 남겨 둡니다.
          </li>
          <li>
            위로 끝까지 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장이 없는 부서 사원 휴가)은 최상위 부서 설정을 따릅니다.
            최상위 부서 팀장이 공석이면 인사관리자가 이 화면에서 켜고 끄며, 꺼져 있으면 인사관리자가 관리 › 결재 대기에서 처리합니다.
          </li>
          <li>반려, 인사관리자 강제 등록·강제 취소, 결재 대기 철회는 지금과 같습니다.</li>
        </ul>
      </div>

      <div className="flex justify-end">
        <Button onClick={onSave} disabled={!dirty || save.isPending}>
          <Save className="h-4 w-4" /> 저장
        </Button>
      </div>
    </div>
  );
}

function SwitchCard({
  title,
  description,
  value,
  onChange,
  labels,
}: {
  title: string;
  description: string;
  value: AutoApprovalSwitches;
  onChange: (patch: Partial<AutoApprovalSwitches>) => void;
  labels: [string, string];
}) {
  return (
    <Card>
      <CardHeader className="pb-3">
        <CardTitle className="text-base">{title}</CardTitle>
        <p className="text-sm text-muted-foreground">{description}</p>
      </CardHeader>
      <CardContent className="pt-0">
        <div className="divide-y rounded-md border">
        <SwitchRow label={labels[0]} help={REQUESTS_HELP} checked={value.requests}
          onChange={(v) => onChange({ requests: v })} />
        <SwitchRow label={labels[1]} help={CANCELLATIONS_HELP} checked={value.cancellations}
          onChange={(v) => onChange({ cancellations: v })} />
        </div>
      </CardContent>
    </Card>
  );
}

function SwitchRow({ label, help, checked, onChange }: {
  label: string;
  help: string;
  checked: boolean;
  onChange: (v: boolean) => void;
}) {
  return (
    <div className="flex items-start justify-between gap-4 px-4 py-3">
      <div>
        <p className="text-sm font-medium">{label}</p>
        <p className="text-xs text-muted-foreground">{help}</p>
      </div>
      <Switch checked={checked} onCheckedChange={onChange} aria-label={label} className="mt-0.5 shrink-0" />
    </div>
  );
}
