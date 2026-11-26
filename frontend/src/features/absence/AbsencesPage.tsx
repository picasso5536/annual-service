import { useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CirclePause, Loader2, Search, X } from "lucide-react";
import { absenceApi } from "@/api/absences";
import { absenceTypeApi } from "@/api/absenceTypes";
import { extractErrorMessage } from "@/api/client";
import { employeeApi } from "@/api/employees";
import { Button } from "@/components/ui/button";
import { useConfirm } from "@/components/ui/confirm";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { useToast } from "@/components/ui/toast";
import { invalidateAbsenceData } from "@/lib/invalidate";
import { ABSENCE_MANAGE_TABS } from "@/lib/pageSections";
import { usePageTabs } from "@/lib/usePageTabs";
import AbsenceTypeTab from "@/features/policy/AbsenceTypeTab";
import type { Employee } from "@/types";
import AbsenceListTab from "./AbsenceListTab";
import {
  AbsenceFields,
  AbsenceImpactSection,
  IMPACT_DIALOG_GRID,
  EMPTY_ABSENCE_FORM,
  absenceFormProblem,
  impactConfirmLine,
  impactCounts,
  isDate,
  useAbsenceImpact,
  type AbsenceFormValues,
} from "./absenceUi";

/**
 * 휴직 관리(인사관리자·시스템 관리자, 포상 관리 옆, /admin/absences?tab=). 탭 두 개(2026-11-19 사용자 요청: 예전 관리 › 휴직 종류를 합침,
 * 촉진 · 미사용의 수동 발송 / 자동 설정과 같은 모양):
 * - 휴직 관리(기본): 휴직 기록 찾기, 직접 등록(결재 없이 바로 확정), 확정된 휴직의 기간 변경(조기 복직·연장)·취소(2026-11-17 결정 4·5).
 *   같은 목록이 결재 › 휴직 결재(예전 이름 휴직 목록)에도 있어 팀장은 거기서 맡은 직원의 휴직을 본다(휴가 목록과 같은 범위,
 *   기간 변경·취소 버튼 없음). 휴직 신청의 승인·반려는 두 곳 모두 목록의 결재 대기 줄에서 한다(2026-11-19 예전 휴직 결재를 합침).
 * - 휴직 종류(?tab=types): AbsenceTypeTab. 예전 주소 /admin/absence-types, /admin/policy?tab=absence 는 여기로 바뀐다.
 */
export default function AbsencesPage() {
  const [registering, setRegistering] = useState(false);
  const { tab, changeTab, visited } = usePageTabs(ABSENCE_MANAGE_TABS);
  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">휴직 관리</h1>
          <p className="text-sm text-muted-foreground">
            {tab === "types"
              ? "휴직 종류의 구분·연차 계산·최대 기간·사유 필수를 관리합니다."
              : "휴직 기록을 찾고, 휴직을 직접 등록하거나 확정된 휴직의 기간을 바꾸거나(조기 복직·연장) 취소합니다. 휴직 신청은 목록의 결재 대기 줄에서 승인·반려합니다(관리 › 휴직 결재와 같습니다)."}
          </p>
        </div>
        {tab === "manage" && (
          <Button onClick={() => setRegistering(true)}>
            <CirclePause className="h-4 w-4" /> 휴직 직접 등록
          </Button>
        )}
      </div>
      {/* 한 번 연 탭은 숨기기만 한다(탭을 오가도 검색 조건이 남는다, usePageTabs) */}
      <Tabs value={tab} onValueChange={changeTab}>
        <TabsList>
          {ABSENCE_MANAGE_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        {visited.has("manage") && (
          <TabsContent value="manage" forceMount className="data-[state=inactive]:hidden">
            <AbsenceListTab active={tab === "manage"} />
          </TabsContent>
        )}
        {visited.has("types") && (
          <TabsContent value="types" forceMount className="data-[state=inactive]:hidden">
            <AbsenceTypeTab />
          </TabsContent>
        )}
      </Tabs>
      {registering && <AbsenceRegisterDialog onClose={() => setRegistering(false)} />}
    </div>
  );
}

/**
 * 휴직 직접 등록: 직원·종류·기간·사유. 등록하면 승인 없이 바로 확정된다. 지난 날짜도 되지만 입사일 전은 안 된다(결정 4).
 * 직원 고르기는 휴가 직접 등록 창과 같은 모양(재직자 전체가 바로 보이고 이름·이메일로 거른다).
 * 직원과 기간을 고르면 등록할 때 반려·취소될 그 직원의 휴가와 그대로 두는 휴가(이미 지난 휴가)를 보여 주고(결정 7), 처리할 휴가가 있으면
 * 등록 버튼이 "등록하고 N건 처리"로 바뀐다(금지 기간 저장 창과 같은 방식).
 */
export function AbsenceRegisterDialog({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const [employee, setEmployee] = useState<Employee | null>(null);
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [values, setValues] = useState<AbsenceFormValues>(EMPTY_ABSENCE_FORM);

  // 입력이 잠깐 멈추면 검색한다
  useEffect(() => {
    const t = setTimeout(() => setSearch(keyword.trim()), 250);
    return () => clearTimeout(t);
  }, [keyword]);
  // 휴가 직접 등록 창과 같은 데이터(사내 인원이라 한 번에 받는다)
  const { data: found, isFetching: searching } = useQuery({
    queryKey: ["registerEmployeeSearch", search],
    queryFn: () => employeeApi.search({ keyword: search || undefined, page: 0, size: 1000 }),
    enabled: !employee,
  });
  const candidates = (found?.content ?? []).filter((e) => e.status !== "RESIGNED");
  const { data: types = [] } = useQuery({ queryKey: ["absenceTypes"], queryFn: absenceTypeApi.list });
  const type = types.find((t) => String(t.id) === values.typeId);
  const problem = !employee
    ? "직원을 고르세요."
    : absenceFormProblem(
        values,
        type,
        employee.hireDate
          ? { date: employee.hireDate, message: `휴직 시작일은 입사일(${employee.hireDate})보다 앞설 수 없습니다.` }
          : null,
      );

  // 직원과 기간이 정해지면 겹치는 휴가를 미리 센다(등록과 같은 계산). 종류를 골랐으면 연차 영향(휴직 결정 8)도 함께
  const impactReady =
    !!employee && isDate(values.startDate) && isDate(values.endDate) && values.startDate <= values.endDate;
  const typeId = type ? type.id : undefined;
  const impact = useAbsenceImpact(
    ["register", employee?.id, values.startDate, values.endDate, typeId ?? null],
    () => absenceApi.registerImpact(employee!.id, values.startDate, values.endDate, typeId),
    impactReady,
  );
  const affected = impactReady ? impactCounts(impact.data).total : 0;
  const impactPending = impactReady && impact.isFetching;

  const register = useMutation({
    mutationFn: () =>
      absenceApi.register({
        employeeId: employee!.id,
        typeId: Number(values.typeId),
        startDate: values.startDate,
        endDate: values.endDate,
        reason: values.reason.trim() || undefined,
      }),
    onSuccess: (a) => {
      toast({ title: `${a.employeeName}님의 휴직을 등록했습니다. 바로 확정 상태입니다.`, variant: "success" });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const submit = async () => {
    if (!employee || !type || problem) return;
    const ok = await confirm({
      title: "휴직을 등록할까요?",
      description:
        `${employee.name} · ${type.name} ${values.startDate} ~ ${values.endDate}\n` +
        "승인 없이 바로 확정되고, 본인에게 알림이 갑니다. 휴직 기간에는 로그인할 수 없습니다." +
        (affected > 0 ? `\n${impactConfirmLine(impact.data)}` : ""),
      confirmText: affected > 0 ? `등록하고 ${affected}건 처리` : "등록",
      destructive: affected > 0,
      cancelText: "닫기",
    });
    if (ok) register.mutate();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className={`max-w-lg ${IMPACT_DIALOG_GRID}`}>
        <DialogHeader>
          <DialogTitle>휴직 직접 등록</DialogTitle>
          <DialogDescription>
            등록하면 승인 없이 바로 확정됩니다. 지난 날짜도 등록할 수 있지만 입사일 전은 안 됩니다.
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor={employee ? undefined : "absence-register-employee"}>직원</Label>
            {employee ? (
              <div className="flex items-center justify-between rounded-md border px-3 py-2 text-sm">
                <span>
                  <span className="font-medium">{employee.name}</span>
                  <span className="ml-2 text-xs text-muted-foreground">
                    {employee.departmentName ?? "부서 없음"} · 입사 {employee.hireDate}
                  </span>
                </span>
                <Button
                  size="sm"
                  variant="ghost"
                  aria-label="직원 다시 고르기"
                  onClick={() => {
                    setEmployee(null);
                    setKeyword("");
                    setSearch("");
                  }}
                >
                  <X className="h-4 w-4" />
                </Button>
              </div>
            ) : (
              <div className="space-y-1">
                <div className="relative">
                  <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
                  <Input
                    id="absence-register-employee"
                    className="pl-9"
                    value={keyword}
                    onChange={(e) => setKeyword(e.target.value)}
                    maxLength={100}
                    placeholder="이름 또는 이메일로 검색"
                    autoFocus
                  />
                </div>
                <ul className="max-h-48 divide-y overflow-y-auto rounded-md border">
                  {searching && candidates.length === 0 ? (
                    <li className="flex justify-center py-3">
                      <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" />
                    </li>
                  ) : candidates.length === 0 ? (
                    <li className="px-3 py-2 text-sm text-muted-foreground">
                      {search ? "검색 결과가 없습니다." : "등록할 수 있는 직원이 없습니다."}
                    </li>
                  ) : (
                    candidates.map((e) => (
                      <li key={e.id}>
                        <button
                          type="button"
                          className="w-full px-3 py-2 text-left text-sm hover:bg-accent"
                          onClick={() => setEmployee(e)}
                        >
                          <span className="font-medium">{e.name}</span>
                          <span className="ml-2 text-xs text-muted-foreground">
                            {e.departmentName ?? "부서 없음"} · {e.email}
                          </span>
                        </button>
                      </li>
                    ))
                  )}
                </ul>
              </div>
            )}
          </div>
          <AbsenceFields
            idPrefix="absence-register"
            types={types}
            values={values}
            onChange={setValues}
            minStart={employee?.hireDate || undefined}
          />
          {impactReady && (
            <AbsenceImpactSection
              impact={impact.data}
              loading={impact.isLoading}
              error={impact.error}
              when="등록하면"
            />
          )}
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button
            variant={affected > 0 ? "destructive" : "default"}
            onClick={submit}
            disabled={!!problem || register.isPending || impactPending || !!impact.error}
            title={problem ?? undefined}
          >
            {affected > 0 ? `등록하고 ${affected}건 처리` : "등록"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
