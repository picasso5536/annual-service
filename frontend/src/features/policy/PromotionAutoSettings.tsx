import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Bot, Save } from "lucide-react";
import { automationApi } from "@/api/policy";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import { cn } from "@/lib/utils";
import { useServerForm } from "@/lib/useServerForm";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { Button } from "@/components/ui/button";
import { Badge } from "@/components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Switch } from "@/components/ui/switch";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";

const MONTHS = [6, 5, 4, 3, 2, 1];

/**
 * 촉진 · 미사용 › 자동 설정: 연차 촉진 자동 발송 ON/OFF·발송 시기와 규칙, 지금 실행하면 보낼 대상.
 * 2026-11-06 자동화 탭에서 옮겼다(수동 발송과 같은 탭에, 사용자 요청). 값은 자동화 정보(["automation"])에서 읽는다.
 */
export default function PromotionAutoSettings() {
  const { data, isLoading, error, refetch } = useQuery({ queryKey: ["automation"], queryFn: automationApi.get });

  if (error && !data) return <QueryError error={error} onRetry={() => void refetch()} />;
  if (isLoading || !data) return <p className="text-sm text-muted-foreground">불러오는 중…</p>;

  return (
    <PromotionAutomation enabled={data.promotionEnabled} months={data.promotionMonths} preview={data.promotionPreview} />
  );
}

function PromotionAutomation({
  enabled: savedEnabled,
  months: savedMonths,
  preview,
}: {
  enabled: boolean;
  months: number[];
  preview: { employeeId: number; name: string; department: string | null; periodEnd: string; timeLeft: string; stageMonths: number }[];
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  // 저장·실시간 갱신으로 서버 값이 바뀌면 맞추되, 고치는 중이면 입력을 지우지 않고 알린다
  const { form, setForm, changedElsewhere, reload, reset } = useServerForm({ enabled: savedEnabled, months: savedMonths });
  const enabled = form?.enabled ?? savedEnabled;
  const months = form?.months ?? savedMonths;
  const setEnabled = (v: boolean) => setForm((f) => ({ enabled: v, months: f?.months ?? savedMonths }));
  const setMonths = (update: (prev: number[]) => number[]) =>
    setForm((f) => ({ enabled: f?.enabled ?? savedEnabled, months: update(f?.months ?? savedMonths) }));

  const sortedMonths = [...months].sort((a, b) => b - a);
  const monthsChanged = sortedMonths.join(",") !== savedMonths.join(",");
  const dirty = enabled !== savedEnabled || monthsChanged;

  // 발송 시기를 바꾸는 중이면 저장 전에 바꾼 시기 기준 대상을 미리 본다
  const draftPreview = useQuery({
    queryKey: ["automationPreview", sortedMonths.join(",")],
    queryFn: () => automationApi.previewPromotion(sortedMonths),
    enabled: monthsChanged && sortedMonths.length > 0,
    placeholderData: (prev) => prev,
  });
  const shownPreview = !monthsChanged ? preview : sortedMonths.length === 0 ? [] : (draftPreview.data ?? preview);

  // 서버와 같은 순서(큰 값부터)로 둔다: 껐다 켜서 [2,6] 처럼 순서만 바뀌면 고치는 중으로 보여 남이 바꾼 값을 받지 않았다
  const toggleMonth = (m: number) =>
    setMonths((prev) => (prev.includes(m) ? prev.filter((x) => x !== m) : [...prev, m].sort((a, b) => b - a)));

  const save = useMutation({
    mutationFn: (sent: { enabled: boolean; months: number[] }) =>
      automationApi.updatePromotion(sent.enabled, [...sent.months].sort((a, b) => b - a)),
    onSuccess: (r, sent) => {
      reset({ enabled: r.promotionEnabled, months: r.promotionMonths }, sent);
      qc.setQueryData(["automation"], r);
      qc.invalidateQueries({ queryKey: ["policy"] });
      toast({ title: r.promotionEnabled ? "자동 발송을 켰습니다." : "자동 발송 설정을 저장했습니다.", variant: "success" });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  /** 자동 발송을 새로 켜면 메일이 나가기 시작하므로 저장 전에 한 번 묻는다 */
  const confirmEnable = async () =>
    !(enabled && !savedEnabled)
    || confirm({
      title: "연차 촉진 자동 발송을 켤까요?",
      description: "매일 09:00에 발송 시기에 들어온 직원에게 메일과 앱 알림이 자동으로 발송됩니다.",
      confirmText: "켜기",
    });

  const onSave = async () => {
    if (!(await confirmEnable())) return;
    save.mutate({ enabled, months });
  };

  useUnsavedChanges("연차 촉진 자동 발송", dirty, async () => {
    if (months.length === 0) {
      toast({ title: "연차 촉진 자동 발송: 발송 시기를 하나 이상 골라 주세요.", variant: "destructive" });
      return false;
    }
    if (!(await confirmEnable())) return false;
    return save.mutateAsync({ enabled, months }).then(() => true, () => false);
  });

  return (
    <Card>
      <CardHeader>
        <div className="flex items-start justify-between gap-4">
          <div>
            <CardTitle className="flex items-center gap-2 text-base">
              <Bot className="h-4 w-4 text-primary" /> 연차 촉진 자동 발송
            </CardTitle>
            <p className="mt-1 text-sm text-muted-foreground">
              사용 기한이 다가오는 직원에게 남은 연차 안내를 정해진 시기에 자동으로 보냅니다.
            </p>
          </div>
          <div className="flex items-center gap-2">
            <span className={cn("text-sm font-medium", enabled ? "text-primary" : "text-muted-foreground")}>
              {enabled ? "ON" : "OFF"}
            </span>
            <Switch checked={enabled} onCheckedChange={setEnabled} aria-label="자동 발송 켜기" />
          </div>
        </div>
      </CardHeader>
      <CardContent className="space-y-5">
        {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
        <div className="space-y-2">
          <p className="text-sm font-medium">발송 시기 (사용 기한 기준)</p>
          <div className="flex flex-wrap gap-2">
            {MONTHS.map((m) => {
              const on = months.includes(m);
              return (
                <button
                  key={m}
                  type="button"
                  aria-pressed={on}
                  onClick={() => toggleMonth(m)}
                  className={cn(
                    "rounded-md border px-3 py-1.5 text-sm transition-colors",
                    on ? "border-primary bg-primary text-primary-foreground" : "bg-background hover:bg-accent",
                  )}
                >
                  {m}개월 전
                </button>
              );
            })}
          </div>
          <p className="text-xs text-muted-foreground">
            기본은 6개월 전·2개월 전(근로기준법의 1차·2차 촉진 시기)입니다. 하나 이상 골라야 합니다.
          </p>
        </div>

        <div className="rounded-md border bg-muted/40 p-4 text-sm">
          <p className="mb-2 font-medium">발송 규칙</p>
          <ul className="list-disc space-y-1 pl-5 text-muted-foreground">
            <li>
              매일 <b className="text-foreground">09:00</b>에 직원마다 사용 기한(연차 기간의 마지막 날)을 확인해, 고른 시기에
              들어왔고 남은 연차가 있으면 안내 메일과 앱 알림을 보냅니다.
            </li>
            <li>
              <b className="text-foreground">같은 시기에 이미 보낸 직원은 건너뜁니다.</b> 관리자가 수동 발송에서 직접
              보낸 것도 포함합니다. 예: 2개월 전 시기에 들어온 뒤 직접 보냈다면 그 시기 자동 발송은 생략합니다.
              다음 시기가 되면 다시 보냅니다.
            </li>
            <li>여러 시기에 한꺼번에 들어와 있으면(자동 발송을 늦게 켠 경우 등) 가장 가까운 시기로 한 번만 보냅니다.</li>
            <li>퇴사자·남은 연차가 없는 직원은 보내지 않습니다. 시스템 관리자와 메일 주소가 없는 직원에게는 앱 알림만 보냅니다.</li>
            <li>보낸 기록은 수동 발송 목록의 "최근 발송"에 함께 나오며, 메일의 발송자는 "자동 발송"으로 표시됩니다.</li>
          </ul>
        </div>

        <div className="space-y-2">
          <p className="text-sm font-medium">
            지금 실행하면 보낼 대상 {shownPreview.length}명
            <span className="ml-2 text-xs font-normal text-muted-foreground">
              ({monthsChanged ? "바꾼 발송 시기 기준 · 아직 저장 전" : "저장된 발송 시기 기준"}
              {enabled ? "" : " · 자동 발송이 꺼져 있어 실제로는 보내지 않습니다"})
            </span>
          </p>
          {shownPreview.length > 0 ? (
            <ul className={cn("flex flex-wrap gap-2", draftPreview.isFetching && "opacity-60")}>
              {shownPreview.map((p) => (
                <li key={p.employeeId} className="rounded-md border px-2.5 py-1 text-xs">
                  <span className="font-medium">{p.name}</span>
                  {p.department && <span className="text-muted-foreground"> · {p.department}</span>}
                  <span className="text-muted-foreground">
                    {" "}
                    · 기한 {p.periodEnd} ({p.timeLeft} 남음)
                  </span>
                  <Badge variant="secondary" className="ml-1.5">
                    {p.stageMonths}개월 전 안내
                  </Badge>
                </li>
              ))}
            </ul>
          ) : (
            <p className="text-sm text-muted-foreground">지금 보낼 대상이 없습니다.</p>
          )}
        </div>

        <div className="flex justify-end">
          <Button onClick={onSave} disabled={!dirty || months.length === 0 || save.isPending}>
            <Save className="h-4 w-4" /> 저장
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}
