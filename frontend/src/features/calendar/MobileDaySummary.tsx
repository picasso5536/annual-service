import { useQuery } from "@tanstack/react-query";
import { Loader2, Plus } from "lucide-react";
import { calendarApi, eventTimeText, type DayEventDto, type DayLeaveDto } from "@/api/calendar";
import { cn } from "@/lib/utils";
import { HALF_DAY_LABEL } from "@/types";
import type { DayAbsenceMark } from "./DayDetailDialog";
import { weekdayLabel } from "./useDateSelection";

function leaveLabel(l: DayLeaveDto): string {
  if (l.portion === "HOURLY")
    return l.hours != null
      ? `${l.leaveTypeName} ${l.hours}시간${l.timeRange ? ` ${l.timeRange}` : ""}`
      : l.leaveTypeName;
  if (l.halfDayPart) return `${l.leaveTypeName} · ${HALF_DAY_LABEL[l.halfDayPart]} 반차`;
  return l.portion === "FULL" ? `${l.leaveTypeName} · 종일` : l.leaveTypeName;
}

const EVENT_SCOPE_LABEL: Record<DayEventDto["scope"], string> = {
  COMPANY: "회사 일정",
  DEPARTMENT: "부서 일정",
  PERSONAL: "개인 일정",
};

interface SummaryItem {
  key: string;
  dot: string;
  /** 점 색을 클래스 대신 값으로(휴직 표시는 서버가 준 색) */
  dotColor?: string;
  title: string;
  sub?: string;
  /** 회사 일정이면 그 id("E12"), 그 밖은 null */
  eventId: string | null;
}

/**
 * 모바일: 고른 날의 요약(큰 날짜·요일·연월, 일정 카드 목록)과 "+ 휴가 신청"·하단 신청 버튼. 달력 아래에 둔다.
 * 이름 검색어가 있으면 휴가·일정을 이름(제목)으로 거른다(공휴일·연차 제한은 그대로).
 */
export default function MobileDaySummary({
  date,
  canApply,
  query,
  blackoutNames,
  periodNames,
  absences = [],
  applyLabel = "휴가 신청",
  onApply,
  onOpenItem,
  filter = null,
}: {
  date: string;
  canApply: boolean;
  /** 버튼 이름. 관리자가 직접 등록·연차 제한 등록을 고르면 바뀐다 */
  applyLabel?: string;
  query: string;
  /** 그날 걸린 블랙아웃(연차 사용 제한) 이름 */
  blackoutNames: string[];
  /** 그날이 연차 갱신일·만료일(지금 연차 기간의 첫날·마지막 날)이면 그 표시 */
  periodNames: string[];
  /** 그날의 휴직 시작·종료 표시(제목은 서버가 정한 "이름 - 휴직 시작(종류)"). 달력 점과 같은 목록 */
  absences?: DayAbsenceMark[];
  onApply: (date: string) => void;
  /** 카드 탭: 회사 일정이면 eventId, 그 밖은 null(그날 상세) */
  onOpenItem: (eventId: string | null) => void;
  /** 캘린더 보기 탭(일정·부서·개인)에 맞춰 보일 휴가와 일정. null 이면 모두(전체 탭) */
  filter?: { leave: (l: DayLeaveDto) => boolean; eventIds: Set<string> } | null;
}) {
  const { data, isLoading } = useQuery({
    queryKey: ["calendarDay", date],
    queryFn: () => calendarApi.day(date),
  });
  const [y, m, d] = date.split("-").map(Number);
  const q = query.trim();

  const items: SummaryItem[] = [];
  if (data?.holidayName) {
    items.push({ key: "holiday", dot: "bg-red-500", title: data.holidayName, eventId: null });
  }
  blackoutNames.forEach((name, i) =>
    items.push({ key: `blackout-${i}`, dot: "bg-red-500", title: `연차 제한 · ${name}`, eventId: null }),
  );
  periodNames.forEach((name, i) =>
    items.push({ key: `period-${i}`, dot: "bg-teal-700", title: name, eventId: null }),
  );
  for (const l of data?.leaves ?? []) {
    if (q && !l.employeeName.includes(q)) continue;
    if (filter && !filter.leave(l)) continue;
    const pending = l.status === "PENDING";
    items.push({
      key: `L${l.id}`,
      // 결재 대기는 달력 칸의 점과 같은 속이 빈 점
      dot: pending ? "border-2 border-primary" : "bg-primary",
      title: `${l.employeeName}${l.departmentName ? `(${l.departmentName})` : ""}${l.mine ? " · 나" : ""}`,
      sub: leaveLabel(l) + (pending ? " · 결재 대기" : ""),
      eventId: null,
    });
  }
  // 휴직 시작·종료: 데스크톱 날짜 상세 창의 휴직 칸과 같은 이름·부서·표시(종류는 본인·인사관리자에게만 들어 있음)
  for (const a of absences) {
    const cut = a.title.indexOf(" - ");
    const name = cut > 0 ? a.title.slice(0, cut) : a.title;
    const label = cut > 0 ? a.title.slice(cut + 3) : "";
    items.push({
      key: a.id,
      dot: "",
      dotColor: a.colorHex,
      title: `${name}${a.departmentName ? `(${a.departmentName})` : ""}`,
      sub: label || undefined,
      eventId: null,
    });
  }
  for (const e of data?.events ?? []) {
    if (q && !e.title.includes(q)) continue;
    if (filter && !filter.eventIds.has(e.id)) continue;
    // 휴대폰은 마우스를 올릴 수 없어 등록한 사람을 아랫줄에 바로 적는다
    items.push({
      key: e.id,
      dot: "bg-orange-500",
      title: e.title,
      sub: [EVENT_SCOPE_LABEL[e.scope], eventTimeText(e), e.createdByName && `등록 ${e.createdByName}`]
        .filter(Boolean)
        .join(" · "),
      eventId: e.id,
    });
  }

  return (
    <section aria-label={`${m}월 ${d}일 선택한 날짜 상세`} className="space-y-3">
      <div className="flex items-start justify-between gap-2">
        <div>
          <div className="flex items-baseline gap-2">
            <strong className="text-4xl font-bold leading-none text-foreground">{d}</strong>
            <span className="font-semibold text-foreground">{weekdayLabel(date)}요일</span>
          </div>
          <p className="mt-1 text-xs text-muted-foreground">
            {y}년 {m}월
          </p>
        </div>
        {canApply && (
          <button
            type="button"
            onClick={() => onApply(date)}
            className="rounded-full border border-primary px-3 py-1.5 text-xs font-semibold text-primary"
          >
            + {applyLabel}
          </button>
        )}
      </div>

      {isLoading ? (
        <Loader2 className="mx-auto h-5 w-5 animate-spin text-muted-foreground" />
      ) : items.length === 0 ? (
        <p className="text-sm text-muted-foreground">{q ? `"${q}" 일정이 없습니다` : "일정이 없습니다"}</p>
      ) : (
        <ul className="space-y-2">
          {items.map((it) => (
            <li key={it.key}>
              <button
                type="button"
                onClick={() => onOpenItem(it.eventId)}
                className="flex w-full items-center gap-3 rounded-xl border bg-card px-4 py-3 text-left"
              >
                <span
                  aria-hidden
                  className={cn("h-2.5 w-2.5 shrink-0 rounded-full", it.dot)}
                  style={it.dotColor ? { backgroundColor: it.dotColor } : undefined}
                />
                <strong className="truncate text-sm font-semibold text-foreground">{it.title}</strong>
                {it.sub && <span className="min-w-0 flex-1 truncate text-xs text-muted-foreground">{it.sub}</span>}
              </button>
            </li>
          ))}
        </ul>
      )}

      {canApply && (
        <button
          type="button"
          onClick={() => onApply(date)}
          className="flex h-14 w-full items-center justify-between rounded-full bg-secondary px-6 text-secondary-foreground"
        >
          <span className="font-semibold">
            {m}월 {d}일 {applyLabel}
          </span>
          <Plus className="h-6 w-6" aria-hidden />
        </button>
      )}
    </section>
  );
}
