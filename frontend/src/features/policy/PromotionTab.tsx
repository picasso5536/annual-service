import { useEffect, useMemo, useState } from "react";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useSearchParams } from "react-router-dom";
import { MailWarning, Search, Send } from "lucide-react";
import { promotionApi, type PromotionTarget } from "@/api/policy";
import { extractErrorMessage } from "@/api/client";
import { formatDays } from "@/lib/leaveFormat";
import { formatDateTime } from "@/lib/dateFormat";
import { useTableSort } from "@/lib/useTableSort";
import DepartmentFilter from "@/components/DepartmentFilter";
import { Button } from "@/components/ui/button";
import { Badge } from "@/components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import {
  SortableTableHead,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import PromotionAutoSettings from "./PromotionAutoSettings";

const MONTHS = [6, 5, 4, 3, 2, 1];

/** 남은 날이 적을수록 눈에 띄게: 2개월 이하 빨강, 4개월 이하 노랑 */
function urgency(daysLeft: number): "destructive" | "warning" | "secondary" {
  if (daysLeft <= 61) return "destructive";
  if (daysLeft <= 122) return "warning";
  return "secondary";
}

/**
 * 정책 → 촉진 · 미사용: "수동 발송"(대상을 골라 직접 보냄)과 "자동 설정"(연차 촉진 자동 발송) 두 칸으로 나눈다.
 * 2026-11-06 자동 설정 카드를 자동화 탭에서 옮겼다(같은 일이라 한곳에, 사용자 요청). 지금 칸은 ?sub=auto 로 주소에 남아
 * 자동화 탭의 작업 줄에서 바로 자동 설정으로 올 수 있다. 두 칸 모두 띄워 두고 숨기기만 해서, 칸을 오가도 고치던 입력이 남는다.
 */
export default function PromotionTab() {
  const [params, setParams] = useSearchParams();
  const sub = params.get("sub") === "auto" ? "auto" : "manual";
  const changeSub = (v: string) => {
    const next = new URLSearchParams(params);
    if (v === "auto") next.set("sub", "auto");
    else next.delete("sub");
    setParams(next, { replace: true });
  };
  return (
    <Tabs value={sub} onValueChange={changeSub}>
      <TabsList>
        <TabsTrigger value="manual">수동 발송</TabsTrigger>
        <TabsTrigger value="auto">자동 설정</TabsTrigger>
      </TabsList>
      <TabsContent value="manual" forceMount className="data-[state=inactive]:hidden">
        <PromotionManual />
      </TabsContent>
      <TabsContent value="auto" forceMount className="data-[state=inactive]:hidden">
        <PromotionAutoSettings />
      </TabsContent>
    </Tabs>
  );
}

/**
 * 수동 발송: 사용 기한(직원별 연차 기간의 마지막 날)이 N개월 안이고 남은 연차가 있는 직원을 찾아
 * 골라서 안내(앱 알림 + 메일)를 보낸다. 남은 기간은 서버가 계산한다.
 */
function PromotionManual() {
  const { toast } = useToast();
  const confirm = useConfirm();
  const qc = useQueryClient();
  const [months, setMonths] = useState(6);
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());

  // 조회 범위를 바꾸는 동안에는 이전 목록을 보여 준다(새 목록이 오기 전에 선택이 풀리지 않게)
  const { data: targets = [], isLoading, isPlaceholderData } = useQuery({
    queryKey: ["promotionTargets", months, search, [...departmentIds]],
    queryFn: () => promotionApi.targets(months, search, [...departmentIds]),
    placeholderData: keepPreviousData,
  });

  const onSearch = (e: React.FormEvent) => {
    e.preventDefault();
    setSearch(keyword.trim());
  };

  // 조회 범위·검색어가 바뀌어 목록에서 빠진 직원은 선택에서도 뺀다(보이지 않는 사람에게 보내지 않게)
  useEffect(() => {
    if (isPlaceholderData) return;
    const visible = new Set(targets.map((t) => t.employeeId));
    setSelected((prev) => {
      const next = new Set([...prev].filter((id) => visible.has(id)));
      return next.size === prev.size ? prev : next;
    });
  }, [targets, isPlaceholderData]);

  const { sorted, sort, toggle } = useTableSort(targets, {
    name: (t) => t.name,
    department: (t) => t.department,
    end: (t) => t.periodEnd,
    granted: (t) => t.granted,
    used: (t) => t.used,
    pending: (t) => t.pending,
    remaining: (t) => t.remaining,
    last: (t) => t.lastNotifiedAt,
  });

  const allSelected = targets.length > 0 && selected.size === targets.length;
  const someSelected = selected.size > 0 && !allSelected;
  const noEmail = useMemo(
    () => targets.filter((t) => selected.has(t.employeeId) && !t.hasEmail).length,
    [targets, selected],
  );

  const toggleAll = () =>
    setSelected(allSelected ? new Set() : new Set(targets.map((t) => t.employeeId)));
  const toggleOne = (id: number) =>
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  const send = useMutation({
    mutationFn: (ids: number[]) => promotionApi.send(ids),
    onSuccess: (r) => {
      toast({
        title: `${r.sent}명에게 촉진 안내를 보냈습니다. (메일 ${r.mailed}명)`,
        description: r.skipped > 0 ? `${r.skipped}명은 그 사이 대상이 아니게 되어 보내지 않았습니다.` : undefined,
        variant: "success",
      });
      setSelected(new Set());
      // 자동 설정의 "지금 실행하면 보낼 대상"과 알림도 바뀐다
      for (const key of ["promotionTargets", "automation", "notifications"]) void qc.invalidateQueries({ queryKey: [key] });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const onSend = async () => {
    const ok = await confirm({
      title: `${selected.size}명에게 연차 사용 촉진 안내를 보낼까요?`,
      description:
        "앱 알림과 메일이 발송되며 되돌릴 수 없습니다." +
        (noEmail > 0 ? ` 메일 주소가 없는 ${noEmail}명은 앱 알림만 받습니다.` : ""),
      confirmText: "발송",
    });
    if (ok) send.mutate([...selected]);
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">연차 사용 촉진</CardTitle>
        <p className="text-sm text-muted-foreground">
          사용 기한(직원별 연차 기간의 마지막 날)이 다가오는데 남은 연차가 있는 직원입니다. 결재 대기는 신청만 해 두고
          아직 승인되지 않은 일수입니다. 골라서 안내를 보내면 남은 기간을 계산해 메일과 앱 알림으로 알립니다.
        </p>
      </CardHeader>
      <CardContent className="space-y-4">
        <div className="flex flex-wrap items-end gap-2">
          <div className="space-y-1">
            <Label htmlFor="promotion-months" className="text-xs">사용 기한까지</Label>
            <Select value={String(months)} onValueChange={(v) => setMonths(Number(v))}>
              <SelectTrigger id="promotion-months" className="w-[160px]">
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {MONTHS.map((m) => (
                  <SelectItem key={m} value={String(m)}>
                    {m}개월 이하
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>
          <form onSubmit={onSearch} className="flex min-w-[240px] max-w-sm flex-1 gap-2">
            <div className="relative flex-1">
              <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                className="pl-9"
                aria-label="이름·부서 검색"
                placeholder="이름·부서 검색"
                value={keyword}
                onChange={(e) => setKeyword(e.target.value)}
                maxLength={100}
              />
            </div>
            <Button type="submit" variant="secondary">
              검색
            </Button>
          </form>
          <DepartmentFilter selected={departmentIds} onChange={setDepartmentIds} />
          <span className="pb-2 text-sm text-muted-foreground">
            대상 {targets.length}명 · 선택 {selected.size}명
          </span>
          <Button className="ml-auto" size="sm" onClick={onSend} disabled={selected.size === 0 || send.isPending}>
            <Send className="h-4 w-4" /> 선택한 {selected.size}명에게 촉진 안내 발송
          </Button>
        </div>
        {/* 한 줄로 두고 좁으면 좌우로 민다(창을 줄이면 이름·부서·숫자가 아래로 꺾여 줄이 높아지던 것).
            칸 너비는 고정(table-fixed)이고 남는 폭은 부서가 쓴다(긴 이름·부서는 말줄임, 마우스를 올리면 전체). 메뉴와 두 번째
            사이드바를 다 펼친 1440px 화면에서 최근 발송 칸이 스크롤 안에 숨던 것(2026-11-23): 1600px 보다 좁은 화면에서는 사용 기한
            배지를 "D-43"만 보이고("1개월 13일 남음"은 마우스를 올리면 보인다) 칸을 줄인다 */}
        <Table className="min-w-[51rem] table-fixed whitespace-nowrap">
          <TableHeader>
            <TableRow>
              <TableHead className="w-10">
                <input
                  type="checkbox"
                  aria-label="전체 선택"
                  className="h-4 w-4 align-middle"
                  checked={allSelected}
                  ref={(el) => {
                    if (el) el.indeterminate = someSelected;
                  }}
                  onChange={toggleAll}
                  disabled={targets.length === 0}
                />
              </TableHead>
              <SortableTableHead sortKey="name" sort={sort} onSort={toggle} className="w-24">이름</SortableTableHead>
              <SortableTableHead sortKey="department" sort={sort} onSort={toggle}>부서</SortableTableHead>
              <SortableTableHead sortKey="end" sort={sort} onSort={toggle} className="w-[9.5rem] min-[1600px]:w-[16.25rem]">
                사용 기한
              </SortableTableHead>
              <SortableTableHead sortKey="granted" sort={sort} onSort={toggle} className="w-[4.5rem]">부여</SortableTableHead>
              <SortableTableHead sortKey="used" sort={sort} onSort={toggle} className="w-[4.5rem]">사용</SortableTableHead>
              <SortableTableHead sortKey="pending" sort={sort} onSort={toggle} className="w-[6.5rem]">결재 대기</SortableTableHead>
              <SortableTableHead sortKey="remaining" sort={sort} onSort={toggle} className="w-[6.5rem]">남은 연차</SortableTableHead>
              <SortableTableHead sortKey="last" sort={sort} onSort={toggle} className="w-[6.5rem] min-[1600px]:w-32">최근 발송</SortableTableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {isLoading ? (
              <TableRow>
                <TableCell colSpan={9} className="py-8 text-center text-muted-foreground">불러오는 중…</TableCell>
              </TableRow>
            ) : sorted.length > 0 ? (
              sorted.map((t) => <TargetRow key={t.employeeId} t={t} checked={selected.has(t.employeeId)} onToggle={toggleOne} />)
            ) : (
              <TableRow>
                <TableCell colSpan={9} className="py-8 text-center text-muted-foreground">
                  {search
                    ? `"${search}"에 맞는 촉진 대상이 없습니다. (사용 기한 ${months}개월 이하)`
                    : `사용 기한이 ${months}개월 안에 끝나는 촉진 대상이 없습니다.`}
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  );
}

/** 사용 기한까지 남은 날: "D-43", 당일은 "D-day" */
function dDay(daysLeft: number): string {
  return daysLeft === 0 ? "D-day" : `D-${daysLeft}`;
}

function TargetRow({ t, checked, onToggle }: { t: PromotionTarget; checked: boolean; onToggle: (id: number) => void }) {
  return (
    <TableRow className={checked ? "bg-primary/5" : undefined}>
      <TableCell>
        <input
          type="checkbox"
          aria-label={`${t.name} 선택`}
          className="h-4 w-4 align-middle"
          checked={checked}
          onChange={() => onToggle(t.employeeId)}
        />
      </TableCell>
      <TableCell className="font-medium">
        {/* 이름이 칸보다 길면 이름만 줄이고 메일 없음 표시는 남긴다 */}
        <div className="flex min-w-0 items-center">
          <span className="truncate" title={t.name}>{t.name}</span>
          {!t.hasEmail && (
            <span title="메일 주소가 없어 앱 알림만 받습니다" className="ml-1 inline-flex shrink-0 align-middle text-amber-600">
              <MailWarning className="h-4 w-4" />
            </span>
          )}
        </div>
      </TableCell>
      <TableCell className="truncate" title={t.department ?? undefined}>{t.department ?? "-"}</TableCell>
      <TableCell className="whitespace-nowrap" title={`${t.periodEnd} · ${t.timeLeft} 남음 · ${dDay(t.daysLeft)}`}>
        {t.periodEnd}{" "}
        <Badge variant={urgency(t.daysLeft)}>
          {/* 좁은 화면(1600px 미만)에서는 "D-43"만: 칸 너비를 줄여 최근 발송까지 한 화면에 들어가게(2026-11-23) */}
          <span className="hidden min-[1600px]:inline">{t.timeLeft} 남음 ·&nbsp;</span>
          {dDay(t.daysLeft)}
        </Badge>
      </TableCell>
      <TableCell>{formatDays(t.granted)}일</TableCell>
      <TableCell>{formatDays(t.used)}일</TableCell>
      <TableCell>{t.pending > 0 ? `${formatDays(t.pending)}일` : "-"}</TableCell>
      <TableCell>
        <Badge variant="warning">{formatDays(t.remaining)}일</Badge>
      </TableCell>
      <TableCell className="truncate whitespace-nowrap text-xs text-muted-foreground">
        {t.lastNotifiedAt ? (
          <>
            {formatDateTime(t.lastNotifiedAt).slice(0, 10)}
            {t.noticeCount > 1 && ` (${t.noticeCount}회)`}
          </>
        ) : (
          "-"
        )}
      </TableCell>
    </TableRow>
  );
}
