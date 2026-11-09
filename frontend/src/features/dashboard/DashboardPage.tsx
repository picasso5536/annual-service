import { useState } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { todayString } from "@/lib/dateFormat";
import QueryError from "@/components/QueryError";
import Kpi from "@/components/Kpi";
import { Cell, Pie, PieChart, ResponsiveContainer } from "recharts";
import {
  ArrowRight,
  CalendarCheck2,
  CalendarClock,
  CalendarDays,
  ChevronRight,
  Clock,
  Inbox,
  Plus,
  Sun,
  Users,
  type LucideIcon,
} from "lucide-react";
import { dashboardApi, type TeamLeave } from "@/api/dashboard";
import { leaveApi } from "@/api/leave";
import { holidayApi, type Holiday } from "@/api/holidays";
import { useAuthStore } from "@/store/auth";
import { cn } from "@/lib/utils";
import { formatDays, formatGrantSummary, formatLeaveAmount } from "@/lib/leaveFormat";
import { HALF_DAY_LABEL, LEAVE_STATUS_LABEL, type LeaveRequest, type LeaveRequestStatus } from "@/types";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { TABLE_HEADER_ROW } from "@/components/ui/table";
import { LeaveRequestDialog } from "@/features/leave/MyLeavesPage";

const WEEKDAYS = ["일", "월", "화", "수", "목", "금", "토"];
const DAY_MS = 24 * 60 * 60 * 1000;

/** "2026-10-08" → 자정 기준 Date */
function parseIso(iso: string): Date {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(y, m - 1, d);
}

/** 오늘부터 그 날까지 남은 날 수(오늘 0, 내일 1) */
function daysFromToday(iso: string): number {
  return Math.round((parseIso(iso).getTime() - parseIso(todayString()).getTime()) / DAY_MS);
}

/** "2026-10-08" → "2026.10.08" */
const dotted = (iso: string) => iso.replace(/-/g, ".");

/** "2026-10-08" → "10월 8일" */
function monthDay(iso: string): string {
  const d = parseIso(iso);
  return `${d.getMonth() + 1}월 ${d.getDate()}일`;
}

function period(start: string, end: string): string {
  return start === end ? dotted(start) : `${dotted(start)} – ${dotted(end)}`;
}

export default function DashboardPage() {
  const [applying, setApplying] = useState(false);
  const now = new Date();

  return (
    <div className="space-y-6">
      {/* 머리말은 오늘 날짜와 휴가 신청 버튼만 */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h1 className="text-xl font-bold sm:text-2xl">
          {now.getFullYear()}년 {now.getMonth() + 1}월 {now.getDate()}일 {WEEKDAYS[now.getDay()]}요일
        </h1>
        <Button size="lg" onClick={() => setApplying(true)}>
          <Plus className="h-4 w-4" /> 휴가 신청
        </Button>
      </div>

      {/* 관리 전용 계정도 테스트용으로 휴가를 쓸 수 있어 개인 연차·휴가 카드를 보여 준다. 회사 현황은 리포트 › 회사 현황 */}
      <PersonalSection />

      {applying && (
        <LeaveRequestDialog
          onClose={() => setApplying(false)}
          // 다시 불러오기와 경고(신청 완료 알림의 설명)는 신청 폼이 맡는다
          onSaved={() => setApplying(false)}
        />
      )}
    </div>
  );
}

function PersonalSection() {
  const { data, isError, error, refetch } = useQuery({ queryKey: ["dashboard", "me"], queryFn: dashboardApi.personal });
  const b = data?.balance;
  const nextStart = b?.periodEnd
    ? (() => {
        const d = parseIso(b.periodEnd);
        d.setDate(d.getDate() + 1);
        return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
      })()
    : null;
  const dDay = nextStart ? daysFromToday(nextStart) : null;
  const pending = data?.pendingCount ?? 0;
  const team = data?.teamOnLeaveToday ?? 0;
  // 이번 기간에 쓸 수 있는 연차: 부여 + 포상 + carriedOver(지난 기간에 당겨쓴 연차가 있으면 음수라 그만큼 줄어든다, 양수 이월은 없음)
  const granted = (b?.granted ?? 0) + (b?.awarded ?? 0) + (b?.carriedOver ?? 0);
  const borrowed = Math.max(-(b?.carriedOver ?? 0), 0);

  // 실패하면 잔여 0일·대기 0건이 정상 값처럼 보이고 팀 일정이 계속 "불러오는 중…"이라, 따로 불러오는 카드만 두고 오류를 알린다
  if (isError) {
    return (
      <div className="space-y-6">
        <QueryError error={error} onRetry={() => void refetch()} />
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
          <RecentRequests />
          <UpcomingHolidays />
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        {/* 카드를 누르면 그 내용을 자세히 보는 화면으로 */}
        <Kpi icon={CalendarCheck2} label="잔여 연차" value={`${formatDays(b?.remaining)}일`} accent to="/my-leaves"
          sub={formatGrantSummary({ granted: b?.granted ?? 0, awarded: b?.awarded ?? 0, carriedOver: b?.carriedOver ?? 0 })} />
        {/* 결재 대기 = 내 신청 중 승인 대기 건수라 누구든 내 휴가로(팀장도 결재함이 아니라). 왼쪽 메뉴 아래 카드와 같다 */}
        <Kpi icon={Inbox} label="결재 대기" value={`${pending}건`} to="/my-leaves"
          sub={pending > 0 ? <><span className="mr-1.5 inline-block h-2 w-2 rounded-full bg-amber-500" />내 새 신청 승인 대기</> : "대기 중인 새 신청이 없어요"} />
        <Kpi icon={CalendarClock} label="기산일 D-DAY" valueClassName="text-primary"
          to={nextStart ? `/calendar?date=${nextStart}` : "/calendar"}
          value={dDayLabel(dDay)}
          sub={nextStart ? `다음 기산일 ${monthDay(nextStart)}` : "연차 기간 정보 없음"} />
        <Kpi icon={Users} label="오늘 팀 부재" value={`${team}명`} to="/calendar?view=department"
          sub={team === 0 ? "오늘은 모두 함께해요" : `팀원 ${team}명이 휴가 중이에요`} />
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-5">
        <RecentRequests className="lg:col-span-3" />
        <UsageDonut className="lg:col-span-2" used={b?.used ?? 0} remaining={b?.remaining ?? 0}
          expired={b?.expired ?? 0} granted={granted} borrowed={borrowed} periodEnd={b?.periodEnd} />
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-5">
        <UpcomingHolidays className="lg:col-span-3" />
        <TeamSchedule className="lg:col-span-2" leaves={data?.teamLeaves ?? []} loaded={!!data} />
      </div>
    </div>
  );
}

/** 비어 있을 때 문구: 불러오는 중이면 그 안내, 아니면 "없음" 문구 */
function emptyText(loading: boolean, empty: string): string {
  return loading ? "불러오는 중…" : empty;
}

/** 기산일까지 남은 날: 모르면 "-", 당일·지난 날이면 "D-DAY" */
function dDayLabel(dDay: number | null): string {
  if (dDay == null) return "-";
  return dDay <= 0 ? "D-DAY" : `D-${dDay}`;
}

const STATUS_PILL: Record<LeaveRequestStatus, string> = {
  APPROVED: "bg-emerald-100 text-emerald-700",
  PENDING: "bg-amber-100 text-amber-700",
  CANCEL_REQUESTED: "bg-amber-100 text-amber-700",
  REJECTED: "bg-red-100 text-red-700",
  CANCELLED: "bg-muted text-muted-foreground",
};

/** 표의 짧은 상태 이름(그림처럼 "대기") */
const STATUS_SHORT: Partial<Record<LeaveRequestStatus, string>> = { PENDING: "대기" };

type RecentTab = "ALL" | "PENDING" | "APPROVED";
// "결재 대기"는 위 결재 대기 KPI 와 같은 기준(새 신청만). 취소 요청 중인 건은 "전체"에서 "취소대기"로 보인다
const RECENT_TABS: { key: RecentTab; label: string }[] = [
  { key: "ALL", label: "전체" },
  { key: "PENDING", label: "결재 대기" },
  { key: "APPROVED", label: "승인" },
];

function leaveIcon(r: LeaveRequest): LucideIcon {
  if (r.portion === "HOURLY") return Clock;
  if (r.portion === "HALF" || r.halfDayPart) return Sun;
  return CalendarDays;
}

/** 최근 휴가 신청 표의 줄 수. 신청이 적어도 이만큼 자리를 잡아 탭·건수에 따라 카드 높이가 바뀌지 않게 한다 */
const RECENT_ROWS = 5;
/** 최근 휴가 신청 표에 보이는 사유 글자 수. 넘으면 뒤를 "…"로 */
const REASON_MAX = 20;

function shortReason(reason: string | null | undefined): string {
  if (!reason) return "사유 없음";
  return reason.length > REASON_MAX ? `${reason.slice(0, REASON_MAX)}…` : reason;
}

function RecentRequests({ className }: { className?: string }) {
  const [tab, setTab] = useState<RecentTab>("ALL");
  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ["myRequests"],
    queryFn: () => leaveApi.myRequests(),
  });
  const rows = [...(data?.content ?? [])]
    .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
    .filter((r) => tab === "ALL" || r.status === tab)
    .slice(0, RECENT_ROWS);

  return (
    <Card className={className}>
      <CardHeader className="flex flex-row items-center justify-between space-y-0 pb-2">
        <CardTitle className="text-lg">최근 휴가 신청</CardTitle>
        <Link to="/my-leaves" className="flex items-center gap-1 text-sm font-medium text-primary hover:underline">
          전체 보기 <ArrowRight className="h-4 w-4" />
        </Link>
      </CardHeader>
      <CardContent className="space-y-3">
        <div role="tablist" aria-label="신청 상태" className="flex gap-1 border-b">
          {RECENT_TABS.map((t) => (
            <button key={t.key} type="button" role="tab" aria-selected={tab === t.key} onClick={() => setTab(t.key)}
              className={cn("-mb-px border-b-2 px-4 py-2 text-sm transition-colors",
                tab === t.key ? "border-primary font-semibold text-primary" : "border-transparent text-muted-foreground hover:text-foreground")}>
              {t.label}
            </button>
          ))}
        </div>
        <div className="relative overflow-x-auto">
          {/* 열 너비를 고정한다: 내용에 맞춰 정하면 탭(전체·결재 대기·승인)을 바꿀 때마다 칸이 움직였다(2026-10-21 사용자 요청).
              기간은 "2026.10.15 – 2026.10.19", 사용 일수는 "0.5일 · 오전 반차", 상태는 "취소대기" 가 한 줄에 들어가는 너비,
              나머지는 휴가 종류 */}
          <table className="w-full min-w-[600px] table-fixed text-sm">
            <colgroup>
              <col />
              <col className="w-[13rem]" />
              <col className="w-[9.5rem]" />
              <col className="w-[6.5rem]" />
            </colgroup>
            <thead>
              <tr className={cn(TABLE_HEADER_ROW, "whitespace-nowrap text-left text-xs")}>
                <th className="rounded-l-md px-3 py-2 font-medium">휴가 종류</th>
                <th className="px-3 py-2 font-medium">기간</th>
                <th className="px-3 py-2 font-medium">사용 일수</th>
                <th className="rounded-r-md px-3 py-2 font-medium">상태</th>
              </tr>
            </thead>
            <tbody className="divide-y">
              {rows.map((r) => {
                const Icon = leaveIcon(r);
                return (
                  <tr key={r.id}>
                    <td className="px-3 py-2.5">
                      <div className="flex items-center gap-3">
                        <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-muted">
                          <Icon className="h-5 w-5" style={{ color: r.leaveTypeColor || undefined }} />
                        </div>
                        <div className="min-w-0">
                          <p className="truncate font-medium">{r.leaveTypeName}</p>
                          {/* 긴 사유가 첫 칸을 밀어 다른 열 제목이 글자마다 꺾이지 않게 글자 수로 자른다(전체는 마우스를 올리면) */}
                          <p className="max-w-[16rem] truncate text-xs text-muted-foreground" title={r.reason || undefined}>
                            {shortReason(r.reason)}
                          </p>
                        </div>
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">{period(r.startDate, r.endDate)}</td>
                    <td className="whitespace-nowrap px-3 py-2.5">{formatLeaveAmount(r)}</td>
                    <td className="px-3 py-2.5">
                      <span className={cn("inline-block rounded-full px-3 py-1 text-xs font-medium", STATUS_PILL[r.status])}>
                        {STATUS_SHORT[r.status] ?? LEAVE_STATUS_LABEL[r.status]}
                      </span>
                    </td>
                  </tr>
                );
              })}
              {/* 모자란 줄은 보이지 않는 빈 줄로 채운다(실제 줄과 같은 높이). 표는 테두리를 합쳐 그려 invisible 로는
                  구분선이 남으므로 선을 투명하게 한다(선 두께는 그대로 두어 높이가 같게) */}
              {Array.from({ length: RECENT_ROWS - rows.length }, (_, i) => (
                // invisible(visibility: hidden)이라 화면 읽기 프로그램에도 이미 나오지 않으므로 aria-hidden 은 두지 않는다
                <tr key={`empty-${i}`} className="invisible !border-transparent">
                  <td className="px-3 py-2.5">
                    <div className="flex items-center gap-3">
                      <div className="h-9 w-9 shrink-0" />
                      <div>
                        <p className="font-medium">&nbsp;</p>
                        <p className="text-xs">&nbsp;</p>
                      </div>
                    </div>
                  </td>
                  <td colSpan={3} />
                </tr>
              ))}
            </tbody>
          </table>
          {rows.length === 0 && (
            // 빈 줄 자리(머리줄 아래)의 가운데에 안내
            <div className="absolute inset-x-0 bottom-0 top-8 flex items-center justify-center px-3 text-center text-sm text-muted-foreground">
              {isError ? (
                <QueryError error={error} onRetry={() => void refetch()} className="text-left" />
              ) : (
                emptyText(isLoading, "해당하는 신청이 없습니다.")
              )}
            </div>
          )}
        </div>
      </CardContent>
    </Card>
  );
}

function UsageDonut({ className, used, remaining, expired, granted, borrowed, periodEnd }: {
  className?: string;
  used: number;
  remaining: number;
  expired: number;
  granted: number;
  /** 지난 기간에 당겨써서 이번 기간에서 갚은 연차(0이면 표시 안 함) */
  borrowed: number;
  periodEnd?: string;
}) {
  // 사용률은 100%에서 멈춘다. 이번 기간에 부여보다 더 쓴(당겨쓴) 몫은 원 그래프에 빨간색으로 따로 그린다(2026-10-22 사용자 요청)
  const rate = granted > 0 ? Math.min(100, Math.round((used / granted) * 100)) : 0;
  const overdrawn = Math.max(-remaining, 0);
  const slices = [
    { name: "사용", value: used - overdrawn, color: "hsl(var(--primary))" },
    { name: "당겨쓴 연차", value: overdrawn, color: "hsl(var(--destructive))" },
    { name: "잔여", value: Math.max(remaining, 0), color: "hsl(var(--primary) / 0.15)" },
    { name: "소멸", value: expired, color: "hsl(var(--muted-foreground) / 0.35)" },
  ].filter((s) => s.value > 0);
  const empty = slices.length === 0;

  return (
    <Card className={cn("flex flex-col", className)}>
      <CardHeader className="pb-2">
        <CardTitle className="text-lg">내 연차 사용 현황</CardTitle>
      </CardHeader>
      {/* 옆 카드가 더 길어도 차트는 남는 높이의 가운데, 안내 문구는 카드 맨 아래 */}
      <CardContent className="flex flex-1 flex-col gap-4">
        {/* 차트 옆에 범례가 들어갈 폭이 없으면(창을 줄였을 때) 범례를 차트 아래로 내린다: 글자가 세로로 꺾이지 않게 */}
        <div className="flex flex-1 flex-wrap items-center justify-center gap-6">
          <div className="relative h-48 w-48 shrink-0">
            <ResponsiveContainer width="100%" height="100%">
              <PieChart>
                <Pie data={empty ? [{ name: "없음", value: 1 }] : slices} dataKey="value" innerRadius="70%" outerRadius="100%"
                  startAngle={90} endAngle={-270} stroke="none" isAnimationActive={false}>
                  {(empty ? [{ color: "hsl(var(--muted))" }] : slices).map((s, i) => <Cell key={i} fill={s.color} />)}
                </Pie>
              </PieChart>
            </ResponsiveContainer>
            <div className="absolute inset-0 flex flex-col items-center justify-center">
              <span className="text-3xl font-bold">{formatDays(granted)}일</span>
              <span className="text-sm text-muted-foreground">총 부여</span>
            </div>
          </div>
          <div className="min-w-[10rem] max-w-[12rem] flex-1 space-y-3">
            <Legend color="bg-primary" label="사용" value={used} />
            {overdrawn > 0 && <Legend color="bg-destructive" label="당겨쓴 연차" value={overdrawn} />}
            <Legend color="bg-primary/15" label="잔여" value={Math.max(remaining, 0)} />
            {expired > 0 && <Legend color="bg-muted-foreground/35" label="소멸" value={expired} />}
            {borrowed > 0 && (
              <p className="text-xs text-muted-foreground">총 부여에서 지난 기간에 당겨쓴 연차 {formatDays(borrowed)}일을 차감했습니다</p>
            )}
            <div className="border-t pt-3">
              <p className="whitespace-nowrap text-sm text-muted-foreground">연차 사용률</p>
              <p className="text-3xl font-bold text-primary">{rate}%</p>
            </div>
          </div>
        </div>
        <p className="mt-auto text-center text-xs text-muted-foreground">
          {periodEnd
            ? `남은 연차는 사용 기한(${dotted(periodEnd)})이 지나면 소멸됩니다.`
            : "미사용 연차는 회사 정책에 따라 처리됩니다."}
        </p>
      </CardContent>
    </Card>
  );
}

function Legend({ color, label, value }: { color: string; label: string; value: number }) {
  return (
    <div className="flex items-center gap-3">
      <span className={cn("h-3 w-3 shrink-0 rounded-full", color)} />
      <span className="flex-1 whitespace-nowrap text-sm text-muted-foreground">{label}</span>
      <span className="whitespace-nowrap text-xl font-bold">{formatDays(value)}일</span>
    </div>
  );
}

function UpcomingHolidays({ className }: { className?: string }) {
  const year = new Date().getFullYear();
  const thisYear = useQuery({ queryKey: ["holidays", year], queryFn: () => holidayApi.list(year) });
  const nextYear = useQuery({ queryKey: ["holidays", year + 1], queryFn: () => holidayApi.list(year + 1) });
  const today = todayString();
  const upcoming: Holiday[] = [...(thisYear.data ?? []), ...(nextYear.data ?? [])]
    .filter((h) => h.date >= today)
    .sort((a, b) => a.date.localeCompare(b.date))
    .slice(0, 3);

  return (
    <Card className={className}>
      <CardHeader className="pb-2">
        <CardTitle className="text-lg">다가오는 휴일</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        {upcoming.map((h) => {
          const d = parseIso(h.date);
          const left = daysFromToday(h.date);
          return (
            // 같은 날 공휴일이 둘일 수 있다(예: 어린이날·부처님오신날)
            <div key={`${h.date}-${h.name}`} className="flex items-center gap-3 rounded-xl border px-3 py-3 sm:gap-4 sm:px-4">
              <div className="flex h-10 w-[4.5rem] shrink-0 items-center justify-center whitespace-nowrap rounded-lg bg-muted text-xs font-medium">
                {d.getMonth() + 1}월 {d.getDate()}일
              </div>
              <span className="min-w-0 truncate font-medium">{h.name}</span>
              <span className="shrink-0 whitespace-nowrap rounded-full bg-red-50 px-2.5 py-0.5 text-xs font-medium text-red-600">공휴일</span>
              <span className="ml-auto hidden shrink-0 whitespace-nowrap text-xs text-muted-foreground sm:inline">{WEEKDAYS[d.getDay()]}요일</span>
              <span className={cn("ml-auto shrink-0 whitespace-nowrap rounded-full px-3 py-1 text-xs font-medium sm:ml-0",
                left <= 1 ? "bg-red-50 text-red-600" : "bg-muted text-muted-foreground")}>
                {left === 0 ? "오늘" : left === 1 ? "내일" : `D-${left}`}
              </span>
            </div>
          );
        })}
        {upcoming.length === 0 &&
          (thisYear.isError ? (
            <QueryError error={thisYear.error} onRetry={() => void thisYear.refetch()} />
          ) : (
            <p className="py-6 text-center text-sm text-muted-foreground">
              {emptyText(thisYear.isLoading, "등록된 공휴일이 없습니다. 시스템 설정 › 공휴일에서 받아 올 수 있습니다.")}
            </p>
          ))}
      </CardContent>
    </Card>
  );
}

/** "YYYY-MM-DD" 에 n일 더하기(달력 날짜만, 시간대 영향 없음) */
function shiftDay(iso: string, n: number): string {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d + n)).toISOString().slice(0, 10);
}

/** 이번 주 월요일(월~일). 서버가 보내는 팀 휴가 범위와 같다 */
function mondayOf(iso: string): string {
  const [y, m, d] = iso.split("-").map(Number);
  const dow = new Date(Date.UTC(y, m - 1, d)).getUTCDay();
  return shiftDay(iso, dow === 0 ? -6 : 1 - dow);
}

/** 목록에 쓰는 종류 이름: 반차는 "반차(오전)", 그 밖은 종류 이름 그대로(숨긴 종류는 이미 "휴가") */
function teamLeaveLabel(l: TeamLeave): string {
  if (l.portion === "HALF" && l.halfDayPart) {
    const part = HALF_DAY_LABEL[l.halfDayPart];
    return /반차/.test(l.leaveTypeName) ? `반차(${part})` : `${l.leaveTypeName}(${part})`;
  }
  return l.leaveTypeName;
}

/**
 * 팀 일정(이번 주 팀 일정): 이번 주 월~일 하루마다 같은 부서 사람(본인 포함)의 승인된 휴가를 한 줄씩.
 * 없는 날은 "-". 토요일은 파란색, 일요일은 빨간색, 오늘 줄은 옅은 바탕.
 */
function TeamSchedule({ className, leaves, loaded }: { className?: string; leaves: TeamLeave[]; loaded: boolean }) {
  const hasDept = useAuthStore((s) => s.user?.departmentId != null);
  const today = todayString();
  const monday = mondayOf(today);
  const days = Array.from({ length: 7 }, (_, i) => shiftDay(monday, i));

  return (
    <Card className={cn("flex flex-col", className)}>
      <CardHeader className="flex flex-row items-center justify-between space-y-0 pb-2">
        <CardTitle className="text-lg">이번 주 팀 일정</CardTitle>
        <Link to="/calendar?view=department" className="flex items-center gap-0.5 text-sm font-medium text-primary hover:underline">
          전체보기 <ChevronRight className="h-4 w-4" />
        </Link>
      </CardHeader>
      <CardContent className="flex flex-1 flex-col">
        {!hasDept ? (
          <p className="flex flex-1 items-center justify-center py-8 text-center text-sm text-muted-foreground">
            부서가 정해지지 않아 팀 일정이 없습니다.
          </p>
        ) : !loaded ? (
          <p className="flex flex-1 items-center justify-center py-8 text-center text-sm text-muted-foreground">불러오는 중…</p>
        ) : (
          <ul className="divide-y rounded-lg border">
            {days.map((day, i) => {
              const dow = (i + 1) % 7; // 월=1 … 일=0
              const onDay = leaves.filter((l) => l.startDate <= day && l.endDate >= day);
              return (
                <li key={day} className={cn("flex items-start gap-4 px-3 py-2 text-sm", day === today && "bg-muted/60")}>
                  <span
                    className={cn(
                      "w-16 shrink-0 tabular-nums",
                      dow === 6 ? "text-blue-600" : dow === 0 ? "text-red-500" : "text-muted-foreground",
                    )}
                  >
                    {day.slice(5).replace("-", ".")} ({WEEKDAYS[dow]})
                  </span>
                  {onDay.length === 0 ? (
                    <span className="text-muted-foreground">-</span>
                  ) : (
                    <span className="flex min-w-0 flex-wrap gap-x-4 gap-y-1">
                      {onDay.map((l, j) => (
                        <span key={`${l.employeeId}-${l.startDate}-${j}`} className="flex items-center gap-2 whitespace-nowrap">
                          <span
                            className="h-2.5 w-2.5 shrink-0 rounded-full bg-muted-foreground/40"
                            style={l.leaveTypeColor ? { backgroundColor: l.leaveTypeColor } : undefined}
                          />
                          <span className="font-medium">{l.employeeName}</span>
                          <span>{teamLeaveLabel(l)}</span>
                        </span>
                      ))}
                    </span>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}
