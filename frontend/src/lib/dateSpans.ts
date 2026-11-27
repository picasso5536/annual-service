import { useEffect, useMemo, useRef } from "react";
import { useQueries } from "@tanstack/react-query";
import { holidayApi } from "@/api/holidays";
import { todayString } from "@/lib/dateFormat";

/**
 * 달력에서 여러 날짜를 골라 신청할 때의 묶음 규칙(2026-10-14 결정, docs/decisions/2026-10-14-multi-date-selection.md).
 * 고른 날짜는 이어진 묶음마다 신청(일정·금지 기간) 한 건이 된다. 날짜는 모두 "YYYY-MM-DD".
 */

/** 이어진 묶음 하나(양 끝 포함). 서버 DateSpan 과 같은 모양 */
export interface DateSpan {
  startDate: string;
  endDate: string;
}

function toUtc(date: string): Date {
  return new Date(`${date}T00:00:00Z`);
}

function nextDate(date: string): string {
  const d = toUtc(date);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().slice(0, 10);
}

export function isWeekendDate(date: string): boolean {
  const dow = toUtc(date).getUTCDay();
  return dow === 0 || dow === 6;
}

/**
 * 고른 날짜를 이어진 묶음으로 나눈다.
 *
 * @param bridge 두 날짜 사이에 이 날만 있으면 이어진 것으로 본다(휴가·금지 기간: 주말·공휴일). 일정은 비워 두어
 *               달력 날짜가 바로 이어져야 한 묶음이다
 */
export function groupDates(dates: Iterable<string>, bridge: (date: string) => boolean = () => false): DateSpan[] {
  const sorted = [...new Set(dates)].sort();
  const spans: DateSpan[] = [];
  for (const date of sorted) {
    const last = spans[spans.length - 1];
    if (last) {
      let d = nextDate(last.endDate);
      while (d < date && bridge(d)) d = nextDate(d);
      if (d === date) {
        last.endDate = date;
        continue;
      }
    }
    spans.push({ startDate: date, endDate: date });
  }
  return spans;
}

/** "10/11" (해가 바뀌는 선택이면 "2027/1/2") */
function short(date: string, withYear: boolean): string {
  const [y, m, d] = date.split("-").map(Number);
  return withYear ? `${y}/${m}/${d}` : `${m}/${d}`;
}

/**
 * 묶음 표시: "10/11 ~ 10/13, 10/15". 올해가 아닌 날짜가 섞이면 연도를 붙인다.
 */
export function formatSpans(spans: DateSpan[], today: string = todayString()): string {
  const thisYear = today.slice(0, 4);
  const withYear = spans.some((s) => s.startDate.slice(0, 4) !== thisYear || s.endDate.slice(0, 4) !== thisYear);
  return spans
    .map((s) =>
      s.startDate === s.endDate
        ? short(s.startDate, withYear)
        : `${short(s.startDate, withYear)} ~ ${short(s.endDate, withYear)}`,
    )
    .join(", ");
}

/** 미리보기 쿼리 문자열: "2026-10-11~2026-10-13" */
export function spanParam(s: DateSpan): string {
  return s.startDate === s.endDate ? s.startDate : `${s.startDate}~${s.endDate}`;
}

/**
 * 고른 날짜들의 연도(앞뒤 하루 포함, 묶음 사이 공휴일을 보려고)에 해당하는 공휴일. 보이는 달 밖의 날짜를 묶을 때도 쓴다.
 */
export function useHolidaySet(dates: string[]): Set<string> {
  return useHolidayStatus(dates).holidays;
}

/** 공휴일과 불러온 상태. 공휴일로 일수를 셀 때 아직 못 받았거나 실패한 연도를 근무일로 세지 않도록 쓴다 */
export interface HolidayStatus {
  holidays: Set<string>;
  /** 필요한 연도를 모두 받았다(연도가 없으면 true) */
  ready: boolean;
  /** 한 번도 받지 못하고 실패한 연도가 있다 */
  failed: boolean;
}

/** {@link useHolidaySet} 과 같은 공휴일에 불러온 상태(ready·failed)를 더한 것. 같은 쿼리 키라 캐시를 함께 쓴다 */
export function useHolidayStatus(dates: string[]): HolidayStatus {
  const years = useMemo(() => {
    const set = new Set<number>();
    for (const d of dates) set.add(Number(d.slice(0, 4)));
    return [...set].sort();
  }, [dates]);
  const results = useQueries({
    queries: years.map((year) => ({
      queryKey: ["holidays", year],
      queryFn: () => holidayApi.list(year),
      staleTime: 10 * 60_000,
    })),
  });
  const key = results.map((r) => r.dataUpdatedAt).join(",");
  const holidays = useMemo(
    () => new Set(results.flatMap((r) => r.data ?? []).map((h) => h.date)),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [key],
  );
  // 다시 받다가 실패해도 이전에 받은 공휴일이 있으면 그것으로 센다
  const ready = results.every((r) => r.data !== undefined);
  const failed = results.some((r) => r.data === undefined && r.isError);
  return { holidays, ready, failed };
}

/** start 부터 근무일(주말·공휴일 제외) count 일. start 가 쉬는 날이면 그다음 근무일부터 센다(예: 금요일부터 3일 → 금·월·화) */
export function workdaysFrom(start: string, count: number, holidays: Set<string>): string[] {
  const days: string[] = [];
  for (let d = start; days.length < count; d = nextDate(d)) {
    if (!isWeekendDate(d) && !holidays.has(d)) days.push(d);
  }
  return days;
}

/**
 * start 부터 달력 count 일(주말·공휴일 포함) 전부. 달력일 기준 규정은 주말·공휴일도 일수로 세므로 끝이 주말이어도
 * 그날까지 고른다(수부터 5일 → 수~일). 예전에는 근무일만 골라 수~금으로 보여 주말이 빠진 것처럼 오해할 수 있었다
 * (2026-10-26 사용자 피드백 C-03). 서버는 시작일만 근무일인지 본다.
 */
export function calendarDaysFrom(start: string, count: number): string[] {
  const days: string[] = [];
  let d = start;
  for (let i = 0; i < count; i++, d = nextDate(d)) days.push(d);
  return days;
}

/**
 * 묶음들의 일수 합: 달력일 기준은 양 끝 포함 달력 일수, 근무일 기준은 주말·공휴일을 뺀 일수.
 * 서버 WorkdayCalculator(countCalendarDays, 근무일 셈)와 같은 셈이다.
 */
export function spanDays(spans: DateSpan[], calendarDays: boolean, holidays: Set<string>): number {
  let total = 0;
  for (const s of spans) {
    for (let d = s.startDate; d <= s.endDate; d = nextDate(d)) {
      if (calendarDays || (!isWeekendDate(d) && !holidays.has(d))) total++;
    }
  }
  return total;
}

/** 달력에서 고르기 창의 규정 자동 선택: 규정 이름, 고를 일수, 달력일 기준인지 */
export interface RuleAutoFill {
  name: string;
  days: number;
  calendarDays: boolean;
}

/** 고른 경조사·공가 규정 → 달력 창 자동 선택. 1일 미만(반일) 규정은 하루만 고르므로 없음 */
export function ruleAutoFill(
  rule: { name: string; days: number; dayBasis?: string } | undefined,
): RuleAutoFill | undefined {
  if (!rule || rule.days < 1) return undefined;
  return { name: rule.name, days: Math.floor(rule.days), calendarDays: rule.dayBasis === "CALENDAR_DAYS" };
}

/** 규정 자동 선택으로 고를 날짜: 근무일 기준은 근무일 N일, 달력일 기준은 달력 N일 */
export function ruleDatesFrom(start: string, fill: RuleAutoFill, holidays: Set<string>): string[] {
  return fill.calendarDays ? calendarDaysFrom(start, fill.days) : workdaysFrom(start, fill.days, holidays);
}

/**
 * 경조사·공가 규정을 고르면 시작일부터 규정 일수만큼 근무일을 자동으로 고른다(2026-10-21 사용자 요청).
 * 달력일 기준 규정은 주말·공휴일도 일수로 세어 시작일부터 달력 N일을 주말·공휴일까지 모두 고른다(2026-10-23, 10-26).
 * 처음 한 번만이다: 그 뒤 사용자가 날짜를 고쳤으면 규정을 바꿔도 건드리지 않는다(자동으로 고른 그대로일 때만 다시 고른다).
 * 1일 미만 규정(반일)은 하루 신청이라 손대지 않는다.
 * 규정을 먼저 고르고 날짜를 나중에 하루 고른 경우에도 그날부터 채운다(2026-11-09).
 *
 * @param ruleKey 고른 규정(바뀔 때만 동작)
 * @param apply   고른 날짜와 묶음을 호출하는 쪽 상태에 넣는다
 */
export function useSpecialRuleAutoDates(
  start: string,
  ruleKey: string,
  ruleDays: number | undefined,
  spans: DateSpan[],
  apply: ((dates: string[], spans: DateSpan[]) => void) | undefined,
  calendarDays = false,
) {
  const holidays = useHolidaySet(start ? [start, `${Number(start.slice(0, 4)) + 1}-01-01`] : []);
  const latest = useRef({ start, ruleDays, spans, apply, holidays, calendarDays });
  latest.current = { start, ruleDays, spans, apply, holidays, calendarDays };
  /** 지난번 자동으로 고른 묶음(없으면 아직 자동으로 고른 적 없음) */
  const autoKey = useRef<string | null>(null);
  /** force: 사용자가 고친 날짜인지 보지 않고 채운다(날짜를 새로 고른 경우) */
  const fill = (force: boolean) => {
    const { start: from, ruleDays: days, spans: current, apply: set, holidays: off, calendarDays: calendar } =
      latest.current;
    if (!ruleKey || !from || !set || days === undefined || days < 1) return;
    const currentKey = JSON.stringify(current);
    if (!force && autoKey.current !== null && autoKey.current !== currentKey) return; // 사용자가 고친 날짜는 그대로
    const dates = calendar
      ? calendarDaysFrom(from, Math.floor(days))
      : workdaysFrom(from, Math.floor(days), off);
    if (dates.length === 0) return;
    const next = groupDates(dates, (d) => isWeekendDate(d) || off.has(d));
    autoKey.current = JSON.stringify(next);
    if (autoKey.current !== currentKey) set(dates, next);
  };
  useEffect(() => fill(false), [ruleKey]);

  // 규정을 먼저 고르고 날짜를 나중에 고른 경우(2026-11-09 사용자 요청): 날짜가 없다가 하루를 고르면 그날부터 규정 일수만큼 채운다.
  // 여러 날을 직접 고른 것은 그대로 둔다(규정보다 적게 쓰려는 것일 수 있다)
  const prevStart = useRef(start);
  useEffect(() => {
    const was = prevStart.current;
    prevStart.current = start;
    if (was || !start) return;
    const current = latest.current.spans;
    if (current.length !== 1 || current[0].startDate !== current[0].endDate) return;
    fill(true);
  }, [start]);
}
