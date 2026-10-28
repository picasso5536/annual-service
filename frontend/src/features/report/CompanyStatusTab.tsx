import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import {
  Bar,
  CartesianGrid,
  Cell,
  ComposedChart,
  LabelList,
  Line,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { CalendarCheck, FileClock, Search, TrendingUp, Users } from "lucide-react";
import { dashboardApi, type AdminDashboard, type ReportRange } from "@/api/dashboard";
import Kpi from "@/components/Kpi";
import QueryError from "@/components/QueryError";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import {
  SortableTableHead,
  Table,
  TableBody,
  TableCell,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { formatDays } from "@/lib/leaveFormat";
import { useTableSort } from "@/lib/useTableSort";
import { cn } from "@/lib/utils";

/** 종류 색이 없거나 겹칠 때 쓰는 색 */
const PALETTE = ["#20529c", "#95b7e9", "#38bdf8", "#4ade80", "#fb923c", "#f472b6", "#facc15", "#94a3b8"];

/** 그래프 숫자는 소수 첫째 자리까지(여러 날 휴가를 근무일로 나눠 1.333… 같은 몫이 생긴다) */
const days1 = (n: number) => Number(n.toFixed(1));

/**
 * 리포트 › 회사 현황(팀장은 "팀 현황": 맡은 팀(하위 포함)만, limited): 재직 인원·오늘 휴가·결재 대기·연차 사용률(지난달 대비),
 * 고른 기간의 월별 사용 추이(일수 막대 + 사용 인원 선)·휴가 유형별 비중·팀/부서별 사용 일수, 직원별 사용 표.
 * 숫자 카드와 직원별 표는 기간과 상관없이 직원마다 지금 연차 기간 기준이라 합계가 맞는다(2026-10-26 사용자 결정).
 */
export default function CompanyStatusTab({ limited = false, range }: { limited?: boolean; range?: ReportRange }) {
  const { data, isError, error, refetch } = useQuery({
    queryKey: ["dashboard", "admin", range?.from, range?.to],
    queryFn: () => dashboardApi.admin(range),
    // 기간을 바꾸는 동안 앞 그래프를 그대로 둔다(빈 그래프로 깜빡이지 않게)
    placeholderData: (prev) => prev,
  });
  if (isError) return <QueryError error={error} onRetry={() => void refetch()} />;
  const usable = (data?.totalGranted ?? 0) + (data?.totalAwarded ?? 0) + (data?.totalCarriedOver ?? 0);

  return (
    <div className="space-y-6">
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Kpi icon={Users} label="재직 인원" value={`${data?.totalEmployees ?? 0}명`}
          sub={limited ? "맡은 팀의 재직 직원" : "재직 중인 직원"}
          delta={data && { value: data.totalEmployees - data.employeesLastMonth }} />
        {/* 서버 값은 오늘에 걸린 승인 휴가 신청 건수(사람 수 아님: 한 사람이 오전·오후 반차를 따로 내면 2건). 비교는 지난달 같은 날 */}
        <Kpi icon={CalendarCheck} label="오늘 휴가(승인)" value={`${data?.onLeaveToday ?? 0}건`} sub="오늘 승인된 휴가 신청"
          delta={data && { value: data.onLeaveToday - data.onLeaveSameDayLastMonth }} />
        {/* 결재 대기는 지난 기록이 남지 않아 지난달 대비가 없다(2026-10-26 사용자 결정) */}
        <Kpi icon={FileClock} label={limited ? "결재 대기 (맡은 팀)" : "결재 대기 (전체)"} value={`${data?.pendingApprovals ?? 0}건`} sub="신청·취소 요청" />
        {/* 카드 네 개가 한 줄이라 설명은 짧게: 쓸 수 있던 연차 = 부여 + 포상 + carriedOver(당겨쓴 연차 차감, 0 이하) */}
        <Kpi icon={TrendingUp} label="연차 사용률" value={`${data?.usageRate ?? 0}%`} accent
          sub={`사용 ${formatDays(data?.totalUsed)}일 / ${formatDays(usable)}일`}
          delta={data && { value: data.usageRate - data.usageRateLastMonth, unit: "%p", digits: 1 }} />
      </div>
      <div className="grid grid-cols-1 gap-6 xl:grid-cols-5">
        <MonthlyTrend data={data} className="xl:col-span-3" />
        <div className="grid gap-6 xl:col-span-2">
          <LeaveTypeShare data={data} />
          <DepartmentBars data={data} />
        </div>
      </div>
      <EmployeeUsageTable />
    </div>
  );
}

/** 월별 그래프에 보여 줄 값: 사용 일수(막대) 또는 사용 인원(선) */
type TrendMetric = "days" | "people";

const TREND_METRICS: { value: TrendMetric; label: string; unit: string }[] = [
  { value: "days", label: "사용 일수", unit: "일" },
  { value: "people", label: "사용 인원", unit: "명" },
];

/**
 * 월별 휴가 사용 추이: 사용 일수(막대)와 사용 인원(선)을 단추로 바꿔 하나씩 본다. 기간이 해를 걸치면 달 이름에 연도를 붙인다.
 * 예전에는 두 값을 왼쪽·오른쪽 눈금으로 한 그래프에 겹쳐, 1명 점이 왼쪽 "5일" 줄에 걸려 보였다(2026-10-27 사용자 결정).
 */
function MonthlyTrend({ data, className }: { data?: AdminDashboard; className?: string }) {
  const [metric, setMetric] = useState<TrendMetric>("days");
  const unit = TREND_METRICS.find((m) => m.value === metric)!.unit;
  const months = data?.monthlyUsage ?? [];
  const multiYear = new Set(months.map((m) => m.year)).size > 1;
  const rows = months.map((m) => ({
    label: multiYear ? `${String(m.year).slice(2)}.${m.month}` : `${m.month}월`,
    days: days1(m.days),
    people: m.people,
  }));
  const valueLabel = (
    <LabelList dataKey={metric} position="top" fontSize={11} fontWeight={600}
      className="fill-primary" formatter={(v: number) => (v ? v : "")} />
  );
  return (
    <Card className={className}>
      <CardHeader className="flex flex-row flex-wrap items-center justify-between gap-2 space-y-0 pb-2">
        <CardTitle className="text-lg">월별 휴가 사용 추이</CardTitle>
        <div className="inline-flex rounded-md border p-0.5" role="group" aria-label="그래프 값">
          {TREND_METRICS.map((m) => (
            <button
              key={m.value}
              type="button"
              aria-pressed={metric === m.value}
              onClick={() => setMetric(m.value)}
              className={cn(
                "rounded px-3 py-1 text-xs font-medium transition-colors",
                metric === m.value ? "bg-primary text-primary-foreground" : "text-muted-foreground hover:bg-muted",
              )}
            >
              {m.label}
            </button>
          ))}
        </div>
      </CardHeader>
      <CardContent>
        <p className="text-xs text-muted-foreground">
          {metric === "days" ? "사용 일수 (일)" : "사용 인원 (명, 그 달에 하루라도 쉰 사람)"}
        </p>
        <div className="h-72">
          <ResponsiveContainer width="100%" height="100%">
            <ComposedChart data={rows} margin={{ top: 20, right: 8, left: -12, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" vertical={false} />
              <XAxis dataKey="label" fontSize={12} tickLine={false} />
              <YAxis fontSize={12} tickLine={false} axisLine={false} allowDecimals={false} />
              <Tooltip formatter={(v) => [`${v}${unit}`, metric === "days" ? "사용 일수" : "사용 인원"]} />
              {metric === "days" ? (
                <Bar dataKey="days" fill="hsl(var(--primary))" fillOpacity={0.3} radius={[4, 4, 0, 0]} maxBarSize={36}>
                  {valueLabel}
                </Bar>
              ) : (
                <Line dataKey="people" type="linear" stroke="hsl(var(--primary))" strokeWidth={2}
                  dot={{ r: 4, fill: "hsl(var(--background))", strokeWidth: 2 }}>
                  {valueLabel}
                </Line>
              )}
            </ComposedChart>
          </ResponsiveContainer>
        </div>
      </CardContent>
    </Card>
  );
}

/** 휴가 유형별 비중: 도넛(가운데 총 사용일수)과 종류마다 일수·비율. 색은 휴가 종류 색(겹치면 다른 색) */
function LeaveTypeShare({ data }: { data?: AdminDashboard }) {
  const types = data?.leaveTypeUsage ?? [];
  const total = types.reduce((s, t) => s + t.days, 0);
  const used = new Set<string>();
  const slices = types.map((t, i) => {
    let color = t.colorHex?.toLowerCase() ?? "";
    if (!color || used.has(color)) color = PALETTE.find((c) => !used.has(c)) ?? PALETTE[i % PALETTE.length];
    used.add(color);
    return { ...t, days: days1(t.days), color };
  });
  return (
    <Card>
      <CardHeader className="pb-2">
        <CardTitle className="text-lg">휴가 유형별 비중</CardTitle>
      </CardHeader>
      <CardContent>
        {slices.length === 0 ? (
          <p className="py-10 text-center text-sm text-muted-foreground">이 기간에 쓴 휴가가 없습니다.</p>
        ) : (
          <div className="flex flex-col items-center gap-4 sm:flex-row">
            <div className="relative h-36 w-36 shrink-0">
              <ResponsiveContainer width="100%" height="100%">
                <PieChart>
                  <Pie data={slices} dataKey="days" nameKey="name" innerRadius="62%" outerRadius="100%"
                    startAngle={90} endAngle={-270} stroke="hsl(var(--background))" strokeWidth={2}>
                    {slices.map((s) => (
                      <Cell key={s.name} fill={s.color} />
                    ))}
                  </Pie>
                  <Tooltip formatter={(v, name) => [`${v}일`, name]} />
                </PieChart>
              </ResponsiveContainer>
              <div className="pointer-events-none absolute inset-0 flex flex-col items-center justify-center">
                <span className="text-xs text-muted-foreground">총 사용일수</span>
                <span className="text-lg font-bold">{days1(total)}일</span>
              </div>
            </div>
            <ul className="w-full min-w-0 space-y-1.5 text-sm">
              {slices.map((s) => (
                <li key={s.name} className="grid grid-cols-[1fr_auto_auto] items-center gap-3">
                  <span className="flex min-w-0 items-center gap-2">
                    <span className="h-2.5 w-2.5 shrink-0 rounded-full" style={{ backgroundColor: s.color }} />
                    <span className="truncate">{s.name}</span>
                  </span>
                  <span className="tabular-nums">{s.days}일</span>
                  <span className="w-12 text-right tabular-nums text-muted-foreground">
                    {total > 0 ? ((s.days / total) * 100).toFixed(1) : "0.0"}%
                  </span>
                </li>
              ))}
            </ul>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

/** 팀/부서별 사용 일수: 많이 쓴 부서부터 7개, 가로 막대(가장 많은 부서가 가득) */
function DepartmentBars({ data }: { data?: AdminDashboard }) {
  const departments = (data?.departmentUsage ?? []).slice(0, 7);
  const max = Math.max(...departments.map((d) => d.days), 0);
  return (
    <Card>
      <CardHeader className="pb-2">
        <CardTitle className="text-lg">팀/부서별 사용 일수</CardTitle>
      </CardHeader>
      <CardContent>
        {departments.length === 0 ? (
          <p className="py-6 text-center text-sm text-muted-foreground">이 기간에 쓴 휴가가 없습니다.</p>
        ) : (
          <ul className="space-y-2 text-sm">
            {departments.map((d, i) => (
              <li key={d.departmentName} className="grid grid-cols-[6rem_1fr_3rem] items-center gap-3">
                <span className="truncate text-right text-muted-foreground" title={d.departmentName}>
                  {d.departmentName}
                </span>
                <div className="h-3 overflow-hidden rounded-full bg-muted">
                  <div
                    className="h-full rounded-full bg-primary"
                    style={{ width: `${max > 0 ? (d.days / max) * 100 : 0}%`, opacity: Math.max(1 - i * 0.15, 0.35) }}
                  />
                </div>
                <span className="tabular-nums text-muted-foreground">{days1(d.days)}일</span>
              </li>
            ))}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}

/** 직원별 사용: 이름·부서로 찾고, 열 제목으로 정렬(기본은 부서 → 이름 순) */
function EmployeeUsageTable() {
  const { data: rows = [], isLoading, isError, error, refetch } = useQuery({
    queryKey: ["dashboard", "admin", "employees"],
    queryFn: dashboardApi.employeeUsage,
  });
  const [keyword, setKeyword] = useState("");
  const visible = useMemo(() => {
    const words = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean);
    if (words.length === 0) return rows;
    return rows.filter((r) => words.every((w) => `${r.name} ${r.departmentName ?? ""}`.toLowerCase().includes(w)));
  }, [rows, keyword]);
  const { sorted, sort, toggle } = useTableSort(visible, {
    name: (r) => r.name,
    department: (r) => r.departmentName,
    period: (r) => r.periodStart,
    // 포상을 더하고 당겨쓴 연차를 뺀 이번 기간에 쓸 수 있던 연차로 정렬
    granted: (r) => r.granted + r.awarded + r.carriedOver,
    used: (r) => r.used,
    remaining: (r) => r.remaining,
    rate: (r) => r.usageRate,
  });

  return (
    <Card>
      <CardHeader className="flex flex-row flex-wrap items-center justify-between gap-3 space-y-0 pb-2">
        <div>
          <CardTitle className="text-lg">직원별 사용 현황</CardTitle>
          <p className="text-sm text-muted-foreground">재직 중인 직원마다 지금 연차 기간 기준입니다.</p>
        </div>
        <div className="relative w-64">
          <Search className="pointer-events-none absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
          <Input
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            placeholder="이름, 부서로 찾기"
            aria-label="직원별 사용에서 이름 · 부서로 찾기"
            className="pl-8"
          />
        </div>
      </CardHeader>
      <CardContent className="p-0">
        {isError ? (
          <div className="p-4">
            <QueryError error={error} onRetry={() => void refetch()} />
          </div>
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortKey="name" sort={sort} onSort={toggle}>이름</SortableTableHead>
                <SortableTableHead sortKey="department" sort={sort} onSort={toggle}>부서</SortableTableHead>
                <SortableTableHead sortKey="period" sort={sort} onSort={toggle}>연차 기간</SortableTableHead>
                <SortableTableHead sortKey="granted" sort={sort} onSort={toggle}>부여</SortableTableHead>
                <SortableTableHead sortKey="used" sort={sort} onSort={toggle}>사용</SortableTableHead>
                <SortableTableHead sortKey="remaining" sort={sort} onSort={toggle}>남은 연차</SortableTableHead>
                <SortableTableHead sortKey="rate" sort={sort} onSort={toggle}>사용률</SortableTableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {sorted.length === 0 ? (
                <TableRow>
                  <TableCell colSpan={7} className="py-8 text-center text-muted-foreground">
                    {isLoading ? "불러오는 중…" : keyword.trim() ? "맞는 직원이 없습니다." : "직원이 없습니다."}
                  </TableCell>
                </TableRow>
              ) : (
                sorted.map((r) => (
                  <TableRow key={r.employeeId}>
                    <TableCell className="font-medium">{r.name}</TableCell>
                    <TableCell className="text-muted-foreground">{r.departmentName ?? "-"}</TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {r.periodStart} ~ {r.periodEnd}
                    </TableCell>
                    <TableCell className="whitespace-nowrap">
                      {formatDays(r.granted)}일
                      {r.awarded !== 0 && (
                        <span className="text-muted-foreground"> + 포상 {formatDays(r.awarded)}일</span>
                      )}
                      {r.carriedOver < 0 && (
                        <span className="text-muted-foreground"> − 당겨쓴 연차 {formatDays(-r.carriedOver)}일</span>
                      )}
                    </TableCell>
                    <TableCell>{formatDays(r.used)}일</TableCell>
                    {/* 사용률은 100%에서 멈추므로, 이번 기간에 당겨쓴 직원은 음수 잔여를 빨간색으로 드러낸다 */}
                    <TableCell className={cn("font-medium", r.remaining < 0 && "text-destructive")}>
                      {formatDays(r.remaining)}일
                    </TableCell>
                    <TableCell>
                      <div className="flex items-center gap-2">
                        <div className="h-1.5 w-16 overflow-hidden rounded-full bg-muted">
                          <div className="h-full bg-primary" style={{ width: `${Math.min(r.usageRate, 100)}%` }} />
                        </div>
                        <span className="tabular-nums">{r.usageRate}%</span>
                      </div>
                    </TableCell>
                  </TableRow>
                ))
              )}
            </TableBody>
          </Table>
        )}
      </CardContent>
    </Card>
  );
}
