import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { BadgeCheck, GripVertical, Pencil, Plus, Trash2 } from "lucide-react";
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
import { cn } from "@/lib/utils";

/** 끌고 있는 직급과 놓을 자리(그 번째 줄 앞, 목록 길이면 맨 뒤) */
type DragState = { from: number; x: number; y: number; to: number };

/** from 번째를 to 번째 줄 앞으로 옮긴 순서. 제자리면 null */
function moved<T>(list: T[], from: number, to: number): T[] | null {
  if (to === from || to === from + 1) return null;
  const next = [...list];
  const [item] = next.splice(from, 1);
  next.splice(to > from ? to - 1 : to, 0, item);
  return next;
}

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
  const reorder = useMutation({
    mutationFn: positionApi.reorder,
    onSuccess: refresh,
    // 미리 바꿔 둔 순서를 서버 값으로 되돌린다
    onError: (e) => {
      err(e);
      refresh();
    },
  });
  const [drag, setDrag] = useState<DragState | null>(null);

  /** 새 순서로 저장. 놓자마자 목록이 그 순서로 보이게 먼저 바꿔 둔다 */
  const applyOrder = (from: number, to: number) => {
    const next = moved(positions, from, to);
    if (!next) return;
    qc.setQueryData<Position[]>(["positions"], next);
    reorder.mutate(next.map((p) => p.id));
  };

  /**
   * 손잡이를 눌러 끌기 시작(부서 관리와 같은 방식, 2026-10-27 사용자 요청: 화살표 대신 끌어서 순서 바꾸기).
   * 마우스·터치 모두 포인터 이벤트로 처리하고, 줄의 가운데를 기준으로 그 앞·뒤 중 놓을 자리를 정한다. Esc 로 취소.
   */
  const startDrag = (from: number, e: React.PointerEvent) => {
    if (e.button !== 0 || reorder.isPending) return;
    e.preventDefault();
    const startX = e.clientX;
    const startY = e.clientY;
    let started = false;
    let to = from;

    const slotAt = (y: number) => {
      const rows = [...document.querySelectorAll<HTMLElement>("[data-position-row]")];
      const index = rows.findIndex((r) => {
        const box = r.getBoundingClientRect();
        return y < box.top + box.height / 2;
      });
      return index < 0 ? rows.length : index;
    };
    const onMove = (ev: PointerEvent) => {
      if (!started && Math.hypot(ev.clientX - startX, ev.clientY - startY) < 5) return;
      started = true;
      to = slotAt(ev.clientY);
      setDrag({ from, x: ev.clientX, y: ev.clientY, to });
      // 화면 위·아래 끝으로 끌면 페이지를 스크롤한다
      if (ev.clientY < 60) window.scrollBy(0, -12);
      else if (ev.clientY > window.innerHeight - 60) window.scrollBy(0, 12);
    };
    const finish = (drop: boolean) => {
      window.removeEventListener("pointermove", onMove);
      window.removeEventListener("pointerup", onUp);
      window.removeEventListener("pointercancel", onCancel);
      window.removeEventListener("keydown", onKey);
      setDrag(null);
      if (drop && started) applyOrder(from, to);
    };
    const onUp = () => finish(true);
    const onCancel = () => finish(false);
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === "Escape") finish(false);
    };
    window.addEventListener("pointermove", onMove);
    window.addEventListener("pointerup", onUp);
    window.addEventListener("pointercancel", onCancel);
    window.addEventListener("keydown", onKey);
  };

  /** 키보드: 손잡이에 둔 채 ↑·↓ 로 한 칸씩 */
  const onHandleKey = (index: number, e: React.KeyboardEvent) => {
    if (e.key !== "ArrowUp" && e.key !== "ArrowDown") return;
    e.preventDefault();
    if (reorder.isPending) return;
    if (e.key === "ArrowUp" && index > 0) applyOrder(index, index - 1);
    if (e.key === "ArrowDown" && index < positions.length - 1) applyOrder(index, index + 2);
  };
  // 놓을 자리 표시: 그 줄 위쪽에 선, 맨 뒤면 마지막 줄 아래쪽에 선(제자리면 표시하지 않음)
  const dropBefore = drag && moved(positions, drag.from, drag.to) ? drag.to : null;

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
          있는 직급은 지울 수 없습니다. 직원은 개인 설정에서 직급을 바꿀 수 없습니다. 왼쪽 손잡이를 끌어 놓으면 순서가
          바뀌고, 사용자 관리의 직급 목록도 이 순서로 보입니다.
        </CardDescription>
      </CardHeader>
      <CardContent>
        <div className="overflow-x-auto rounded-md border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead className="w-12">
                  <span className="sr-only">순서</span>
                </TableHead>
                <TableHead>이름</TableHead>
                <TableHead>사용자</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {positions.length > 0 ? (
                positions.map((p, i) => (
                  <TableRow
                    key={p.id}
                    data-position-row
                    className={cn(
                      drag?.from === i && "opacity-40",
                      dropBefore === i && "shadow-[inset_0_2px_0_0_hsl(var(--primary))]",
                      dropBefore === positions.length && i === positions.length - 1 &&
                        "shadow-[inset_0_-2px_0_0_hsl(var(--primary))]",
                    )}
                  >
                    <TableCell className="w-12">
                      <span
                        role="button"
                        tabIndex={0}
                        aria-label={`${p.name} 끌어서 순서 바꾸기(키보드는 위·아래 화살표)`}
                        title="끌어서 순서 바꾸기"
                        className="inline-flex cursor-grab touch-none rounded p-1 text-muted-foreground/60 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring active:cursor-grabbing"
                        onPointerDown={(e) => startDrag(i, e)}
                        onKeyDown={(e) => onHandleKey(i, e)}
                      >
                        <GripVertical className="h-4 w-4" />
                      </span>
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
      {drag && (
        // 끌고 있는 직급 이름
        <div
          className="pointer-events-none fixed z-50 flex items-center gap-2 rounded-md border bg-background px-3 py-1.5 text-sm font-medium shadow-lg"
          style={{ left: drag.x + 12, top: drag.y + 12 }}
        >
          <BadgeCheck className="h-4 w-4 text-primary" />
          {positions[drag.from]?.name}
        </div>
      )}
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
              : "목록 맨 뒤에 추가됩니다. 순서는 목록에서 끌어 놓아 바꿀 수 있습니다."}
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
