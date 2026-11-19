import { useState } from "react";
import axios from "axios";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, Inbox, X } from "lucide-react";
import { PENDING_ABSENCES_KEY, absenceApi } from "@/api/absences";
import { extractErrorMessage } from "@/api/client";
import QueryError from "@/components/QueryError";
import PageButtons from "@/components/PageButtons";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Label } from "@/components/ui/label";
import { PagedTableBox, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { TEXTAREA_CLASS, dateOf } from "@/features/award/awardUi";
import { invalidateAbsenceData } from "@/lib/invalidate";
import { useClientPaging } from "@/lib/useClientPaging";
import type { LeaveOfAbsence } from "@/types";
import {
  ABSENCE_REASON_MAX,
  AbsenceDaysCell,
  AbsenceImpactSection,
  AbsenceTypeCell,
  absencePeriod,
  absenceSummary,
  impactCounts,
  useAbsenceImpact,
} from "./absenceUi";

/** 다른 결재자가 먼저 처리한 신청(409): 목록을 새로 불러와야 한다 */
function isAlreadyProcessed(e: unknown): boolean {
  return axios.isAxiosError(e) && e.response?.status === 409;
}

/**
 * 결재함 › 휴직 결재(?tab=absence): 내가 결재할 수 있는 휴직 신청의 승인·반려. 휴가와 같은 결재자(결재 팀장, 공석이면
 * 윗 부서, 끝까지 없으면 인사)가 결재하고 인사관리자는 언제든 결재한다(2026-11-17 결정 3).
 * 가족돌봄휴직처럼 최대 기간이 "일"인 종류는 일수 옆에 같은 해 같은 종류 합계를 보여 준다(법은 연 90일인데 시스템 상한은
 * 한 번 신청 기준이라 결재자가 확인한다, 2026-11-19 사용자 결정).
 *
 * @param active 이 탭을 보고 있는지(←/→ 페이지 넘기기를 이 탭에서만)
 */
export default function AbsenceApprovalTab({ active }: { active: boolean }) {
  const [approving, setApproving] = useState<LeaveOfAbsence | null>(null);
  const [rejecting, setRejecting] = useState<LeaveOfAbsence | null>(null);
  const { data: absences = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: PENDING_ABSENCES_KEY,
    queryFn: absenceApi.pending,
  });
  // 15건씩 페이지(결재 대기·포상 결재와 같은 규칙)
  const { pageRows, page, totalPages, setPage } = useClientPaging(absences, [], active);

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">
        승인하면 휴직이 확정되어 신청자는 휴직 기간에 로그인할 수 없고 휴가도 쓸 수 없습니다. 그 기간과 겹치는 신청자의
        휴가는 반려·취소되고 연차는 돌려받습니다(승인 창에서 먼저 보여 줍니다).
      </p>
      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
            {/* 칸 너비를 고정하고 한 줄로(결재함의 다른 표와 같게 좁으면 좌우로 민다) */}
            <Table className="min-w-[1210px] table-fixed whitespace-nowrap">
              <TableHeader>
                <TableRow>
                  <TableHead className="w-[110px]">신청일</TableHead>
                  <TableHead className="w-[200px]">신청자</TableHead>
                  <TableHead className="w-[200px]">종류</TableHead>
                  <TableHead className="w-[200px]">기간</TableHead>
                  <TableHead className="w-[200px]">일수</TableHead>
                  <TableHead>사유</TableHead>
                  <TableHead className="w-[190px] text-right">결재</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {absences.length > 0 ? (
                  pageRows.map((a) => (
                    <TableRow key={a.id}>
                      <TableCell className="text-muted-foreground">{dateOf(a.createdAt)}</TableCell>
                      <TableCell
                        className="truncate"
                        title={a.teamNames ? `${a.employeeName} (${a.teamNames})` : a.employeeName}
                      >
                        <span className="font-medium">{a.employeeName}</span>
                        {a.teamNames && <span className="ml-1 text-xs text-muted-foreground">{a.teamNames}</span>}
                      </TableCell>
                      <TableCell>
                        <AbsenceTypeCell absence={a} />
                      </TableCell>
                      <TableCell className="truncate" title={absencePeriod(a)}>
                        {absencePeriod(a)}
                      </TableCell>
                      <TableCell>
                        <AbsenceDaysCell absence={a} />
                      </TableCell>
                      <TableCell className="truncate text-muted-foreground" title={a.reason ?? ""}>
                        {a.reason || "-"}
                      </TableCell>
                      <TableCell className="text-right">
                        <div className="-my-1 flex justify-end gap-1">
                          <Button size="sm" onClick={() => setApproving(a)}>
                            <Check className="h-4 w-4" /> 승인
                          </Button>
                          <Button size="sm" variant="outline" onClick={() => setRejecting(a)}>
                            <X className="h-4 w-4" /> 반려
                          </Button>
                        </div>
                      </TableCell>
                    </TableRow>
                  ))
                ) : (
                  <TableRow>
                    <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                      {isError ? (
                        "휴직 결재 목록을 불러오지 못했습니다."
                      ) : (
                        <>
                          <Inbox className="mx-auto mb-2 h-8 w-8 opacity-40" />
                          {isLoading ? "불러오는 중…" : "결재할 휴직 신청이 없습니다."}
                        </>
                      )}
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </PagedTableBox>
        </CardContent>
      </Card>
      <PageButtons page={page} totalPages={totalPages} onChange={setPage} />
      {approving && <AbsenceApproveDialog absence={approving} onClose={() => setApproving(null)} />}
      {rejecting && <AbsenceRejectDialog absence={rejecting} onClose={() => setRejecting(null)} />}
    </div>
  );
}

/**
 * 승인 확인 창: 승인하면 휴직 기간과 겹치는 신청자의 휴가가 어떻게 되는지(반려·취소, 처리할 수 없는 휴가) 먼저 보여 준다
 * (휴직 결정 7). 처리할 휴가가 있으면 버튼이 "승인하고 N건 처리"로 바뀐다(금지 기간 저장 창과 같은 방식).
 */
function AbsenceApproveDialog({ absence, onClose }: { absence: LeaveOfAbsence; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const impact = useAbsenceImpact(["approve", absence.id], () => absenceApi.absenceImpact(absence.id), true);
  const affected = impactCounts(impact.data).total;
  const approve = useMutation({
    mutationFn: () => absenceApi.approve(absence.id),
    onSuccess: (a) => {
      toast({
        title: `${a.employeeName}님의 ${a.typeName}을(를) 승인했습니다.`,
        description: affected > 0 ? `겹치는 휴가 ${affected}건을 반려·취소했습니다.` : undefined,
        variant: "success",
      });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => {
      toast({ title: extractErrorMessage(e), variant: "destructive" });
      if (isAlreadyProcessed(e)) {
        invalidateAbsenceData(qc);
        onClose();
      }
    },
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-lg">
        <DialogHeader>
          <DialogTitle>휴직 승인</DialogTitle>
          <DialogDescription>
            {absenceSummary(absence)} — 승인하면 휴직 기간에는 로그인할 수 없습니다.
          </DialogDescription>
        </DialogHeader>
        <AbsenceImpactSection impact={impact.data} loading={impact.isLoading} error={impact.error} when="승인하면" />
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button
            variant={affected > 0 ? "destructive" : "default"}
            onClick={() => approve.mutate()}
            disabled={approve.isPending || impact.isFetching || !!impact.error}
          >
            <Check className="h-4 w-4" /> {affected > 0 ? `승인하고 ${affected}건 처리` : "승인"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 반려 사유 창(사유 필수). 사유는 신청자에게 알림과 메일로 전달된다 */
function AbsenceRejectDialog({ absence, onClose }: { absence: LeaveOfAbsence; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [reason, setReason] = useState("");
  const reject = useMutation({
    mutationFn: () => absenceApi.reject(absence.id, reason.trim()),
    onSuccess: () => {
      toast({ title: "휴직 신청을 반려했습니다.", variant: "success" });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => {
      toast({ title: extractErrorMessage(e), variant: "destructive" });
      if (isAlreadyProcessed(e)) {
        invalidateAbsenceData(qc);
        onClose();
      }
    },
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>휴직 반려</DialogTitle>
          <DialogDescription>{absenceSummary(absence)}</DialogDescription>
        </DialogHeader>
        {absence.reason && (
          <p className="whitespace-pre-wrap break-words rounded-md bg-muted px-3 py-2 text-sm">
            <span className="text-muted-foreground">신청 사유: </span>
            {absence.reason}
          </p>
        )}
        <div className="space-y-2">
          <Label htmlFor="absence-reject-reason">반려 사유</Label>
          <textarea
            id="absence-reject-reason"
            rows={3}
            maxLength={ABSENCE_REASON_MAX}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder="사유를 입력하세요"
            className={TEXTAREA_CLASS}
            autoFocus
          />
          <p className="text-xs text-muted-foreground">반려 사유는 신청자에게 알림과 메일로 전달됩니다.</p>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button variant="destructive" onClick={() => reject.mutate()} disabled={!reason.trim() || reject.isPending}>
            반려
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
