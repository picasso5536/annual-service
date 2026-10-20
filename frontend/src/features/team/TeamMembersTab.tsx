import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { teamApi } from "@/api/team";
import type { DayLeaveDto } from "@/api/calendar";
import QueryError from "@/components/QueryError";
import { Badge } from "@/components/ui/badge";
import { Card, CardContent } from "@/components/ui/card";
import {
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
      ? ` ${leave.hours}시간`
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
  return (
    <div className="flex flex-wrap gap-1">
      {leaves.map((l) => (
        <LeaveChip key={l.id} leave={l} withDate={withDate} />
      ))}
    </div>
  );
}

/**
 * 팀원 현황: 맡은 부서(하위 포함) 팀원의 남은 연차, 오늘·이번 주(월~일) 휴가, 결재 대기 수.
 * 동료에게 종류를 숨기는 휴가는 캘린더와 같은 기준으로 "휴가"로만 보인다.
 */
export default function TeamMembersTab() {
  const { data = [], isLoading, error, refetch } = useQuery({ queryKey: ["team", "members"], queryFn: teamApi.members });
  const { sorted, sort, toggle } = useTableSort(data, {
    name: (m) => m.name,
    department: (m) => m.departmentName,
    remaining: (m) => m.remainingDays,
    pending: (m) => m.pendingCount,
  });

  if (error && data.length === 0) return <QueryError error={error} onRetry={() => void refetch()} />;

  const onLeaveToday = data.filter((m) => m.today.length > 0).length;
  const pending = data.reduce((n, m) => n + m.pendingCount, 0);

  return (
    <div className="space-y-3">
      {data.length > 0 && (
        <p className="text-sm text-muted-foreground">
          팀원 {data.length}명 · 오늘 휴가 {onLeaveToday}명 · 결재 대기 {pending}건
        </p>
      )}
      <Card>
        <CardContent className="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="name" sort={sort} onSort={toggle}>이름</SortableTableHead>
                <SortableTableHead sortKey="department" sort={sort} onSort={toggle}>부서</SortableTableHead>
                <TableHead>직위</TableHead>
                <SortableTableHead sortKey="remaining" sort={sort} onSort={toggle}>잔여 연차</SortableTableHead>
                <TableHead>오늘</TableHead>
                <TableHead>이번 주</TableHead>
                <SortableTableHead sortKey="pending" sort={sort} onSort={toggle}>결재 대기</SortableTableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {isLoading ? (
                <TableRow>
                  <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                    불러오는 중…
                  </TableCell>
                </TableRow>
              ) : data.length === 0 ? (
                <TableRow>
                  <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                    맡은 부서의 팀원이 없습니다. 부서장으로 지정된 부서가 있어야 팀원이 보입니다.
                  </TableCell>
                </TableRow>
              ) : (
                sorted.map((m) => (
                  <TableRow key={m.id}>
                    <TableCell className="whitespace-nowrap font-medium">{m.name}</TableCell>
                    <TableCell className="whitespace-nowrap">{m.departmentName ?? "-"}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">{m.position || "-"}</TableCell>
                    <TableCell className="whitespace-nowrap">{formatDays(m.remainingDays)}일</TableCell>
                    <TableCell>
                      <LeaveList leaves={m.today} />
                    </TableCell>
                    <TableCell>
                      <LeaveList leaves={m.thisWeek} withDate />
                    </TableCell>
                    <TableCell className="whitespace-nowrap">
                      {m.pendingCount > 0 ? (
                        <Link to="/approvals" className="font-medium text-amber-600 hover:underline">
                          {m.pendingCount}건
                        </Link>
                      ) : (
                        <span className="text-muted-foreground">0건</span>
                      )}
                    </TableCell>
                  </TableRow>
                ))
              )}
            </TableBody>
          </Table>
        </CardContent>
      </Card>
    </div>
  );
}
