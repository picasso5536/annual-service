import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import FullCalendar from "@fullcalendar/react";
import dayGridPlugin from "@fullcalendar/daygrid";
import interactionPlugin from "@fullcalendar/interaction";
import type { DatesSetArg, EventInput } from "@fullcalendar/core";
import type { DateClickArg } from "@fullcalendar/interaction";
import { useQuery } from "@tanstack/react-query";
import { RotateCcw } from "lucide-react";
import { calendarApi } from "@/api/calendar";
import { leaveApi } from "@/api/leave";
import { policyRulesApi } from "@/api/policy";
import { useAuthStore } from "@/store/auth";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { useToast } from "@/components/ui/toast";
import {
  formatSpans,
  groupDates,
  ruleDatesFrom,
  useHolidaySet,
  type DateSpan,
  type RuleAutoFill,
} from "@/lib/dateSpans";
import { cn } from "@/lib/utils";
import { useMediaQuery } from "@/lib/useMediaQuery";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import MobileMonthView, { type DayMark } from "./MobileMonthView";
import {
  addDays,
  clickDate,
  hasModifier,
  isWeekend,
  localDateString,
  modifiedDateClick,
  monthGridDates,
  shiftMonth,
  todayString,
} from "./useDateSelection";

/** 공휴일·연차 제한 막대 색(캘린더와 같음) */
const HOLIDAY_COLOR = "#ef4444";
/** 범례의 여러 색 점: 일정 자동 색, 기본 휴가 종류 색(종류·일정마다 색이 달라 한 색으로 나타낼 수 없다) */
const EVENT_PALETTE = "conic-gradient(#0f766e, #c026d3, #a16207, #1e3a8a, #0f766e)";
const LEAVE_PALETTE = "conic-gradient(#20529c, #22c55e, #0ea5e9, #f59e0b, #8b5cf6, #20529c)";

/**
 * 일정 색: 캘린더 화면과 같은 진한 바탕 + 흰 글씨(2026-10-27 사용자 요청, 연한 색에서 되돌림).
 * 결재 대기(아직 확정 전, 캘린더에는 없는 것)는 흰 바탕에 종류 색의 굵은 점선 테두리·글씨, 글 앞에 "대기" 표시.
 * 예전의 반투명 바탕은 앞뒤 달 날짜의 흐림과 구별되지 않아 보이지 않았다.
 */
function colored(
  color: string,
  pending = false,
): Pick<EventInput, "backgroundColor" | "borderColor" | "textColor" | "classNames" | "extendedProps"> {
  return pending
    ? {
        backgroundColor: "hsl(var(--card))",
        borderColor: color,
        textColor: color,
        classNames: ["picker-pending"],
        extendedProps: { pending: true },
      }
    : { backgroundColor: color, borderColor: color, classNames: [] };
}

/**
 * 달력 높이: 창(화면의 90%)에서 제목·범례·아래 단추 줄(약 290px)을 뺀 만큼. 창이 낮은 노트북에서도 단추까지 한 화면에
 * 보이게 하고, 큰 화면에서는 640px 에서 멈춘다(1080p 화면에서 시안과 같은 비율). 520px 아래로는 줄이지 않는다:
 * 더 낮으면 칸마다 일정이 "더보기"로 접혀 버려, 낮은 노트북 화면에서는 창을 조금 내려 보는 편이 낫다
 */
function pickerHeight() {
  return Math.max(520, Math.min(640, Math.round(window.innerHeight * 0.9) - 290));
}

/**
 * 일정만 보이는 달력에서 날짜를 고르는 창(블랙아웃 등록·휴가 직접 등록·내 휴가 신청).
 * 공휴일·회사 일정·팀 일정·연차 제한 기간만 보여 주고 휴가는 빼서 날짜를 고르기 쉽게 한다.
 * 휴가 직접 등록이면 등록할 직원의, 내 휴가 신청이면 내 휴가(승인·취소 요청 중·결재 대기)만 함께 보여 겹치지 않게 고르게 한다
 * (내 휴가는 2026-10-27 사용자 요청: 이미 신청한 날을 모르고 골라 "겹칩니다"를 만났다).
 * 고르는 규칙은 캘린더와 같다: 누를 때마다 그 날짜를 넣고 빼고, Shift+클릭은 앞서 누른 날부터 그 날까지 넣는다.
 * 고른 날짜는 이어진 묶음으로 넘긴다.
 * 휴대폰(폭 640px 미만)은 캘린더 휴대폰 화면의 "날짜 바꾸기" 선택 모드와 같다(2026-11-09 사용자 요청): 칸에 글자 대신 점,
 * 탭으로 넣고 빼기, 좌우로 밀어 달 이동, 고른 묶음은 연한 색으로 칠한다.
 * 키보드 ←/→ 는 이전·다음 달(2026-11-27 사용자 요청, 캘린더 화면과 같음). 이 창이 맨 위에 열려 있을 때만이고,
 * 입력 칸에 커서가 있으면 넘기지 않는다(useArrowKeyNavigation 의 within).
 *
 * @param single      하루만 고른다(반차·시간차 등)
 * @param workdayOnly 근무일만 고른다(휴가). 블랙아웃은 아무 날이나
 * @param bridge      묶음 규칙: "workday" 면 사이에 주말·공휴일만 있으면 이어진 것(휴가·금지 기간), "none" 이면 바로 이어진 날만
 * @param oneSpan     이어진 묶음 하나만(금지 기간 수정)
 * @param excludeBlackoutId 수정 중인 금지 기간은 달력에 그리지 않는다
 * @param employee    휴가 직접 등록에서 고른 직원, 또는 내 휴가 신청의 나: 그 사람의 휴가를 함께 그린다
 * @param autoFill    경조사·공가 규정을 먼저 고른 경우: 아무것도 고르지 않은 상태에서 날짜 하나를 누르면 그날부터 규정 일수만큼
 *                    바로 골라 달력에 보여 준다(2026-11-10 사용자 요청. 전에는 창을 닫은 뒤에야 신청 창에서 채워졌다).
 *                    줄이려면 고른 날을 눌러 뺀다
 */
export default function DateRangePickerDialog({
  title,
  initialDates = [],
  single = false,
  workdayOnly = false,
  bridge = "workday",
  oneSpan = false,
  excludeBlackoutId,
  employee,
  autoFill,
  onPick,
  onClose,
}: {
  title: string;
  initialDates?: string[];
  single?: boolean;
  workdayOnly?: boolean;
  bridge?: "workday" | "none";
  oneSpan?: boolean;
  excludeBlackoutId?: number;
  employee?: { id: number; name: string } | null;
  autoFill?: RuleAutoFill;
  onPick: (dates: string[], spans: DateSpan[]) => void;
  onClose: () => void;
}) {
  const { toast } = useToast();
  const [height] = useState(pickerHeight);
  const [range, setRange] = useState<{ start: string; end: string } | null>(null);
  const [selected, setSelected] = useState<string[]>(() => [...new Set(initialDates)].sort());
  const isMobile = useMediaQuery("(max-width: 639px)");
  // 휴대폰 격자가 보여 줄 달("YYYY-MM"): 처음엔 고른 첫 날짜의 달, 없으면 이번 달
  const [viewMonth, setViewMonth] = useState(() => ([...initialDates].sort()[0] ?? todayString()).slice(0, 7));
  const contentRef = useRef<HTMLDivElement>(null);
  const calendarRef = useRef<FullCalendar>(null);
  /** 이전·다음 달: 넓은 화면은 FullCalendar 의 이전·다음 단추와 같고, 휴대폰은 격자의 달을 옮긴다 */
  const moveMonth = (delta: -1 | 1) => {
    if (isMobile) {
      setViewMonth((m) => shiftMonth(m, delta));
      return;
    }
    const api = calendarRef.current?.getApi();
    if (delta < 0) api?.prev();
    else api?.next();
  };
  useArrowKeyNavigation({ onPrev: () => moveMonth(-1), onNext: () => moveMonth(1), within: contentRef });

  // 휴대폰은 FullCalendar 가 없어 보고 있는 달의 앞뒤 달 격자까지 일정을 불러온다(밀 때 옆 달의 점도 보이게, 캘린더와 같음)
  useEffect(() => {
    if (!isMobile) return;
    const prevGrid = monthGridDates(shiftMonth(viewMonth, -1));
    const nextGrid = monthGridDates(shiftMonth(viewMonth, 1));
    const next = { start: prevGrid[0], end: nextGrid[nextGrid.length - 1] };
    setRange((prev) => (prev?.start === next.start && prev.end === next.end ? prev : next));
  }, [isMobile, viewMonth]);

  const { data: events = [] } = useQuery({
    queryKey: ["calendarEvents", range],
    queryFn: () => calendarApi.events(range!.start, range!.end),
    enabled: !!range,
  });
  const { data: blackouts = [] } = useQuery({ queryKey: ["blackouts"], queryFn: policyRulesApi.blackouts });
  // 내 휴가 신청이면 결재함 목록(팀장 이상 전용) 대신 내 신청 목록에서 받는다(오늘 이후 것, 사원도 볼 수 있음)
  const me = useAuthStore((s) => s.user);
  const self = !!employee && employee.id === me?.id;
  // 승인된 휴가는 캘린더 일정에 있고, 결재 대기는 캘린더에 없어 휴가 목록에서 그 직원 것만 따로 받는다
  const { data: pendingPage } = useQuery({
    queryKey: ["leaveList", "picker", employee?.id, range],
    queryFn: () =>
      leaveApi.search({ keyword: employee!.name, statuses: ["PENDING"], from: range!.start, to: range!.end, size: 100 }),
    enabled: !!employee && !self && !!range,
  });
  const { data: myPage } = useQuery({
    queryKey: ["myRequests", "picker"],
    queryFn: () => leaveApi.myRequests(0, 100, false),
    enabled: self,
  });
  const pending = self
    ? (myPage?.content ?? []).filter((r) => r.status === "PENDING")
    : (pendingPage?.content ?? []);

  const holidays = useMemo(
    () => new Set(events.filter((e) => e.source === "HOLIDAY").map((e) => e.start)),
    [events],
  );
  // 묶음 사이의 공휴일은 보이는 달 밖일 수도 있어 고른 날짜의 연도 공휴일을 따로 받는다
  const yearHolidays = useHolidaySet(selected);
  // 규정 자동 선택은 아직 고른 날이 없을 때 시작하고 다음 달·다음 해로 넘어갈 수 있어, 보이는 달과 그다음 해 공휴일도 받아 둔다
  const autoFillYears = useMemo(
    () => (autoFill && range ? [range.start, range.end, `${Number(range.end.slice(0, 4)) + 1}-01-01`] : []),
    [autoFill, range],
  );
  const autoFillHolidays = useHolidaySet(autoFillYears);
  const isWorkday = useCallback(
    (date: string) =>
      !isWeekend(date) && !holidays.has(date) && !yearHolidays.has(date) && !autoFillHolidays.has(date),
    [holidays, yearHolidays, autoFillHolidays],
  );
  const spans = useMemo(
    () => groupDates(selected, bridge === "workday" ? (d) => !isWorkday(d) : undefined),
    [selected, bridge, isWorkday],
  );

  // Shift+클릭의 기준점: 마지막으로 누른 날짜
  const anchor = useRef<string | null>(null);
  const pickDate = (date: string, range: boolean) => {
    // 규정을 고른 상태에서 처음 누른 날(Shift 없이)은 그날부터 규정 일수만큼 한 번에 고른다. 쉬는 날을 누르면 아래 안내 그대로
    if (autoFill && !single && !range && selected.length === 0 && (!workdayOnly || isWorkday(date))) {
      const off = new Set([...holidays, ...yearHolidays, ...autoFillHolidays]);
      anchor.current = date;
      setSelected(ruleDatesFrom(date, autoFill, off));
      return;
    }
    const result = clickDate(selected, anchor.current, date, { single, range }, workdayOnly ? isWorkday : () => true);
    if (result.ok) {
      anchor.current = date;
      setSelected(result.dates);
    } else toast({ title: result.message });
  };
  // Shift·Ctrl 을 누른 클릭은 달력을 감싼 요소에서 처리한다(FullCalendar 는 Ctrl+클릭을 dateClick 으로 주지 않음)
  const onDateClick = (arg: DateClickArg) => {
    if (!hasModifier(arg.jsEvent)) pickDate(arg.dateStr, false);
  };
  const onClickCapture = (e: React.MouseEvent) => {
    const modified = modifiedDateClick(e);
    if (!modified) return;
    e.stopPropagation();
    pickDate(modified.date, modified.range);
  };

  const reset = () => {
    anchor.current = null;
    setSelected([]);
  };

  const pick = () => {
    if (oneSpan && spans.length > 1) {
      toast({ title: "이어진 기간 하나만 고를 수 있습니다.", variant: "destructive" });
      return;
    }
    onPick(selected, spans);
  };

  /** 휴대폰 칸 탭: 다른 달 날짜면 그 달로 옮기고, 그냥 클릭처럼 넣고 뺀다(Shift 가 없으니 기간은 하나씩 눌러 고른다) */
  const onMobileSelect = (date: string) => {
    if (date.slice(0, 7) !== viewMonth) setViewMonth(date.slice(0, 7));
    pickDate(date, false);
  };

  const onDatesSet = (arg: DatesSetArg) => {
    const start = localDateString(arg.start);
    const end = localDateString(new Date(arg.end.getTime() - 1));
    setRange((prev) => (prev?.start === start && prev.end === end ? prev : { start, end }));
  };

  // 휴가는 빼고 공휴일과 회사·팀 일정만(개인 일정도 뺀다)
  const calendarEvents: EventInput[] = events
    .filter((e) => e.source === "HOLIDAY" || (e.source === "ADMIN_EVENT" && e.scope !== "PERSONAL"))
    .map((e) => ({
      id: e.id,
      title: e.title,
      start: e.start,
      end: e.end,
      allDay: e.allDay,
      ...colored(e.colorHex),
      order: e.source === "HOLIDAY" ? 0 : e.scope === "COMPANY" ? 4 : 5,
    }));
  // 한 칸에 일정이 많아 "+N개 더보기"로 접힐 때 그 사람의 휴가(승인·결재 대기)는 공휴일·연차 제한 다음, 회사·팀 일정보다
  // 앞에 둔다. 날짜를 고르며 피해야 하는 것이 그 사람의 휴가라 맨 뒤에 두면 접혀서 보이지 않았다
  if (employee) {
    for (const e of events) {
      if (e.source !== "LEAVE_REQUEST" || e.employeeId !== employee.id) continue;
      calendarEvents.push({
        id: e.id,
        title: e.title,
        start: e.start,
        end: e.end,
        allDay: e.allDay,
        ...colored(e.colorHex),
        order: 2,
      });
    }
    // 결재 대기는 점선 테두리와 "대기" 표시로(아직 확정 전)
    for (const r of pending) {
      if (r.employeeId !== employee.id) continue;
      calendarEvents.push({
        id: `P${r.id}`,
        title: `${r.employeeName} - ${r.leaveTypeName}`,
        start: r.startDate,
        end: addDays(r.endDate, 1),
        allDay: true,
        ...colored(r.leaveTypeColor, true),
        order: 3,
      });
    }
  }
  for (const b of blackouts) {
    if (b.id === excludeBlackoutId) continue;
    calendarEvents.push({
      id: `B${b.id}`,
      title: `연차 제한 · ${b.name}`,
      start: b.startDate,
      end: addDays(b.endDate, 1),
      allDay: true,
      ...colored(HOLIDAY_COLOR),
      order: 1,
    });
  }
  // 고른 날짜는 묶음째 배경색으로(사이에 낀 주말·공휴일도 한 신청이라 같이 칠한다)
  spans.forEach((s, i) => {
    calendarEvents.push({
      id: `selection-${i}`,
      start: s.startDate,
      end: addDays(s.endDate, 1),
      allDay: true,
      display: "background",
      backgroundColor: "#20529c",
    });
  });

  // 휴대폰 격자의 칸 아래 점: 위 달력에 그리는 것과 같은 것들(공휴일·연차 제한 빨강, 일정 주황, 휴가 파랑)
  const holidayNames = new Map<string, string>();
  for (const e of events) {
    if (e.source !== "HOLIDAY") continue;
    holidayNames.set(e.start, holidayNames.has(e.start) ? `${holidayNames.get(e.start)}, ${e.title}` : e.title);
  }
  const marks = new Map<string, DayMark[]>();
  if (isMobile && range) {
    const add = (start: string, endInclusive: string, mark: DayMark) => {
      for (let d = start < range.start ? range.start : start; d <= endInclusive && d <= range.end; d = addDays(d, 1)) {
        marks.set(d, [...(marks.get(d) ?? []), mark]);
      }
    };
    for (const e of events) {
      const kind: DayMark["kind"] | null =
        e.source === "HOLIDAY"
          ? "HOLIDAY"
          : e.source === "ADMIN_EVENT" && e.scope !== "PERSONAL"
            ? "EVENT"
            : e.source === "LEAVE_REQUEST" && !!employee && e.employeeId === employee.id
              ? "LEAVE"
              : null;
      if (!kind) continue;
      // 종일 일정의 end 는 다음 날(배타적)로 온다. 시각이 있는 일정은 날짜 부분만 본다
      add(e.start.slice(0, 10), e.allDay ? addDays(e.end.slice(0, 10), -1) : e.end.slice(0, 10), { kind, title: e.title });
    }
    if (employee) {
      for (const r of pending) {
        if (r.employeeId === employee.id) add(r.startDate, r.endDate, { kind: "LEAVE", title: `${r.leaveTypeName} (결재 대기)` });
      }
    }
    for (const b of blackouts) {
      if (b.id !== excludeBlackoutId) add(b.startDate, b.endDate, { kind: "BLACKOUT", title: `연차 제한 · ${b.name}` });
    }
    const order: DayMark["kind"][] = ["HOLIDAY", "BLACKOUT", "PERIOD", "LEAVE", "EVENT"];
    for (const list of marks.values()) list.sort((a, b) => order.indexOf(a.kind) - order.indexOf(b.kind));
  }

  // 규정 자동 선택 안내(규정을 고르고 연 경우만): 무엇이 함께 골라지는지와 줄이는 법
  const autoFillHint =
    autoFill && !single
      ? `"${autoFill.name}" 규정: 시작일을 누르면 ${autoFill.days}일(${
          autoFill.calendarDays ? "주말·공휴일 포함" : "근무일"
        })이 함께 선택됩니다. 줄이려면 고른 날을 눌러 빼세요. `
      : "";
  const hint = autoFillHint + (isMobile
    ? // 휴대폰은 캘린더의 선택 모드 안내와 같게(Shift 가 없어 하나씩 눌러 고른다)
      single
      ? "날짜 하나를 누르세요."
      : "누를 때마다 날짜를 넣고 뺍니다." +
        (oneSpan ? " 이어진 기간 하나만 고릅니다." : " 떨어진 날짜는 나눠서 따로 저장됩니다.")
    : single
      ? "날짜 하나를 선택하세요."
      : "여러 날짜를 선택할 수 있습니다. 클릭으로 추가/해제하고, Shift+클릭으로 구간 선택할 수 있습니다." +
        (oneSpan ? " 이어진 기간 하나만 고릅니다." : " 떨어진 날짜는 나눠서 따로 저장됩니다.")) +
    (isMobile ? "" : " ←/→ 키로 이전·다음 달로 넘깁니다.");
  const selectedSet = new Set(selected);
  // 달력에 무엇이 보이는지는 범례로(다른 사람 휴가는 보이지 않는다). 일정·휴가는 저마다 색이 달라 여러 색 점.
  // 휴대폰 격자는 종류마다 한 색 점(MobileMonthView 의 점 색)이고, 고른 날은 칸이 연하게 칠해진다
  const leaveLabel = employee ? (self ? "이미 신청한 휴가" : `${employee.name}님 휴가`) : null;
  const legend: { label: string; dot?: string; dotClass?: string }[] = isMobile
    ? [
        { label: "공휴일 · 연차 제한", dotClass: "rounded-full bg-red-500" },
        { label: "회사·팀 일정", dotClass: "rounded-full bg-orange-500" },
        ...(leaveLabel ? [{ label: leaveLabel, dotClass: "rounded-full bg-primary" }] : []),
        { label: "내 선택", dotClass: "rounded border border-primary/40 bg-primary/10" },
      ]
    : [
        { label: "공휴일 · 연차 제한", dot: HOLIDAY_COLOR },
        { label: "회사·팀 일정", dot: EVENT_PALETTE },
        { label: "내 선택", dot: "hsl(var(--primary))" },
        ...(leaveLabel ? [{ label: leaveLabel, dot: LEAVE_PALETTE }] : []),
        // 결재 대기 막대와 같은 모양(흰 바탕 + 점선 테두리)
        ...(leaveLabel
          ? [{ label: "결재 대기(승인 전)", dotClass: "rounded border-2 border-dashed border-primary bg-card" }]
          : []),
      ];

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent ref={contentRef} className="max-w-6xl gap-4 p-4 sm:gap-5 sm:p-8">
        <DialogHeader className="space-y-2">
          <DialogTitle className="text-xl font-bold sm:text-2xl">{title}</DialogTitle>
          <DialogDescription className="text-sm sm:text-base">{hint}</DialogDescription>
        </DialogHeader>
        <ul className="flex flex-wrap gap-x-4 gap-y-1.5 text-xs sm:gap-x-6 sm:gap-y-2 sm:text-sm" aria-label="범례">
          {legend.map((l) => (
            <li key={l.label} className="flex items-center gap-2">
              <span
                className={cn("shrink-0", l.dotClass ? cn("h-3 w-3", l.dotClass) : "h-3.5 w-3.5 rounded-full")}
                style={l.dotClass ? undefined : { background: l.dot }}
                aria-hidden
              />
              {l.label}
            </li>
          ))}
        </ul>
        {isMobile ? (
          <MobileMonthView
            month={viewMonth}
            focused=""
            picking
            pickSpans={spans}
            marks={marks}
            holidayNames={holidayNames}
            onMonthChange={setViewMonth}
            onToday={() => setViewMonth(todayString().slice(0, 7))}
            onSelectDate={onMobileSelect}
          />
        ) : (
          // Shift+클릭으로 기간을 고를 때 브라우저가 달력 글자를 드래그 선택하지 않게.
          // 달력 안의 클릭을 모아 받는 감싸개일 뿐 그 자체는 누르는 요소가 아니다(role="presentation")
          <div
            role="presentation"
            className="date-picker-board rounded-xl border p-2 sm:p-3"
            onMouseDown={(e) => e.shiftKey && e.preventDefault()}
            onClickCapture={onClickCapture}
          >
            <FullCalendar
              ref={calendarRef}
              plugins={[dayGridPlugin, interactionPlugin]}
              initialView="dayGridMonth"
              initialDate={selected[0] ?? todayString()}
              locale="ko"
              height={height}
              fixedWeekCount
              // 이전·다음·오늘을 떨어진 단추로(쉼표로 묶으면 붙은 단추 하나가 된다)
              headerToolbar={{ left: "prev next today", center: "title", right: "" }}
              buttonText={{ today: "오늘" }}
              events={calendarEvents}
              // 시각이 있는 일정도 점 대신 둥근 막대로(시안: 모든 일정이 같은 모양)
              eventDisplay="block"
              // 결재 대기 막대는 글 앞에 "대기" 표시를 붙인다(막대가 좁아 글이 잘려도 보이게). 나머지는 기본 모양(true)
              eventContent={(arg) =>
                arg.event.extendedProps.pending ? (
                  <div className="fc-event-main-frame">
                    <div className="fc-event-title-container">
                      <div className="fc-event-title fc-sticky">
                        <span className="picker-pending-badge" style={{ backgroundColor: arg.event.borderColor }}>
                          대기
                        </span>
                        {arg.event.title}
                      </div>
                    </div>
                  </div>
                ) : (
                  true
                )
              }
              datesSet={onDatesSet}
              dateClick={onDateClick}
              dayCellClassNames={(arg) => {
                const date = localDateString(arg.date);
                return [...(holidays.has(date) ? ["fc-holiday"] : []), ...(selectedSet.has(date) ? ["picker-selected"] : [])];
              }}
              // 작은 달력이라 칸 높이에 맞춰 접는다(줄 수로 자르면 일정 많은 주만 높아진다)
              dayMaxEvents
              eventOrder="order,start,-duration,title"
              moreLinkContent={(arg) => `+${arg.num}개 더보기`}
            />
          </div>
        )}
        <DialogFooter className="items-center sm:justify-between">
          <div className="flex min-w-0 flex-wrap items-center gap-x-4 gap-y-1">
            <Button variant="ghost" className="h-11 gap-2 px-3 text-base" disabled={selected.length === 0} onClick={reset}>
              <RotateCcw className="h-4 w-4" />
              선택 초기화
            </Button>
            <p className="text-sm font-medium">
              {spans.length > 0 ? formatSpans(spans) : "고른 날짜 없음"}
              {spans.length > 1 && <span className="ml-2 text-xs text-muted-foreground">({spans.length}건)</span>}
            </p>
          </div>
          <div className="flex gap-2">
            <Button variant="outline" className="h-11 px-6 text-base" onClick={onClose}>
              취소
            </Button>
            <Button className="h-11 px-6 text-base" disabled={selected.length === 0} onClick={pick}>
              이 날짜로 선택
            </Button>
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
