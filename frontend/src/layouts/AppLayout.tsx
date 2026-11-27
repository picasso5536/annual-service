import { useEffect, useId, useLayoutEffect, useState } from "react";
import { Link, NavLink, Outlet, useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import {
  CalendarDays,
  LayoutDashboard,
  CalendarCheck2,
  Briefcase,
  Settings,
  BarChart3,
  ShieldCheck,
  LogOut,
  Menu,
  BellRing,
  PanelLeftClose,
  PanelLeftOpen,
  ChevronDown,
  ChevronRight,
  ChevronsUpDown,
  UserCog,
  UsersRound,
  X,
} from "lucide-react";
import { useAuthStore } from "@/store/auth";
import { useRealtime } from "@/lib/useRealtime";
import { dashboardApi } from "@/api/dashboard";
import { formatDays, formatGrantSummary } from "@/lib/leaveFormat";
import { ROLE_LABEL, mustChangeAccount, type Role } from "@/types";
import { cn } from "@/lib/utils";
import { LOGO_SRC } from "@/lib/brand";
import {
  ABSENCE_MANAGE_TABS,
  ABSENCES_PATH,
  AWARD_TABS,
  CALENDAR_VIEWS,
  LEAVE_MANAGE_TABS,
  LEAVES_PATH,
  MY_LEAVES_TABS,
  REPORT_TABS,
  SETTINGS_TABS,
  TEAM_TABS,
  leaveManageTabs,
  reportTabs,
  sectionOf,
  type PageSection,
} from "@/lib/pageSections";
import { mainContentPadding } from "@/components/SecondSidebar";
import { useSidebarStore } from "@/store/sidebar";
import { SidebarEdgeToggle } from "@/components/SidebarEdgeToggle";
import { AdminNavTabs, AdminSideNav, isAdminNavPath, useAdminNav, usePendingCounts } from "./adminNav";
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
import { PolicySideNav, SystemNavTabs, isSystemNavPath, useSystemNav } from "@/features/policy/policyNav";

interface NavItem {
  to: string;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
  roles?: Role[];
  end?: boolean;
  /** 메뉴 묶음: 업무, 운영, 계정(아래 내 이름 메뉴에서도 연다). 묶음마다 접고 펼 수 있다 */
  group: "work" | "admin" | "account";
  /**
   * 운영 › 관리: 결재와 포상·휴직·휴가 관리(2026-11-19 사용자 요청, 블랙아웃은 2026-11-27 시스템 관리로)를
   * 두 번째 사이드바로 묶은 항목(adminNav.tsx).
   * 갈 곳(to)과 보일지는 역할에 따라 정해지고, 그 화면들 어디에 있든 선택된 것으로 칠한다
   */
  adminNav?: boolean;
  /** 운영 › 시스템 관리: 사용자·부서 관리와 설정 탭들(policyNav.tsx). 그 화면들 어디에 있든 선택된 것으로 칠한다 */
  systemNav?: boolean;
}

const NAV: NavItem[] = [
  { to: "/", label: "대시보드", icon: LayoutDashboard, end: true, group: "work" },
  { to: "/calendar", label: "캘린더", icon: CalendarDays, group: "work" },
  { to: "/my-leaves", label: "내 휴가", icon: CalendarCheck2, group: "work" },
  // 사원은 같은 부서 동료 현황만(2026-10-21 사용자 요청)
  { to: "/team", label: "팀", icon: UsersRound, group: "work" },
  // 예전 결재함·사용자 관리·부서 관리·포상 관리·휴직 관리를 하나로(2026-11-19 사용자 결정, 같은 날 시스템 설정의 휴가 종류·휴직 종류·
  // 포상 · 경조사 · 공가·블랙아웃도 여기로, 이어서 휴가 관리·휴직 관리의 탭으로 묶음). to 는 역할별 첫 화면으로 바뀐다
  { to: "/approvals", label: "관리", icon: Briefcase, group: "admin", adminNav: true },
  // 팀장은 맡은 팀(하위 포함) 범위로 본다(2026-10-23 사용자 요청)
  { to: "/admin/reports", label: "리포트", icon: BarChart3, roles: ["TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  { to: "/admin/audit", label: "이벤트 로그", icon: ShieldCheck, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin" },
  // 시스템 관리(예전 이름 시스템 설정, 2026-11-20 사용자 요청으로 바꿈)는 운영 묶음 맨 아래(2026-10-21 사용자 요청).
  // 같은 날 사용자 관리·부서 관리도 여기로(두 번째 사이드바의 "조직" 묶음, policyNav)
  { to: "/admin/policy", label: "시스템 관리", icon: Settings, roles: ["HR_ADMIN", "SYSTEM_ADMIN"], group: "admin", systemNav: true },
  { to: "/settings", label: "개인 설정", icon: UserCog, group: "account" },
];

export default function AppLayout() {
  const { user, logout, hasAnyRole } = useAuthStore();
  const navigate = useNavigate();
  const [mobileOpen, setMobileOpen] = useState(false);
  const [bellOpen, setBellOpen] = useState(false);
  // 누가 데이터를 바꾸면 새로고침 없이 지금 화면을 다시 불러온다(비밀번호를 바꾸기 전에는 서버가 막으므로 연결하지 않음)
  useRealtime(!!user && !mustChangeAccount(user));
  const adminNav = useAdminNav();
  const { mainCollapsed, secondCollapsed, toggleMain } = useSidebarStore();

  // 관리 전용 계정도 테스트용으로 휴가를 쓸 수 있어 "내 휴가" 메뉴를 보여 준다.
  // "관리"는 보이는 하위 항목이 있을 때만, 누르면 결재 대기(없으면 보이는 첫 항목)로
  const visibleNav = NAV.flatMap((n) => {
    if (n.adminNav) return adminNav.landing ? [{ ...n, to: adminNav.landing }] : [];
    return !n.roles || hasAnyRole(...n.roles) ? [n] : [];
  });
  const { pathname, search } = useLocation();
  const policySideNav = isSystemNavPath(pathname) && hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN");
  const adminPage = isAdminNavPath(pathname) && adminNav.sections.length > 0;
  const headerRef = useHeaderNoticeFit(pathname + search);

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
      {/* 접으면(헤더 왼쪽 단추) 로고·묶음 이름·아이콘만 남는 좁은 메뉴(2026-11-20 사용자 요청). 이름은 마우스를 올리면 보인다 */}
      <aside
        className={cn(
          "fixed inset-y-0 left-0 z-30 hidden flex-col overflow-hidden border-r bg-background transition-[width] lg:flex",
          mainCollapsed ? "w-[4.5rem]" : "w-64",
        )}
      >
        <Brand compact={mainCollapsed} />
        <NavList items={visibleNav} compact={mainCollapsed} onNavigate={() => setMobileOpen(false)} />
        <SidebarSummary compact={mainCollapsed} onNavigate={() => setMobileOpen(false)} />
        <div className={cn("border-t", mainCollapsed ? "px-2 py-3" : "p-3")}>
          <UserCard compact={mainCollapsed} onLogout={onLogout} onNavigate={() => setMobileOpen(false)} />
        </div>
        {/* 오른쪽 가장자리를 눌러도 접고 편다 */}
        <SidebarEdgeToggle collapsed={mainCollapsed} label="메뉴" onToggle={toggleMain} />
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

      {/* 시스템 관리와 운영 › 관리는 넓은 화면에서 메뉴 오른쪽에 두 번째 사이드바를 둔다 */}
      {policySideNav && <PolicySideNav />}
      {adminPage && <AdminSideNav />}

      {/* Main */}
      <div className={cn("transition-[padding]", mainContentPadding(mainCollapsed, policySideNav || adminPage, secondCollapsed))}>
        <header ref={headerRef} className="group/header sticky top-0 z-20 flex h-16 items-center gap-3 border-b bg-background/80 px-4 backdrop-blur lg:px-8">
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
          {/* 넓은 화면: 메뉴 접기·펼치기(2026-11-20 사용자 요청). 이 브라우저에 기억한다 */}
          <Button
            variant="ghost"
            size="icon"
            className="hidden shrink-0 lg:inline-flex"
            aria-label={mainCollapsed ? "메뉴 펼치기" : "메뉴 접기"}
            title={mainCollapsed ? "메뉴 펼치기" : "메뉴 접기"}
            aria-expanded={!mainCollapsed}
            onClick={toggleMain}
          >
            {mainCollapsed ? <PanelLeftOpen className="h-5 w-5" /> : <PanelLeftClose className="h-5 w-5" />}
          </Button>
          <Breadcrumb items={visibleNav} adminCurrent={adminNav.current} />
          {/* 현재 위치가 빈 곳을 채우고 알림 안내는 오른쪽 끝(벨 바로 옆)에 붙는다. 좁으면 현재 위치가 먼저 줄고,
              그래도 모자라면 안내가 짧은 모양으로 바뀐다(fitHeaderNotice) */}
          <div className="ml-auto flex shrink-0 items-center">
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
          {/* 두 번째 사이드바를 숨기는 1280px 미만에서는 관리 항목을 화면 위 가로 탭으로 */}
          {adminPage && <AdminNavTabs className="mb-6 xl:hidden" />}
          {policySideNav && <SystemNavTabs className="mb-6 xl:hidden" />}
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
 * 운영 묶음(예전 이름 "관리", 2026-11-19 이름만 바꿈) 키는 처음부터 있던 것이라 이름을 바꾸지 않는다(이미 저장된 값 유지).
 * 업무·계정은 2026-10-28 회사 요청으로 추가.
 */
const NAV_GROUPS: { group: NavItem["group"]; label: string; storageKey: string }[] = [
  { group: "work", label: "업무", storageKey: "annualLeave.sidebarWorkCollapsed" },
  { group: "admin", label: "운영", storageKey: "annualLeave.sidebarAdminCollapsed" },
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
  if (item.adminNav) return isAdminNavPath(pathname);
  if (item.systemNav) return isSystemNavPath(pathname);
  return item.end ? pathname === item.to : pathname === item.to || pathname.startsWith(`${item.to}/`);
}

/** 메뉴: "업무"·"운영"·"계정" 묶음, 묶음마다 접고 펼 수 있다. "관리"에는 결재할 건수를 붙인다 */
function NavList({ items, compact = false, onNavigate }: { items: NavItem[]; compact?: boolean; onNavigate: () => void }) {
  const groups = NAV_GROUPS.map((g) => ({ ...g, items: items.filter((i) => i.group === g.group) })).filter(
    (g) => g.items.length > 0,
  );
  return (
    <nav className={cn("flex min-h-0 flex-1 flex-col overflow-y-auto py-2", compact ? "px-2" : "px-3")}>
      {groups.map((g, index) =>
        compact ? (
          // 접은 메뉴: 묶음 이름 대신 두 번째 사이드바처럼 가는 가로줄로 나누고(2026-11-20 사용자 요청) 항목은 모두 보인다
          <div
            key={g.group}
            role="group"
            aria-label={g.label}
            className={cn("flex flex-col gap-0.5", index > 0 && "mt-3 border-t pt-3")}
          >
            {g.items.map((item) => (
              <NavItemLink key={item.to} item={item} compact onNavigate={onNavigate} />
            ))}
          </div>
        ) : (
          <NavGroupSection
            key={g.group}
            label={g.label}
            storageKey={g.storageKey}
            items={g.items}
            first={index === 0}
            onNavigate={onNavigate}
          />
        ),
      )}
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
          "flex items-center justify-between whitespace-nowrap rounded-md px-3 pb-1 pt-1 text-xs font-medium text-muted-foreground hover:text-foreground",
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

function NavItemLink({ item, compact = false, onNavigate }: { item: NavItem; compact?: boolean; onNavigate: () => void }) {
  const { pathname } = useLocation();
  const className = (active: boolean) =>
    cn(
      // 메뉴 글자는 18px 고정(2026-11-19 사용자 요청), 아이콘 20px. 접은 메뉴는 아이콘만 가운데에
      "relative flex items-center rounded-lg py-2.5 text-[18px] font-medium leading-7 transition-colors",
      compact ? "justify-center px-0" : "gap-3 px-3",
      // 선택된 메뉴: 연한 보라 바탕 + 보라 글자
      active ? "bg-primary/10 text-primary" : "text-muted-foreground hover:bg-accent hover:text-foreground",
    );
  const content = (
    <>
      <item.icon className="h-5 w-5 shrink-0" />
      <span className={compact ? "sr-only" : "flex-1 truncate"}>{item.label}</span>
      {item.adminNav && <PendingApprovalBadge compact={compact} />}
    </>
  );
  const title = compact ? item.label : undefined;
  // "관리"는 결재·사용자·부서·포상·휴직 화면 어디에 있든 선택된 것으로 칠한다(주소 하나로 정할 수 없다)
  if (item.adminNav || item.systemNav) {
    const active = item.adminNav ? isAdminNavPath(pathname) : isSystemNavPath(pathname);
    return (
      <Link
        to={item.to}
        onClick={onNavigate}
        title={title}
        aria-current={active ? "page" : undefined}
        className={className(active)}
      >
        {content}
      </Link>
    );
  }
  return (
    <NavLink to={item.to} end={item.end} onClick={onNavigate} title={title} className={({ isActive }) => className(isActive)}>
      {content}
    </NavLink>
  );
}

/**
 * "관리" 옆 "대기 N"(예전 결재함 옆과 같다): 내가 결재할 휴가 신청·취소 요청 수와 휴직 신청 수,
 * 인사관리자·시스템 관리자는 포상 신청 수도 더한다(두 번째 사이드바의 결재 건수와 같은 데이터). 없으면 숨긴다
 */
function PendingApprovalBadge({ compact = false }: { compact?: boolean }) {
  const count = usePendingCounts().total;
  if (count === 0) return null;
  // 접은 메뉴: 아이콘 오른쪽 위에 건수만 작게
  if (compact) {
    return (
      <span className="absolute right-0.5 top-0.5 min-w-[1.25rem] rounded-full bg-amber-500 px-1 text-center text-[11px] font-semibold leading-5 text-white">
        {count > 99 ? "99+" : count}
      </span>
    );
  }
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
function SidebarSummary({ compact = false, onNavigate }: { compact?: boolean; onNavigate: () => void }) {
  const user = useAuthStore((s) => s.user);
  const { data } = useQuery({
    queryKey: ["dashboard", "me"],
    queryFn: dashboardApi.personal,
    enabled: !!user && !mustChangeAccount(user),
  });
  if (!data) return null;
  const b = data.balance;
  // 접은 메뉴: "잔여"와 남은 일수만
  if (compact) {
    return (
      <div className="px-2 pb-3">
        <Link
          to="/my-leaves"
          onClick={onNavigate}
          title={`잔여 연차 ${formatDays(b.remaining)}일`}
          className="block rounded-xl bg-primary/5 px-1 py-2 text-center transition-colors hover:bg-primary/10"
        >
          <p className="text-xs text-muted-foreground">잔여</p>
          <p className="truncate font-bold leading-tight text-primary">{formatDays(b.remaining)}</p>
        </Link>
      </div>
    );
  }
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
            <p className="truncate whitespace-nowrap text-sm text-muted-foreground">잔여 연차</p>
            <p className="truncate text-xs text-muted-foreground">{formatGrantSummary(b)}</p>
          </div>
          <p className="shrink-0 whitespace-nowrap leading-none text-primary">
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
  "/team": { param: "tab", sections: TEAM_TABS },
  "/calendar": { param: "view", sections: CALENDAR_VIEWS },
  "/admin/reports": { param: "tab", sections: REPORT_TABS },
  "/settings": { param: "tab", sections: SETTINGS_TABS },
  "/my-leaves": { param: "tab", sections: MY_LEAVES_TABS },
  "/admin/awards": { param: "tab", sections: AWARD_TABS },
  // 관리 › 휴가 관리·휴직 관리의 탭(2026-11-19 사용자 요청). 휴가 관리는 역할에 따라 탭이 달라 Breadcrumb 이 다시 고른다
  [LEAVES_PATH]: { param: "tab", sections: LEAVE_MANAGE_TABS },
  [ABSENCES_PATH]: { param: "tab", sections: ABSENCE_MANAGE_TABS },
};

/**
 * 상단 왼쪽의 현재 위치: "개인 설정 > 기본 정보". 메뉴 이름 다음에 탭이 있는 화면이면 지금 탭을 붙인다.
 * 운영 묶음의 화면은 앞에 묶음 이름을 붙인다: "운영 > 시스템 관리 > 연차 정책", "운영 > 리포트 > 연차현황표"
 * (2026-11-19 사용자 결정). 운영 › 관리의 화면은 "운영 > 관리 > 결재 대기", "운영 > 관리 > 포상 관리 > 지급"처럼
 * 두 번째 사이드바 항목까지 쓴다("운영 > 관리 > 휴가 관리 > 휴가 목록"). 좁은 화면(휴대폰)에서는 메뉴 버튼과 알림 자리를 위해 숨긴다.
 */
function Breadcrumb({ items, adminCurrent }: { items: NavItem[]; adminCurrent: { label: string; to: string } | null }) {
  const { pathname } = useLocation();
  const [params] = useSearchParams();
  const isManager = useAuthStore((s) => s.isManager);
  const systemCurrent = useSystemNav().current;
  const item = items.find((n) => isCurrent(n, pathname));
  if (!item) return null;
  const crumbs: { label: string; to?: string }[] = [];
  if (item.group === "admin") crumbs.push({ label: NAV_GROUPS.find((g) => g.group === "admin")?.label ?? "" });
  if (item.adminNav) {
    crumbs.push({ label: item.label, to: item.to });
    if (adminCurrent) {
      crumbs.push({ label: adminCurrent.label, to: adminCurrent.to });
      // 결재 항목은 그 자체가 결재 화면의 탭이고, 포상 관리처럼 화면 안에 탭이 있으면 그 탭을 하나 더 붙인다
      const page = pathname === "/approvals" ? undefined : PAGE_SECTIONS[pathname];
      // 휴가 관리는 팀장(인사관리자 아님)이면 휴가 목록 탭 하나뿐이다(화면과 같은 기준, leaveManageTabs)
      const sections = pathname === LEAVES_PATH ? leaveManageTabs(isManager()) : page?.sections;
      if (page && sections) crumbs.push({ label: sectionOf(sections, params.get(page.param)).label });
    }
  } else if (item.systemNav) {
    // 시스템 관리: "운영 > 시스템 관리 > 사용자 관리", "운영 > 시스템 관리 > 연차 정책"(두 번째 사이드바 항목까지)
    crumbs.push({ label: item.label, to: item.to });
    if (systemCurrent) crumbs.push({ label: systemCurrent.label });
  } else {
    crumbs.push({ label: item.label, to: item.to });
    const page = PAGE_SECTIONS[item.to];
    // 리포트는 맡은 팀만 보는 팀장(인사관리자 아님)이면 "팀 현황"(서버 리포트 범위와 같은 기준)
    const sections = item.to === "/admin/reports" ? reportTabs(!isManager()) : page?.sections;
    if (page && sections) crumbs.push({ label: sectionOf(sections, params.get(page.param)).label });
  }
  const last = crumbs[crumbs.length - 1];
  // 자리가 모자라면 앞 단계부터 줄인다("운… › 관… ›"). 마지막(지금 화면)은 줄이지 않고, 그것만으로도 넘칠 때만 "…"로 자른다.
  // 전체 경로는 마우스를 올리면 보인다(2026-11-23 사용자 요청: 긴 경로가 알림 안내를 밀어내 "확인하…"로 잘렸다)
  return (
    <nav
      aria-label="현재 위치"
      title={crumbs.map((c) => c.label).join(" › ")}
      className="hidden min-w-0 flex-1 items-center gap-1.5 text-sm sm:flex"
    >
      <item.icon className="h-4 w-4 shrink-0 text-muted-foreground" />
      {crumbs.length > 1 && (
        <span className="flex min-w-0 items-center gap-1.5 overflow-hidden">
          {crumbs.slice(0, -1).map((c, i) => (
            <span key={i} className="contents">
              {c.to ? (
                <Link to={c.to} className="min-w-0 truncate text-muted-foreground hover:text-foreground hover:underline">
                  {c.label}
                </Link>
              ) : (
                <span className="min-w-0 truncate text-muted-foreground">{c.label}</span>
              )}
              <ChevronRight className="h-4 w-4 shrink-0 text-muted-foreground" />
            </span>
          ))}
        </span>
      )}
      {/* 앞 아이콘·간격 두 개(1.75rem)를 빼고 남는 폭까지만: 그보다 길면 이것도 "…" */}
      <span className="max-w-[calc(100%-1.75rem)] shrink-0 truncate font-medium" aria-current="page">
        {last.label}
      </span>
    </nav>
  );
}

/**
 * 상단 알림 안내의 크기: full "확인하지 않은 알림 N개가 있어요 [확인하기]", short "알림 N개 [확인하기]", icon "🔔 N".
 * 머리줄(header)의 data-notice 로 고르고, 화면 폭·경로가 바뀔 때마다 fitHeaderNotice 가 다시 고른다.
 * 속성이 아직 없을 때(첫 그리기 전)는 full 과 같다.
 */
type NoticeSize = "full" | "short" | "icon";
const NOTICE_SIZES: NoticeSize[] = ["full", "short", "icon"];
const NOTICE_FULL_ONLY = "group-data-[notice=short]/header:hidden group-data-[notice=icon]/header:hidden";
const NOTICE_SHORT_ONLY = "hidden group-data-[notice=short]/header:inline";
const NOTICE_NOT_ICON = "group-data-[notice=icon]/header:hidden";

/**
 * 알림 안내를 가장 긴 것부터 넣어 보고, 머리줄이 넘치거나 현재 위치의 마지막 항목(지금 화면 이름)이 잘리면 한 단계 줄인다.
 * 그래서 자리가 모자라면 현재 위치의 앞 단계가 먼저 줄고, 그다음 안내가 짧아진다. 글자가 중간에서 잘리지 않는다
 * (2026-11-23: 긴 경로에서 안내가 "확인하…"로 잘리고 확인하기 단추가 종 아이콘 위로 넘쳤다).
 */
function fitHeaderNotice(header: HTMLElement) {
  for (const size of NOTICE_SIZES) {
    header.dataset.notice = size;
    const overflow = header.scrollWidth > header.clientWidth + 1;
    const last = header.querySelector<HTMLElement>("nav [aria-current]");
    const lastCut = !!last && last.getClientRects().length > 0 && last.scrollWidth > last.clientWidth + 1;
    if (!overflow && !lastCut) return;
  }
}

/** 머리줄에 붙이는 ref. 붙는 순간, 머리줄·그 안 항목의 크기가 바뀔 때, 경로(탭)가 바뀔 때 안내 크기를 다시 고른다 */
function useHeaderNoticeFit(routeKey: string) {
  const [header, setHeader] = useState<HTMLElement | null>(null);
  useLayoutEffect(() => {
    if (header) fitHeaderNotice(header);
  }, [header, routeKey]);
  useEffect(() => {
    if (!header || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => fitHeaderNotice(header));
    observer.observe(header);
    // 알림 수가 바뀌거나 이름·타이머가 들어오면 그 칸의 크기가 바뀐다
    for (const child of Array.from(header.children)) observer.observe(child);
    return () => observer.disconnect();
  }, [header]);
  return setHeader;
}

/** 상단 알림(벨) 옆 안내: 확인하지 않은 알림이 있으면 눈에 띄게 보여 주고, 누르면 알림 목록을 연다. */
function UnreadNotice({ onOpen }: { onOpen: () => void }) {
  const unread = useUnreadNotifications();
  if (unread === 0) return null;
  const count = unread > 99 ? "99+" : String(unread);
  const label = `확인하지 않은 알림 ${count}개 확인하기`;
  return (
    <button
      type="button"
      onClick={onOpen}
      aria-label={label}
      title={label}
      className="flex shrink-0 items-center gap-2 whitespace-nowrap rounded-full border border-red-200 bg-red-50 py-1.5 pl-3 pr-2 text-sm font-medium text-red-700 shadow-sm transition-colors hover:bg-red-100 group-data-[notice=icon]/header:pr-3"
    >
      <span className="relative flex h-2.5 w-2.5 shrink-0">
        <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-red-400 opacity-75" />
        <span className="relative inline-flex h-2.5 w-2.5 rounded-full bg-red-500" />
      </span>
      <BellRing className="h-4 w-4 shrink-0" />
      <span>
        <span className={NOTICE_FULL_ONLY}>확인하지 않은 알림 </span>
        <span className={NOTICE_SHORT_ONLY}>알림 </span>
        <b className="text-base">{count}</b>
        <span className={NOTICE_NOT_ICON}>개</span>
        <span className={NOTICE_FULL_ONLY}>가 있어요</span>
      </span>
      <span className={cn("ml-1 flex shrink-0 items-center rounded-full bg-red-600 px-2.5 py-0.5 text-xs font-semibold text-white", NOTICE_NOT_ICON)}>
        확인하기 <ChevronRight className="h-3.5 w-3.5" />
      </span>
    </button>
  );
}

function Brand({ compact = false }: { compact?: boolean }) {
  return (
    <div className={cn("flex h-16 items-center gap-2", compact ? "justify-center" : "px-6")}>
      {/* 회사 로고(그림에 파란 바탕이 들어 있다, 2026-10-28 사용자 요청) */}
      <img src={LOGO_SRC} alt="MLsoft" className="h-8 w-8 shrink-0" />
      {/* 20px 굵게(2026-11-19 사용자 요청, 메뉴 글자 18px 보다 크게). 접은 메뉴는 로고만 */}
      {/* 펼치는 동안 폭이 좁아도 세로로 꺾이지 않게 한 줄 고정, 넘치면 … (2026-11-20 사용자 요청) */}
      {!compact && <span className="min-w-0 truncate whitespace-nowrap text-[20px] font-bold leading-none">연차관리</span>}
    </div>
  );
}

/** 메뉴 맨 아래 내 이름·부서. 누르면 개인 설정·로그아웃 메뉴 */
function UserCard({ compact = false, onLogout, onNavigate }: { compact?: boolean; onLogout: () => void; onNavigate: () => void }) {
  const user = useAuthStore((s) => s.user);
  const navigate = useNavigate();
  const sub = user?.departmentName ?? (user ? ROLE_LABEL[user.role] : "");
  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        title={compact ? `${user?.name ?? ""} · ${sub}` : undefined}
        className={cn(
          "flex w-full items-center rounded-lg py-1.5 text-left hover:bg-accent focus:outline-none focus-visible:ring-2 focus-visible:ring-ring",
          compact ? "justify-center px-0" : "gap-3 px-2",
        )}
      >
        <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-full border bg-background text-sm font-semibold">
          {user?.name?.charAt(0) ?? "?"}
        </span>
        {compact ? (
          <span className="sr-only">{user?.name}</span>
        ) : (
          <>
            <span className="min-w-0 flex-1">
              <span className="block truncate text-sm font-medium">{user?.name}</span>
              <span className="block truncate text-xs text-muted-foreground">{sub}</span>
            </span>
            <ChevronsUpDown className="h-4 w-4 shrink-0 text-muted-foreground" />
          </>
        )}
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
