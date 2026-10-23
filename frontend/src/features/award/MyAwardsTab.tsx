import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Gift, Plus, X } from "lucide-react";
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
import { formatDays } from "@/lib/leaveFormat";
import { AwardItemCell, AwardStatusBadge, TEXTAREA_CLASS, awardHandling, awardKindLabel, dateOf } from "./awardUi";

/** 줄 안의 철회 버튼: 상태 배지와 같은 높이 */
const ROW_BUTTON = "h-[22px] px-2 py-0";

/**
 * 내 휴가 › 포상: 일반 포상 신청과 내 포상 기록(신청·지급). 승인·지급되면 지금 연차 기간 잔여에 더해진다(휴가를 쓰는
 * 신청이 아니다). 결재는 인사관리자가 하고, 결재 대기는 본인이 철회할 수 있다(2026-10-23 사용자 결정).
 */
export default function MyAwardsTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const [applying, setApplying] = useState(false);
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
      <div className="flex items-center justify-between gap-2">
        <p className="text-sm text-muted-foreground">
          포상이 승인·지급되면 그 일수가 지금 연차 기간의 잔여에 더해집니다. 기간이 끝나면 남은 연차와 함께 소멸합니다.
        </p>
        <Button size="sm" onClick={() => setApplying(true)}>
          <Plus className="h-4 w-4" /> 포상 신청
        </Button>
      </div>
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
                  <TableRow key={a.id}>
                    <TableCell className="whitespace-nowrap text-muted-foreground">{dateOf(a.createdAt)}</TableCell>
                    <TableCell className="whitespace-nowrap">{awardKindLabel(a)}</TableCell>
                    <TableCell className="max-w-[280px]">
                      <AwardItemCell award={a} />
                      {a.reason && <p className="truncate text-xs text-muted-foreground">사유: {a.reason}</p>}
                    </TableCell>
                    <TableCell>
                      <AwardStatusBadge award={a} />
                    </TableCell>
                    <TableCell className="max-w-[240px] truncate text-sm text-muted-foreground">
                      {awardHandling(a)}
                    </TableCell>
                    <TableCell className="text-right">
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
      {applying && <AwardApplyDialog onClose={() => setApplying(false)} />}
    </div>
  );
}

/** 포상 신청 창: 항목을 고르고(설명·일수가 보인다) 사유는 적어도 되고 안 적어도 된다 */
function AwardApplyDialog({ onClose }: { onClose: () => void }) {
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
            ? `포상이 자동 승인되어 ${formatDays(a.days)}일이 잔여에 더해졌습니다.`
            : "포상을 신청했습니다. 인사관리자가 결재하면 알려 드립니다.",
        variant: "success",
      });
      invalidateLeaveData(qc);
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>포상 신청</DialogTitle>
          <DialogDescription>
            {settings?.autoApprove
              ? "자동 승인이 켜져 있어 신청하면 바로 승인됩니다."
              : "인사관리자가 결재하면 그 일수가 지금 연차 기간 잔여에 더해집니다."}
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor="award-item">포상 항목</Label>
            {items.length === 0 ? (
              <p className="text-sm text-muted-foreground">신청할 수 있는 포상 항목이 없습니다. 인사관리자에게 문의하세요.</p>
            ) : (
              <Select value={itemId} onValueChange={setItemId}>
                <SelectTrigger id="award-item">
                  <SelectValue placeholder="항목을 고르세요" />
                </SelectTrigger>
                <SelectContent>
                  {items.map((i) => (
                    <SelectItem key={i.id} value={String(i.id)}>
                      {i.name} ({formatDays(i.days)}일)
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
            )}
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
