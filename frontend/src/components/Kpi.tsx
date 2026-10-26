import type { LucideIcon } from "lucide-react";
import { Link } from "react-router-dom";
import { Card, CardContent } from "@/components/ui/card";
import { cn } from "@/lib/utils";

/** 숫자 카드 오른쪽의 "지난달 대비"(올랐으면 ▲ 초록, 내렸으면 ▼ 빨강, 같으면 –) */
export interface KpiDelta {
  value: number;
  /** 숫자 뒤에 붙는 단위(예: "%p") */
  unit?: string;
  /** 소수 자리(기본 0) */
  digits?: number;
}

/**
 * 숫자 카드(대시보드·리포트 회사 현황): 아이콘, 이름, 큰 숫자, 아래 설명, (있으면) 오른쪽 지난달 대비.
 * to 가 있으면 카드 전체가 그 화면으로 가는 링크가 된다.
 */
export default function Kpi({ icon: Icon, label, value, sub, accent, valueClassName, to, delta }: {
  icon: LucideIcon;
  label: string;
  value: string;
  sub: React.ReactNode;
  accent?: boolean;
  valueClassName?: string;
  to?: string;
  delta?: KpiDelta;
}) {
  const card = (
    <Card className={cn(accent && "border-primary/40 bg-primary/5",
      to && "h-full transition-colors hover:border-primary/60",
      to && (accent ? "hover:bg-primary/10" : "hover:bg-accent/50"))}>
      <CardContent className="flex items-center gap-4 p-5">
        <div className={cn("flex h-12 w-12 shrink-0 items-center justify-center rounded-xl",
          accent ? "bg-primary/10 text-primary" : "bg-muted text-foreground/70")}>
          <Icon className="h-6 w-6" />
        </div>
        <div className="min-w-0">
          <p className="text-sm text-muted-foreground">{label}</p>
          <p className={cn("text-2xl font-bold", accent && "text-primary", valueClassName)}>{value}</p>
          <p className="flex items-center truncate text-sm text-muted-foreground">{sub}</p>
        </div>
        {delta && <DeltaBadge delta={delta} />}
      </CardContent>
    </Card>
  );
  if (!to) return card;
  return (
    <Link to={to} className="block rounded-xl focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring">
      {card}
    </Link>
  );
}

function DeltaBadge({ delta }: { delta: KpiDelta }) {
  const digits = delta.digits ?? 0;
  const rounded = Number(delta.value.toFixed(digits));
  const text = `${Math.abs(rounded).toFixed(digits)}${delta.unit ?? ""}`;
  return (
    <div className="ml-auto shrink-0 self-start text-right">
      <p
        className={cn(
          "text-sm font-semibold tabular-nums",
          rounded > 0 ? "text-emerald-600" : rounded < 0 ? "text-destructive" : "text-muted-foreground",
        )}
      >
        {rounded > 0 ? `▲ +${text}` : rounded < 0 ? `▼ −${text}` : `– ${text}`}
      </p>
      <p className="text-xs text-muted-foreground">지난달 대비</p>
    </div>
  );
}
