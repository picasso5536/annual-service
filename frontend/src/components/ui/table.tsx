import * as React from "react";
import { ArrowDown, ArrowUp, ArrowUpDown } from "lucide-react";
import { cn } from "@/lib/utils";
import type { SortState } from "@/lib/useTableSort";

const Table = React.forwardRef<
  HTMLTableElement,
  React.HTMLAttributes<HTMLTableElement> & {
    /** 표를 감싼 스크롤 상자에 더할 클래스(예: TABLE_SCROLL_BOX 로 높이 제한) */
    containerClassName?: string;
  }
>(
  ({ className, containerClassName, ...props }, ref) => (
    <div className={cn("relative w-full overflow-x-auto", containerClassName)}>
      <table ref={ref} className={cn("w-full caption-bottom text-sm", className)} {...props} />
    </div>
  ),
);
Table.displayName = "Table";

/**
 * 표 제목 줄 색: 주 색(#5048e5 계열)을 옅게 깐 바탕 + 주 색 글씨(2026-10-21 사용자 요청: 처음엔 진한 바탕 + 흰 글씨였다가
 * 어색하다고 해서 연하게). 따로 만든 표(대시보드·금지 기간 창)도 이 값을 쓴다. 정렬 버튼의 마우스 올림은 주 색을 조금 더 깐다.
 * 바탕은 칸(th)마다 칠하고 첫·끝 칸의 위 모서리를 카드(rounded-xl, 테두리 1px)와 같게 둥글린다: 표가 카드 맨 위에 붙어도
 * 제목 줄이 카드의 둥근 모서리와 테두리를 덮지 않게(2026-10-21 사용자 요청).
 */
const TABLE_HEADER_ROW = "bg-primary/10 text-primary";

const TableHeader = React.forwardRef<HTMLTableSectionElement, React.HTMLAttributes<HTMLTableSectionElement>>(
  ({ className, ...props }, ref) => (
    <thead
      ref={ref}
      className={cn(
        "[&_tr]:border-b [&_tr]:border-primary/20 [&_tr:hover]:bg-transparent",
        "[&_th]:bg-primary/10 [&_th]:text-primary",
        "[&_tr:first-child>th:first-child]:rounded-tl-[11px] [&_tr:first-child>th:last-child]:rounded-tr-[11px]",
        "[&_button]:text-primary [&_button:hover]:bg-primary/10 [&_button:hover]:text-primary",
        className,
      )}
      {...props}
    />
  ),
);
TableHeader.displayName = "TableHeader";

const TableBody = React.forwardRef<HTMLTableSectionElement, React.HTMLAttributes<HTMLTableSectionElement>>(
  ({ className, ...props }, ref) => (
    <tbody ref={ref} className={cn("[&_tr:last-child]:border-0", className)} {...props} />
  ),
);
TableBody.displayName = "TableBody";

const TableRow = React.forwardRef<HTMLTableRowElement, React.HTMLAttributes<HTMLTableRowElement>>(
  ({ className, ...props }, ref) => (
    <tr
      ref={ref}
      className={cn("border-b transition-colors hover:bg-muted/50 data-[state=selected]:bg-muted", className)}
      {...props}
    />
  ),
);
TableRow.displayName = "TableRow";

const TableHead = React.forwardRef<HTMLTableCellElement, React.ThHTMLAttributes<HTMLTableCellElement>>(
  ({ className, ...props }, ref) => (
    <th
      ref={ref}
      className={cn("h-10 px-3 text-left align-middle font-medium text-muted-foreground whitespace-nowrap", className)}
      {...props}
    />
  ),
);
TableHead.displayName = "TableHead";

/**
 * 눌러서 정렬하는 열 제목(useTableSort 와 함께 사용). 정렬 중인 열은 ↑(오름차순)/↓(내림차순), 나머지는 흐린 ↕.
 */
function SortableTableHead<K extends string>({
  sortKey,
  sort,
  onSort,
  className,
  children,
}: {
  sortKey: K;
  sort: SortState<K> | null;
  onSort: (key: K) => void;
  className?: string;
  children: React.ReactNode;
}) {
  const active = sort?.key === sortKey ? sort.dir : null;
  const Icon = active === "asc" ? ArrowUp : active === "desc" ? ArrowDown : ArrowUpDown;
  return (
    <TableHead
      className={className}
      aria-sort={active === "asc" ? "ascending" : active === "desc" ? "descending" : "none"}
    >
      <button
        type="button"
        className={cn(
          "-mx-1 inline-flex items-center gap-1 rounded px-1 py-0.5 hover:bg-muted hover:text-foreground",
          active && "text-foreground",
        )}
        title={active === "asc" ? "내림차순으로 정렬" : active === "desc" ? "정렬 해제" : "오름차순으로 정렬"}
        onClick={() => onSort(sortKey)}
      >
        {children}
        <Icon className={cn("h-3.5 w-3.5", !active && "opacity-40")} />
      </button>
    </TableHead>
  );
}

/**
 * 표 칸. 휴대폰 폭(640px 미만)에서는 줄바꿈하지 않는다: 좁은 화면에 표를 욱여넣으면 날짜·이름이 글자마다 꺾이므로
 * 한 줄로 두고 표를 좌우로 밀어 본다(Table 이 가로 스크롤을 감싼다).
 * 설명처럼 긴 글은 그 요소에 TABLE_WRAP_TEXT 를 붙여 일정 폭 안에서 줄바꿈한다.
 */
const TableCell = React.forwardRef<HTMLTableCellElement, React.TdHTMLAttributes<HTMLTableCellElement>>(
  ({ className, ...props }, ref) => (
    <td ref={ref} className={cn("p-3 align-middle max-sm:whitespace-nowrap", className)} {...props} />
  ),
);

/**
 * 한 줄로 두지 않을 긴 글(작업 설명·경고 등): 이 폭 안에서 줄바꿈한다.
 * 칸(TableCell)에 바로 붙여도 휴대폰 폭의 한 줄 규칙을 덮도록 max-sm 도 함께 둔다.
 */
const TABLE_WRAP_TEXT = "min-w-[220px] whitespace-normal max-sm:whitespace-normal";
TableCell.displayName = "TableCell";

/**
 * 줄이 늘어나는 설정 표(포상·경조사·공가 규정 등)의 상자: 이 높이를 넘으면 화면 전체가 아니라 상자 안에서 스크롤한다.
 * Table 의 containerClassName 에 넣고, 제목 줄은 TABLE_STICKY_HEADER 로 위에 붙여 둔다(2026-11-09 사용자 요청).
 */
const TABLE_SCROLL_BOX = "max-h-96 overflow-y-auto";
/**
 * 높이를 고정한 설정 표 상자(TABLE_SCROLL_BOX 의 상한과 같은 24rem): 줄 수와 상관없이 늘 같은 크기, 넘치면 상자 안에서 스크롤.
 * 관리 › 휴가 관리 › 포상 · 경조사 · 공가와 관리 › 블랙아웃의 표(2026-11-19 사용자 요청: 데이터가 늘어도 카드 크기 고정. 같은 날 시스템 설정에서 옮김).
 */
const TABLE_FIXED_BOX = "h-96 overflow-y-auto";
/** TABLE_SCROLL_BOX 안에서 스크롤해도 제목 줄이 위에 남게. 제목 칸 바탕이 반투명이라 뒤에 카드 색을 깐다 */
const TABLE_STICKY_HEADER = "sticky top-0 z-10 bg-card";

/**
 * 표가 상자보다 넓어 좌우로 밀릴 때도 맨 오른쪽 버튼 칸(승인·반려, 강제 취소 등)이 늘 보이게 오른쪽에 붙여 둔다.
 * 두 사이드바를 다 펼친 좁은 화면(1280px 등)에서 버튼이 가로 스크롤 안에 숨던 것(2026-11-23).
 * 뒤로 지나가는 칸이 비치지 않게 바탕을 불투명하게 깐다: 제목 칸은 제목 줄 색(주 색 10%)을 카드 색 위에, 본문 칸은 카드 색 위에
 * 줄에 마우스를 올렸을 때의 색(muted 50%)을 겹친다. 표가 상자에 다 들어가면 보통 칸과 똑같이 보인다.
 * 휴대폰 폭(640px 미만)에서는 붙이지 않는다: 좁은 화면을 버튼 칸이 반쯤 가려 예전처럼 표 전체를 좌우로 민다.
 */
const TABLE_STICKY_ACTION_HEAD =
  "sm:sticky sm:right-0 sm:z-[1] bg-[linear-gradient(hsl(var(--primary)/0.1),hsl(var(--primary)/0.1)),linear-gradient(hsl(var(--card)),hsl(var(--card)))]";
const TABLE_STICKY_ACTION_CELL =
  "sm:sticky sm:right-0 sm:z-[1] bg-card [tr:hover>&]:bg-[linear-gradient(hsl(var(--muted)/0.5),hsl(var(--muted)/0.5))]";

/**
 * 페이지가 있는 표의 상자(이벤트 로그·사용자 관리·휴가 목록·내 휴가·팀원). 페이지를 넘겨 줄이 줄어도(마지막 페이지, 불러오는 중)
 * 지금까지 가장 컸던 높이를 그대로 두고, 표 아래 남는 공간은 회색으로 칠한다. 그래야 아래 이전·다음 단추가 페이지마다
 * 오르내리지 않는다(2026-11-10 사용자 요청). 줄 높이가 표마다·줄마다 달라 빈 줄을 채우지 않고 실제 높이를 잰다.
 * paged: 페이지가 둘 이상일 때만 켠다(꺼지면 높이 기억도 지운다).
 */
function PagedTableBox({ paged, children }: { paged: boolean; children: React.ReactNode }) {
  const ref = React.useRef<HTMLDivElement>(null);
  const [minHeight, setMinHeight] = React.useState(0);
  React.useEffect(() => {
    setMinHeight(0);
    const table = ref.current?.firstElementChild;
    if (!paged || !(table instanceof HTMLElement)) return;
    const observer = new ResizeObserver(() => setMinHeight((h) => Math.max(h, table.offsetHeight)));
    observer.observe(table);
    return () => observer.disconnect();
  }, [paged]);
  return (
    <div
      ref={ref}
      style={paged && minHeight > 0 ? { minHeight } : undefined}
      // 표 자리는 카드 색 그대로, 그 아래 빈 곳만 회색
      className={cn(paged && "rounded-b-xl bg-muted/60 [&>div:first-child]:bg-card")}
    >
      {children}
    </div>
  );
}

export {
  PagedTableBox,
  Table,
  TableHeader,
  TableBody,
  TableRow,
  TableHead,
  SortableTableHead,
  TableCell,
  TABLE_WRAP_TEXT,
  TABLE_HEADER_ROW,
  TABLE_SCROLL_BOX,
  TABLE_FIXED_BOX,
  TABLE_STICKY_HEADER,
  TABLE_STICKY_ACTION_HEAD,
  TABLE_STICKY_ACTION_CELL,
};
