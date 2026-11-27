import { useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Plus,
  Search,
  Pencil,
  UserX,
  UserCheck,
  KeyRound,
  Upload,
  Download,
} from "lucide-react";
import { employeeApi, type EmployeeCreate } from "@/api/employees";
import { positionApi } from "@/api/positions";
import { policyApi } from "@/api/policy";
import { futureLeaveWarning } from "@/lib/futureLeaveWarning";
import PositionCombobox from "@/components/PositionCombobox";
import { leaveApi } from "@/api/leave";
import { formatDays } from "@/lib/leaveFormat";
import { departmentApi } from "@/api/departments";
import DepartmentFilter from "@/components/DepartmentFilter";
import { flattenDepartments, type DepartmentOption } from "@/lib/departmentTree";
import {
  EMPLOYEE_STATUS_VIEW_BADGE,
  EMPLOYEE_STATUS_VIEW_LABEL,
  EMPLOYEE_STATUS_VIEW_ORDER,
  employeeStatusTitle,
  employeeStatusView,
  ROLE_LABEL,
  ROLE_ORDER,
  roleIncludes,
  rolesLabel,
  type Employee,
  type Role,
} from "@/types";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Card, CardContent } from "@/components/ui/card";
import { Badge } from "@/components/ui/badge";
import {
  PagedTableBox,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  SortableTableHead,
} from "@/components/ui/table";
import { useTableSort } from "@/lib/useTableSort";
import { todayString } from "@/lib/dateFormat";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import { invalidateOrgData } from "@/lib/invalidate";
import ProtectedExportDialog from "@/components/ProtectedExportDialog";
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
  SelectItem,
  SelectTreeItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import { useConfirm } from "@/components/ui/confirm";
import { cn } from "@/lib/utils";
import { isValidPhone, normalizePhone, PHONE_MESSAGE } from "@/lib/phone";
import { PhoneInput } from "@/components/PhoneInput";
import { extractErrorMessage } from "@/api/client";
import { useAuthStore } from "@/store/auth";

/** 서버 EmployeeService.HIRE_DATE_IN_FUTURE 와 같은 문구 */
const HIRE_DATE_MESSAGE = "입사일은 오늘 날짜까지만 입력할 수 있습니다.";

/** 사용자 관리에서 줄 수 있는 권한(둘 다 고를 수 있다). 아무것도 고르지 않으면 사원 */
const GRANTABLE_ROLES: Role[] = ["TEAM_LEAD", "HR_ADMIN"];

/** 주소의 "3,4,7" → 부서 id 집합 */
function parseIds(text: string): Set<number> {
  return new Set(text.split(",").map(Number).filter((n) => Number.isInteger(n) && n > 0));
}

/** 시스템 관리자 계정(관리 전용 계정이나 시스템 관리자 권한) */
function isSystemAdminAccount(e: Employee): boolean {
  return e.systemAccount || e.roles.includes("SYSTEM_ADMIN");
}

export default function EmployeePage() {
  const qc = useQueryClient();
  const myId = useAuthStore((s) => s.user?.id);
  // 시스템 관리자 계정은 시스템 관리자만 고친다(서버도 403, 2026-11-23 UI 테스트 피드백). 인사관리자에게는 그 줄을 열지 않는다
  const canEditSystemAccount = useAuthStore((s) => roleIncludes(s.user?.role, "SYSTEM_ADMIN"));
  const canEdit = (e: Employee) => canEditSystemAccount || !isSystemAdminAccount(e);
  const { toast } = useToast();
  const confirm = useConfirm();
  const fileRef = useRef<HTMLInputElement>(null);

  // 검색어는 주소(?keyword=)에 둔다. 부서 관리에서 부서를 눌러 넘어오면 ?departmentIds= 로 그 부서(하위 포함)가 체크된 채 열린다
  const [searchParams, setSearchParams] = useSearchParams();
  const search = searchParams.get("keyword") ?? "";
  const deptParam = searchParams.get("departmentIds") ?? "";
  const [keyword, setKeyword] = useState(search);
  const [page, setPage] = useState(0);
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(() => parseIds(deptParam));
  useEffect(() => {
    setKeyword(search);
    setPage(0);
  }, [search]);
  useEffect(() => {
    if (!deptParam) return;
    setDepartmentIds(parseIds(deptParam));
    setPage(0);
  }, [deptParam]);
  const [editing, setEditing] = useState<Employee | null>(null);
  const [creating, setCreating] = useState(false);
  /** 엑셀 일괄 등록에서 등록하지 못한 행과 이유(닫을 때까지 보여 줌) */
  const [importErrors, setImportErrors] = useState<string[]>([]);
  /** 사용자 엑셀 내려받기 창(사유·비밀번호 받는 사람) */
  const [exporting, setExporting] = useState(false);

  // 부서 선택은 부서 관리 트리와 같은 순서·들여쓰기로 보여 준다
  const { data: departmentTree = [] } = useQuery({
    queryKey: ["departments", "tree"],
    queryFn: departmentApi.tree,
  });
  const departments = useMemo(() => flattenDepartments(departmentTree), [departmentTree]);

  const { data, isLoading } = useQuery({
    queryKey: ["employees", { search, page, departments: [...departmentIds] }],
    queryFn: () =>
      employeeApi.search({ keyword: search || undefined, departmentIds: [...departmentIds], page, size: 15 }),
    // 다음 페이지를 불러오는 동안 앞 페이지를 그대로 둔다(표 상자 높이·페이지 단추가 깜박이지 않게)
    placeholderData: (prev) => prev,
  });
  // 퇴사·복원·검색으로 페이지 수가 줄어 지금 페이지가 없어지면 마지막 페이지로 옮긴다(빈 표에 페이지 단추까지 사라지지 않게)
  useEffect(() => {
    if (data && page > 0 && page >= data.totalPages) setPage(Math.max(data.totalPages - 1, 0));
  }, [data, page]);
  useArrowKeyNavigation({
    onPrev: page > 0 ? () => setPage((p) => p - 1) : null,
    onNext: data && page + 1 < data.totalPages ? () => setPage((p) => p + 1) : null,
  });
  // 서버가 이름순으로 페이지를 나눠 주므로 정렬은 지금 페이지 안에서만 한다
  const { sorted, sort, toggle } = useTableSort(data?.content ?? [], {
    name: (e) => e.name,
    email: (e) => e.email,
    department: (e) => e.departmentName,
    // 권한은 높은 권한 순(시스템관리자 → 인사관리자 → 팀장 → 사원)
    roles: (e) => ROLE_ORDER.indexOf(e.role),
    // 상태는 재직 → 휴직 → 퇴사
    status: (e) => EMPLOYEE_STATUS_VIEW_ORDER.indexOf(employeeStatusView(e)),
  });

  const invalidate = () => invalidateOrgData(qc);

  const resignMutation = useMutation({
    mutationFn: (id: number) => employeeApi.resign(id),
    onSuccess: () => {
      toast({ title: "퇴사 처리되었습니다.", variant: "success" });
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  const reactivateMutation = useMutation({
    mutationFn: (id: number) => employeeApi.reactivate(id),
    onSuccess: () => {
      toast({ title: "복원되었습니다.", variant: "success" });
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  // 일괄 등록 중에는 엑셀 등록 버튼을 막는다(같은 파일을 두 번 올리지 않게)
  const importMutation = useMutation({
    mutationFn: (file: File) => employeeApi.importExcel(file),
    onSuccess: (result) => {
      const lines = [
        ...result.notices,
        ...(result.errors.length ? [`${result.errors.length}건은 등록하지 못했습니다(화면 위 목록 확인).`] : []),
      ];
      toast({
        title: `${result.created}명 등록 완료${result.resigned ? ` (퇴사자 ${result.resigned}명 포함)` : ""}`,
        description: lines.length ? lines.join(" ") : undefined,
        variant: result.errors.length ? "default" : "success",
      });
      setImportErrors(result.errors);
      invalidate();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  const onImport = async (file: File) => {
    const ok = await confirm({
      title: "엑셀 파일로 사용자를 일괄 등록할까요?",
      description:
        `${file.name}\n부서는 이름 또는 경로(연구소 › 개발팀)로 적습니다. 이름이 같은 부서가 여럿이면 경로로 적어 주세요.\n` +
        "등록된 사용자마다 임시 비밀번호 메일이 발송됩니다. 상태가 퇴사인 줄은 퇴사자로 등록되고 메일이 가지 않습니다.",
      confirmText: "등록",
    });
    if (ok) importMutation.mutate(file);
  };


  const onSearch = (e: React.FormEvent) => {
    e.preventDefault();
    setPage(0);
    const trimmed = keyword.trim();
    setSearchParams(trimmed ? { keyword: trimmed } : {}, { replace: true });
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">사용자 관리</h1>
          <p className="text-sm text-muted-foreground">직원 계정과 권한, 부서 배치를 관리합니다.</p>
        </div>
        <div className="flex flex-wrap gap-2">
          <input
            ref={fileRef}
            type="file"
            accept=".xlsx"
            className="hidden"
            onChange={(e) => {
              const f = e.target.files?.[0];
              if (f) onImport(f);
              e.target.value = "";
            }}
          />
          <Button
            variant="outline"
            title="부서는 이름 또는 경로(연구소 › 개발팀)로 적습니다"
            onClick={() => fileRef.current?.click()}
            disabled={importMutation.isPending}
          >
            <Upload className="h-4 w-4" /> 엑셀 등록
          </Button>
          {/* 내보내기는 창에서 사유(필수)를 받고 비밀번호를 건 파일로(비밀번호는 메일로만, 2026-10-30) */}
          <Button variant="outline" onClick={() => setExporting(true)}>
            <Download className="h-4 w-4" /> 내보내기
          </Button>
          <ProtectedExportDialog
            open={exporting}
            onOpenChange={setExporting}
            title="사용자 엑셀 내려받기"
            summary="전 직원의 이메일·이름·부서·직급·전화번호·입사일·권한·상태·퇴사일"
            onDownload={employeeApi.exportExcel}
          />
          <Button onClick={() => setCreating(true)}>
            <Plus className="h-4 w-4" /> 사용자 추가
          </Button>
        </div>
      </div>

      {importErrors.length > 0 && (
        <div role="alert" className="space-y-2 rounded-md border border-amber-300 bg-amber-50 p-3 text-sm text-amber-900">
          <div className="flex items-center justify-between gap-2">
            <b>엑셀 등록에서 {importErrors.length}건은 등록하지 못했습니다.</b>
            <Button variant="ghost" size="sm" className="h-7" onClick={() => setImportErrors([])}>
              닫기
            </Button>
          </div>
          <ul className="max-h-40 list-disc space-y-0.5 overflow-y-auto pl-5">
            {importErrors.map((message, i) => (
              <li key={i}>{message}</li>
            ))}
          </ul>
        </div>
      )}

      <form onSubmit={onSearch} className="flex gap-2">
        <div className="relative max-w-sm flex-1">
          <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            className="pl-9"
            aria-label="이름·이메일·부서·직급·권한·상태 검색"
            placeholder="이름·이메일·부서·직급·권한·상태 검색"
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            maxLength={100}
          />
        </div>
        <Button type="submit" variant="secondary">
          검색
        </Button>
        <DepartmentFilter
          selected={departmentIds}
          onChange={(next) => {
            setDepartmentIds(next);
            setPage(0);
          }}
        />
      </form>

      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={!!data && data.totalPages > 1}>
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="name" sort={sort} onSort={toggle}>이름</SortableTableHead>
                <SortableTableHead sortKey="email" sort={sort} onSort={toggle}>이메일</SortableTableHead>
                <SortableTableHead sortKey="department" sort={sort} onSort={toggle}>부서</SortableTableHead>
                <SortableTableHead sortKey="roles" sort={sort} onSort={toggle}>권한</SortableTableHead>
                <SortableTableHead sortKey="status" sort={sort} onSort={toggle}>상태</SortableTableHead>
                <TableHead className="text-right">관리</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {isLoading ? (
                <TableRow>
                  <TableCell colSpan={6} className="py-8 text-center text-muted-foreground">
                    불러오는 중…
                  </TableCell>
                </TableRow>
              ) : data && data.content.length > 0 ? (
                sorted.map((e) => (
                  // 줄(칸)을 누르면 수정 창이 열린다(2026-10-21 사용자 요청). 관리 칸의 버튼은 각자 동작한다
                  <TableRow
                    key={e.id}
                    className={canEdit(e) ? "cursor-pointer" : undefined}
                    title={canEdit(e) ? "눌러서 수정" : "시스템 관리자 계정은 시스템 관리자만 수정할 수 있습니다."}
                    tabIndex={canEdit(e) ? 0 : undefined}
                    onClick={canEdit(e) ? () => setEditing(e) : undefined}
                    onKeyDown={(ev) => {
                      if (canEdit(e) && ev.key === "Enter" && ev.target === ev.currentTarget) setEditing(e);
                    }}
                  >
                    <TableCell className="font-medium">{e.name}</TableCell>
                    <TableCell className="text-muted-foreground">{e.email}</TableCell>
                    <TableCell>{e.departmentName ?? "-"}</TableCell>
                    <TableCell>
                      <div className="flex flex-wrap gap-1">
                        {(e.roles.length > 0 ? e.roles : (["EMPLOYEE"] as Role[])).map((r) => (
                          <Badge key={r} variant="secondary">
                            {ROLE_LABEL[r]}
                          </Badge>
                        ))}
                      </div>
                    </TableCell>
                    <TableCell>
                      {/* 재직 · 휴직(마우스를 올리면 기간) · 퇴사 */}
                      <Badge variant={EMPLOYEE_STATUS_VIEW_BADGE[employeeStatusView(e)]} title={employeeStatusTitle(e)}>
                        {EMPLOYEE_STATUS_VIEW_LABEL[employeeStatusView(e)]}
                      </Badge>
                    </TableCell>
                    {/* 관리 버튼(비밀번호 재설정·퇴사·복원)을 눌러도 줄의 수정 창이 함께 열리지 않게 */}
                    <TableCell onClick={(ev) => ev.stopPropagation()} onKeyDown={(ev) => ev.stopPropagation()}>
                      <div className="flex justify-end gap-1">
                        {canEdit(e) && (
                          <Button size="icon" variant="ghost" title="수정" onClick={() => setEditing(e)}>
                            <Pencil className="h-4 w-4" />
                          </Button>
                        )}
                        {/* 관리 전용 계정은 이메일이 없고 퇴사 처리할 수 없다. 본인도 퇴사 처리할 수 없다 */}
                        {!e.systemAccount && <ResetPasswordButton employee={e} />}
                        {e.systemAccount || e.id === myId ? null : e.status === "RESIGNED" ? (
                          <Button
                            size="icon"
                            variant="ghost"
                            title="복원"
                            disabled={reactivateMutation.isPending}
                            onClick={async () => {
                              const ok = await confirm({
                                title: `${e.name} 님을 재직 상태로 복원할까요?`,
                                description:
                                  "복원하면 다시 로그인할 수 있습니다. 아직 첫 비밀번호를 바꾸지 않은 계정이면 비밀번호 재설정 메일이 함께 갑니다.",
                                confirmText: "복원",
                              });
                              if (ok) reactivateMutation.mutate(e.id);
                            }}
                          >
                            <UserCheck className="h-4 w-4" />
                          </Button>
                        ) : (
                          <Button
                            size="icon"
                            variant="ghost"
                            title="퇴사 처리"
                            disabled={resignMutation.isPending}
                            onClick={async () => {
                              // 당겨쓴 연차(잔여 음수)가 남아 있으면 알린다. 시스템은 표시만 하고 정산은 따로(막지 않음)
                              const balance = await leaveApi.employeeBalance(e.id).catch(() => null);
                              const ok = await confirm({
                                title: `${e.name} 님을 퇴사 처리할까요?`,
                                description: "퇴사 처리하면 즉시 로그아웃되고 더 이상 로그인할 수 없습니다.",
                                warning:
                                  balance && balance.remaining < 0
                                    ? `당겨쓴 연차 ${formatDays(-balance.remaining)}일이 정산되지 않았습니다. 급여 정산 등은 따로 처리해 주세요.`
                                    : undefined,
                                confirmText: "퇴사 처리",
                                destructive: true,
                              });
                              if (ok) resignMutation.mutate(e.id);
                            }}
                          >
                            <UserX className="h-4 w-4 text-destructive" />
                          </Button>
                        )}
                      </div>
                    </TableCell>
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell colSpan={6} className="py-8 text-center text-muted-foreground">
                    사용자가 없습니다.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
          </PagedTableBox>
        </CardContent>
      </Card>

      {data && data.totalPages > 1 && (
        <div className="flex items-center justify-center gap-2">
          <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
            이전
          </Button>
          <span className="text-sm text-muted-foreground">
            {page + 1} / {data.totalPages}
          </span>
          <Button
            variant="outline"
            size="sm"
            disabled={page + 1 >= data.totalPages}
            onClick={() => setPage((p) => p + 1)}
          >
            다음
          </Button>
        </div>
      )}

      {(creating || editing) && (
        <EmployeeDialog
          employee={editing}
          departments={departments}
          onClose={() => {
            setCreating(false);
            setEditing(null);
          }}
          onSaved={() => {
            setCreating(false);
            setEditing(null);
            invalidate();
          }}
        />
      )}
    </div>
  );
}

function ResetPasswordButton({ employee }: { employee: Employee }) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const mutation = useMutation({
    mutationFn: () => employeeApi.sendPasswordResetMail(employee.id),
    onSuccess: () => toast({ title: "재설정 메일을 보냈습니다.", variant: "success" }),
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });
  const onClick = async () => {
    const ok = await confirm({
      title: "비밀번호 재설정 메일을 보낼까요?",
      description:
        `${employee.name}(${employee.email})님에게 비밀번호 재설정 링크를 메일로 보냅니다.\n` +
        "링크는 30분 동안 한 번만 쓸 수 있으며, 본인이 새 비밀번호를 정하기 전까지 기존 비밀번호는 그대로입니다.",
      confirmText: "메일 발송",
    });
    if (ok) mutation.mutate();
  };
  return (
    <Button size="icon" variant="ghost" title="재설정 메일 발송" onClick={onClick} disabled={mutation.isPending}>
      <KeyRound className="h-4 w-4" />
    </Button>
  );
}

/**
 * 사용자 수정 창 제목 아래의 계정 상태: 목록 상태 칸과 같은 배지(재직 초록 · 휴직 주황 · 퇴사 테두리)에
 * 휴직이면 기간, 퇴사면 퇴사일을 붙인다. 휴직 기간은 목록에서 연 줄의 값이라 오늘 확정된 휴직만 보인다.
 */
function EmployeeStatusLine({ employee }: { employee: Employee }) {
  const view = employeeStatusView(employee);
  const detail =
    view === "ON_ABSENCE" && employee.absence
      ? `${employee.absence.startDate} ~ ${employee.absence.endDate}`
      : view === "RESIGNED" && employee.resignedDate
        ? `퇴사일 ${employee.resignedDate}`
        : null;
  return (
    <div className="flex items-center gap-2 text-sm">
      <span className="text-muted-foreground">계정 상태</span>
      <Badge variant={EMPLOYEE_STATUS_VIEW_BADGE[view]}>
        {view === "ON_ABSENCE" ? "휴직 중" : EMPLOYEE_STATUS_VIEW_LABEL[view]}
      </Badge>
      {detail && <span className="text-muted-foreground">{detail}</span>}
    </div>
  );
}

function EmployeeDialog({
  employee,
  departments,
  onClose,
  onSaved,
}: {
  employee: Employee | null;
  departments: DepartmentOption[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { toast } = useToast();
  const confirm = useConfirm();
  const isEdit = !!employee;
  // 관리 전용 계정: 아이디(admin)와 권한은 고칠 수 없고 이름·부서·직급·연락처·입사일만
  const isSystem = !!employee?.systemAccount;
  // 본인: 실수로 자기 관리 권한을 잃지 않게 인사관리자 권한은 뺄 수 없다(서버도 막음). 팀장 권한·맡을 부서는 바꿀 수 있다
  // (2026-11-23 UI 테스트 피드백)
  const isSelf = useAuthStore((s) => !!employee && s.user?.id === employee.id);
  const roleLocked = isSystem;
  /** 본인 수정에서 잠그는 권한(회사 전체 권한) */
  const selfLockedRole = (role: Role) => isSelf && role === "HR_ADMIN";
  const [form, setForm] = useState<EmployeeCreate>({
    email: employee?.email ?? "",
    name: employee?.name ?? "",
    departmentIds: employee?.departmentIds ?? [],
    positionId: employee?.positionId ?? null,
    // 예전에 반쯤 하이픈으로 저장된 번호도 표준 모양으로 보인다(저장하면 그 모양으로 저장)
    phone: normalizePhone(employee?.phone),
    hireDate: employee?.hireDate ?? todayString(),
    roles: employee?.roles.filter((r) => r !== "SYSTEM_ADMIN") ?? [],
  });
  // 팀장은 맡을 부서를 여러 개(맡은 부서 모두에 소속), 그 밖은 소속 부서 하나만 고른다(관리 전용 계정도 하나)
  const teamLead = !isSystem && form.roles.includes("TEAM_LEAD");
  // 팀장을 겸하지 않는 인사관리자는 회사 전체 소속: 부서 칸은 최상위 부서로 고정(2026-10-26 사용자 결정, 서버도 같게 저장)
  const hrOnly = !isSystem && form.roles.includes("HR_ADMIN") && !teamLead;
  const topDepartment = departments.find((d) => d.depth === 0);

  const set = <K extends keyof EmployeeCreate>(k: K, v: EmployeeCreate[K]) =>
    setForm((f) => ({ ...f, [k]: v }));
  /** 직급 목록(시스템 관리 › 직급) */
  const { data: positions = [] } = useQuery({ queryKey: ["positions"], queryFn: positionApi.list });
  /** 연차 정책: 입사일 변경 경고를 입사일 기준일 때만 띄우려고 부여 기준을 본다 */
  const { data: policy } = useQuery({ queryKey: ["policy"], queryFn: policyApi.get, enabled: isEdit });

  const toggleRole = (role: Role) =>
    setForm((f) => {
      const roles = f.roles.includes(role) ? f.roles.filter((r) => r !== role) : [...f.roles, role];
      // 팀장을 빼면 소속은 하나만 남긴다(대표 소속, 맨 앞)
      const departmentIds =
        role === "TEAM_LEAD" && !roles.includes("TEAM_LEAD") ? f.departmentIds.slice(0, 1) : f.departmentIds;
      return { ...f, roles, departmentIds };
    });

  const toggleDepartment = (id: number) =>
    setForm((f) => ({
      ...f,
      departmentIds: f.departmentIds.includes(id)
        ? f.departmentIds.filter((d) => d !== id)
        : [...f.departmentIds, id],
    }));

  /**
   * 다른 사람이 팀장인 부서를 맡기면 교체한다(2026-10-26 사용자 결정): 저장 확인 창에 교체 내용을 보여 주고 확인받은 뒤
   * replaceLeads 로 보낸다. 기존 팀장이 그 부서만 맡았다면 팀장 권한이 빠지고 소속은 그 부서에 남는다.
   */
  const replacements = teamLead
    ? departments.filter((d) => form.departmentIds.includes(d.id) && d.leadId != null && d.leadId !== employee?.id)
    : [];
  const replaceLeads = replacements.length > 0;

  const save = useMutation({
    mutationFn: async () => {
      const payload = {
        email: form.email,
        name: form.name,
        departmentIds: hrOnly && topDepartment ? [topDepartment.id] : form.departmentIds,
        positionId: form.positionId ?? null,
        phone: form.phone || undefined,
        hireDate: form.hireDate,
        roles: form.roles,
        replaceLeads,
      };
      if (isEdit && employee) {
        return employeeApi.update(
          employee.id,
          isSystem ? { ...payload, email: undefined, roles: undefined } : payload,
        );
      }
      return employeeApi.create(payload);
    },
    onSuccess: () => {
      toast({
        title: isEdit ? "저장되었습니다." : "사용자를 추가하고 임시 비밀번호 메일을 보냈습니다.",
        variant: "success",
      });
      onSaved();
    },
    onError: (e) => toast({ title: extractErrorMessage(e), variant: "destructive" }),
  });

  // 입사일은 오늘까지만(미래 입사일 계정은 입사 전에 로그인해 기능을 쓸 수 있었다, 2026-11-10)
  const today = todayString();
  const hireDateInFuture = form.hireDate > today;

  const departmentPath = (id: number) => departments.find((d) => d.id === id)?.path ?? String(id);

  const onSave = async () => {
    // 서버도 같은 규칙으로 막는다(PhoneNumberValidator). 확인 창을 띄우기 전에 먼저 알린다
    if (!isValidPhone(form.phone)) {
      toast({ title: PHONE_MESSAGE, variant: "destructive" });
      return;
    }
    // 서버도 막는다(EmployeeService.requireHireDateNotFuture). 날짜 칸에 직접 쳐 넣으면 max 를 넘을 수 있다
    if (hireDateInFuture) {
      toast({ title: HIRE_DATE_MESSAGE, variant: "destructive" });
      return;
    }
    const lines: string[] = [`${form.name.trim()} (${form.email.trim()})`];
    const after = isSystem ? rolesLabel(employee?.roles) : rolesLabel(form.roles);
    if (isEdit && employee) {
      const before = rolesLabel(employee.roles);
      lines.push(before === after ? `권한: ${after}` : `권한 변경: ${before} → ${after}`);
    } else {
      lines.push(`권한: ${after}`);
    }
    if (teamLead) {
      lines.push(`담당 부서: ${form.departmentIds.map((id) => departmentPath(id)).join(", ")}`);
    } else if (hrOnly) {
      lines.push(`소속: ${topDepartment?.name ?? "최상위 부서"} (인사관리자는 회사 전체 소속)`);
    }
    if (!isEdit) {
      lines.push("임시 비밀번호가 사용자 이메일로 발송됩니다.");
    }
    const warnings = replacements.map((d) => `${d.name} 팀장이 ${d.leadName} → ${form.name.trim()}님으로 교체됩니다.`);
    // 교체로 맡은 부서가 하나도 남지 않는 기존 팀장
    const previousLeads = new Map(replacements.map((d) => [d.leadId!, d.leadName ?? ""]));
    for (const [leadId, leadName] of previousLeads) {
      const keeps = departments.some((d) => d.leadId === leadId && !replacements.some((r) => r.id === d.id));
      if (!keeps) warnings.push(`${leadName}님은 맡은 부서가 없어져 팀장 권한이 빠집니다(소속은 그대로).`);
    }
    if (replaceLeads) warnings.push("교체한 부서의 신청·취소 자동 승인은 꺼집니다.");
    // 입사일 기준 정책에서 입사일을 바꾸면 이미 낸 휴가의 연차 기간은 다시 계산하지 않는다(Fable 점검 2026-11-12 L10).
    // 회계연도 기준이면 연차 기간이 입사일과 무관해 알리지 않는다. 정책을 못 읽었으면 알린다(막지 않음)
    const hireDateChanged = isEdit && employee && employee.hireDate !== form.hireDate;
    const periodWarning =
      hireDateChanged && policy?.grantBasis !== "FISCAL_YEAR" ? await futureLeaveWarning(employee.id) : undefined;
    if (periodWarning) lines.push(`입사일 변경: ${employee?.hireDate ?? "-"} → ${form.hireDate}`);
    const warningParts = [
      ...(periodWarning ? [periodWarning] : []),
      ...(replaceLeads ? [`${warnings.join("\n")}\n정말 저장하시겠습니까?`] : []),
    ];
    const ok = await confirm({
      title: replaceLeads
        ? "팀장을 교체할까요?"
        : isEdit
          ? "사용자 정보를 저장할까요?"
          : "사용자를 추가할까요?",
      description: lines.join("\n"),
      warning: warningParts.length > 0 ? warningParts.join("\n\n") : undefined,
      confirmText: isEdit ? "저장" : "추가",
    });
    if (ok) save.mutate();
  };

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{isEdit ? "사용자 수정" : "사용자 추가"}</DialogTitle>
          {employee && <EmployeeStatusLine employee={employee} />}
          <DialogDescription className="sr-only">사용자 정보와 권한을 입력해 저장합니다.</DialogDescription>
        </DialogHeader>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <Field id="employee-name" label="이름">
            <Input id="employee-name" value={form.name} maxLength={100} onChange={(e) => set("name", e.target.value)} />
          </Field>
          <Field id="employee-email" label={isSystem ? "아이디 (변경 불가)" : "이메일"}>
            <Input
              id="employee-email"
              type={isSystem ? "text" : "email"}
              value={form.email}
              maxLength={255}
              disabled={isSystem}
              onChange={(e) => set("email", e.target.value)}
            />
          </Field>
          <Field id="employee-position" label="직급">
            <PositionCombobox
              id="employee-position"
              positions={positions}
              value={form.positionId ?? null}
              onChange={(id) => set("positionId", id)}
            />
          </Field>
          {hrOnly && (
            <Field id="employee-department" label="부서">
              <Input id="employee-department" value={topDepartment?.name ?? "최상위 부서"} disabled />
              <p className="text-xs text-muted-foreground">
                인사관리자는 회사 전체 소속으로 표시되어 있습니다. 팀 소속을 정하고 싶다면 팀장 권한을 부임하여 담당 부서를
                선택하세요.
              </p>
            </Field>
          )}
          {!teamLead && !hrOnly && (
            <Field id="employee-department" label="부서">
              <Select
                value={form.departmentIds[0] ? String(form.departmentIds[0]) : "none"}
                onValueChange={(v) => set("departmentIds", v === "none" ? [] : [Number(v)])}
              >
                <SelectTrigger id="employee-department">
                  {/* 선택값은 상위 부서부터 경로로: "개발 › 234" */}
                  <SelectValue placeholder="부서 선택">
                    {form.departmentIds[0] ? departmentPath(form.departmentIds[0]) : "미배정"}
                  </SelectValue>
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="none">미배정</SelectItem>
                  {departments.map((d) => (
                    <SelectTreeItem key={d.id} value={String(d.id)} depth={d.depth}>
                      {d.name}
                    </SelectTreeItem>
                  ))}
                </SelectContent>
              </Select>
            </Field>
          )}
          <Field id="employee-phone" label="전화번호">
            <PhoneInput
              id="employee-phone"
              value={form.phone ?? ""}
              placeholder="010-1234-5678"
              aria-invalid={!isValidPhone(form.phone)}
              onValueChange={(v) => set("phone", v)}
            />
            {!isValidPhone(form.phone) && <p className="text-sm text-destructive">{PHONE_MESSAGE}</p>}
          </Field>
          <Field id="employee-hire-date" label="입사일">
            <Input
              id="employee-hire-date"
              type="date"
              max={today}
              value={form.hireDate}
              onChange={(e) => set("hireDate", e.target.value)}
              aria-invalid={hireDateInFuture}
            />
            {hireDateInFuture && <p className="text-sm text-destructive">{HIRE_DATE_MESSAGE}</p>}
          </Field>
        </div>
        {!isEdit && (
          <p className="text-sm text-muted-foreground">
            저장하면 임시 비밀번호가 사용자 이메일로 발송됩니다. 사용자는 첫 로그인 때 비밀번호를 변경해야 합니다.
          </p>
        )}

        <div className="space-y-2">
          <Label>권한</Label>
          {isSystem ? (
            <p className="text-xs text-muted-foreground">관리 전용 계정의 권한(시스템 관리자)은 바꿀 수 없습니다.</p>
          ) : isSelf ? (
            <p className="text-xs text-muted-foreground">
              인사관리자 권한을 스스로 박탈할 순 없습니다. 인사관리자에 대한 권한 수정이 필요하다면 시스템관리자에게
              문의하세요.
            </p>
          ) : (
            <p className="text-xs text-muted-foreground">
              인사관리자와 팀장, 두 권한을 함께 가질 수 있습니다(고르지 않으면 사원입니다). 인사관리자만 고르면 최상위
              부서 소속이 되고, 인사관리자와 팀장을 함께 고르면 담당 부서 소속이 됩니다.
            </p>
          )}
          <div className="flex flex-wrap gap-2" role="group" aria-label="권한">
            {roleLocked ? (
              (employee?.roles ?? []).length > 0 ? (
                (employee?.roles ?? []).map((role) => (
                  <span key={role} className="rounded-full border border-primary bg-primary px-3 py-1 text-sm text-primary-foreground opacity-60">
                    {ROLE_LABEL[role]}
                  </span>
                ))
              ) : (
                <span className="rounded-full border px-3 py-1 text-sm opacity-60">{ROLE_LABEL.EMPLOYEE}</span>
              )
            ) : (
              GRANTABLE_ROLES.map((role) => (
                <button
                  key={role}
                  type="button"
                  role="checkbox"
                  aria-checked={form.roles.includes(role)}
                  disabled={selfLockedRole(role)}
                  title={selfLockedRole(role) ? "본인의 인사관리자 권한은 바꿀 수 없습니다." : undefined}
                  onClick={() => toggleRole(role)}
                  className={cn(
                    "rounded-full border px-3 py-1 text-sm transition-colors disabled:cursor-not-allowed disabled:opacity-60",
                    form.roles.includes(role)
                      ? "border-primary bg-primary text-primary-foreground"
                      : "border-input hover:bg-accent",
                  )}
                >
                  {ROLE_LABEL[role]}
                </button>
              ))
            )}
          </div>
        </div>

        {teamLead && (
          <div className="space-y-2">
            <Label>담당 부서</Label>
            <p className="text-xs text-muted-foreground">
              여러 부서를 한 번에 담당할 수 있고, 여러 부서를 담당하면 가장 상위 부서를 기본 소속으로 봅니다. 한 부서에는
              팀장을 한 명만 둘 수 있어, 팀장이 있는 부서를 고르면 저장할 때 교체를 확인합니다.
            </p>
            <div className="max-h-48 overflow-y-auto rounded-md border p-2" role="group" aria-label="담당 부서">
              {departments.map((d) => (
                <label
                  key={d.id}
                  className="flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm hover:bg-accent"
                  style={{ paddingLeft: `${d.depth * 16 + 4}px` }}
                >
                  <input
                    type="checkbox"
                    className="h-4 w-4"
                    checked={form.departmentIds.includes(d.id)}
                    onChange={() => toggleDepartment(d.id)}
                  />
                  {d.name}
                  {/* 지금 팀장 이름(저장된 값, 없으면 공석)을 부서 이름 바로 뒤에. 최상위 부서(회사)는 보이지 않는다.
                      다른 사람이 맡은 부서를 고르면 저장할 때 막힌다 */}
                  {d.depth > 0 && <span className="text-xs text-muted-foreground">{d.leadName ?? "공석"}</span>}
                </label>
              ))}
            </div>
          </div>
        )}

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button
            onClick={onSave}
            disabled={
              save.isPending || !form.name.trim() || !form.email.trim() || (teamLead && form.departmentIds.length === 0)
            }
          >
            저장
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** id 는 children 의 입력 칸(Select 면 SelectTrigger)에도 같이 붙인다. */
function Field({ id, label, children }: { id: string; label: string; children: React.ReactNode }) {
  return (
    <div className="space-y-2">
      <Label htmlFor={id}>{label}</Label>
      {children}
    </div>
  );
}
