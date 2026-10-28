import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Building2, User, X } from "lucide-react";
import { calendarApi, type Audience, type AudienceItem, type AudienceOptions } from "@/api/calendar";
import { Input } from "@/components/ui/input";

/** 고른 팀·사용자 → 서버에 보내는 모양 */
export function toAudience(items: AudienceItem[]): Audience {
  return {
    departmentIds: items.filter((i) => i.type === "DEPARTMENT").map((i) => i.id),
    employeeIds: items.filter((i) => i.type === "EMPLOYEE").map((i) => i.id),
  };
}

/** 참석 대상·받는 사람 선택지(5분 동안 다시 받지 않는다) */
export function useAudienceOptions() {
  return useQuery({ queryKey: ["audienceOptions"], queryFn: calendarApi.audienceOptions, staleTime: 5 * 60_000 });
}

/** 선택지의 attendeeDepartmentIds 를 집합으로. null 이면 제한 없음(인사관리자 이상) */
export function allowedDepartments(options: AudienceOptions | undefined): Set<number> | null {
  return options?.attendeeDepartmentIds ? new Set(options.attendeeDepartmentIds) : null;
}

/**
 * 팀장이 고를 수 있는 범위(맡은 팀과 하위) 안의 팀·사람인지. allowed 가 null 이면 늘 참.
 * 참석 대상과 메일 받는 사람이 같은 기준이다(서버 CalendarService.requireLedTeams, 2026-10-28 보안 점검 M4).
 */
export function withinAllowed(
  item: AudienceItem,
  allowed: Set<number> | null,
  options: AudienceOptions | undefined,
): boolean {
  if (!allowed) return true;
  if (item.type === "DEPARTMENT") return allowed.has(item.id);
  const person = options?.employees.find((e) => e.id === item.id);
  return !!person && (person.departmentIds ?? []).some((d) => allowed.has(d));
}

const MAX_RESULTS = 30;

/**
 * 팀·사용자를 검색해 여러 개 고르는 칸(참석 대상, 메일 받는 사람). 고른 것은 칩으로 보이고 X 로 뺀다.
 * 팀은 하위 팀까지 포함한다(서버). 선택지는 재직자만(퇴사자·관리 전용 계정 제외).
 * 팀장에게는 맡은 팀(하위 포함)과 그 소속 사람만 보인다(참석 대상 고르기 창과 같은 범위, 보낼 때 서버가 다시 본다).
 */
export default function AudiencePicker({
  id,
  value,
  onChange,
  placeholder = "팀·이름 검색",
}: {
  id?: string;
  value: AudienceItem[];
  onChange: (items: AudienceItem[]) => void;
  placeholder?: string;
}) {
  const { data: options } = useAudienceOptions();
  const [query, setQuery] = useState("");
  const [open, setOpen] = useState(false);
  const key = (i: { type: string; id: number }) => `${i.type}:${i.id}`;
  const chosen = new Set(value.map(key));

  const results = useMemo(() => {
    const q = query.trim();
    if (!options || !q) return [];
    const allowed = allowedDepartments(options);
    const teams = options.departments
      .filter((d) => d.name.includes(q) && (!allowed || allowed.has(d.id)))
      .map((d) => ({ item: { type: "DEPARTMENT", id: d.id, name: d.name } as AudienceItem, sub: "팀(하위 팀 포함)" }));
    const people = options.employees
      .filter((e) => e.name.includes(q) || (e.teamNames ?? "").includes(q))
      .filter((e) => !allowed || (e.departmentIds ?? []).some((d) => allowed.has(d)))
      .map((e) => ({
        item: { type: "EMPLOYEE", id: e.id, name: e.name } as AudienceItem,
        sub: [e.teamNames, e.position].filter(Boolean).join(" · "),
      }));
    return [...teams, ...people].filter((r) => !chosen.has(key(r.item))).slice(0, MAX_RESULTS);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [options, query, value]);

  const add = (item: AudienceItem) => {
    onChange([...value, item]);
    setQuery("");
  };

  return (
    <div className="space-y-2">
      <div className="relative">
        <Input
          id={id}
          value={query}
          placeholder={placeholder}
          autoComplete="off"
          onChange={(e) => {
            setQuery(e.target.value);
            setOpen(true);
          }}
          onFocus={() => setOpen(true)}
          // 목록을 누르는 동안 닫히지 않게 잠깐 기다린다
          onBlur={() => setTimeout(() => setOpen(false), 150)}
          onKeyDown={(e) => {
            if (e.key === "Enter" && results[0]) {
              e.preventDefault();
              add(results[0].item);
            }
          }}
        />
        {open && query.trim() && (
          <ul
            role="listbox"
            className="absolute z-50 mt-1 max-h-60 w-full overflow-y-auto rounded-md border bg-popover p-1 text-sm shadow-md"
          >
            {results.length === 0 ? (
              <li className="px-2 py-1.5 text-muted-foreground">찾는 팀·사용자가 없습니다.</li>
            ) : (
              results.map((r) => (
                <li key={key(r.item)} role="option" aria-selected={false}>
                  <button
                    type="button"
                    className="flex w-full items-center gap-2 rounded px-2 py-1.5 text-left hover:bg-accent"
                    onMouseDown={(e) => e.preventDefault()}
                    onClick={() => add(r.item)}
                  >
                    {r.item.type === "DEPARTMENT" ? (
                      <Building2 className="h-4 w-4 shrink-0 text-muted-foreground" />
                    ) : (
                      <User className="h-4 w-4 shrink-0 text-muted-foreground" />
                    )}
                    <span className="truncate">{r.item.name}</span>
                    {r.sub && <span className="ml-auto truncate text-xs text-muted-foreground">{r.sub}</span>}
                  </button>
                </li>
              ))
            )}
          </ul>
        )}
      </div>
      {value.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {value.map((i) => (
            <span
              key={key(i)}
              className="inline-flex items-center gap-1 rounded-full border bg-muted px-2 py-0.5 text-xs"
              title={i.type === "DEPARTMENT" ? `${i.name}(하위 팀 포함)` : i.name}
            >
              {i.type === "DEPARTMENT" ? <Building2 className="h-3 w-3" /> : <User className="h-3 w-3" />}
              {i.name}
              <button
                type="button"
                aria-label={`${i.name} 빼기`}
                className="rounded-full p-0.5 hover:bg-background"
                onClick={() => onChange(value.filter((v) => key(v) !== key(i)))}
              >
                <X className="h-3 w-3" />
              </button>
            </span>
          ))}
        </div>
      )}
    </div>
  );
}
