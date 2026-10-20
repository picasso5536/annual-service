import { useSearchParams } from "react-router-dom";
import { TEAM_TABS, sectionOf } from "@/lib/pageSections";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import TeamMembersTab from "@/features/team/TeamMembersTab";
import TeamSettingsTab from "@/features/team/TeamSettingsTab";

/** 팀(팀장·인사관리자·시스템 관리자): 맡은 부서의 팀원 현황과 자동 승인 설정. */
export default function TeamPage() {
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(TEAM_TABS, params.get("tab")).value;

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
