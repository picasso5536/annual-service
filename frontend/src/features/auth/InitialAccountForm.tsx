import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { Loader2 } from "lucide-react";
import { authApi } from "@/api/auth";
import { extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { useConfirm } from "@/components/ui/confirm";
import {
  INITIAL_SYSTEM_LOGIN_ID,
  MAX_LOGIN_ID_LENGTH,
  initialAccountSchema,
  initialPasswordChecks,
  type InitialAccountValues,
} from "./passwordSchema";
import { PasswordInput, PasswordRuleChecklist } from "./PasswordFields";

/**
 * 처음 관리 계정(아이디 admin)의 첫 로그인 변경 폼: 비밀번호 강제 변경 창에서 이 경우에만 쓴다.
 * 비밀번호 변경 폼(ChangePasswordForm)과 같은 칸에 "새 아이디" 칸을 더했다. 성공하면 서버가 모든 로그인을 끝내므로
 * onChanged 에서 로그인 화면으로 보낸다.
 */
export function InitialAccountForm({
  currentLabel,
  submitLabel,
  onChanged,
}: {
  currentLabel: string;
  submitLabel: string;
  onChanged: (newLoginId: string) => void | Promise<void>;
}) {
  const confirm = useConfirm();
  const {
    register,
    handleSubmit,
    setError,
    watch,
    formState: { errors, isSubmitting },
  } = useForm<InitialAccountValues>({
    resolver: zodResolver(initialAccountSchema),
    defaultValues: { currentPassword: "", newLoginId: "", newPassword: "", confirmPassword: "" },
  });

  const onSubmit = async (values: InitialAccountValues) => {
    const newLoginId = values.newLoginId.trim();
    const ok = await confirm({
      title: "아이디와 비밀번호를 변경할까요?",
      description: "변경하면 로그아웃됩니다. 새 아이디와 새 비밀번호로 다시 로그인하세요.",
      confirmText: "변경",
    });
    if (!ok) return;
    try {
      await authApi.changeInitialAccount(values.currentPassword, newLoginId, values.newPassword);
      await onChanged(newLoginId);
    } catch (err) {
      setError("root", { message: extractErrorMessage(err, "아이디·비밀번호 변경에 실패했습니다.") });
    }
  };

  return (
    <form onSubmit={handleSubmit(onSubmit)} className="space-y-4" noValidate>
      <div className="space-y-2">
        <Label htmlFor="currentPassword">{currentLabel}</Label>
        <Input
          id="currentPassword"
          type="password"
          autoComplete="current-password"
          {...register("currentPassword")}
        />
        {errors.currentPassword && (
          <p className="text-sm text-destructive">{errors.currentPassword.message}</p>
        )}
      </div>
      <div className="space-y-2">
        <Label htmlFor="newLoginId">새 아이디</Label>
        <Input
          id="newLoginId"
          type="text"
          autoComplete="username"
          maxLength={MAX_LOGIN_ID_LENGTH}
          aria-describedby="newLoginId-note"
          {...register("newLoginId")}
        />
        {errors.newLoginId && <p className="text-sm text-destructive">{errors.newLoginId.message}</p>}
        <p id="newLoginId-note" className="text-xs text-muted-foreground">
          아이디에는 {INITIAL_SYSTEM_LOGIN_ID} 을 넣을 수 없습니다(대소문자 무시). 다음부터 이 아이디로 로그인합니다.
        </p>
      </div>
      <div className="space-y-2">
        <Label htmlFor="newPassword">새 비밀번호</Label>
        <PasswordInput
          id="newPassword"
          autoComplete="new-password"
          aria-describedby="newPassword-rules"
          {...register("newPassword")}
        />
        {errors.newPassword && <p className="text-sm text-destructive">{errors.newPassword.message}</p>}
        <PasswordRuleChecklist
          id="newPassword-rules"
          password={watch("newPassword")}
          loginId={watch("newLoginId").trim()}
          extraChecks={initialPasswordChecks(watch("newPassword"))}
        />
      </div>
      <div className="space-y-2">
        <Label htmlFor="confirmPassword">새 비밀번호 확인</Label>
        <PasswordInput id="confirmPassword" autoComplete="new-password" {...register("confirmPassword")} />
        {errors.confirmPassword && (
          <p className="text-sm text-destructive">{errors.confirmPassword.message}</p>
        )}
      </div>
      {errors.root && <p className="text-sm text-destructive">{errors.root.message}</p>}
      <Button type="submit" className="w-full" disabled={isSubmitting}>
        {isSubmitting && <Loader2 className="h-4 w-4 animate-spin" />}
        {submitLabel}
      </Button>
    </form>
  );
}
