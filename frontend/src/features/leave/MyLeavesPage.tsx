import { useEffect, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import QueryError from "@/components/QueryError";
import LeaveDetailDialog from "./LeaveDetailDialog";
import { Plus, CalendarDays, CalendarRange, CirclePause, Gift, X } from "lucide-react";
import { leaveApi } from "@/api/leave";
import { LEAVE_STATUS_LABEL, type LeaveRequest, type LeaveRequestStatus } from "@/types";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { Card, CardContent } from "@/components/ui/card";
import { Badge } from "@/components/ui/badge";
import {
  PagedTableBox,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  SortableTableHead,
} from "@/components/ui/table";
import { useTableSort } from "@/lib/useTableSort";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import { todayString } from "@/lib/dateFormat";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { extractErrorMessage } from "@/api/client";
import { useAuthStore } from "@/store/auth";
import { approverText, formatDays, formatLeaveAmount, formatSpecialRule, specialRuleTitle } from "@/lib/leaveFormat";
import AutoApprovedBadge from "@/features/leave/AutoApprovedBadge";
import { LeaveRequestFields, useLeaveRequestForm } from "./LeaveRequestForm";
import { formatSpans, ruleAutoFill, type DateSpan } from "@/lib/dateSpans";
import { LIST_PAGE_SIZE } from "@/lib/useClientPaging";
import DateRangePickerDialog from "@/features/calendar/DateRangePickerDialog";
import MyAwardsTab, { AwardApplyDialog } from "@/features/award/MyAwardsTab";
import MyAbsencesTab, { AbsenceApplyDialog } from "@/features/absence/MyAbsencesTab";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { MY_LEAVES_TABS, sectionOf } from "@/lib/pageSections";

const STATUS_VARIANT: Record<LeaveRequestStatus, "default" | "success" | "warning" | "destructive" | "secondary"> = {
  PENDING: "warning",
  APPROVED: "success",
  REJECTED: "destructive",
  CANCEL_REQUESTED: "warning",
  CANCELLED: "secondary",
};

const STATUS_RANK: LeaveRequestStatus[] = ["PENDING", "APPROVED", "CANCEL_REQUESTED", "REJECTED", "CANCELLED"];

/** 서버에서 15건씩(팀·결재함과 같은 규칙, 2026-11-10 전에는 20건) */
const PAGE_SIZE = LIST_PAGE_SIZE;

const SHOW_PAST_KEY = "annualLeave.myLeavesShowPast";

/** 줄 안의 취소 버튼: 상태 배지(22px)와 같은 높이로 맞춰 버튼이 있는 줄만 높아지지 않게 */
const ROW_BUTTON = "h-[22px] px-2 py-0";

export default function MyLeavesPage() {
  const user = useAuthStore((s) => s.user);
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const [open, setOpen] = useState(false);
  const [applyingAward, setApplyingAward] = useState(false);
  const [applyingAbsence, setApplyingAbsence] = useState(false);
  const [requestWarning, setRequestWarning] = useState<string | null>(null);
  /** 줄을 눌러 여는 휴가 상세 */
  const [detail, setDetail] = useState<LeaveRequest | null>(null);
  const canCancelOwn = !!user;
  const today = todayString();
  // 탭: 휴가 신청 내역(기본) · 포상(?tab=awards, 포상 메일의 바로가기) · 휴직(?tab=absence, 휴직 알림·메일의 바로가기)
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(MY_LEAVES_TABS, params.get("tab")).value;

  const balanceQuery = useQuery({ queryKey: ["myBalance"], queryFn: () => leaveApi.myBalance() });
  // 서버가 신청한 때 최신순으로 20건씩 나눠 준다. 지난 신청(반려·취소 포함)도 볼 수 있게 페이지를 넘긴다
  const [page, setPage] = useState(0);
  // 이미 지나간 휴가도 보기(기본 켜짐). 고른 값은 이 브라우저에 기억한다
  const [showPast, setShowPast] = useState(() => {
    try {
      return localStorage.getItem(SHOW_PAST_KEY) !== "false";
    } catch {
      return true;
    }
  });
  const changeShowPast = (value: boolean) => {
    setShowPast(value);
    setPage(0);
    try {
      localStorage.setItem(SHOW_PAST_KEY, String(value));
    } catch {
      // 저장소를 못 쓰면 이번 화면에서만
    }
  };
  const requestsQuery = useQuery({
    queryKey: ["myRequests", { page, showPast }],
    queryFn: () => leaveApi.myRequests(page, PAGE_SIZE, showPast),
    placeholderData: (prev) => prev,
  });
  const totalPages = requestsQuery.data?.totalPages ?? 0;
  useArrowKeyNavigation({
    onPrev: page > 0 ? () => setPage((p) => p - 1) : null,
    onNext: page + 1 < totalPages ? () => setPage((p) => p + 1) : null,
  });
  // 취소 등으로 마지막 페이지가 없어지면 남은 마지막 페이지로
  useEffect(() => {
    if (totalPages > 0 && page >= totalPages) setPage(totalPages - 1);
  }, [page, totalPages]);
  const balance = balanceQuery.data;
  const requests = requestsQuery.data;
  const loadError = balanceQuery.error ?? requestsQuery.error;
  const { sorted, sort, toggle } = useTableSort(requests?.content ?? [], {
    type: (r) => r.leaveTypeName,
    period: (r) => `${r.startDate} ${r.endDate}`,
    days: (r) => r.days,
    // 상태는 처리 흐름 순(대기 → 승인 → 취소대기 → 반려 → 취소)
    status: (r) => STATUS_RANK.indexOf(r.status),
    approver: (r) => r.approverName,
  });

  const cancel = useMutation({
    mutationFn: ({ id, approved }: { id: number; approved: boolean }) =>
      leaveApi.cancel(id).then((r) => ({ r, approved })),
    onSuccess: ({ r, approved }) => {
      toast({
        title: !approved
          ? "신청이 취소되었습니다."
          : r.status === "CANCELLED"
            ? "휴가 취소가 자동 승인 설정으로 인해 자동승인 되었습니다."
            : "취소 요청되었습니다. 결재자가 승인하면 확정됩니다.",
        variant: "success",
      });
      invalidateLeaveData(qc);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <div className="space-y-6">
      {requestWarning && (
        <p role="alert" className="rounded-md border border-amber-300 bg-amber-50 p-3 text-sm text-amber-900">
          {requestWarning}
        </p>
      )}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h1 className="text-2xl font-bold">내 휴가</h1>
          <p className="text-sm text-muted-foreground">잔여 연차 확인 및 휴가 신청</p>
        </div>
        {/* 포상휴가·휴직 신청도 탭을 거치지 않고 바로(2026-10-26 사용자 요청, 휴직도 같게) */}
        <div className="flex flex-wrap gap-2">
          <Button variant="outline" onClick={() => setApplyingAbsence(true)}>
            <CirclePause className="h-4 w-4" /> 휴직 신청
          </Button>
          <Button variant="outline" onClick={() => setApplyingAward(true)}>
            <Gift className="h-4 w-4" /> 포상휴가 신청
          </Button>
          <Button onClick={() => setOpen(true)}>
            <Plus className="h-4 w-4" /> 휴가 신청
          </Button>
        </div>
      </div>

      {/* 실패를 잔여 0일·"신청 내역이 없습니다"로 보이지 않게 */}
      {loadError && (
        <QueryError
          error={loadError}
          onRetry={() => {
            void balanceQuery.refetch();
            void requestsQuery.refetch();
          }}
        />
      )}
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <StatCard label="잔여 연차" value={balance?.remaining ?? 0} accent />
        <StatCard label="부여" value={balance?.granted ?? 0}
          sub={balance?.awarded ? `+ 포상 ${formatDays(balance.awarded)}일` : undefined} />
        <StatCard label="사용" value={balance?.used ?? 0} />
        <StatCard label="대기중" value={balance?.pending ?? 0} />
      </div>
      {/* 탭과 "지난 휴가 보기"는 표 카드 밖, 위에 둔다. 연차 사용 기간·다음 기간 예약 줄은 없앴다(2026-10-21 사용자 요청) */}
      <Tabs value={tab} onValueChange={(v) => setParams(v === MY_LEAVES_TABS[0].value ? {} : { tab: v }, { replace: true })}>
      <div className="flex items-center justify-between gap-2">
        <TabsList>
          {MY_LEAVES_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        {tab === MY_LEAVES_TABS[0].value && (
        <label className="flex items-center gap-2 text-sm text-muted-foreground">
          <input
            type="checkbox"
            className="h-4 w-4 shrink-0 accent-primary"
            checked={showPast}
            onChange={(e) => changeShowPast(e.target.checked)}
          />
          <span className="whitespace-nowrap">지난 휴가 보기</span>
        </label>
        )}
      </div>

      <TabsContent value="requests" className="space-y-6">
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="type" sort={sort} onSort={toggle}>종류</SortableTableHead>
                <SortableTableHead sortKey="period" sort={sort} onSort={toggle}>기간</SortableTableHead>
                <SortableTableHead sortKey="days" sort={sort} onSort={toggle}>일수</SortableTableHead>
                <SortableTableHead sortKey="status" sort={sort} onSort={toggle}>상태</SortableTableHead>
                <SortableTableHead sortKey="approver" sort={sort} onSort={toggle}>결재자</SortableTableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {requests && requests.content.length > 0 ? (
                sorted.map((r) => (
                  <TableRow
                    key={r.id}
                    tabIndex={0}
                    aria-label={`${r.leaveTypeName} ${r.startDate} 상세 보기`}
                    className="h-12 cursor-pointer"
                    onClick={() => setDetail(r)}
                    onKeyDown={(e) => {
                      if (e.target === e.currentTarget && (e.key === "Enter" || e.key === " ")) {
                        e.preventDefault();
                        setDetail(r);
                      }
                    }}
                  >
                    <TableCell>
                      <span className="inline-flex items-center gap-2">
                        <span
                          className="inline-block h-3 w-3 rounded-full"
                          style={{ backgroundColor: r.leaveTypeColor }}
                        />
                        {r.leaveTypeName}
                        {r.specialRuleName && (
                          <span className="text-xs text-muted-foreground" title={specialRuleTitle(r)}>{formatSpecialRule(r)}</span>
                        )}
                      </span>
                    </TableCell>
                    <TableCell>
                      {r.startDate}
                      {r.startDate !== r.endDate && ` ~ ${r.endDate}`}
                    </TableCell>
                    {/* 줄 높이가 같게 한 줄로만. 기간별 차감·사유 같은 긴 내용은 줄을 눌러 상세에서 */}
                    <TableCell className="whitespace-nowrap">
                      {formatLeaveAmount(r)}
                      {r.forfeitedDays > 0 && (
                        <span className="ml-2 text-xs text-muted-foreground">
                          연차 {formatDays(r.forfeitedDays)}일 소멸
                        </span>
                      )}
                    </TableCell>
                    <TableCell>
                      <Badge variant={STATUS_VARIANT[r.status]}>{LEAVE_STATUS_LABEL[r.status]}</Badge>
                    </TableCell>
                    <TableCell className="text-muted-foreground">
                      <div className="flex items-center gap-2 whitespace-nowrap">
                        {approverText(r)}
                        <AutoApprovedBadge leave={r} />
                      </div>
                    </TableCell>
                    {/* 취소 버튼을 눌러도 상세 창이 열리지 않게 */}
                    <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                      {canCancelOwn && r.employeeId === user?.id && r.status === "PENDING" && (
                        <Button
                          size="sm"
                          variant="ghost"
                          className={ROW_BUTTON}
                          disabled={cancel.isPending}
                          onClick={async () => {
                            const ok = await confirm({
                              title: "휴가 신청을 취소할까요?",
                              description: `${r.leaveTypeName} ${r.startDate}${r.startDate !== r.endDate ? ` ~ ${r.endDate}` : ""} (${formatLeaveAmount(r)})`,
                              confirmText: "신청 취소",
                              cancelText: "닫기",
                              destructive: true,
                            });
                            if (ok) cancel.mutate({ id: r.id, approved: false });
                          }}
                        >
                          <X className="h-4 w-4" /> 취소
                        </Button>
                      )}
                      {/* 시작한 휴가는 서버가 취소 요청을 받지 않는다(이미 시작된 휴가) */}
                      {canCancelOwn && r.employeeId === user?.id && r.status === "APPROVED" && r.startDate > today && (
                        <Button
                          size="sm"
                          variant="ghost"
                          className={ROW_BUTTON}
                          disabled={cancel.isPending}
                          onClick={async () => {
                            const ok = await confirm({
                              title: "승인된 휴가의 취소를 요청할까요?",
                              description: `${r.leaveTypeName} ${r.startDate}${r.startDate !== r.endDate ? ` ~ ${r.endDate}` : ""} (${formatLeaveAmount(r)})\n결재자가 승인하면 취소가 확정됩니다. 취소 자동 승인이 켜져 있으면 바로 취소됩니다.`,
                              confirmText: "취소 요청",
                              cancelText: "닫기",
                            });
                            if (ok) cancel.mutate({ id: r.id, approved: true });
                          }}
                        >
                          <X className="h-4 w-4" /> 취소 요청
                        </Button>
                      )}
                      {r.status === "CANCEL_REQUESTED" && (
                        <span className="text-xs text-muted-foreground">취소 승인 대기</span>
                      )}
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={6} className="py-8 text-center text-muted-foreground">
                    {requestsQuery.isError ? (
                      "신청 내역을 불러오지 못했습니다."
                    ) : (
                      <>
                        <CalendarDays className="mx-auto mb-2 h-8 w-8 opacity-40" />
                        {requestsQuery.isLoading ? "불러오는 중…" : "신청 내역이 없습니다."}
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

      {totalPages > 1 && (
        <div className="flex items-center justify-between text-sm text-muted-foreground">
          <span>총 {requestsQuery.data?.totalElements ?? 0}건</span>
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
        </div>
      )}

      </TabsContent>
      <TabsContent value="awards">
        <MyAwardsTab />
      </TabsContent>
      <TabsContent value="absence">
        <MyAbsencesTab active={tab === "absence"} />
      </TabsContent>
      </Tabs>

      {detail && <LeaveDetailDialog leave={detail} onClose={() => setDetail(null)} />}

      {/* 신청하면 포상 탭으로 옮겨 방금 낸 신청이 보이게 */}
      {applyingAward && (
        <AwardApplyDialog onClose={() => setApplyingAward(false)} onApplied={() => setParams({ tab: "awards" }, { replace: true })} />
      )}
      {/* 휴직도 신청하면 휴직 탭으로. 결재할 사람이 없으면 위에 안내를 띄운다(휴가 신청과 같음) */}
      {applyingAbsence && (
        <AbsenceApplyDialog
          onClose={() => setApplyingAbsence(false)}
          onApplied={(warning) => {
            setRequestWarning(warning);
            setParams({ tab: "absence" }, { replace: true });
          }}
        />
      )}
      {open && <LeaveRequestDialog onClose={() => setOpen(false)} onSaved={(warning) => {
        setRequestWarning(warning ?? null);
        setOpen(false);
      }} />}
    </div>
  );
}

function StatCard({ label, value, accent, sub }: { label: string; value: number; accent?: boolean; sub?: string }) {
  return (
    <Card className={accent ? "border-primary/40 bg-primary/5" : undefined}>
      <CardContent className="p-4">
        <p className="text-sm text-muted-foreground">{label}</p>
        <p className={`mt-1 text-2xl font-bold ${accent ? "text-primary" : ""}`}>{formatDays(value)}<span className="ml-1 text-sm font-normal text-muted-foreground">일</span>
          {sub && <span className="ml-2 text-sm font-medium text-primary">{sub}</span>}</p>
      </CardContent>
    </Card>
  );
}

/**
 * 휴가 신청 창(내 휴가·대시보드에서 연다). 날짜는 일정과 내 휴가만 보이는 달력에서 누를 때마다 넣고 빼며,
 * 떨어진 날짜는 나눠서 여러 건으로 신청한다(캘린더 화면과 같은 규칙).
 */
export function LeaveRequestDialog({ onClose, onSaved }: {
  onClose: () => void;
  onSaved: (warning?: string | null) => void;
}) {
  const [dates, setDates] = useState<string[]>([]);
  const [spans, setSpans] = useState<DateSpan[]>([]);
  const [picking, setPicking] = useState(false);
  // 달력에서 고르기에 내 휴가(승인·결재 대기)도 그려 이미 신청한 날을 피하게 한다
  const me = useAuthStore((s) => s.user);
  const form = useLeaveRequestForm({
    spans,
    onSaved,
    onAutoDates: (picked, pickedSpans) => {
      setDates(picked);
      setSpans(pickedSpans);
    },
  });
  const { isPartial } = form;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>휴가 신청</DialogTitle>
          <DialogDescription className="sr-only">날짜와 종류를 고르면 신청할 수 있는지와 차감 일수를 바로 확인합니다.</DialogDescription>
        </DialogHeader>
        <LeaveRequestFields
          form={form}
          dates={
            <div className="space-y-2">
              <Label>날짜</Label>
              <div className="flex items-center gap-2">
                <p className="flex-1 text-sm font-medium">
                  {form.sendSpans.length > 0 ? formatSpans(form.sendSpans) : "고른 날짜 없음"}
                </p>
                <Button type="button" size="sm" variant="outline" onClick={() => setPicking(true)}>
                  <CalendarRange className="h-4 w-4" /> 달력에서 고르기
                </Button>
              </div>
              {form.sendSpans.length > 1 && (
                <p className="text-xs text-primary">
                  떨어진 날짜는 나눠서 {form.sendSpans.length}건으로 신청합니다. 결재는 건마다 따로 합니다.
                </p>
              )}
            </div>
          }
        />
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button onClick={form.submit} disabled={!form.canSubmit}>
            {form.sendSpans.length > 1 ? `${form.sendSpans.length}건 신청` : "신청"}
          </Button>
        </DialogFooter>
      </DialogContent>
      {picking && (
        <DateRangePickerDialog
          title="신청할 날짜 선택"
          initialDates={isPartial ? dates.slice(0, 1) : dates}
          single={isPartial}
          workdayOnly
          bridge="workday"
          employee={me ? { id: me.id, name: me.name } : null}
          autoFill={ruleAutoFill(form.selectedRule)}
          onPick={(picked, pickedSpans) => {
            setDates(picked);
            setSpans(pickedSpans);
            setPicking(false);
          }}
          onClose={() => setPicking(false)}
        />
      )}
    </Dialog>
  );
}
