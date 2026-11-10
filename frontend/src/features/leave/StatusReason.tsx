import type { LeaveRequest } from "@/types";

function reasonText(leave: LeaveRequest): string | null {
  if (leave.status === "REJECTED") return leave.rejectReason ? `반려 사유: ${leave.rejectReason}` : null;
  if ((leave.status === "CANCELLED" || leave.status === "CANCEL_REQUESTED") && leave.cancelReason) {
    return `취소 사유: ${leave.cancelReason}`;
  }
  return null;
}

/**
 * 상태 배지 옆에 한 줄로 반려·취소 사유(반려 알림의 링크로 내 휴가에 와도 사유를 볼 수 있게).
 * 휴대폰에서도 줄을 바꾸지 않는다(표는 좌우로 민다). 길면 끝을 줄이고 마우스를 올리면 전체가 보인다.
 */
export default function StatusReason({ leave }: { leave: LeaveRequest }) {
  const text = reasonText(leave);
  if (!text) return null;
  return (
    <span className="min-w-0 max-w-[240px] truncate text-xs text-muted-foreground" title={text}>
      {text}
    </span>
  );
}
