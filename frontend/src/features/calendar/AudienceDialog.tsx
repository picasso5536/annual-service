import { useMemo, useState } from "react";
import { Building2, Search, User, Users, X } from "lucide-react";
import type { AudienceItem, AudienceOptions } from "@/api/calendar";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";
import { useAudienceOptions } from "./AudiencePicker";

const key = (i: { type: string; id: number }) => `${i.type}:${i.id}`;

/** 참석 대상 칸에 칩으로 보이는 최대 수. 넘으면 "외 N명" */
const FIELD_CHIPS = 8;

/** 고른 팀·사용자 칩. onRemove 가 있으면 X 로 뺀다 */
function AudienceChips({ items, onRemove }: { items: AudienceItem[]; onRemove?: (item: AudienceItem) => void }) {
  return (
    <div className="flex flex-wrap gap-1.5">
      {items.map((i) => (
        <span
          key={key(i)}
          className="inline-flex items-center gap-1 rounded-full border bg-muted px-2 py-0.5 text-xs"
          title={i.type === "DEPARTMENT" ? `${i.name}(하위 팀 포함)` : i.name}
        >
          {i.type === "DEPARTMENT" ? <Building2 className="h-3 w-3" /> : <User className="h-3 w-3" />}
          {i.name}
          {onRemove && (
            <button
              type="button"
              aria-label={`${i.name} 빼기`}
              className="rounded-full p-0.5 hover:bg-background"
              onClick={(e) => {
                e.stopPropagation();
                onRemove(i);
              }}
            >
              <X className="h-3 w-3" />
            </button>
          )}
        </span>
      ))}
    </div>
  );
}

/** 부서 트리를 화면 순서(상위 → 하위)로 펴고 깊이를 붙인다. 고리가 있어도 한 번씩만 */
function flattenTree(departments: AudienceOptions["departments"]) {
  const children = new Map<number | null, AudienceOptions["departments"]>();
  for (const d of departments) {
    const parent = d.parentId != null && departments.some((x) => x.id === d.parentId) ? d.parentId : null;
    children.set(parent, [...(children.get(parent) ?? []), d]);
  }
  const out: { id: number; name: string; depth: number }[] = [];
  const seen = new Set<number>();
  const walk = (parent: number | null, depth: number) => {
    for (const d of children.get(parent) ?? []) {
      if (seen.has(d.id)) continue;
      seen.add(d.id);
      out.push({ id: d.id, name: d.name, depth });
      walk(d.id, depth + 1);
    }
  };
  walk(null, 0);
  return out;
}

/** 부서 id → 그 부서(하위 포함) 소속 재직자 id. 팀장은 맡은 부서 모두에 소속이다 */
function teamMembers(options: AudienceOptions | undefined): Map<number, number[]> {
  const result = new Map<number, number[]>();
  if (!options) return result;
  const children = new Map<number, number[]>();
  for (const d of options.departments) {
    if (d.parentId != null) children.set(d.parentId, [...(children.get(d.parentId) ?? []), d.id]);
  }
  for (const d of options.departments) {
    const subtree = new Set<number>();
    const stack = [d.id];
    while (stack.length > 0) {
      const id = stack.pop()!;
      if (subtree.has(id)) continue;
      subtree.add(id);
      stack.push(...(children.get(id) ?? []));
    }
    result.set(
      d.id,
      options.employees.filter((e) => (e.departmentIds ?? []).some((x) => subtree.has(x))).map((e) => e.id),
    );
  }
  return result;
}

/** 창을 열 때의 고른 사람: 사람은 그대로, 예전에 팀으로 저장한 참석 대상은 지금 그 팀(하위 포함) 사람으로 편다 */
function initialPeople(value: AudienceItem[], membersOf: Map<number, number[]>): Set<number> {
  const ids = new Set<number>();
  for (const i of value) {
    if (i.type === "EMPLOYEE") ids.add(i.id);
    else (membersOf.get(i.id) ?? []).forEach((m) => ids.add(m));
  }
  return ids;
}

/**
 * 일정의 참석 대상 칸. 고른 사람은 칩으로 보이고, 칸을 누르면 가운데 창(배경 어둡게)에서
 * 팀(왼쪽)과 사람(오른쪽)을 체크해 고른다. 팀을 체크하면 그 팀(하위 포함) 사람이 함께 체크되고(리포트 연차현황표와 같다),
 * 저장은 사람 목록이다. 창 안에서 고친 것은 "적용"을 눌러야 반영된다.
 * onContinue 가 있으면(일정 추가) "적용" 대신 "다음" 버튼만 있어, 고른 대상을 넣고 바로 다음 단계(일정 안내 메일 작성 창:
 * 제목·시각·내용)로 넘어간다(2026-10-28 사용자 요청: 추가할 때 적용 버튼은 필요 없다).
 */
export default function AudienceField({
  id,
  value,
  onChange,
  onContinue,
}: {
  id?: string;
  value: AudienceItem[];
  onChange: (items: AudienceItem[]) => void;
  onContinue?: (items: AudienceItem[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const shown = value.slice(0, FIELD_CHIPS);
  // 인사관리자 이상은 비우면 전 직원 일정이다(팀장은 꼭 골라야 해서 "팀·사람 고르기")
  const { data: options } = useAudienceOptions();
  const emptyMeansEveryone = !!options && options.attendeeDepartmentIds == null;
  return (
    <>
      <div
        id={id}
        role="button"
        tabIndex={0}
        onClick={() => setOpen(true)}
        onKeyDown={(e) => {
          if (e.key === "Enter" || e.key === " ") {
            e.preventDefault();
            setOpen(true);
          }
        }}
        className="flex min-h-10 w-full cursor-pointer items-center gap-2 rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background hover:bg-accent/40 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2"
      >
        <Users className="h-4 w-4 shrink-0 text-muted-foreground" />
        {value.length > 0 ? (
          <div className="flex min-w-0 flex-1 flex-wrap items-center gap-1.5">
            <AudienceChips items={shown} onRemove={(i) => onChange(value.filter((v) => key(v) !== key(i)))} />
            {value.length > shown.length && (
              <span className="text-xs text-muted-foreground">외 {value.length - shown.length}명</span>
            )}
          </div>
        ) : (
          <span className="flex-1 text-muted-foreground">
            {emptyMeansEveryone ? "전 직원 (누르면 팀·사람 고르기)" : "팀·사람 고르기"}
          </span>
        )}
      </div>
      {open && (
        <AudienceDialog value={value} onApply={onChange} onContinue={onContinue} onClose={() => setOpen(false)} />
      )}
    </>
  );
}

function AudienceDialog({
  value,
  onApply,
  onContinue,
  onClose,
}: {
  value: AudienceItem[];
  onApply: (items: AudienceItem[]) => void;
  onContinue?: (items: AudienceItem[]) => void;
  onClose: () => void;
}) {
  const { data: options, isLoading } = useAudienceOptions();
  // 고른 사람 id. 처음 고치기 전에는 null(지금 값에서 시작)
  const [picked, setPicked] = useState<Set<number> | null>(null);
  const [query, setQuery] = useState("");
  const q = query.trim();

  const tree = useMemo(() => flattenTree(options?.departments ?? []), [options]);
  const membersOf = useMemo(() => teamMembers(options), [options]);
  const current = picked ?? initialPeople(value, membersOf);

  // 팀장은 맡은 팀(하위 포함)과 그 소속 사람만 고른다(서버 attendeeDepartmentIds, 저장할 때 서버가 다시 본다)
  const allowed = useMemo(
    () => (options?.attendeeDepartmentIds ? new Set(options.attendeeDepartmentIds) : null),
    [options],
  );
  const selectableTree = allowed ? tree.filter((d) => allowed.has(d.id)) : tree;
  const teams = q ? selectableTree.filter((d) => d.name.includes(q)) : selectableTree;
  // 팀장은 맡은 팀부터 보이므로 가장 얕은 팀을 들여쓰기 0으로
  const baseDepth = selectableTree.length > 0 ? Math.min(...selectableTree.map((d) => d.depth)) : 0;
  // 사람은 부서 트리 순서(여러 팀 소속이면 트리에서 가장 앞 팀)로, 같은 팀 안은 이름순(서버 순서). 소속 없으면 맨 뒤
  const allPeople = useMemo(() => {
    const order = new Map(tree.map((d, i) => [d.id, i]));
    const rank = (ids: number[] | undefined) =>
      Math.min(...(ids ?? []).map((x) => order.get(x) ?? Number.MAX_SAFE_INTEGER), Number.MAX_SAFE_INTEGER);
    return (options?.employees ?? [])
      .filter((e) => !allowed || (e.departmentIds ?? []).some((x) => allowed.has(x)))
      .sort((a, b) => rank(a.departmentIds) - rank(b.departmentIds));
  }, [options, tree, allowed]);
  const people = allPeople.filter(
    (e) => !q || e.name.includes(q) || (e.teamNames ?? "").includes(q) || (e.position ?? "").includes(q),
  );
  const picks: AudienceItem[] = allPeople
    .filter((e) => current.has(e.id))
    .map((e) => ({ type: "EMPLOYEE", id: e.id, name: e.name }));
  // 인사관리자 이상이 모든 사람을 고르면 "전 직원 일정"(비운 것)과 같다: 비워서 저장한다. 그래야 나중에 입사한 사람에게도
  // 보인다(2026-10-26 사용자 요청: 최상위 팀 체크와 "전 직원"이 같은 뜻인데 결과가 달랐다)
  const everyone = !allowed && allPeople.length > 0 && picks.length === allPeople.length;
  const chosen: AudienceItem[] = everyone ? [] : picks;

  const update = (fn: (next: Set<number>) => void) => {
    const next = new Set(current);
    fn(next);
    setPicked(next);
  };
  const togglePerson = (personId: number) =>
    update((next) => {
      if (next.has(personId)) next.delete(personId);
      else next.add(personId);
    });
  // 팀 체크 = 그 팀(하위 포함) 사람 모두 넣기, 이미 모두 들어 있으면 모두 빼기
  const toggleTeam = (deptId: number) => {
    const members = membersOf.get(deptId) ?? [];
    const all = members.length > 0 && members.every((m) => current.has(m));
    update((next) => members.forEach((m) => (all ? next.delete(m) : next.add(m))));
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="flex max-h-[85dvh] max-w-3xl flex-col gap-4 overflow-hidden">
        <DialogHeader>
          <DialogTitle>참석 대상 고르기</DialogTitle>
          <DialogDescription className="sr-only">팀이나 사람을 체크해 참석 대상을 고릅니다.</DialogDescription>
        </DialogHeader>

        <div className="relative">
          <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            value={query}
            autoFocus
            autoComplete="off"
            placeholder="팀·이름·직위 검색"
            className="pl-9"
            onChange={(e) => setQuery(e.target.value)}
          />
        </div>

        <div className="grid min-h-0 flex-1 gap-3 sm:grid-cols-2">
          <section className="flex min-h-0 flex-col rounded-md border">
            <h3 className="flex items-center gap-1.5 border-b px-3 py-2 text-sm font-medium">
              <Building2 className="h-4 w-4 text-muted-foreground" /> 팀
            </h3>
            <ul className="max-h-64 min-h-0 flex-1 overflow-y-auto p-1 text-sm sm:max-h-none">
              {teams.length === 0 ? (
                <li className="px-2 py-6 text-center text-muted-foreground">
                  {isLoading ? "불러오는 중…" : "찾는 팀이 없습니다."}
                </li>
              ) : (
                teams.map((d) => {
                  const members = membersOf.get(d.id) ?? [];
                  const count = members.filter((m) => current.has(m)).length;
                  const all = members.length > 0 && count === members.length;
                  return (
                    <li key={d.id}>
                      <label
                        className={cn(
                          "flex items-center gap-2 rounded px-2 py-1.5",
                          members.length > 0 ? "cursor-pointer hover:bg-accent" : "text-muted-foreground",
                          all && "bg-accent/60",
                        )}
                        style={{ paddingLeft: q ? undefined : `${0.5 + d.depth - baseDepth}rem` }}
                      >
                        <input
                          type="checkbox"
                          checked={all}
                          disabled={members.length === 0}
                          ref={(el) => {
                            if (el) el.indeterminate = count > 0 && !all;
                          }}
                          onChange={() => toggleTeam(d.id)}
                        />
                        {!allowed && d.depth === 0 && tree.filter((x) => x.depth === 0).length === 1 ? (
                          <span className="truncate">
                            전 직원 <span className="text-xs text-muted-foreground">({d.name})</span>
                          </span>
                        ) : (
                          <span className="truncate">{d.name}</span>
                        )}
                        <span className="ml-auto shrink-0 text-xs text-muted-foreground">
                          {count > 0 ? `${count}/${members.length}명` : `${members.length}명`}
                        </span>
                      </label>
                    </li>
                  );
                })
              )}
            </ul>
          </section>

          <section className="flex min-h-0 flex-col rounded-md border">
            <h3 className="flex items-center justify-between border-b px-3 py-2 text-sm font-medium">
              <span className="flex items-center gap-1.5">
                <User className="h-4 w-4 text-muted-foreground" /> 사람
              </span>
              <span className="text-xs font-normal text-muted-foreground">{current.size}명 선택</span>
            </h3>
            <ul className="max-h-64 min-h-0 flex-1 overflow-y-auto p-1 text-sm sm:max-h-none">
              {people.length === 0 ? (
                <li className="px-2 py-6 text-center text-muted-foreground">
                  {isLoading ? "불러오는 중…" : "찾는 사람이 없습니다."}
                </li>
              ) : (
                people.map((e) => {
                  const sub = [e.teamNames, e.position].filter(Boolean).join(" · ");
                  return (
                    <li key={e.id}>
                      <label
                        className={cn(
                          "flex cursor-pointer items-center gap-2 rounded px-2 py-1.5 hover:bg-accent",
                          current.has(e.id) && "bg-accent/60",
                        )}
                      >
                        <input type="checkbox" checked={current.has(e.id)} onChange={() => togglePerson(e.id)} />
                        <span className="truncate">{e.name}</span>
                        {sub && <span className="ml-auto truncate text-xs text-muted-foreground">{sub}</span>}
                      </label>
                    </li>
                  );
                })
              )}
            </ul>
          </section>
        </div>

        <div className="space-y-2 rounded-md bg-muted/40 p-3">
          <div className="flex items-center justify-between text-sm">
            <span className="font-medium">
              {everyone ? `전 직원 ${picks.length}명(전 직원 일정으로 저장)` : `고른 사람 ${chosen.length}명`}
            </span>
            {picks.length > 0 && (
              <button
                type="button"
                className="text-xs text-muted-foreground hover:underline"
                onClick={() => setPicked(new Set())}
              >
                모두 빼기
              </button>
            )}
          </div>
          {chosen.length > 0 && (
            <div className="max-h-24 overflow-y-auto">
              <AudienceChips items={chosen} onRemove={(i) => togglePerson(i.id)} />
            </div>
          )}
        </div>

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          {onContinue ? (
            <Button
              disabled={!options}
              onClick={() => {
                onClose();
                onContinue(chosen);
              }}
            >
              다음
            </Button>
          ) : (
            <Button
              disabled={!options}
              onClick={() => {
                onApply(chosen);
                onClose();
              }}
            >
              적용
            </Button>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
