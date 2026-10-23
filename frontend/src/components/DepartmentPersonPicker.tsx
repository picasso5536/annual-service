import { useMemo, useState } from "react";
import { Search } from "lucide-react";
import DepartmentTreeSelect from "@/components/DepartmentTreeSelect";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import type { Department } from "@/types";

/** 오른쪽 목록의 사람 한 명 */
export interface PickerPerson {
  id: number;
  name: string;
  departmentId: number | null;
  /** 소속 부서 전부(여러 팀을 맡은 팀장은 맡은 팀 모두). 없으면 departmentId 하나 */
  departmentIds?: number[];
  departmentName: string | null;
  /** 검색에만 쓰는 직급 */
  position?: string | null;
  /** 이름 줄 오른쪽 끝 표시(예: "퇴사") */
  badge?: string;
}

/**
 * 부서 체크가 바뀌었을 때 사람 선택을 맞춘다: 새로 체크된 부서(하위 부서는 트리가 함께 체크한다)의 사람은 더하고,
 * 해제된 부서의 사람은 뺀다. people 에 없는 사람(고를 수 없는 사람)은 건드리지 않는다.
 */
export function applyDepartmentChange(
  prevDepartments: Set<number>,
  nextDepartments: Set<number>,
  people: PickerPerson[],
  selected: Set<number>,
): Set<number> {
  const added = new Set([...nextDepartments].filter((id) => !prevDepartments.has(id)));
  const removed = new Set([...prevDepartments].filter((id) => !nextDepartments.has(id)));
  const ids = new Set(selected);
  for (const p of people) {
    // 동시 소속(여러 팀을 맡은 팀장)은 소속 부서 중 하나라도 체크되면 함께 체크하고, 모두 해제될 때만 뺀다
    const mine = p.departmentIds ?? (p.departmentId != null ? [p.departmentId] : []);
    if (mine.length === 0) continue;
    if (mine.some((id) => added.has(id))) ids.add(p.id);
    else if (mine.some((id) => removed.has(id)) && !mine.some((id) => nextDepartments.has(id))) ids.delete(p.id);
  }
  return ids;
}

/**
 * 부서·사람 고르기 두 상자(리포트 › 연차현황표, 개인 설정 › 휴가 메일 참조). 왼쪽 부서 트리, 오른쪽 사람 목록.
 * 부서를 체크하면 그 부서 사람이 오른쪽에서 함께 체크되고({@link applyDepartmentChange}, 부모가 처리), 사람은 하나씩 더하고 뺄 수 있다.
 * 두 칸은 줄(제목 / 안내·검색 / 목록)을 함께 써서(subgrid) 목록 상자의 위치·크기가 늘 같다.
 */
export default function DepartmentPersonPicker({
  tree,
  departmentIds,
  onDepartmentsChange,
  people,
  selected,
  onTogglePerson,
  onClearPeople,
  departmentNote,
  peopleLabel = "사용자",
  searchLabel = "사용자를 이름 · 부서 · 직급으로 찾기",
  emptyText = "맞는 사용자가 없습니다.",
  loadingPeople = false,
}: {
  tree: Department[];
  departmentIds: Set<number>;
  onDepartmentsChange: (next: Set<number>) => void;
  people: PickerPerson[];
  selected: Set<number>;
  onTogglePerson: (id: number) => void;
  onClearPeople: () => void;
  /** 부서 칸의 안내 문장 */
  departmentNote: React.ReactNode;
  peopleLabel?: string;
  /** 검색칸의 접근성 이름 */
  searchLabel?: string;
  emptyText?: string;
  loadingPeople?: boolean;
}) {
  const [keyword, setKeyword] = useState("");
  const visible = useMemo(() => {
    const words = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean);
    if (words.length === 0) return people;
    return people.filter((p) => {
      const text = `${p.name} ${p.departmentName ?? ""} ${p.position ?? ""}`.toLowerCase();
      return words.every((w) => text.includes(w));
    });
  }, [people, keyword]);

  return (
    <div className="grid gap-x-4 gap-y-6 md:grid-cols-2">
      <section className="row-span-3 grid grid-rows-subgrid gap-y-2">
        {/* 높이 고정: "선택 해제" 버튼(h-7)이 나타나도 아래 목록이 밀리지 않게 */}
        <div className="flex h-7 items-center justify-between">
          <Label>부서</Label>
          {departmentIds.size > 0 && (
            <Button variant="ghost" size="sm" className="h-7" onClick={() => onDepartmentsChange(new Set())}>
              선택 해제
            </Button>
          )}
        </div>
        <p className="text-xs text-muted-foreground">{departmentNote}</p>
        <div className="h-72 overflow-y-auto rounded-md border p-2">
          <DepartmentTreeSelect tree={tree} selected={departmentIds} onChange={onDepartmentsChange} />
        </div>
      </section>

      <section className="row-span-3 grid grid-rows-subgrid gap-y-2">
        <div className="flex h-7 items-center justify-between">
          <Label>{peopleLabel}</Label>
          {selected.size > 0 && (
            <Button variant="ghost" size="sm" className="h-7" onClick={onClearPeople}>
              선택 해제
            </Button>
          )}
        </div>
        <div className="relative">
          <Search className="absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
          <Input
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            placeholder="이름 · 부서 · 직급으로 찾기"
            aria-label={searchLabel}
            className="pl-8"
          />
        </div>
        <ul className="h-72 divide-y overflow-y-auto rounded-md border">
          {loadingPeople ? (
            <li className="px-3 py-6 text-center text-sm text-muted-foreground">불러오는 중…</li>
          ) : visible.length === 0 ? (
            <li className="px-3 py-6 text-center text-sm text-muted-foreground">{emptyText}</li>
          ) : (
            visible.map((p) => (
              <li key={p.id}>
                <label className="flex cursor-pointer items-center gap-2 px-3 py-1.5 text-sm hover:bg-accent">
                  <input
                    type="checkbox"
                    aria-label={`${p.name} 선택`}
                    className="h-4 w-4"
                    checked={selected.has(p.id)}
                    onChange={() => onTogglePerson(p.id)}
                  />
                  <span className="font-medium">{p.name}</span>
                  <span className="truncate text-xs text-muted-foreground">{p.departmentName ?? "부서 없음"}</span>
                  {p.badge && (
                    <Badge variant="secondary" className="ml-auto px-1.5 py-0">
                      {p.badge}
                    </Badge>
                  )}
                </label>
              </li>
            ))
          )}
        </ul>
      </section>
    </div>
  );
}
