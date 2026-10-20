import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Save } from "lucide-react";
import { teamApi, type AutoApprovalSwitches, type TeamSettings, type TeamSettingsSaveResult } from "@/api/team";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { invalidateLeaveData } from "@/lib/invalidate";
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

function resultMessage(r: TeamSettingsSaveResult): { title: string; description?: string } {
  const parts: string[] = [];
  if (r.approved > 0) parts.push(`결재 대기 ${r.approved}건 자동 승인`);
  if (r.cancelled > 0) parts.push(`취소 ${r.cancelled}건 확정`);
  if (r.leftPending > 0) parts.push(`${r.leftPending}건은 승인 검사에 걸려 결재 대기로 남음`);
  return {
    title: "자동 승인 설정을 저장했습니다.",
    description: parts.length > 0
      ? `${parts.join(" · ")}${r.leftReasons.length > 0 ? `\n${r.leftReasons.join("\n")}` : ""}`
      : undefined,
  };
}

/**
 * 팀 › 설정: 맡은 부서마다 신청·취소 자동 승인, 자가 승인할 수 있으면 내 연차 자동 승인,
 * 인사관리자·시스템 관리자면 팀장 없는 부서 설정. 꺼져 있던 스위치를 켜면 이미 들어온 결재도 함께 처리한다.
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
  const nothing = current.departments.length === 0 && !current.self && !current.leadless;

  const setDepartment = (id: number, patch: Partial<AutoApprovalSwitches>) =>
    setForm((f) => {
      const base = f ?? saved;
      return {
        ...base,
        departments: base.departments.map((d) => (d.departmentId === id ? { ...d, ...patch } : d)),
      };
    });
  const setSelf = (patch: Partial<AutoApprovalSwitches>) =>
    setForm((f) => {
      const base = f ?? saved;
      return base.self ? { ...base, self: { ...base.self, ...patch } } : base;
    });
  const setLeadless = (patch: Partial<AutoApprovalSwitches>) =>
    setForm((f) => {
      const base = f ?? saved;
      return base.leadless ? { ...base, leadless: { ...base.leadless, ...patch } } : base;
    });

  const save = useMutation({
    mutationFn: (sent: TeamSettings) =>
      teamApi.save({
        departments: sent.departments.map(({ departmentId, requests, cancellations }) => ({
          departmentId,
          requests,
          cancellations,
        })),
        self: sent.self,
        leadless: sent.leadless,
      }),
    onSuccess: (r, sent) => {
      reset(r.settings, sent);
      qc.setQueryData(["team", "settings"], r.settings);
      void qc.invalidateQueries({ queryKey: ["team", "members"] });
      // 켜면서 처리한 결재가 있으면 결재함·내 휴가·캘린더도 새로 받는다
      if (r.approved + r.cancelled > 0) invalidateLeaveData(qc);
      const msg = resultMessage(r);
      toast({ ...msg, variant: r.leftPending > 0 ? "default" : "success" });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  /** 꺼져 있던 스위치를 켜면 이미 들어온 결재도 처리되므로 저장 전에 한 번 묻는다 */
  const confirmTurnOn = async () => {
    const on = [
      ...current.departments.map((d) =>
        turnedOn(saved.departments.find((s) => s.departmentId === d.departmentId) ?? null, d)),
      turnedOn(saved.self, current.self),
      turnedOn(saved.leadless, current.leadless),
    ];
    const requests = on.some((o) => o.requests);
    const cancellations = on.some((o) => o.cancellations);
    if (!requests && !cancellations) return true;
    const lines = [
      requests && "이미 결재 대기 중인 신청도 지금 자동 승인합니다(승인 검사에 걸린 건은 그대로 남습니다).",
      cancellations && "이미 들어온 취소 요청도 지금 확정 취소하고 연차를 돌려줍니다.",
    ].filter(Boolean);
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
          다룰 수 있는 자동 승인 설정이 없습니다. 부서장으로 지정된 부서가 있어야 부서 설정이 보입니다.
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
          title={d.departmentName}
          description="이 부서 팀장이 결재하는 신청에 적용됩니다: 이 부서 팀원, 팀장이 없는 하위 부서 팀원, 하위 부서 팀장. 팀장이 바뀌면 자동으로 꺼집니다."
          value={d}
          onChange={(patch) => setDepartment(d.departmentId, patch)}
          labels={["신청 자동 승인", "취소 자동 승인"]}
        />
      ))}

      {current.self && (
        <SwitchCard
          title="내 연차"
          description="위에 결재할 팀장이 없어 본인이 자가 승인하는 내 휴가에 적용됩니다."
          value={current.self}
          onChange={setSelf}
          labels={["내 연차 신청 자동 승인", "내 연차 취소 자동 승인"]}
        />
      )}

      {current.leadless && (
        <SwitchCard
          title="팀장 없는 부서"
          description="위로 끝까지 팀장이 없어 인사관리자가 결재하는 직원의 휴가에 적용됩니다. 처리자는 “인사관리자 설정”으로 남습니다."
          value={current.leadless}
          onChange={setLeadless}
          labels={["신청 자동 승인", "취소 자동 승인"]}
        />
      )}

      <div className="rounded-md border bg-muted/40 p-4 text-sm text-muted-foreground">
        <ul className="list-disc space-y-1 pl-5">
          <li>자동 승인되면 신청자에게는 승인 안내가, 결재자에게는 결재 요청 대신 자동 승인 안내가 갑니다.</li>
          <li>꺼져 있던 스위치를 켜면 그 설정이 적용되는 결재 대기 신청·취소 요청도 바로 처리합니다.</li>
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
