import { useMemo, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2, Search, X } from "lucide-react";
import { employeeApi, type MailCcPerson } from "@/api/employees";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { useToast } from "@/components/ui/toast";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import QueryError from "@/components/QueryError";
import { useServerForm } from "@/lib/useServerForm";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";

/** 사람 한 줄 설명: "개발팀 · 대리" */
function describe(p: MailCcPerson): string {
  return [p.departmentName, p.position].filter(Boolean).join(" · ");
}

/**
 * 개인 설정 › 휴가 메일 참조. 내 휴가가 승인·등록되거나 취소가 확정되면(캘린더가 바뀌는 일) 고른 사람에게 안내 메일이 간다.
 * 아무도 고르지 않으면 재직자 전체에게 간다(서버 규칙, docs/decisions/2026-10-20-auto-approval-and-mail-cc.md 2장).
 * 입력은 고른 사람 ID 목록. 실시간 갱신이 입력을 지우지 않게 useServerForm, 나갈 때 확인은 useUnsavedChanges.
 */
export default function MailCcCard() {
  const { toast } = useToast();
  const qc = useQueryClient();
  const mine = useQuery({ queryKey: ["mailCc", "mine"], queryFn: employeeApi.myMailCc });
  const candidates = useQuery({ queryKey: ["mailCc", "candidates"], queryFn: employeeApi.mailCcCandidates });
  const { form, setForm, dirty, changedElsewhere, reload, reset } = useServerForm(
    mine.data ? mine.data.map((p) => p.id) : undefined,
  );
  const [keyword, setKeyword] = useState("");

  // 이름표: 고를 수 있는 사람 + 지금 저장된 사람(목록을 아직 못 받았어도 이름이 보이게)
  const people = useMemo(() => {
    const map = new Map<number, MailCcPerson>();
    [...(mine.data ?? []), ...(candidates.data ?? [])].forEach((p) => map.set(p.id, p));
    return map;
  }, [mine.data, candidates.data]);

  const save = useMutation({
    mutationFn: (ids: number[]) => employeeApi.saveMyMailCc(ids),
    onSuccess: (saved, sent) => {
      reset(saved.map((p) => p.id), sent);
      qc.setQueryData(["mailCc", "mine"], saved);
      toast({
        title: "휴가 메일 참조를 저장했습니다.",
        description: saved.length === 0 ? "고른 사람이 없어 재직자 전체에게 보냅니다." : `${saved.length}명에게 보냅니다.`,
        variant: "success",
      });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  useUnsavedChanges("휴가 메일 참조", dirty, async () => {
    if (!form) return false;
    try {
      await save.mutateAsync(form);
      return true;
    } catch {
      return false;
    }
  });

  const selected = form ?? [];
  const selectedSet = new Set(selected);
  const words = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const matches = (candidates.data ?? []).filter((p) =>
    words.every((w) => `${p.name} ${p.departmentName ?? ""} ${p.position ?? ""}`.toLowerCase().includes(w)),
  );
  const toggle = (id: number) =>
    setForm((ids) => (ids ? (ids.includes(id) ? ids.filter((x) => x !== id) : [...ids, id]) : ids));

  return (
    <Card>
      <CardHeader>
        <CardTitle>휴가 메일 참조</CardTitle>
        <CardDescription>
          내 휴가가 승인·등록되거나 취소가 확정되면 고른 분께 안내 메일을 보냅니다(받는 사람끼리는 주소가 보이지 않습니다).
          담당 팀장은 원래 결과 메일을 받습니다.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
        {mine.error ? (
          <QueryError error={mine.error} onRetry={() => void mine.refetch()} />
        ) : !form ? (
          <p className="text-sm text-muted-foreground">불러오는 중…</p>
        ) : (
          <>
            <div className="space-y-2">
              <p className="text-sm font-medium">받을 사람 {selected.length > 0 && <span>({selected.length}명)</span>}</p>
              {selected.length === 0 ? (
                <p className="rounded-md border border-dashed p-3 text-sm text-muted-foreground">
                  고르지 않으면 재직자 전체에게 보냅니다(본인·관리 전용 계정 제외).
                </p>
              ) : (
                <ul className="flex flex-wrap gap-2" aria-label="고른 사람">
                  {selected.map((id) => {
                    const p = people.get(id);
                    return (
                      <li key={id} className="flex items-center gap-1 rounded-full border bg-secondary py-0.5 pl-3 pr-1 text-sm">
                        <span>{p?.name ?? `직원 ${id}`}</span>
                        {p && describe(p) && <span className="text-xs text-muted-foreground">{describe(p)}</span>}
                        <button
                          type="button"
                          className="ml-1 rounded-full p-0.5 text-muted-foreground hover:bg-accent hover:text-foreground"
                          aria-label={`${p?.name ?? id} 빼기`}
                          onClick={() => toggle(id)}
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </li>
                    );
                  })}
                </ul>
              )}
              <p className="text-xs text-muted-foreground">
                병가·경조사처럼 "동료에게 종류 숨기기"가 켜진 휴가는 전체에게 보낼 때 종류를 "휴가"로만 적습니다. 직접 고른 분께는 종류가 그대로 보입니다.
              </p>
            </div>

            <div className="space-y-2">
              <div className="relative">
                <Search className="pointer-events-none absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
                <Input
                  value={keyword}
                  onChange={(e) => setKeyword(e.target.value)}
                  placeholder="이름 · 부서 · 직급으로 찾기"
                  aria-label="참조로 고를 직원 찾기"
                  className="pl-8"
                />
              </div>
              {candidates.error ? (
                <QueryError error={candidates.error} onRetry={() => void candidates.refetch()} />
              ) : (
                <ul className="max-h-64 overflow-y-auto rounded-md border" aria-label="고를 수 있는 직원">
                  {candidates.isLoading ? (
                    <li className="p-3 text-sm text-muted-foreground">불러오는 중…</li>
                  ) : matches.length === 0 ? (
                    <li className="p-3 text-sm text-muted-foreground">맞는 직원이 없습니다.</li>
                  ) : (
                    matches.map((p) => (
                      <li key={p.id} className="border-b last:border-b-0">
                        <label className="flex cursor-pointer items-center gap-3 px-3 py-2 text-sm hover:bg-accent">
                          <input
                            type="checkbox"
                            className="h-4 w-4 shrink-0 accent-primary"
                            checked={selectedSet.has(p.id)}
                            onChange={() => toggle(p.id)}
                          />
                          <span className="font-medium">{p.name}</span>
                          <span className="truncate text-xs text-muted-foreground">{describe(p)}</span>
                        </label>
                      </li>
                    ))
                  )}
                </ul>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <Button onClick={() => save.mutate(selected)} disabled={!dirty || save.isPending}>
                {save.isPending && <Loader2 className="h-4 w-4 animate-spin" />}
                저장
              </Button>
              {selected.length > 0 && (
                <Button variant="outline" onClick={() => setForm([])} disabled={save.isPending}>
                  모두 빼기(전체에게 보내기)
                </Button>
              )}
            </div>
          </>
        )}
      </CardContent>
    </Card>
  );
}
