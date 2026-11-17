import { useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CirclePause } from "lucide-react";
import { absenceApi } from "@/api/absences";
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
import type { AbsenceStatus, LeaveOfAbsence } from "@/types";
import {
  ABSENCE_REASON_MAX,
  AbsenceStatusBadge,
  AbsenceTypeCell,
  absenceHandling,
  absencePeriod,
  absenceSummary,
  addDays,
  isDate,
} from "./absenceUi";

/** 상태 보기: 기본은 결재 대기와 확정 */
const STATUS_FILTERS: { value: string; label: string; statuses: AbsenceStatus[] }[] = [
  { value: "active", label: "결재 대기 · 확정", statuses: ["PENDING", "APPROVED"] },
  { value: "approved", label: "확정 (승인·등록)", statuses: ["APPROVED"] },
  { value: "pending", label: "결재 대기", statuses: ["PENDING"] },
  { value: "rejected", label: "반려", statuses: ["REJECTED"] },
  { value: "withdrawn", label: "철회", statuses: ["WITHDRAWN"] },
  { value: "cancelled", label: "취소", statuses: ["CANCELLED"] },
  { value: "all", label: "전체", statuses: [] },
];

/** 줄 안의 버튼: 줄 높이를 늘리지 않게(-my-1) */
const ROW_BUTTON = "-my-1 h-7 px-2";

/**
 * 휴직 목록(서버에서 15건씩, 시작일 최신순). 결재함 "휴가 목록"과 같은 범위: 인사관리자·시스템 관리자는 전 직원,
 * 팀장은 맡은 직원만(서버가 정한다). 확정된 휴직의 조기 복직·취소는 인사관리자·시스템 관리자에게만 보인다(결정 5).
 * 결재함 › 휴직 목록 탭과 휴직 관리 화면이 함께 쓴다.
 *
 * @param active 이 목록을 보고 있는지(←/→ 페이지 넘기기를 이 목록에서만)
 */
export default function AbsenceListTab({ active }: { active: boolean }) {
  const canManage = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  const today = todayString();
  const [statusFilter, setStatusFilter] = useState("active");
  // 휴직은 길어서 기간은 비워 두면 조건 없음(휴가 목록처럼 올해로 묶지 않는다)
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [page, setPage] = useState(0);
  const [shortening, setShortening] = useState<LeaveOfAbsence | null>(null);
  const [cancelling, setCancelling] = useState<LeaveOfAbsence | null>(null);

  const statuses = STATUS_FILTERS.find((f) => f.value === statusFilter)?.statuses ?? [];
  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ["absences", "list", { statusFilter, from, to, page, departments: [...departmentIds] }],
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
  const columns = canManage ? 9 : 8;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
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
            <Table className="min-w-[1240px] table-fixed whitespace-nowrap">
              <TableHeader>
                <TableRow>
                  <TableHead className="w-[100px]">직원</TableHead>
                  <TableHead className="w-[120px]">부서</TableHead>
                  <TableHead className="w-[190px]">종류</TableHead>
                  <TableHead className="w-[190px]">기간</TableHead>
                  <TableHead className="w-[70px]">일수</TableHead>
                  <TableHead className="w-[150px]">상태</TableHead>
                  <TableHead className="w-[160px]">처리</TableHead>
                  <TableHead>사유</TableHead>
                  {canManage && <TableHead className="w-[150px] text-right">관리</TableHead>}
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
                        <TableCell>{a.days}일</TableCell>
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
                        {canManage && (
                          <TableCell className="text-right">
                            {a.status === "APPROVED" && (
                              <div className="flex justify-end gap-1">
                                {/* 하루짜리는 더 앞당길 수 없다 */}
                                {a.endDate > a.startDate && (
                                  <Button size="sm" variant="ghost" className={ROW_BUTTON} onClick={() => setShortening(a)}>
                                    조기 복직
                                  </Button>
                                )}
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
                        )}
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
                          조건에 맞는 휴직이 없습니다.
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

      {shortening && <ShortenDialog absence={shortening} onClose={() => setShortening(null)} />}
      {cancelling && <CancelDialog absence={cancelling} onClose={() => setCancelling(null)} />}
    </div>
  );
}

/**
 * 조기 복직: 종료일(마지막 휴직일)을 앞당긴다. 새 종료일은 시작일 이상, 지금 종료일 미만(연장은 아직 없음).
 * 직원은 새 종료일 다음 날(복직일)부터 다시 로그인할 수 있다.
 */
function ShortenDialog({ absence, onClose }: { absence: LeaveOfAbsence; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const latest = addDays(absence.endDate, -1);
  const [endDate, setEndDate] = useState(latest);
  const valid = isDate(endDate) && endDate >= absence.startDate && endDate < absence.endDate;
  const save = useMutation({
    mutationFn: () => absenceApi.shorten(absence.id, endDate),
    onSuccess: () => {
      toast({ title: "휴직 종료일을 앞당겼습니다.", variant: "success" });
      invalidateAbsenceData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>조기 복직</DialogTitle>
          <DialogDescription>{absenceSummary(absence)}</DialogDescription>
        </DialogHeader>
        <div className="space-y-2">
          <Label htmlFor="absence-shorten-end">새 종료일 (마지막 휴직일)</Label>
          <Input
            id="absence-shorten-end"
            type="date"
            min={absence.startDate}
            max={latest}
            value={endDate}
            onChange={(e) => setEndDate(e.target.value)}
          />
          <p className={valid ? "text-xs text-muted-foreground" : "text-xs text-destructive"}>
            {valid
              ? `복직일 ${addDays(endDate, 1)}. 직원은 이날부터 다시 로그인할 수 있습니다.`
              : `${absence.startDate} ~ ${latest} 사이에서 고르세요. 늘리는 것(연장)은 아직 할 수 없습니다.`}
          </p>
          <p className="text-xs text-muted-foreground">본인에게 알림과 메일로 바뀐 기간을 알려 줍니다.</p>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button onClick={() => save.mutate()} disabled={!valid || save.isPending}>
            조기 복직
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
