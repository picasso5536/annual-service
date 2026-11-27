import * as React from "react";
import * as ToastPrimitive from "@radix-ui/react-toast";
import { X } from "lucide-react";
import { cn } from "@/lib/utils";

type ToastVariant = "default" | "success" | "destructive";

interface ToastItem {
  id: number;
  title?: string;
  description?: string;
  variant: ToastVariant;
}

interface ToastContextValue {
  toast: (opts: { title?: string; description?: string; variant?: ToastVariant }) => void;
}

const ToastContext = React.createContext<ToastContextValue | null>(null);

export function useToast() {
  const ctx = React.useContext(ToastContext);
  if (!ctx) throw new Error("useToast must be used within ToastProvider");
  return ctx;
}

let idSeq = 0;

/** 한 번에 보이는 알림 수. 넘으면 오래된 것부터 뺀다 */
const MAX_TOASTS = 3;

/** 알림이 저절로 사라지기까지의 시간(마우스를 올리거나 키보드로 들어가 있는 동안은 세지 않는다) */
const TOAST_DURATION_MS = 4000;

type HoldKind = "hover" | "focus";

/**
 * 사라지는 시간은 Radix 가 아니라 여기서 센다. Radix 알림은 브라우저 창이 포커스를 잃으면(window blur: 날짜 칸의 달력 팝업,
 * 다른 창으로 전환 등) 시간을 멈추고 창이 포커스를 다시 받아야 풀어 주는데, 그 신호가 오지 않으면 알림이 계속 남았고
 * 그동안 새로 뜬 알림도 시간을 세지 않았다(@radix-ui/react-toast 1.2.18). 그래서 Radix 에는 시간을 주지 않고(Infinity),
 * 알림 위에 마우스가 있거나 알림 안에 포커스가 있을 때만 멈춘다. 멈췄다 다시 흐르면 남은 시간부터 센다.
 */
function useAutoDismiss(paused: boolean, onDone: () => void) {
  const remaining = React.useRef(TOAST_DURATION_MS);
  const done = React.useRef(onDone);
  done.current = onDone;
  React.useEffect(() => {
    if (paused) return;
    const started = Date.now();
    const timer = window.setTimeout(() => done.current(), Math.max(remaining.current, 0));
    return () => {
      window.clearTimeout(timer);
      remaining.current -= Date.now() - started;
    };
  }, [paused]);
}

interface TimedToastProps {
  item: ToastItem;
  paused: boolean;
  onRemove: (id: number) => void;
  onHold: (id: number, kind: HoldKind, on: boolean) => void;
}

function TimedToast({ item: t, paused, onRemove, onHold }: TimedToastProps) {
  useAutoDismiss(paused, () => onRemove(t.id));
  return (
    <ToastPrimitive.Root
      onOpenChange={(open) => !open && onRemove(t.id)}
      onPointerEnter={() => onHold(t.id, "hover", true)}
      onPointerLeave={() => onHold(t.id, "hover", false)}
      onFocus={() => onHold(t.id, "focus", true)}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) onHold(t.id, "focus", false);
      }}
      className={cn(
        "group pointer-events-auto relative flex w-full items-center justify-between gap-3 overflow-hidden rounded-md border p-4 pr-8 shadow-lg transition-all",
        "data-[state=open]:animate-in data-[state=closed]:animate-out data-[swipe=end]:animate-out data-[state=closed]:fade-out-80 data-[state=open]:slide-in-from-top-full",
        t.variant === "destructive" && "border-destructive bg-destructive text-destructive-foreground",
        t.variant === "success" && "border-emerald-500 bg-emerald-500 text-white",
        t.variant === "default" && "border bg-background text-foreground",
      )}
    >
      <div className="grid gap-1">
        {t.title && <ToastPrimitive.Title className="text-sm font-semibold">{t.title}</ToastPrimitive.Title>}
        {t.description && (
          <ToastPrimitive.Description className="text-sm opacity-90">
            {t.description}
          </ToastPrimitive.Description>
        )}
      </div>
      <ToastPrimitive.Close
        aria-label="닫기"
        className="absolute right-2 top-2 rounded-md p-1 opacity-70 transition-opacity hover:opacity-100"
      >
        <X className="h-4 w-4" />
      </ToastPrimitive.Close>
    </ToastPrimitive.Root>
  );
}

export function ToastProvider({ children }: { children: React.ReactNode }) {
  const [items, setItems] = React.useState<ToastItem[]>([]);
  /** 멈춤을 건 알림: 마우스가 올라간 알림 id, 포커스가 들어간 알림 id */
  const [holds, setHolds] = React.useState<Record<HoldKind, ReadonlySet<number>>>(() => ({
    hover: new Set(),
    focus: new Set(),
  }));

  /**
   * 같은 문구의 알림이 떠 있으면 그것을 빼고 새로 띄운다(사라지는 시간도 처음부터). 주말 칸을 여러 번 누르면 같은 안내가
   * 화면 높이만큼 쌓였고, 쌓인 알림 위에 마우스가 있으면 시간이 멈춰 계속 남아 있었다.
   */
  const toast = React.useCallback(
    (opts: { title?: string; description?: string; variant?: ToastVariant }) => {
      const item: ToastItem = { id: ++idSeq, variant: "default", ...opts };
      setItems((prev) => [
        ...prev.filter(
          (t) => t.title !== item.title || t.description !== item.description || t.variant !== item.variant,
        ),
        item,
      ].slice(-MAX_TOASTS));
    },
    [],
  );

  const hold = React.useCallback((id: number, kind: HoldKind, on: boolean) => {
    setHolds((prev) => {
      if (prev[kind].has(id) === on) return prev;
      const next = new Set(prev[kind]);
      if (on) next.add(id);
      else next.delete(id);
      return { ...prev, [kind]: next };
    });
  }, []);

  /**
   * 알림을 뺄 때 그 알림이 건 멈춤도 함께 푼다. 마우스를 올린 채 × 로 닫거나 밀어서 치우면 마우스가 떠났다는 신호가 오지
   * 않는데, 멈춤이 남으면 다른 알림도 저절로 사라지지 않는다. 화면에 없는 알림의 멈춤(밀려난 오래된 알림)도 함께 지운다.
   */
  const remove = React.useCallback((id: number) => {
    setItems((prev) => prev.filter((t) => t.id !== id));
    setHolds((prev) =>
      prev.hover.has(id) || prev.focus.has(id)
        ? {
            hover: new Set([...prev.hover].filter((h) => h !== id)),
            focus: new Set([...prev.focus].filter((f) => f !== id)),
          }
        : prev,
    );
  }, []);

  /** 멈춤은 모든 알림에 함께 건다(알림 하나를 읽는 동안 다른 알림도 기다린다). 지금 떠 있는 알림의 멈춤만 센다 */
  const paused = items.some((t) => holds.hover.has(t.id) || holds.focus.has(t.id));

  /**
   * 알림을 손가락이나 마우스로 누르면 알림이 포커스를 잡은 채 남아 멈춤이 풀리지 않았다(휴대폰, 그리고 알림 뒤의 달력 칸을
   * 누르려다 알림을 누른 경우). 눌러서 생긴 포커스는 놓아 시간이 다시 흐르게 한다. 키보드(F8·Tab)로 들어온 포커스는
   * 그대로 두어 읽는 동안 멈춘다(키보드 클릭은 detail 0).
   */
  const viewportRef = React.useRef<HTMLOListElement>(null);
  React.useEffect(() => {
    const el = viewportRef.current;
    if (!el) return;
    const onClick = (e: MouseEvent) => {
      if (e.detail === 0) return;
      const active = document.activeElement;
      if (active instanceof HTMLElement && el.contains(active)) active.blur();
    };
    el.addEventListener("click", onClick);
    return () => el.removeEventListener("click", onClick);
  }, []);

  return (
    <ToastContext.Provider value={{ toast }}>
      {children}
      <ToastPrimitive.Provider swipeDirection="right" duration={Infinity}>
        {items.map((t) => (
          <TimedToast key={t.id} item={t} paused={paused} onRemove={remove} onHold={hold} />
        ))}
        <ToastPrimitive.Viewport ref={viewportRef} className="pointer-events-none fixed top-0 right-0 z-[100] flex max-h-screen w-full flex-col-reverse gap-2 p-4 sm:top-auto sm:bottom-0 sm:right-0 sm:w-96" />
      </ToastPrimitive.Provider>
    </ToastContext.Provider>
  );
}
