import * as React from "react";
import { AlertTriangle } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";

export interface ConfirmOptions {
  title: string;
  /** 줄바꿈(\n)은 그대로 표시된다 */
  description?: string;
  /** 결재자가 꼭 봐야 할 주의 사항. 설명 아래 노란 상자로 보인다 */
  warning?: string;
  /** 항목·값 표(휴가 상세 창과 같은 모양). 설명 아래에 보인다 */
  details?: { label: string; value: string }[];
  /** 표 아래 작은 글씨 안내 */
  note?: string;
  confirmText?: string;
  cancelText?: string;
  /** 삭제·퇴사처럼 되돌리기 어려운 작업이면 빨간 확인 버튼 */
  destructive?: boolean;
  /** 이 글자를 그대로 입력해야 확인 버튼이 눌린다(백업 복원의 "복원" 입력과 같은 방식) */
  requireText?: string;
}

type ConfirmFn = (options: ConfirmOptions) => Promise<boolean>;

const ConfirmContext = React.createContext<ConfirmFn | null>(null);

type Pending = ConfirmOptions & { resolve: (ok: boolean) => void };

/**
 * 브라우저 confirm() 대신 쓰는 확인 모달. 앱 최상단에 한 번 둔다.
 * 사용: const confirm = useConfirm(); if (!(await confirm({ title: "저장할까요?" }))) return;
 */
export function ConfirmProvider({ children }: { children: React.ReactNode }) {
  const [pending, setPending] = React.useState<Pending | null>(null);
  const [typed, setTyped] = React.useState("");
  const inputId = React.useId();
  const detailsId = React.useId();

  const confirm = React.useCallback<ConfirmFn>(
    (options) =>
      new Promise<boolean>((resolve) => {
        setTyped("");
        setPending({ ...options, resolve });
      }),
    [],
  );
  const typedOk = !pending?.requireText || typed.trim() === pending.requireText;

  const close = (ok: boolean) => {
    pending?.resolve(ok);
    setPending(null);
  };

  return (
    <ConfirmContext.Provider value={confirm}>
      {children}
      <Dialog open={pending !== null} onOpenChange={(open) => !open && close(false)}>
        {pending && (
          <DialogContent
            className="max-w-md"
            hideClose
            // 설명 문장이 없으면 표(있을 때)를 설명으로 읽게 한다. 둘 다 없으면 설명 연결을 뺀다(Radix 경고 방지)
            {...(!pending.description && {
              "aria-describedby": pending.details && pending.details.length > 0 ? detailsId : undefined,
            })}
          >
            <DialogHeader>
              <DialogTitle>{pending.title}</DialogTitle>
              {pending.description && (
                <DialogDescription className="whitespace-pre-line">{pending.description}</DialogDescription>
              )}
            </DialogHeader>
            {pending.details && pending.details.length > 0 && (
              <div id={detailsId} className="space-y-1.5">
                <dl className="divide-y rounded-md border text-sm">
                  {pending.details.map((d) => (
                    <div key={d.label} className="grid grid-cols-[96px_1fr] gap-3 px-3 py-2">
                      <dt className="text-muted-foreground">{d.label}</dt>
                      <dd className="min-w-0 break-words">{d.value}</dd>
                    </div>
                  ))}
                </dl>
                {pending.note && <p className="text-xs text-muted-foreground">{pending.note}</p>}
              </div>
            )}
            {pending.warning && (
              <p
                role="alert"
                className="flex items-start gap-2 rounded-md border border-amber-300 bg-amber-50 px-3 py-2 text-sm text-amber-900"
              >
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
                <span className="whitespace-pre-line">{pending.warning}</span>
              </p>
            )}
            {pending.requireText && (
              <div className="space-y-1">
                <label htmlFor={inputId} className="text-sm font-medium">
                  확인을 위해 <b>{pending.requireText}</b>을(를) 입력하세요
                </label>
                <Input
                  id={inputId}
                  value={typed}
                  autoComplete="off"
                  autoFocus
                  onChange={(e) => setTyped(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && typedOk) close(true);
                  }}
                />
              </div>
            )}
            <DialogFooter>
              <Button variant="outline" onClick={() => close(false)}>
                {pending.cancelText ?? "취소"}
              </Button>
              <Button
                variant={pending.destructive ? "destructive" : "default"}
                onClick={() => close(true)}
                disabled={!typedOk}
                autoFocus={!pending.requireText}
              >
                {pending.confirmText ?? "확인"}
              </Button>
            </DialogFooter>
          </DialogContent>
        )}
      </Dialog>
    </ConfirmContext.Provider>
  );
}

export function useConfirm(): ConfirmFn {
  const confirm = React.useContext(ConfirmContext);
  if (!confirm) {
    throw new Error("useConfirm 은 ConfirmProvider 안에서 사용해야 합니다.");
  }
  return confirm;
}
