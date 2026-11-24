import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import {
  Building2,
  ChevronDown,
  ChevronRight,
  Download,
  FileSpreadsheet,
  MinusCircle,
  RotateCcw,
  Search,
  User,
  Users,
} from "lucide-react";
import { reportApi } from "@/api/dashboard";
import { departmentApi } from "@/api/departments";
import { employeeApi } from "@/api/employees";
import { applyDepartmentChange, type PickerPerson } from "@/components/DepartmentPersonPicker";
import type { AllOption } from "@/components/DepartmentTreeSelect";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import ProtectedExportDialog from "@/components/ProtectedExportDialog";
import { flattenDepartments, scopedTree } from "@/lib/departmentTree";
import { cn } from "@/lib/utils";
import {
  EMPLOYEE_STATUS_VIEW_BADGE,
  EMPLOYEE_STATUS_VIEW_LABEL,
  EMPLOYEE_STATUS_VIEW_ORDER,
  employeeStatusTitle,
  employeeStatusView,
  type Department,
  type EmployeeAbsence,
  type EmployeeStatus,
  type EmployeeStatusView,
  type ProtectedExportBody,
} from "@/types";

/** 직원 목록은 한 번에 받아 화면에서 검색한다(리포트 대상 고르기용, 퇴사자 포함). */
const ALL_EMPLOYEES = 1000;
/** 연도 고르기: 내년부터 2000년까지(서버가 받는 범위 2000~2100 안) */
const FIRST_YEAR = 2000;

/** 표의 한 사람: 고르기 도구의 사람 + 직급·상태·부서 경로 */
export interface Person extends PickerPerson {
  status: EmployeeStatus;
  /**
   * 오늘 들어 있는 확정된 휴직의 기간(사용자 목록과 같은 값). 있으면 상태 칸이 "휴직"이다.
   * 휴직 중인 사람도 재직자처럼 고를 수 있다. 상태 칸을 숨기는 곳(휴가 메일 참조)은 비워 둔다
   */
  absence?: EmployeeAbsence | null;
  /** "연구소 › 개발팀"(동시 소속은 쉼표로) */
  departmentPath: string;
}

/** 부서와 그 아래 모든 하위 부서의 id(자신 포함). */
function subtreeIds(d: Department): number[] {
  return [d.id, ...d.children.flatMap(subtreeIds)];
}

/** 이름에 검색어가 든 부서와 그 위 부서만 남긴 트리(검색어가 없으면 그대로) */
function filterTree(tree: Department[], word: string): Department[] {
  if (!word) return tree;
  return tree.flatMap((d) => {
    const children = filterTree(d.children ?? [], word);
    return d.name.toLowerCase().includes(word) || children.length > 0 ? [{ ...d, children }] : [];
  });
}

/**
 * 리포트 › 연차현황표(2026-10-23 화면 개편): 위에 연도와 고른 결과(선택 부서·자동 선택 사용자·제외 사용자),
 * 아래 두 칸에 부서 트리(검색·접기)와 사용자 표(검색·상태 거르기). 부서를 체크하면 그 부서 사람이 함께 체크되고
 * (자동 선택), 표에서 한 명씩 뺄 수 있다(제외). 출력 대상은 체크된 사용자다(부서도 보내면 뺀 사람이 다시 들어간다).
 * 팀장은 맡은 팀(하위 포함)만 보인다: 트리는 그 줄기만, 사용자는 서버가 범위 안만 준다.
 */
export default function UsageExportTab({ limited, scopeDepartmentIds }: {
  limited: boolean;
  scopeDepartmentIds: number[];
}) {
  const thisYear = new Date().getFullYear();
  const years = useMemo(
    () => Array.from({ length: thisYear + 1 - FIRST_YEAR + 1 }, (_, i) => thisYear + 1 - i),
    [thisYear],
  );
  const [year, setYear] = useState(thisYear);
  const [exportOpen, setExportOpen] = useState(false);
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  const [employeeIds, setEmployeeIds] = useState<Set<number>>(new Set());

  const { fullTree, people, loadingPeople } = usePickerPeople();
  const tree = useMemo(
    () => (limited ? scopedTree(fullTree, new Set(scopeDepartmentIds)) : fullTree),
    [fullTree, limited, scopeDepartmentIds],
  );

  // 위 요약: 체크한 부서 소속(자동 선택) 중 표에서 뺀 사람이 제외 사용자
  const autoSelected = useMemo(
    () =>
      people.filter((p) => {
        const mine = p.departmentIds?.length ? p.departmentIds : p.departmentId != null ? [p.departmentId] : [];
        return mine.some((id) => departmentIds.has(id));
      }),
    [people, departmentIds],
  );
  const excluded = autoSelected.filter((p) => !employeeIds.has(p.id)).length;

  const changeDepartments = (next: Set<number>) => {
    setEmployeeIds((prev) => applyDepartmentChange(departmentIds, next, people, prev));
    setDepartmentIds(next);
  };
  const reset = () => {
    setDepartmentIds(new Set());
    setEmployeeIds(new Set());
  };

  const nothingChosen = departmentIds.size === 0 && employeeIds.size === 0;
  // 부서는 골랐는데 체크된 사람이 없으면(빈 부서이거나 모두 해제) 막는다. 빈 목록을 보내면 전체가 출력된다
  const emptyDepartments = departmentIds.size > 0 && employeeIds.size === 0;

  // 내려받기는 창에서 사유(필수)를 받은 뒤 POST 로(비밀번호를 건 파일, 비밀번호는 메일로만, 2026-10-30)
  const download = (body: ProtectedExportBody) =>
    reportApi.usageExport({ ...body, year, departmentIds: [], employeeIds: [...employeeIds] });

  return (
    <Card>
      <CardContent className="space-y-5 p-5 sm:p-6">
        <div className="flex gap-3">
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary">
            <FileSpreadsheet className="h-5 w-5" />
          </div>
          <div className="min-w-0">
            <h2 className="text-lg font-semibold">연차현황표</h2>
            <p className="text-sm text-muted-foreground">
              선택한 연도의 연차 사용 현황(첫 시트에 팀별 직원의 부여·사용·남은 연차와 사용한 날짜, 경조사·공가·병가
              표, 그 뒤에 직원마다 개인별 휴가 사용 대장 시트)을 엑셀로 출력합니다. 부서나
              사용자를 고르면 그 대상만, 아무것도 고르지 않으면 {limited ? "맡은 팀 전체" : "전체"}를 출력합니다.
            </p>
          </div>
        </div>

        {/* 연도와 고른 결과 요약. 좁은 화면에서는 두 줄로 */}
        <div className="grid grid-cols-1 gap-4 rounded-lg sm:grid-cols-2 lg:grid-cols-[minmax(0,1.2fr)_repeat(3,minmax(0,1fr))] lg:divide-x">
          <div className="flex items-center gap-4 lg:pr-6">
            <Label htmlFor="report-year" className="shrink-0">
              연도
            </Label>
            <Select value={String(year)} onValueChange={(v) => setYear(Number(v))}>
              <SelectTrigger id="report-year" className="h-10">
                <SelectValue />
              </SelectTrigger>
              <SelectContent className="max-h-72">
                {years.map((y) => (
                  <SelectItem key={y} value={String(y)}>
                    {y}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>
          <Stat icon={Building2} label="선택 부서" value={`${departmentIds.size}개`} />
          <Stat icon={Users} label="자동 선택 사용자" value={`${autoSelected.length}명`} />
          <Stat icon={MinusCircle} label="제외 사용자" value={`${excluded}명`} />
        </div>

        <div className="grid gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <DepartmentPanel
            tree={tree}
            selected={departmentIds}
            onChange={changeDepartments}
            all={{ active: nothingChosen, onSelect: reset }}
          />
          <PeoplePanel
            people={people}
            loading={loadingPeople}
            selected={employeeIds}
            onChange={setEmployeeIds}
          />
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <Button size="lg" onClick={() => setExportOpen(true)} disabled={emptyDepartments}>
            <Download className="h-4 w-4" /> 엑셀 다운로드
          </Button>
          <Button variant="ghost" onClick={reset} disabled={nothingChosen}>
            <RotateCcw className="h-4 w-4" /> 선택 초기화
          </Button>
          <span className="text-sm text-muted-foreground">
            {nothingChosen
              ? limited
                ? "맡은 팀 직원 전체를 출력합니다."
                : "전체 직원을 출력합니다."
              : emptyDepartments
                ? "출력할 사용자가 없습니다. 사용자를 체크해 주세요."
                : `사용자 ${employeeIds.size}명을 출력합니다.`}
          </span>
        </div>
        <ProtectedExportDialog
          open={exportOpen}
          onOpenChange={setExportOpen}
          title="연차현황표 엑셀 내려받기"
          summary={`${year}년 · ${
            nothingChosen ? (limited ? "맡은 팀 직원 전체" : "전체 직원") : `사용자 ${employeeIds.size}명`
          }`}
          onDownload={download}
        />
      </CardContent>
    </Card>
  );
}

/**
 * 고르기 표의 사람 목록(관리 전용 계정 제외, 팀별 정렬)과 부서 트리. 리포트 연차현황표와 포상 지급이 함께 쓴다.
 * 팀장이면 서버가 맡은 팀 사람만 준다.
 */
export function usePickerPeople() {
  const { data: fullTree = [] } = useQuery({ queryKey: ["departments", "tree"], queryFn: departmentApi.tree });
  const { data: employeePage, isLoading: loadingPeople } = useQuery({
    queryKey: ["employees", "report-picker"],
    queryFn: () => employeeApi.search({ size: ALL_EMPLOYEES }),
  });
  // 부서 경로는 전체 트리로 만든다(팀장 범위에서도 "연구소 › 개발팀"처럼 위 부서까지 보이게)
  const departments = useMemo(() => flattenDepartments(fullTree), [fullTree]);
  const paths = useMemo(() => new Map(departments.map((o) => [o.id, o.path])), [departments]);
  // 팀별 정렬 순서: 부서 트리 순서(부서 관리·엑셀과 같은 순서). 동시 소속은 대표 소속 기준, 부서 없으면 맨 뒤
  const teamOrder = useMemo(() => new Map(departments.map((o, i) => [o.id, i])), [departments]);
  // 리포트는 관리 전용 계정을 빼고 출력하므로 고르는 목록에서도 뺀다
  const people = useMemo<Person[]>(
    () =>
      (employeePage?.content ?? [])
        .filter((e) => !e.systemAccount)
        .sort(
          (a, b) =>
            (teamOrder.get(a.departmentId ?? -1) ?? Infinity) - (teamOrder.get(b.departmentId ?? -1) ?? Infinity) ||
            // 같은 팀 안에서는 재직 → 휴직 → 퇴사 순
            EMPLOYEE_STATUS_VIEW_ORDER.indexOf(employeeStatusView(a)) -
              EMPLOYEE_STATUS_VIEW_ORDER.indexOf(employeeStatusView(b)) ||
            a.name.localeCompare(b.name, "ko"),
        )
        .map((e) => {
          const ids = e.departmentIds?.length ? e.departmentIds : e.departmentId != null ? [e.departmentId] : [];
          return {
            id: e.id,
            name: e.name,
            departmentId: e.departmentId,
            departmentIds: e.departmentIds,
            departmentName: e.departmentName,
            position: e.position,
            status: e.status,
            absence: e.absence,
            departmentPath: ids.map((id) => paths.get(id)).filter(Boolean).join(", ") || e.departmentName || "",
          };
        }),
    [employeePage, paths, teamOrder],
  );
  return { fullTree, people, loadingPeople };
}

/** 위 요약 칸 하나: 아이콘 · 이름 · 숫자 */
function Stat({ icon: Icon, label, value }: { icon: typeof Users; label: string; value: string }) {
  return (
    <div className="flex items-center gap-3 lg:px-6">
      <Icon className="h-6 w-6 shrink-0 text-primary/80" />
      <div>
        <p className="text-xs text-muted-foreground">{label}</p>
        <p className="text-lg font-bold text-primary">{value}</p>
      </div>
    </div>
  );
}

/** 두 칸의 머리: 아이콘 · 제목 · 설명, 오른쪽에 개수·버튼 */
/** 패널 제목 줄. 제목 아래 설명 글은 없앴다(2026-11-20 사용자 요청: 부서·사용자 선택 아래 회색 글) */
function PanelHeader({ icon: Icon, title, children }: {
  icon: typeof Users;
  title: string;
  children?: React.ReactNode;
}) {
  return (
    // 높이를 버튼 줄(36px)로 맞춰 두 패널의 검색칸·목록 상자가 같은 높이에서 시작한다(2026-11-20 사용자 요청: 좌우 대칭)
    <div className="flex min-h-9 flex-wrap items-center gap-3">
      <Icon className="h-5 w-5 shrink-0 text-primary" />
      <div className="min-w-0 flex-1">
        <h3 className="font-semibold">{title}</h3>
      </div>
      {children && <div className="flex items-center gap-2">{children}</div>}
    </div>
  );
}

/** 왼쪽: 부서 트리. 상위를 체크하면 하위도 함께(해제도 함께), 하위는 따로 해제. 이름으로 찾고 가지를 접는다 */
export function DepartmentPanel({ tree, selected, onChange, all }: {
  tree: Department[];
  selected: Set<number>;
  onChange: (next: Set<number>) => void;
  /** 아무것도 고르지 않으면 전체인 곳(리포트·메일 참조): 최상위 부서 줄을 "전체"로({@link AllOption}) */
  all?: AllOption;
}) {
  const [keyword, setKeyword] = useState("");
  const [collapsed, setCollapsed] = useState<Set<number>>(new Set());
  const word = keyword.trim().toLowerCase();
  const visible = useMemo(() => filterTree(tree, word), [tree, word]);

  const toggle = (d: Department) => {
    const next = new Set(selected);
    const ids = subtreeIds(d);
    if (selected.has(d.id)) ids.forEach((id) => next.delete(id));
    else ids.forEach((id) => next.add(id));
    onChange(next);
  };
  const toggleOpen = (id: number) =>
    setCollapsed((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  return (
    <section className="flex flex-col gap-3">
      <PanelHeader icon={Building2} title="부서 선택">
        {selected.size > 0 && <Badge>{selected.size}개 선택됨</Badge>}
      </PanelHeader>
      <div className="relative">
        <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
        <Input
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
          placeholder="부서명으로 검색하기"
          aria-label="부서명으로 검색하기"
          className="h-10 pl-9"
        />
      </div>
      {/* 오른쪽 사용자 표와 같은 높이·테두리 상자 */}
      <div className="h-80 overflow-y-auto rounded-md border p-2">
        {visible.length === 0 ? (
          <p className="py-6 text-center text-sm text-muted-foreground">
            {tree.length === 0 ? "부서가 없습니다." : "맞는 부서가 없습니다."}
          </p>
        ) : (
          <ul>
            {visible.map((d) => (
              <TreeNode
                key={d.id}
                dept={d}
                all={all && tree.length === 1 && visible.length === 1 ? all : undefined}
                selected={selected}
                // 검색 중에는 찾은 부서가 보이게 모두 펼친다
                collapsed={word ? new Set() : collapsed}
                onToggle={toggle}
                onToggleOpen={toggleOpen}
              />
            ))}
          </ul>
        )}
      </div>
    </section>
  );
}

function TreeNode({ dept, selected, collapsed, onToggle, onToggleOpen, all }: {
  dept: Department;
  selected: Set<number>;
  collapsed: Set<number>;
  onToggle: (d: Department) => void;
  onToggleOpen: (id: number) => void;
  all?: AllOption;
}) {
  const checked = all ? all.active : selected.has(dept.id);
  // 자신은 빠졌지만 아래에 체크된 부서가 있으면 일부 선택 표시
  const partial = !checked && subtreeIds(dept).slice(all ? 0 : 1).some((id) => selected.has(id));
  const hasChildren = dept.children.length > 0;
  const open = hasChildren && !collapsed.has(dept.id);
  return (
    <li>
      <div className="flex items-center gap-1 rounded-md py-1 pr-2 hover:bg-accent">
        {hasChildren ? (
          <button
            type="button"
            onClick={() => onToggleOpen(dept.id)}
            aria-label={`${dept.name} ${open ? "접기" : "펼치기"}`}
            aria-expanded={open}
            className="flex h-6 w-6 shrink-0 items-center justify-center rounded text-muted-foreground hover:text-foreground"
          >
            {open ? <ChevronDown className="h-4 w-4" /> : <ChevronRight className="h-4 w-4" />}
          </button>
        ) : (
          <span className="w-6 shrink-0" />
        )}
        <label className="flex flex-1 cursor-pointer items-center gap-2.5 text-sm">
          <input
            type="checkbox"
            className="h-4 w-4 accent-primary"
            checked={checked}
            ref={(el) => {
              if (el) el.indeterminate = partial;
            }}
            onChange={() => (all ? all.onSelect() : onToggle(dept))}
          />
          {all ? (
            <span className="font-medium">
              전체 <span className="text-xs font-normal text-muted-foreground">({dept.name})</span>
            </span>
          ) : (
            <span className="font-medium">{dept.name}</span>
          )}
          <span className="text-xs text-muted-foreground">{dept.memberCount}명</span>
        </label>
      </div>
      {open && (
        // 하위 부서는 왼쪽 안내선 안에 들여 쓴다
        <ul className="ml-3 border-l pl-3">
          {dept.children.map((c) => (
            <TreeNode
              key={c.id}
              dept={c}
              selected={selected}
              collapsed={collapsed}
              onToggle={onToggle}
              onToggleOpen={onToggleOpen}
            />
          ))}
        </ul>
      )}
    </li>
  );
}

/**
 * 오른쪽: 사용자 표. 이름·부서·직급으로 찾고 상태로 거른다. 머리 체크는 보이는 사람 전부를 넣고 뺀다.
 * 개인 설정 › 휴가 메일 참조도 쓴다: 그 목록은 서버가 퇴사자를 이미 빼서 상태 칸·거르기를 숨긴다(showStatus=false).
 */
export function PeoplePanel({ people, loading, selected, onChange, showStatus = true }: {
  people: Person[];
  loading: boolean;
  selected: Set<number>;
  onChange: (next: Set<number>) => void;
  showStatus?: boolean;
}) {
  const [keyword, setKeyword] = useState("");
  // 상태 거르기는 화면에 보이는 상태(재직 · 휴직 · 퇴사)로: 재직을 고르면 휴직 중인 사람은 빠진다
  const [status, setStatus] = useState<"ALL" | EmployeeStatusView>("ALL");
  const visible = useMemo(() => {
    const words = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean);
    return people.filter((p) => {
      if (status !== "ALL" && employeeStatusView(p) !== status) return false;
      const text = `${p.name} ${p.departmentPath} ${p.departmentName ?? ""} ${p.position ?? ""}`.toLowerCase();
      return words.every((w) => text.includes(w));
    });
  }, [people, keyword, status]);
  const allVisibleChecked = visible.length > 0 && visible.every((p) => selected.has(p.id));
  const someVisibleChecked = visible.some((p) => selected.has(p.id));

  const toggle = (id: number) => {
    const next = new Set(selected);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    onChange(next);
  };
  const setVisible = (on: boolean) => {
    const next = new Set(selected);
    visible.forEach((p) => (on ? next.add(p.id) : next.delete(p.id)));
    onChange(next);
  };

  return (
    <section className="flex min-w-0 flex-col gap-3">
      <PanelHeader icon={User} title="사용자 선택">
        <Badge>
          {selected.size}명 선택됨 (전체 {people.length}명)
        </Badge>
        <Button variant="outline" size="sm" onClick={() => setVisible(true)} disabled={visible.length === 0}>
          전체 선택
        </Button>
      </PanelHeader>
      <div className="flex gap-2">
        <div className="relative flex-1">
          <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            placeholder="이름, 부서, 직급으로 검색하기"
            aria-label="사용자를 이름 · 부서 · 직급으로 찾기"
            className="h-10 pl-9"
          />
        </div>
        {showStatus && (
          <Select value={status} onValueChange={(v) => setStatus(v as "ALL" | EmployeeStatusView)}>
            <SelectTrigger className="h-10 w-32 shrink-0" aria-label="상태로 거르기">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value="ALL">전체 상태</SelectItem>
              {EMPLOYEE_STATUS_VIEW_ORDER.map((s) => (
                <SelectItem key={s} value={s}>
                  {EMPLOYEE_STATUS_VIEW_LABEL[s]}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        )}
      </div>
      <div className="h-80 overflow-auto rounded-md border">
        {/* 좁은 화면에서도 이름·직급·상태가 두 줄로 꺾이지 않게 줄바꿈을 막고, 넘치면 가로로 스크롤한다.
            칸 너비는 고정(table-fixed)이고 남는 폭은 부서가 쓴다: 긴 부서 경로·이름·직급은 말줄임(…)하고 마우스를 올리면 전체.
            예전 최소 너비 520px 은 두 사이드바를 다 펼친 1440px 화면(포상 관리 › 지급)에서 상태 칸을 스크롤 안에 숨겼다(2026-11-23) */}
        <table className="w-full min-w-[22rem] table-fixed whitespace-nowrap text-sm">
          <thead className="sticky top-0 z-10 bg-muted/60 text-xs text-muted-foreground backdrop-blur">
            <tr>
              <th className="w-10 px-3 py-2 text-left">
                <input
                  type="checkbox"
                  aria-label="보이는 사용자 모두 선택"
                  className="h-4 w-4 accent-primary"
                  checked={allVisibleChecked}
                  ref={(el) => {
                    if (el) el.indeterminate = !allVisibleChecked && someVisibleChecked;
                  }}
                  onChange={() => setVisible(!allVisibleChecked)}
                  disabled={visible.length === 0}
                />
              </th>
              <th className="w-20 px-3 py-2 text-left font-medium">이름</th>
              <th className="px-3 py-2 text-left font-medium">부서</th>
              <th className="w-[6.5rem] px-3 py-2 text-left font-medium">직급</th>
              {showStatus && <th className="w-[4.5rem] px-3 py-2 text-left font-medium">상태</th>}
            </tr>
          </thead>
          <tbody className="divide-y">
            {loading ? (
              <tr>
                <td colSpan={showStatus ? 5 : 4} className="px-3 py-8 text-center text-muted-foreground">
                  불러오는 중…
                </td>
              </tr>
            ) : visible.length === 0 ? (
              <tr>
                <td colSpan={showStatus ? 5 : 4} className="px-3 py-8 text-center text-muted-foreground">
                  맞는 사용자가 없습니다.
                </td>
              </tr>
            ) : (
              visible.map((p) => (
                <tr
                  key={p.id}
                  onClick={() => toggle(p.id)}
                  className={cn("cursor-pointer hover:bg-accent", selected.has(p.id) && "bg-primary/5")}
                >
                  <td className="px-3 py-2">
                    <input
                      type="checkbox"
                      aria-label={`${p.name} 선택`}
                      className="h-4 w-4 accent-primary"
                      checked={selected.has(p.id)}
                      onChange={() => toggle(p.id)}
                      onClick={(e) => e.stopPropagation()}
                    />
                  </td>
                  <td className="truncate px-3 py-2 font-medium" title={p.name}>{p.name}</td>
                  <td className="truncate px-3 py-2 text-muted-foreground" title={p.departmentPath || undefined}>
                    {p.departmentPath || "부서 없음"}
                  </td>
                  <td className="truncate px-3 py-2 text-muted-foreground" title={p.position ?? undefined}>{p.position ?? "-"}</td>
                  {showStatus && (
                    <td className="px-3 py-2">
                      {/* 사용자 관리 목록과 같은 배지: 재직 · 휴직(마우스를 올리면 기간) · 퇴사 */}
                      <Badge variant={EMPLOYEE_STATUS_VIEW_BADGE[employeeStatusView(p)]} title={employeeStatusTitle(p)}>
                        {EMPLOYEE_STATUS_VIEW_LABEL[employeeStatusView(p)]}
                      </Badge>
                    </td>
                  )}
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>
    </section>
  );
}
