import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Gift, X } from "lucide-react";
import { awardApi } from "@/api/awards";
import { extractErrorMessage } from "@/api/client";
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
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { invalidateLeaveData } from "@/lib/invalidate";
import { formatDateTime } from "@/lib/dateFormat";
import { formatDays } from "@/lib/leaveFormat";
import type { Award } from "@/api/awards";
import { AwardStatusBadge, TEXTAREA_CLASS, awardHandler, awardKindLabel, dateOf } from "./awardUi";

/** 줄 안의 철회 버튼: 상태 배지와 같은 높이 */
const ROW_BUTTON = "h-[22px] px-2 py-0";

/**
 * 내 휴가 › 포상: 내 포상 기록(신청·지급). 승인·지급되면 지금 연차 기간 잔여에 더해진다(휴가를 쓰는 신청이 아니다).
 * 결재는 인사관리자가 하고, 결재 대기는 본인이 철회할 수 있다(2026-10-23 사용자 결정). 신청 버튼은 탭 안이 아니라
 * 페이지 위 "휴가 신청" 옆에 있다(2026-10-26 사용자 요청: 탭을 눌러야 보여서 불편).
 * 목록에는 포상 항목(이름·일수)과 처리자만 두고, 사유·항목 설명·반려/회수 사유는 줄을 누르면 뜨는 상세 창에서 본다
 * (신청 내역의 휴가 상세와 같은 방식, 2026-11-23 사용자 요청).
 */
export default function MyAwardsTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const [detail, setDetail] = useState<Award | null>(null);
  const { data: awards = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["awards", "me"],
    queryFn: awardApi.mine,
  });

  const withdraw = useMutation({
    mutationFn: (id: number) => awardApi.withdraw(id),
    onSuccess: () => {
      toast({ title: "포상 신청을 철회했습니다.", variant: "success" });
      invalidateLeaveData(qc);
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <div className="space-y-3">
      <p className="text-sm text-muted-foreground">
        포상이 승인·지급되면 그 일수가 지금 연차 기간의 잔여에 더해집니다. 기간이 끝나면 남은 연차와 함께 소멸합니다.
      </p>
      {isError && <QueryError error={error} onRetry={() => void refetch()} />}
      <Card>
        <CardContent className="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>날짜</TableHead>
                <TableHead>구분</TableHead>
                <TableHead>포상 항목</TableHead>
                <TableHead>상태</TableHead>
                <TableHead>처리</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {awards.length > 0 ? (
                awards.map((a) => (
                  <TableRow
                    key={a.id}
                    tabIndex={0}
                    aria-label={`${a.itemName} ${dateOf(a.createdAt)} 상세 보기`}
                    className="cursor-pointer"
                    onClick={() => setDetail(a)}
                    onKeyDown={(e) => {
                      if (e.target === e.currentTarget && (e.key === "Enter" || e.key === " ")) {
                        e.preventDefault();
                        setDetail(a);
                      }
                    }}
                  >
                    <TableCell className="whitespace-nowrap text-muted-foreground">{dateOf(a.createdAt)}</TableCell>
                    <TableCell className="whitespace-nowrap">{awardKindLabel(a)}</TableCell>
                    <TableCell className="max-w-[280px] truncate font-medium" title={a.itemName}>
                      {a.itemName} <span className="font-normal text-muted-foreground">{formatDays(a.days)}일</span>
                    </TableCell>
                    <TableCell>
                      <AwardStatusBadge award={a} />
                    </TableCell>
                    <TableCell className="max-w-[240px] truncate text-sm text-muted-foreground">
                      {awardHandler(a)}
                    </TableCell>
                    <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                      {a.status === "PENDING" && (
                        <Button
                          size="sm"
                          variant="ghost"
                          className={ROW_BUTTON}
                          disabled={withdraw.isPending}
                          onClick={async () => {
                            const ok = await confirm({
                              title: "포상 신청을 철회할까요?",
                              description: `${a.itemName} ${formatDays(a.days)}일`,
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
                  <TableCell colSpan={6} className="py-8 text-center text-muted-foreground">
                    <Gift className="mx-auto mb-2 h-8 w-8 opacity-40" />
                    {isLoading ? "불러오는 중…" : "포상 기록이 없습니다."}
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </CardContent>
      </Card>
      {detail && <AwardDetailDialog award={detail} onClose={() => setDetail(null)} />}
    </div>
  );
}

/** 처리자·처리 일시 줄 이름 */
function handledLabel(a: Award): string {
  if (a.status === "REVOKED") return "회수";
  if (a.status === "REJECTED") return "반려";
  return a.kind === "GRANT" ? "지급" : "승인";
}

/**
 * 포상 한 건의 상세(내 휴가 › 포상에서 줄을 누르면): 구분·항목·일수, 상태, 신청 사유, 처리자와 반려·회수 사유.
 * 목록에는 한 줄로 들어가는 것만 두고 길어질 수 있는 사유는 여기서 본다(휴가 상세 LeaveDetailDialog 와 같은 모양).
 */
function AwardDetailDialog({ award: a, onClose }: { award: Award; onClose: () => void }) {
  const handled = a.status === "APPROVED" || a.status === "REJECTED" || a.status === "REVOKED";
  const rows: { label: string; value: React.ReactNode }[] = [
    { label: "구분", value: awardKindLabel(a) },
    { label: "포상 항목", value: `${a.itemName} ${formatDays(a.days)}일` },
    ...(a.itemDescription ? [{ label: "항목 설명", value: a.itemDescription }] : []),
    { label: "상태", value: <AwardStatusBadge award={a} /> },
    { label: a.kind === "GRANT" ? "지급 일시" : "신청 일시", value: formatDateTime(a.createdAt) },
    { label: "사유", value: a.reason || "-" },
  ];
  if (a.appliedYear != null) rows.push({ label: "더한 기간", value: `${a.appliedYear}년 연차 기간` });
  if (a.status === "APPROVED" && a.autoApproved) {
    rows.push({ label: "처리자", value: "없음 (자동 승인)" });
  } else if (handled) {
    const name = a.status === "REVOKED" ? a.revokedByName : a.decidedByName;
    rows.push({ label: "처리자", value: `${name ?? "-"} (${handledLabel(a)})` });
  } else {
    rows.push({ label: "처리자", value: a.status === "PENDING" ? "아직 처리 전 (인사관리자 결재 대기)" : "- (신청자 철회)" });
  }
  const handledAt = a.status === "REVOKED" ? a.revokedAt : a.decidedAt;
  if (handled && handledAt) rows.push({ label: `${handledLabel(a)} 일시`, value: formatDateTime(handledAt) });
  if (a.status === "REJECTED") rows.push({ label: "반려 사유", value: a.rejectReason || "-" });
  if (a.status === "REVOKED") rows.push({ label: "회수 사유", value: a.revokeReason || "-" });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>포상 상세</DialogTitle>
          <DialogDescription>
            {a.itemName} · {dateOf(a.createdAt)}
          </DialogDescription>
        </DialogHeader>
        <dl className="divide-y rounded-md border text-sm">
          {rows.map((r) => (
            <div key={r.label} className="grid grid-cols-[96px_1fr] gap-3 px-3 py-2">
              <dt className="text-muted-foreground">{r.label}</dt>
              <dd className="min-w-0 whitespace-pre-wrap break-words">{r.value}</dd>
            </div>
          ))}
        </dl>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 포상휴가 신청 창: 항목을 고르고(설명·일수가 보인다) 사유는 적어도 되고 안 적어도 된다. onApplied 는 신청이 끝난 뒤 */
export function AwardApplyDialog({ onClose, onApplied }: { onClose: () => void; onApplied?: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const { data: items = [] } = useQuery({ queryKey: ["awards", "items"], queryFn: awardApi.items });
  const { data: settings } = useQuery({ queryKey: ["awards", "settings"], queryFn: awardApi.settings });
  const [itemId, setItemId] = useState<string>("");
  const [reason, setReason] = useState("");
  const item = items.find((i) => String(i.id) === itemId);

  const apply = useMutation({
    mutationFn: () => awardApi.apply(Number(itemId), reason.trim() || null),
    onSuccess: (a) => {
      toast({
        title:
          a.status === "APPROVED"
            ? `포상 신청이 자동 승인 설정으로 인해 자동승인 되었습니다. ${formatDays(a.days)}일이 잔여에 더해졌습니다.`
            : settings?.autoApprove
              ? "이번 연차 기간에 이미 받은 항목이라 인사관리자 결재로 넘겼습니다. 결재하면 알려 드립니다."
              : "포상을 신청했습니다. 인사관리자가 결재하면 알려 드립니다.",
        variant: "success",
      });
      invalidateLeaveData(qc);
      onClose();
      onApplied?.();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>포상휴가 신청</DialogTitle>
          <DialogDescription>
            {settings?.autoApprove
              ? "자동 승인이 켜져 있습니다. 같은 항목의 포상은 연차 기간 동안 한 번만 자동 승인되고, 다음 신청부터는 인사관리자가 직접 결재합니다."
              : "인사관리자가 결재하면 그 일수가 지금 연차 기간 잔여에 더해집니다."}
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor="award-item">포상 항목</Label>
            {/* 포상 관리 › 지급 화면과 같이, 항목이 없어도 안내 문장 대신 "포상 선택하기" 칸 하나만 둔다(2026-11-20 사용자 요청).
                고를 것이 없으면 열리지 않는다 */}
            <Select value={itemId} onValueChange={setItemId} disabled={items.length === 0}>
              <SelectTrigger id="award-item">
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
            <Label htmlFor="award-reason">사유 (선택)</Label>
            <textarea
              id="award-reason"
              rows={3}
              maxLength={500}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="예: OO 프로젝트 마감"
              className={TEXTAREA_CLASS}
            />
          </div>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button onClick={() => apply.mutate()} disabled={!item || apply.isPending}>
            신청
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
