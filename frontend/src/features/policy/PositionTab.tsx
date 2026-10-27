import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowDown, ArrowUp, Pencil, Plus, Trash2 } from "lucide-react";
import { extractErrorMessage } from "@/api/client";
import { positionApi, type Position } from "@/api/positions";
import QueryError from "@/components/QueryError";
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
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";

/**
 * 시스템 설정 › 직급(2026-10-27 사용자 결정): 인사관리자가 직급을 만들고, 사용자 관리에서 골라 부여한다.
 * 이름을 바꾸면 그 직급을 쓰는 사람 모두에게 반영되고, 쓰는 사람(퇴사자 포함)이 있으면 지울 수 없다.
 */
export default function PositionTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { data: positions = [], error, refetch } = useQuery({ queryKey: ["positions"], queryFn: positionApi.list });
  const [editing, setEditing] = useState<Position | null>(null);
  const [adding, setAdding] = useState(false);

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  // 직급 이름은 사용자 목록·결재 표시에도 나온다
  const refresh = () => {
    void qc.invalidateQueries({ queryKey: ["positions"] });
    void qc.invalidateQueries({ queryKey: ["employees"] });
  };
  const remove = useMutation({
    mutationFn: (id: number) => positionApi.remove(id),
    onSuccess: () => {
      toast({ title: "직급을 지웠습니다.", variant: "success" });
      refresh();
    },
    onError: err,
  });
  const reorder = useMutation({ mutationFn: positionApi.reorder, onSuccess: refresh, onError: err });

  /** 한 칸 위(-1)·아래(+1)로 */
  const move = (index: number, step: -1 | 1) => {
    const ids = positions.map((p) => p.id);
    const target = index + step;
    if (target < 0 || target >= ids.length) return;
    [ids[index], ids[target]] = [ids[target], ids[index]];
    reorder.mutate(ids);
  };

  if (error) return <QueryError error={error} onRetry={() => void refetch()} />;

  return (
    <Card>
      <CardHeader>
        <div className="flex items-start justify-between gap-3">
          <CardTitle className="text-base">직급</CardTitle>
          <Button size="sm" onClick={() => setAdding(true)} aria-label="직급 추가">
            <Plus className="h-4 w-4" /> 추가
          </Button>
        </div>
        <CardDescription>
          사용자 관리에서 이 목록 중 하나를 골라 부여합니다. 이름을 바꾸면 그 직급을 쓰는 사람 모두에게 반영되고, 쓰는 사람이
          있는 직급은 지울 수 없습니다. 직원은 개인 설정에서 직급을 바꿀 수 없습니다.
        </CardDescription>
      </CardHeader>
      <CardContent>
        <div className="overflow-x-auto rounded-md border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead className="w-24">순서</TableHead>
                <TableHead>이름</TableHead>
                <TableHead>사용자</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {positions.length > 0 ? (
                positions.map((p, i) => (
                  <TableRow key={p.id}>
                    <TableCell className="whitespace-nowrap">
                      <Button size="icon" variant="ghost" aria-label={`${p.name} 위로`}
                        disabled={i === 0 || reorder.isPending} onClick={() => move(i, -1)}>
                        <ArrowUp className="h-4 w-4" />
                      </Button>
                      <Button size="icon" variant="ghost" aria-label={`${p.name} 아래로`}
                        disabled={i === positions.length - 1 || reorder.isPending} onClick={() => move(i, 1)}>
                        <ArrowDown className="h-4 w-4" />
                      </Button>
                    </TableCell>
                    <TableCell className="font-medium">{p.name}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {p.employeeCount > 0 ? `${p.employeeCount}명` : "-"}
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-right">
                      <Button size="icon" variant="ghost" aria-label={`${p.name} 이름 바꾸기`} onClick={() => setEditing(p)}>
                        <Pencil className="h-4 w-4" />
                      </Button>
                      <Button
                        size="icon"
                        variant="ghost"
                        aria-label={`${p.name} 삭제`}
                        disabled={p.employeeCount > 0 || remove.isPending}
                        title={p.employeeCount > 0 ? `${p.employeeCount}명이 쓰는 직급이라 지울 수 없습니다.` : undefined}
                        onClick={async () => {
                          const ok = await confirm({
                            title: "직급을 삭제할까요?",
                            description: p.name,
                            confirmText: "삭제",
                            destructive: true,
                          });
                          if (ok) remove.mutate(p.id);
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
                    직급이 없습니다. 추가하면 사용자 관리에서 고를 수 있습니다.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      </CardContent>
      {editing && <PositionDialog position={editing} onClose={() => setEditing(null)} />}
      {adding && <PositionDialog onClose={() => setAdding(false)} />}
    </Card>
  );
}

/** 직급 추가·이름 바꾸기 창 */
function PositionDialog({ position, onClose }: { position?: Position; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [name, setName] = useState(position?.name ?? "");
  const save = useMutation({
    mutationFn: () => (position ? positionApi.rename(position.id, name.trim()) : positionApi.create(name.trim())),
    onSuccess: () => {
      toast({ title: position ? "직급 이름을 바꿨습니다." : "직급을 추가했습니다.", variant: "success" });
      void qc.invalidateQueries({ queryKey: ["positions"] });
      void qc.invalidateQueries({ queryKey: ["employees"] });
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  const valid = name.trim().length > 0 && name.trim().length <= 50;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{position ? "직급 이름 바꾸기" : "직급 추가"}</DialogTitle>
          <DialogDescription>
            {position
              ? position.employeeCount > 0
                ? `이 직급을 쓰는 ${position.employeeCount}명에게 새 이름이 바로 반영됩니다.`
                : "아직 이 직급을 쓰는 사람은 없습니다."
              : "목록 맨 뒤에 추가됩니다. 순서는 목록에서 바꿀 수 있습니다."}
          </DialogDescription>
        </DialogHeader>
        <form
          className="space-y-1"
          onSubmit={(e) => {
            e.preventDefault();
            if (valid && !save.isPending) save.mutate();
          }}
        >
          <Label htmlFor="position-name">이름</Label>
          <Input id="position-name" value={name} maxLength={50} autoFocus placeholder="예: 선임"
            onChange={(e) => setName(e.target.value)} />
        </form>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button disabled={!valid || save.isPending} onClick={() => save.mutate()}>
            {position ? "저장" : "추가"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
