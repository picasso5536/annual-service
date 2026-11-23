import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Search, ShieldCheck } from "lucide-react";
import { auditApi } from "@/api/audit";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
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
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { formatDateTime, todayString } from "@/lib/dateFormat";
import { periodError, startOfLastMonths, wholeYear } from "./auditPeriod";
import { useTableSort } from "@/lib/useTableSort";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";

// 삭제·반려성 동작은 붉은 배지로 강조
const NEGATIVE_ACTIONS = new Set(["DELETE", "reject", "cancel", "cancel_reject", "force_cancel"]);

// 빠른 기간 단추(오늘까지 최근 n개월)
const QUICK_PERIODS = [
  { label: "최근 1개월", months: 1 },
  { label: "3개월", months: 3 },
  { label: "6개월", months: 6 },
  { label: "1년", months: 12 },
] as const;

/** 처음 기간: 오늘(한국 날짜)까지 최근 6개월 */
function initialPeriod() {
  const to = todayString();
  return { from: startOfLastMonths(to, 6), to };
}

export default function AuditLogPage() {
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  // 시간 순서는 불러온 페이지 안이 아니라 기간 안 전체 기록에서 정한다(서버가 정렬해 페이지를 나눈다). 기본 최신순
  const [timeOrder, setTimeOrder] = useState<"asc" | "desc">("desc");
  // 조회 기간은 늘 붙는다(서버도 값이 없으면 최근 6개월, 한 번에 1년까지). 바뀌면 바로 1페이지부터 다시 불러온다
  const [period, setPeriod] = useState(initialPeriod);
  // 연도 고르기 칸에 보이는 값. 연도를 고른 직후에만 그 연도이고, 날짜·빠른 단추로 바꾸면 비워 칸끼리 어긋나지 않게 한다
  const [pickedYear, setPickedYear] = useState("");
  const periodProblem = periodError(period.from, period.to);

  const changePeriod = (next: { from: string; to: string }, year = "") => {
    setPeriod(next);
    setPickedYear(year);
    setPage(0);
  };

  const { data: years } = useQuery({ queryKey: ["auditLogYears"], queryFn: auditApi.years });
  const { data: loaded, isLoading } = useQuery({
    queryKey: ["auditLogs", { search, from: period.from, to: period.to, page, timeOrder }],
    queryFn: () => auditApi.list(search, period, page, 30, timeOrder),
    // 기간이 거꾸로이거나 1년을 넘으면 요청하지 않는다(서버도 같은 문장으로 거절한다)
    enabled: periodProblem === null,
    // 다음 페이지를 불러오는 동안 앞 페이지를 그대로 둔다(표 상자 높이·페이지 단추가 깜박이지 않게)
    placeholderData: (prev) => prev,
  });
  // 기간이 잘못된 동안에는 앞 기간의 목록을 보여 주지 않는다(placeholderData 가 남겨 두는 것을 가린다)
  const data = periodProblem === null ? loaded : undefined;
  useArrowKeyNavigation({
    onPrev: page > 0 ? () => setPage((p) => p - 1) : null,
    onNext: data && page + 1 < data.totalPages ? () => setPage((p) => p + 1) : null,
  });
  // 시간 말고 다른 칸의 정렬은 지금 페이지 안에서만 한다
  const { sorted, sort: pageSort, toggle: togglePageSort, clear: clearPageSort } = useTableSort(data?.content ?? [], {
    time: (a) => a.createdAt,
    actor: (a) => a.actorName,
    action: (a) => a.actionLabel,
    entity: (a) => `${a.entityLabel ?? a.entityType} ${a.entityId ?? ""}`,
    result: (a) => a.success,
    detail: (a) => a.detail,
  });

  // 시간 칸을 누르면 전체 기록의 순서를 최신순 ↔ 오래된 순으로 바꿔 첫 페이지부터 다시 불러온다
  type SortKey = "time" | "actor" | "action" | "entity" | "result" | "detail";
  const sort = pageSort ?? { key: "time" as SortKey, dir: timeOrder };
  const toggle = (key: SortKey) => {
    if (key !== "time") {
      togglePageSort(key);
      return;
    }
    clearPageSort();
    if (pageSort) return; // 다른 칸 정렬을 풀고 지금 시간 순서(서버 순서)로 돌아온다
    setTimeOrder(timeOrder === "desc" ? "asc" : "desc");
    setPage(0);
  };

  const onSearch = (e: React.FormEvent) => {
    e.preventDefault();
    setPage(0);
    setSearch(keyword);
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="flex items-center gap-2 text-2xl font-bold">
          <ShieldCheck className="h-6 w-6 text-primary" /> 이벤트 로그
        </h1>
        <p className="text-sm text-muted-foreground">
          시스템 전반의 생성·수정·삭제·로그인 등 모든 활동 기록입니다. 처음에는 최근 6개월, 한 번에 1년까지 볼 수
          있습니다.
        </p>
      </div>

      <div className="space-y-1">
        <div className="flex flex-wrap items-center gap-2">
          <Input
            type="date"
            aria-label="기간 시작일"
            className="w-[150px]"
            min="1900-01-01"
            max="9999-12-31"
            value={period.from}
            onChange={(e) => changePeriod({ ...period, from: e.target.value })}
          />
          <span className="text-muted-foreground">~</span>
          <Input
            type="date"
            aria-label="기간 종료일"
            className="w-[150px]"
            min="1900-01-01"
            max="9999-12-31"
            value={period.to}
            onChange={(e) => changePeriod({ ...period, to: e.target.value })}
          />
          <div className="flex flex-wrap gap-1">
            {QUICK_PERIODS.map((q) => (
              <Button
                key={q.months}
                type="button"
                variant="outline"
                size="sm"
                onClick={() => {
                  const to = todayString();
                  changePeriod({ from: startOfLastMonths(to, q.months), to });
                }}
              >
                {q.label}
              </Button>
            ))}
          </div>
          {/* 1년보다 오래된 기록을 볼 때: 그해 1월 1일 ~ 12월 31일을 기간에 채운다. 목록은 가장 오래된 기록의 연도부터 올해까지 */}
          <Select
            value={pickedYear}
            onValueChange={(v) => changePeriod(wholeYear(Number(v)), v)}
            disabled={!years || years.length === 0}
          >
            <SelectTrigger className="h-9 w-32" aria-label="연도로 기간 고르기">
              <SelectValue placeholder="연도 고르기" />
            </SelectTrigger>
            <SelectContent>
              {years?.map((y) => (
                <SelectItem key={y} value={String(y)}>
                  {y}년
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
        {periodProblem && (
          <p className="text-sm text-destructive" role="alert">
            {periodProblem}
          </p>
        )}
      </div>

      <form onSubmit={onSearch} className="flex flex-wrap gap-2">
        <div className="relative min-w-0 max-w-lg flex-1">
          <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            className="pl-9"
            aria-label="사용자·동작·대상·결과·날짜·시각 검색"
            placeholder="사용자·동작·대상·결과·날짜(2026-10-01)·시각(13:01) 검색"
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            maxLength={100}
          />
        </div>
        <Button type="submit" variant="secondary">
          검색
        </Button>
      </form>

      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={!!data && data.totalPages > 1}>
          {/* 칸 너비를 글자 길이가 아니라 고정 값으로 정한다(table-fixed). 자동 너비면 쪽마다 들어 있는 글이 달라
              쪽을 넘길 때마다 칸 사이가 달라졌다(2026-11-05 사용자 확인). 넘치는 글은 말줄임(…)하고 마우스를 올리면 전체가 보인다 */}
          <Table className="min-w-[960px] table-fixed">
            <TableHeader>
              <TableRow>
                {/* 로그 번호 = 기록 id(2026-11-19 사용자 요청). 기록 순서라 시간 순과 같아 따로 정렬하지 않는다 */}
                <TableHead className="w-[80px]">번호</TableHead>
                <SortableTableHead sortKey="time" sort={sort} onSort={toggle} className="w-[170px]">시간</SortableTableHead>
                <SortableTableHead sortKey="actor" sort={sort} onSort={toggle} className="w-[130px]">사용자</SortableTableHead>
                <SortableTableHead sortKey="action" sort={sort} onSort={toggle} className="w-[170px]">동작</SortableTableHead>
                <SortableTableHead sortKey="entity" sort={sort} onSort={toggle} className="w-[150px]">대상</SortableTableHead>
                <SortableTableHead sortKey="result" sort={sort} onSort={toggle} className="w-[80px]">결과</SortableTableHead>
                <SortableTableHead sortKey="detail" sort={sort} onSort={toggle}>상세</SortableTableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {isLoading ? (
                <TableRow>
                  <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                    불러오는 중…
                  </TableCell>
                </TableRow>
              ) : data && data.content.length > 0 ? (
                sorted.map((a) => (
                  <TableRow key={a.id}>
                    <TableCell className="whitespace-nowrap tabular-nums text-muted-foreground">{a.id}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {formatDateTime(a.createdAt)}
                    </TableCell>
                    <TableCell className="truncate font-medium" title={a.actorName}>{a.actorName}</TableCell>
                    <TableCell className="truncate" title={a.actionLabel}>
                      <Badge variant={NEGATIVE_ACTIONS.has(a.action) ? "destructive" : "secondary"}>
                        {a.actionLabel}
                      </Badge>
                    </TableCell>
                    <TableCell className="truncate">
                      {a.entityLabel ?? a.entityType}
                      {a.entityId && <span className="text-muted-foreground"> #{a.entityId}</span>}
                    </TableCell>
                    <TableCell>
                      <Badge variant={a.success ? "success" : "destructive"}>
                        {a.success ? "성공" : "실패"}
                      </Badge>
                    </TableCell>
                    <TableCell className="truncate text-xs text-muted-foreground" title={a.detail}>
                      {a.detail}
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={7} className="py-10 text-center text-muted-foreground">
                    {periodProblem
                      ? "기간을 확인해 주세요."
                      : search
                        ? "기록이 없습니다."
                        : "이 기간에 맞는 기록이 없습니다."}
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
          </PagedTableBox>
        </CardContent>
      </Card>

      {data && data.totalPages > 1 && (
        <div className="flex items-center justify-center gap-2">
          <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
            이전
          </Button>
          <span className="text-sm text-muted-foreground">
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
  );
}
