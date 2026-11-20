import { Link } from "react-router-dom";
import { PanelLeftClose, PanelLeftOpen, type LucideIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import { useSidebarStore } from "@/store/sidebar";
import { SidebarEdgeToggle } from "./SidebarEdgeToggle";

/** 두 번째 사이드바(와 좁은 화면의 같은 목록)의 항목 하나 */
export interface SecondNavItem {
  key: string;
  to: string;
  label: string;
  icon: LucideIcon;
  active: boolean;
  /** 같은 화면 안의 탭을 옮길 때는 방문 기록을 쌓지 않는다(시스템 설정·결재 탭이 하던 대로) */
  replace?: boolean;
  /** 이름 뒤에 붙는 글(결재 대기 건수 " (4)" 등) */
  suffix?: string;
}

/** 항목 묶음. 제목이 있으면 묶음 위에 작게 쓴다(예: "결재", "관리") */
export interface SecondNavSection {
  label?: string;
  items: SecondNavItem[];
}

/**
 * 본문 왼쪽 여백(넓은 화면). 메뉴는 펼치면 16rem, 접으면 4.5rem. 두 번째 사이드바(1280px 이상)는 펼치면 14rem, 접으면 4rem.
 * Tailwind 가 찾을 수 있게 경우마다 클래스 이름을 그대로 적는다
 */
export function mainContentPadding(mainCollapsed: boolean, second: boolean, secondCollapsed: boolean): string {
  const lg = mainCollapsed ? "lg:pl-[4.5rem]" : "lg:pl-64";
  if (!second) return lg;
  const xl = mainCollapsed
    ? secondCollapsed
      ? "xl:pl-[8.5rem]"
      : "xl:pl-[18.5rem]"
    : secondCollapsed
      ? "xl:pl-[20rem]"
      : "xl:pl-[30rem]";
  return `${lg} ${xl}`;
}

/**
 * 메뉴 바로 오른쪽의 두 번째 사이드바(1280px 이상, 접으면 아이콘만). 그보다 좁으면 화면 위 가로 탭(SecondNavTabs)을 쓴다:
 * 노트북 폭(1024px)에서 두 사이드바를 함께 두면 표가 너무 좁아진다
 * (2026-10-21 사용자 요청). 시스템 관리와 운영 › 관리(2026-11-19 사용자 결정)가 함께 쓴다.
 */
export function SecondSidebar({ title, sections }: { title: string; sections: SecondNavSection[] }) {
  const mainCollapsed = useSidebarStore((s) => s.mainCollapsed);
  // 접으면 아이콘만 남긴다(2026-11-20 사용자 요청). 이름은 마우스를 올리면 보이고, 묶음 이름 대신 가는 줄로 나눈다
  const collapsed = useSidebarStore((s) => s.secondCollapsed);
  const toggle = useSidebarStore((s) => s.toggleSecond);
  const ToggleIcon = collapsed ? PanelLeftOpen : PanelLeftClose;
  return (
    // 바탕은 메뉴(흰색)와 구분되는 아주 옅은 파랑 #FAFBFF(2026-10-21 사용자 요청)
    <aside
      className={cn(
        "fixed inset-y-0 z-20 hidden flex-col overflow-hidden border-r bg-[#FAFBFF] transition-[left,width] xl:flex",
        mainCollapsed ? "left-[4.5rem]" : "left-64",
        collapsed ? "w-16" : "w-56",
      )}
    >
      {/* 글자 크기 고정(2026-11-19 사용자 요청): 항목 16px, 제목·묶음 이름도 같은 비율로 18·14px */}
      <div className={cn("flex h-16 items-center", collapsed ? "justify-center" : "justify-between pl-5 pr-3")}>
        {!collapsed && <p className="truncate text-[18px] font-bold">{title}</p>}
        <button
          type="button"
          onClick={toggle}
          aria-label={collapsed ? `${title} 메뉴 펼치기` : `${title} 메뉴 접기`}
          title={collapsed ? `${title} 메뉴 펼치기` : `${title} 메뉴 접기`}
          aria-expanded={!collapsed}
          className="rounded-md p-1.5 text-muted-foreground hover:bg-muted hover:text-foreground focus:outline-none focus-visible:ring-2 focus-visible:ring-ring"
        >
          <ToggleIcon className="h-5 w-5" />
        </button>
      </div>
      <nav aria-label={title} className={cn("flex-1 overflow-y-auto py-2", collapsed ? "px-2" : "px-3")}>
        {sections.map((section, index) => (
          <div
            key={section.label ?? index}
            className={cn("space-y-1", index > 0 && (collapsed ? "mt-3 border-t pt-3" : "mt-4"))}
          >
            {section.label && !collapsed && (
              <p className="truncate px-3 pb-1 text-[14px] font-medium text-muted-foreground">{section.label}</p>
            )}
            {section.items.map((item) => (
              <Link
                key={item.key}
                to={item.to}
                replace={item.replace}
                aria-current={item.active ? "page" : undefined}
                title={collapsed ? `${item.label}${item.suffix ?? ""}` : undefined}
                className={cn(
                  "relative flex items-center rounded-md py-2 text-[16px] transition-colors",
                  collapsed ? "justify-center px-0" : "gap-3 border-l-2 px-3",
                  item.active
                    ? "border-primary bg-primary/10 font-medium text-primary"
                    : "border-transparent text-muted-foreground hover:bg-muted hover:text-foreground",
                )}
              >
                <item.icon className="h-[18px] w-[18px] shrink-0" />
                <span className={collapsed ? "sr-only" : "truncate"}>
                  {item.label}
                  {item.suffix}
                </span>
                {/* 접었을 때 건수(결재 대기 등)가 있으면 아이콘 옆에 점 */}
                {collapsed && item.suffix && (
                  <span aria-hidden="true" className="absolute right-2 top-1.5 h-2 w-2 rounded-full bg-amber-500" />
                )}
              </Link>
            ))}
          </div>
        ))}
      </nav>
      {/* 오른쪽 가장자리를 눌러도 접고 편다 */}
      <SidebarEdgeToggle collapsed={collapsed} label={`${title} 메뉴`} onToggle={toggle} />
    </aside>
  );
}

/**
 * 두 번째 사이드바를 숨기는 좁은 화면(1280px 미만)에서 같은 목록을 가로 탭 모양으로 보여 준다.
 * 묶음 모양은 화면 폭으로만 정한다(2026-11-20 사용자 요청: 묶음마다 제목 자리가 달라 어긋나 보였다).
 * 640px 미만은 모든 묶음이 제목 위·탭 아래, 그 이상은 모든 묶음이 제목 왼쪽·탭 오른쪽.
 * 탭이 많으면 탭 상자 안에서 다음 줄로 넘어가고, 상자가 제목 아래로 내려가지는 않는다.
 */
export function SecondNavTabs({
  title,
  sections,
  className,
}: {
  title: string;
  sections: SecondNavSection[];
  className?: string;
}) {
  return (
    <nav aria-label={title} className={cn("space-y-2", className)}>
      {sections.map((section, index) => (
        <div key={section.label ?? index} className="flex flex-col gap-1 sm:flex-row sm:items-start sm:gap-2">
          {section.label && <span className="shrink-0 text-xs font-medium text-muted-foreground sm:w-8 sm:pt-2.5">{section.label}</span>}
          <div className="inline-flex min-w-0 max-w-full flex-wrap items-center self-start rounded-lg bg-muted p-1 text-muted-foreground">
            {section.items.map((item) => (
              <Link
                key={item.key}
                to={item.to}
                replace={item.replace}
                aria-current={item.active ? "page" : undefined}
                className={cn(
                  "inline-flex items-center justify-center whitespace-nowrap rounded-md px-4 py-1.5 text-sm font-medium transition-all",
                  item.active ? "bg-background text-foreground shadow-sm" : "hover:text-foreground",
                )}
              >
                {item.label}
                {item.suffix}
              </Link>
            ))}
          </div>
        </div>
      ))}
    </nav>
  );
}
