import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertTriangle, Check, Gift, Inbox, RotateCcw, Search, Undo2, X } from "lucide-react";
import { AWARD_STATUS_LABEL, awardApi, type Award, type AwardStatus } from "@/api/awards";
import { extractErrorMessage } from "@/api/client";
import { applyDepartmentChange } from "@/components/DepartmentPersonPicker";
import QueryError from "@/components/QueryError";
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
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import {
  PagedTableBox,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import PageButtons from "@/components/PageButtons";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { useToast } from "@/components/ui/toast";
import { DepartmentPanel, PeoplePanel, usePickerPeople } from "@/features/report/UsageExportTab";
import { invalidateLeaveData } from "@/lib/invalidate";
import { formatDays } from "@/lib/leaveFormat";
import { AWARD_TABS, sectionOf } from "@/lib/pageSections";
import { cn } from "@/lib/utils";
import { useClientPaging } from "@/lib/useClientPaging";
import AwardItemsCard from "./AwardItemsCard";
import { AwardItemCell, AwardStatusBadge, TEXTAREA_CLASS, awardHandling, awardKindLabel, dateOf } from "./awardUi";

/** 지급 한 번에 고를 수 있는 사람 수(서버와 같다) */
const MAX_GRANT = 200;

/**
 * 포상 관리(인사관리자·시스템 관리자): 신청 없이 여러 명에게 지급, 승인·지급 기록의 회수, 포상 항목, 신청 자동 승인.
 * 포상 신청의 승인·반려는 결재함 › 포상 결재 탭에서 한다(2026-10-27 사용자 결정, 결재를 한 곳으로). 팀장 결재함에는
 * 포상이 나오지 않는다(2026-10-23 사용자 결정). 항목은 관리 › 휴가 관리 › 포상 · 경조사 · 공가(2026-11-19 사용자 요청으로 시스템 설정에서 옮김)와 여기 "포상 항목" 탭 두 곳에 같은
 * 카드로 있다(2026-10-26 사용자 결정, 같은 데이터라 한쪽에서 바꾸면 다른 쪽도 바뀐다). 신청 자동 승인 스위치는
 * "자동 승인" 탭에 따로 있다(2026-11-19 사용자 요청, 예전엔 포상 항목 탭 맨 위).
 */
export default function AwardsPage() {
  const [params, setParams] = useSearchParams();
  const tab = sectionOf(AWARD_TABS, params.get("tab")).value;

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold">포상 관리</h1>
        <p className="text-sm text-muted-foreground">
          신청 없이 지급하고, 지급한 포상을 회수합니다. 지급하면 그 일수가 받는 사람의 지금 연차 기간 잔여에 더해집니다.
          포상 신청 결재는 관리 › 포상 결재에서 합니다.
        </p>
      </div>
      {/* 탭은 주소(?tab=grant)와 맞춘다. 지급 탭은 다른 탭에 다녀와도 고른 사람이 남게 숨기기만 한다 */}
      <Tabs value={tab} onValueChange={(v) => setParams(v === AWARD_TABS[0].value ? {} : { tab: v }, { replace: true })}>
        <TabsList>
          {AWARD_TABS.map((t) => (
            <TabsTrigger key={t.value} value={t.value}>
              {t.label}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="grant" forceMount className="data-[state=inactive]:hidden">
          <GrantTab />
        </TabsContent>
        <TabsContent value="history">
          <HistoryTab />
        </TabsContent>
        <TabsContent value="items">
          <AwardItemsCard />
        </TabsContent>
        <TabsContent value="auto">
          <AutoApproveTab />
        </TabsContent>
      </Tabs>
    </div>
  );
}

// --- 포상 결재(결재함 › 포상 결재 탭) ---

/** 결재 대기 포상 신청의 승인·반려. 결재함의 "포상 결재" 탭이 보여 준다(인사관리자·시스템 관리자). */
export function AwardApprovalTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const [rejecting, setRejecting] = useState<Award | null>(null);
  const { data: awards = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["awards", "list", "PENDING"],
    queryFn: () => awardApi.list(["PENDING"]),
  });
  // 15건씩 페이지(팀·결재 대기와 같은 규칙, 2026-11-10)
  const { pageRows, page, totalPages, setPage } = useClientPaging(awards, []);
  const approve = useMutation({
    mutationFn: (id: number) => awardApi.approve(id),
    onSuccess: (a) => {
      toast({ title: `${a.employeeName}님의 포상 ${formatDays(a.days)}일을 승인했습니다.`, variant: "success" });
      invalidateLeaveData(qc);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <div className="space-y-3">
      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
          {/* 한 줄로 두고 좁으면 좌우로 민다(결재함의 다른 표와 같게) */}
          <Table className="whitespace-nowrap">
            <TableHeader>
              <TableRow>
                <TableHead>신청일</TableHead>
                <TableHead>신청자</TableHead>
                <TableHead>포상 항목</TableHead>
                <TableHead>사유</TableHead>
                <TableHead className="text-right">결재</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {awards.length > 0 ? (
                pageRows.map((a) => (
                  <TableRow key={a.id}>
                    <TableCell className="whitespace-nowrap text-muted-foreground">{dateOf(a.createdAt)}</TableCell>
                    <TableCell>
                      <p className="font-medium">{a.employeeName}</p>
                      <p className="text-xs text-muted-foreground">{a.teamNames ?? "-"}</p>
                    </TableCell>
                    <TableCell className="max-w-[280px]">
                      <AwardItemCell award={a} />
                    </TableCell>
                    <TableCell className="max-w-[240px] truncate text-sm text-muted-foreground">
                      {a.reason ?? "-"}
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-right">
                      <Button
                        size="sm"
                        disabled={approve.isPending}
                        onClick={async () => {
                          const ok = await confirm({
                            title: "포상을 승인할까요?",
                            description: `${a.employeeName} · ${a.itemName} ${formatDays(a.days)}일\n지금 연차 기간 잔여에 더해집니다.`,
                            confirmText: "승인",
                            cancelText: "닫기",
                          });
                          if (ok) approve.mutate(a.id);
                        }}
                      >
                        <Check className="h-4 w-4" /> 승인
                      </Button>
                      <Button size="sm" variant="outline" className="ml-2" onClick={() => setRejecting(a)}>
                        <X className="h-4 w-4" /> 반려
                      </Button>
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={5} className="py-8 text-center text-muted-foreground">
                    <Inbox className="mx-auto mb-2 h-8 w-8 opacity-40" />
                    {isLoading ? "불러오는 중…" : "결재할 포상 신청이 없습니다."}
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
          </PagedTableBox>
        </CardContent>
      </Card>
      <PageButtons page={page} totalPages={totalPages} onChange={setPage} />
      {rejecting && <ReasonDialog award={rejecting} mode="reject" onClose={() => setRejecting(null)} />}
    </div>
  );
}

// --- 지급 ---

/** 신청 없이 지급: 항목을 고르고, 리포트 연차현황표처럼 팀별·개인별로 받는 사람을 고른다(퇴사자는 목록에 없다) */
function GrantTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { data: items = [] } = useQuery({ queryKey: ["awards", "items"], queryFn: awardApi.items });
  const { fullTree, people: allPeople, loadingPeople } = usePickerPeople();
  // 퇴사자에게는 지급할 수 없다(사용자 결정 4)
  const people = useMemo(() => allPeople.filter((p) => p.status !== "RESIGNED"), [allPeople]);
  const [itemId, setItemId] = useState("");
  const [reason, setReason] = useState("");
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [employeeIds, setEmployeeIds] = useState<Set<number>>(new Set());
  const item = items.find((i) => String(i.id) === itemId);
  const tooMany = employeeIds.size > MAX_GRANT;

  const changeDepartments = (next: Set<number>) => {
    setEmployeeIds((prev) => applyDepartmentChange(departmentIds, next, people, prev));
    setDepartmentIds(next);
  };
  const reset = () => {
    setDepartmentIds(new Set());
    setEmployeeIds(new Set());
    setReason("");
  };

  const grant = useMutation({
    mutationFn: () => awardApi.grant(Number(itemId), [...employeeIds], reason.trim() || null),
    onSuccess: (granted) => {
      toast({ title: `${granted.length}명에게 포상을 지급했습니다.`, variant: "success" });
      invalidateLeaveData(qc);
      reset();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Card>
      <CardContent className="space-y-5 p-5 sm:p-6">
        {/* 위 칸(포상 항목 · 지급 사유)도 아래 부서 · 사용자 선택과 같은 2:3 폭으로 나눠 좌우 선을 맞춘다(2026-11-20 사용자 요청) */}
        <div className="grid gap-6 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <div className="space-y-2">
            <Label htmlFor="grant-item">포상 항목</Label>
            {/* 항목이 없어도 안내 문장 대신 "포상 선택하기" 칸 하나만 둔다(2026-11-20 사용자 요청). 고를 것이 없으면 열리지 않는다 */}
            <Select value={itemId} onValueChange={setItemId} disabled={items.length === 0}>
              <SelectTrigger id="grant-item" className="h-10">
                <SelectValue placeholder="포상 선택하기" />
              </SelectTrigger>
              <SelectContent>
                {items.map((i) => (
                  <SelectItem key={i.id} value={String(i.id)}>
                    {i.name} ({formatDays(i.days)}일)
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            {item?.description && <p className="text-xs text-muted-foreground">{item.description}</p>}
          </div>
          <div className="space-y-2">
            <Label htmlFor="grant-reason">지급 사유 (선택)</Label>
            {/* 왼쪽 포상 항목 칸과 같은 높이(한 줄) */}
            <textarea
              id="grant-reason"
              rows={1}
              maxLength={500}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="예: OO 프로젝트 마감"
              className={cn(TEXTAREA_CLASS, "h-10")}
            />
          </div>
        </div>

        <div className="grid gap-6 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <DepartmentPanel tree={fullTree} selected={departmentIds} onChange={changeDepartments} />
          <PeoplePanel people={people} loading={loadingPeople} selected={employeeIds} onChange={setEmployeeIds} />
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <Button
            size="lg"
            disabled={!item || employeeIds.size === 0 || tooMany || grant.isPending}
            onClick={async () => {
              if (!item) return;
              const ok = await confirm({
                title: `${employeeIds.size}명에게 포상을 지급할까요?`,
                // 한 문장 대신 휴가 상세 창 같은 표로(2026-11-27 사용자 요청). 일수는 한 사람에게 주는 일수다
                details: [
                  { label: "포상명", value: item.name },
                  { label: "지급 일수", value: `${formatDays(item.days)}일` },
                  { label: "지급 인원", value: `${employeeIds.size}명` },
                ],
                note: "받는 사람의 지금 연차 기간 잔여에 더해집니다.",
                confirmText: "지급",
                cancelText: "닫기",
              });
              if (ok) grant.mutate();
            }}
          >
            <Gift className="h-4 w-4" /> 지급
          </Button>
          <Button variant="ghost" onClick={reset} disabled={employeeIds.size === 0 && departmentIds.size === 0}>
            <RotateCcw className="h-4 w-4" /> 선택 초기화
          </Button>
          <span className={cn("text-sm text-muted-foreground", tooMany && "text-destructive")}>
            {tooMany
              ? `한 번에 ${MAX_GRANT}명까지 지급할 수 있습니다. (지금 ${employeeIds.size}명)`
              : employeeIds.size === 0
                ? "받을 사람을 고르세요."
                : `${employeeIds.size}명에게 지급합니다.`}
          </span>
        </div>
      </CardContent>
    </Card>
  );
}

// --- 자동 승인 ---

/**
 * 포상 신청 자동 승인 스위치(?tab=auto). 2026-11-19 사용자 요청으로 포상 항목 탭에서 따로 뺐다.
 * 켜고 끄는 API 는 인사관리자 이상만(PUT /api/awards/settings), 이 화면도 인사관리자·시스템 관리자만 들어온다.
 */
function AutoApproveTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const { data: settings } = useQuery({ queryKey: ["awards", "settings"], queryFn: awardApi.settings });
  const toggleAuto = useMutation({
    mutationFn: (on: boolean) => awardApi.saveSettings(on),
    onSuccess: (s) => {
      toast({ title: s.autoApprove ? "포상 신청을 바로 승인합니다." : "포상 신청을 인사관리자가 결재합니다.", variant: "success" });
      void qc.invalidateQueries({ queryKey: ["awards"] });
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Card>
      <CardContent className="p-5 sm:p-6">
        <label className="flex items-center justify-between gap-3 rounded-md border p-3">
          <span>
            <span className="block text-sm font-medium">포상 신청 자동 승인</span>
            <span className="block text-xs text-muted-foreground">켜면 직원이 신청하는 즉시 승인됩니다.</span>
          </span>
          <Switch
            checked={settings?.autoApprove ?? false}
            disabled={!settings || toggleAuto.isPending}
            onCheckedChange={(on) => toggleAuto.mutate(on)}
            aria-label="포상 신청 자동 승인"
          />
        </label>
      </CardContent>
    </Card>
  );
}

// --- 기록 · 회수 ---

type HistoryFilter = "ALL" | AwardStatus;

/**
 * 검색어의 낱말이 모두 받는 사람 이름이나 부서에 들어 있는지. 대소문자는 가리지 않는다.
 * 기록은 한 번에 다 받아 두므로(이름은 암호화 칸이라 서버에서 거르지 않는다) 화면에서 거른다.
 */
function matchesPerson(a: Award, keyword: string): boolean {
  const text = `${a.employeeName} ${a.teamNames ?? ""}`.toLowerCase();
  return keyword.toLowerCase().split(/\s+/).filter(Boolean).every((w) => text.includes(w));
}

function HistoryTab() {
  const [filter, setFilter] = useState<HistoryFilter>("APPROVED");
  const [keyword, setKeyword] = useState("");
  const [revoking, setRevoking] = useState<Award | null>(null);
  const { data: all = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["awards", "list", filter],
    queryFn: () => awardApi.list(filter === "ALL" ? undefined : [filter]),
  });
  const search = keyword.trim();
  const awards = search ? all.filter((a) => matchesPerson(a, search)) : all;

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">
        지금 연차 기간에 더한 포상만 회수할 수 있습니다. 기간이 끝난 포상은 남은 연차와 함께 이미 소멸했습니다.
      </p>
      <div className="flex flex-wrap items-center justify-between gap-2">
        {/* 입력하는 대로 거른다(기록은 화면에 다 있어 검색 단추가 필요 없다, 휴가 결재 대기 목록과 같음) */}
        <div className="relative w-full max-w-sm sm:w-auto sm:flex-1">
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
        <Select value={filter} onValueChange={(v) => setFilter(v as HistoryFilter)}>
          <SelectTrigger className="h-9 w-40 shrink-0" aria-label="상태로 거르기">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem value="APPROVED">승인 · 지급</SelectItem>
            <SelectItem value="REVOKED">{AWARD_STATUS_LABEL.REVOKED}</SelectItem>
            <SelectItem value="REJECTED">{AWARD_STATUS_LABEL.REJECTED}</SelectItem>
            <SelectItem value="WITHDRAWN">{AWARD_STATUS_LABEL.WITHDRAWN}</SelectItem>
            <SelectItem value="ALL">전체</SelectItem>
          </SelectContent>
        </Select>
      </div>
      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>날짜</TableHead>
                <TableHead>구분</TableHead>
                <TableHead>받는 사람</TableHead>
                <TableHead>포상 항목</TableHead>
                <TableHead>상태</TableHead>
                <TableHead>처리</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {awards.length > 0 ? (
                awards.map((a) => (
                  <TableRow key={a.id}>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {dateOf(a.decidedAt ?? a.createdAt)}
                    </TableCell>
                    <TableCell className="whitespace-nowrap">{awardKindLabel(a)}</TableCell>
                    <TableCell>
                      <p className="font-medium">{a.employeeName}</p>
                      <p className="text-xs text-muted-foreground">{a.teamNames ?? "-"}</p>
                    </TableCell>
                    <TableCell className="max-w-[260px]">
                      <AwardItemCell award={a} />
                    </TableCell>
                    <TableCell>
                      <AwardStatusBadge award={a} />
                    </TableCell>
                    <TableCell className="max-w-[220px] truncate text-sm text-muted-foreground">
                      {awardHandling(a)}
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-right">
                      {a.revocable && (
                        <Button size="sm" variant="outline" onClick={() => setRevoking(a)}>
                          <Undo2 className="h-4 w-4" /> 회수
                        </Button>
                      )}
                      {a.status === "APPROVED" && a.revocable === false && (
                        <span className="text-xs text-muted-foreground">기간 종료</span>
                      )}
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                    <Gift className="mx-auto mb-2 h-8 w-8 opacity-40" />
                    {isLoading
                      ? "불러오는 중…"
                      : search && all.length > 0
                        ? `"${search}"에 맞는 기록이 없습니다.`
                        : "기록이 없습니다."}
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </CardContent>
      </Card>
      {revoking && <ReasonDialog award={revoking} mode="revoke" onClose={() => setRevoking(null)} />}
    </div>
  );
}

/**
 * 반려·회수 사유 창. 회수는 사유가 꼭 있어야 하고, 회수하면 남은 연차가 마이너스가 되는 경우 미리 경고한다
 * (이미 써서 모자라도 그대로 회수한다, 사용자 결정 5).
 */
function ReasonDialog({ award, mode, onClose }: { award: Award; mode: "reject" | "revoke"; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [reason, setReason] = useState("");
  const revoke = mode === "revoke";
  const after = award.remaining != null ? award.remaining - award.days : null;
  const save = useMutation({
    mutationFn: () => (revoke ? awardApi.revoke(award.id, reason.trim()) : awardApi.reject(award.id, reason.trim() || null)),
    onSuccess: () => {
      toast({ title: revoke ? "포상을 회수했습니다." : "포상 신청을 반려했습니다.", variant: "success" });
      invalidateLeaveData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{revoke ? "포상 회수" : "포상 반려"}</DialogTitle>
          <DialogDescription>
            {award.employeeName} · {award.itemName} {formatDays(award.days)}일
            {revoke && " — 더한 일수를 잔여에서 뺍니다."}
          </DialogDescription>
        </DialogHeader>
        {revoke && after != null && after < 0 && (
          <p role="alert" className="flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 p-3 text-sm text-amber-900">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
            이미 사용한 연차가 있어 회수하면 남은 연차가 {formatDays(after)}일이 됩니다(당겨쓴 연차). 당겨쓴 연차는 다음
            기간에서 갚습니다.
          </p>
        )}
        <div className="space-y-2">
          <Label htmlFor="award-reason-input">{revoke ? "회수 사유" : "반려 사유 (선택)"}</Label>
          <textarea
            id="award-reason-input"
            rows={3}
            maxLength={500}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            className={TEXTAREA_CLASS}
          />
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button
            variant="destructive"
            onClick={() => save.mutate()}
            disabled={(revoke && !reason.trim()) || save.isPending}
          >
            {revoke ? "회수" : "반려"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
