import { useLayoutEffect, useRef, type TextareaHTMLAttributes } from "react";
import { Badge } from "@/components/ui/badge";
import { AWARD_KIND_LABEL, AWARD_STATUS_LABEL, type Award, type AwardStatus } from "@/api/awards";
import { formatDays } from "@/lib/leaveFormat";
import { cn } from "@/lib/utils";

/** 포상 화면들이 함께 쓰는 표시: 상태 배지, 처리 내용 한 줄, 여러 줄 입력칸 모양 */

const STATUS_VARIANT: Record<AwardStatus, "default" | "success" | "warning" | "destructive" | "secondary"> = {
  PENDING: "warning",
  APPROVED: "success",
  REJECTED: "destructive",
  WITHDRAWN: "secondary",
  REVOKED: "destructive",
};

const TEXTAREA_CLASS =
  "flex w-full resize-y rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background " +
  "placeholder:text-muted-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring";

/** 내용이 늘면 칸도 아래로 늘어나는 여러 줄 입력칸(최대 약 12줄, 넘으면 스크롤). 모서리를 끌어 직접 늘릴 수도 있다(2026-10-26 사용자 요청) */
export function AutoGrowTextarea({ className, value, ...props }: TextareaHTMLAttributes<HTMLTextAreaElement>) {
  const ref = useRef<HTMLTextAreaElement>(null);
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    // 줄어들 때도 맞추려고 먼저 rows 높이로 되돌린 뒤 내용 높이에 맞춘다
    el.style.height = "auto";
    el.style.height = `${el.scrollHeight + el.offsetHeight - el.clientHeight}px`;
  }, [value]);
  return <textarea ref={ref} value={value} className={cn(TEXTAREA_CLASS, "max-h-72", className)} {...props} />;
}

/** 상태 배지: 지급은 "지급", 신청 승인은 "승인"(자동 승인이면 "자동 승인") */
export function AwardStatusBadge({ award }: { award: Award }) {
  const label =
    award.status === "APPROVED"
      ? award.kind === "GRANT"
        ? "지급"
        : award.autoApproved
          ? "자동 승인"
          : AWARD_STATUS_LABEL.APPROVED
      : AWARD_STATUS_LABEL[award.status];
  return <Badge variant={STATUS_VARIANT[award.status]}>{label}</Badge>;
}

/** "프로젝트 완성 2일" 과 설명 한 줄 */
export function AwardItemCell({ award }: { award: Award }) {
  return (
    <div className="min-w-0">
      <p className="font-medium">
        {award.itemName} <span className="font-normal text-muted-foreground">{formatDays(award.days)}일</span>
      </p>
      {award.itemDescription && <p className="truncate text-xs text-muted-foreground">{award.itemDescription}</p>}
    </div>
  );
}

/** 처리 내용 한 줄: 누가 승인·반려·회수했는지와 사유 */
export function awardHandling(a: Award): string {
  if (a.status === "REVOKED") {
    return `${a.revokedByName ?? "-"} 회수 · ${a.revokeReason ?? ""}`;
  }
  if (a.status === "REJECTED") {
    return `${a.decidedByName ?? "-"} 반려${a.rejectReason ? ` · ${a.rejectReason}` : ""}`;
  }
  if (a.status === "APPROVED") {
    if (a.autoApproved) return "자동 승인";
    return `${a.decidedByName ?? "-"} ${a.kind === "GRANT" ? "지급" : "승인"}`;
  }
  if (a.status === "WITHDRAWN") return "신청자 철회";
  return "인사관리자 결재 대기";
}

/** 신청·지급 구분 */
export function awardKindLabel(a: Award): string {
  return AWARD_KIND_LABEL[a.kind];
}

/** 날짜만 "2026-10-23" */
export function dateOf(iso: string | null): string {
  return iso ? iso.slice(0, 10) : "-";
}
