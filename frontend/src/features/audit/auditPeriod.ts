/**
 * 이벤트 로그 조회 기간 계산과 검사. 서버(AuditLogPeriod)와 같은 규칙·문장을 쓴다:
 * 처음 값은 최근 6개월(오늘 포함), 시작일 ≤ 종료일, 한 번에 1년까지(시작일 ≥ 종료일 − 1년 + 1일), 연도 1900~9999.
 * 날짜는 "YYYY-MM-DD" 글자 그대로 계산한다(Date 를 거치면 시간대에 따라 하루가 밀릴 수 있다).
 */

const MIN_YEAR = 1900;
const MAX_YEAR = 9999;

export const PERIOD_MESSAGES = {
  missing: "시작일과 종료일을 모두 입력해 주세요.",
  reversed: "시작일이 종료일보다 늦습니다.",
  tooLong: "한 번에 볼 수 있는 기간은 1년까지입니다.",
  yearRange: `기간은 ${MIN_YEAR}년부터 ${MAX_YEAR}년 사이로 입력해 주세요.`,
} as const;

const pad = (n: number, width = 2) => String(n).padStart(width, "0");

function parse(date: string): { y: number; m: number; d: number } | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
  if (!match) return null;
  return { y: Number(match[1]), m: Number(match[2]), d: Number(match[3]) };
}

function format(y: number, m: number, d: number): string {
  return `${pad(y, 4)}-${pad(m)}-${pad(d)}`;
}

function daysInMonth(y: number, m: number): number {
  return new Date(Date.UTC(y, m, 0)).getUTCDate();
}

/** 하루 뒤. 달·해가 넘어가면 다음 달 1일 */
function nextDay(date: string): string {
  const p = parse(date)!;
  if (p.d < daysInMonth(p.y, p.m)) return format(p.y, p.m, p.d + 1);
  return p.m < 12 ? format(p.y, p.m + 1, 1) : format(p.y + 1, 1, 1);
}

/** n개월 앞. 그달에 없는 날이면 그달 마지막 날(서버 LocalDate.minusMonths 와 같다: 3월 31일 − 1개월 = 2월 28일) */
function minusMonths(date: string, months: number): string {
  const p = parse(date)!;
  const index = p.y * 12 + (p.m - 1) - months;
  const y = Math.floor(index / 12);
  const m = (index % 12) + 1;
  return format(y, m, Math.min(p.d, daysInMonth(y, m)));
}

/** 종료일 기준 최근 n개월의 시작일(종료일 − n개월 + 1일). 12개월 = 최근 1년 */
export function startOfLastMonths(to: string, months: number): string {
  return nextDay(minusMonths(to, months));
}

/** 그해 1월 1일 ~ 12월 31일 */
export function wholeYear(year: number): { from: string; to: string } {
  return { from: format(year, 1, 1), to: format(year, 12, 31) };
}

/** 기간이 서버 규칙에 맞으면 null, 아니면 서버와 같은 문장 */
export function periodError(from: string, to: string): string | null {
  const start = parse(from);
  const end = parse(to);
  if (!start || !end) return PERIOD_MESSAGES.missing;
  if ([start.y, end.y].some((y) => y < MIN_YEAR || y > MAX_YEAR)) return PERIOD_MESSAGES.yearRange;
  // "YYYY-MM-DD" 네 자리 연도는 글자 순서가 날짜 순서다
  if (from > to) return PERIOD_MESSAGES.reversed;
  if (from < startOfLastMonths(to, 12)) return PERIOD_MESSAGES.tooLong;
  return null;
}
