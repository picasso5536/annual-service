import { Badge } from "@/components/ui/badge";
import { autoApprovalLabel } from "@/lib/leaveFormat";
import type { LeaveRequest } from "@/types";

/** 자동 승인 설정(팀 › 설정)에 따라 바로 승인·취소된 건의 작은 표시. 아니면 아무것도 그리지 않는다. */
export default function AutoApprovedBadge({ leave }: { leave: Pick<LeaveRequest, "autoApproved" | "status"> }) {
  const label = autoApprovalLabel(leave);
  if (!label) return null;
  return (
    <Badge variant="outline" className="shrink-0 whitespace-nowrap" title="자동 승인 설정으로 인해 자동승인 되었습니다">
      {label}
    </Badge>
  );
}
