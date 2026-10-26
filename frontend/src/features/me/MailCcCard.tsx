import { useMemo, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Loader2 } from "lucide-react";
import { employeeApi } from "@/api/employees";
import { departmentApi } from "@/api/departments";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { useToast } from "@/components/ui/toast";
import ChangedElsewhereNotice from "@/components/ChangedElsewhereNotice";
import { applyDepartmentChange } from "@/components/DepartmentPersonPicker";
import { DepartmentPanel, PeoplePanel, type Person } from "@/features/report/UsageExportTab";
import { flattenDepartments } from "@/lib/departmentTree";
import QueryError from "@/components/QueryError";
import { useServerForm } from "@/lib/useServerForm";
import { useUnsavedChanges } from "@/lib/useUnsavedChanges";

const sortedIds = (ids: Iterable<number>) => [...ids].sort((a, b) => a - b);

/**
 * 개인 설정 › 휴가 메일 참조. 내 휴가가 승인·등록되거나 취소가 확정되면(캘린더가 바뀌는 일) 고른 사람에게 안내 메일이 간다.
 * 아무도 고르지 않으면 재직자 전체에게 간다(서버 규칙, docs/decisions/2026-10-20-auto-approval-and-mail-cc.md 2장).
 * 고르는 모양은 리포트 › 연차현황표와 같다(DepartmentPanel·PeoplePanel): 부서를 체크하면 그 부서(하위 포함) 사람이 함께 체크된다.
 * 저장하는 것은 사람 목록뿐이다(부서는 고르는 도구). 입력은 고른 사람 ID 목록이고 useServerForm·useUnsavedChanges 를 쓴다.
 * ID 목록은 늘 오름차순으로 둔다: useServerForm 은 JSON 으로 비교해서, 순서만 다르면(뺐다가 다시 체크, 서버가 이름순으로
 * 돌려줌) 같은 사람들인데도 "저장하지 않은 변경"으로 보였다(오류 분석 L10).
 */
export default function MailCcCard() {
  const { toast } = useToast();
  const qc = useQueryClient();
  const mine = useQuery({ queryKey: ["mailCc", "mine"], queryFn: employeeApi.myMailCc });
  const candidates = useQuery({ queryKey: ["mailCc", "candidates"], queryFn: employeeApi.mailCcCandidates });
  const { data: tree = [] } = useQuery({ queryKey: ["departments", "tree"], queryFn: departmentApi.tree });
  const { form, setForm, dirty, changedElsewhere, reload, reset } = useServerForm(
    mine.data ? sortedIds(mine.data.map((p) => p.id)) : undefined,
  );
  /** 체크한 부서(저장하지 않음, 사람을 함께 고르는 도구) */
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());

  // 부서 칸은 리포트처럼 "MLsoft › 경영지원팀"(동시 소속은 쉼표로), 순서는 부서 트리 순서(같은 팀 안은 서버의 이름순)
  const departments = useMemo(() => flattenDepartments(tree), [tree]);
  // 고를 수 있는 사람만 목록에 보인다(본인·관리 계정·퇴사자·메일 없음은 서버가 이미 뺌): 부서를 체크해도 그들은 체크되지 않는다
  const people = useMemo<Person[]>(() => {
    const paths = new Map(departments.map((o) => [o.id, o.path]));
    const teamOrder = new Map(departments.map((o, i) => [o.id, i]));
    return (candidates.data ?? [])
      .map((p) => {
        const ids = p.departmentIds.length ? p.departmentIds : p.departmentId != null ? [p.departmentId] : [];
        return {
          id: p.id,
          name: p.name,
          departmentId: p.departmentId,
          departmentIds: p.departmentIds,
          departmentName: p.departmentName,
          position: p.position,
          // 퇴사자는 후보에 없다. 상태 칸은 숨긴다(PeoplePanel showStatus=false)
          status: "ACTIVE" as const,
          departmentPath: ids.map((id) => paths.get(id)).filter(Boolean).join(", ") || p.departmentName || "",
        };
      })
      .sort((a, b) => (teamOrder.get(a.departmentId ?? -1) ?? Infinity) - (teamOrder.get(b.departmentId ?? -1) ?? Infinity));
  }, [candidates.data, departments]);

  const save = useMutation({
    // 고를 수 있는 사람을 모두 고른 것은 "전체에게 보내기"(아무도 안 고름)로 저장한다: 그래야 나중에 입사한 사람도 받는다
    // (2026-10-26 사용자 요청: 최상위 부서 체크와 "전체"가 같은 뜻인데 결과가 달랐다)
    mutationFn: (ids: number[]) =>
      employeeApi.saveMyMailCc(people.length > 0 && people.every((p) => ids.includes(p.id)) ? [] : ids),
    onSuccess: (saved, sent) => {
      reset(sortedIds(saved.map((p) => p.id)), sent);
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

  const selected = useMemo(() => new Set(form ?? []), [form]);
  /** 입력은 오름차순 ID 배열(순서로 변경 여부가 바뀌지 않게) */
  const setSelected = (next: Set<number>) => setForm((ids) => (ids ? sortedIds(next) : ids));
  const changeDepartments = (next: Set<number>) => {
    setSelected(applyDepartmentChange(departmentIds, next, people, selected));
    setDepartmentIds(next);
  };
  const clearAll = () => {
    setDepartmentIds(new Set());
    setForm((ids) => (ids ? [] : ids));
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>휴가 메일 참조</CardTitle>
        <CardDescription>
          캘린더 일정에 변화가 일어나는 이벤트가 실행될 시 지정된 사람에게 메일을 전송합니다.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-5">
        {changedElsewhere && <ChangedElsewhereNotice onReload={reload} />}
        {mine.error ? (
          <QueryError error={mine.error} onRetry={() => void mine.refetch()} />
        ) : candidates.error ? (
          <QueryError error={candidates.error} onRetry={() => void candidates.refetch()} />
        ) : !form ? (
          <p className="text-sm text-muted-foreground">불러오는 중…</p>
        ) : (
          <>
            {/* 리포트 › 연차현황표·포상 지급과 같은 두 칸(2026-10-26 사용자 요청) */}
            <div className="grid gap-6 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
              <DepartmentPanel
                tree={tree}
                selected={departmentIds}
                onChange={changeDepartments}
                all={{ active: selected.size === 0 && departmentIds.size === 0, onSelect: clearAll }}
              />
              <PeoplePanel
                people={people}
                loading={candidates.isLoading}
                selected={selected}
                onChange={setSelected}
                showStatus={false}
              />
            </div>
            <p className="text-xs text-muted-foreground">
              저장되는 것은 체크한 직원이라, 나중에 그 부서에 새로 들어온 직원은 자동으로 들어가지 않습니다. "전체"(아무도
              고르지 않음)는 그때그때 재직자 전체에게 보냅니다.
            </p>

            <div className="space-y-2">
              {selected.size === 0 ? (
                <p className="rounded-md border border-dashed p-3 text-sm text-muted-foreground">
                  고르지 않으면 재직자 전체에게 보냅니다(본인·관리 전용 계정 제외).
                </p>
              ) : (
                <p className="text-sm">
                  <span className="font-medium">{selected.size}명</span>에게 보냅니다.
                </p>
              )}
              <p className="text-xs text-muted-foreground">
                병가·경조사와 같이 민감한 부분이 될 수 있는 경우는 "휴가"라고 표시됩니다.
              </p>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <Button onClick={() => save.mutate(form)} disabled={!dirty || save.isPending}>
                {save.isPending && <Loader2 className="h-4 w-4 animate-spin" />}
                저장
              </Button>
              {(selected.size > 0 || departmentIds.size > 0) && (
                <Button variant="outline" onClick={clearAll} disabled={save.isPending}>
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
