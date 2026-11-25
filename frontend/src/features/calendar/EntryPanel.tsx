import { useEffect, useRef, useState } from "react";
import { CalendarDays, CalendarRange, GripHorizontal, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { cn } from "@/lib/utils";
import { formatSpans, type DateSpan } from "@/lib/dateSpans";

const PANEL_WIDTH = 400;

/** 열린 선택 목록·메뉴·모달이 있으면 Esc 는 그쪽을 닫는 데 쓰고 패널은 닫지 않는다. */
function hasOpenOverlay(): boolean {
  return !!document.querySelector('[data-radix-popper-content-wrapper], [role="dialog"][data-state="open"]');
}

function clampPosition(x: number, y: number) {
  return {
    x: Math.min(Math.max(8, x), window.innerWidth - 120),
    y: Math.min(Math.max(8, y), window.innerHeight - 60),
  };
}

/**
 * 캘린더에서 날짜를 고른 뒤 여는 입력 패널의 틀(휴가 신청·휴가 직접 등록·연차 제한 등록).
 * <ul>
 *   <li>floating(데스크톱): 달력을 가리지 않게 떠 있고 제목줄을 끌어 옮긴다. 모달이 아니라 열린 채로 날짜를 계속 누를 수 있다</li>
 *   <li>sheet(모바일): 화면 아래에서 올라오는 시트</li>
 * </ul>
 * 날짜 선택 모드 동안에는 hidden 으로 숨기기만 해서 입력 중인 내용을 유지한다. Esc 로 닫는다.
 */
export default function EntryPanel({
  title,
  heading,
  variant = "floating",
  hidden = false,
  onClose,
  footer,
  children,
}: {
  /** 창 이름(화면 낭독기). heading 이 없으면 제목줄에도 이 글자를 쓴다 */
  title: string;
  /** 제목 대신 둘 것(관리자의 할 일 드롭다운). 제목줄을 끌어 옮기는 동작과 겹치지 않게 감싸서 넣는다 */
  heading?: React.ReactNode;
  variant?: "floating" | "sheet";
  hidden?: boolean;
  onClose: () => void;
  footer: React.ReactNode;
  children: React.ReactNode;
}) {
  const sheet = variant === "sheet";

  const closeRef = useRef(onClose);
  closeRef.current = onClose;
  const hiddenRef = useRef(hidden);
  hiddenRef.current = hidden;
  useEffect(() => {
    // 캡처 단계에서 먼저 확인해야 선택 목록이 닫히기 전의 상태를 볼 수 있다
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !hiddenRef.current && !hasOpenOverlay()) closeRef.current();
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
  }, []);

  const [pos, setPos] = useState(() => clampPosition(window.innerWidth - PANEL_WIDTH - 32, 96));
  const drag = useRef<{ dx: number; dy: number } | null>(null);

  useEffect(() => {
    const onResize = () => setPos((p) => clampPosition(p.x, p.y));
    window.addEventListener("resize", onResize);
    return () => window.removeEventListener("resize", onResize);
  }, []);

  // 끄는 동안에는 window 에서 이동을 받는다(포인터 캡처가 안 잡히는 환경에서도 제목줄 밖으로 빨리 움직여도 따라오게)
  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault(); // 끄는 동안 달력 글자가 선택되지 않게
    drag.current = { dx: e.clientX - pos.x, dy: e.clientY - pos.y };
    const onMove = (ev: PointerEvent) => {
      if (!drag.current) return;
      setPos(clampPosition(ev.clientX - drag.current.dx, ev.clientY - drag.current.dy));
    };
    const onUp = () => {
      drag.current = null;
      window.removeEventListener("pointermove", onMove);
      window.removeEventListener("pointerup", onUp);
      window.removeEventListener("pointercancel", onUp);
    };
    window.addEventListener("pointermove", onMove);
    window.addEventListener("pointerup", onUp);
    window.addEventListener("pointercancel", onUp);
  };

  return (
    <div
      role="dialog"
      aria-modal="false"
      aria-label={title}
      className={cn(
        "fixed z-40 flex flex-col border bg-background shadow-xl",
        sheet ? "inset-x-0 bottom-0 max-h-[85dvh] rounded-t-xl" : "rounded-lg",
        hidden && "hidden",
      )}
      style={
        sheet
          ? undefined
          : { left: pos.x, top: pos.y, width: PANEL_WIDTH, maxWidth: "calc(100vw - 16px)", maxHeight: `calc(100dvh - ${pos.y + 8}px)` }
      }
    >
      <div
        className={cn(
          "flex select-none items-center gap-2 border-b px-4 py-3",
          !sheet && "cursor-move touch-none",
        )}
        onPointerDown={sheet ? undefined : onPointerDown}
      >
        {!sheet && <GripHorizontal className="h-4 w-4 text-muted-foreground" />}
        {heading ? (
          <>
            <div onPointerDown={(e) => e.stopPropagation()}>{heading}</div>
            {/* 남는 제목줄은 그대로 끌어 옮길 수 있다 */}
            <div className="flex-1 self-stretch" />
          </>
        ) : (
          <h2 className="flex-1 font-semibold">{title}</h2>
        )}
        <Button
          variant="ghost"
          size="icon"
          className="h-8 w-8"
          onPointerDown={(e) => e.stopPropagation()}
          onClick={onClose}
          title="닫기 (Esc)"
        >
          <X className="h-4 w-4" />
        </Button>
      </div>
      <div className="flex-1 overflow-y-auto px-4 py-4">{children}</div>
      <div className="flex justify-end gap-2 border-t px-4 py-3">{footer}</div>
    </div>
  );
}

/**
 * 패널의 "날짜" 칸: 달력에서 고른 날짜(이어진 묶음으로 "10/11 ~ 10/13, 10/15")와 안내. 모바일은 "날짜 바꾸기"로 선택 모드에 들어간다.
 *
 * @param single    하루만 쓰는 입력(반차·시간차 등)
 * @param splitNote 묶음이 둘 이상일 때의 안내(예: "2건으로 나눠 신청합니다")
 */
export function SelectionPeriod({
  spans,
  single = false,
  sheet,
  splitNote,
  onChangeDates,
  required = false,
  hideHint = false,
}: {
  spans: DateSpan[];
  single?: boolean;
  sheet: boolean;
  splitNote?: string;
  onChangeDates?: () => void;
  /** 라벨에 필수 표시(빨간 *) */
  required?: boolean;
  /** 고르는 방법 안내 문구를 숨긴다(일정 추가) */
  hideHint?: boolean;
}) {
  const hint = hideHint
    ? null
    : single
    ? sheet
      ? "하루만 고릅니다."
      : "하루만 고릅니다. 다른 날짜를 누르면 그 날로 바뀝니다."
    : sheet
      ? null
      : "달력에서 날짜를 누를 때마다 넣고 뺍니다. Shift+클릭은 앞서 누른 날부터 그 날까지 한 번에 고릅니다.";
  return (
    <div className="space-y-2">
      <Label>
        날짜{required && <RequiredMark />}
      </Label>
      <div className="flex items-center gap-2">
        {/* 고른 날짜는 입력칸처럼 회색 상자에 달력 아이콘과 함께(2026-11-25 사용자 요청 디자인). 직접 입력은 하지 않는다 */}
        <div className="flex min-h-10 min-w-0 flex-1 items-center gap-2 rounded-md border border-input bg-muted/60 px-3 py-2 text-sm">
          <CalendarDays className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className={cn("min-w-0 break-words", spans.length > 0 ? "font-medium" : "text-muted-foreground")}>
            {spans.length > 0 ? formatSpans(spans) : "고른 날짜 없음"}
          </span>
        </div>
        {onChangeDates && (
          <Button type="button" size="sm" variant="outline" onClick={onChangeDates}>
            <CalendarRange className="h-4 w-4" /> 날짜 바꾸기
          </Button>
        )}
      </div>
      {!single && spans.length > 1 && splitNote && <p className="text-xs text-primary">{splitNote}</p>}
      {hint && <p className="text-xs text-muted-foreground">{hint}</p>}
    </div>
  );
}

/** 필수 칸 라벨 뒤의 빨간 * */
export function RequiredMark() {
  return (
    <span aria-hidden="true" className="ml-0.5 text-destructive">
      *
    </span>
  );
}
