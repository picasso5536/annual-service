import { useId, useMemo, useRef, useState } from "react";
import { Check, ChevronDown } from "lucide-react";
import type { Position } from "@/api/positions";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";

/** 목록의 한 줄: 직급 또는 "없음"(null) */
type Option = { id: number | null; name: string };

/**
 * 직급 고르기(사용자 관리, 2026-10-27 사용자 요청): 칸에 글자를 치면 바로 목록이 걸러지고(change 이벤트), 클릭이나
 * ↑↓·Enter 로 고른다. 맨 위 "없음"은 직급을 비운다. 목록은 시스템 관리 › 직급.
 */
export default function PositionCombobox({
  id,
  positions,
  value,
  onChange,
}: {
  id?: string;
  positions: Position[];
  value: number | null;
  onChange: (id: number | null) => void;
}) {
  const listId = useId();
  const inputRef = useRef<HTMLInputElement>(null);
  const selectedName = positions.find((p) => p.id === value)?.name ?? "";
  const [open, setOpen] = useState(false);
  /** 친 글자(목록이 열려 있을 때만 쓴다) */
  const [query, setQuery] = useState("");
  const [active, setActive] = useState(0);

  const options = useMemo<Option[]>(() => {
    const q = query.trim().toLowerCase();
    const matched = positions.filter((p) => !q || p.name.toLowerCase().includes(q));
    return q ? matched : [{ id: null, name: "없음" }, ...matched];
  }, [positions, query]);

  const show = () => {
    setQuery("");
    setActive(Math.max(0, value == null ? 0 : positions.findIndex((p) => p.id === value) + 1));
    setOpen(true);
  };
  const pick = (o: Option) => {
    onChange(o.id);
    setOpen(false);
  };

  return (
    <div className="relative">
      <Input
        ref={inputRef}
        id={id}
        role="combobox"
        aria-expanded={open}
        aria-controls={listId}
        aria-autocomplete="list"
        aria-activedescendant={open && options[active] ? `${listId}-${active}` : undefined}
        autoComplete="off"
        className="pr-8"
        placeholder={positions.length > 0 ? "검색 또는 선택" : "등록된 직급 없음"}
        value={open ? query : selectedName}
        onFocus={show}
        onClick={() => !open && show()}
        onBlur={() => setOpen(false)}
        onChange={(e) => {
          setQuery(e.target.value);
          setActive(0);
          setOpen(true);
        }}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown" || e.key === "ArrowUp") {
            e.preventDefault();
            if (!open) return show();
            const step = e.key === "ArrowDown" ? 1 : -1;
            setActive((i) => (options.length === 0 ? 0 : (i + step + options.length) % options.length));
          } else if (e.key === "Enter" && open) {
            // 대화상자 저장으로 넘어가지 않게 막고 지금 줄을 고른다
            e.preventDefault();
            if (options[active]) pick(options[active]);
          }
        }}
      />
      <ChevronDown
        className="pointer-events-none absolute right-2.5 top-1/2 h-4 w-4 -translate-y-1/2 opacity-50"
        aria-hidden
      />
      {open && (
        <ul
          id={listId}
          role="listbox"
          className="absolute z-50 mt-1 max-h-56 w-full overflow-y-auto rounded-md border bg-popover p-1 text-sm shadow-md"
        >
          {options.length > 0 ? (
            options.map((o, i) => (
              <li
                key={o.id ?? "none"}
                id={`${listId}-${i}`}
                role="option"
                aria-selected={o.id === value}
                // 누르는 순간 칸의 blur 로 목록이 닫히지 않게
                onMouseDown={(e) => e.preventDefault()}
                onMouseEnter={() => setActive(i)}
                onClick={() => pick(o)}
                // 키보드로는 칸에서 ↑↓·Enter 로 고른다(포커스는 칸에 있고 줄은 aria-activedescendant 로 가리킨다).
                // 줄에 포커스가 오는 일은 없지만 클릭과 짝이 되는 키 처리를 둔다
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    pick(o);
                  }
                }}
                className={cn(
                  "flex cursor-pointer items-center justify-between rounded-sm px-2 py-1.5",
                  i === active && "bg-accent text-accent-foreground",
                  o.id == null && "text-muted-foreground",
                )}
              >
                {o.name}
                {o.id === value && <Check className="h-4 w-4" />}
              </li>
            ))
          ) : (
            <li className="px-2 py-1.5 text-muted-foreground">
              {positions.length > 0 ? "맞는 직급이 없습니다." : "시스템 관리 › 직급에서 먼저 추가해 주세요."}
            </li>
          )}
        </ul>
      )}
    </div>
  );
}
