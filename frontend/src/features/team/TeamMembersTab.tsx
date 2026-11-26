import { useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Search } from "lucide-react";
import { teamApi, type TeamColleague, type TeamMember } from "@/api/team";
import type { DayLeaveDto } from "@/api/calendar";
import QueryError from "@/components/QueryError";
import DepartmentFilter from "@/components/DepartmentFilter";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Card, CardContent } from "@/components/ui/card";
import {
  PagedTableBox,
  SortableTableHead,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { formatDays } from "@/lib/leaveFormat";
import { HALF_DAY_LABEL } from "@/types";
import { useTableSort } from "@/lib/useTableSort";
import { useClientPaging } from "@/lib/useClientPaging";
import PageButtons from "@/components/PageButtons";

const WEEKDAY = ["일", "월", "화", "수", "목", "금", "토"];

/** "5/4(화)" */
function shortDate(iso: string): string {
  const d = new Date(`${iso}T00:00:00`);
  return `${d.getMonth() + 1}/${d.getDate()}(${WEEKDAY[d.getDay()]})`;
}

function period(l: DayLeaveDto): string {
  return l.startDate === l.endDate ? shortDate(l.startDate) : `${shortDate(l.startDate)} ~ ${shortDate(l.endDate)}`;
}

/** 휴가 한 건: 종류(가린 종류는 "휴가")·단위, 결재 대기·취소대기면 표시 */
function LeaveChip({ leave, withDate }: { leave: DayLeaveDto; withDate?: boolean }) {
  const amount =
    leave.portion === "HOURLY" && leave.hours != null
      ? ` ${leave.hours}시간${leave.timeRange ? ` ${leave.timeRange}` : ""}`
      : leave.halfDayPart
        ? ` ${HALF_DAY_LABEL[leave.halfDayPart]} 반차`
        : "";
  return (
    <span className="inline-flex items-center gap-1.5 whitespace-nowrap rounded-md border px-2 py-0.5 text-xs">
      <span className="inline-block h-2 w-2 rounded-full" style={{ backgroundColor: leave.leaveTypeColor }} />
      {withDate && <span className="text-muted-foreground">{period(leave)}</span>}
      {leave.leaveTypeName}
      {amount}
      {leave.status === "PENDING" && <Badge variant="warning">대기</Badge>}
      {leave.status === "CANCEL_REQUESTED" && <Badge variant="warning">취소대기</Badge>}
    </span>
  );
}

function LeaveList({ leaves, withDate }: { leaves: DayLeaveDto[]; withDate?: boolean }) {
  if (leaves.length === 0) return <span className="text-muted-foreground">-</span>;
  // 휴대폰 폭에서는 칩을 줄바꿈 없이 한 줄로 두고 표를 좌우로 밀어 본다(행은 한 줄 높이). PC 는 그대로
  return (
    <div className="flex flex-wrap gap-1 max-sm:flex-nowrap">
      {leaves.map((l) => (
        <LeaveChip key={l.id} leave={l} withDate={withDate} />
      ))}
    </div>
  );
}

/** 팀장 화면의 팀원(TeamMember)과 사원 화면의 동료(TeamColleague)를 한 표로: 동료에는 부서 ID·잔여·결재 대기가 없다 */
type Row = TeamColleague &
  Partial<Pick<TeamMember, "departmentId" | "departmentIds" | "teamIds" | "remainingDays" | "pendingCount">>;

/**
 * 팀원 현황: 맡은 부서(하위 포함) 팀원의 남은 연차, 오늘·이번 주(월~일) 휴가, 결재 대기 수.
 * 오늘에 걸친 휴가는 "오늘" 칸에만 보인다(이번 주 칸에서는 뺀다).
 * 동료에게 종류를 숨기는 휴가는 캘린더와 같은 기준으로 "휴가"로만 보인다.
 * colleagues: 사원 화면. 같은 부서 동료의 이름·부서·직위, 오늘·이번 주만(잔여·결재 대기·부서 필터 없음, 2026-10-21).
 */
export default function TeamMembersTab({ colleagues = false }: { colleagues?: boolean }) {
  const { data = [], isLoading, error, refetch } = useQuery<Row[]>({
    queryKey: ["team", colleagues ? "colleagues" : "members"],
    queryFn: colleagues ? teamApi.colleagues : teamApi.members,
  });
  // 이름·부서·직위 검색과 부서 필터(사용자 관리와 같은 모양). 상위 팀장이 하위 팀을 나눠 볼 수 있게(2026-10-21 사용자 요청).
  // 목록은 이미 다 받아 두었으니 화면에서 거른다. 부서 필터에는 팀원이 있는 부서(와 그 위 부서)만 보인다
  const [keyword, setKeyword] = useState("");
  const [search, setSearch] = useState("");
  const [departmentIds, setDepartmentIds] = useState<Set<number>>(new Set());
  // 여러 팀을 맡은 팀장은 팀마다 따로 본다(2026-10-23 사용자 결정). 팀은 팀원 목록의 teamIds(서버가 팀원 현황 범위로 정한
  // 맡은 부서)에서만 고르고, 자동 승인 설정 목록은 이름·순서에만 쓴다. 설정 목록에는 인사관리자에게 팀장 공석인 최상위 부서가
  // 더해지는데, 그 부서는 팀원 현황 범위가 아니라 버튼으로 두면 빈 목록이 보였다
  const { data: settings } = useQuery({
    queryKey: ["team", "settings"],
    queryFn: teamApi.settings,
    enabled: !colleagues,
  });
  const teams = useMemo(() => {
    const memberTeamIds = new Set(data.flatMap((m) => m.teamIds ?? []));
    return (settings?.departments ?? []).filter((t) => memberTeamIds.has(t.departmentId));
  }, [settings, data]);
  const [teamId, setTeamId] = useState<number | null>(null);
  // "전체"와 결과가 같은 팀(다른 맡은 팀을 모두 품는 상위 팀, 관리 계정의 최상위 부서)은 버튼을 두지 않는다(2026-10-26 사용자 요청)
  const chipTeams = useMemo(
    () => teams.filter((t) => !data.every((m) => (m.teamIds ?? []).includes(t.departmentId))),
    [teams, data],
  );
  const shownTeamId = chipTeams.some((t) => t.departmentId === teamId) ? teamId : null;
  const memberDepartments = useMemo(
    () => new Set(data.flatMap((m) => m.departmentIds ?? (m.departmentId != null ? [m.departmentId] : []))),
    [data],
  );
  const filtered = useMemo(() => {
    const words = search.toLowerCase().split(/\s+/).filter(Boolean);
    return data.filter((m) => {
      if (shownTeamId != null && !(m.teamIds ?? []).includes(shownTeamId)) return false;
      const mine = m.departmentIds ?? (m.departmentId != null ? [m.departmentId] : []);
      if (departmentIds.size > 0 && !mine.some((id) => departmentIds.has(id))) return false;
      const text = `${m.name} ${m.departmentName ?? ""} ${m.position ?? ""}`.toLowerCase();
      return words.every((w) => text.includes(w));
    });
  }, [data, search, departmentIds, shownTeamId]);
  const filtering = search !== "" || departmentIds.size > 0 || shownTeamId != null;
  const { sorted, sort, toggle } = useTableSort(filtered, {
    name: (m) => m.name,
    department: (m) => m.departmentName,
    remaining: (m) => m.remainingDays,
    pending: (m) => m.pendingCount,
  });
  // 15명씩 페이지(이벤트 로그와 같은 모양, 2026-11-10). 검색·필터·정렬을 바꾸면 첫 페이지로
  const { pageRows, page: currentPage, totalPages, setPage } = useClientPaging(sorted, [
    search,
    departmentIds,
    shownTeamId,
    sort,
  ]);

  if (error && data.length === 0) return <QueryError error={error} onRetry={() => void refetch()} />;

  const onLeaveToday = filtered.filter((m) => m.today.length > 0).length;
  const pending = filtered.reduce((n, m) => n + (m.pendingCount ?? 0), 0);
  const columns = colleagues ? 5 : 7;

  return (
    <div className="space-y-3">
      {teams.length > 1 && chipTeams.length > 0 && (
        <div className="flex flex-wrap gap-2" role="radiogroup" aria-label="팀">
          {[{ departmentId: null as number | null, departmentName: "전체" }, ...chipTeams].map((t) => (
            <button
              key={t.departmentId ?? "all"}
              type="button"
              role="radio"
              aria-checked={shownTeamId === t.departmentId}
              onClick={() => setTeamId(t.departmentId)}
              className={
                "rounded-full border px-3 py-1 text-sm transition-colors " +
                (shownTeamId === t.departmentId
                  ? "border-primary bg-primary text-primary-foreground"
                  : "border-input hover:bg-accent")
              }
            >
              {t.departmentName}
            </button>
          ))}
        </div>
      )}
      <form
        className="flex flex-wrap gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          setSearch(keyword.trim());
        }}
      >
        <div className="relative min-w-[200px] max-w-sm flex-1">
          <Search className="absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            className="pl-9"
            aria-label="이름·부서·직위 검색"
            placeholder="이름·부서·직위 검색"
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
          />
        </div>
        <Button type="submit" variant="secondary">
          검색
        </Button>
        {/* 동료는 한 부서뿐이라 부서 필터가 필요 없다 */}
        {!colleagues && (
          <DepartmentFilter selected={departmentIds} onChange={setDepartmentIds} only={memberDepartments} />
        )}
      </form>
      {data.length > 0 && (
        <p className="text-sm text-muted-foreground">
          {filtering ? `${data.length}명 중 ${filtered.length}명` : `팀원 ${data.length}명`} · 오늘 휴가 {onLeaveToday}명
          {!colleagues && ` · 결재 대기 ${pending}건`}
        </p>
      )}
      <Card>
        <CardContent className="p-0">
          <PagedTableBox paged={totalPages > 1}>
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="name" sort={sort} onSort={toggle}>이름</SortableTableHead>
                <SortableTableHead sortKey="department" sort={sort} onSort={toggle}>부서</SortableTableHead>
                <TableHead>직위</TableHead>
                {!colleagues && (
                  <SortableTableHead sortKey="remaining" sort={sort} onSort={toggle}>잔여 연차</SortableTableHead>
                )}
                <TableHead>오늘</TableHead>
                <TableHead>이번 주</TableHead>
                {!colleagues && (
                  <SortableTableHead sortKey="pending" sort={sort} onSort={toggle}>결재 대기</SortableTableHead>
                )}
              </TableRow>
            </TableHeader>
            <TableBody>
              {isLoading ? (
                <TableRow>
                  <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                    불러오는 중…
                  </TableCell>
                </TableRow>
              ) : data.length === 0 ? (
                <TableRow>
                  <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                    {colleagues
                      ? "같은 부서 동료가 없습니다. 소속 부서가 있어야 동료가 보입니다."
                      : "맡은 부서의 팀원이 없습니다. 부서장으로 지정된 부서가 있어야 팀원이 보입니다."}
                  </TableCell>
                </TableRow>
              ) : filtered.length === 0 ? (
                <TableRow>
                  <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
                    검색어·부서에 맞는 팀원이 없습니다.
                  </TableCell>
                </TableRow>
              ) : (
                pageRows.map((m) => (
                  <TableRow key={m.id}>
                    <TableCell className="whitespace-nowrap font-medium">{m.name}</TableCell>
                    <TableCell className="whitespace-nowrap">{m.departmentName ?? "-"}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">{m.position || "-"}</TableCell>
                    {!colleagues && (
                      <TableCell className="whitespace-nowrap">{formatDays(m.remainingDays ?? 0)}일</TableCell>
                    )}
                    {/* 오늘 휴가에도 날짜를 붙이고, 이번 주에서는 뺀다(같은 휴가가 두 칸에 겹쳐 보이지 않게, 2026-10-22 사용자 요청) */}
                    <TableCell>
                      <LeaveList leaves={m.today} withDate />
                    </TableCell>
                    <TableCell>
                      <LeaveList leaves={m.thisWeek.filter((l) => !m.today.some((t) => t.id === l.id))} withDate />
                    </TableCell>
                    {!colleagues && (
                      <TableCell className="whitespace-nowrap">
                        {m.pendingCount ? (
                          <Link to="/approvals" className="font-medium text-amber-600 hover:underline">
                            {m.pendingCount}건
                          </Link>
                        ) : (
                          <span className="text-muted-foreground">0건</span>
                        )}
                      </TableCell>
                    )}
                  </TableRow>
                ))
              )}
            </TableBody>
          </Table>
          </PagedTableBox>
        </CardContent>
      </Card>

      <PageButtons page={currentPage} totalPages={totalPages} onChange={setPage} />
    </div>
  );
}
