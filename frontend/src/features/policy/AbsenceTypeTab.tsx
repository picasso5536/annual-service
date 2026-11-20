import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { GripVertical, Pencil, Plus, Trash2, UserMinus } from "lucide-react";
import { absenceTypeApi } from "@/api/absenceTypes";
import { extractErrorMessage } from "@/api/client";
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
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useToast } from "@/components/ui/toast";
import { cn } from "@/lib/utils";
import {
  ABSENCE_ABSOLUTE_MAX_YEARS,
  ABSENCE_CATEGORY_LABEL,
  ABSENCE_DEFAULT_MAX_YEARS,
  ABSENCE_MAX_LIMIT,
  ABSENCE_MAX_UNIT_LABEL,
  type AbsenceCategory,
  type AbsenceMaxUnit,
  type AbsenceType,
  type AbsenceTypeInput,
} from "@/types";

const QUERY_KEY = ["absenceTypes"];

/** 연차 계산 표시 */
function attendanceLabel(countsAsAttendance: boolean) {
  return countsAsAttendance ? "출근 인정" : "비율 차감";
}

/** 최대 기간 표시: "18개월", "90일", 비우면 "10년(기본)"(2026-11-20 사용자 결정) */
function maxLabel(t: Pick<AbsenceType, "maxAmount" | "maxUnit">) {
  return t.maxAmount != null && t.maxUnit
    ? `${t.maxAmount}${ABSENCE_MAX_UNIT_LABEL[t.maxUnit]}`
    : `${ABSENCE_DEFAULT_MAX_YEARS}년(기본)`;
}

/** 끌고 있는 종류와 놓을 자리(그 번째 줄 앞, 목록 길이면 맨 뒤) */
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
 * 관리 › 휴직 관리 › 휴직 종류 탭(2026-11-17 결정 2. 2026-11-19 사용자 요청으로 시스템 설정 탭에서 옮기고 휴직 관리에 합침): 이름 | 구분(법정·약정) | 연차 계산 | 최대 기간 | 사유 필수.
 * 휴직 기록은 신청 시점의 이름·구분·연차 계산을 따로 남기므로, 종류를 바꾸거나 지워도 지난 기록은 그대로다.
 * 순서는 직급 탭처럼 손잡이를 끌어 바꾼다.
 */
export default function AbsenceTypeTab() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const { data: types = [], error, refetch } = useQuery({ queryKey: QUERY_KEY, queryFn: absenceTypeApi.list });
  const [editing, setEditing] = useState<AbsenceType | null>(null);
  const [adding, setAdding] = useState(false);

  const err = (e: unknown) => toast({ title: extractErrorMessage(e), variant: "destructive" });
  const refresh = () => void qc.invalidateQueries({ queryKey: QUERY_KEY });
  const remove = useMutation({
    mutationFn: (id: number) => absenceTypeApi.remove(id),
    onSuccess: () => {
      toast({ title: "휴직 종류를 지웠습니다.", variant: "success" });
      refresh();
    },
    onError: err,
  });
  const reorder = useMutation({
    mutationFn: absenceTypeApi.reorder,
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
    const next = moved(types, from, to);
    if (!next) return;
    qc.setQueryData<AbsenceType[]>(QUERY_KEY, next);
    reorder.mutate(next.map((t) => t.id));
  };

  /** 손잡이를 눌러 끌기 시작(직급 탭과 같은 방식). 줄의 가운데를 기준으로 놓을 자리를 정하고 Esc 로 취소 */
  const startDrag = (from: number, e: React.PointerEvent) => {
    if (e.button !== 0 || reorder.isPending) return;
    e.preventDefault();
    const startX = e.clientX;
    const startY = e.clientY;
    let started = false;
    let to = from;

    const slotAt = (y: number) => {
      const rows = [...document.querySelectorAll<HTMLElement>("[data-absence-type-row]")];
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
    if (e.key === "ArrowDown" && index < types.length - 1) applyOrder(index, index + 2);
  };
  const dropBefore = drag && moved(types, drag.from, drag.to) ? drag.to : null;

  if (error) return <QueryError error={error} onRetry={() => void refetch()} />;

  return (
    <Card>
      <CardHeader>
        <div className="flex items-start justify-between gap-3">
          <CardTitle className="text-base">휴직 종류</CardTitle>
          <Button size="sm" onClick={() => setAdding(true)} aria-label="휴직 종류 추가">
            <Plus className="h-4 w-4" /> 추가
          </Button>
        </div>
        <CardDescription>
          최대 기간은 한 번 신청할 수 있는 최대 기간입니다({ABSENCE_ABSOLUTE_MAX_YEARS}년까지 정할 수 있고, 비우면 {ABSENCE_DEFAULT_MAX_YEARS}년).
          연차 계산이 &ldquo;출근 인정&rdquo;이면
          다음 연차가 줄지 않고, &ldquo;비율 차감&rdquo;이면 휴직한 근무일 비율만큼 다음 기간 연차가 줄어듭니다. 종류를
          바꾸거나 지워도 이미 있는 휴직 기록은 그때 값으로 남습니다. 왼쪽 손잡이를 끌어 놓으면 순서가 바뀝니다.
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
                <TableHead>구분</TableHead>
                <TableHead>연차 계산</TableHead>
                <TableHead>최대 기간</TableHead>
                <TableHead>사유</TableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {types.length > 0 ? (
                types.map((t, i) => (
                  <TableRow
                    key={t.id}
                    data-absence-type-row
                    className={cn(
                      drag?.from === i && "opacity-40",
                      dropBefore === i && "shadow-[inset_0_2px_0_0_hsl(var(--primary))]",
                      dropBefore === types.length && i === types.length - 1 &&
                        "shadow-[inset_0_-2px_0_0_hsl(var(--primary))]",
                    )}
                  >
                    <TableCell className="w-12">
                      <span
                        role="button"
                        tabIndex={0}
                        aria-label={`${t.name} 끌어서 순서 바꾸기(키보드는 위·아래 화살표)`}
                        title="끌어서 순서 바꾸기"
                        className="inline-flex cursor-grab touch-none rounded p-1 text-muted-foreground/60 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring active:cursor-grabbing"
                        onPointerDown={(e) => startDrag(i, e)}
                        onKeyDown={(e) => onHandleKey(i, e)}
                      >
                        <GripVertical className="h-4 w-4" />
                      </span>
                    </TableCell>
                    <TableCell className="font-medium">{t.name}</TableCell>
                    <TableCell className="whitespace-nowrap">{ABSENCE_CATEGORY_LABEL[t.category]}</TableCell>
                    <TableCell className="whitespace-nowrap">{attendanceLabel(t.countsAsAttendance)}</TableCell>
                    <TableCell className="whitespace-nowrap">{maxLabel(t)}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {t.reasonRequired ? "필수" : "선택"}
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-right">
                      <Button size="icon" variant="ghost" aria-label={`${t.name} 수정`} onClick={() => setEditing(t)}>
                        <Pencil className="h-4 w-4" />
                      </Button>
                      <Button
                        size="icon"
                        variant="ghost"
                        aria-label={`${t.name} 삭제`}
                        disabled={remove.isPending}
                        onClick={async () => {
                          const ok = await confirm({
                            title: "휴직 종류를 삭제할까요?",
                            description: `${t.name} · 이미 있는 휴직 기록은 그때 값으로 남습니다.`,
                            confirmText: "삭제",
                            destructive: true,
                          });
                          if (ok) remove.mutate(t.id);
                        }}
                      >
                        <Trash2 className="h-4 w-4" />
                      </Button>
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={7} className="py-6 text-center text-muted-foreground">
                    휴직 종류가 없습니다. 추가하면 직원이 휴직을 신청할 때 고를 수 있습니다.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      </CardContent>
      {drag && (
        // 끌고 있는 종류 이름
        <div
          className="pointer-events-none fixed z-50 flex items-center gap-2 rounded-md border bg-background px-3 py-1.5 text-sm font-medium shadow-lg"
          style={{ left: drag.x + 12, top: drag.y + 12 }}
        >
          <UserMinus className="h-4 w-4 text-primary" />
          {types[drag.from]?.name}
        </div>
      )}
      {editing && <AbsenceTypeDialog type={editing} onClose={() => setEditing(null)} />}
      {adding && <AbsenceTypeDialog onClose={() => setAdding(false)} />}
    </Card>
  );
}

/** 최대 기간 단위 선택값: 일·개월 또는 정하지 않음(한 번에 10년까지) */
type UnitChoice = AbsenceMaxUnit | "NONE";

/** 휴직 종류 추가·수정 창 */
function AbsenceTypeDialog({ type, onClose }: { type?: AbsenceType; onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [name, setName] = useState(type?.name ?? "");
  const [category, setCategory] = useState<AbsenceCategory>(type?.category ?? "CONTRACTUAL");
  const [countsAsAttendance, setCountsAsAttendance] = useState(type?.countsAsAttendance ?? false);
  const [unit, setUnit] = useState<UnitChoice>(type?.maxUnit ?? "NONE");
  const [amount, setAmount] = useState(type?.maxAmount != null ? String(type.maxAmount) : "");
  const [reasonRequired, setReasonRequired] = useState(type?.reasonRequired ?? false);

  const trimmed = name.trim();
  const amountNumber = Number(amount);
  const amountValid =
    unit === "NONE" ||
    (amount.trim() !== "" &&
      Number.isInteger(amountNumber) &&
      amountNumber >= 1 &&
      amountNumber <= ABSENCE_MAX_LIMIT[unit]);
  const valid = trimmed.length > 0 && trimmed.length <= 60 && amountValid;

  const body = (): AbsenceTypeInput => ({
    name: trimmed,
    category,
    countsAsAttendance,
    maxAmount: unit === "NONE" ? null : amountNumber,
    maxUnit: unit === "NONE" ? null : unit,
    reasonRequired,
  });
  const save = useMutation({
    mutationFn: () => (type ? absenceTypeApi.update(type.id, body()) : absenceTypeApi.create(body())),
    onSuccess: () => {
      toast({ title: type ? "휴직 종류를 저장했습니다." : "휴직 종류를 추가했습니다.", variant: "success" });
      void qc.invalidateQueries({ queryKey: QUERY_KEY });
      onClose();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  const submit = () => {
    if (valid && !save.isPending) save.mutate();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{type ? "휴직 종류 수정" : "휴직 종류 추가"}</DialogTitle>
          <DialogDescription>
            {type
              ? "이미 있는 휴직 기록은 신청할 때 값으로 남고, 바꾼 값은 앞으로의 신청부터 씁니다."
              : "목록 맨 뒤에 추가됩니다. 순서는 목록에서 끌어 놓아 바꿀 수 있습니다."}
          </DialogDescription>
        </DialogHeader>
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            submit();
          }}
        >
          <div className="space-y-1">
            <Label htmlFor="absence-type-name">이름</Label>
            <Input id="absence-type-name" value={name} maxLength={60} autoFocus placeholder="예: 개인 질병 휴직"
              onChange={(e) => setName(e.target.value)} />
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <div className="space-y-1">
              <Label htmlFor="absence-type-category">구분</Label>
              <Select value={category} onValueChange={(v) => setCategory(v as AbsenceCategory)}>
                <SelectTrigger id="absence-type-category">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="STATUTORY">법정</SelectItem>
                  <SelectItem value="CONTRACTUAL">약정</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <div className="space-y-1">
              <Label htmlFor="absence-type-attendance">연차 계산</Label>
              <Select
                value={countsAsAttendance ? "ATTEND" : "RATIO"}
                onValueChange={(v) => setCountsAsAttendance(v === "ATTEND")}
              >
                <SelectTrigger id="absence-type-attendance">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="ATTEND">출근 인정</SelectItem>
                  <SelectItem value="RATIO">비율 차감</SelectItem>
                </SelectContent>
              </Select>
            </div>
          </div>
          <p className="text-xs text-muted-foreground">
            출근 인정: 다음 연차가 줄지 않습니다(예: 육아휴직, 업무상 재해). 비율 차감: 휴직한 근무일 비율만큼 다음
            기간 연차가 줄어듭니다.
          </p>
          <div className="space-y-1">
            <Label htmlFor="absence-type-max">최대 기간</Label>
            <div className="flex gap-2">
              <Input
                id="absence-type-max"
                type="number"
                inputMode="numeric"
                min={1}
                max={unit === "NONE" ? undefined : ABSENCE_MAX_LIMIT[unit]}
                step={1}
                className="w-28"
                value={unit === "NONE" ? "" : amount}
                disabled={unit === "NONE"}
                placeholder={unit === "NONE" ? "-" : "숫자"}
                onChange={(e) => setAmount(e.target.value)}
              />
              <Select value={unit} onValueChange={(v) => setUnit(v as UnitChoice)}>
                <SelectTrigger className="w-32" aria-label="최대 기간 단위">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="MONTHS">개월</SelectItem>
                  <SelectItem value="DAYS">일</SelectItem>
                  <SelectItem value="NONE">정하지 않음({ABSENCE_DEFAULT_MAX_YEARS}년)</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <p className="text-xs text-muted-foreground">
              {unit === "NONE"
                ? `최대 기간을 정하지 않으면 한 번에 ${ABSENCE_DEFAULT_MAX_YEARS}년까지 신청할 수 있습니다.`
                : `한 번 신청할 수 있는 최대 기간입니다(1~${ABSENCE_MAX_LIMIT[unit]}${ABSENCE_MAX_UNIT_LABEL[unit]}, ${ABSENCE_ABSOLUTE_MAX_YEARS}년까지).`}
            </p>
          </div>
          <label className="flex items-center justify-between gap-3">
            <span className="text-sm">
              사유 필수
              <span className="block text-xs text-muted-foreground">켜면 직원이 신청할 때 사유를 꼭 적어야 합니다.</span>
            </span>
            <Switch checked={reasonRequired} onCheckedChange={setReasonRequired} aria-label="사유 필수" />
          </label>
        </form>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button disabled={!valid || save.isPending} onClick={submit}>
            {type ? "저장" : "추가"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
