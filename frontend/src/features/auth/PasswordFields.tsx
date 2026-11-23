import { forwardRef, useState } from "react";
import { Check, Eye, EyeOff, Info } from "lucide-react";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";
import { passwordChecks, type PasswordRuleCheck } from "./passwordSchema";

/** 비밀번호 입력 칸 + 오른쪽 눈 모양 버튼(누르면 입력한 글자를 보여 주고 다시 누르면 가린다) */
export const PasswordInput = forwardRef<HTMLInputElement, React.ComponentProps<typeof Input>>(
  function PasswordInput({ className, ...props }, ref) {
    const [visible, setVisible] = useState(false);
    return (
      <div className="relative">
        <Input ref={ref} {...props} type={visible ? "text" : "password"} className={cn("pr-10", className)} />
        <button
          type="button"
          onClick={() => setVisible((v) => !v)}
          aria-label={visible ? "비밀번호 숨기기" : "비밀번호 보기"}
          aria-pressed={visible}
          className="absolute inset-y-0 right-0 flex w-10 items-center justify-center rounded-r-md text-muted-foreground hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
        >
          {visible ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
        </button>
      </div>
    );
  },
);

/**
 * 새 비밀번호 규칙 체크리스트. 입력하는 동안 맞춘 항목은 초록 체크로 바뀐다.
 * loginId 를 모르면(재설정 링크) 아이디 포함 항목은 안내만 하고 저장할 때 서버가 확인한다.
 */
export function PasswordRuleChecklist({
  id,
  password,
  loginId,
  extraChecks = [],
}: {
  id?: string;
  password: string;
  loginId?: string;
  /** 이 창에서만 더 보는 규칙(처음 관리 계정 변경의 admin 포함 금지 등). 공통 규칙 뒤에 붙인다 */
  extraChecks?: PasswordRuleCheck[];
}) {
  return (
    <ul id={id} className="space-y-1" aria-label="비밀번호 규칙">
      {[...passwordChecks(password, loginId), ...extraChecks].map((rule) => (
        <li
          key={rule.label}
          className={cn("flex items-start gap-1.5 text-xs", rule.ok ? "text-emerald-700" : "text-muted-foreground")}
        >
          {rule.ok === null ? (
            <Info className="mt-px h-3.5 w-3.5 shrink-0" />
          ) : (
            <Check className="mt-px h-3.5 w-3.5 shrink-0" />
          )}
          <span>
            {rule.label}
            <span className="sr-only">{rule.ok === null ? " (저장할 때 확인)" : rule.ok ? " (충족)" : " (미충족)"}</span>
          </span>
        </li>
      ))}
    </ul>
  );
}
