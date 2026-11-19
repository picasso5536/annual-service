import { useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarPlus } from "lucide-react";
import { leaveApi } from "@/api/leave";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { invalidateLeaveData } from "@/lib/invalidate";
import { leaveManageTabs } from "@/lib/pageSections";
import { usePageTabs } from "@/lib/usePageTabs";
import { useAuthStore } from "@/store/auth";
import { DecisionDialog, type DecisionTarget } from "@/features/leave/ApprovalsPage";
import LeaveListTab from "@/features/leave/LeaveListTab";
import LeaveRegisterDialog from "@/features/leave/LeaveRegisterDialog";
import { BlackoutTab, LeaveTypeTab, RulesTab } from "./PolicyPage";

/**
 * 운영 › 관리의 설정 화면. 예전엔 시스템 설정의 탭이었고, 2026-11-19 사용자 요청으로 관리 두 번째 사이드바 "관리" 묶음의 화면이 됐다.
 * 같은 날 후속 요청으로 휴가 종류·포상 · 경조사 · 공가는 "휴가 관리" 한 화면의 탭(결재에 있던 휴가 목록도 함께)이 됐고,
 * 휴직 종류는 휴직 관리(AbsencesPage)의 탭이 됐다. 블랙아웃은 따로 둔다.
 * 내용은 시스템 설정 탭이던 컴포넌트를 그대로 쓴다. 예전 주소(/admin/policy?tab=types 등)는 PolicyPage 가, /admin/leave-types 등은 App 이 바꾼다.
 */

/** 휴가 관리 탭마다 제목 아래 설명(휴가 종류·포상 · 경조사 · 공가는 예전 시스템 설정 탭 제목의 설명과 같다) */
function leaveTabDescription(tab: string, manager: boolean): string {
  if (tab === "types") return "휴가 종류의 단위·차감 방식·색을 관리합니다.";
  if (tab === "rules") return "장기근속 포상, 일반 포상 항목, 경조사·공가 규정을 관리합니다.";
  return manager
    ? "전 직원의 휴가를 상태·기간·부서로 찾습니다. 승인된 휴가는 여기서 강제 취소할 수 있습니다."
    : "맡은 팀 직원의 휴가를 상태·기간으로 찾습니다.";
}

/**
 * 관리 › 휴가 관리(/admin/leaves?tab=, 2026-11-19 사용자 요청). 탭은 촉진 · 미사용의 수동 발송 / 자동 설정과 같은 모양:
 * 휴가 종류(기본)·포상 · 경조사 · 공가는 인사관리자·시스템 관리자만, 휴가 목록(예전 결재 › 휴가 목록)은 팀장도 본다
 * (맡은 팀 범위는 서버가 정한다). 팀장에게는 휴가 목록 하나뿐이라 탭 줄을 숨긴다.
 */
export function LeavesPage() {
  const manager = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  const tabs = leaveManageTabs(manager);
  const { tab, changeTab, visited } = usePageTabs(tabs);
  /** 넓은 화면 제목 줄 오른쪽 자리: 휴가 종류 탭에서 "휴가 종류 추가"를 여기에 띄운다(2026-10-21 사용자 요청, 시스템 설정 탭 때와 같음) */
  const [headerActions, setHeaderActions] = useState<HTMLDivElement | null>(null);
  const [registering, setRegistering] = useState(false);
  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">휴가 관리</h1>
          <p className="text-sm text-muted-foreground">{leaveTabDescription(tab, manager)}</p>
        </div>
        {/* 자리는 휴가 종류 탭을 볼 때만 둔다(다른 탭으로 옮기면 버튼도 사라진다). 좁은 화면(1280px 미만)은 표 위 오른쪽(LeaveTypeTab) */}
        {tab === "types" && <div ref={setHeaderActions} className="hidden shrink-0 xl:block" />}
        {/* 휴가 목록에서는 예전 결재 › 휴가 목록 때처럼 휴가 직접 등록(인사관리자·시스템 관리자) */}
        {tab === "list" && manager && (
          <Button onClick={() => setRegistering(true)}>
            <CalendarPlus className="h-4 w-4" /> 휴가 직접 등록
          </Button>
        )}
      </div>
      <Tabs value={tab} onValueChange={changeTab}>
        {tabs.length > 1 && (
          <TabsList>
            {tabs.map((t) => (
              <TabsTrigger key={t.value} value={t.value}>
                {t.label}
              </TabsTrigger>
            ))}
          </TabsList>
        )}
        {manager && visited.has("types") && (
          <TabsContent value="types" forceMount className="data-[state=inactive]:hidden">
            <LeaveTypeTab headerActions={headerActions} />
          </TabsContent>
        )}
        {manager && visited.has("rules") && (
          <TabsContent value="rules" forceMount className="data-[state=inactive]:hidden">
            <RulesTab />
          </TabsContent>
        )}
        {visited.has("list") && (
          <TabsContent value="list" forceMount className="data-[state=inactive]:hidden">
            <LeaveListPanel active={tab === "list"} />
          </TabsContent>
        )}
      </Tabs>
      {registering && <LeaveRegisterDialog onClose={() => setRegistering(false)} />}
    </div>
  );
}

/**
 * 휴가 목록 탭. 취소 대기 줄 중 내가 결재할 수 있는 것(결재 대기 목록에 있는 것)은 "취소 승인"으로 휴가 결재와 같은 결재 창을 연다
 * (2026-11-10 사용자 요청, 결재 › 휴가 목록이던 때와 같음).
 */
function LeaveListPanel({ active }: { active: boolean }) {
  const qc = useQueryClient();
  const { data: pending = [] } = useQuery({ queryKey: ["pendingApprovals"], queryFn: leaveApi.pending });
  const cancelApprovable = new Map(pending.filter((r) => r.status === "CANCEL_REQUESTED").map((r) => [r.id, r]));
  const [deciding, setDeciding] = useState<DecisionTarget | null>(null);
  return (
    <>
      <LeaveListTab
        active={active}
        cancelApprovable={cancelApprovable}
        onApproveCancel={(req) => setDeciding({ req, step: "review" })}
      />
      {deciding && (
        <DecisionDialog
          key={deciding.req.id}
          target={deciding}
          onStep={(step) => setDeciding({ ...deciding, step })}
          onClose={() => setDeciding(null)}
          onDone={() => {
            setDeciding(null);
            invalidateLeaveData(qc);
          }}
        />
      )}
    </>
  );
}

/** 관리 › 블랙아웃(/admin/blackouts). 금지 기간 표 아래에 겹치는 기존 휴가 처리 방식 카드가 있다(BlackoutTab 안) */
export function BlackoutsPage() {
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold">블랙아웃</h1>
        <p className="text-sm text-muted-foreground">연차를 쓸 수 없는 기간을 정합니다.</p>
      </div>
      <BlackoutTab />
    </div>
  );
}
