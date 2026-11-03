import { useCallback, useRef, useState } from "react";

/** 날짜는 모두 "YYYY-MM-DD" 문자열로 다룬다(시간대에 따라 하루씩 밀리지 않도록 UTC 기준 계산). */
const WEEKDAYS = ["일", "월", "화", "수", "목", "금", "토"];

function toUtc(date: string): Date {
  return new Date(`${date}T00:00:00Z`);
}

export function addDays(date: string, days: number): string {
  const d = toUtc(date);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

export function isWeekend(date: string): boolean {
  const dow = toUtc(date).getUTCDay();
  return dow === 0 || dow === 6;
}

/** 요일 번호: 0 = 일요일 … 6 = 토요일 */
export function weekdayIndex(date: string): number {
  return toUtc(date).getUTCDay();
}

export function weekdayLabel(date: string): string {
  return WEEKDAYS[weekdayIndex(date)];
}

/** "2026-10-05 (월)" */
export function formatDateWithWeekday(date: string): string {
  return `${date} (${weekdayLabel(date)})`;
}

/** "2026년 10월 5일 (월)" */
export function formatKoreanDate(date: string): string {
  const [y, m, d] = date.split("-").map(Number);
  return `${y}년 ${m}월 ${d}일 (${weekdayLabel(date)})`;
}

// 오늘·로컬 날짜는 다른 화면도 쓰므로 lib/dateFormat 에 둔다
export { localDateString, todayString } from "@/lib/dateFormat";

/** "YYYY-MM" 달을 delta 만큼 옮긴다("2026-12", 1 → "2027-01"). */
export function shiftMonth(month: string, delta: number): string {
  const [y, m] = month.split("-").map(Number);
  const d = new Date(Date.UTC(y, m - 1 + delta, 1));
  return d.toISOString().slice(0, 7);
}

/**
 * 월 격자에 그릴 날짜들: 그 달 1일이 있는 주의 일요일부터 말일이 있는 주의 토요일까지(필요한 주 수만큼).
 * 앞뒤 달 날짜도 칸을 채우려고 포함한다.
 */
export function monthGridDates(month: string): string[] {
  const first = `${month}-01`;
  const start = addDays(first, -toUtc(first).getUTCDay());
  const last = addDays(`${shiftMonth(month, 1)}-01`, -1);
  const end = addDays(last, 6 - toUtc(last).getUTCDay());
  const dates: string[] = [];
  for (let d = start; d <= end; d = addDays(d, 1)) dates.push(d);
  return dates;
}

/** 달력에서 고른 날짜들(정렬, 중복 없음). 이어진 묶음마다 신청 한 건이 된다(lib/dateSpans) */
export type DateSelection = string[];

export type ToggleResult = { ok: true; dates: DateSelection } | { ok: false; message: string };

export const NOT_WORKDAY_MESSAGE = "휴가는 근무일만 고를 수 있습니다(주말·공휴일 제외).";
export const PARTIAL_ONE_DAY_MESSAGE = "반차·시간차는 하루만 신청할 수 있습니다.";

/**
 * 날짜 클릭 규칙(윈도우의 Ctrl+클릭과 같은 개념, 2026-10-14). 그냥 클릭과 Ctrl+클릭이 같다.
 * Shift+클릭은 {@link addRange}(2026-10-20).
 * <ul>
 *   <li>누를 때마다 그 날짜를 넣고 뺀다</li>
 *   <li>하루만(반차·시간차): 누른 날짜 하나로 바꾼다. 이미 고른 그 날을 다시 누르면 뺀다</li>
 *   <li>고를 수 없는 날(휴가는 주말·공휴일)은 넣지 않고 안내한다. 빼기는 언제나 된다</li>
 * </ul>
 */
export function toggleDate(
  prev: DateSelection,
  date: string,
  single: boolean,
  canPick: (date: string) => boolean,
): ToggleResult {
  if (prev.includes(date)) return { ok: true, dates: prev.filter((d) => d !== date) };
  if (!canPick(date)) return { ok: false, message: NOT_WORKDAY_MESSAGE };
  return { ok: true, dates: single ? [date] : [...prev, date].sort() };
}

/**
 * Shift+클릭(2026-10-20): 기준점(앞서 누른 날짜)부터 누른 날짜까지 고를 수 있는 날을 모두 넣는다. 예: 14일 클릭 → Shift+17일 → 14~17일.
 * 이미 고른 날짜는 그대로 두고(빼지 않는다), 고를 수 없는 날(휴가는 주말·공휴일)은 건너뛴다. 하나도 없으면 안내한다.
 */
export function addRange(
  prev: DateSelection,
  anchor: string,
  date: string,
  canPick: (date: string) => boolean,
): ToggleResult {
  const [from, to] = anchor <= date ? [anchor, date] : [date, anchor];
  const added: string[] = [];
  for (let d = from; d <= to; d = addDays(d, 1)) {
    if (canPick(d)) added.push(d);
  }
  if (added.length === 0) return { ok: false, message: NOT_WORKDAY_MESSAGE };
  return { ok: true, dates: [...new Set([...prev, ...added])].sort() };
}

/**
 * 날짜 클릭 하나 처리: Shift 면 기준점부터 범위로 넣고, 아니면(그냥·Ctrl+클릭) 넣고 뺀다.
 * 기준점이 없거나(처음 누름) 하루만 고르는 종류(반차·시간차)면 Shift 도 그냥 클릭과 같다.
 */
export function clickDate(
  prev: DateSelection,
  anchor: string | null,
  date: string,
  options: { single: boolean; range: boolean },
  canPick: (date: string) => boolean,
): ToggleResult {
  if (options.range && !options.single && anchor && anchor !== date) return addRange(prev, anchor, date, canPick);
  return toggleDate(prev, date, options.single, canPick);
}

/** Shift·Ctrl(맥은 Cmd)을 누른 채 클릭했는지 */
export function hasModifier(e: { shiftKey: boolean; ctrlKey: boolean; metaKey: boolean }): boolean {
  return e.shiftKey || e.ctrlKey || e.metaKey;
}

/**
 * 화면 좌표 아래의 FullCalendar 날짜 칸. 여러 날에 걸친 막대(배경 강조 포함)는 시작 칸 안에 그려져 DOM 으로 올라가면
 * 시작 날짜가 나오므로, 포인터 바로 아래 칸을 찾는다.
 */
export function dayCellAt(x: number, y: number): string | null {
  const cell = document.elementsFromPoint(x, y).find((el) => el.matches(".fc-daygrid-day[data-date]"));
  return cell?.getAttribute("data-date") ?? null;
}

/**
 * Shift·Ctrl 을 누른 채 FullCalendar 날짜 칸을 클릭했으면 그 날짜와 범위 여부(Shift).
 * FullCalendar 는 Ctrl+클릭을 (맥의 우클릭으로 보고) dateClick 으로 주지 않아, 수정 키가 있는 클릭은 달력을 감싼 요소의
 * 클릭(캡처 단계)에서 직접 처리한다. 일정 막대·"+N개 더보기" 를 누른 것은 날짜 클릭이 아니라 넘긴다(배경 강조는 날짜 클릭).
 */
export function modifiedDateClick(e: React.MouseEvent): { date: string; range: boolean } | null {
  if (!hasModifier(e) || !(e.target instanceof Element)) return null;
  if (e.target.closest(".fc-event:not(.fc-bg-event), .fc-daygrid-more-link")) return null;
  const date = dayCellAt(e.clientX, e.clientY);
  return date ? { date, range: e.shiftKey } : null;
}

/** 선택 상태와 규칙을 묶은 훅. 규칙 위반이면 onReject 로 안내 문구를 넘긴다. */
export function useDateSelection(canPick: (date: string) => boolean, onReject: (message: string) => void) {
  const [dates, setDates] = useState<DateSelection>([]);
  // Shift+클릭의 기준점: 마지막으로 누른 날짜
  const anchor = useRef<string | null>(null);

  /**
   * 누른 날짜 넣기/빼기. range(Shift+클릭)면 기준점부터 누른 날까지 넣는다.
   * 바뀐 뒤 고른 날짜를 돌려준다(안 바뀌면 null)
   */
  const toggle = useCallback(
    (date: string, single: boolean, range = false): DateSelection | null => {
      const result = clickDate(dates, anchor.current, date, { single, range }, canPick);
      if (!result.ok) {
        onReject(result.message);
        return null;
      }
      anchor.current = date;
      setDates(result.dates);
      return result.dates;
    },
    [dates, canPick, onReject],
  );

  /** 그 날짜 하나로 새로 고른다(우클릭 "이 날짜로 신청하기", 모바일 "+ 신청"). */
  const startAt = useCallback(
    (date: string): boolean => {
      if (!canPick(date)) {
        onReject(NOT_WORKDAY_MESSAGE);
        return false;
      }
      anchor.current = date;
      setDates([date]);
      return true;
    },
    [canPick, onReject],
  );

  /** 하루만 신청하는 종류로 바꾸면 첫 날짜 하나만 남긴다. 줄였으면 true. */
  const keepFirst = useCallback((): boolean => {
    if (dates.length <= 1) return false;
    setDates([dates[0]]);
    return true;
  }, [dates]);

  const clear = useCallback(() => {
    anchor.current = null;
    setDates([]);
  }, []);

  return { dates, setDates, toggle, startAt, keepFirst, clear };
}
