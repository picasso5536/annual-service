import { useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Building2,
  Check,
  ChevronRight,
  ChevronDown,
  GripVertical,
  Plus,
  Pencil,
  Trash2,
  MoveRight,
  Search,
  Users,
} from "lucide-react";
import { departmentApi } from "@/api/departments";
import { employeeApi } from "@/api/employees";
import { flattenDepartments } from "@/lib/departmentTree";
import { invalidateOrgData } from "@/lib/invalidate";
import type { Department, Employee } from "@/types";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent } from "@/components/ui/card";
import { Badge } from "@/components/ui/badge";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import {
  Select,
  SelectContent,
  SelectTreeItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { extractErrorMessage } from "@/api/client";
import { cn } from "@/lib/utils";

type DialogMode =
  | { type: "create"; parentId: number | null }
  | { type: "edit"; dept: Department }
  | { type: "move"; dept: Department }
  | null;

/** 끌어 놓을 곳: 부서 id(그 부서의 하위로). 최상위 부서는 하나만 두므로 최상위로 빼는 칸은 없다(2026-10-26) */
type DropTarget = number;

/** 부서 행 끝의 추가·수정·이동·삭제 버튼: 좁은 화면에서는 조금 작게 */
const ROW_BUTTON = "h-8 w-8 sm:h-10 sm:w-10";
type DragState = { dept: Department; x: number; y: number; target: DropTarget | null };

/** 부서와 그 하위 부서 id 전부(자기 아래로는 옮길 수 없다) */
function subtreeIds(dept: Department): Set<number> {
  const ids = new Set<number>();
  const walk = (d: Department) => {
    ids.add(d.id);
    (d.children ?? []).forEach(walk);
  };
  walk(dept);
  return ids;
}

export default function DepartmentPage() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const confirm = useConfirm();
  const navigate = useNavigate();
  const [dialog, setDialog] = useState<DialogMode>(null);
  // 끌기를 끝낸 직후 같은 행에 생기는 클릭은 명단 열기로 보지 않는다
  const dragEndedAt = useRef(0);

  const { data: tree = [], isLoading } = useQuery({
    queryKey: ["departments", "tree"],
    queryFn: departmentApi.tree,
  });

  const invalidate = () => invalidateOrgData(qc);

  const nameById = useMemo(() => new Map(flattenDepartments(tree).map((d) => [d.id, d.name])), [tree]);
  const [drag, setDrag] = useState<DragState | null>(null);

  const moveMutation = useMutation({
    mutationFn: ({ id, parentId }: { id: number; parentId: number | null }) => departmentApi.move(id, parentId),
    onSuccess: () => {
      toast({ title: "부서를 옮겼습니다.", variant: "success" });
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const onDrop = async (dept: Department, target: DropTarget) => {
    const ok = await confirm({
      title: "부서를 옮길까요?",
      description: `'${dept.name}' → '${nameById.get(target)}' 아래\n하위 부서도 함께 옮겨집니다.`,
      confirmText: "옮기기",
    });
    if (ok) moveMutation.mutate({ id: dept.id, parentId: target });
  };

  /**
   * 부서를 누르면 그 부서(하위 부서 포함, 인원 배지와 같은 범위) 소속으로 거른 사용자 관리 화면으로 넘어간다(확인 후).
   * 이름 검색으로 넘기면 이메일·전화번호에 그 글자가 든 사람까지 섞였다
   */
  const onOpenMembers = async (dept: Department) => {
    if (Date.now() - dragEndedAt.current < 300) return;
    const ok = await confirm({
      title: `'${dept.name}' 부서 명단을 확인하시겠습니까?`,
      description: `사용자 관리로 이동해 '${dept.name}'(하위 부서 포함) 소속 사용자를 보여 줍니다.`,
      confirmText: "확인",
    });
    if (ok) navigate(`/admin/employees?${new URLSearchParams({ departmentIds: [...subtreeIds(dept)].join(",") })}`);
  };

  /**
   * 손잡이를 눌러 끌기 시작. 마우스·터치 모두 포인터 이벤트로 처리하고, 놓은 부서의 하위로 옮긴다.
   * 자기 자신·하위 부서·지금 상위 부서 위에서는 놓을 수 없다. Esc 로 취소. 최상위 부서는 손잡이가 없다.
   */
  const startDrag = (dept: Department, e: React.PointerEvent) => {
    if (e.button !== 0 || moveMutation.isPending) return;
    e.preventDefault();
    const startX = e.clientX;
    const startY = e.clientY;
    const blocked = subtreeIds(dept);
    let started = false;
    let target: DropTarget | null = null;

    const targetAt = (x: number, y: number): DropTarget | null => {
      const value = document.elementFromPoint(x, y)?.closest<HTMLElement>("[data-drop]")?.dataset.drop;
      if (!value) return null;
      const id = Number(value);
      return blocked.has(id) || id === dept.parentId ? null : id;
    };
    const onMove = (ev: PointerEvent) => {
      if (!started && Math.hypot(ev.clientX - startX, ev.clientY - startY) < 5) return;
      started = true;
      target = targetAt(ev.clientX, ev.clientY);
      setDrag({ dept, x: ev.clientX, y: ev.clientY, target });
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
      if (started) dragEndedAt.current = Date.now();
      if (drop && started && target != null) void onDrop(dept, target);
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

  const removeMutation = useMutation({
    mutationFn: (id: number) => departmentApi.remove(id),
    onSuccess: () => {
      toast({ title: "부서가 삭제되었습니다.", variant: "success" });
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const onDelete = async (dept: Department) => {
    const ok = await confirm({
      title: `'${dept.name}' 부서를 삭제할까요?`,
      confirmText: "삭제",
      destructive: true,
    });
    if (ok) removeMutation.mutate(dept.id);
  };

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold">부서 관리</h1>
          <p className="text-sm text-muted-foreground">
            부서 계층 구조를 관리합니다. 부서를 누르면 명단을, 왼쪽 손잡이를 끌어 다른 부서 위에 놓으면 그 하위로 옮깁니다.
          </p>
        </div>
        <Button onClick={() => setDialog({ type: "create", parentId: tree[0]?.id ?? null })}>
          <Plus className="h-4 w-4" /> 부서 추가
        </Button>
      </div>

      <Card>
        <CardContent className="p-2 sm:p-4">
          {isLoading ? (
            <p className="p-4 text-sm text-muted-foreground">불러오는 중…</p>
          ) : tree.length === 0 ? (
            <p className="p-4 text-sm text-muted-foreground">등록된 부서가 없습니다.</p>
          ) : (
            // 휴대폰 폭에서는 이름·팀장을 줄이지 않고 한 줄로 두고 목록만 좌우로 밀어 본다(표와 같은 방식)
            <div className="overflow-x-auto">
            <ul className="space-y-1 max-sm:min-w-max">
              {tree.map((d) => (
                <DeptNode
                  key={d.id}
                  dept={d}
                  depth={0}
                  drag={drag}
                  onDragStart={startDrag}
                  onOpen={onOpenMembers}
                  onAddChild={(parentId) => setDialog({ type: "create", parentId })}
                  onEdit={(dept) => setDialog({ type: "edit", dept })}
                  onMove={(dept) => setDialog({ type: "move", dept })}
                  onDelete={onDelete}
                  deleting={removeMutation.isPending}
                />
              ))}
            </ul>
            </div>
          )}
        </CardContent>
      </Card>

      {drag && (
        <>
          {/* 끌고 있는 부서 이름과 놓을 곳 */}
          <div
            className="pointer-events-none fixed z-50 flex items-center gap-2 rounded-md border bg-background px-3 py-1.5 text-sm font-medium shadow-lg"
            style={{ left: drag.x + 12, top: drag.y + 12 }}
          >
            <Building2 className="h-4 w-4 text-primary" />
            {drag.dept.name}
            {drag.target != null && (
              <span className="text-xs font-normal text-muted-foreground">
                → {nameById.get(drag.target)}
              </span>
            )}
          </div>
        </>
      )}

      {dialog && (
        <DepartmentDialog
          mode={dialog}
          tree={tree}
          onClose={() => setDialog(null)}
          onSaved={() => {
            setDialog(null);
            invalidate();
          }}
        />
      )}
    </div>
  );
}

function DeptNode({
  dept,
  depth,
  drag,
  onDragStart,
  onOpen,
  onAddChild,
  onEdit,
  onMove,
  onDelete,
  deleting,
}: {
  dept: Department;
  depth: number;
  drag: DragState | null;
  onDragStart: (d: Department, e: React.PointerEvent) => void;
  onOpen: (d: Department) => void;
  onAddChild: (parentId: number) => void;
  onEdit: (d: Department) => void;
  onMove: (d: Department) => void;
  onDelete: (d: Department) => void;
  /** 삭제 요청이 처리 중이면 삭제 버튼을 막는다(두 번 눌러 오류 알림이 나지 않게) */
  deleting: boolean;
}) {
  const [open, setOpen] = useState(true);
  const hasChildren = dept.children && dept.children.length > 0;
  const isSource = drag?.dept.id === dept.id;
  const isTarget = drag?.target === dept.id;
  // 최상위 부서는 하나라 다른 부서 아래로 옮길 수 없다(나머지가 모두 그 하위)
  const isTop = dept.parentId == null;

  return (
    <li className={cn(isSource && "opacity-40")}>
      <div
        data-drop={dept.id}
        className={cn(
          "group flex items-center gap-2 rounded-lg px-2 py-2",
          !drag && "hover:bg-accent",
          isTarget && "bg-primary/10 ring-2 ring-primary",
        )}
        style={{ paddingLeft: `${depth * 20 + 8}px` }}
      >
        {isTop ? (
          <span className="w-4 shrink-0" />
        ) : (
          <span
            role="button"
            aria-label={`${dept.name} 끌어서 옮기기`}
            title="끌어서 다른 부서 아래로 옮기기"
            className="cursor-grab touch-none text-muted-foreground/60 hover:text-foreground active:cursor-grabbing"
            onPointerDown={(e) => onDragStart(dept, e)}
          >
            <GripVertical className="h-4 w-4" />
          </span>
        )}
        <button
          type="button"
          className="text-muted-foreground disabled:opacity-0"
          onClick={() => setOpen((o) => !o)}
          disabled={!hasChildren}
          aria-label={open ? `${dept.name} 하위 부서 접기` : `${dept.name} 하위 부서 펼치기`}
          aria-expanded={hasChildren ? open : undefined}
        >
          {hasChildren ? (
            open ? (
              <ChevronDown className="h-4 w-4" />
            ) : (
              <ChevronRight className="h-4 w-4" />
            )
          ) : (
            <ChevronRight className="h-4 w-4 opacity-0" />
          )}
        </button>
        {/* 부서 이름 쪽을 버튼으로 둬서 키보드(Tab·Enter)로도 명단을 연다 */}
        <button
          type="button"
          title="눌러서 부서 명단 보기"
          className={cn(
            "flex min-w-0 flex-1 items-center gap-2 self-stretch rounded text-left focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring max-sm:flex-none",
            !drag && "cursor-pointer",
          )}
          onClick={() => onOpen(dept)}
        >
          <Building2 className="h-4 w-4 shrink-0 text-primary" />
          <span className="min-w-0 truncate font-medium max-sm:overflow-visible">{dept.name}</span>
          {dept.leadName && (
            <Badge variant="secondary" className="shrink-0 gap-1 whitespace-nowrap">
              팀장 {dept.leadName}
            </Badge>
          )}
          <Badge
            variant="outline"
            className="shrink-0 gap-1 whitespace-nowrap text-muted-foreground"
            title={`하위 부서 포함 ${dept.memberCount}명 · 직속 ${dept.directMemberCount}명`}
          >
            <Users className="h-3 w-3" /> {dept.memberCount}
          </Badge>
        </button>

        {/* 마우스가 있는 화면에서만 올렸을 때 보인다. 터치 화면은 늘 보이고, 키보드로 버튼에 오면(focus-within) 보인다 */}
        <div
          className={cn(
            "ml-auto flex shrink-0 items-center transition-opacity focus-within:opacity-100 sm:gap-1 [@media(hover:hover)]:opacity-0",
            !drag && "group-hover:opacity-100",
          )}
        >
          <Button size="icon" variant="ghost" className={ROW_BUTTON} title="하위 부서 추가" aria-label={`${dept.name} 하위 부서 추가`} onClick={() => onAddChild(dept.id)}>
            <Plus className="h-4 w-4" />
          </Button>
          <Button size="icon" variant="ghost" className={ROW_BUTTON} title="수정" aria-label={`${dept.name} 수정`} onClick={() => onEdit(dept)}>
            <Pencil className="h-4 w-4" />
          </Button>
          <Button size="icon" variant="ghost" className={cn(ROW_BUTTON, isTop && "invisible")} title="이동" aria-label={`${dept.name} 이동`} onClick={() => onMove(dept)} disabled={isTop}>
            <MoveRight className="h-4 w-4" />
          </Button>
          <Button size="icon" variant="ghost" className={ROW_BUTTON} title="삭제" aria-label={`${dept.name} 삭제`} onClick={() => onDelete(dept)} disabled={deleting}>
            <Trash2 className="h-4 w-4 text-destructive" />
          </Button>
        </div>
      </div>
      {hasChildren && open && (
        <ul className="space-y-1">
          {dept.children.map((c) => (
            <DeptNode
              key={c.id}
              dept={c}
              depth={depth + 1}
              drag={drag}
              onDragStart={onDragStart}
              onOpen={onOpen}
              onAddChild={onAddChild}
              onEdit={onEdit}
              onMove={onMove}
              onDelete={onDelete}
              deleting={deleting}
            />
          ))}
        </ul>
      )}
    </li>
  );
}

function DepartmentDialog({
  mode,
  tree,
  onClose,
  onSaved,
}: {
  mode: NonNullable<DialogMode>;
  tree: Department[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const [name, setName] = useState(mode.type === "edit" ? mode.dept.name : "");
  // 상위 부서: 추가는 누른 부서(머리 버튼이면 최상위 부서), 이동은 지금 상위. 부서가 아직 없을 때만 빈 값(첫 부서 = 최상위)
  const [newParentId, setNewParentId] = useState<string>(() => {
    const initial = mode.type === "create" ? mode.parentId : mode.type === "move" ? mode.dept.parentId : null;
    return initial != null ? String(initial) : "";
  });

  const title =
    mode.type === "create" ? "부서 추가" : mode.type === "edit" ? "부서 수정" : "부서 이동";

  // 팀장(수정만, 2026-10-26 사용자 결정): 재직자 누구나 고른다. 사용자 관리에서 맡을 부서를 고른 것과 같아서
  // 팀장 권한이 없던 사람은 팀장이 되고 이 부서 소속이 된다. 비우면 공석
  const [leadId, setLeadId] = useState<number | null>(mode.type === "edit" ? mode.dept.leadId : null);
  const { data: people } = useQuery({
    queryKey: ["employees", "leadCandidates"],
    queryFn: () => employeeApi.search({ status: "ACTIVE", page: 0, size: 1000 }),
    enabled: mode.type === "edit",
  });
  const candidates = useMemo(
    () => (people?.content ?? []).filter((e) => e.status === "ACTIVE" && !e.systemAccount),
    [people],
  );
  const leadChanged = mode.type === "edit" && leadId !== mode.dept.leadId;
  const nameChanged = mode.type === "edit" && name.trim() !== mode.dept.name;

  const save = useMutation({
    mutationFn: async () => {
      if (mode.type === "create") {
        return departmentApi.create({ name, parentId: newParentId ? Number(newParentId) : null });
      }
      if (mode.type === "edit") {
        // 이름과 팀장은 따로 저장한다(팀장만 바꾸면 "부서 수정" 기록을 남기지 않음)
        if (nameChanged || !leadChanged) {
          await departmentApi.update(mode.dept.id, { name, sortOrder: mode.dept.sortOrder });
        }
        if (leadChanged) {
          // 팀장이 있던 부서에 다른 사람을 고르면 확인 창에서 교체를 확인받은 것이다
          await departmentApi.assignLead(mode.dept.id, leadId, mode.dept.leadId != null && leadId != null);
        }
        return;
      }
      return departmentApi.move(mode.dept.id, Number(newParentId));
    },
    onSuccess: () => {
      toast({ title: "저장되었습니다.", variant: "success" });
      onSaved();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  // 이동 시: 자기 자신과 그 하위 부서는 상위 후보에서 제외(트리 순서·들여쓰기로 표시)
  const parentOptions = flattenDepartments(tree, mode.type === "move" ? mode.dept.id : undefined);

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription className="sr-only">
            {mode.type === "move" ? "새 상위 부서를 골라 부서를 옮깁니다." : "부서 이름을 입력해 저장합니다."}
          </DialogDescription>
        </DialogHeader>

        {mode.type !== "move" && (
          <div className="space-y-2">
            <Label htmlFor="department-name">부서명</Label>
            <Input id="department-name" value={name} maxLength={100} onChange={(e) => setName(e.target.value)} placeholder="예: 개발팀" />
          </div>
        )}

        {mode.type === "edit" && (
          <LeadPicker
            departmentName={mode.dept.name}
            currentLeadId={mode.dept.leadId}
            currentLeadName={mode.dept.leadName}
            candidates={candidates}
            loading={!people}
            value={leadId}
            onChange={setLeadId}
          />
        )}

        {/* 상위 부서는 꼭 고른다: 최상위 부서는 하나만 둔다(2026-10-26 사용자 결정). 부서가 아직 없으면 첫 부서가 최상위 */}
        {(mode.type === "move" || (mode.type === "create" && parentOptions.length > 0)) && (
          <div className="space-y-2">
            <Label htmlFor="department-parent">{mode.type === "move" ? "이동할 상위 부서" : "상위 부서"}</Label>
            <Select value={newParentId} onValueChange={setNewParentId}>
              <SelectTrigger id="department-parent">
                {/* 선택값은 상위 부서부터 경로로: "개발 › 234" */}
                <SelectValue placeholder="상위 부서를 고르세요">
                  {parentOptions.find((d) => String(d.id) === newParentId)?.path}
                </SelectValue>
              </SelectTrigger>
              <SelectContent>
                {parentOptions.map((d) => (
                  <SelectTreeItem key={d.id} value={String(d.id)} depth={d.depth}>
                    {d.name}
                  </SelectTreeItem>
                ))}
              </SelectContent>
            </Select>
          </div>
        )}

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button
            onClick={async () => {
              const lead =
                mode.type === "edit" && leadChanged
                  ? leadChangeNotice(mode.dept, name.trim(), candidates, leadId)
                  : null;
              const ok = await confirm({
                title:
                  mode.type === "create"
                    ? `'${name}' 부서를 추가할까요?`
                    : mode.type === "edit"
                      ? (lead?.title ??
                        // 이름만 바꾸면 바뀌기 전 → 뒤를 보여 준다(2026-11-23 UI 테스트 피드백)
                        (nameChanged
                          ? `"${mode.dept.name} → ${name.trim()}"으로 이름을 변경할까요?`
                          : `'${name}' 부서로 저장할까요?`))
                      : `'${mode.dept.name}' 부서를 이동할까요?`,
                description:
                  mode.type === "edit" && lead
                    ? [nameChanged ? `부서명: ${mode.dept.name} → ${name.trim()}` : null, ...lead.lines]
                        .filter(Boolean)
                        .join("\n")
                    : undefined,
                warning: lead?.warning,
                confirmText: mode.type === "create" ? "추가" : mode.type === "edit" ? "저장" : "이동",
              });
              if (ok) save.mutate();
            }}
            disabled={
              save.isPending ||
              (mode.type !== "move" && !name.trim()) ||
              (mode.type === "move" && !newParentId) ||
              (mode.type === "create" && parentOptions.length > 0 && !newParentId)
            }
          >
            저장
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** 팀장을 맡은 사람인지(인사관리자 겸 팀장 포함) */
function isLead(e: Employee): boolean {
  return e.roles.includes("TEAM_LEAD");
}

/**
 * 부서 수정 창의 팀장 고르기: 공석 + 재직자(관리 전용 계정 제외), 이름·소속으로 거른다.
 * 팀장인 사람은 "팀장" 표시를 붙인다(고르면 맡던 부서에 이 부서를 더해 맡는다).
 * 맨 위에 "현재 팀장: 이름"(공석이면 "공석")을 굵게 보이고, 목록에서 다른 사람(또는 공석)을 고르면
 * 같은 줄에 "→ 새 팀장: 이름"을 붙인다(저장 전이라 아직 바뀌지 않았다는 것이 보이게).
 */
function LeadPicker({
  departmentName,
  currentLeadId,
  currentLeadName,
  candidates,
  loading,
  value,
  onChange,
}: {
  departmentName: string;
  currentLeadId: number | null;
  currentLeadName: string | null;
  candidates: Employee[];
  loading: boolean;
  value: number | null;
  onChange: (id: number | null) => void;
}) {
  const [keyword, setKeyword] = useState("");
  const q = keyword.trim();
  const shown = q
    ? candidates.filter((e) => e.name.includes(q) || (e.departmentName ?? "").includes(q))
    : candidates;
  const selected = candidates.find((e) => e.id === value);
  const currentName = candidates.find((e) => e.id === currentLeadId)?.name;
  const row = (active: boolean) =>
    cn("flex w-full items-center gap-2 px-3 py-2 text-left text-sm hover:bg-accent", active && "bg-primary/10");

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm" aria-live="polite">
        <span className="font-medium">현재 팀장:</span>
        <LeadNameBadge name={currentLeadId == null ? null : (currentLeadName ?? currentName ?? "불러오는 중…")} />
        {value !== currentLeadId && (
          <>
            <MoveRight className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
            <span className="font-medium text-primary">새 팀장:</span>
            <LeadNameBadge name={value == null ? null : (selected?.name ?? "불러오는 중…")} highlight />
          </>
        )}
      </div>
      <Label htmlFor="department-lead" className="sr-only">
        팀장 검색
      </Label>
      <div className="relative">
        <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
        <Input
          id="department-lead"
          className="pl-9"
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
          placeholder="이름 또는 부서로 검색"
        />
      </div>
      <ul className="max-h-48 divide-y overflow-y-auto rounded-md border" aria-label={`${departmentName} 팀장 고르기`}>
        {!q && (
          <li>
            <button type="button" className={row(value == null)} onClick={() => onChange(null)}>
              <span className="flex-1 text-muted-foreground">공석</span>
              {value == null && <Check className="h-4 w-4 text-primary" />}
            </button>
          </li>
        )}
        {loading ? (
          <li className="px-3 py-2 text-sm text-muted-foreground">불러오는 중…</li>
        ) : shown.length === 0 ? (
          <li className="px-3 py-2 text-sm text-muted-foreground">검색 결과가 없습니다.</li>
        ) : (
          shown.map((e) => (
            <li key={e.id}>
              <button type="button" className={row(e.id === value)} onClick={() => onChange(e.id)}>
                <span className="min-w-0 flex-1 truncate">
                  <span className="font-medium">{e.name}</span>
                  <span className="ml-2 text-xs text-muted-foreground">{e.departmentName ?? "부서 없음"}</span>
                </span>
                {isLead(e) && (
                  <Badge variant="secondary" className="shrink-0">
                    팀장
                  </Badge>
                )}
                {e.id === value && <Check className="h-4 w-4 shrink-0 text-primary" />}
              </button>
            </li>
          ))
        )}
      </ul>
    </div>
  );
}

/** 팀장 이름 배지(굵게). null 이면 공석(테두리만). highlight 는 저장하면 바뀔 새 팀장 */
function LeadNameBadge({ name, highlight = false }: { name: string | null; highlight?: boolean }) {
  if (name == null) {
    return (
      <Badge variant="outline" className="text-sm text-muted-foreground">
        공석
      </Badge>
    );
  }
  return (
    <Badge variant={highlight ? "default" : "secondary"} className="text-sm font-semibold">
      {name}
    </Badge>
  );
}

/**
 * 팀장을 바꿀 때 확인 창 문구(사용자 관리의 교체 확인과 같은 내용): 누가 누구로 바뀌는지, 새 팀장의 권한·소속 변화,
 * 기존 팀장이 맡은 부서가 없어지면 사원이 된다는 것, 자동 승인이 꺼진다는 것.
 */
function leadChangeNotice(
  dept: Department,
  deptName: string,
  candidates: Employee[],
  nextId: number | null,
): { title: string; lines: string[]; warning: string } {
  const prev = candidates.find((e) => e.id === dept.leadId);
  const prevName = dept.leadName ?? prev?.name ?? null;
  const next = candidates.find((e) => e.id === nextId);
  const lines: string[] = [];
  if (next) {
    lines.push(
      prevName
        ? `${deptName} 팀장이 ${prevName} → ${next.name}님으로 교체됩니다.`
        : `${deptName} 팀장: 공석 → ${next.name}님`,
    );
    if (isLead(next)) {
      lines.push(`${next.name}님은 맡던 부서(${next.departmentName ?? ""})와 함께 ${deptName}도 맡습니다.`);
    } else if (next.departmentId === dept.id) {
      lines.push(`${next.name}님은 팀장 권한이 생깁니다.`);
    } else {
      lines.push(
        `${next.name}님은 팀장 권한이 생기고 소속이 ${next.departmentName ?? "부서 없음"} → ${deptName}(으)로 바뀝니다.`,
      );
    }
  } else if (prevName) {
    lines.push(`${deptName} 팀장: ${prevName} → 공석`);
  }
  // 기존 팀장이 이 부서만 맡고 있었으면 팀장 권한이 빠진다(소속은 이 부서에 남음)
  if (prev && prev.departmentIds.length <= 1) {
    lines.push(
      prev.roles.includes("HR_ADMIN")
        ? `${prev.name}님은 맡은 부서가 없어 팀장 권한이 빠집니다(인사관리자 권한은 그대로, 소속은 최상위 부서).`
        : `${prev.name}님은 맡은 부서가 없어 팀장 권한이 빠지고 ${deptName} 사원으로 남습니다.`,
    );
  }
  return {
    title: next && prevName ? "팀장을 교체할까요?" : "팀장을 바꿀까요?",
    lines,
    warning: `팀장이 바뀌면 ${deptName}의 신청·취소 자동 승인이 꺼집니다. 필요하면 새 팀장이 팀 › 설정에서 다시 켭니다.`,
  };
}
