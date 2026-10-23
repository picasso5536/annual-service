import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { REPORT_TABS, sectionOf } from "@/lib/pageSections";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import CompanyStatusTab from "./CompanyStatusTab";
import { useQuery } from "@tanstack/react-query";
import { Download, FileSpreadsheet, Info } from "lucide-react";
import { reportApi } from "@/api/dashboard";
import { downloadFile } from "@/lib/download";
import { isValidYear } from "@/lib/dateFormat";
import { scopedTree } from "@/lib/departmentTree";
import { departmentApi } from "@/api/departments";
import { employeeApi } from "@/api/employees";
import DepartmentPersonPicker, { applyDepartmentChange, type PickerPerson } from "@/components/DepartmentPersonPicker";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { useToast } from "@/components/ui/toast";

/** 내려받는 파일 이름의 날짜: 오늘 2026_10_07 */
function todayForFileName(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}_${pad(d.getMonth() + 1)}_${pad(d.getDate())}`;
}

/** 직원 목록은 한 번에 받아 화면에서 검색한다(리포트 대상 고르기용, 퇴사자 포함). */
const ALL_EMPLOYEES = 1000;

export default function ReportsPage() {
  const { toast } = useToast();
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(REPORT_TABS, params.get("tab")).value;
  // 칸을 비우고 다시 쓸 수 있게 글자로 두고, 쓸 수 있는 연도일 때만 내려받는다(빈 칸이 0년이 되지 않게)
  const [yearText, setYearText] = useState(String(new Date().getFullYear()));
  const year = Number(yearText);
  const yearValid = isValidYear(yearText);
  const [loading, setLoading] = useState(false);
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [employeeIds, setEmployeeIds] = useState<Set<number>>(new Set());

  // 팀장은 맡은 팀(하위 포함)만 본다(2026-10-23). 범위는 서버가 정하고 강제하며, 화면은 트리를 줄이고 안내만 한다.
  // 사용자 목록은 서버가 팀장에게 맡은 팀 사람만 돌려준다
  const { data: scope } = useQuery({ queryKey: ["reports", "scope"], queryFn: reportApi.scope });
  const limited = scope != null && !scope.all;
  const { data: fullTree = [] } = useQuery({ queryKey: ["departments", "tree"], queryFn: departmentApi.tree });
  const tree = useMemo(
    () => (limited ? scopedTree(fullTree, new Set(scope.departmentIds)) : fullTree),
    [fullTree, limited, scope],
  );
  const { data: employeePage } = useQuery({
    queryKey: ["employees", "report-picker"],
    queryFn: () => employeeApi.search({ size: ALL_EMPLOYEES }),
  });
  // 리포트는 관리 전용 계정을 빼고 출력하므로 고르는 목록에서도 뺀다
  const employees = useMemo<PickerPerson[]>(
    () =>
      (employeePage?.content ?? [])
        .filter((e) => !e.systemAccount)
        .map((e) => ({
          id: e.id,
          name: e.name,
          departmentId: e.departmentId,
          departmentIds: e.departmentIds,
          departmentName: e.departmentName,
          position: e.position,
          badge: e.status === "RESIGNED" ? "퇴사" : undefined,
        })),
    [employeePage],
  );

  const toggleEmployee = (id: number) => {
    setEmployeeIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  /**
   * 부서 체크가 바뀌면 그 부서(하위 부서는 트리가 함께 체크·해제한다) 사람들을 사용자 목록에서도 함께 체크·해제한다.
   * 그 뒤 사용자를 하나씩 체크·해제할 수 있다.
   */
  const changeDepartments = (next: Set<number>) => {
    setEmployeeIds((prev) => applyDepartmentChange(departmentIds, next, employees, prev));
    setDepartmentIds(next);
  };

  // 부서 체크는 사람을 고르는 도구라, 출력 대상은 체크된 사용자다.
  // (서버는 "고른 부서 소속 또는 고른 사용자"를 출력하므로 부서도 보내면, 따로 해제한 사람이 다시 들어간다)
  const nothingChosen = departmentIds.size === 0 && employeeIds.size === 0;
  // 부서는 골랐는데 체크된 사람이 없으면(빈 부서이거나 모두 해제) 막는다. 빈 목록을 보내면 전체가 출력된다
  const emptyDepartments = departmentIds.size > 0 && employeeIds.size === 0;

  const download = async () => {
    setLoading(true);
    try {
      const url = reportApi.usageExportUrl(year, [], [...employeeIds]);
      await downloadFile(url, `연차현황표_${todayForFileName()}.xlsx`, "리포트를 내려받지 못했습니다.");
    } catch (e) {
      toast({ title: (e as Error).message, variant: "destructive" });
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="space-y-6">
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

      {/* 탭은 주소(?tab=status)와 맞춘다: 상단 위치 표시가 지금 탭을 보여 준다. 기본은 연차현황표 */}
      <Tabs value={tab} onValueChange={(v) => setParams(v === REPORT_TABS[0].value ? {} : { tab: v }, { replace: true })}>
        <TabsList>
          {REPORT_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="status">
          <CompanyStatusTab limited={limited} />
        </TabsContent>
        {/* 엑셀 탭은 다른 탭에 다녀와도 고른 부서·사용자가 남게 숨기기만 한다 */}
        <TabsContent value="excel" forceMount className="data-[state=inactive]:hidden">
          <Card className="max-w-5xl">
            <CardHeader>
              <CardTitle className="flex items-center gap-2 text-base">
                <FileSpreadsheet className="h-5 w-5 text-primary" /> 연차현황표
              </CardTitle>
              <CardDescription>
                선택한 연도의 연차현황표(부서별 직원, 부여·사용·남은 연차, 사용한 날짜)를 엑셀로 출력합니다. 부서나
                사용자를 고르면 그 대상만, 아무것도 고르지 않으면 {limited ? "맡은 팀 전체" : "전체"}를 출력합니다.
              </CardDescription>
            </CardHeader>
            <CardContent className="space-y-5">
              <div className="space-y-2">
                <Label htmlFor="report-year">연도</Label>
                <Input
                  id="report-year"
                  type="number"
                  value={yearText}
                  onChange={(e) => setYearText(e.target.value)}
                  aria-invalid={!yearValid}
                  className="max-w-[140px]"
                />
              </div>

              <DepartmentPersonPicker
                tree={tree}
                departmentIds={departmentIds}
                onDepartmentsChange={changeDepartments}
                people={employees}
                selected={employeeIds}
                onTogglePerson={toggleEmployee}
                onClearPeople={() => setEmployeeIds(new Set())}
                departmentNote="상위 부서를 체크하면 하위 부서도 함께 체크됩니다. 하위 부서는 따로 해제할 수 있습니다. 체크한 부서의 사용자는 오른쪽 목록에서 함께 체크됩니다."
              />

              <div className="flex flex-wrap items-center gap-3">
                <Button onClick={download} disabled={loading || emptyDepartments || !yearValid}>
                  <Download className="h-4 w-4" /> 엑셀 다운로드
                </Button>
                <span className="text-sm text-muted-foreground">
                  {nothingChosen
                    ? limited
                      ? "맡은 팀 직원 전체를 출력합니다."
                      : "전체 직원을 출력합니다."
                    : emptyDepartments
                      ? "출력할 사용자가 없습니다. 사용자를 체크해 주세요."
                      : `사용자 ${employeeIds.size}명을 출력합니다.`}
                </span>
              </div>
            </CardContent>
          </Card>
        </TabsContent>
      </Tabs>
    </div>
  );
}
