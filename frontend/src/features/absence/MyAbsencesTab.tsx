import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CirclePause, X } from "lucide-react";
import { absenceApi } from "@/api/absences";
import { absenceTypeApi } from "@/api/absenceTypes";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import PageButtons from "@/components/PageButtons";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import { useConfirm } from "@/components/ui/confirm";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { PagedTableBox, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { todayString } from "@/lib/dateFormat";
import { invalidateAbsenceData } from "@/lib/invalidate";
import { useClientPaging } from "@/lib/useClientPaging";
import {
  AbsenceAccrualSection,
  AbsenceFields,
  AbsenceStatusBadge,
  AbsenceTypeCell,
  EMPTY_ABSENCE_FORM,
  absenceFormProblem,
  absenceHandling,
  absencePeriod,
  impactCounts,
  isDate,
  useAbsenceImpact,
  type AbsenceFormValues,
} from "./absenceUi";

/** 줄 안의 철회 버튼: 상태 배지와 같은 높이 */
const ROW_BUTTON = "-my-1 h-[22px] px-2 py-0";

/**
 * 내 휴가 › 휴직(?tab=absence, 휴직 알림·메일의 바로가기): 내 휴직 기록. 신청 버튼은 포상휴가 신청처럼 페이지 위에 있다.
 * 결재 대기일 때만 본인이 철회하고, 기간 변경(조기 복직·연장)·취소는 인사관리자만 한다(2026-11-17 결정 3·5).
 *
 * @param active 이 탭을 보고 있는지(←/→ 페이지 넘기기를 이 탭에서만)
 */
export default function MyAbsencesTab({ active }: { active: boolean }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { data: absences = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["absences", "me"],
    queryFn: absenceApi.mine,
  });
  // 15건씩 페이지(포상 결재·결재 대기와 같은 규칙)
  const { pageRows, page, totalPages, setPage } = useClientPaging(absences, [], active);

  const withdraw = useMutation({
    mutationFn: (id: number) => absenceApi.withdraw(id),
    onSuccess: () => {
      toast({ title: "휴직 신청을 철회했습니다.", variant: "success" });
      invalidateAbsenceData(qc);
    },
    onError: (e) => {
      toast({ title: extractErrorMessage(e), variant: "destructive" });
      // 그사이 결재됐으면 바뀐 상태를 다시 받는다
      invalidateAbsenceData(qc);
    },
  });

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">
        휴직이 승인되면 휴직 기간에는 로그인할 수 없고 휴가도 쓸 수 없습니다. 기간 변경은 인사관리자에게 문의하세요.
      </p>
      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
            {/* 칸 너비를 고정하고 한 줄로(페이지를 넘겨도 칸이 흔들리지 않게). 넘치는 글은 말줄임, 마우스를 올리면 전체 */}
            <Table className="min-w-[960px] table-fixed whitespace-nowrap">
              <TableHeader>
                <TableRow>
                  <TableHead className="w-[200px]">종류</TableHead>
                  <TableHead className="w-[200px]">기간</TableHead>
                  <TableHead className="w-[70px]">일수</TableHead>
                  <TableHead className="w-[100px]">상태</TableHead>
                  <TableHead className="w-[180px]">처리</TableHead>
                  <TableHead>사유</TableHead>
                  <TableHead className="w-[80px] text-right">관리</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {absences.length > 0 ? (
                  pageRows.map((a) => (
                    <TableRow key={a.id}>
                      <TableCell>
                        <AbsenceTypeCell absence={a} />
                      </TableCell>
                      <TableCell className="truncate" title={absencePeriod(a)}>
                        {absencePeriod(a)}
                      </TableCell>
                      <TableCell>{a.days}일</TableCell>
                      <TableCell>
                        <AbsenceStatusBadge absence={a} />
                      </TableCell>
                      <TableCell className="truncate text-sm text-muted-foreground" title={absenceHandling(a)}>
                        {absenceHandling(a)}
                      </TableCell>
                      <TableCell className="truncate text-muted-foreground" title={a.reason ?? ""}>
                        {a.reason || "-"}
                      </TableCell>
                      <TableCell className="text-right">
                        {a.status === "PENDING" && (
                          <Button
                            size="sm"
                            variant="ghost"
                            className={ROW_BUTTON}
                            disabled={withdraw.isPending}
                            onClick={async () => {
                              const ok = await confirm({
                                title: "휴직 신청을 철회할까요?",
                                description: `${a.typeName} ${absencePeriod(a)} (${a.days}일)`,
                                confirmText: "철회",
                                cancelText: "닫기",
                                destructive: true,
                              });
                              if (ok) withdraw.mutate(a.id);
                            }}
                          >
                            <X className="h-4 w-4" /> 철회
                          </Button>
                        )}
                      </TableCell>
                    </TableRow>
                  ))
                ) : (
                  <TableRow>
                    <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                      <CirclePause className="mx-auto mb-2 h-8 w-8 opacity-40" />
                      {isLoading ? "불러오는 중…" : "휴직 기록이 없습니다."}
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </PagedTableBox>
        </CardContent>
      </Card>
      <PageButtons page={page} totalPages={totalPages} onChange={setPage} />
    </div>
  );
}

/**
 * 휴직 신청 창: 종류(법정·약정, 한 번에 최대 기간), 기간(오늘부터), 사유(종류가 "사유 필수"일 때만 필수).
 * 결재는 휴가와 같은 결재자가 하고, 부서 자동 승인·본인 결재면 바로 승인된다. onApplied 는 신청이 끝난 뒤
 */
export function AbsenceApplyDialog({ onClose, onApplied }: { onClose: () => void; onApplied?: (warning: string | null) => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const today = todayString();
  const { data: types = [] } = useQuery({ queryKey: ["absenceTypes"], queryFn: absenceTypeApi.list });
  const [values, setValues] = useState<AbsenceFormValues>(EMPTY_ABSENCE_FORM);
  const type = types.find((t) => String(t.id) === values.typeId);
  const problem = absenceFormProblem(values, type, { date: today, message: "휴직은 오늘부터 신청할 수 있습니다." });
  // 날짜를 다 고르면 승인될 때 반려·취소될 내 휴가를 미리 센다(휴직 결정 7). 종류를 골랐으면 연차 영향(결정 8)도 함께
  const datesReady =
    isDate(values.startDate) && isDate(values.endDate) && values.startDate <= values.endDate;
  const typeId = type ? type.id : undefined;
  const impact = useAbsenceImpact(
    ["me", values.startDate, values.endDate, typeId ?? null],
    () => absenceApi.myImpact(values.startDate, values.endDate, typeId),
    datesReady,
  );
  const affected = datesReady ? impactCounts(impact.data).total : 0;
  const impactLine =
    affected > 0 ? `승인되면 이 기간과 겹치는 휴가 ${affected}건이 반려·취소되고 연차는 돌려받습니다.` : null;

  const apply = useMutation({
    mutationFn: () =>
      absenceApi.apply({
        typeId: Number(values.typeId),
        startDate: values.startDate,
        endDate: values.endDate,
        reason: values.reason.trim() || undefined,
      }),
    onSuccess: (a) => {
      toast({
        title:
          a.status === "APPROVED"
            ? "휴직 신청이 자동 승인 설정으로 인해 자동승인 되었습니다."
            : "휴직을 신청했습니다. 결재자가 결재하면 알려 드립니다.",
        variant: "success",
      });
      invalidateAbsenceData(qc);
      onClose();
      onApplied?.(a.warning);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const submit = async () => {
    if (!type || problem) return;
    const ok = await confirm({
      title: "휴직을 신청할까요?",
      description:
        `${type.name} ${values.startDate} ~ ${values.endDate}\n승인되면 휴직 기간에는 로그인할 수 없습니다.` +
        (impactLine ? `\n${impactLine}` : ""),
      confirmText: "신청",
      cancelText: "닫기",
    });
    if (ok) apply.mutate();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>휴직 신청</DialogTitle>
          <DialogDescription>
            승인되면 휴직 기간에는 로그인할 수 없습니다. 기간 변경은 인사관리자에게 문의하세요.
          </DialogDescription>
        </DialogHeader>
        <AbsenceFields idPrefix="absence-apply" types={types} values={values} onChange={setValues} minStart={today} />
        {impactLine && (
          <div className="space-y-1 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-800">
            <p>{impactLine}</p>
            <ul className="list-disc pl-5 text-xs">
              {impact.data?.affected.map((i) => (
                <li key={i.requestId}>
                  {i.leaveTypeName} {i.startDate === i.endDate ? i.startDate : `${i.startDate} ~ ${i.endDate}`} ·{" "}
                  {i.action === "REJECT" ? "결재 대기 → 반려" : "승인 → 취소"}
                </li>
              ))}
            </ul>
          </div>
        )}
        {datesReady && <AbsenceAccrualSection accrual={impact.data?.accrual} />}
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button onClick={submit} disabled={!!problem || apply.isPending} title={problem ?? undefined}>
            신청
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
