import { useEffect, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Search } from "lucide-react";
import { leaveApi } from "@/api/leave";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import {
  PagedTableBox,
  SortableTableHead,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  TABLE_STICKY_ACTION_CELL,
  TABLE_STICKY_ACTION_HEAD,
} from "@/components/ui/table";
import { localDateString } from "@/lib/dateFormat";
import { cn } from "@/lib/utils";
import { approverText, autoApprovalLabel, formatDays, formatLeaveAmount, formatPeriodSplit, formatSpecialRule, specialRuleTitle } from "@/lib/leaveFormat";
import AutoApprovedBadge from "@/features/leave/AutoApprovedBadge";
import DepartmentFilter from "@/components/DepartmentFilter";
import QueryError from "@/components/QueryError";
import { useTableSort } from "@/lib/useTableSort";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import { useAuthStore } from "@/store/auth";
import { LEAVE_STATUS_LABEL, type LeaveRequest, type LeaveRequestStatus } from "@/types";
import ForceCancelDialog from "./ForceCancelDialog";
import LeaveDetailDialog from "./LeaveDetailDialog";
import StatusReason from "./StatusReason";
import { LIST_PAGE_SIZE } from "@/lib/useClientPaging";

/** 서버에서 15건씩(팀·결재 대기와 같은 규칙, 2026-11-10 전에는 20건) */
const PAGE_SIZE = LIST_PAGE_SIZE;

/** 상태 보기: 기본은 캘린더에 보이는 휴가(승인 + 취소 요청 중) */
const STATUS_FILTERS: { value: string; label: string; statuses: LeaveRequestStatus[] }[] = [
  { value: "registered", label: "등록된 휴가 (승인·취소 요청)", statuses: ["APPROVED", "CANCEL_REQUESTED"] },
  { value: "pending", label: "결재 대기", statuses: ["PENDING"] },
  { value: "rejected", label: "반려", statuses: ["REJECTED"] },
  { value: "cancelled", label: "취소", statuses: ["CANCELLED"] },
  { value: "all", label: "전체", statuses: [] },
];

const STATUS_VARIANT: Record<LeaveRequestStatus, "default" | "success" | "warning" | "destructive" | "secondary"> = {
  PENDING: "warning",
  APPROVED: "success",
  REJECTED: "destructive",
  CANCEL_REQUESTED: "default",
  CANCELLED: "secondary",
};

const STATUS_RANK: LeaveRequestStatus[] = ["PENDING", "APPROVED", "CANCEL_REQUESTED", "REJECTED", "CANCELLED"];

function period(r: LeaveRequest): string {
  return r.startDate === r.endDate ? r.startDate : `${r.startDate} ~ ${r.endDate}`;
}

/** 결재자 칸에 마우스를 올리면 보이는 글: 좁은 칸에서 가려질 수 있는 자동 승인 표시까지 */
function approverTitle(r: LeaveRequest): string {
  const auto = autoApprovalLabel(r);
  return auto ? `${approverText(r)} · ${auto}` : approverText(r);
}

/**
 * 관리 › 휴가 관리 › "휴가 목록" 탭(예전 결재함 › 휴가 목록, 2026-11-19 사용자 요청으로 옮김): 캘린더에서 날짜를 눌러야 보이던 휴가를 목록으로 찾는다.
 * 팀장은 맡은 부서(하위 포함), 인사관리자·시스템 관리자는 전 직원. 승인된 휴가는 관리자가 여기서 강제 취소할 수 있다(본인 휴가 포함, 2026-10-27).
 * 취소 대기 건은 내가 결재할 수 있는 것(결재 대기 목록에 있는 것)만 "취소 승인"으로 결재 대기와 같은 결재 창을 연다(2026-11-10 사용자 요청).
 *
 * @param cancelApprovable 내가 결재할 수 있는 취소 요청(휴가 id → 결재 대기 목록의 그 건)
 * @param onApproveCancel  "취소 승인"을 누르면 결재 창을 연다
 * @param active           이 목록을 보고 있는지(←/→ 페이지 넘기기를 이 목록에서만. 휴가 관리는 한 번 연 탭을 숨겨 두기만 한다)
 */
export default function LeaveListTab({
  cancelApprovable,
  onApproveCancel,
  active = true,
}: {
  cancelApprovable: Map<number, LeaveRequest>;
  onApproveCancel: (request: LeaveRequest) => void;
  active?: boolean;
}) {
  const canForceCancel = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  // 기본 기간은 오늘부터 1년 뒤 같은 날까지(S11-08, 예: 2026-11-26 ~ 2027-11-26). 지난 휴가는 기간을 바꿔 찾는다
  const [statusFilter, setStatusFilter] = useState("registered");
  const [from, setFrom] = useState(() => localDateString(new Date()));
  const [to, setTo] = useState(() => {
    const now = new Date();
    return localDateString(new Date(now.getFullYear() + 1, now.getMonth(), now.getDate()));
  });
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [forceCancelling, setForceCancelling] = useState<LeaveRequest | null>(null);
  /** 줄을 눌러 여는 휴가 상세 */
  const [detail, setDetail] = useState<LeaveRequest | null>(null);

  const statuses = STATUS_FILTERS.find((f) => f.value === statusFilter)?.statuses ?? [];
  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ["leaveList", { search, statusFilter, from, to, page, departments: [...departmentIds] }],
    queryFn: () =>
      leaveApi.search({
        keyword: search || undefined,
        statuses,
        from: from || undefined,
        to: to || undefined,
        departmentIds: [...departmentIds],
        page,
        size: PAGE_SIZE,
      }),
    // 다음 페이지를 불러오는 동안 앞 페이지를 그대로 둔다(표 상자 높이·페이지 단추가 깜박이지 않게)
    placeholderData: (prev) => prev,
  });
  useArrowKeyNavigation({
    onPrev: active && page > 0 ? () => setPage((p) => p - 1) : null,
    onNext: active && data && page + 1 < data.totalPages ? () => setPage((p) => p + 1) : null,
  });
  // 강제 취소·실시간 갱신으로 마지막 페이지가 없어지면 남은 마지막 페이지로. 남은 게 한 쪽이면 페이지 버튼이 숨어
  // 빈 표에서 돌아갈 수 없었다(오류 분석 M10, 내 휴가와 같음)
  // (남은 건이 하나도 없으면 첫 페이지로. 불러오는 중에는 data 가 없어 건드리지 않는다)
  useEffect(() => {
    if (data && page > 0 && page >= data.totalPages) setPage(Math.max(data.totalPages - 1, 0));
  }, [data, page]);
  // 서버가 마지막으로 바뀐 때(신청·승인·반려·취소 등) 최신순으로 페이지를 나눠 주므로 열 정렬은 지금 페이지 안에서만 한다
  const { sorted, sort, toggle } = useTableSort(data?.content ?? [], {
    employee: (r) => r.employeeName,
    department: (r) => r.departmentName,
    type: (r) => r.leaveTypeName,
    period: (r) => `${r.startDate} ${r.endDate}`,
    days: (r) => r.days,
    reason: (r) => r.reason,
    status: (r) => STATUS_RANK.indexOf(r.status),
    approver: (r) => r.approverName,
  });

  const onSearch = (e: React.FormEvent) => {
    e.preventDefault();
    setPage(0);
    setSearch(keyword.trim());
  };

  const columns = 9;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-3">
        <div className="space-y-1">
          <Label htmlFor="leave-list-status" className="text-xs text-muted-foreground">상태</Label>
          <Select
            value={statusFilter}
            onValueChange={(v) => {
              setStatusFilter(v);
              setPage(0);
            }}
          >
            <SelectTrigger id="leave-list-status" className="w-[260px]">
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
          <Label id="leave-list-period" className="text-xs text-muted-foreground">기간 (이 기간과 겹치는 휴가)</Label>
          <div role="group" aria-labelledby="leave-list-period" className="flex items-center gap-1">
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
        <form onSubmit={onSearch} className="flex min-w-[240px] flex-1 gap-2">
          <div className="relative max-w-sm flex-1">
            <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
            <Input
              className="pl-9"
              aria-label="이름·부서·종류·결재자·상태 검색"
              placeholder="이름·부서·종류·결재자·상태 검색"
              value={keyword}
              onChange={(e) => setKeyword(e.target.value)}
              maxLength={100}
            />
          </div>
          <Button type="submit" variant="secondary">
            검색
          </Button>
          <DepartmentFilter
            selected={departmentIds}
            onChange={(next) => {
              setDepartmentIds(next);
              setPage(0);
            }}
          />
        </form>
      </div>

      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={!!data && data.totalPages > 1}>
          {/* 한 줄로 두고 좁으면 좌우로 민다(창을 줄이면 이름·부서가 아래로 꺾여 줄이 높아지던 것).
              칸 너비는 글 길이가 아니라 고정 값(table-fixed, 이벤트 로그와 같은 방식): 자동 너비면 쪽마다 들어 있는 글이 달라
              쪽을 넘길 때마다 칸 사이가 달라졌다(2026-11-10 사용자 요청). 넘치는 글은 말줄임(…)하고 마우스를 올리면 전체가 보인다.
              메뉴와 두 번째 사이드바를 다 펼친 1440px 화면에서도 관리 칸까지 가로 스크롤 없이 들어가게 칸 여백과 너비를 줄이고
              (예전 최소 너비 1280px 은 1680px 화면에서도 관리 칸을 스크롤 안에 숨겼다), 남는 폭은 사유가 쓴다. 넓은 화면(2xl)에서는
              기간·일수 등을 넓혀 덜 줄인다. 그보다 좁아 표가 밀려도 관리 칸은 오른쪽에 붙어 늘 보인다(2026-11-23) */}
          <Table className="min-w-[876px] table-fixed whitespace-nowrap [&_td]:px-2 [&_th]:px-2">
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="employee" sort={sort} onSort={toggle} className="w-[4.5rem]">신청자</SortableTableHead>
                <SortableTableHead sortKey="department" sort={sort} onSort={toggle} className="w-[5.5rem]">부서</SortableTableHead>
                <SortableTableHead sortKey="type" sort={sort} onSort={toggle} className="w-28 min-[1600px]:w-32">종류</SortableTableHead>
                <SortableTableHead sortKey="period" sort={sort} onSort={toggle} className="w-40 min-[1600px]:w-[11.5rem]">기간</SortableTableHead>
                <SortableTableHead sortKey="days" sort={sort} onSort={toggle} className="w-20 min-[1600px]:w-[6.5rem]">일수</SortableTableHead>
                <SortableTableHead sortKey="reason" sort={sort} onSort={toggle}>사유</SortableTableHead>
                <SortableTableHead sortKey="status" sort={sort} onSort={toggle} className="w-[5.5rem] min-[1600px]:w-[7.5rem]">상태</SortableTableHead>
                <SortableTableHead sortKey="approver" sort={sort} onSort={toggle} className="w-32 min-[1600px]:w-[10.5rem]">결재자</SortableTableHead>
                <TableHead className={cn("w-[5.25rem] text-right", TABLE_STICKY_ACTION_HEAD)}>관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {isLoading ? (
                <TableRow>
                  <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                    불러오는 중…
                  </TableCell>
                </TableRow>
              ) : sorted.length > 0 ? (
                sorted.map((r) => (
                  // 줄을 누르면(Enter·Space도) 내 휴가와 같은 휴가 상세 창
                  <TableRow
                    key={r.id}
                    tabIndex={0}
                    aria-label={`${r.employeeName} ${r.leaveTypeName} ${r.startDate} 상세 보기`}
                    className="cursor-pointer"
                    onClick={() => setDetail(r)}
                    onKeyDown={(e) => {
                      if (e.target === e.currentTarget && (e.key === "Enter" || e.key === " ")) {
                        e.preventDefault();
                        setDetail(r);
                      }
                    }}
                  >
                    <TableCell className="truncate font-medium" title={r.employeeName}>{r.employeeName}</TableCell>
                    <TableCell className="truncate" title={r.departmentName ?? ""}>{r.departmentName ?? "-"}</TableCell>
                    <TableCell>
                      <span className="flex min-w-0 items-center gap-2">
                        <span
                          className="inline-block h-3 w-3 shrink-0 rounded-full"
                          style={{ backgroundColor: r.leaveTypeColor }}
                        />
                        {/* 칸이 좁으면 규정 글자부터 줄이고 휴가 종류 이름은 남긴다 */}
                        <span className="max-w-[calc(100%-1.25rem)] shrink-0 truncate" title={r.leaveTypeName}>{r.leaveTypeName}</span>
                        {r.specialRuleName && (
                          <span className="min-w-0 truncate text-xs text-muted-foreground" title={specialRuleTitle(r)}>{formatSpecialRule(r)}</span>
                        )}
                      </span>
                    </TableCell>
                    <TableCell className="truncate" title={period(r)}>{period(r)}</TableCell>
                    <TableCell>
                      {/* 기산일을 걸친 휴가도 한 줄로: 아랫줄에 두면 그 줄만 높아져 쪽마다 표 높이가 달라졌다(2026-11-10 사용자 확인).
                          짧게 "다음 기간 N일"만 보이고 마우스를 올리면 "이번 기간 … · 다음 기간 …" 전체 */}
                      <div className="flex min-w-0 items-center gap-2">
                        <Badge variant="secondary" className="max-w-full shrink-0" title={formatLeaveAmount(r)}>
                          <span className="truncate">{formatLeaveAmount(r)}</span>
                        </Badge>
                        {formatPeriodSplit(r) && (
                          <span className="min-w-0 truncate text-xs text-muted-foreground" title={formatPeriodSplit(r) ?? undefined}>
                            다음 기간 {formatDays(r.nextPeriodDays ?? 0)}일
                          </span>
                        )}
                      </div>
                    </TableCell>
                    <TableCell className="truncate text-muted-foreground" title={r.reason ?? ""}>
                      {r.reason || "-"}
                    </TableCell>
                    <TableCell>
                      {/* 상태 배지와 사유를 한 줄로(휴대폰에서도 줄바꿈하지 않고 표를 좌우로 민다) */}
                      <div className="flex min-w-0 items-center gap-2 whitespace-nowrap">
                        <Badge variant={STATUS_VARIANT[r.status]} className="shrink-0">{LEAVE_STATUS_LABEL[r.status]}</Badge>
                        <StatusReason leave={r} />
                      </div>
                    </TableCell>
                    <TableCell>
                      {/* 이름을 먼저 보인다: 칸이 좁아 자동 승인 배지가 한 줄에 다 들어가지 않으면 배지는 아랫줄로 넘어가 가려진다
                          (높이를 한 줄로 고정, 줄 높이는 그대로). 그때는 이름에 마우스를 올리면 "· 자동 승인"까지 보인다.
                          이름 줄을 22px 로 맞춰 위에 붙인다: 이름 줄이 낮으면 넘어간 배지 윗테두리가 칸 아래에 1~2px 비쳤다 */}
                      <div className="flex h-[22px] min-w-0 flex-wrap content-start items-center gap-x-2 overflow-hidden whitespace-nowrap">
                        <span className="max-w-full truncate leading-[22px]" title={approverTitle(r)}>{approverText(r)}</span>
                        <AutoApprovedBadge leave={r} />
                      </div>
                    </TableCell>
                    {/* 버튼을 눌러도 상세 창이 열리지 않게(버튼은 -my-1 로 줄 높이를 늘리지 않는다: 버튼 있는 줄만 높아져 쪽마다 표 높이가 달랐다) */}
                    <TableCell className={cn("text-right", TABLE_STICKY_ACTION_CELL)} onClick={(e) => e.stopPropagation()}>
                      {canForceCancel && r.status === "APPROVED" && (
                        <Button
                          size="sm"
                          variant="ghost"
                          className="-my-1 h-7 px-2 text-destructive hover:text-destructive"
                          onClick={() => setForceCancelling(r)}
                        >
                          강제 취소
                        </Button>
                      )}
                      {r.status === "CANCEL_REQUESTED" && cancelApprovable.has(r.id) && (
                        <Button
                          size="sm"
                          variant="ghost"
                          className="-my-1 h-7 px-2 text-primary hover:text-primary"
                          onClick={() => onApproveCancel(cancelApprovable.get(r.id)!)}
                        >
                          취소 승인
                        </Button>
                      )}
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                    {isError ? "휴가 목록을 불러오지 못했습니다." : "조건에 맞는 휴가가 없습니다."}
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
        {data && data.totalPages > 1 && (
          <div className="flex items-center gap-2">
            <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
              이전
            </Button>
            <span>
              {page + 1} / {data.totalPages}
            </span>
            <Button
              variant="outline"
              size="sm"
              disabled={page + 1 >= data.totalPages}
              onClick={() => setPage((p) => p + 1)}
            >
              다음
            </Button>
          </div>
        )}
      </div>

      {forceCancelling && <ForceCancelDialog leave={forceCancelling} onClose={() => setForceCancelling(null)} />}
      {detail && <LeaveDetailDialog leave={detail} showEmployee onClose={() => setDetail(null)} />}
    </div>
  );
}
