import { useEffect, useRef, useState } from "react";
import { CalendarDays, ChevronDown } from "lucide-react";
import type { ReportRange } from "@/api/dashboard";
import { Button } from "@/components/ui/button";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { cn } from "@/lib/utils";

/** 서버와 같은 한도(DashboardService.MAX_RANGE_MONTHS) */
const MAX_MONTHS = 24;

const pad = (m: number) => String(m).padStart(2, "0");
const ym = (y: number, m: number) => `${y}-${pad(m)}`;
const parse = (s: string) => ({ y: Number(s.slice(0, 4)), m: Number(s.slice(5, 7)) });
const monthsBetween = (from: string, to: string) => {
  const a = parse(from);
  const b = parse(to);
  return (b.y - a.y) * 12 + (b.m - a.m) + 1;
};

/** 올해 1월~12월 */
export function thisYearRange(today = new Date()): ReportRange {
  const y = today.getFullYear();
  return { from: ym(y, 1), to: ym(y, 12) };
}

/** "2026년 1월 ~ 2026년 12월" */
export function rangeLabel(r: ReportRange) {
  const a = parse(r.from);
  const b = parse(r.to);
  return `${a.y}년 ${a.m}월 ~ ${b.y}년 ${b.m}월`;
}

function presets(today: Date): { label: string; range: ReportRange }[] {
  const y = today.getFullYear();
  const m = today.getMonth() + 1;
  const back = (n: number) => {
    const d = new Date(y, m - 1 - (n - 1), 1);
    return ym(d.getFullYear(), d.getMonth() + 1);
  };
  return [
    { label: "올해", range: thisYearRange(today) },
    { label: "작년", range: { from: ym(y - 1, 1), to: ym(y - 1, 12) } },
    // "최근 12개월" 대신 "최근 1년"(2026-10-27 사용자 피드백)
    { label: "최근 1년", range: { from: back(12), to: ym(y, m) } },
    { label: "최근 6개월", range: { from: back(6), to: ym(y, m) } },
  ];
}

/**
 * 리포트 › 회사(팀) 현황의 그래프 기간(오른쪽 위). 바로 고르는 단추(올해·작년·최근 12·6개월)와 시작·끝 달.
 * 기간은 그래프(월별·유형별·부서별)에만 걸린다(2026-10-26 사용자 결정). 24개월까지.
 */
export default function ReportRangePicker({ value, onChange }: { value: ReportRange; onChange: (r: ReportRange) => void }) {
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState(value);
  const box = useRef<HTMLDivElement>(null);
  const today = new Date();
  const years = Array.from({ length: 11 }, (_, i) => today.getFullYear() + 1 - i);

  // 열 때마다 지금 값에서 시작하고, 바깥을 누르면 닫는다(Select 목록은 body 에 떠서 data-radix-popper 로 거른다)
  useEffect(() => {
    if (!open) return;
    setDraft(value);
    const close = (e: MouseEvent) => {
      const t = e.target as HTMLElement;
      if (box.current?.contains(t) || t.closest("[data-radix-popper-content-wrapper]")) return;
      setOpen(false);
    };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const span = monthsBetween(draft.from, draft.to);
  const error = span < 1 ? "끝 달이 시작 달보다 빠릅니다." : span > MAX_MONTHS ? `${MAX_MONTHS}개월까지 고를 수 있습니다.` : null;
  const apply = (r: ReportRange) => {
    onChange(r);
    setOpen(false);
  };

  const monthPicker = (key: "from" | "to", label: string) => {
    const { y, m } = parse(draft[key]);
    return (
      <div className="space-y-1">
        <p className="text-xs text-muted-foreground">{label}</p>
        <div className="flex gap-1.5">
          <Select value={String(y)} onValueChange={(v) => setDraft({ ...draft, [key]: ym(Number(v), m) })}>
            <SelectTrigger className="w-24" aria-label={`${label} 연도`}>
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {years.map((yy) => (
                <SelectItem key={yy} value={String(yy)}>
                  {yy}년
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
          <Select value={String(m)} onValueChange={(v) => setDraft({ ...draft, [key]: ym(y, Number(v)) })}>
            <SelectTrigger className="w-20" aria-label={`${label} 월`}>
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {Array.from({ length: 12 }, (_, i) => i + 1).map((mm) => (
                <SelectItem key={mm} value={String(mm)}>
                  {mm}월
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
      </div>
    );
  };

  return (
    <div ref={box} className="relative">
      <Button variant="outline" className="gap-2 bg-background" onClick={() => setOpen((o) => !o)} aria-expanded={open}>
        <CalendarDays className="h-4 w-4 text-muted-foreground" />
        {rangeLabel(value)}
        <ChevronDown className={cn("h-4 w-4 text-muted-foreground transition-transform", open && "rotate-180")} />
      </Button>
      {open && (
        <div className="absolute right-0 z-40 mt-2 w-72 space-y-3 rounded-lg border bg-popover p-3 text-sm shadow-lg">
          <div className="grid grid-cols-2 gap-1.5">
            {presets(today).map((p) => (
              <Button
                key={p.label}
                size="sm"
                variant={p.range.from === value.from && p.range.to === value.to ? "default" : "outline"}
                onClick={() => apply(p.range)}
              >
                {p.label}
              </Button>
            ))}
          </div>
          <div className="space-y-2 border-t pt-3">
            {monthPicker("from", "시작 달")}
            {monthPicker("to", "끝 달")}
            {error && <p className="text-xs text-destructive">{error}</p>}
          </div>
          <div className="flex justify-end gap-2">
            <Button size="sm" variant="outline" onClick={() => setOpen(false)}>
              취소
            </Button>
            <Button size="sm" disabled={!!error} onClick={() => apply(draft)}>
              적용
            </Button>
          </div>
          <p className="text-xs text-muted-foreground">기간은 그래프에만 적용됩니다. 숫자 카드와 직원별 표는 지금 기준입니다.</p>
        </div>
      )}
    </div>
  );
}
