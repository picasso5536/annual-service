import { useCallback, useMemo, useRef, useState } from "react";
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
import { formatSpans, groupDates, useHolidaySet, type DateSpan } from "@/lib/dateSpans";
import {
  addDays,
  clickDate,
  hasModifier,
  isWeekend,
  localDateString,
  modifiedDateClick,
  todayString,
} from "./useDateSelection";

/** 공휴일·연차 제한 막대 색(캘린더와 같음) */
const HOLIDAY_COLOR = "#ef4444";
/** 범례의 여러 색 점: 일정 자동 색, 기본 휴가 종류 색(종류·일정마다 색이 달라 한 색으로 나타낼 수 없다) */
const EVENT_PALETTE = "conic-gradient(#0f766e, #c026d3, #a16207, #1e3a8a, #0f766e)";
const LEAVE_PALETTE = "conic-gradient(#20529c, #22c55e, #0ea5e9, #f59e0b, #8b5cf6, #20529c)";

/**
 * 일정 색: 캘린더 화면과 같은 진한 바탕 + 흰 글씨(2026-10-27 사용자 요청, 연한 색에서 되돌림).
 * 결재 대기는 반투명 바탕에 점선 테두리(아직 확정 전, 캘린더에는 없는 것).
 */
function colored(color: string, pending = false): Pick<EventInput, "backgroundColor" | "borderColor" | "classNames"> {
  return {
    backgroundColor: pending ? `${color}80` : color,
    borderColor: color,
    classNames: pending ? ["picker-pending"] : [],
  };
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
 *
 * @param single      하루만 고른다(반차·시간차 등)
 * @param workdayOnly 근무일만 고른다(휴가). 블랙아웃은 아무 날이나
 * @param bridge      묶음 규칙: "workday" 면 사이에 주말·공휴일만 있으면 이어진 것(휴가·금지 기간), "none" 이면 바로 이어진 날만
 * @param oneSpan     이어진 묶음 하나만(금지 기간 수정)
 * @param excludeBlackoutId 수정 중인 금지 기간은 달력에 그리지 않는다
 * @param employee    휴가 직접 등록에서 고른 직원, 또는 내 휴가 신청의 나: 그 사람의 휴가를 함께 그린다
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
  onPick: (dates: string[], spans: DateSpan[]) => void;
  onClose: () => void;
}) {
  const { toast } = useToast();
  const [height] = useState(pickerHeight);
  const [range, setRange] = useState<{ start: string; end: string } | null>(null);
  const [selected, setSelected] = useState<string[]>(() => [...new Set(initialDates)].sort());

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
  const isWorkday = useCallback(
    (date: string) => !isWeekend(date) && !holidays.has(date) && !yearHolidays.has(date),
    [holidays, yearHolidays],
  );
  const spans = useMemo(
    () => groupDates(selected, bridge === "workday" ? (d) => !isWorkday(d) : undefined),
    [selected, bridge, isWorkday],
  );

  // Shift+클릭의 기준점: 마지막으로 누른 날짜
  const anchor = useRef<string | null>(null);
  const pickDate = (date: string, range: boolean) => {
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
      order: e.source === "HOLIDAY" ? 0 : e.scope === "COMPANY" ? 2 : 3,
    }));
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
        order: 4,
      });
    }
    // 결재 대기는 흐린 색으로(아직 확정 전)
    for (const r of pending) {
      if (r.employeeId !== employee.id) continue;
      calendarEvents.push({
        id: `P${r.id}`,
        title: `${r.employeeName} - ${r.leaveTypeName} (결재 대기)`,
        start: r.startDate,
        end: addDays(r.endDate, 1),
        allDay: true,
        ...colored(r.leaveTypeColor, true),
        order: 5,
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

  const hint = single
    ? "날짜 하나를 선택하세요."
    : "여러 날짜를 선택할 수 있습니다. 클릭으로 추가/해제하고, Shift+클릭으로 구간 선택할 수 있습니다." +
      (oneSpan ? " 이어진 기간 하나만 고릅니다." : " 떨어진 날짜는 나눠서 따로 저장됩니다.");
  const selectedSet = new Set(selected);
  // 달력에 무엇이 보이는지는 범례로(다른 사람 휴가는 보이지 않는다). 일정·휴가는 저마다 색이 달라 여러 색 점
  const legend: { label: string; dot: string }[] = [
    { label: "공휴일 · 연차 제한", dot: HOLIDAY_COLOR },
    { label: "회사·팀 일정", dot: EVENT_PALETTE },
    { label: "내 선택", dot: "hsl(var(--primary))" },
    ...(employee ? [{ label: self ? "이미 신청한 휴가" : `${employee.name}님 휴가`, dot: LEAVE_PALETTE }] : []),
  ];

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-6xl gap-5 p-6 sm:p-8">
        <DialogHeader className="space-y-2">
          <DialogTitle className="text-2xl font-bold">{title}</DialogTitle>
          <DialogDescription className="text-base">{hint}</DialogDescription>
        </DialogHeader>
        <ul className="flex flex-wrap gap-x-6 gap-y-2 text-sm" aria-label="범례">
          {legend.map((l) => (
            <li key={l.label} className="flex items-center gap-2">
              <span className="h-3.5 w-3.5 rounded-full" style={{ background: l.dot }} aria-hidden />
              {l.label}
            </li>
          ))}
        </ul>
        {/* Shift+클릭으로 기간을 고를 때 브라우저가 달력 글자를 드래그 선택하지 않게.
            달력 안의 클릭을 모아 받는 감싸개일 뿐 그 자체는 누르는 요소가 아니다(role="presentation") */}
        <div
          role="presentation"
          className="date-picker-board rounded-xl border p-2 sm:p-3"
          onMouseDown={(e) => e.shiftKey && e.preventDefault()}
          onClickCapture={onClickCapture}
        >
          <FullCalendar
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
