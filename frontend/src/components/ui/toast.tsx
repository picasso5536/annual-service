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

export function ToastProvider({ children }: { children: React.ReactNode }) {
  const [items, setItems] = React.useState<ToastItem[]>([]);

  /**
   * 같은 문구의 알림이 떠 있으면 그것을 빼고 새로 띄운다(사라지는 시간도 처음부터). 주말 칸을 여러 번 누르면 같은 안내가
   * 화면 높이만큼 쌓였고, 쌓인 알림 위에 마우스가 있으면 Radix 가 시간을 멈춰 계속 남아 있었다.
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

  const remove = (id: number) => setItems((prev) => prev.filter((t) => t.id !== id));

  /**
   * 알림이 모두 없어지면 Radix 알림 영역을 새로 만든다. 알림 위에 마우스를 둔 채 × 로 닫으면 Radix 가 "멈춤" 상태를 풀지
   * 못한 채 알림 영역을 치워서, 그 뒤 알림은 하나도 저절로 사라지지 않고 쌓였다(@radix-ui/react-toast 1.2.18).
   * 화면(children)은 Radix Provider 밖에 두어 새로 만들어도 다시 그려지지 않는다.
   */
  const empty = items.length === 0;
  const [generation, setGeneration] = React.useState(0);
  React.useEffect(() => {
    if (empty) setGeneration((g) => g + 1);
  }, [empty]);

  /**
   * 알림은 마우스를 올리거나 알림이 포커스를 가지면 사라지는 시간을 멈춘다(Radix). 알림을 손가락이나 마우스로 누르면
   * 알림이 포커스를 잡은 채 남아 멈춤이 풀리지 않아 계속 떠 있었다(휴대폰, 그리고 알림 뒤의 달력 칸을 누르려다 알림을 누른 경우).
   * 눌러서 생긴 포커스는 놓아 시간이 다시 흐르게 한다. 키보드(F8)로 들어온 포커스는 그대로 둔다(키보드 클릭은 detail 0).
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
  }, [generation]);

  return (
    <ToastContext.Provider value={{ toast }}>
      {children}
      <ToastPrimitive.Provider key={generation} swipeDirection="right" duration={4000}>
        {items.map((t) => (
          <ToastPrimitive.Root
            key={t.id}
            onOpenChange={(open) => !open && remove(t.id)}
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
        ))}
        <ToastPrimitive.Viewport ref={viewportRef} className="pointer-events-none fixed top-0 right-0 z-[100] flex max-h-screen w-full flex-col-reverse gap-2 p-4 sm:top-auto sm:bottom-0 sm:right-0 sm:w-96" />
      </ToastPrimitive.Provider>
    </ToastContext.Provider>
  );
}
