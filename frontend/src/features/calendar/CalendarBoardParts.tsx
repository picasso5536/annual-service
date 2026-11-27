import { Check, ChevronDown, Users } from "lucide-react";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { cn } from "@/lib/utils";
import { PENDING_LEGEND_CLASS } from "./pendingLeave";

export interface DeptOption {
  id: number;
  name: string;
  /** 팀장이 맡은 부서의 하위 부서 */
  lower?: boolean;
}

/**
 * 부서 탭의 "표시할 부서" 고르기(데스크톱 달력 툴바). 여러 개를 체크할 수 있고 고른 뒤에도 메뉴가 닫히지 않는다.
 * 버튼에는 첫 번째로 고른 부서 이름과 "내 부서"/"외 N개"를 보인다.
 *
 * @param chain 내 부서 → 상위 부서 → (팀장이면) 맡은 부서의 하위 부서 순서. 첫 번째가 내 부서
 */
export function DeptDropdown({
  chain,
  selected,
  onToggle,
}: {
  chain: DeptOption[];
  selected: Set<number>;
  onToggle: (id: number) => void;
}) {
  const picked = chain.filter((d) => selected.has(d.id));
  const first = picked[0];
  const note = !first ? null : picked.length > 1 ? `외 ${picked.length - 1}개` : first.id === chain[0]?.id ? "내 부서" : null;
  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        aria-label="표시할 부서"
        className="flex h-9 items-center gap-2 rounded-md border bg-background px-3 text-sm hover:bg-accent focus:outline-none focus-visible:ring-2 focus-visible:ring-ring"
      >
        <Users className="h-4 w-4 text-muted-foreground" />
        <span className="max-w-[160px] truncate font-medium">{first ? first.name : "부서 고르기"}</span>
        {note && <span className="text-xs text-primary">{note}</span>}
        <ChevronDown className="h-4 w-4 text-muted-foreground" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="min-w-[200px]">
        <DropdownMenuLabel className="text-xs font-normal text-muted-foreground">표시할 부서</DropdownMenuLabel>
        <DropdownMenuSeparator />
        {chain.map((d, i) => (
          <DropdownMenuItem
            key={d.id}
            // 여러 개를 고를 수 있게 눌러도 메뉴를 닫지 않는다
            onSelect={(e) => {
              e.preventDefault();
              onToggle(d.id);
            }}
            role="menuitemcheckbox"
            aria-checked={selected.has(d.id)}
            className="gap-2"
          >
            <span className="flex h-4 w-4 items-center justify-center">
              {selected.has(d.id) && <Check className="h-4 w-4 text-primary" />}
            </span>
            <span className="flex-1 truncate">{d.name}</span>
            {i === 0 && <span className="text-xs text-muted-foreground">내 부서</span>}
            {d.lower && <span className="text-xs text-muted-foreground">하위</span>}
          </DropdownMenuItem>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

export interface LegendItem {
  color: string;
  label: string;
  /** 결재 대기: 색 점 대신 막대와 같은 흰 바탕 + 점선 테두리 */
  pending?: boolean;
}

/** 달력 아래 줄: 왼쪽은 지금 보이는 막대 색 설명, 오른쪽은 보기 이름과 주 수 */
export function CalendarLegend({ items, caption }: { items: LegendItem[]; caption: string }) {
  return (
    <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-1 px-1 pt-3 text-xs text-muted-foreground">
      <ul className="flex flex-wrap items-center gap-x-4 gap-y-1" aria-label="막대 색 설명">
        {items.map((item) => (
          <li key={`${item.color}-${item.label}`} className="flex items-center gap-1.5">
            {item.pending ? (
              <span className={cn("inline-block h-3 w-3", PENDING_LEGEND_CLASS)} aria-hidden />
            ) : (
              <span className="inline-block h-2 w-2 rounded-full" style={{ backgroundColor: item.color }} />
            )}
            {item.label}
          </li>
        ))}
      </ul>
      <span>{caption}</span>
    </div>
  );
}
