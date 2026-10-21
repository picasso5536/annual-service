import { Navigate, useSearchParams } from "react-router-dom";
import { TEAM_TABS, sectionOf } from "@/lib/pageSections";
import { useAuthStore } from "@/store/auth";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import TeamMembersTab from "@/features/team/TeamMembersTab";
import TeamSettingsTab from "@/features/team/TeamSettingsTab";

/**
 * 팀. 팀장·인사관리자·시스템 관리자: 맡은 부서의 팀원 현황과 자동 승인 설정.
 * 사원: 같은 부서 동료 현황만(이름·부서·직위, 오늘·이번 주 휴가, 2026-10-21 사용자 요청).
 */
export default function TeamPage() {
  const [params, setParams] = useSearchParams();
  const isLead = useAuthStore((s) => s.hasAnyRole("TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"));
  const tab = sectionOf(TEAM_TABS, params.get("tab")).value;

  if (!isLead) {
    // 설정 탭 주소(?tab=settings)로 들어와도 동료 현황으로: 상단 위치 표시가 "설정"을 보이지 않게
    if (params.get("tab")) return <Navigate to="/team" replace />;
    return (
      <div className="space-y-6">
        <div>
          <h1 className="text-2xl font-bold">팀</h1>
          <p className="text-sm text-muted-foreground">같은 부서 동료의 오늘·이번 주 휴가를 봅니다.</p>
        </div>
        <TeamMembersTab colleagues />
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold">팀</h1>
        <p className="text-sm text-muted-foreground">
          맡은 부서의 팀원 현황을 보고, 휴가 결재를 자동으로 처리할지 정합니다.
        </p>
      </div>
      {/* 탭은 주소(?tab=settings)와 맞춘다: 상단 위치 표시가 지금 탭을 보여 준다 */}
      <Tabs value={tab} onValueChange={(v) => setParams(v === "members" ? {} : { tab: v }, { replace: true })}>
        <TabsList>
          {TEAM_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="members">
          <TeamMembersTab />
        </TabsContent>
        <TabsContent value="settings">
          <TeamSettingsTab />
        </TabsContent>
      </Tabs>
    </div>
  );
}
