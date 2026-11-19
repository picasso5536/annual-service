import { useLocation, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import {
  Award,
  Ban,
  Building2,
  CalendarSearch,
  CirclePause,
  ClipboardList,
  Gift,
  Inbox,
  ScrollText,
  Tag,
  UserMinus,
  Users,
  type LucideIcon,
} from "lucide-react";
import { useAuthStore } from "@/store/auth";
import { leaveApi } from "@/api/leave";
import { awardApi } from "@/api/awards";
import { PENDING_ABSENCES_KEY, absenceApi } from "@/api/absences";
import { MANAGED_SETTINGS, approvalSectionOf, approvalTabs } from "@/lib/pageSections";
import { roleIncludes } from "@/types";
import {
  SecondNavTabs,
  SecondSidebar,
  type SecondNavItem,
  type SecondNavSection,
} from "@/components/SecondSidebar";

/**
 * 운영 › 관리(2026-11-19 사용자 결정): 메뉴에는 "관리" 하나만 두고, 누르면 두 번째 사이드바(좁은 화면은 가로 탭)에
 * "결재"(예전 결재함의 탭들)와 "관리"(사용자·부서·포상·휴직 관리, 그리고 시스템 설정에서 옮긴 휴가 종류·휴직 종류·
 * 포상 · 경조사 · 공가·블랙아웃)를 묶어 보여 준다.
 * 주소는 예전 그대로다(/approvals?tab=…, /admin/employees …): 알림·메일이 이 주소로 연결한다. 시스템 설정에서 옮긴 네 화면은
 * 새 주소(/admin/leave-types …)이고, 예전 주소(/admin/policy?tab=types …)는 새 주소로 바뀐다(PolicyPage).
 */

const APPROVALS_PATH = "/approvals";

/** 결재 묶음 아이콘. 이름·순서·역할 거르기는 결재 탭 정의(APPROVAL_TABS, approvalTabs)를 그대로 따른다 */
const APPROVAL_ICONS: Record<string, LucideIcon> = {
  pending: Inbox,
  award: Award,
  list: CalendarSearch,
  "absence-list": ClipboardList,
};

/** 관리 묶음: 모두 인사관리자·시스템 관리자만(예전 메뉴와 같은 권한) */
const MANAGE_ITEMS: { key: string; label: string; icon: LucideIcon; to: string }[] = [
  { key: "employees", label: "사용자 관리", icon: Users, to: "/admin/employees" },
  { key: "departments", label: "부서 관리", icon: Building2, to: "/admin/departments" },
  // 일반 포상 지급·회수는 인사관리자·시스템 관리자만(2026-10-23 사용자 결정). 포상 신청 결재는 결재 › 포상 결재
  { key: "awards", label: "포상 관리", icon: Gift, to: "/admin/awards" },
  // 휴직 기록 찾기·직접 등록·기간 변경·취소(2026-11-17 결정 4·5). 휴직 신청 결재는 결재 › 휴직 목록(여기서도 된다)
  { key: "absences", label: "휴직 관리", icon: CirclePause, to: "/admin/absences" },
  // 시스템 설정의 탭이던 네 화면(2026-11-19 사용자 요청: 관리 묶음으로, 휴직 관리 다음에 이 순서로)
  { key: "leave-types", ...MANAGED_SETTINGS.types, icon: Tag },
  { key: "absence-types", ...MANAGED_SETTINGS.absence, icon: UserMinus },
  { key: "leave-rules", ...MANAGED_SETTINGS.rules, icon: ScrollText },
  { key: "blackouts", ...MANAGED_SETTINGS.blackout, icon: Ban },
];

const ADMIN_PATHS = [APPROVALS_PATH, ...MANAGE_ITEMS.map((i) => i.to)];

/** 지금 주소가 운영 › 관리에 든 화면인지(메뉴의 "관리"를 선택된 것으로 칠하는 기준) */
export function isAdminNavPath(pathname: string): boolean {
  return ADMIN_PATHS.some((p) => pathname === p || pathname.startsWith(`${p}/`));
}

function approvalHref(tab: string): string {
  return tab === "pending" ? APPROVALS_PATH : `${APPROVALS_PATH}?tab=${tab}`;
}

/**
 * 내 역할에 보이는 관리 항목과 지금 고른 항목. 결재는 팀장 이상(포상 결재는 인사관리자 이상), 관리는 인사관리자 이상.
 * 보이는 항목이 하나도 없으면(사원) sections 가 비고 landing 이 null 이라 메뉴의 "관리"를 숨긴다.
 * 건수는 붙이지 않는다(usePendingCounts): 비밀번호를 바꾸기 전 화면에서도 부르는 훅이라 서버를 부르지 않는다.
 */
export function useAdminNav(): { sections: SecondNavSection[]; landing: string | null; current: SecondNavItem | null } {
  const { pathname } = useLocation();
  const [params] = useSearchParams();
  const user = useAuthStore((s) => s.user);
  const approver = !!user && roleIncludes(user.role, "TEAM_LEAD");
  const manager = !!user && roleIncludes(user.role, "HR_ADMIN");

  const onApprovals = pathname === APPROVALS_PATH;
  // 팀장이 ?tab=award 로 와도 결재 화면은 결재 대기를 보여 주므로, 같은 기준(approvalSectionOf)으로 고른 항목을 정한다
  const tabs = approver ? approvalTabs(manager) : [];
  const currentTab = onApprovals && tabs.length > 0 ? approvalSectionOf(tabs, params.get("tab")).value : null;
  const approvalItems: SecondNavItem[] = tabs.map((t) => ({
    key: `approvals:${t.value}`,
    to: approvalHref(t.value),
    label: t.label,
    icon: APPROVAL_ICONS[t.value] ?? Inbox,
    active: currentTab === t.value,
    // 결재 화면 안에서 탭만 옮길 때는 예전 탭처럼 방문 기록을 쌓지 않는다
    replace: onApprovals,
  }));
  const manageItems: SecondNavItem[] = manager
    ? MANAGE_ITEMS.map((i) => ({ ...i, active: pathname === i.to || pathname.startsWith(`${i.to}/`) }))
    : [];

  const sections = [
    { label: "결재", items: approvalItems },
    { label: "관리", items: manageItems },
  ].filter((s) => s.items.length > 0);
  const all = sections.flatMap((s) => s.items);
  // "관리"를 누르면 결재 대기(있는 역할), 없으면 보이는 첫 항목
  const landing = all[0]?.to ?? null;
  const current = all.find((i) => i.active) ?? null;
  return { sections, landing, current };
}

/**
 * 결재할 건수. 휴가 신청·취소 요청(휴가 결재), 휴직 신청(휴직 목록), 포상 신청(포상 결재, 인사관리자·시스템 관리자만).
 * 결재 화면이 쓰던 것과 같은 데이터(같은 쿼리 키)라 결재하면 함께 바뀐다.
 */
export function usePendingCounts(): { pending: number; award: number; absence: number; total: number } {
  const user = useAuthStore((s) => s.user);
  const approver = !!user && roleIncludes(user.role, "TEAM_LEAD");
  const manager = !!user && roleIncludes(user.role, "HR_ADMIN");
  const { data: leaves } = useQuery({ queryKey: ["pendingApprovals"], queryFn: leaveApi.pending, enabled: approver });
  const { data: awards } = useQuery({
    queryKey: ["awards", "list", "PENDING"],
    queryFn: () => awardApi.list(["PENDING"]),
    enabled: manager,
  });
  const { data: absences } = useQuery({ queryKey: PENDING_ABSENCES_KEY, queryFn: absenceApi.pending, enabled: approver });
  const pending = leaves?.length ?? 0;
  const award = manager ? (awards?.length ?? 0) : 0;
  const absence = absences?.length ?? 0;
  return { pending, award, absence, total: pending + award + absence };
}

/** 결재 항목 이름 뒤에 건수 " (N)"(예전 결재함 탭과 같은 모양, 0이면 붙이지 않는다) */
function withCounts(sections: SecondNavSection[], counts: ReturnType<typeof usePendingCounts>): SecondNavSection[] {
  const countOf: Record<string, number> = {
    "approvals:pending": counts.pending,
    "approvals:award": counts.award,
    // 휴직 결재는 휴직 목록에서 한다(2026-11-19 사용자 결정)
    "approvals:absence-list": counts.absence,
  };
  return sections.map((s) => ({
    ...s,
    items: s.items.map((i) => (countOf[i.key] > 0 ? { ...i, suffix: ` (${countOf[i.key]})` } : i)),
  }));
}

/** 넓은 화면(1280px 이상)의 두 번째 사이드바 */
export function AdminSideNav() {
  const { sections } = useAdminNav();
  const counts = usePendingCounts();
  return <SecondSidebar title="관리" sections={withCounts(sections, counts)} />;
}

/** 좁은 화면(1280px 미만): 같은 항목을 화면 위 가로 탭으로 */
export function AdminNavTabs({ className }: { className?: string }) {
  const { sections } = useAdminNav();
  const counts = usePendingCounts();
  return <SecondNavTabs title="관리" sections={withCounts(sections, counts)} className={className} />;
}
