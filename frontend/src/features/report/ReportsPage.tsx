import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Info } from "lucide-react";
import { reportApi, type ReportRange } from "@/api/dashboard";
import { REPORT_TABS, reportTabs, sectionOf } from "@/lib/pageSections";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import CompanyStatusTab from "./CompanyStatusTab";
import ReportRangePicker, { thisYearRange } from "./ReportRangePicker";
import UsageExportTab from "./UsageExportTab";

export default function ReportsPage() {
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(REPORT_TABS, params.get("tab")).value;
  // 팀장은 맡은 팀(하위 포함)만 본다(2026-10-23). 범위는 서버가 정하고 강제하며, 화면은 트리를 줄이고 안내만 한다.
  // 사용자 목록은 서버가 팀장에게 맡은 팀 사람만 돌려준다
  const { data: scope } = useQuery({ queryKey: ["reports", "scope"], queryFn: reportApi.scope });
  const limited = scope != null && !scope.all;
  // 회사(팀) 현황 그래프 기간(기본 올해). 탭을 오가도 남는다
  const [range, setRange] = useState<ReportRange>(() => thisYearRange());

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">리포트</h1>
          <p className="text-sm text-muted-foreground">
            {limited ? "맡은 팀의" : "회사"} 연차 사용 현황을 보고, 연차현황표를 엑셀로 내려받습니다.
          </p>
          {limited && (
            <p className="mt-2 flex items-center gap-1.5 text-sm text-primary">
              <Info className="h-4 w-4" /> 맡은 팀(하위 부서 포함)만 보입니다.
            </p>
          )}
        </div>
        {tab === "status" && <ReportRangePicker value={range} onChange={setRange} />}
      </div>

      {/* 탭은 주소(?tab=status)와 맞춘다: 상단 위치 표시가 지금 탭을 보여 준다. 기본은 연차현황표 */}
      <Tabs value={tab} onValueChange={(v) => setParams(v === REPORT_TABS[0].value ? {} : { tab: v }, { replace: true })}>
        <TabsList>
          {reportTabs(limited).map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="status">
          <CompanyStatusTab limited={limited} range={range} />
        </TabsContent>
        {/* 엑셀 탭은 다른 탭에 다녀와도 고른 부서·사용자가 남게 숨기기만 한다 */}
        <TabsContent value="excel" forceMount className="data-[state=inactive]:hidden">
          <UsageExportTab limited={limited} scopeDepartmentIds={scope?.departmentIds ?? []} />
        </TabsContent>
      </Tabs>
    </div>
  );
}
