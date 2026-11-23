import type { LucideIcon } from "lucide-react";
import { Link } from "react-router-dom";
import { Card, CardContent } from "@/components/ui/card";
import { cn } from "@/lib/utils";

/** 숫자 카드의 큰 숫자 옆 "지난달 대비"(올랐으면 ▲ 초록, 내렸으면 ▼ 빨강, 같으면 –) */
export interface KpiDelta {
  value: number;
  /** 숫자 뒤에 붙는 단위(예: "%p") */
  unit?: string;
  /** 소수 자리(기본 0) */
  digits?: number;
}

/**
 * 숫자 카드(대시보드·리포트 회사 현황): 아이콘, 이름, 큰 숫자(있으면 그 옆에 지난달 대비), 아래 설명.
 * to 가 있으면 카드 전체가 그 화면으로 가는 링크가 된다.
 * 메뉴를 펼친 1280~1440 폭에서는 카드 넷이 한 줄이라 좁다. 이름·설명은 "…"로 자르지 않고 다음 줄로 넘기고,
 * 지난달 대비는 숫자 옆에 두되 자리가 없으면 숫자 아래로 내려간다(2026-11-23: 오른쪽 칸에 있을 때 설명이 "재직 중인 직…"으로 잘렸다).
 * 한 줄의 카드는 그리드가 같은 높이로 늘인다.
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
    <Card className={cn("h-full", accent && "border-primary/40 bg-primary/5",
      to && "transition-colors hover:border-primary/60",
      to && (accent ? "hover:bg-primary/10" : "hover:bg-accent/50"))}>
      <CardContent className="flex items-center gap-4 p-5">
        <div className={cn("flex h-12 w-12 shrink-0 items-center justify-center rounded-xl",
          accent ? "bg-primary/10 text-primary" : "bg-muted text-foreground/70")}>
          <Icon className="h-6 w-6" />
        </div>
        <div className="min-w-0 flex-1 break-keep">
          <p className="text-sm text-muted-foreground">{label}</p>
          <div className="flex flex-wrap items-baseline gap-x-2">
            <p className={cn("whitespace-nowrap text-2xl font-bold", accent && "text-primary", valueClassName)}>{value}</p>
            {delta && <DeltaBadge delta={delta} />}
          </div>
          <p className="flex items-center text-sm text-muted-foreground">{sub}</p>
        </div>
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
    <p className="whitespace-nowrap text-xs text-muted-foreground">
      <span
        className={cn(
          "text-sm font-semibold tabular-nums",
          rounded > 0 ? "text-emerald-600" : rounded < 0 ? "text-destructive" : "text-muted-foreground",
        )}
      >
        {rounded > 0 ? `▲ +${text}` : rounded < 0 ? `▼ −${text}` : `– ${text}`}
      </span>{" "}
      지난달 대비
    </p>
  );
}
