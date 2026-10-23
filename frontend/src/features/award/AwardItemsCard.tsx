import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { awardApi, type AwardItem } from "@/api/awards";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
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
import { Switch } from "@/components/ui/switch";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { formatDays } from "@/lib/leaveFormat";

/** 0.5일 단위 0.5~30일(서버와 같다) */
function validDays(days: number): boolean {
  return Number.isFinite(days) && days >= 0.5 && days <= 30 && Math.round(days * 2) === days * 2;
}

/**
 * 시스템 설정 › 포상 탭의 "일반 포상" 카드: 항목(이름 | 설명 | 일수)과 신청 자동 승인 스위치(2026-10-23 사용자 결정).
 * 항목을 바꾸거나 지워도 이미 있는 신청·지급 기록은 그때 값으로 남는다.
 */
export default function AwardItemsCard() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { data: items = [] } = useQuery({ queryKey: ["awards", "items"], queryFn: awardApi.items });
  const { data: settings } = useQuery({ queryKey: ["awards", "settings"], queryFn: awardApi.settings });
  const [name, setName] = useState("");
  const [days, setDays] = useState(1);
  const [description, setDescription] = useState("");
  const [editing, setEditing] = useState<AwardItem | null>(null);

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  const refresh = () => void qc.invalidateQueries({ queryKey: ["awards"] });
  const add = useMutation({
    mutationFn: () => awardApi.createItem({ name: name.trim(), description: description.trim() || null, days }),
    onSuccess: () => {
      setName("");
      setDescription("");
      refresh();
    },
    onError: err,
  });
  const remove = useMutation({ mutationFn: (id: number) => awardApi.removeItem(id), onSuccess: refresh, onError: err });
  const toggleAuto = useMutation({
    mutationFn: (on: boolean) => awardApi.saveSettings(on),
    onSuccess: (s) => {
      toast({ title: s.autoApprove ? "포상 신청을 바로 승인합니다." : "포상 신청을 인사관리자가 결재합니다.", variant: "success" });
      refresh();
    },
    onError: err,
  });

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">일반 포상휴가</CardTitle>
        <CardDescription>
          직원이 항목을 골라 신청하거나 포상 관리에서 바로 지급합니다. 승인·지급되면 지금 연차 기간 잔여에 더해지고, 기간이
          끝나면 남은 연차와 함께 소멸합니다.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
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

        <div className="flex flex-wrap items-end gap-2">
          <div className="flex-1 space-y-1">
            <Label htmlFor="award-item-name" className="text-xs">이름</Label>
            <Input id="award-item-name" value={name} maxLength={60} onChange={(e) => setName(e.target.value)}
              placeholder="예: 프로젝트 완성" />
          </div>
          <div className="space-y-1">
            <Label htmlFor="award-item-days" className="text-xs">일수</Label>
            <Input id="award-item-days" type="number" step="0.5" min={0.5} max={30} className="w-20" value={days}
              onChange={(e) => setDays(Number(e.target.value))} aria-invalid={!validDays(days)} />
          </div>
          <div className="w-full space-y-1">
            <Label htmlFor="award-item-desc" className="text-xs">설명</Label>
            <Input id="award-item-desc" value={description} maxLength={500}
              onChange={(e) => setDescription(e.target.value)} placeholder="예: OO 프로젝트 마감으로 야근이 많아 지급" />
          </div>
          <Button size="sm" disabled={!name.trim() || !validDays(days) || add.isPending} onClick={() => add.mutate()}>
            <Plus className="h-4 w-4" /> 추가
          </Button>
        </div>
        {!validDays(days) && <p className="text-xs text-destructive">일수는 0.5일 단위로 0.5~30일입니다.</p>}

        <div className="overflow-x-auto rounded-md border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>이름</TableHead>
                <TableHead>설명</TableHead>
                <TableHead>일수</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {items.length > 0 ? (
                items.map((i) => (
                  <TableRow key={i.id}>
                    <TableCell className="font-medium">{i.name}</TableCell>
                    <TableCell className="max-w-[240px] truncate text-muted-foreground">{i.description ?? "-"}</TableCell>
                    <TableCell className="whitespace-nowrap">{formatDays(i.days)}일</TableCell>
                    <TableCell className="whitespace-nowrap text-right">
                      <Button size="icon" variant="ghost" aria-label={`${i.name} 수정`} onClick={() => setEditing(i)}>
                        <Pencil className="h-4 w-4" />
                      </Button>
                      <Button
                        size="icon"
                        variant="ghost"
                        aria-label={`${i.name} 삭제`}
                        onClick={async () => {
                          const ok = await confirm({
                            title: "포상 항목을 삭제할까요?",
                            description: `${i.name} (${formatDays(i.days)}일)\n이미 있는 신청·지급 기록은 그대로 남습니다.`,
                            confirmText: "삭제",
                            destructive: true,
                          });
                          if (ok) remove.mutate(i.id);
                        }}
                      >
                        <Trash2 className="h-4 w-4" />
                      </Button>
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={4} className="py-6 text-center text-muted-foreground">
                    포상 항목이 없습니다.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      </CardContent>
      {editing && <EditItemDialog item={editing} onClose={() => setEditing(null)} />}
    </Card>
  );
}

/** 항목 수정 창. 바꿔도 이미 있는 신청·지급 기록은 그때 값으로 남는다 */
function EditItemDialog({ item, onClose }: { item: AwardItem; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [name, setName] = useState(item.name);
  const [days, setDays] = useState(item.days);
  const [description, setDescription] = useState(item.description ?? "");
  const save = useMutation({
    mutationFn: () =>
      awardApi.updateItem(item.id, { name: name.trim(), description: description.trim() || null, days, sortOrder: null }),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["awards"] });
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>포상 항목 수정</DialogTitle>
          <DialogDescription>바꿔도 이미 있는 신청·지급 기록은 그때 값으로 남습니다.</DialogDescription>
        </DialogHeader>
        <div className="space-y-3">
          <div className="space-y-1">
            <Label htmlFor="edit-award-name">이름</Label>
            <Input id="edit-award-name" value={name} maxLength={60} onChange={(e) => setName(e.target.value)} />
          </div>
          <div className="space-y-1">
            <Label htmlFor="edit-award-days">일수</Label>
            <Input id="edit-award-days" type="number" step="0.5" min={0.5} max={30} className="w-28" value={days}
              onChange={(e) => setDays(Number(e.target.value))} aria-invalid={!validDays(days)} />
          </div>
          <div className="space-y-1">
            <Label htmlFor="edit-award-desc">설명</Label>
            <Input id="edit-award-desc" value={description} maxLength={500} onChange={(e) => setDescription(e.target.value)} />
          </div>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button disabled={!name.trim() || !validDays(days) || save.isPending} onClick={() => save.mutate()}>
            저장
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
