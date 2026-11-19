import { useId, useState } from "react";
import { Link, NavLink, Outlet, useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import {
  CalendarDays,
  LayoutDashboard,
  CalendarCheck2,
  Inbox,
  Users,
  Building2,
  Settings,
  BarChart3,
  Gift,
  ShieldCheck,
  LogOut,
  Menu,
  BellRing,
  ChevronDown,
  ChevronRight,
  ChevronsUpDown,
  CirclePause,
  UserCog,
  UsersRound,
  X,
} from "lucide-react";
import { useAuthStore } from "@/store/auth";
import { useRealtime } from "@/lib/useRealtime";
import { dashboardApi } from "@/api/dashboard";
import { leaveApi } from "@/api/leave";
import { awardApi } from "@/api/awards";
import { PENDING_ABSENCES_KEY, absenceApi } from "@/api/absences";
import { formatDays, formatGrantSummary } from "@/lib/leaveFormat";
import { ROLE_LABEL, mustChangeAccount, type Role } from "@/types";
import { cn } from "@/lib/utils";
import { LOGO_SRC } from "@/lib/brand";
import {
  APPROVAL_TABS,
  AWARD_TABS,
  CALENDAR_VIEWS,
  MY_LEAVES_TABS,
  POLICY_TABS,
  REPORT_TABS,
  SETTINGS_TABS,
  TEAM_TABS,
  approvalTabs,
  reportTabs,
  sectionOf,
  type PageSection,
} from "@/lib/pageSections";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import NotificationBell, { useUnreadNotifications } from "@/components/NotificationBell";
import LicenseBanner from "@/features/license/LicenseBanner";
import ForcePasswordChangeDialog from "@/features/auth/ForcePasswordChangeDialog";
import IdleLogoutWarning, { SessionTimer } from "@/components/IdleLogoutWarning";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";
import { PolicySideNav } from "@/features/policy/policyNav";

interface NavItem {
  to: string;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
  roles?: Role[];
  end?: boolean;
  /** 메뉴 묶음: 업무, 관리, 계정(아래 내 이름 메뉴에서도 연다). 묶음마다 접고 펼 수 있다 */
  group: "work" | "admin" | "account";
}

const NAV: NavItem[] = [
  { to: "/", label: "대시보드", icon: LayoutDashboard, end: true, group: "work" },
  { to: "/calendar", label: "캘린더", icon: CalendarDays, group: "work" },
  { to: "/my-leaves", label: "내 휴가", icon: CalendarCheck2, group: "work" },
  { to: "/approvals", label: "결재함", icon: Inbox, roles: ["TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"], group: "work" },
  // 사원은 같은 부서 동료 현황만(2026-10-21 사용자 요청)
  { to: "/team", label: "팀", icon: UsersRound, group: "work" },
  { to: "/admin/employees", label: "사용자 관리", icon: Users, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  { to: "/admin/departments", label: "부서 관리", icon: Building2, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  // 팀장은 맡은 팀(하위 포함) 범위로 본다(2026-10-23 사용자 요청)
  { to: "/admin/reports", label: "리포트", icon: BarChart3, roles: ["TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  // 일반 포상 결재·지급·회수는 인사관리자·시스템 관리자만(2026-10-23 사용자 결정)
  { to: "/admin/awards", label: "포상 관리", icon: Gift, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  // 휴직 기록 찾기·강제 등록·기간 변경·취소는 인사관리자·시스템 관리자만(2026-11-17 결정 4·5). 결재는 결재함 › 휴직 결재
  { to: "/admin/absences", label: "휴직 관리", icon: CirclePause, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  { to: "/admin/audit", label: "이벤트 로그", icon: ShieldCheck, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  // 시스템 설정은 관리 묶음 맨 아래(2026-10-21 사용자 요청)
  { to: "/admin/policy", label: "시스템 설정", icon: Settings, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  { to: "/settings", label: "개인 설정", icon: UserCog, group: "account" },
];

export default function AppLayout() {
  const { user, logout, hasAnyRole } = useAuthStore();
  const navigate = useNavigate();
  const [mobileOpen, setMobileOpen] = useState(false);
  const [bellOpen, setBellOpen] = useState(false);
  // 누가 데이터를 바꾸면 새로고침 없이 지금 화면을 다시 불러온다(비밀번호를 바꾸기 전에는 서버가 막으므로 연결하지 않음)
  useRealtime(!!user && !mustChangeAccount(user));

  // 관리 전용 계정도 테스트용으로 휴가를 쓸 수 있어 "내 휴가" 메뉴를 보여 준다
  const visibleNav = NAV.filter((n) => !n.roles || hasAnyRole(...n.roles));
  const { pathname } = useLocation();
  const policySideNav = pathname === "/admin/policy";

  const onLogout = async () => {
    // 저장 안 한 설정이 있으면 로그아웃(세션 종료) 전에 묻는다: 로그아웃 뒤에는 저장할 수 없다
    if (!(await useUnsavedChangesStore.getState().confirmLeave())) return;
    await logout().catch(() => undefined);
    navigate("/login", { replace: true });
  };

  // 비밀번호 변경(처음 관리 계정은 아이디·비밀번호 변경) 전에는 화면(과 그 화면의 API 호출)을 띄우지 않고 변경 창만 보여준다
  if (user && mustChangeAccount(user)) {
    return (
      <div className="min-h-dvh bg-muted/30">
        <ForcePasswordChangeDialog />
        <IdleLogoutWarning timeoutSeconds={user.idleTimeoutSeconds} />
      </div>
    );
  }

  return (
    <div className="min-h-dvh bg-muted/30">
      {/* Desktop sidebar */}
      <aside className="fixed inset-y-0 left-0 z-30 hidden w-64 flex-col border-r bg-background lg:flex">
        <Brand />
        <NavList items={visibleNav} onNavigate={() => setMobileOpen(false)} />
        <SidebarSummary onNavigate={() => setMobileOpen(false)} />
        <div className="border-t p-3">
          <UserCard onLogout={onLogout} onNavigate={() => setMobileOpen(false)} />
        </div>
      </aside>

      {/* Mobile drawer */}
      {mobileOpen && (
        <div className="fixed inset-0 z-40 lg:hidden">
          {/* 배경을 누르면 닫히는 마우스·터치용 막. 키보드로는 아래 "메뉴 닫기" 단추로 닫는다 */}
          <div className="absolute inset-0 bg-black/40" aria-hidden="true" onClick={() => setMobileOpen(false)} />
          <aside className="absolute inset-y-0 left-0 flex w-64 flex-col bg-background shadow-xl">
            <div className="flex items-center justify-between pr-3">
              <Brand />
              <Button variant="ghost" size="icon" aria-label="메뉴 닫기" onClick={() => setMobileOpen(false)}>
                <X className="h-5 w-5" />
              </Button>
            </div>
            <NavList items={visibleNav} onNavigate={() => setMobileOpen(false)} />
            <SidebarSummary onNavigate={() => setMobileOpen(false)} />
            <div className="border-t p-3">
              <UserCard onLogout={onLogout} onNavigate={() => setMobileOpen(false)} />
            </div>
          </aside>
        </div>
      )}

      {/* 시스템 설정은 넓은 화면에서 메뉴 오른쪽에 탭 목록(두 번째 사이드바)을 둔다 */}
      {policySideNav && <PolicySideNav />}

      {/* Main */}
      <div className={cn("lg:pl-64", policySideNav && "xl:pl-[30rem]")}>
        <header className="sticky top-0 z-20 flex h-16 items-center gap-3 border-b bg-background/80 px-4 backdrop-blur lg:px-8">
          <Button
            variant="ghost"
            size="icon"
            className="lg:hidden"
            aria-label="메뉴 열기"
            aria-expanded={mobileOpen}
            onClick={() => setMobileOpen(true)}
          >
            <Menu className="h-5 w-5" />
          </Button>
          <Breadcrumb />
          {/* 빈 곳을 채우고 알림 안내는 오른쪽 끝(벨 바로 옆)에 붙인다. 좁으면 안내 글자가 줄어든다 */}
          <div className="flex min-w-0 flex-1 items-center justify-end">
            <UnreadNotice onOpen={() => setBellOpen(true)} />
          </div>
          <NotificationBell open={bellOpen} onOpenChange={setBellOpen} />
          {/* 휴대폰에서는 타이머·로그아웃 자리를 위해 이름·부서를 숨긴다(메뉴 아래쪽에 있음) */}
          <div className="hidden min-w-0 max-w-40 text-right sm:block">
            <p className="truncate text-sm font-medium leading-tight">{user?.name}</p>
            <p className="truncate text-xs text-muted-foreground leading-tight">
              {user?.departmentName ?? "-"}
            </p>
          </div>
          <SessionTimer />
          <Button variant="ghost" size="sm" className="shrink-0 px-2" onClick={onLogout} aria-label="로그아웃" title="로그아웃">
            <LogOut className="h-4 w-4" />
            <span className="hidden md:inline">로그아웃</span>
          </Button>
        </header>
        <LicenseBanner />
        <main className="p-4 lg:p-8">
          <Outlet />
        </main>
      </div>
      <IdleLogoutWarning timeoutSeconds={user?.idleTimeoutSeconds} />
    </div>
  );
}

// 메뉴·로고는 AppLayout 밖에 둔다. 안에서 만들면 다시 그릴 때마다 새 컴포넌트가 되어 통째로 다시 만들어진다.

/**
 * 메뉴 묶음과 접어 둔 상태를 기억하는 localStorage 키(묶음마다 따로, 이 브라우저에만).
 * 관리 키는 처음부터 있던 것이라 이름을 바꾸지 않는다(이미 저장된 값 유지). 업무·계정은 2026-10-28 회사 요청으로 추가.
 */
const NAV_GROUPS: { group: NavItem["group"]; label: string; storageKey: string }[] = [
  { group: "work", label: "업무", storageKey: "annualLeave.sidebarWorkCollapsed" },
  { group: "admin", label: "관리", storageKey: "annualLeave.sidebarAdminCollapsed" },
  { group: "account", label: "계정", storageKey: "annualLeave.sidebarAccountCollapsed" },
];

function readCollapsed(key: string): boolean {
  try {
    return localStorage.getItem(key) === "1";
  } catch {
    return false;
  }
}

/** 지금 주소가 이 메뉴 화면(또는 그 아래 화면)인지. 상단 위치 표시(Breadcrumb)와 같은 기준 */
function isCurrent(item: NavItem, pathname: string): boolean {
  return item.end ? pathname === item.to : pathname === item.to || pathname.startsWith(`${item.to}/`);
}

/** 메뉴: "업무"·"관리"·"계정" 묶음, 묶음마다 접고 펼 수 있다. 결재함에는 결재할 건수를 붙인다 */
function NavList({ items, onNavigate }: { items: NavItem[]; onNavigate: () => void }) {
  const groups = NAV_GROUPS.map((g) => ({ ...g, items: items.filter((i) => i.group === g.group) })).filter(
    (g) => g.items.length > 0,
  );
  return (
    <nav className="flex min-h-0 flex-1 flex-col overflow-y-auto px-3 py-2">
      {groups.map((g, index) => (
        <NavGroupSection
          key={g.group}
          label={g.label}
          storageKey={g.storageKey}
          items={g.items}
          first={index === 0}
          onNavigate={onNavigate}
        />
      ))}
    </nav>
  );
}

/** 메뉴 묶음 하나: 제목을 누르면 접고 펴며, 그 상태를 묶음마다 이 브라우저에 기억한다 */
function NavGroupSection({
  label,
  storageKey,
  items,
  first,
  onNavigate,
}: {
  label: string;
  storageKey: string;
  items: NavItem[];
  first: boolean;
  onNavigate: () => void;
}) {
  const { pathname } = useLocation();
  const listId = useId();
  const [collapsed, setCollapsed] = useState(() => readCollapsed(storageKey));
  // 접어 두면 지금 보고 있는 메뉴 하나만 남긴다(어디에 있는지 놓치지 않게, 2026-10-28 사용자 요청: 예전에는 묶음을 다 펼쳤다)
  const shown = collapsed ? items.filter((i) => isCurrent(i, pathname)) : items;
  const toggle = () => {
    const next = !collapsed;
    setCollapsed(next);
    try {
      localStorage.setItem(storageKey, next ? "1" : "0");
    } catch {
      // 저장소를 쓸 수 없으면 기억하지 않는다
    }
  };
  return (
    <>
      <button
        type="button"
        onClick={toggle}
        aria-expanded={!collapsed}
        aria-controls={listId}
        className={cn(
          "flex items-center justify-between rounded-md px-3 pb-1 pt-1 text-xs font-medium text-muted-foreground hover:text-foreground",
          !first && "mt-4",
        )}
      >
        {label}
        <ChevronDown className={cn("h-4 w-4 transition-transform", collapsed && "-rotate-90")} />
      </button>
      {shown.length > 0 && (
        <div id={listId} className="flex flex-col gap-0.5">
          {shown.map((item) => (
            <NavItemLink key={item.to} item={item} onNavigate={onNavigate} />
          ))}
        </div>
      )}
    </>
  );
}

function NavItemLink({ item, onNavigate }: { item: NavItem; onNavigate: () => void }) {
  return (
    <NavLink
      to={item.to}
      end={item.end}
      onClick={onNavigate}
      className={({ isActive }) =>
        cn(
          "flex items-center gap-3 rounded-lg px-3 py-2.5 text-sm font-medium transition-colors",
          // 선택된 메뉴: 연한 보라 바탕 + 보라 글자
          isActive ? "bg-primary/10 text-primary" : "text-muted-foreground hover:bg-accent hover:text-foreground",
        )
      }
    >
      <item.icon className="h-5 w-5" />
      <span className="flex-1">{item.label}</span>
      {item.to === "/approvals" && <PendingApprovalBadge />}
    </NavLink>
  );
}

/**
 * 결재함 옆 "대기 N": 내가 결재할 휴가 신청·취소 요청 수와 휴직 신청 수, 인사관리자·시스템 관리자는 포상 신청 수도 더한다
 * (결재함 탭과 같은 데이터). 없으면 숨긴다
 */
function PendingApprovalBadge() {
  const manager = useAuthStore((s) => s.isManager());
  const { data } = useQuery({ queryKey: ["pendingApprovals"], queryFn: leaveApi.pending });
  const { data: awards } = useQuery({
    queryKey: ["awards", "list", "PENDING"],
    queryFn: () => awardApi.list(["PENDING"]),
    enabled: manager,
  });
  const { data: absences } = useQuery({ queryKey: PENDING_ABSENCES_KEY, queryFn: absenceApi.pending });
  const count = (data?.length ?? 0) + (absences?.length ?? 0) + (manager ? (awards?.length ?? 0) : 0);
  if (count === 0) return null;
  return (
    <span className="rounded-md bg-amber-100 px-1.5 py-0.5 text-xs font-medium text-amber-700">
      대기 {count > 99 ? "99+" : count}
    </span>
  );
}

/**
 * 메뉴 아래 내 잔여 연차(누르면 내 휴가). 대시보드와 같은 데이터를 함께 쓴다(["dashboard", "me"]).
 * 비밀번호를 바꿔야 하는 동안에는 서버가 막으므로 부르지 않는다.
 */
function SidebarSummary({ onNavigate }: { onNavigate: () => void }) {
  const user = useAuthStore((s) => s.user);
  const { data } = useQuery({
    queryKey: ["dashboard", "me"],
    queryFn: dashboardApi.personal,
    enabled: !!user && !mustChangeAccount(user),
  });
  if (!data) return null;
  const b = data.balance;
  return (
    <div className="px-3 pb-3">
      <Link
        to="/my-leaves"
        onClick={onNavigate}
        className="block rounded-xl bg-primary/5 p-3 transition-colors hover:bg-primary/10"
      >
        {/* 왼쪽에 제목과 이번 기간 부여를 위아래로, 남은 일수는 오른쪽에서 두 줄의 가운데 높이에(2026-10-21 사용자 요청) */}
        <div className="flex items-center justify-between gap-2">
          <div className="min-w-0">
            <p className="text-sm text-muted-foreground">잔여 연차</p>
            <p className="truncate text-xs text-muted-foreground">{formatGrantSummary(b)}</p>
          </div>
          <p className="shrink-0 leading-none text-primary">
            <span className="text-2xl font-bold">{formatDays(b.remaining)}</span>
            <span className="ml-0.5 text-sm">일</span>
          </p>
        </div>
      </Link>
    </div>
  );
}

/** 탭(보기)이 있는 화면: 주소의 어떤 검색어로 탭을 고르는지 */
const PAGE_SECTIONS: Record<string, { param: string; sections: PageSection[] }> = {
  "/admin/policy": { param: "tab", sections: POLICY_TABS },
  "/approvals": { param: "tab", sections: APPROVAL_TABS },
  "/team": { param: "tab", sections: TEAM_TABS },
  "/calendar": { param: "view", sections: CALENDAR_VIEWS },
  "/admin/reports": { param: "tab", sections: REPORT_TABS },
  "/settings": { param: "tab", sections: SETTINGS_TABS },
  "/my-leaves": { param: "tab", sections: MY_LEAVES_TABS },
  "/admin/awards": { param: "tab", sections: AWARD_TABS },
};

/**
 * 상단 왼쪽의 현재 위치: "시스템 설정 > 연차 정책". 메뉴 이름 다음에 탭이 있는 화면이면 지금 탭을 붙인다.
 * 좁은 화면(휴대폰)에서는 메뉴 버튼과 알림 자리를 위해 숨긴다.
 */
function Breadcrumb() {
  const { pathname } = useLocation();
  const [params] = useSearchParams();
  const isManager = useAuthStore((s) => s.isManager);
  const item = NAV.find((n) => (n.end ? pathname === n.to : pathname === n.to || pathname.startsWith(`${n.to}/`)));
  if (!item) return null;
  const page = PAGE_SECTIONS[item.to];
  // 리포트는 맡은 팀만 보는 팀장(인사관리자 아님)이면 "팀 현황"(서버 리포트 범위와 같은 기준)
  // 결재함의 "포상 결재"는 인사관리자·시스템 관리자만
  const sections =
    item.to === "/admin/reports" ? reportTabs(!isManager())
      : item.to === "/approvals" ? approvalTabs(isManager())
        : page?.sections;
  const section = page && sections ? sectionOf(sections, params.get(page.param)) : null;
  return (
    <nav aria-label="현재 위치" className="hidden min-w-0 shrink items-center gap-1.5 text-sm sm:flex">
      <item.icon className="h-4 w-4 shrink-0 text-muted-foreground" />
      {section ? (
        <>
          <Link to={item.to} className="truncate text-muted-foreground hover:text-foreground hover:underline">
            {item.label}
          </Link>
          <ChevronRight className="h-4 w-4 shrink-0 text-muted-foreground" />
          <span className="truncate font-medium" aria-current="page">
            {section.label}
          </span>
        </>
      ) : (
        <span className="truncate font-medium" aria-current="page">
          {item.label}
        </span>
      )}
    </nav>
  );
}

/** 상단 알림(벨) 옆 안내: 확인하지 않은 알림이 있으면 눈에 띄게 보여 주고, 누르면 알림 목록을 연다. */
function UnreadNotice({ onOpen }: { onOpen: () => void }) {
  const unread = useUnreadNotifications();
  if (unread === 0) return null;
  return (
    <button
      type="button"
      onClick={onOpen}
      className="flex min-w-0 items-center gap-2 rounded-full border border-red-200 bg-red-50 py-1.5 pl-3 pr-2 text-sm font-medium text-red-700 shadow-sm transition-colors hover:bg-red-100"
    >
      <span className="relative flex h-2.5 w-2.5 shrink-0">
        <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-red-400 opacity-75" />
        <span className="relative inline-flex h-2.5 w-2.5 rounded-full bg-red-500" />
      </span>
      <BellRing className="hidden h-4 w-4 shrink-0 sm:block" />
      <span className="truncate">
        <span className="hidden sm:inline">확인하지 않은 알림 </span>
        <b className="text-base">{unread > 99 ? "99+" : unread}</b>개<span className="hidden sm:inline">가 있어요</span>
      </span>
      <span className="ml-1 hidden shrink-0 items-center rounded-full bg-red-600 px-2.5 py-0.5 text-xs font-semibold text-white sm:flex">
        확인하기 <ChevronRight className="h-3.5 w-3.5" />
      </span>
    </button>
  );
}

function Brand() {
  return (
    <div className="flex h-16 items-center gap-2 px-6">
      {/* 회사 로고(그림에 파란 바탕이 들어 있다, 2026-10-28 사용자 요청) */}
      <img src={LOGO_SRC} alt="MLsoft" className="h-8 w-8 shrink-0" />
      <span className="font-semibold">연차관리</span>
    </div>
  );
}

/** 메뉴 맨 아래 내 이름·부서. 누르면 개인 설정·로그아웃 메뉴 */
function UserCard({ onLogout, onNavigate }: { onLogout: () => void; onNavigate: () => void }) {
  const user = useAuthStore((s) => s.user);
  const navigate = useNavigate();
  const sub = user?.departmentName ?? (user ? ROLE_LABEL[user.role] : "");
  return (
    <DropdownMenu>
      <DropdownMenuTrigger className="flex w-full items-center gap-3 rounded-lg px-2 py-1.5 text-left hover:bg-accent focus:outline-none focus-visible:ring-2 focus-visible:ring-ring">
        <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-full border bg-background text-sm font-semibold">
          {user?.name?.charAt(0) ?? "?"}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-medium">{user?.name}</span>
          <span className="block truncate text-xs text-muted-foreground">{sub}</span>
        </span>
        <ChevronsUpDown className="h-4 w-4 shrink-0 text-muted-foreground" />
      </DropdownMenuTrigger>
      <DropdownMenuContent side="top" align="start" className="w-56">
        <DropdownMenuItem
          onSelect={() => {
            onNavigate();
            navigate("/settings");
          }}
        >
          <UserCog className="mr-2 h-4 w-4" />
          개인 설정
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={onLogout}>
          <LogOut className="mr-2 h-4 w-4" />
          로그아웃
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
