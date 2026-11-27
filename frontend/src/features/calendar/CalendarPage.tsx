import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import FullCalendar from "@fullcalendar/react";
import dayGridPlugin from "@fullcalendar/daygrid";
import interactionPlugin from "@fullcalendar/interaction";
import type { DatesSetArg, EventClickArg, EventInput } from "@fullcalendar/core";
import type { DateClickArg } from "@fullcalendar/interaction";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarDays, ChevronLeft, ChevronRight, CircleHelp, Search, X } from "lucide-react";
import { calendarApi, eventTimeText, type CalendarEventDto } from "@/api/calendar";
import { departmentApi } from "@/api/departments";
import { leaveApi } from "@/api/leave";
import { policyRulesApi } from "@/api/policy";
import { useAuthStore } from "@/store/auth";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Card, CardContent } from "@/components/ui/card";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { useToast } from "@/components/ui/toast";
import { cn } from "@/lib/utils";
import { CALENDAR_VIEWS } from "@/lib/pageSections";
import { useMediaQuery } from "@/lib/useMediaQuery";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";
import { formatSpans, groupDates, useHolidaySet } from "@/lib/dateSpans";
import LeaveEntryPanel from "./LeaveEntryPanel";
import { BlackoutEntryPanel, RegisterEntryPanel } from "./AdminEntryPanels";
import { EventDialog, EventEntryPanel, EventViewDialog } from "./EventForm";
import DayContextMenu, { type DayMenuTarget } from "./DayContextMenu";
import DayDetailDialog from "./DayDetailDialog";
import { CalendarLegend, DeptDropdown, type LegendItem } from "./CalendarBoardParts";
import MobileDaySummary from "./MobileDaySummary";
import MobileMonthView, { type DayMark } from "./MobileMonthView";
import {
  PENDING_LEGEND_LABEL,
  pendingEventStyle,
  pendingLeaveTitle,
  renderPendingEventContent,
  useMyPendingLeaves,
} from "./pendingLeave";
import {
  PARTIAL_ONE_DAY_MESSAGE,
  addDays,
  dayCellAt,
  hasModifier,
  isWeekend,
  localDateString,
  modifiedDateClick,
  monthGridDates,
  shiftMonth,
  todayString,
  useDateSelection,
  type DateSelection,
} from "./useDateSelection";

type ViewScope = "ALL" | "SCHEDULE" | "DEPARTMENT" | "PERSONAL";

/** 날짜를 눌러 할 일. 일정 추가는 팀장 이상, 강제 등록(휴가 직접 등록)·블랙아웃은 인사관리자·시스템 관리자만 */
type EntryMode = "LEAVE" | "EVENT" | "REGISTER" | "BLACKOUT";
const ENTRY_MODES: { key: EntryMode; label: string; menuLabel: string }[] = [
  { key: "LEAVE", label: "휴가 신청", menuLabel: "이 날짜로 신청하기" },
  { key: "EVENT", label: "일정 추가", menuLabel: "이 날짜로 일정 추가하기" },
  { key: "REGISTER", label: "강제 등록", menuLabel: "이 날짜로 강제 등록하기" },
  { key: "BLACKOUT", label: "블랙아웃 등록", menuLabel: "이 날짜로 블랙아웃 등록하기" },
];

/** 휴가(신청·강제 등록)는 근무일만 고른다. 일정·블랙아웃은 아무 날이나 */
function needsWorkdayStart(mode: EntryMode): boolean {
  return mode === "LEAVE" || mode === "REGISTER";
}

/**
 * 고른 날짜를 신청 한 건으로 묶는 규칙: 휴가·블랙아웃은 사이에 주말·공휴일만 있으면 이어진 것(금+월 → 한 건),
 * 일정은 달력 날짜가 바로 이어져야 한 건(주말에도 있을 수 있어서). docs/decisions/2026-10-14-multi-date-selection.md
 */
function bridgesNonWorkdays(mode: EntryMode): boolean {
  return mode !== "EVENT";
}

/** 공휴일과 같은 빨간색(서버가 공휴일 일정에 주는 색) */
const HOLIDAY_COLOR = "#ef4444";

/** 연차 갱신일·만료일(지금 연차 기간의 첫날·마지막 날) 표시 색(휴가 종류 색과 겹치지 않게) */
const PERIOD_COLOR = "#0f766e";

/** 보기 탭(이름은 상단 위치 표시와 같이 쓴다) */
const VIEW_TABS: { key: ViewScope; label: string }[] = CALENDAR_VIEWS.map((v) => ({
  key: v.value.toUpperCase() as ViewScope,
  label: v.label,
}));

/**
 * 보기 탭에 들어갈 일정인지. 공휴일은 모든 탭에 보이고, 블랙아웃 기간은 탭과 관계없이 따로 그린다.
 * <ul>
 *   <li>일정: 공통 일정만(회사 일정·팀 일정). 휴가는 빼고</li>
 *   <li>부서: 고른 부서(내 부서·상위 부서, 팀장은 맡은 부서의 하위 부서까지 중 체크한 것) 직원의 휴가 + 그 부서 일정
 *       + 그 부서 사람(또는 팀)이 참석 대상인 일정</li>
 *   <li>개인: 내 휴가 + 내가 참석 대상인 일정(2026-10-26)</li>
 * </ul>
 */
function inView(e: CalendarEventDto, view: ViewScope, me: { id: number } | null, deptIds: Set<number>): boolean {
  if (view === "ALL" || e.source === "HOLIDAY") return true;
  switch (view) {
    case "SCHEDULE":
      return e.source === "ADMIN_EVENT" && e.scope !== "PERSONAL";
    case "DEPARTMENT":
      return (
        (e.departmentId != null && deptIds.has(e.departmentId) && e.scope !== "PERSONAL") ||
        (e.attendeeDepartmentIds ?? []).some((id) => deptIds.has(id))
      );
    case "PERSONAL":
      return (!!me && e.employeeId === me.id) || !!e.attending;
  }
}

/** 부서 탭에서 체크한 부서(id 만 저장). 내 부서·상위 부서(팀장은 맡은 부서의 하위 부서까지) 중에서만 고른다 */
const DEPT_CHAIN_KEY = "annualLeave.calendarDeptIds";

function readDeptIds(): number[] | null {
  try {
    const raw = localStorage.getItem(DEPT_CHAIN_KEY);
    const ids = raw ? JSON.parse(raw) : null;
    return Array.isArray(ids) ? ids.filter((v) => typeof v === "number") : null;
  } catch {
    return null;
  }
}

function writeDeptIds(ids: number[]) {
  try {
    localStorage.setItem(DEPT_CHAIN_KEY, JSON.stringify(ids));
  } catch {
    // 저장소를 쓸 수 없는 환경(사생활 보호 모드 등)이면 기억하지 않는다
  }
}

/**
 * 휴가 막대 제목(화면 표시만, 저장된 제목은 그대로): "김민준 - 연차" → "김민준(개발팀) · 연차".
 * 이름과 종류 사이는 가운뎃점(2026-10-20 사용자 결정). 부서가 없으면 "김민준 · 연차"
 */
function withDepartment(title: string, department: string | undefined): string {
  const i = title.indexOf(" - ");
  if (i <= 0) return title;
  return `${title.slice(0, i)}${department ? `(${department})` : ""} · ${title.slice(i + 3)}`;
}

/**
 * 주(행) 높이의 최소값: 날짜 숫자(실측 27px) + 일정 3줄(줄당 26px) + 1px. 여유를 더 두면 6주인 달은 5주 달이 딱 차는
 * 화면에서도 최소값에 걸려 페이지가 스크롤됐다(1662×993 에서 114px → 37px 넘침).
 * 줄 수로 자르면 FullCalendar 가 칸 높이를 내용대로 나눠 "더보기"가 있는 주만 높아지므로 모든 주를 같은 높이로 고정한다.
 * 화면이 크면 달력이 화면 아래까지 차도록 이보다 높인다({@link fitRowHeight}).
 */
const MIN_ROW_HEIGHT = 106;
/** 행 높이 상한(아주 큰 모니터에서 칸만 휑하게 커지지 않게) */
const MAX_ROW_HEIGHT = 200;
/** 날짜 숫자 자리와 일정 한 줄 높이(칸에 들어가는 줄 수 계산용) */
const DAY_TOP_HEIGHT = 28;
const EVENT_ROW_HEIGHT = 26;
/** 달력 아래에 남겨 둘 높이: 색 설명 줄 + 카드 아래 여백 + 화면 아래 여백 */
const BELOW_CALENDAR = 32 + 16 + 32;

/**
 * 데스크톱 달력 본문 높이: 요일 머리(약 34px) + 그 달의 주 수(4~6주, 달에 있는 주만 그린다) + 테두리 여유
 * (모자라면 달력 안에 스크롤 막대가 생김)
 */
function calendarContentHeight(weeks: number, rowHeight: number): number {
  return 34 + rowHeight * weeks + 10;
}

/** 달력 위쪽이 화면에서 top 에 있을 때 화면 아래까지 차는 행 높이 */
function fitRowHeight(top: number, weeks: number): number {
  const fit = Math.floor((window.innerHeight - top - BELOW_CALENDAR - 34 - 10) / weeks);
  return Math.min(MAX_ROW_HEIGHT, Math.max(MIN_ROW_HEIGHT, fit));
}

/** 한 칸에 보이는 줄 수(행 높이에 들어가는 만큼, 최소 3). 일정이 더 많으면 (줄 수 - 1)개 + "+N개 더보기" */
function dayMaxRows(rowHeight: number): number {
  return Math.max(3, Math.floor((rowHeight - DAY_TOP_HEIGHT) / EVENT_ROW_HEIGHT));
}

/**
 * 칸에 위에서부터 놓는 순서(작을수록 위): 공휴일·연차 제한 → 회사 일정 → 팀 일정 → 팀원 휴가 → 내 휴가·개인 일정·내 연차 기간.
 * 칸이 넘치면 뒤의 것이 "더보기"로 접힌다.
 */
const PRIORITY = { HOLIDAY: 0, BLACKOUT: 1, COMPANY: 2, TEAM: 3, MEMBER: 4, PERSONAL: 5 } as const;

function priorityOf(e: CalendarEventDto, me: { id: number } | null): number {
  if (e.source === "HOLIDAY") return PRIORITY.HOLIDAY;
  if (e.source === "ADMIN_EVENT") {
    return e.scope === "COMPANY" ? PRIORITY.COMPANY : e.scope === "DEPARTMENT" ? PRIORITY.TEAM : PRIORITY.PERSONAL;
  }
  return me && e.employeeId === me.id ? PRIORITY.PERSONAL : PRIORITY.MEMBER;
}

export default function CalendarPage() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const canManage = useAuthStore((s) => s.hasAnyRole("TEAM_LEAD", "HR_ADMIN", "SYSTEM_ADMIN"));
  // 관리 전용 계정도 테스트용으로 휴가를 신청할 수 있다
  const canApply = useAuthStore((s) => !!s.user);
  const [range, setRange] = useState<{ start: string; end: string }>(() => {
    const now = new Date();
    const start = localDateString(new Date(now.getFullYear(), now.getMonth() - 1, 1));
    const end = localDateString(new Date(now.getFullYear(), now.getMonth() + 2, 0));
    return { start, end };
  });
  // 보기 탭은 주소(?view=department 등)와 맞춘다: 대시보드 "팀 캘린더 보기"가 부서 탭으로 바로 연다
  const [params, setParams] = useSearchParams();
  const view: ViewScope =
    VIEW_TABS.find((t) => t.key === params.get("view")?.toUpperCase())?.key ?? "ALL";
  const setView = (v: ViewScope) =>
    setParams(v === "ALL" ? {} : { view: v.toLowerCase() }, { replace: true });
  const [editing, setEditing] = useState<CalendarEventDto | null>(null);
  /** 누른 등록 일정(보기 창: 상세 내용 = 안내 메일에 쓴 내용, 2026-10-26) */
  const [viewing, setViewing] = useState<CalendarEventDto | null>(null);

  const { data: events = [] } = useQuery({
    queryKey: ["calendarEvents", range],
    queryFn: () => calendarApi.events(range.start, range.end),
  });

  const { data: blackouts = [] } = useQuery({ queryKey: ["blackouts"], queryFn: policyRulesApi.blackouts });

  const me = useAuthStore((s) => s.user);

  // 부서 탭: 내 부서 → 상위 부서 순서. 부서를 맡은 팀장은 그 아래 하위 부서도 이어서 고를 수 있다
  // (하위 부서 휴가도 결재할 수 있으니 일정도 볼 수 있게. 서버도 맡은 부서·하위의 부서 일정을 내려 준다).
  // 처음엔 내 부서만 체크, 고른 것은 이 브라우저에 기억
  const { data: flatDepartments = [] } = useQuery({ queryKey: ["departments", "flat"], queryFn: departmentApi.flat });
  const deptChain = useMemo(() => {
    const byId = new Map(flatDepartments.map((d) => [d.id, d]));
    const chain: { id: number; name: string; lower?: boolean }[] = [];
    const seen = new Set<number>();
    let d = me?.departmentId != null ? byId.get(me.departmentId) : undefined;
    while (d && !seen.has(d.id)) {
      seen.add(d.id);
      chain.push({ id: d.id, name: d.name });
      d = d.parentId != null ? byId.get(d.parentId) : undefined;
    }
    // 맡은 부서의 하위 부서(트리 순서, 고리가 있어도 멈춘다)
    if (me) {
      const children = (parentId: number) =>
        flatDepartments
          .filter((c) => c.parentId === parentId)
          .sort((a, b) => a.sortOrder - b.sortOrder || a.name.localeCompare(b.name, "ko"));
      const addBelow = (parentId: number) => {
        for (const c of children(parentId)) {
          if (seen.has(c.id)) continue;
          seen.add(c.id);
          chain.push({ id: c.id, name: c.name, lower: true });
          addBelow(c.id);
        }
      };
      flatDepartments.filter((led) => led.leadId === me.id).forEach((led) => addBelow(led.id));
    }
    return chain;
  }, [flatDepartments, me]);
  const [pickedDeptIds, setPickedDeptIds] = useState<number[] | null>(readDeptIds);
  const deptIds = useMemo(() => {
    const inChain = new Set(deptChain.map((c) => c.id));
    const picked = (pickedDeptIds ?? (me?.departmentId != null ? [me.departmentId] : [])).filter((id) => inChain.has(id));
    // 부서 목록을 아직 못 받았으면 내 부서만
    return new Set(deptChain.length ? picked : me?.departmentId != null ? [me.departmentId] : []);
  }, [deptChain, pickedDeptIds, me?.departmentId]);
  const toggleDept = (id: number) => {
    const next = deptIds.has(id) ? [...deptIds].filter((v) => v !== id) : [...deptIds, id];
    setPickedDeptIds(next);
    writeDeptIds(next);
  };

  // 휴가 막대 제목의 이름 옆에 붙일 팀 이름(지금 부서 이름. 저장된 제목은 그대로 둔다)
  const deptNameById = useMemo(() => new Map(flatDepartments.map((d) => [d.id, d.name])), [flatDepartments]);

  const filtered = useMemo(
    () => events.filter((e) => inView(e, view, me ? { id: me.id } : null, deptIds)),
    [events, view, me, deptIds],
  );

  // 지금 연차 기간의 시작일 "연차 갱신일"과 마지막 날(사용 기한) "연차 만료일"(2026-11-20 사용자 요청,
  // 예전에는 "내 연차 기간 시작"·"내 연차 사용 기한"). 본인 것만, "전체"·"개인" 탭에서 보인다
  const { data: myBalance } = useQuery({
    queryKey: ["myBalance"],
    queryFn: () => leaveApi.myBalance(),
    enabled: !!me,
  });
  const periodMarks = useMemo(
    () =>
      myBalance
        ? [
            { id: "P-start", date: myBalance.periodStart, title: "연차 갱신일" },
            { id: "P-end", date: myBalance.periodEnd, title: "연차 만료일" },
          ]
        : [],
    [myBalance],
  );
  const showPeriod = view === "ALL" || view === "PERSONAL";

  // 신청 시작일 검사용 공휴일(보이는 달 범위만 불러오지만, 누를 수 있는 날짜도 그 범위 안이다)
  const holidays = useMemo(
    () => new Set(events.filter((e) => e.source === "HOLIDAY").map((e) => e.start)),
    [events],
  );
  const isWorkday = useCallback((date: string) => !isWeekend(date) && !holidays.has(date), [holidays]);
  const notify = useCallback((message: string) => toast({ title: message }), [toast]);
  // 날짜를 눌러 할 일: 휴가 신청(모두), 일정 추가(팀장 이상), 강제 등록·블랙아웃 등록(인사관리자·시스템 관리자)
  const isAdmin = useAuthStore((s) => s.hasAnyRole("HR_ADMIN", "SYSTEM_ADMIN"));
  const entryModes = ENTRY_MODES.filter(
    (m) => m.key === "LEAVE" || (m.key === "EVENT" ? canManage : isAdmin),
  );
  const [entryMode, setEntryModeState] = useState<EntryMode>("LEAVE");
  const mode: EntryMode = entryModes.some((m) => m.key === entryMode) ? entryMode : "LEAVE";
  // 블랙아웃·일정은 주말·공휴일도 고를 수 있다. 휴가(신청·강제 등록)는 근무일만
  const canPick = useCallback(
    (date: string) => !needsWorkdayStart(mode) || isWorkday(date),
    [mode, isWorkday],
  );
  const selector = useDateSelection(canPick, notify);
  const { dates } = selector;
  // 고른 날짜를 이어진 묶음으로(묶음마다 신청 한 건). 사이의 공휴일은 보이는 달 밖일 수 있어 그해 공휴일도 본다
  const yearHolidays = useHolidaySet(dates);
  const spans = useMemo(
    () =>
      groupDates(
        dates,
        bridgesNonWorkdays(mode) ? (d) => isWeekend(d) || holidays.has(d) || yearHolidays.has(d) : undefined,
      ),
    [dates, mode, holidays, yearHolidays],
  );
  const [panelOpen, setPanelOpen] = useState(false);
  // 패널에서 반차·시간차를 고른 상태면 누를 때마다 그 하루만 선택한다
  const [partial, setPartial] = useState(false);

  // 모바일(폭 640px 미만): FullCalendar 대신 전용 월 격자. 탭은 날짜 선택 + 아래 요약,
  // 신청 기간은 신청 시트의 "날짜 바꾸기" 선택 모드에서 고른다
  const isMobile = useMediaQuery("(max-width: 639px)");
  // ?date=2026-11-24 로 열면 그 달을 보여 주고 그날을 고른다(대시보드 "기산일 D-DAY" 카드)
  const [startDate] = useState(() => {
    const d = params.get("date");
    return d && /^\d{4}-\d{2}-\d{2}$/.test(d) ? d : todayString();
  });
  const [viewMonth, setViewMonth] = useState(() => startDate.slice(0, 7));
  const [focused, setFocused] = useState(startDate);
  const [picking, setPicking] = useState(false);
  const pickSnapshot = useRef<DateSelection>([]);
  // 이름 검색(모바일 돋보기·데스크톱 검색 칸): 불러온 일정에서 이름(제목)으로 거른다(화면에서만)
  const [query, setQuery] = useState("");

  /**
   * 날짜 넣기/빼기(데스크톱 날짜 클릭, 모바일 선택 모드 탭). 다 빼면 패널을 닫는다.
   * range: Shift+클릭이면 앞서 누른 날부터 누른 날까지 넣는다(그냥·Ctrl+클릭은 넣고 빼기)
   */
  const pickDate = (date: string, range = false) => {
    if (!canApply) return;
    const next = selector.toggle(date, partial, range);
    if (next === null || picking) return;
    if (next.length > 0) setPanelOpen(true);
    else closePanel();
  };

  // Shift·Ctrl 을 누른 클릭은 onClickCapture 에서 처리한다(modifiedDateClick)
  const onDateClick = (arg: DateClickArg) => {
    if (!hasModifier(arg.jsEvent)) pickDate(arg.dateStr);
  };

  // 모바일은 FullCalendar 가 없어 보고 있는 달의 격자 범위로 일정을 불러온다
  // 밀어서 넘길 때 옆 달도 보이므로 앞뒤 달 격자까지 함께 불러온다
  useEffect(() => {
    if (!isMobile) return;
    const prevGrid = monthGridDates(shiftMonth(viewMonth, -1));
    const nextGrid = monthGridDates(shiftMonth(viewMonth, 1));
    const next = { start: prevGrid[0], end: addDays(nextGrid[nextGrid.length - 1], 1) };
    setRange((prev) => (prev.start === next.start && prev.end === next.end ? prev : next));
  }, [isMobile, viewMonth]);

  /** 모바일 달 이동: 고른 날이 그 달이 아니면 그 달의 오늘(없으면 1일)을 고른다 */
  const changeMobileMonth = (month: string) => {
    setViewMonth(month);
    setFocused((prev) => {
      if (prev.slice(0, 7) === month) return prev;
      const today = todayString();
      return today.slice(0, 7) === month ? today : `${month}-01`;
    });
  };

  // ←/→ 키로 이전·다음 달. 데스크톱은 FullCalendar 의 이전·다음 버튼과 같은 동작
  const calendarRef = useRef<FullCalendar>(null);
  const moveMonth = (delta: -1 | 1) => {
    if (isMobile) {
      changeMobileMonth(shiftMonth(viewMonth, delta));
      return;
    }
    const api = calendarRef.current?.getApi();
    if (delta < 0) api?.prev();
    else api?.next();
  };
  useArrowKeyNavigation({ onPrev: () => moveMonth(-1), onNext: () => moveMonth(1) });

  /** 모바일 칸 탭: 다른 달 날짜면 그 달로 이동하며 선택, 선택 모드면 신청 기간을 고른다 */
  const onMobileSelect = (date: string) => {
    if (date.slice(0, 7) !== viewMonth) setViewMonth(date.slice(0, 7));
    if (picking) pickDate(date);
    else setFocused(date);
  };

  const goToday = () => {
    const today = todayString();
    setViewMonth(today.slice(0, 7));
    setFocused(today);
  };

  /** 데스크톱 툴바의 "오늘": FullCalendar 를 이번 달로(보이는 달은 datesSet 이 viewMonth 에 맞춘다) */
  const goTodayDesktop = () => calendarRef.current?.getApi().today();
  const [viewYear, viewMonthNumber] = viewMonth.split("-").map(Number);
  // 그 달에 있는 주 수(일요일 시작). 그 주들만 그리고 높이도 맞춘다
  const weeks = monthGridDates(viewMonth).length / 7;
  // 달력이 화면 아래까지 차게 행 높이를 맞춘다(창 크기·주 수가 바뀌면 다시). 달력 위쪽 위치는 스크롤과 관계없이 잰다
  const boardRef = useRef<HTMLDivElement>(null);
  const [rowHeight, setRowHeight] = useState(MIN_ROW_HEIGHT);
  useLayoutEffect(() => {
    if (isMobile) return;
    const fit = () => {
      const el = boardRef.current;
      if (el) setRowHeight(fitRowHeight(el.getBoundingClientRect().top + window.scrollY, weeks));
    };
    fit();
    window.addEventListener("resize", fit);
    return () => window.removeEventListener("resize", fit);
  }, [isMobile, weeks]);

  // 날짜 우클릭 메뉴와 날짜 상세 창
  const [menu, setMenu] = useState<DayMenuTarget | null>(null);
  const [detailDate, setDetailDate] = useState<string | null>(null);

  /**
   * FullCalendar 에는 우클릭 콜백이 없어 달력 영역의 contextmenu 에서 날짜 칸(data-date)을 찾는다.
   * 여러 날에 걸친 막대(고른 날짜의 배경 강조 포함)는 시작 칸 안에 그려지므로 포인터 바로 아래 날짜 칸을 쓴다.
   */
  const dateAtPoint = (target: EventTarget | null, x: number, y: number): string | null => {
    if (!(target instanceof Element)) return null;
    return dayCellAt(x, y) ?? target.closest("[data-date]")?.getAttribute("data-date") ?? null;
  };

  /** "+N개 더보기"는 FullCalendar 의 작은 팝오버 대신 우클릭 "일정 상세보기"와 같은 그날 상세 창을 연다 */
  const onClickCapture = (e: React.MouseEvent) => {
    if (!(e.target instanceof Element)) return;
    // Shift+클릭(기간)·Ctrl+클릭(넣고 빼기)
    const modified = modifiedDateClick(e);
    if (modified) {
      e.stopPropagation();
      pickDate(modified.date, modified.range);
      return;
    }
    const date = e.target.closest(".fc-daygrid-more-link")?.closest("td[data-date]")?.getAttribute("data-date");
    if (!date) return;
    e.preventDefault();
    e.stopPropagation(); // 캡처 단계에서 막아 FullCalendar 의 팝오버가 열리지 않게
    setDetailDate(date);
  };

  const onContextMenu = (e: React.MouseEvent) => {
    const date = dateAtPoint(e.target, e.clientX, e.clientY);
    if (!date) return; // 날짜 칸이 아니면(툴바 등) 브라우저 기본 메뉴
    e.preventDefault();
    setMenu({ date, x: e.clientX, y: e.clientY });
  };

  /** 그 날짜 하나로 선택을 새로 시작하고 패널을 연다. */
  const applyFrom = (date: string) => {
    setMenu(null);
    setDetailDate(null);
    if (selector.startAt(date)) setPanelOpen(true);
  };

  const onPartialChange = (next: boolean) => {
    setPartial(next);
    if (next && selector.keepFirst()) notify(PARTIAL_ONE_DAY_MESSAGE);
  };

  // 모바일 날짜 선택 모드: 들어가기 전 선택을 기억해 두고 취소하면 되돌린다
  const startPicking = () => {
    pickSnapshot.current = dates;
    setPicking(true);
  };
  const finishPicking = () => setPicking(false);
  const cancelPicking = () => {
    selector.setDates(pickSnapshot.current);
    setPicking(false);
  };

  const closePanel = () => {
    setPicking(false);
    setPanelOpen(false);
    setPartial(false);
    selector.clear();
  };

  // 다시 불러오기는 신청 폼(invalidateLeaveData)이 맡는다
  const onLeaveSaved = () => closePanel();

  /**
   * 패널 제목의 드롭다운으로 할 일을 바꾼다. 고른 날짜는 그대로 두고 입력 칸만 바뀐다.
   * 블랙아웃·일정에서 고른 주말·공휴일은 휴가(신청·강제 등록)로 쓸 수 없어 뺀다(다 빠지면 닫는다).
   */
  const setEntryMode = (next: EntryMode) => {
    if (next === mode) return;
    setPartial(false); // 휴가 쪽 패널은 열리면서 반차·시간차 여부를 다시 알려 준다
    if (needsWorkdayStart(next)) {
      const workdays = dates.filter(isWorkday);
      if (workdays.length < dates.length) {
        notify("주말·공휴일은 휴가로 선택할 수 없어 제외했습니다.");
        if (workdays.length === 0) closePanel();
        else selector.setDates(workdays);
      }
    }
    setEntryModeState(next);
  };

  // 팀장 이상: 패널 제목 자리에 할 일 드롭다운(기본 휴가 신청). 고를 것이 휴가 신청뿐이면 그냥 제목
  const modeSelect = entryModes.length > 1 ? (
    <Select value={mode} onValueChange={(v) => setEntryMode(v as EntryMode)}>
      <SelectTrigger aria-label="할 일" className="h-8 w-[150px] font-semibold">
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        {entryModes.map((m) => (
          <SelectItem key={m.key} value={m.key}>
            {m.label}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  ) : undefined;

  // 이름(제목) 검색은 휴가·일정만 거른다(공휴일·연차 제한·연차 기간 표시는 그대로). 모바일 돋보기와 같은 규칙
  const q = query.trim();

  // 내 결재 대기 휴가: 승인된 휴가만 캘린더 일정에 들어 있어, 내 신청 목록에서 결재 대기만 받아 점선 막대("대기")로 그린다.
  // 본인 것만이다(다른 사람의 결재 대기는 권한과 관계없이 그리지 않는다). 내 승인 휴가가 보이는 탭에서만 보인다:
  // 전체·개인, 부서 탭은 내 부서(승인 휴가 일정에 붙는 주 부서)를 골랐을 때. 일정 탭에는 휴가가 없다.
  // 불러온 범위와 겹치는 것만, 이름 검색도 승인 휴가와 같이 제목으로 거른다
  const myPending = useMyPendingLeaves(!!me);
  const ownLeaveShown =
    view === "ALL" ||
    view === "PERSONAL" ||
    (view === "DEPARTMENT" && me?.departmentId != null && deptIds.has(me.departmentId));
  const pendingShown = useMemo(
    () =>
      ownLeaveShown
        ? myPending
            .filter((r) => r.startDate <= range.end && r.endDate >= range.start)
            .map((r) => ({ request: r, title: pendingLeaveTitle(r) }))
            .filter((p) => !q || p.title.includes(q))
        : [],
    [ownLeaveShown, myPending, range, q],
  );
  const calendarEvents: EventInput[] = filtered
    .filter((e) => e.source === "HOLIDAY" || !q || e.title.includes(q))
    .map((e) => ({
    id: e.id,
    title:
      e.source === "LEAVE_REQUEST" || e.source === "ABSENCE"
        ? withDepartment(e.title, deptNameById.get(e.departmentId ?? -1))
        : e.title,
    start: e.start,
    end: e.end,
    allDay: e.allDay,
    backgroundColor: e.colorHex,
    borderColor: e.colorHex,
    editable: false,
    priority: priorityOf(e, me),
    extendedProps: {
      createdByName: e.createdByName,
      timeText: e.source === "ADMIN_EVENT" ? eventTimeText(e) : "",
    },
  }));
  // 블랙아웃(연차 사용 제한) 기간은 공휴일처럼 빨간 막대로, 보기 탭과 관계없이 항상 표시한다
  for (const b of blackouts) {
    calendarEvents.push({
      id: `B${b.id}`,
      title: `연차 제한 · ${b.name}`,
      start: b.startDate,
      end: addDays(b.endDate, 1),
      allDay: true,
      backgroundColor: HOLIDAY_COLOR,
      borderColor: HOLIDAY_COLOR,
      editable: false,
      priority: PRIORITY.BLACKOUT,
    });
  }
  // 내 결재 대기 휴가(점선 + "대기"). 누르면 그날 상세(onEventClick), 끌어서 옮기지 못한다
  for (const { request: r, title } of pendingShown) {
    calendarEvents.push({
      id: `pending-${r.id}`,
      title: withDepartment(title, me?.departmentId != null ? deptNameById.get(me.departmentId) : undefined),
      start: r.startDate,
      end: addDays(r.endDate, 1),
      allDay: true,
      ...pendingEventStyle(r.leaveTypeColor),
      priority: PRIORITY.PERSONAL,
      extendedProps: { pending: true },
    });
  }
  if (showPeriod) {
    for (const p of periodMarks) {
      calendarEvents.push({
        id: p.id,
        title: p.title,
        start: p.date,
        allDay: true,
        backgroundColor: PERIOD_COLOR,
        borderColor: PERIOD_COLOR,
        editable: false,
        priority: PRIORITY.PERSONAL,
      });
    }
  }
  // 고른 날짜를 묶음째 배경색으로 강조(사이에 낀 주말·공휴일도 같은 신청이라 같이 칠한다. 배경 이벤트는 날짜 클릭을 막지 않는다)
  spans.forEach((s, i) => {
    calendarEvents.push({
      id: `selection-${i}`,
      start: s.startDate,
      end: addDays(s.endDate, 1),
      allDay: true,
      display: "background",
      backgroundColor: mode === "BLACKOUT" ? HOLIDAY_COLOR : "#20529c",
    });
  });

  // 모바일 월 격자: 날짜별 점(공휴일·연차 제한·휴가·회사 일정)과 공휴일 이름
  const holidayNames = useMemo(() => {
    const map = new Map<string, string>();
    for (const e of events) {
      if (e.source === "HOLIDAY") map.set(e.start, map.has(e.start) ? `${map.get(e.start)}, ${e.title}` : e.title);
    }
    return map;
  }, [events]);

  const marks = useMemo(() => {
    const map = new Map<string, DayMark[]>();
    if (!isMobile) return map;
    // 앞뒤 달 격자까지(밀어서 넘길 때 옆 달의 점도 보이게)
    const first = monthGridDates(shiftMonth(viewMonth, -1))[0];
    const nextGrid = monthGridDates(shiftMonth(viewMonth, 1));
    const last = nextGrid[nextGrid.length - 1];
    const add = (start: string, endInclusive: string, mark: DayMark) => {
      for (let d = start < first ? first : start; d <= endInclusive && d <= last; d = addDays(d, 1)) {
        map.set(d, [...(map.get(d) ?? []), mark]);
      }
    };
    // 보기 탭(부서·개인 등)에 맞춘 일정만 점으로 찍는다(공휴일은 모든 탭에 들어 있음)
    for (const e of filtered) {
      const kind: DayMark["kind"] =
        e.source === "HOLIDAY" ? "HOLIDAY" : e.source === "LEAVE_REQUEST" || e.source === "ABSENCE" ? "LEAVE" : "EVENT";
      if (kind !== "HOLIDAY" && q && !e.title.includes(q)) continue;
      // 종일 일정의 end 는 다음 날(배타적)로 온다
      add(e.start, e.allDay ? addDays(e.end, -1) : e.end, { kind, title: e.title });
    }
    for (const b of blackouts) add(b.startDate, b.endDate, { kind: "BLACKOUT", title: `연차 제한 · ${b.name}` });
    for (const p of periodMarks) add(p.date, p.date, { kind: "PERIOD", title: p.title });
    // 내 결재 대기 휴가는 속이 빈 점(데스크톱 점선 막대와 같은 뜻)
    for (const { request: r, title } of pendingShown) {
      add(r.startDate, r.endDate, { kind: "PENDING", title: `${title} (결재 대기)` });
    }
    const order: DayMark["kind"][] = ["HOLIDAY", "BLACKOUT", "PERIOD", "LEAVE", "PENDING", "EVENT"];
    for (const list of map.values()) list.sort((a, b) => order.indexOf(a.kind) - order.indexOf(b.kind));
    return map;
  }, [isMobile, viewMonth, filtered, blackouts, periodMarks, pendingShown, q]);

  // 모바일 요약 카드도 보기 탭대로 거른다. 전체면 거르지 않음(null)
  const summaryFilter = useMemo(() => {
    if (view === "ALL") return null;
    const eventIds = new Set(filtered.filter((e) => e.source === "ADMIN_EVENT").map((e) => e.id));
    const leave = (l: { employeeId: number; departmentId: number | null }) => {
      if (view === "DEPARTMENT") return l.departmentId != null && deptIds.has(l.departmentId);
      if (view === "PERSONAL") return !!me && l.employeeId === me.id;
      return false;
    };
    return { leave, eventIds };
  }, [view, filtered, deptIds, me]);

  const focusedBlackouts = blackouts
    .filter((b) => b.startDate <= focused && b.endDate >= focused)
    .map((b) => b.name);
  const focusedPeriodMarks = periodMarks.filter((p) => p.date === focused).map((p) => p.title);
  // 휴대폰 요약에도 그날 휴직 시작·종료를 넣는다(달력 점과 같은 목록: 보기 탭·이름 검색 반영, 2026-11-20 사용자 요청)
  const focusedAbsences = filtered
    .filter((e) => e.source === "ABSENCE" && e.start === focused && (!q || e.title.includes(q)))
    .map((e) => ({
      id: e.id,
      title: e.title,
      colorHex: e.colorHex,
      departmentName: deptNameById.get(e.departmentId ?? -1),
    }));

  // 데스크톱 달력 아래 색 설명: 지금 보이는 막대만(휴가는 종류 색으로 찾고, 같은 색 종류는 한 줄로)
  const { data: leaveTypes = [] } = useQuery({
    queryKey: ["leaveTypes", "active"],
    queryFn: leaveApi.activeTypes,
    enabled: !isMobile,
  });
  const legend = useMemo<LegendItem[]>(() => {
    const items: LegendItem[] = [];
    const shown = filtered.filter((e) => e.source === "HOLIDAY" || !q || e.title.includes(q));
    const leaveColors = new Set([
      ...shown.filter((e) => e.source === "LEAVE_REQUEST").map((e) => e.colorHex.toLowerCase()),
      ...pendingShown.map((p) => p.request.leaveTypeColor.toLowerCase()),
    ]);
    const byColor = new Map<string, string[]>();
    for (const t of leaveTypes) {
      const color = t.colorHex.toLowerCase();
      if (leaveColors.has(color)) byColor.set(color, [...(byColor.get(color) ?? []), t.name]);
    }
    byColor.forEach((names, color) => items.push({ color, label: names.join("·") }));
    // 내 결재 대기: 막대와 같은 흰 바탕 + 점선 테두리(날짜 고르기 창 범례와 같은 이름)
    if (pendingShown.length > 0) items.push({ color: "pending", label: PENDING_LEGEND_LABEL, pending: true });
    // 휴직(2026-11-20): 시작일·종료일 하루짜리 회색 표시
    const absence = shown.find((e) => e.source === "ABSENCE");
    if (absence) items.push({ color: absence.colorHex, label: "휴직" });
    if (shown.some((e) => e.source === "ADMIN_EVENT")) items.push({ color: "#94a3b8", label: "일정" });
    if (blackouts.some((b) => b.startDate <= range.end && b.endDate >= range.start)) {
      items.push({ color: HOLIDAY_COLOR, label: "연차 제한" });
    }
    if (shown.some((e) => e.source === "HOLIDAY")) items.push({ color: HOLIDAY_COLOR, label: "공휴일" });
    if (showPeriod && periodMarks.some((p) => p.date >= range.start && p.date <= range.end)) {
      items.push({ color: PERIOD_COLOR, label: "연차 갱신일 · 만료일" });
    }
    return items;
  }, [filtered, q, leaveTypes, blackouts, range, showPeriod, periodMarks, pendingShown]);

  /** 모바일 요약 카드 탭: 등록 일정은 데스크톱처럼 보기 창(고칠 수 있으면 거기서 수정), 그 밖은 그날 상세 */
  const onOpenSummaryItem = (eventId: string | null) => {
    const ev = eventId ? events.find((e) => e.id === eventId) : undefined;
    if (ev?.source === "ADMIN_EVENT") setViewing(ev);
    else setDetailDate(focused);
  };

  const onDatesSet = (arg: DatesSetArg) => {
    // 보이는 첫날 ~ 마지막 날(arg.end 는 다음 날 자정이라 1ms 앞). 서버는 끝 날짜를 포함한다
    const start = localDateString(arg.start);
    const end = localDateString(new Date(arg.end.getTime() - 1));
    setRange((prev) => (prev.start === start && prev.end === end ? prev : { start, end }));
    // 모바일 요약 카드: 다른 달로 넘기면 그 달의 오늘(없으면 1일)을 보여 준다
    const month = localDateString(arg.view.currentStart).slice(0, 7);
    setViewMonth(month);
    setFocused((prev) => {
      if (prev.slice(0, 7) === month) return prev;
      const today = todayString();
      return today.slice(0, 7) === month ? today : `${month}-01`;
    });
  };

  /** 등록 일정을 누르면 누구나 보기 창(제목·날짜·참석 대상·상세 내용). 고칠 수 있으면 보기 창의 "수정"으로 수정 창 */
  const onEventClick = (arg: EventClickArg) => {
    // 내 결재 대기 막대는 그날을 누른 것처럼 그날 상세(상세 창에 내 결재 대기 신청도 나온다)
    if (arg.event.extendedProps.pending) {
      setDetailDate(dayCellAt(arg.jsEvent.clientX, arg.jsEvent.clientY) ?? arg.event.startStr.slice(0, 10));
      return;
    }
    const ev = events.find((e) => e.id === arg.event.id);
    if (ev?.source === "ADMIN_EVENT") setViewing(ev);
  };

  // 날짜 상세·모바일 요약 카드(calendarDay)도 일정을 보여 준다
  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: ["calendarEvents"] });
    void qc.invalidateQueries({ queryKey: ["calendarDay"] });
  };

  // 보기 탭(전체·일정·부서·개인)과 부서 탭의 표시할 부서: 데스크톱·모바일 같이 쓴다(대시보드 "팀 캘린더 보기"는 ?view=department 로 연다)
  const viewTabs = (
    <div className="flex w-fit gap-1 rounded-lg bg-muted p-1" role="group" aria-label="보기">
      {VIEW_TABS.map((t) => (
        <button
          key={t.key}
          type="button"
          aria-pressed={view === t.key}
          onClick={() => setView(t.key)}
          className={cn(
            "rounded-md px-3 py-1.5 text-sm font-medium transition-colors",
            view === t.key ? "bg-background shadow-sm" : "text-muted-foreground",
          )}
        >
          {t.label}
        </button>
      ))}
    </div>
  );
  const deptPicker =
    view === "DEPARTMENT" && deptChain.length > 0 && (
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm" role="group" aria-label="표시할 부서">
        <span className="text-muted-foreground">표시할 부서</span>
        {deptChain.map((d, i) => (
          <label key={d.id} className="flex cursor-pointer items-center gap-1.5">
            <input
              type="checkbox"
              className="h-4 w-4"
              checked={deptIds.has(d.id)}
              onChange={() => toggleDept(d.id)}
            />
            {d.name}
            {i === 0 && <span className="text-xs text-muted-foreground">(내 부서)</span>}
            {d.lower && <span className="text-xs text-muted-foreground">(하위)</span>}
          </label>
        ))}
      </div>
    );

  return (
    <div className={cn("space-y-6", isMobile && panelOpen && "pb-48")}>
      {isMobile ? (
        <>
          <div className="space-y-2">
            {viewTabs}
            {deptPicker}
          </div>
          <MobileMonthView
            month={viewMonth}
            focused={focused}
            picking={picking}
            pickSpans={picking ? spans : []}
            marks={marks}
            holidayNames={holidayNames}
            query={query}
            onQueryChange={setQuery}
            onMonthChange={changeMobileMonth}
            onToday={goToday}
            onSelectDate={onMobileSelect}
            onLongPress={(date, x, y) => setMenu({ date, x, y })}
          />
          <MobileDaySummary
            date={focused}
            filter={summaryFilter}
            canApply={canApply}
            applyLabel={ENTRY_MODES.find((m) => m.key === mode)?.label}
            query={query}
            blackoutNames={focusedBlackouts}
            periodNames={focusedPeriodMarks}
            absences={focusedAbsences}
            onApply={applyFrom}
            onOpenItem={onOpenSummaryItem}
          />
        </>
      ) : (
        <>
          {/* 제목과 보기 탭을 한 줄에. 사용법은 물음표에 올리면 보인다 */}
          <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
            <h1 className="flex items-center gap-2 text-xl font-bold">
              <CalendarDays className="h-5 w-5 text-muted-foreground" />
              캘린더
            </h1>
            {viewTabs}
            <span
              className="ml-auto text-muted-foreground"
              title={[
                "전사 휴가 현황과 일정을 확인합니다.",
                "",
                "클릭 = 날짜 넣기 / 빼기",
                "Shift + 클릭 = 마지막으로 누른 날짜부터 이 날짜까지 한 번에 고르기",
                "Ctrl(맥 ⌘) + 클릭 = 그냥 클릭과 같음(날짜 넣기 / 빼기)",
                `우클릭 = ${ENTRY_MODES.find((m) => m.key === mode)?.menuLabel ?? "이 날짜로 신청하기"} · 일정 상세보기`,
                "← / → = 이전 달 / 다음 달",
                "Esc = 입력 창 닫기",
                ...(canManage ? ["", "일정 추가는 날짜를 누른 뒤 창 제목에서 \"일정 추가\"를 고르세요."] : []),
              ].join("\n")}
            >
              <CircleHelp className="h-5 w-5" aria-label="캘린더 사용법" />
            </span>
          </div>

          <Card>
            <CardContent className="p-3 sm:p-4">
              {/* 고른 날짜를 한 번에 비운다. 날짜만 비우고 신청 창(고른 종류·사유)은 그대로 둔다(2026-10-22 사용자 요청), 창을 닫는 것은 창의 취소다. 툴바에 끼우지 않고 화면 위 가운데에 버튼 하나만 떠서
                  위에서 내려온다(2026-10-21 사용자 요청). 바탕을 가리지 않아 달력은 그대로 누를 수 있다 */}
              {dates.length > 0 && (
                <Button
                  variant="outline"
                  className="fixed left-1/2 top-20 z-30 -translate-x-1/2 rounded-full bg-background shadow-lg duration-200 animate-in fade-in slide-in-from-top-4"
                  onClick={() => selector.clear()}
                >
                  <X className="h-4 w-4" /> 전체 취소
                </Button>
              )}
              {/* 달력 툴바: 왼쪽 달·이동, 오른쪽 표시할 부서·이름 찾기 */}
              <div className="flex flex-wrap items-center gap-3 px-1 pb-3">
                <h2 className="min-w-[8.5rem] text-lg font-bold tabular-nums">
                  {viewYear}년 {viewMonthNumber}월
                </h2>
                <div className="flex items-center">
                  <Button variant="ghost" size="icon" className="h-8 w-8" aria-label="이전 달" onClick={() => moveMonth(-1)}>
                    <ChevronLeft className="h-4 w-4" />
                  </Button>
                  <Button variant="ghost" size="icon" className="h-8 w-8" aria-label="다음 달" onClick={() => moveMonth(1)}>
                    <ChevronRight className="h-4 w-4" />
                  </Button>
                </div>
                <Button size="sm" className="h-8 bg-slate-500 px-3 text-white hover:bg-slate-600" onClick={goTodayDesktop}>
                  오늘
                </Button>
                <div className="ml-auto flex flex-wrap items-center gap-2">
                  {view === "DEPARTMENT" && deptChain.length > 0 && (
                    <DeptDropdown chain={deptChain} selected={deptIds} onToggle={toggleDept} />
                  )}
                  <div className="relative w-56">
                    <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
                    <Input
                      value={query}
                      onChange={(e) => setQuery(e.target.value)}
                      placeholder="이름으로 찾기"
                      aria-label="이름으로 찾기"
                      className="pl-9 pr-9"
                    />
                    {query && (
                      <button
                        type="button"
                        onClick={() => setQuery("")}
                        aria-label="검색어 지우기"
                        className="absolute right-2 top-1/2 flex h-6 w-6 -translate-y-1/2 items-center justify-center rounded text-muted-foreground hover:bg-accent"
                      >
                        <X className="h-4 w-4" />
                      </button>
                    )}
                  </div>
                </div>
              </div>
              {/* 달력 안의 클릭·우클릭을 모아 받는 감싸개일 뿐 그 자체는 누르는 요소가 아니다(role="presentation") */}
              <div
                role="presentation"
                onContextMenu={onContextMenu}
                onClickCapture={onClickCapture}
                // Shift+클릭으로 기간을 고를 때 브라우저가 달력 글자를 드래그 선택(파랗게 칠함)하지 않게
                onMouseDown={(e) => e.shiftKey && e.preventDefault()}
                ref={boardRef}
                className="calendar-equal-rows calendar-board"
                style={{ "--calendar-row-height": `${rowHeight}px` } as React.CSSProperties}
              >
                <FullCalendar
                  ref={calendarRef}
                  plugins={[dayGridPlugin, interactionPlugin]}
                  initialView="dayGridMonth"
                  initialDate={`${viewMonth}-01`}
                  locale="ko"
                  // 일정이 많은 주만 칸이 높아지지 않게 모든 주의 칸 높이를 같게 두고, 그 달에 있는 주만 그린다(4~6주).
                  // 일정이 3개를 넘는 칸은 우선순위 앞의 2개 + 셋째 줄에 "+N개 더보기"
                  contentHeight={calendarContentHeight(weeks, rowHeight)}
                  expandRows
                  fixedWeekCount={false}
                  // 달 이동·오늘은 위 툴바가 한다
                  headerToolbar={false}
                  // 날짜 숫자만("1일" → "1")
                  dayCellContent={(arg) => String(arg.date.getDate())}
                  events={calendarEvents}
                  // 내 결재 대기 막대는 글 앞에 "대기" 표시(날짜 고르기 창과 같음). 나머지는 기본 모양
                  eventContent={renderPendingEventContent}
                  datesSet={onDatesSet}
                  eventClick={onEventClick}
                  // 등록 일정은 마우스를 올리면 시각·등록한 사람이 보인다(2026-10-21 사용자 요청, 시각은 V30). 그 밖은 제목 전체
                  eventDidMount={(arg) => {
                    const p = arg.event.extendedProps;
                    arg.el.title = [
                      arg.event.title,
                      p.pending ? PENDING_LEGEND_LABEL : "",
                      p.timeText ? `시각: ${p.timeText}` : "",
                      p.createdByName ? `등록: ${p.createdByName}` : "",
                    ]
                      .filter(Boolean)
                      .join("\n");
                  }}
                  dateClick={onDateClick}
                  dayCellClassNames={(arg) => (holidays.has(localDateString(arg.date)) ? ["fc-holiday"] : [])}
                  dayMaxEventRows={dayMaxRows(rowHeight)}
                  eventOrder="priority,start,-duration,allDay,title"
                  moreLinkContent={(arg) => `+${arg.num}개 더보기`}
                />
              </div>
              <CalendarLegend
                items={legend}
                caption={`${VIEW_TABS.find((t) => t.key === view)?.label ?? "전체"} 캘린더 · ${weeks}주`}
              />
            </CardContent>
          </Card>
        </>
      )}

      {menu && (
        <DayContextMenu
          key={`${menu.date}-${menu.x}-${menu.y}`}
          target={menu}
          canApply={canApply}
          applyLabel={ENTRY_MODES.find((m) => m.key === mode)?.menuLabel}
          onApply={applyFrom}
          onDetail={(date) => {
            setMenu(null);
            setDetailDate(date);
          }}
          onClose={() => setMenu(null)}
        />
      )}

      {detailDate && (
        <DayDetailDialog
          date={detailDate}
          absences={events
            .filter((e) => e.source === "ABSENCE" && e.start === detailDate)
            .map((e) => ({
              id: e.id,
              title: e.title,
              colorHex: e.colorHex,
              departmentName: deptNameById.get(e.departmentId ?? -1),
            }))}
          canApply={canApply}
          applyLabel={ENTRY_MODES.find((m) => m.key === mode)?.menuLabel}
          onApply={applyFrom}
          onClose={() => setDetailDate(null)}
        />
      )}

      {panelOpen && mode === "LEAVE" && (
        <LeaveEntryPanel
          spans={spans}
          heading={modeSelect}
          variant={isMobile ? "sheet" : "floating"}
          hidden={picking}
          onChangeDates={isMobile ? startPicking : undefined}
          onClose={closePanel}
          onSaved={onLeaveSaved}
          onPartialChange={onPartialChange}
          onAutoDates={selector.setDates}
        />
      )}
      {panelOpen && mode === "REGISTER" && (
        <RegisterEntryPanel
          spans={spans}
          heading={modeSelect}
          variant={isMobile ? "sheet" : "floating"}
          hidden={picking}
          onChangeDates={isMobile ? startPicking : undefined}
          onClose={closePanel}
          onSaved={onLeaveSaved}
          onPartialChange={onPartialChange}
          onAutoDates={selector.setDates}
        />
      )}
      {panelOpen && mode === "BLACKOUT" && (
        <BlackoutEntryPanel
          spans={spans}
          heading={modeSelect}
          variant={isMobile ? "sheet" : "floating"}
          hidden={picking}
          onChangeDates={isMobile ? startPicking : undefined}
          onClose={closePanel}
          onSaved={closePanel}
        />
      )}
      {panelOpen && mode === "EVENT" && (
        <EventEntryPanel
          spans={spans}
          heading={modeSelect}
          variant={isMobile ? "sheet" : "floating"}
          hidden={picking}
          onChangeDates={isMobile ? startPicking : undefined}
          onClose={closePanel}
          onSaved={() => {
            closePanel();
            invalidate();
          }}
        />
      )}

      {picking && (
        <div className="fixed inset-x-0 bottom-0 z-40 space-y-2 border-t bg-background p-4 shadow-xl">
          <p className="text-sm font-medium">
            {dates.length > 0 ? formatSpans(spans) : "달력에서 날짜를 누르세요"}
            {spans.length > 1 && <span className="ml-1 text-xs text-muted-foreground">({spans.length}건)</span>}
          </p>
          <p className="text-xs text-muted-foreground">
            {partial
              ? "반차·시간차는 날짜 하나를 누르세요."
              : "누를 때마다 날짜를 넣고 뺍니다. 떨어진 날짜는 나눠서 따로 저장됩니다."}
          </p>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={cancelPicking}>
              취소
            </Button>
            <Button onClick={finishPicking} disabled={dates.length === 0}>
              완료
            </Button>
          </div>
        </div>
      )}

      {viewing && (
        <EventViewDialog
          event={viewing}
          onClose={() => setViewing(null)}
          onEdit={() => {
            setEditing(viewing);
            setViewing(null);
          }}
        />
      )}

      {editing && (
        <EventDialog
          event={editing}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            invalidate();
          }}
          // 삭제는 안내 창(메일 없이 삭제 / 메일 발송)을 거쳐 EventDialog 가 한다
          onDeleted={() => {
            setEditing(null);
            invalidate();
          }}
        />
      )}
    </div>
  );
}
