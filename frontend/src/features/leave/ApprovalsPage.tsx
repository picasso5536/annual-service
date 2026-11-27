import { useEffect, useState } from "react";
import { Link, Navigate, useSearchParams } from "react-router-dom";
import { LEAVE_LIST_PATH, approvalSectionOf, approvalTabs } from "@/lib/pageSections";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invalidateLeaveData } from "@/lib/invalidate";
import QueryError from "@/components/QueryError";
import axios from "axios";
import { AlertTriangle, CalendarPlus, Check, CirclePause, Gift, X, Inbox, Search } from "lucide-react";
import { leaveApi } from "@/api/leave";
import { AwardApprovalTab } from "@/features/award/AwardsPage";
import AbsenceListTab from "@/features/absence/AbsenceListTab";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent } from "@/components/ui/card";
import { Badge } from "@/components/ui/badge";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Tabs, TabsContent } from "@/components/ui/tabs";
import {
  PagedTableBox,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  SortableTableHead,
  TABLE_STICKY_ACTION_CELL,
  TABLE_STICKY_ACTION_HEAD,
} from "@/components/ui/table";
import { cn } from "@/lib/utils";
import { useTableSort } from "@/lib/useTableSort";
import { useClientPaging } from "@/lib/useClientPaging";
import PageButtons from "@/components/PageButtons";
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
import type { LeaveRequest } from "@/types";
import { approverText, formatDays, formatLeaveAmount, formatPeriodSplit, formatSpecialRule, specialRuleTitle, REASON_MAX } from "@/lib/leaveFormat";
import { formatDateTime } from "@/lib/dateFormat";
import LeaveRegisterDialog from "./LeaveRegisterDialog";
import { AbsenceRegisterDialog } from "@/features/absence/AbsencesPage";

/** 결재 창: review = 신청 내용을 보고 승인(또는 반려로 넘어감), reject = 반려 사유 입력 */
export type DecisionTarget = { req: LeaveRequest; step: "review" | "reject" };

function isCancelRequest(r: LeaveRequest): boolean {
  return r.status === "CANCEL_REQUESTED";
}

/** 확인창용 요약: "홍길동 · 연차 2026-10-14 ~ 2026-10-15 (2일)" */
function summary(r: LeaveRequest): string {
  const period = r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`;
  const rule = r.specialRuleName ? ` ${formatSpecialRule(r)}` : "";
  return `${r.employeeName} · ${r.leaveTypeName}${rule} ${period} (${formatLeaveAmount(r)})`;
}

/** 구분: "연차 신청", "공가 신청", "연차 취소 요청" */
function kindLabel(r: LeaveRequest): string {
  return `${r.leaveTypeName} ${r.status === "CANCEL_REQUESTED" ? "취소 요청" : "신청"}`;
}

/** 구분 칸에 마우스를 올리면 보이는 전체 글(칸이 좁아 말줄임될 때): "경조사 휴가 신청 · 규정" */
function kindTitle(r: LeaveRequest): string {
  return r.specialRuleName ? `${kindLabel(r)} · ${formatSpecialRule(r)}` : kindLabel(r);
}

/** 기간 칸: 하루면 그날, 여러 날이면 "시작 ~ 끝" */
function periodText(r: LeaveRequest): string {
  return r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`;
}

/** 사유 칸: 취소 요청이면 취소 사유 */
function reasonText(r: LeaveRequest): string | null {
  return (r.status === "CANCEL_REQUESTED" ? r.cancelReason : r.reason) ?? null;
}

type KindFilter = "ALL" | "PENDING" | "CANCEL_REQUESTED";
const KIND_FILTERS: { value: KindFilter; label: string }[] = [
  { value: "ALL", label: "전체" },
  { value: "PENDING", label: "승인 요청" },
  { value: "CANCEL_REQUESTED", label: "취소 요청" },
];

const RECENT_MS = 24 * 60 * 60 * 1000;

/** 결재가 들어온 지 24시간이 안 된 요청 */
function isRecent(r: LeaveRequest): boolean {
  return Date.now() - new Date(r.requestedAt).getTime() < RECENT_MS;
}

/** 검색어가 신청자·부서·종류(규정 이름 포함)·구분·사유(취소 사유 포함) 중 하나에 들어 있는지. 대소문자는 가리지 않는다 */
function matchesKeyword(r: LeaveRequest, keyword: string): boolean {
  const q = keyword.toLowerCase();
  return [r.employeeName, r.departmentName, r.leaveTypeName, r.specialRuleName, kindLabel(r), r.reason, r.cancelReason]
    .some((v) => v?.toLowerCase().includes(q));
}

/** 다른 결재자가 먼저 처리한 신청(409): 목록을 새로 불러와야 한다. */
function isAlreadyProcessed(e: unknown): boolean {
  return axios.isAxiosError(e) && e.response?.status === 409;
}

export default function ApprovalsPage() {
  const qc = useQueryClient();
  const canRegister = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  const [registering, setRegistering] = useState(false);
  // 탭은 주소(?tab=)로 고른다. 탭 목록은 화면에 두지 않고 운영 › 관리의 두 번째 사이드바(좁은 화면은 화면 위 가로 탭)에 있다
  // (2026-11-19 사용자 결정). 건수도 거기에 붙는다
  const [params, setParams] = useSearchParams();
  // 포상 결재 탭은 인사관리자·시스템 관리자만(팀장이 ?tab=award 로 와도 결재 대기로)
  const tabs = approvalTabs(canRegister);
  const current = approvalSectionOf(tabs, params.get("tab"));
  const tab = current.value;
  const absenceTab = tab === "absence-list";
  // 예전 "휴직 결재" 주소(?tab=absence, 이미 보낸 알림·메일)는 지금 휴직 결재(?tab=absence-list)의 결재 대기 보기로 바꾼다(2026-11-19 사용자 결정)
  const legacyAbsenceTab = params.get("tab")?.toLowerCase() === "absence";
  useEffect(() => {
    if (legacyAbsenceTab) setParams({ tab: "absence-list", status: "pending" }, { replace: true });
  }, [legacyAbsenceTab, setParams]);

  const [deciding, setDeciding] = useState<DecisionTarget | null>(null);

  const { data: pending = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["pendingApprovals"],
    queryFn: leaveApi.pending,
  });
  const [kindFilter, setKindFilter] = useState<KindFilter>("ALL");
  // 신청자·부서·종류·사유 검색(2026-10-28 사용자 요청: 결재 대기에도 검색). 대기 목록은 한 번에 다 받으므로 화면에서 거른다
  const [keyword, setKeyword] = useState("");
  const matched = keyword.trim() ? pending.filter((r) => matchesKeyword(r, keyword.trim())) : pending;
  const countOf = (k: KindFilter) => (k === "ALL" ? matched.length : matched.filter((r) => r.status === k).length);
  const shown = kindFilter === "ALL" ? matched : matched.filter((r) => r.status === kindFilter);
  // 서버가 결재가 들어온 때 최신순으로 준다(취소 요청은 취소를 요청한 때)
  const { sorted, sort, toggle } = useTableSort(shown, {
    // 구분: 종류 이름 순, 같은 종류에서는 신청 → 취소 요청
    kind: (r) => `${r.leaveTypeName} ${r.status === "CANCEL_REQUESTED" ? 1 : 0}`,
    employee: (r) => r.employeeName,
    department: (r) => r.departmentName,
    period: (r) => `${r.startDate} ${r.endDate}`,
    days: (r) => r.days,
    reason: (r) => (r.status === "CANCEL_REQUESTED" ? r.cancelReason : r.reason),
  });
  // 15건씩 페이지(팀과 같은 규칙, 2026-11-10). 검색·구분·정렬을 바꾸면 첫 페이지로. ←/→ 는 이 탭을 볼 때만
  const {
    pageRows,
    page: currentPage,
    totalPages,
    setPage,
  } = useClientPaging(sorted, [keyword, kindFilter, sort], tab === "pending");

  const invalidate = () => invalidateLeaveData(qc);

  // 예전 결재 › 휴가 목록(?tab=list)은 관리 › 휴가 관리 › 휴가 목록으로 옮겼다(2026-11-19 사용자 요청). 방문 기록에는 남기지 않는다
  if (params.get("tab")?.toLowerCase() === "list") return <Navigate to={LEAVE_LIST_PATH} replace />;

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          {/* 제목은 지금 고른 결재 항목(예전 "결재함" 메뉴가 없어져 탭 이름이 화면 이름이다) */}
          <h1 className="text-2xl font-bold">{current.label}</h1>
          <p className="text-sm text-muted-foreground">
            휴가·휴직 신청{canRegister && "과 포상 신청"}을 승인하거나 반려합니다. 결재자 한 명이 승인하면 확정됩니다.
          </p>
        </div>
        {/* 휴직 결재에서는 휴직 직접 등록(휴직 관리와 같은 창), 포상 결재에서는 포상 관리 › 지급으로 가는 "포상 지급",
            나머지는 휴가 직접 등록(2026-11-19 사용자 결정) */}
        {canRegister &&
          (absenceTab ? (
            <Button onClick={() => setRegistering(true)}>
              <CirclePause className="h-4 w-4" /> 휴직 직접 등록
            </Button>
          ) : tab === "award" ? (
            <Button asChild>
              <Link to="/admin/awards?tab=grant">
                <Gift className="h-4 w-4" /> 포상 지급
              </Link>
            </Button>
          ) : (
            <Button onClick={() => setRegistering(true)}>
              <CalendarPlus className="h-4 w-4" /> 휴가 직접 등록
            </Button>
          ))}
      </div>

      {/* 탭은 주소(?tab=award)와 맞춘다: 상단 위치 표시와 두 번째 사이드바가 지금 탭을 보여 준다 */}
      <Tabs value={tab}>
        {canRegister && (
          <TabsContent value="award">
            <AwardApprovalTab />
          </TabsContent>
        )}
        <TabsContent value="pending" className="space-y-3">
          {/* 실패를 "대기 중인 결재가 없습니다"로 보이면 결재할 건이 없다고 오해한다 */}
          {isError && <QueryError error={error} onRetry={() => void refetch()} />}
          <div className="flex flex-wrap items-end gap-3">
            <div className="space-y-1">
              <Label htmlFor="approval-kind" className="text-xs text-muted-foreground">구분</Label>
              <Select value={kindFilter} onValueChange={(v) => setKindFilter(v as KindFilter)}>
                <SelectTrigger id="approval-kind" className="w-[180px]">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  {KIND_FILTERS.map((f) => (
                    <SelectItem key={f.value} value={f.value}>
                      {f.label} ({countOf(f.value)})
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
            </div>
            {/* 입력하는 대로 거른다(대기 목록은 화면에 다 있어 검색 단추가 필요 없다) */}
            <div className="relative w-full max-w-sm sm:w-auto sm:flex-1">
              <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                className="pl-9"
                aria-label="신청자·부서·종류·사유 검색"
                placeholder="신청자·부서·종류·사유 검색"
                value={keyword}
                onChange={(e) => setKeyword(e.target.value)}
              />
            </div>
          </div>
          <Card>
            <CardContent className="p-0">
              <PagedTableBox paged={totalPages > 1}>
              {/* 한 줄로 두고 좁으면 좌우로 민다(창을 줄이면 이름·부서·날짜가 아래로 꺾여 줄이 높아지던 것).
                  칸 너비는 고정(table-fixed)이고 남는 폭은 사유가 쓴다: 메뉴와 두 번째 사이드바를 다 펼친 1440px 화면에서도
                  결재 버튼까지 가로 스크롤 없이 보이게 칸 여백을 줄이고, 넘치는 글은 말줄임(…)·마우스를 올리면 전체(2026-11-23).
                  그보다 좁아 표가 밀려도 결재 칸은 오른쪽에 붙어 늘 보인다 */}
              <Table className="min-w-[880px] table-fixed whitespace-nowrap [&_td]:px-2 [&_th]:px-2">
                <TableHeader>
                  <TableRow>
                    <SortableTableHead sortKey="kind" sort={sort} onSort={toggle} className="w-[11.5rem]">구분</SortableTableHead>
                    <SortableTableHead sortKey="employee" sort={sort} onSort={toggle} className="w-[4.5rem]">신청자</SortableTableHead>
                    <SortableTableHead sortKey="department" sort={sort} onSort={toggle} className="w-[5.5rem]">부서</SortableTableHead>
                    <SortableTableHead sortKey="period" sort={sort} onSort={toggle} className="w-40 2xl:w-[11.5rem]">기간</SortableTableHead>
                    <SortableTableHead sortKey="days" sort={sort} onSort={toggle} className="w-28 2xl:w-32">일수</SortableTableHead>
                    <SortableTableHead sortKey="reason" sort={sort} onSort={toggle}>사유</SortableTableHead>
                    <TableHead className={cn("w-[12.25rem] text-right", TABLE_STICKY_ACTION_HEAD)}>결재</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {isLoading ? (
                    <TableRow>
                      <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                        불러오는 중…
                      </TableCell>
                    </TableRow>
                  ) : shown.length > 0 ? (
                    pageRows.map((r) => (
                      // 줄을 누르면(Enter·Space도) 승인 버튼과 같은 결재 창: 신청 내용을 보고 승인하거나 반려로 넘어간다
                      <TableRow
                        key={r.id}
                        tabIndex={0}
                        aria-label={`${r.employeeName} ${kindLabel(r)} ${r.startDate} 결재 창 열기`}
                        className="cursor-pointer"
                        onClick={() => setDeciding({ req: r, step: "review" })}
                        onKeyDown={(e) => {
                          if (e.target === e.currentTarget && (e.key === "Enter" || e.key === " ")) {
                            e.preventDefault();
                            setDeciding({ req: r, step: "review" });
                          }
                        }}
                      >
                        <TableCell title={kindTitle(r)}>
                          {/* 한 줄로(휴대폰에서도 "본인 신청"이 아랫줄로 내려가지 않게, 표는 좌우로 민다). 칸보다 길면 종류·규정 글자를 줄인다 */}
                          <div className="flex min-w-0 items-center gap-2 overflow-hidden whitespace-nowrap">
                            {isRecent(r) && (
                              <Badge className="shrink-0" title="들어온 지 24시간이 안 된 요청입니다">최신</Badge>
                            )}
                            <span className="inline-flex min-w-0 items-center gap-2 whitespace-nowrap font-medium">
                              <span
                                className="inline-block h-3 w-3 shrink-0 rounded-full"
                                style={{ backgroundColor: r.leaveTypeColor }}
                              />
                              <span className={cn("truncate", r.status === "CANCEL_REQUESTED" && "text-destructive")}>
                                {kindLabel(r)}
                              </span>
                            </span>
                            {r.specialRuleName && (
                              <span className="min-w-0 truncate text-xs text-muted-foreground" title={specialRuleTitle(r)}>{formatSpecialRule(r)}</span>
                            )}
                            {r.ownRequest && (
                              <Badge variant="warning" className="shrink-0" title="결재자 본인의 신청입니다(자가 승인)">
                                본인 신청
                              </Badge>
                            )}
                          </div>
                          {/* 휴대폰 폭에서는 긴 경고가 줄을 길게 늘여 숨긴다. 결재 창에는 그대로 나온다(2026-11-27 사용자 요청) */}
                          {r.approvalWarning && (
                            <p className="mt-1 whitespace-normal text-xs text-amber-700 max-sm:hidden">⚠ {r.approvalWarning}</p>
                          )}
                        </TableCell>
                        <TableCell className="truncate font-medium" title={r.employeeName}>{r.employeeName}</TableCell>
                        <TableCell className="truncate" title={r.departmentName ?? undefined}>{r.departmentName ?? "-"}</TableCell>
                        <TableCell className="truncate" title={periodText(r)}>{periodText(r)}</TableCell>
                        <TableCell>
                          <div className="flex min-w-0 items-center gap-2">
                            <Badge variant="secondary" className="max-w-full" title={formatLeaveAmount(r)}>
                              <span className="truncate">{formatLeaveAmount(r)}</span>
                            </Badge>
                            {r.forfeitedDays > 0 && (
                              <span className="min-w-0 truncate text-xs text-muted-foreground">
                                연차 {formatDays(r.forfeitedDays)}일 소멸
                              </span>
                            )}
                          </div>
                          {formatPeriodSplit(r) && (
                            <p className="mt-1 truncate text-xs text-muted-foreground" title={formatPeriodSplit(r) ?? undefined}>
                              {formatPeriodSplit(r)}
                            </p>
                          )}
                        </TableCell>
                        <TableCell className="truncate text-muted-foreground" title={reasonText(r) ?? undefined}>
                          {reasonText(r) ?? "-"}
                        </TableCell>
                        {/* 버튼은 각자 단계(승인 창·반려 사유)로 바로 연다: 줄 클릭으로 번지지 않게 */}
                        <TableCell className={TABLE_STICKY_ACTION_CELL} onClick={(e) => e.stopPropagation()}>
                          {/* 두 버튼은 같은 너비: "승인"과 "취소 승인", "반려"와 "취소 반려"가 줄마다 들쭉날쭉하지 않게(2026-10-21 사용자 요청).
                              칸 폭을 줄이려고 버튼 안 여백과 아이콘 간격만 좁혔다(2026-11-23) */}
                          <div className="flex justify-end gap-1">
                            <Button size="sm" className="w-[5.5rem] gap-1 px-2" onClick={() => setDeciding({ req: r, step: "review" })}>
                              <Check className="h-4 w-4" /> {isCancelRequest(r) ? "취소 승인" : "승인"}
                            </Button>
                            <Button
                              size="sm"
                              variant="outline"
                              className="w-[5.5rem] gap-1 px-2"
                              onClick={() => setDeciding({ req: r, step: "reject" })}
                            >
                              <X className="h-4 w-4" /> {isCancelRequest(r) ? "취소 반려" : "반려"}
                            </Button>
                          </div>
                        </TableCell>
                      </TableRow>
                    ))
                  ) : (
                    <TableRow>
                      <TableCell colSpan={7} className="py-10 text-center text-muted-foreground">
                        {isError ? (
                          "결재 목록을 불러오지 못했습니다."
                        ) : (
                          <>
                            <Inbox className="mx-auto mb-2 h-8 w-8 opacity-40" />
                            {keyword.trim() && pending.length > 0
                              ? `"${keyword.trim()}"에 맞는 결재가 없습니다.`
                              : kindFilter === "ALL"
                              ? "대기 중인 결재가 없습니다."
                              : `대기 중인 ${KIND_FILTERS.find((f) => f.value === kindFilter)?.label}이 없습니다.`}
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
          <PageButtons page={currentPage} totalPages={totalPages} onChange={setPage} />
        </TabsContent>
        {/* 휴직 결재(2026-11-19 사용자 요청으로 "휴직 목록"에서 이름만 바꿈): 휴가 목록과 같은 범위의 결재 대기 휴직 신청만(2026-11-23 사용자 요청,
            휴가 결재·포상 결재와 같게). 내가 결재할 수 있는 줄에 승인·반려. 확정·반려·취소된 휴직은 관리 › 휴직 관리에서 본다 */}
        <TabsContent value="absence-list">
          <AbsenceListTab active={tab === "absence-list"} pendingOnly />
        </TabsContent>
      </Tabs>

      {deciding && (
        <DecisionDialog
          key={deciding.req.id}
          target={deciding}
          onStep={(step) => setDeciding({ ...deciding, step })}
          onClose={() => setDeciding(null)}
          onDone={() => {
            setDeciding(null);
            invalidate();
          }}
        />
      )}

      {registering &&
        (absenceTab ? (
          <AbsenceRegisterDialog onClose={() => setRegistering(false)} />
        ) : (
          <LeaveRegisterDialog onClose={() => setRegistering(false)} />
        ))}
    </div>
  );
}

/**
 * 결재 창(관리 › 휴가 관리 › 휴가 목록의 "취소 승인"도 이 창을 쓴다). 승인 버튼은 신청 내용(취소 요청은 원래 신청 사유·처음 승인·취소 사유까지)을 보여 주고 이 창에서 승인하거나
 * 반려로 넘어간다. 반려 버튼은 같은 내용 아래에 반려 사유를 받는다.
 */
export function DecisionDialog({
  target,
  onStep,
  onClose,
  onDone,
}: {
  target: DecisionTarget;
  onStep: (step: DecisionTarget["step"]) => void;
  onClose: () => void;
  onDone: () => void;
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const [reason, setReason] = useState("");
  const r = target.req;
  const isCancel = isCancelRequest(r);
  const rejecting = target.step === "reject";

  const onError = (e: unknown) => {
    toast({ title: extractErrorMessage(e), variant: "destructive" });
    // 다른 결재자가 먼저 처리했으면 창을 닫고 목록을 새로 불러온다
    if (isAlreadyProcessed(e)) onDone();
  };
  const approve = useMutation({
    mutationFn: () => (isCancel ? leaveApi.approveCancel(r.id) : leaveApi.approve(r.id)),
    onSuccess: () => {
      toast({ title: isCancel ? "취소 요청을 승인했습니다." : "승인되었습니다.", variant: "success" });
      onDone();
    },
    onError,
  });
  const reject = useMutation({
    mutationFn: () => (isCancel ? leaveApi.rejectCancel(r.id, reason) : leaveApi.reject(r.id, reason)),
    onSuccess: () => {
      toast({ title: "반려되었습니다.", variant: "success" });
      onDone();
    },
    onError,
  });
  const busy = approve.isPending || reject.isPending;

  const onReject = async () => {
    const ok = await confirm({
      title: isCancel ? "휴가 취소 요청을 반려할까요?" : "휴가 신청을 반려할까요?",
      description: `${summary(r)}\n사유: ${reason.trim() || "(미기재)"}`,
      confirmText: "반려",
      destructive: true,
    });
    if (ok) reject.mutate();
  };

  const title = rejecting
    ? `${r.employeeName} 님의 ${isCancel ? "취소 요청 반려" : "신청 반려"}`
    : isCancel
      ? "휴가 취소 요청 승인"
      : r.ownRequest
        ? "본인 신청 자가 승인"
        : "휴가 승인";

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>
            {rejecting
              ? "반려 사유는 신청자에게 알림과 메일로 전달됩니다."
              : isCancel
                ? "승인하면 휴가가 취소되고 차감된 연차가 복원됩니다."
                : r.ownRequest
                  ? "자가 승인 기록이 이벤트 로그에 남습니다."
                  : "신청 내용을 확인하고 승인하거나 반려합니다."}
          </DialogDescription>
        </DialogHeader>
        <RequestDetails r={r} />
        {rejecting && (
          <div className="space-y-2">
            <Label htmlFor="reject-reason">반려 사유</Label>
            <Input
              id="reject-reason"
              value={reason}
              maxLength={REASON_MAX}
              onChange={(e) => setReason(e.target.value)}
              placeholder="사유를 입력하세요"
              autoFocus
            />
          </div>
        )}
        {/* 결재 버튼은 왼쪽, 닫기는 오른쪽 끝에 따로(승인과 닫기를 헷갈려 누르지 않게). 휴대폰에서는 승인·반려 아래 맨 끝 */}
        <DialogFooter className="flex-col sm:justify-between">
          <div className="flex flex-col-reverse gap-2 sm:flex-row">
            {rejecting ? (
              <Button variant="destructive" onClick={onReject} disabled={busy}>
                반려
              </Button>
            ) : (
              <>
                <Button variant="outline" onClick={() => onStep("reject")} disabled={busy}>
                  <X className="h-4 w-4" /> {isCancel ? "취소 반려" : "반려"}
                </Button>
                <Button onClick={() => approve.mutate()} disabled={busy}>
                  <Check className="h-4 w-4" /> {isCancel ? "취소 승인" : "승인"}
                </Button>
              </>
            )}
          </div>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 결재 창의 신청 내용. 취소 요청은 원래 신청 사유와 처음 승인, 취소 사유를 함께 보여 준다. */
function RequestDetails({ r }: { r: LeaveRequest }) {
  const isCancel = isCancelRequest(r);
  return (
    <div className="space-y-2">
      <dl className="grid grid-cols-[6.5rem_1fr] gap-x-3 gap-y-1.5 rounded-md bg-muted px-3 py-2 text-sm">
        <dt className="text-muted-foreground">신청자</dt>
        <dd className="flex flex-wrap items-center gap-x-2">
          {r.employeeName}
          {r.departmentName && <span className="text-muted-foreground">({r.departmentName})</span>}
          {r.ownRequest && <Badge variant="warning">본인 신청</Badge>}
        </dd>
        <dt className="text-muted-foreground">휴가 구분</dt>
        <dd className="flex flex-wrap items-center gap-x-2">
          <span className="inline-flex items-center gap-2">
            <span className="inline-block h-3 w-3 shrink-0 rounded-full" style={{ backgroundColor: r.leaveTypeColor }} />
            {r.leaveTypeName}
          </span>
          {r.specialRuleName && <span className="text-xs text-muted-foreground" title={specialRuleTitle(r)}>{formatSpecialRule(r)}</span>}
        </dd>
        <dt className="text-muted-foreground">기간</dt>
        <dd>{r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`}</dd>
        <dt className="text-muted-foreground">일수</dt>
        <dd>
          {formatLeaveAmount(r)}
          {r.forfeitedDays > 0 && (
            <span className="ml-2 text-xs text-muted-foreground">연차 {formatDays(r.forfeitedDays)}일 소멸</span>
          )}
          {formatPeriodSplit(r) && <p className="text-xs text-muted-foreground">{formatPeriodSplit(r)}</p>}
        </dd>
        <dt className="text-muted-foreground">신청 사유</dt>
        <dd className="whitespace-pre-wrap break-words">{r.reason?.trim() || "미기재"}</dd>
        <dt className="text-muted-foreground">신청일</dt>
        <dd>{formatDateTime(r.createdAt)}</dd>
        {isCancel && (
          <>
            {r.approverName && (
              <>
                <dt className="text-muted-foreground">승인</dt>
                <dd>
                  {approverText(r)}
                  {r.autoApproved && <span className="text-muted-foreground"> (자동 승인)</span>}
                  {r.approvedAt && <span className="text-muted-foreground"> · {formatDateTime(r.approvedAt)}</span>}
                </dd>
              </>
            )}
            <dt className="font-medium text-destructive">취소 사유</dt>
            <dd className="whitespace-pre-wrap break-words">{r.cancelReason?.trim() || "미기재"}</dd>
            <dt className="text-muted-foreground">취소 요청일</dt>
            <dd>{formatDateTime(r.requestedAt)}</dd>
          </>
        )}
      </dl>
      {/* 결재 경고(팀 최소 보류 인원 부족 등)는 확인창과 같은 노란 상자로 눈에 띄게 */}
      {r.approvalWarning && (
        <p
          role="alert"
          className="flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-900"
        >
          <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
          <span className="whitespace-pre-line">{r.approvalWarning}</span>
        </p>
      )}
    </div>
  );
}
