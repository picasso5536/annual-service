import { Award, Ban, Building2, CalendarDays, Clock, Database, FileText, Settings, Users, type LucideIcon } from "lucide-react";
import { useLocation, useSearchParams } from "react-router-dom";
import { POLICY_TABS, sectionOf } from "@/lib/pageSections";
import { SecondNavTabs, SecondSidebar, type SecondNavSection } from "@/components/SecondSidebar";

/**
 * 시스템 관리 각 탭의 아이콘과 설명(넓은 화면의 두 번째 사이드바·탭 제목). 순서·이름은 POLICY_TABS.
 * 휴가 종류·휴직 종류·포상 · 경조사 · 공가는 운영 › 관리로 옮겼다(2026-11-19 사용자 요청: 휴가 관리·휴직 관리의 탭).
 * 블랙아웃은 같은 날 관리로 옮겼다가 2026-11-27 사용자 요청으로 다시 이 "설정" 묶음의 탭이 됐다(연차 정책 다음)
 */
const POLICY_TAB_META: Record<string, { icon: LucideIcon; description: string }> = {
  policy: { icon: FileText, description: "연차 운영 정책과 부여 기준, 사용 규칙을 설정합니다." },
  blackout: { icon: Ban, description: "연차를 쓸 수 없는 기간을 정합니다." },
  positions: { icon: Award, description: "사용자 관리에서 고를 직급 목록을 관리합니다." },
  holidays: { icon: CalendarDays, description: "공휴일을 확인하고 공휴일 API 에서 받아옵니다." },
  promotion: { icon: Clock, description: "사용 기한이 다가오는데 남은 연차가 있는 직원에게 사용을 안내합니다. 직접 보내거나 자동 발송을 설정합니다." },
  automation: { icon: Settings, description: "자동으로 실행되는 작업과 상황별 자동 발송을 확인합니다." },
  backup: { icon: Database, description: "DB 백업과 복원, 자동 백업 일정을 관리합니다." },
};

export function policyTabMeta(value: string) {
  return POLICY_TAB_META[value] ?? POLICY_TAB_META.policy;
}

const POLICY_PATH = "/admin/policy";

/**
 * 시스템 관리의 "조직" 묶음(2026-11-20 사용자 요청: 운영 › 관리에서 옮김). 메뉴 "시스템 관리"와 같이 인사관리자·시스템 관리자만
 * 보므로 따로 역할을 거르지 않는다
 */
const ORG_ITEMS: { key: string; label: string; icon: LucideIcon; to: string }[] = [
  { key: "employees", label: "사용자 관리", icon: Users, to: "/admin/employees" },
  { key: "departments", label: "부서 관리", icon: Building2, to: "/admin/departments" },
];

const SYSTEM_PATHS = [POLICY_PATH, ...ORG_ITEMS.map((i) => i.to)];

/** 지금 주소가 시스템 관리에 든 화면인지(메뉴의 "시스템 관리"를 선택된 것으로 칠하고 두 번째 사이드바를 여는 기준) */
export function isSystemNavPath(pathname: string): boolean {
  return SYSTEM_PATHS.some((p) => pathname === p || pathname.startsWith(`${p}/`));
}

/** 탭 주소: 연차 정책(기본 탭)은 ?tab= 없이 */
function tabHref(value: string) {
  return value === "policy" ? POLICY_PATH : `${POLICY_PATH}?tab=${value}`;
}

/** 조직 묶음에 두는 설정 탭: 직급은 부서 관리 아래(2026-11-20 사용자 요청). 주소는 그대로 /admin/policy?tab=positions */
const ORG_TABS = ["positions"];

/** 시스템 관리의 항목: "조직"(사용자·부서 관리, 직급) 다음 "설정"(예전 시스템 설정의 나머지 탭), 그리고 지금 고른 항목 */
export function useSystemNav() {
  const { pathname } = useLocation();
  const [params] = useSearchParams();
  const onPolicy = pathname === POLICY_PATH;
  const currentTab = onPolicy ? sectionOf(POLICY_TABS, params.get("tab")).value : null;
  const tabItem = (t: (typeof POLICY_TABS)[number]) => ({
    key: t.value,
    to: tabHref(t.value),
    label: t.label,
    icon: policyTabMeta(t.value).icon,
    active: t.value === currentTab,
    // 설정 화면 안에서 탭만 옮길 때는 예전 탭처럼 방문 기록을 쌓지 않는다
    replace: onPolicy,
  });
  const sections: SecondNavSection[] = [
    {
      label: "조직",
      items: [
        ...ORG_ITEMS.map((i) => ({ ...i, active: pathname === i.to || pathname.startsWith(`${i.to}/`) })),
        ...POLICY_TABS.filter((t) => ORG_TABS.includes(t.value)).map(tabItem),
      ],
    },
    { label: "설정", items: POLICY_TABS.filter((t) => !ORG_TABS.includes(t.value)).map(tabItem) },
  ];
  const current = sections.flatMap((s) => s.items).find((i) => i.active) ?? null;
  return { sections, current };
}

/**
 * 시스템 관리의 두 번째 사이드바(1280px 이상, 메뉴 바로 오른쪽). 그보다 좁으면 화면 위 가로 탭(SystemNavTabs)을 쓴다
 * (2026-10-21 사용자 요청). 모양은 운영 › 관리와 같은 SecondSidebar.
 */
export function PolicySideNav() {
  const { sections } = useSystemNav();
  return <SecondSidebar title="시스템 관리" sections={sections} />;
}

/** 좁은 화면(1280px 미만): 같은 항목을 화면 위 가로 탭으로 */
export function SystemNavTabs({ className }: { className?: string }) {
  const { sections } = useSystemNav();
  return <SecondNavTabs title="시스템 관리" sections={sections} className={className} />;
}
