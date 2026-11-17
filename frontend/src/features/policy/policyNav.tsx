import { Award, Ban, CalendarDays, Clock, Database, FileText, Gift, Settings, Tag, UserMinus, type LucideIcon } from "lucide-react";
import { Link, useSearchParams } from "react-router-dom";
import { POLICY_TABS, sectionOf } from "@/lib/pageSections";
import { cn } from "@/lib/utils";

/** 시스템 설정 각 탭의 아이콘과 설명(넓은 화면의 두 번째 사이드바·탭 제목). 순서·이름은 POLICY_TABS */
const POLICY_TAB_META: Record<string, { icon: LucideIcon; description: string }> = {
  policy: { icon: FileText, description: "연차 운영 정책과 부여 기준, 사용 규칙을 설정합니다." },
  types: { icon: Tag, description: "휴가 종류의 단위·차감 방식·색을 관리합니다." },
  absence: { icon: UserMinus, description: "휴직 종류의 구분·연차 계산·최대 기간·사유 필수를 관리합니다." },
  positions: { icon: Award, description: "사용자 관리에서 고를 직급 목록을 관리합니다." },
  rules: { icon: Gift, description: "장기근속 포상, 일반 포상 항목, 경조사·공가 규정을 관리합니다." },
  blackout: { icon: Ban, description: "연차를 쓸 수 없는 기간을 정합니다." },
  holidays: { icon: CalendarDays, description: "공휴일을 확인하고 공휴일 API 에서 받아옵니다." },
  promotion: { icon: Clock, description: "사용 기한이 다가오는데 남은 연차가 있는 직원에게 사용을 안내합니다. 직접 보내거나 자동 발송을 설정합니다." },
  automation: { icon: Settings, description: "자동으로 실행되는 작업과 상황별 자동 발송을 확인합니다." },
  backup: { icon: Database, description: "DB 백업과 복원, 자동 백업 일정을 관리합니다." },
};

export function policyTabMeta(value: string) {
  return POLICY_TAB_META[value] ?? POLICY_TAB_META.policy;
}

/** 탭 주소: 연차 정책(기본 탭)은 ?tab= 없이 */
function tabHref(value: string) {
  return value === "policy" ? "/admin/policy" : `/admin/policy?tab=${value}`;
}

/**
 * 시스템 설정의 두 번째 사이드바(1280px 이상, 메뉴 바로 오른쪽). 그보다 좁으면 화면 안의 가로 탭을 쓴다:
 * 노트북 폭(1024px)에서 두 사이드바를 함께 두면 표가 너무 좁아진다
 * (2026-10-21 사용자 요청: 이중 사이드바는 이 화면만).
 */
export function PolicySideNav() {
  const [params] = useSearchParams();
  const current = sectionOf(POLICY_TABS, params.get("tab")).value;
  return (
    // 바탕은 메뉴(흰색)와 구분되는 아주 옅은 파랑 #FAFBFF(2026-10-21 사용자 요청)
    <aside className="fixed inset-y-0 left-64 z-20 hidden w-56 flex-col border-r bg-[#FAFBFF] xl:flex">
      <div className="flex h-16 items-center px-5">
        <p className="text-base font-bold">시스템 설정</p>
      </div>
      <nav aria-label="시스템 설정" className="flex-1 space-y-1 overflow-y-auto px-3 py-2">
        {POLICY_TABS.map((t) => {
          const Icon = policyTabMeta(t.value).icon;
          const active = t.value === current;
          return (
            <Link
              key={t.value}
              to={tabHref(t.value)}
              replace
              aria-current={active ? "page" : undefined}
              className={cn(
                "flex items-center gap-3 rounded-md border-l-2 px-3 py-2 text-sm transition-colors",
                active
                  ? "border-primary bg-primary/10 font-medium text-primary"
                  : "border-transparent text-muted-foreground hover:bg-muted hover:text-foreground",
              )}
            >
              <Icon className="h-4 w-4 shrink-0" />
              {t.label}
            </Link>
          );
        })}
      </nav>
    </aside>
  );
}
