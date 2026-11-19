import { Link } from "react-router-dom";
import type { LucideIcon } from "lucide-react";
import { cn } from "@/lib/utils";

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

/** 두 번째 사이드바가 있을 때 본문 왼쪽 여백: 메뉴(16rem) + 두 번째 사이드바(14rem) */
export const SECOND_SIDEBAR_MAIN_PADDING = "xl:pl-[30rem]";

/**
 * 메뉴 바로 오른쪽의 두 번째 사이드바(1280px 이상). 그보다 좁으면 화면 안의 가로 탭(시스템 설정은 화면의 탭,
 * 운영 › 관리는 SecondNavTabs)을 쓴다: 노트북 폭(1024px)에서 두 사이드바를 함께 두면 표가 너무 좁아진다
 * (2026-10-21 사용자 요청). 시스템 설정과 운영 › 관리(2026-11-19 사용자 결정)가 함께 쓴다.
 */
export function SecondSidebar({ title, sections }: { title: string; sections: SecondNavSection[] }) {
  return (
    // 바탕은 메뉴(흰색)와 구분되는 아주 옅은 파랑 #FAFBFF(2026-10-21 사용자 요청)
    <aside className="fixed inset-y-0 left-64 z-20 hidden w-56 flex-col border-r bg-[#FAFBFF] xl:flex">
      {/* 글자 크기 고정(2026-11-19 사용자 요청): 항목 16px, 제목·묶음 이름도 같은 비율로(14→16 이라 18·14px) */}
      <div className="flex h-16 items-center px-5">
        <p className="text-[18px] font-bold">{title}</p>
      </div>
      <nav aria-label={title} className="flex-1 overflow-y-auto px-3 py-2">
        {sections.map((section, index) => (
          <div key={section.label ?? index} className={cn("space-y-1", index > 0 && "mt-4")}>
            {section.label && <p className="px-3 pb-1 text-[14px] font-medium text-muted-foreground">{section.label}</p>}
            {section.items.map((item) => (
              <Link
                key={item.key}
                to={item.to}
                replace={item.replace}
                aria-current={item.active ? "page" : undefined}
                className={cn(
                  "flex items-center gap-3 rounded-md border-l-2 px-3 py-2 text-[16px] transition-colors",
                  item.active
                    ? "border-primary bg-primary/10 font-medium text-primary"
                    : "border-transparent text-muted-foreground hover:bg-muted hover:text-foreground",
                )}
              >
                <item.icon className="h-[18px] w-[18px] shrink-0" />
                <span className="truncate">
                  {item.label}
                  {item.suffix}
                </span>
              </Link>
            ))}
          </div>
        ))}
      </nav>
    </aside>
  );
}

/**
 * 두 번째 사이드바를 숨기는 좁은 화면(1280px 미만)에서 같은 목록을 가로 탭 모양으로 보여 준다.
 * 묶음마다 한 줄(제목 + 탭), 좁으면 탭이 아랫줄로 꺾인다(시스템 설정의 가로 탭과 같은 모양).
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
        <div key={section.label ?? index} className="flex flex-wrap items-center gap-2">
          {section.label && <span className="w-8 shrink-0 text-xs font-medium text-muted-foreground">{section.label}</span>}
          <div className="inline-flex flex-wrap items-center rounded-lg bg-muted p-1 text-muted-foreground">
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
