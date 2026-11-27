import { useEffect, useState } from "react";
import { useSearchParams } from "react-router-dom";
import axios from "axios";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, CirclePause, X } from "lucide-react";
import { absenceTypeApi } from "@/api/absenceTypes";
import { PENDING_ABSENCES_KEY, absenceApi } from "@/api/absences";
import { extractErrorMessage } from "@/api/client";
import DepartmentFilter from "@/components/DepartmentFilter";
import QueryError from "@/components/QueryError";
import { Badge } from "@/components/ui/badge";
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
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { PagedTableBox, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { TEXTAREA_CLASS } from "@/features/award/awardUi";
import { todayString } from "@/lib/dateFormat";
import { invalidateAbsenceData } from "@/lib/invalidate";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import { LIST_PAGE_SIZE } from "@/lib/useClientPaging";
import { useAuthStore } from "@/store/auth";
import { ABSENCE_ABSOLUTE_MAX_YEARS, type AbsenceStatus, type LeaveOfAbsence } from "@/types";
import {
  ABSENCE_REASON_MAX,
  AbsenceAccrualSection,
  AbsenceDaysCell,
  AbsenceImpactSection,
  IMPACT_DIALOG_GRID,
  AbsenceStatusBadge,
  AbsenceTypeCell,
  absenceHandling,
  absencePeriod,
  absenceSummary,
  absoluteMaxEndOf,
  addDays,
  calendarDays,
  impactCounts,
  isDate,
  maxEndOf,
  maxPeriodLabel,
  useAbsenceImpact,
} from "./absenceUi";

/** 상태 보기: 기본은 전체(2026-11-19 사용자 요청) */
const STATUS_FILTERS: { value: string; label: string; statuses: AbsenceStatus[] }[] = [
  { value: "all", label: "전체", statuses: [] },
  { value: "active", label: "결재 대기 · 확정", statuses: ["PENDING", "APPROVED"] },
  { value: "approved", label: "확정 (승인·등록)", statuses: ["APPROVED"] },
  { value: "pending", label: "결재 대기", statuses: ["PENDING"] },
  { value: "rejected", label: "반려", statuses: ["REJECTED"] },
  { value: "withdrawn", label: "철회", statuses: ["WITHDRAWN"] },
  { value: "cancelled", label: "취소", statuses: ["CANCELLED"] },
];

/** 주소의 ?status= 값이 상태 보기 중 하나면 그 값(알림·메일의 바로가기가 "결재 대기"로 열 때) */
function linkedFilter(value: string | null): string | null {
  return value && STATUS_FILTERS.some((f) => f.value === value) ? value : null;
}

/** 줄 안의 버튼: 줄 높이를 늘리지 않게(-my-1) */
const ROW_BUTTON = "-my-1 h-7 px-2";

/** 다른 결재자가 먼저 처리한 신청(409): 목록을 새로 불러와야 한다 */
function isAlreadyProcessed(e: unknown): boolean {
  return axios.isAxiosError(e) && e.response?.status === 409;
}

/**
 * 휴직 목록(서버에서 15건씩, 마지막으로 바뀐 때 최신순). 관리 › 휴가 관리 › 휴가 목록과 같은 범위: 인사관리자·시스템 관리자는 전 직원,
 * 팀장은 맡은 직원만(서버가 정한다). 확정된 휴직의 기간 변경(조기 복직·연장)·취소는 인사관리자·시스템 관리자에게만 보인다(결정 5).
 * 결재 대기 줄 중 내가 결재할 수 있는 신청(결재 대기 목록 PENDING_ABSENCES_KEY 에 있는 것)에는 승인·반려 버튼이 있다:
 * 예전 "휴직 결재" 화면을 이 목록에 합쳤다(2026-11-19 사용자 결정). 휴가와 같은 결재자(결재 팀장, 공석이면 윗 부서,
 * 끝까지 없으면 인사)가 결재하고 인사관리자는 언제든 결재한다(2026-11-17 결정 3).
 * 가족돌봄휴직처럼 최대 기간이 "일"인 종류는 일수 옆에 같은 해 같은 종류 합계를 보여 준다(법은 연 90일, 시스템 상한은 한 번 신청 기준).
 * 결재 › 휴직 결재(2026-11-19 사용자 요청으로 "휴직 목록"에서 이름만 바꿈)와 휴직 관리 › 휴직 관리 탭이 함께 쓴다.
 * - 휴직 결재(pendingOnly)는 결재 대기 신청만 보여 주고 상태 보기가 없다(휴가 결재·포상 결재와 같게, 2026-11-23 사용자 요청).
 *   확정·반려·취소된 휴직은 휴직 관리에서 본다(기간 변경·취소도 인사관리자·시스템 관리자만 하므로 팀장에게는 필요 없음).
 * - 휴직 관리는 상태 보기가 기본 "전체"이고, 주소에 ?status=pending 이 있으면 결재 대기로 연다.
 *   그 값은 읽은 뒤 주소에서 지운다(메뉴로 다시 오면 "전체").
 *
 * @param active 이 목록을 보고 있는지(←/→ 페이지 넘기기를 이 목록에서만)
 * @param pendingOnly 결재 대기 신청만(휴직 결재 화면)
 */
export default function AbsenceListTab({ active, pendingOnly = false }: { active: boolean; pendingOnly?: boolean }) {
  const canManage = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  const today = todayString();
  const [params, setParams] = useSearchParams();
  const linkedStatus = linkedFilter(params.get("status"));
  const [statusFilter, setStatusFilter] = useState(() => (pendingOnly ? "pending" : (linkedStatus ?? "all")));
  // 휴직은 길어서 기간은 비워 두면 조건 없음(휴가 목록처럼 올해로 묶지 않는다)
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [page, setPage] = useState(0);
  const [changingEnd, setChangingEnd] = useState<LeaveOfAbsence | null>(null);
  const [cancelling, setCancelling] = useState<LeaveOfAbsence | null>(null);
  const [approving, setApproving] = useState<LeaveOfAbsence | null>(null);
  const [rejecting, setRejecting] = useState<LeaveOfAbsence | null>(null);

  // 바로가기의 ?status= 는 한 번 읽고 지운다(이미 이 목록을 보고 있을 때 알림을 눌러도 바뀌게)
  const hasStatusParam = params.has("status");
  useEffect(() => {
    if (!hasStatusParam) return;
    if (linkedStatus && !pendingOnly) {
      setStatusFilter(linkedStatus);
      setPage(0);
    }
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        next.delete("status");
        return next;
      },
      { replace: true },
    );
  }, [hasStatusParam, linkedStatus, pendingOnly, setParams]);

  // 내가 결재할 수 있는 휴직 신청(결재 대기 목록·메뉴 건수와 같은 데이터): 이 줄들에만 승인·반려
  const { data: decidable = [] } = useQuery({ queryKey: PENDING_ABSENCES_KEY, queryFn: absenceApi.pending });
  const decidableIds = new Set(decidable.map((a) => a.id));

  const statuses: AbsenceStatus[] = pendingOnly
    ? ["PENDING"]
    : (STATUS_FILTERS.find((f) => f.value === statusFilter)?.statuses ?? []);
  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ["absences", "list", { statuses, from, to, page, departments: [...departmentIds] }],
    queryFn: () =>
      absenceApi.search({
        statuses,
        from: isDate(from) ? from : undefined,
        to: isDate(to) ? to : undefined,
        departmentIds: [...departmentIds],
        page,
        size: LIST_PAGE_SIZE,
      }),
    // 다음 페이지를 불러오는 동안 앞 페이지를 그대로 둔다(표 상자 높이·페이지 단추가 깜박이지 않게)
    placeholderData: (prev) => prev,
  });
  const totalPages = data?.totalPages ?? 0;
  useArrowKeyNavigation({
    onPrev: active && page > 0 ? () => setPage((p) => p - 1) : null,
    onNext: active && page + 1 < totalPages ? () => setPage((p) => p + 1) : null,
  });
  // 취소·실시간 갱신으로 마지막 페이지가 없어지면 남은 마지막 페이지로(휴가 목록과 같음)
  useEffect(() => {
    if (data && page > 0 && page >= data.totalPages) setPage(Math.max(data.totalPages - 1, 0));
  }, [data, page]);

  const rows = data?.content ?? [];
  const columns = 9;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        {/* 휴직 결재는 결재 대기만이라 상태 보기를 두지 않는다 */}
        {!pendingOnly && (
        <div className="space-y-1">
          <Label htmlFor="absence-list-status" className="text-xs text-muted-foreground">상태</Label>
          <Select
            value={statusFilter}
            onValueChange={(v) => {
              setStatusFilter(v);
              setPage(0);
            }}
          >
            <SelectTrigger id="absence-list-status" className="w-[200px]">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {STATUS_FILTERS.map((f) => (
                <SelectItem key={f.value} value={f.value}>
                  {f.label}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
        )}
        <div className="space-y-1">
          <Label id="absence-list-period" className="text-xs text-muted-foreground">기간 (이 기간과 겹치는 휴직)</Label>
          <div role="group" aria-labelledby="absence-list-period" className="flex items-center gap-1">
            <Input
              type="date"
              aria-label="기간 시작"
              className="w-[150px]"
              value={from}
              onChange={(e) => {
                setFrom(e.target.value);
                setPage(0);
              }}
            />
            <span className="text-muted-foreground">~</span>
            <Input
              type="date"
              aria-label="기간 끝"
              className="w-[150px]"
              value={to}
              onChange={(e) => {
                setTo(e.target.value);
                setPage(0);
              }}
            />
          </div>
        </div>
        <DepartmentFilter
          selected={departmentIds}
          onChange={(next) => {
            setDepartmentIds(next);
            setPage(0);
          }}
        />
      </div>

      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
            {/* 칸 너비를 고정하고 한 줄로(휴가 목록과 같은 방식). 넘치는 글은 말줄임, 마우스를 올리면 전체 */}
            <Table className="min-w-[1370px] table-fixed whitespace-nowrap">
              <TableHeader>
                <TableRow>
                  <TableHead className="w-[100px]">직원</TableHead>
                  <TableHead className="w-[120px]">부서</TableHead>
                  <TableHead className="w-[190px]">종류</TableHead>
                  <TableHead className="w-[190px]">기간</TableHead>
                  <TableHead className="w-[200px]">일수</TableHead>
                  <TableHead className="w-[150px]">상태</TableHead>
                  <TableHead className="w-[160px]">처리</TableHead>
                  <TableHead>사유</TableHead>
                  {/* 결재(결재 대기 중 내가 결재할 신청) · 관리(확정된 휴직, 인사관리자·시스템 관리자) */}
                  <TableHead className="w-[150px] text-right">{canManage && !pendingOnly ? "결재 · 관리" : "결재"}</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {isLoading ? (
                  <TableRow>
                    <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                      불러오는 중…
                    </TableCell>
                  </TableRow>
                ) : rows.length > 0 ? (
                  rows.map((a) => {
                    const onLeave = a.status === "APPROVED" && a.startDate <= today && today <= a.endDate;
                    return (
                      <TableRow key={a.id}>
                        <TableCell className="truncate font-medium" title={a.employeeName}>
                          {a.employeeName}
                        </TableCell>
                        <TableCell className="truncate" title={a.teamNames ?? ""}>
                          {a.teamNames ?? "-"}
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
                        <TableCell>
                          <div className="flex min-w-0 items-center gap-1">
                            <AbsenceStatusBadge absence={a} />
                            {onLeave && (
                              <Badge variant="default" className="shrink-0" title="오늘이 휴직 기간 안입니다">
                                휴직 중
                              </Badge>
                            )}
                          </div>
                        </TableCell>
                        <TableCell className="truncate text-sm text-muted-foreground" title={absenceHandling(a)}>
                          {absenceHandling(a)}
                        </TableCell>
                        <TableCell className="truncate text-muted-foreground" title={a.reason ?? ""}>
                          {a.reason || "-"}
                        </TableCell>
                        <TableCell className="text-right">
                          {a.status === "PENDING" && decidableIds.has(a.id) && (
                            <div className="flex justify-end gap-1">
                              <Button size="sm" className={ROW_BUTTON} onClick={() => setApproving(a)}>
                                <Check className="h-4 w-4" /> 승인
                              </Button>
                              <Button size="sm" variant="outline" className={ROW_BUTTON} onClick={() => setRejecting(a)}>
                                <X className="h-4 w-4" /> 반려
                              </Button>
                            </div>
                          )}
                          {canManage && a.status === "APPROVED" && (
                            <div className="flex justify-end gap-1">
                              <Button size="sm" variant="ghost" className={ROW_BUTTON} onClick={() => setChangingEnd(a)}>
                                기간 변경
                              </Button>
                              <Button
                                size="sm"
                                variant="ghost"
                                className={`${ROW_BUTTON} text-destructive hover:text-destructive`}
                                onClick={() => setCancelling(a)}
                              >
                                취소
                              </Button>
                            </div>
                          )}
                        </TableCell>
                      </TableRow>
                    );
                  })
                ) : (
                  <TableRow>
                    <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                      {isError ? (
                        "휴직 목록을 불러오지 못했습니다."
                      ) : (
                        <>
                          <CirclePause className="mx-auto mb-2 h-8 w-8 opacity-40" />
                          {pendingOnly && !from && !to && departmentIds.size === 0
                            ? "대기 중인 휴직 신청이 없습니다."
                            : "조건에 맞는 휴직이 없습니다."}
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

      <div className="flex items-center justify-between text-sm text-muted-foreground">
        <span>총 {data?.totalElements ?? 0}건</span>
        {totalPages > 1 && (
          <div className="flex items-center gap-2">
            <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
              이전
            </Button>
            <span>
              {page + 1} / {totalPages}
            </span>
            <Button variant="outline" size="sm" disabled={page + 1 >= totalPages} onClick={() => setPage((p) => p + 1)}>
              다음
            </Button>
          </div>
        )}
      </div>

      {changingEnd && <EndDateDialog absence={changingEnd} onClose={() => setChangingEnd(null)} />}
      {cancelling && <CancelDialog absence={cancelling} onClose={() => setCancelling(null)} />}
      {approving && <AbsenceApproveDialog absence={approving} onClose={() => setApproving(null)} />}
      {rejecting && <AbsenceRejectDialog absence={rejecting} onClose={() => setRejecting(null)} />}
    </div>
  );
}

/**
 * 승인 확인 창: 승인하면 휴직이 확정되어 신청자는 휴직 기간에 로그인할 수 없다. 휴직 기간과 겹치는 신청자의 휴가가
 * 어떻게 되는지(반려·취소, 그대로 두는 휴가)와 연차 영향을 먼저 보여 준다(휴직 결정 7·8). 처리할 휴가가 있으면 버튼이
 * "승인하고 N건 처리"로 바뀐다(금지 기간 저장 창과 같은 방식).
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
      <DialogContent className={`max-w-2xl ${IMPACT_DIALOG_GRID}`}>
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

/**
 * 기간 변경(인사관리자): 새 종료일(마지막 휴직일) 하나만 고른다. 지금보다 앞이면 조기 복직, 뒤면 연장이다
 * (2026-11-19 사용자 결정: 연장은 횟수 제한 없이 인사관리자 재량, 시작일부터 지금 종류의 최대 기간까지).
 * 앞당기기·늘리기를 버튼 두 개로 나누지 않고 창 하나로 둔 이유: 날짜 칸 하나에서 지금 종료일 앞뒤로 고르기만 하면 되고,
 * 고른 날에 따라 "조기 복직 · N일 줄어듦" / "연장 · N일 늘어남"을 바로 보여 줘 실수를 막는다.
 * 겹치는 다른 휴직은 서버가 막는다(맞닿는 것은 된다).
 * 연장이면 늘어난 날과 겹치는 휴가가 반려·취소되므로 먼저 보여 주고, 처리할 휴가가 있으면 버튼이 "연장하고 N건 처리"로
 * 바뀐다(휴직 결정 7). 앞당기기는 휴가를 건드리지 않는다(취소한 휴가도 되살리지 않는다).
 * 앞당기기·연장 모두 비율 차감 휴직이면 달라지는 연차·월차 지급(언제, 몇 일)을 함께 보여 준다(결정 8).
 */
function EndDateDialog({ absence, onClose }: { absence: LeaveOfAbsence; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const { data: types, isLoading: typesLoading } = useQuery({ queryKey: ["absenceTypes"], queryFn: absenceTypeApi.list });
  // 종류가 지워졌으면(typeId 없음) 종류의 최대 기간은 없고 한 건 10년만 본다(서버와 같다, 2026-11-20 사용자 결정(점검 L1))
  const type = absence.typeId == null ? undefined : types?.find((t) => t.id === absence.typeId);
  const maxEnd = type
    ? maxEndOf(type, absence.startDate)
    : absence.typeId == null
      ? absoluteMaxEndOf(absence.startDate)
      : null;
  const [endDate, setEndDate] = useState(absence.endDate);
  const ready = isDate(endDate);
  const extending = ready && endDate > absence.endDate;
  const shortening = ready && endDate < absence.endDate;
  const problem = !ready
    ? "새 종료일을 입력하세요."
    : endDate === absence.endDate
      ? "지금 종료일과 같습니다. 앞당기거나 늘릴 날을 고르세요."
      : endDate < absence.startDate
        ? `시작일(${absence.startDate})보다 앞설 수 없습니다. 휴직을 없애려면 취소하세요.`
        : maxEnd && endDate > maxEnd
          ? type
            ? `${type.name}은(는) ${maxPeriodLabel(type)}까지라 ${maxEnd}보다 늦게 연장할 수 없습니다.`
            : `휴직은 한 번에 최대 ${ABSENCE_ABSOLUTE_MAX_YEARS}년까지라 ${maxEnd}보다 늦게 연장할 수 없습니다.`
          : null;
  const diff = ready ? Math.abs(calendarDays(absence.endDate, endDate) - 1) : 0;
  // 고를 수 있는 날이면 미리 본다: 연장은 늘어난 날과 겹치는 휴가(연장과 같은 계산), 앞당기기·연장 모두 연차 영향(결정 8)
  const previewing = (extending || shortening) && !problem;
  const impact = useAbsenceImpact(
    ["endDate", absence.id, endDate],
    () => absenceApi.absenceImpact(absence.id, endDate),
    previewing,
  );
  const affected = previewing ? impactCounts(impact.data).total : 0;
  const save = useMutation({
    mutationFn: () => absenceApi.changeEndDate(absence.id, endDate),
    onSuccess: () => {
      toast({
        title: extending ? "휴직 기간을 연장했습니다." : "휴직 종료일을 앞당겼습니다.",
        description: affected > 0 ? `늘어난 기간과 겹치는 휴가 ${affected}건을 반려·취소했습니다.` : undefined,
        variant: "success",
      });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className={`max-w-md ${IMPACT_DIALOG_GRID}`}>
        <DialogHeader>
          <DialogTitle>휴직 기간 변경</DialogTitle>
          <DialogDescription>{absenceSummary(absence)}</DialogDescription>
        </DialogHeader>
        <div className="space-y-2">
          <Label htmlFor="absence-end-date">새 종료일 (마지막 휴직일)</Label>
          <Input
            id="absence-end-date"
            type="date"
            min={absence.startDate}
            max={maxEnd ?? undefined}
            value={endDate}
            onChange={(e) => setEndDate(e.target.value)}
          />
          <p className="text-xs text-muted-foreground">
            지금 종료일 {absence.endDate}보다 앞이면 조기 복직, 뒤면 연장입니다.
          </p>
          <p className="text-xs text-muted-foreground">
            {typesLoading
              ? "최대 기간을 불러오는 중…"
              : type
                ? `${maxPeriodLabel(type)} → 최대 종료일 ${maxEnd}`
                : `휴직 종류가 지워져 종류의 최대 기간 없이 연장할 수 있습니다(한 번에 최대 ${ABSENCE_ABSOLUTE_MAX_YEARS}년, ${maxEnd}까지).`}
            {" "}다른 휴직과 겹치게는 늘릴 수 없습니다.
          </p>
          {problem ? (
            endDate !== absence.endDate && <p className="text-xs text-destructive">{problem}</p>
          ) : (
            <p className="text-xs font-medium">
              {extending ? `연장 · ${diff}일 늘어남` : `조기 복직 · ${diff}일 줄어듦`} · 복직일 {addDays(endDate, 1)}
              {shortening && ". 직원은 이날부터 다시 로그인할 수 있습니다."}
            </p>
          )}
          <p className="text-xs text-muted-foreground">
            본인에게 알림과 메일로, 본인이 고른 메일 참조자에게 일정 공유 메일로 바뀐 기간을 알려 줍니다.
          </p>
          {previewing && extending && (
            <AbsenceImpactSection
              impact={impact.data}
              loading={impact.isLoading}
              error={impact.error}
              when="연장하면"
            />
          )}
          {previewing && shortening && <AbsenceAccrualSection accrual={impact.data?.accrual} />}
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button
            variant={affected > 0 ? "destructive" : "default"}
            onClick={() => save.mutate()}
            disabled={
              !!problem || typesLoading || save.isPending || (previewing && (impact.isFetching || !!impact.error))
            }
          >
            {extending ? (affected > 0 ? `연장하고 ${affected}건 처리` : "연장") : shortening ? "조기 복직" : "기간 변경"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 확정된 휴직 취소(사유 필수). 취소하면 휴직이 없던 일이 되고 직원은 바로 다시 로그인할 수 있다 */
function CancelDialog({ absence, onClose }: { absence: LeaveOfAbsence; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [reason, setReason] = useState("");
  const save = useMutation({
    mutationFn: () => absenceApi.cancel(absence.id, reason.trim()),
    onSuccess: () => {
      toast({ title: "휴직을 취소했습니다.", variant: "success" });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>휴직 취소</DialogTitle>
          <DialogDescription>
            {absenceSummary(absence)} — 취소하면 휴직이 없던 일이 되고, 직원은 바로 다시 로그인할 수 있습니다.
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-2">
          <Label htmlFor="absence-cancel-reason">취소 사유</Label>
          <textarea
            id="absence-cancel-reason"
            rows={3}
            maxLength={ABSENCE_REASON_MAX}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            className={TEXTAREA_CLASS}
            autoFocus
          />
          <p className="text-xs text-muted-foreground">취소 사유는 본인에게 알림과 메일로 전달됩니다.</p>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button variant="destructive" onClick={() => save.mutate()} disabled={!reason.trim() || save.isPending}>
            휴직 취소
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
