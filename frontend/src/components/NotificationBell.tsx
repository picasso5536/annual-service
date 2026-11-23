import { useEffect, useRef } from "react";
import { useNavigate } from "react-router-dom";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Bell, ChevronRight } from "lucide-react";
import { safeReturnPath } from "@/api/client";
import { notificationApi } from "@/api/leave";
import { Button } from "@/components/ui/button";
import { formatDateTime } from "@/lib/dateFormat";
import { MOVED_POLICY_TABS, movedPolicyTab } from "@/lib/pageSections";
import { cn } from "@/lib/utils";

/** 확인하지 않은 알림 수(종 배지·상단 안내가 함께 씀). 1분마다 새로 받는다. */
export function useUnreadNotifications(): number {
  const { data } = useQuery({
    queryKey: ["notifications", "count"],
    queryFn: notificationApi.unreadCount,
    refetchInterval: 60_000,
  });
  return data?.count ?? 0;
}

type AppNotification = Awaited<ReturnType<typeof notificationApi.list>>[number];

// 알림 제목 색: 승인·등록은 초록, 반려·취소는 빨강, 결재 대기(신청·취소 요청)는 노랑.
// 휴직(서버 AbsenceMessenger)의 조기 복직(ABSENCE_SHORTENED)·결재자 없음 안내(ABSENCE_NO_APPROVER)는 휴가 안내처럼 색 없이,
// 연장(ABSENCE_EXTENDED)은 휴직이 더 확정된 것이라 승인·등록처럼 초록
const APPROVED_TYPES = new Set([
  "LEAVE_APPROVED", "LEAVE_APPROVED_INFO", "LEAVE_REGISTERED", "AWARD_APPROVED", "AWARD_APPROVED_INFO", "AWARD_GRANTED",
  "ABSENCE_APPROVED", "ABSENCE_APPROVED_INFO", "ABSENCE_REGISTERED", "ABSENCE_EXTENDED",
]);
const REJECTED_TYPES = new Set([
  "LEAVE_REJECTED", "LEAVE_WITHDRAWN", "LEAVE_CANCELLED_BY_HR", "LEAVE_CANCEL_APPROVED", "LEAVE_CANCELLED_INFO",
  "LEAVE_CANCEL_REJECTED", "LEAVE_FORCE_CANCELLED", "LEAVE_EXPIRED", "AWARD_REJECTED", "AWARD_REVOKED", "AWARD_WITHDRAWN",
  "ABSENCE_REJECTED", "ABSENCE_WITHDRAWN", "ABSENCE_CANCELLED",
]);
const PENDING_TYPES = new Set([
  "LEAVE_SUBMITTED", "LEAVE_REQUESTED", "LEAVE_CANCEL_REQUESTED", "AWARD_REQUESTED", "ABSENCE_REQUESTED",
]);
/** 결재 요청 알림: "결재하러 가기" 버튼을 눈에 띄게 */
const APPROVAL_REQUEST_TYPES = new Set([
  "LEAVE_REQUESTED", "LEAVE_CANCEL_REQUESTED", "AWARD_REQUESTED", "ABSENCE_REQUESTED",
]);

function titleColor(type: string): string {
  if (APPROVED_TYPES.has(type)) return "text-green-700";
  if (REJECTED_TYPES.has(type)) return "text-red-600";
  if (PENDING_TYPES.has(type)) return "text-amber-600";
  return "";
}

/** 알림을 눌렀을 때 갈 곳과 버튼 이름. 결재 요청·취소 요청은 눈에 띄게 보여 준다. */
function actionOf(n: AppNotification): { to: string; label: string; primary?: boolean } | null {
  // 서버가 정한 앱 안의 주소만 따라간다
  const to = safeReturnPath(n.link);
  if (!to) return null;
  if (APPROVAL_REQUEST_TYPES.has(n.type)) {
    return { to, label: "결재하러 가기", primary: true };
  }
  if (n.type.startsWith("BACKUP_")) return { to: "/admin/policy?tab=backup", label: "백업 확인하기" };
  // 시스템 설정에서 관리로 옮긴 화면(2026-11-19 사용자 요청: 휴가 관리·휴직 관리의 탭, 블랙아웃). 예전 주소(/admin/policy?tab=types 등)도 새 주소로 바로 보낸다
  const moved = to.startsWith("/admin/policy?") ? movedPolicyTab(new URLSearchParams(to.slice(to.indexOf("?"))).get("tab")) : null;
  const setting = moved ?? Object.values(MOVED_POLICY_TABS).find((s) => s.to === to);
  if (setting) return { to: setting.to, label: `${setting.label} 보기` };
  switch (to) {
    case "/approvals":
    case "/approvals?tab=award":
    case "/approvals?tab=absence":
    case "/approvals?tab=absence-list":
    case "/approvals?tab=absence-list&status=pending":
      return { to, label: "결재 보기" };
    case "/my-leaves":
      return { to, label: "내 휴가 확인하기" };
    case "/my-leaves?tab=awards":
      return { to, label: "내 포상 확인하기" };
    case "/my-leaves?tab=absence":
      return { to, label: "내 휴직 확인하기" };
    case "/admin/awards":
    case "/admin/awards?tab=history":
      return { to, label: "포상 관리 보기" };
    // 처리된 휴직(철회·자동 승인) 알림: 휴직 결재는 결재 대기만 보여 주므로 인사관리자·시스템 관리자는 휴직 관리로(2026-11-23 정적 점검 L14)
    case "/admin/absences":
      return { to, label: "휴직 관리 보기" };
    case "/calendar":
      return { to, label: "캘린더에서 보기" };
    case "/admin/policy":
      return { to, label: "정책 보기" };
    default:
      return { to, label: "열기" };
  }
}

/**
 * 종 아이콘과 알림 목록. 열림 상태는 바깥(상단 안내 "확인하기")에서도 열 수 있게 받는다.
 * 목록을 닫을 때 모두 읽음으로 바꾼다(열려 있는 동안은 새 알림이 강조된다). 알림 줄을 누르면 그 알림의 화면으로 가고 목록을 닫는다.
 */
export default function NotificationBell({ open, onOpenChange }: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const qc = useQueryClient();
  const navigate = useNavigate();
  const ref = useRef<HTMLDivElement>(null);
  const setOpen = onOpenChange;

  const unread = useUnreadNotifications();
  const { data: items = [] } = useQuery({
    queryKey: ["notifications", "list"],
    queryFn: () => notificationApi.list(20),
    enabled: open,
  });

  useEffect(() => {
    const onClick = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", onClick);
    return () => document.removeEventListener("mousedown", onClick);
  }, [setOpen]);

  // Esc 로 닫는다
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [open, setOpen]);

  // 닫을 때 모두 읽음(종·상단 안내·Esc·바깥 누르기·알림 줄 누르기 모두 같음).
  // 열자마자 읽음으로 바꾸면 열려 있는 동안 새 알림 강조(배경색)가 바로 사라졌다
  const wasOpen = useRef(open);
  useEffect(() => {
    const closed = wasOpen.current && !open;
    wasOpen.current = open;
    if (!closed || unread === 0) return;
    void notificationApi.readAll().then(() => qc.invalidateQueries({ queryKey: ["notifications"] }));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const toggle = () => setOpen(!open);

  return (
    <div className="relative" ref={ref}>
      <Button
        variant="ghost"
        size="icon"
        onClick={toggle}
        className="relative"
        aria-label="알림"
        aria-expanded={open}
        aria-controls="notification-panel"
      >
        <Bell className="h-5 w-5" />
        {unread > 0 && (
          <span className="absolute -right-0.5 -top-0.5 flex h-4 min-w-4 items-center justify-center rounded-full bg-destructive px-1 text-[10px] font-bold text-destructive-foreground">
            {unread > 9 ? "9+" : unread}
          </span>
        )}
      </Button>
      {open && (
        // 좁은 화면(360px)에서는 종 오른쪽의 이름 칸 때문에 320px 패널이 왼쪽으로 잘려, 화면 양옆 16px 에 맞춰 편다
        <div
          id="notification-panel"
          className="fixed inset-x-4 top-16 z-50 overflow-hidden rounded-lg border bg-popover shadow-lg sm:absolute sm:inset-x-auto sm:right-0 sm:top-auto sm:mt-2 sm:w-80"
        >
          <div className="border-b px-4 py-2 text-sm font-semibold">알림</div>
          <ul className="max-h-96 overflow-y-auto">
            {items.length > 0 ? (
              items.map((n) => {
                const action = actionOf(n);
                const body = (
                  <>
                    <p className={cn("font-medium", titleColor(n.type))}>{n.title}</p>
                    {n.message && <p className="text-xs text-muted-foreground">{n.message}</p>}
                    <div className="mt-1.5 flex items-center justify-between gap-2">
                      <span className="text-[11px] text-muted-foreground">{formatDateTime(n.createdAt)}</span>
                      {action && (
                        <span
                          className={cn(
                            "inline-flex shrink-0 items-center rounded-full px-2.5 py-0.5 text-xs font-semibold",
                            action.primary
                              ? "bg-primary text-primary-foreground group-hover:bg-primary/90"
                              : "bg-muted text-foreground/80 group-hover:bg-muted-foreground/20",
                          )}
                        >
                          {action.label} <ChevronRight className="h-3.5 w-3.5" />
                        </span>
                      )}
                    </div>
                  </>
                );
                return (
                  <li key={n.id} className={cn("border-b text-sm last:border-0", !n.read && "bg-accent/40")}>
                    {action ? (
                      // 줄 전체가 버튼 하나(안에 버튼을 또 두지 않는다)
                      <button
                        type="button"
                        onClick={() => {
                          setOpen(false);
                          navigate(action.to);
                        }}
                        className="group block w-full px-4 py-3 text-left transition-colors hover:bg-accent"
                      >
                        {body}
                      </button>
                    ) : (
                      <div className="px-4 py-3">{body}</div>
                    )}
                  </li>
                );
              })
            ) : (
              <li className="px-4 py-8 text-center text-sm text-muted-foreground">알림이 없습니다.</li>
            )}
          </ul>
        </div>
      )}
    </div>
  );
}
