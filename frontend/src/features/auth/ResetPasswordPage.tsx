import { useEffect, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { KeyRound, Loader2 } from "lucide-react";
import { authApi } from "@/api/auth";
import { extractErrorCode, extractErrorMessage } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { newPasswordSchema, type NewPasswordValues } from "./passwordSchema";
import { PasswordInput, PasswordRuleChecklist } from "./PasswordFields";

/**
 * 메일 링크(/reset-password?token=...)로 들어와 새 비밀번호를 정하는 화면(로그인 불필요).
 * 토큰이 주소창·방문 기록에 남지 않도록 진입하자마자 주소에서 지운다.
 * 열자마자 링크가 아직 쓸 수 있는지 확인해, 만료·사용됨·새 요청으로 무효가 된 링크면 입력 칸 대신 안내와
 * "확인"(로그인 화면으로)만 보여 준다(2026-10-22 사용자 요청: 저장을 눌러야 만료를 알던 문제).
 */
export default function ResetPasswordPage() {
  // 최초 렌더 시 한 번만 읽어 보관(주소에서 지운 뒤에도 유지)
  const [token] = useState(() => new URLSearchParams(window.location.search).get("token") ?? "");
  const [done, setDone] = useState(false);
  const navigate = useNavigate();
  // 메일 링크로 처음 열면 아직 CSRF 쿠키가 없어 확인 요청이 403 으로 거부됐다(모든 링크가 만료로 보이던 문제,
  // 2026-10-22 사용자 테스트). 토큰부터 받고 확인한다
  const check = useQuery({
    queryKey: ["passwordResetCheck", token],
    queryFn: async () => {
      await authApi.csrf();
      return authApi.checkPasswordReset(token);
    },
    enabled: !!token,
    retry: false,
    staleTime: Infinity,
  });
  // 만료 화면은 서버가 "링크가 유효하지 않다"고 답했을 때만. 그 밖의 오류(네트워크 등)는 입력 화면을 두고 저장할 때 다시 본다
  const expired = check.isError && extractErrorCode(check.error) === "PASSWORD_RESET_TOKEN_INVALID";

  useEffect(() => {
    if (window.location.search) {
      window.history.replaceState(window.history.state, "", window.location.pathname);
    }
  }, []);

  const {
    register,
    handleSubmit,
    setError,
    watch,
    formState: { errors, isSubmitting },
  } = useForm<NewPasswordValues>({
    resolver: zodResolver(newPasswordSchema),
    defaultValues: { newPassword: "", confirmPassword: "" },
  });

  const onSubmit = async (values: NewPasswordValues) => {
    try {
      await authApi.confirmPasswordReset(token, values.newPassword);
      setDone(true);
    } catch (err) {
      setError("root", { message: extractErrorMessage(err, "비밀번호를 변경하지 못했습니다.") });
    }
  };

  return (
    <div className="flex min-h-dvh items-center justify-center bg-gradient-to-br from-indigo-50 via-white to-slate-100 p-4">
      <Card className="w-full max-w-sm">
        <CardHeader className="space-y-3 text-center">
          <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-xl bg-primary text-primary-foreground">
            <KeyRound className="h-6 w-6" />
          </div>
          <CardTitle className="text-xl">비밀번호 재설정</CardTitle>
          <CardDescription>새로 사용할 비밀번호를 입력하세요</CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          {done ? (
            <>
              <p className="text-sm leading-relaxed">
                비밀번호가 변경되었습니다. 보안을 위해 기존에 로그인된 모든 기기에서 로그아웃되었습니다.
              </p>
              <Button asChild className="w-full">
                <Link to="/login">로그인하기</Link>
              </Button>
            </>
          ) : !token ? (
            <p className="text-sm leading-relaxed">
              링크가 올바르지 않습니다. 메일의 링크를 다시 열거나{" "}
              <Link to="/forgot-password" className="underline">
                비밀번호 찾기
              </Link>
              를 다시 요청하세요.
            </p>
          ) : check.isPending ? (
            <div className="flex justify-center py-6">
              <Loader2 className="h-5 w-5 animate-spin text-muted-foreground" />
            </div>
          ) : expired ? (
            <>
              <p className="text-sm leading-relaxed">
                {extractErrorMessage(check.error, "링크가 만료되었거나 이미 사용되었습니다. 비밀번호 찾기를 다시 요청하세요.")}
              </p>
              <Button className="w-full" onClick={() => navigate("/login", { replace: true })}>
                확인
              </Button>
            </>
          ) : (
            <form onSubmit={handleSubmit(onSubmit)} className="space-y-4" noValidate>
              <div className="space-y-2">
                <Label htmlFor="newPassword">새 비밀번호</Label>
                <PasswordInput
                  id="newPassword"
                  autoComplete="new-password"
                  aria-describedby="newPassword-rules"
                  {...register("newPassword")}
                />
                {errors.newPassword && <p className="text-sm text-destructive">{errors.newPassword.message}</p>}
                {/* 누구의 계정인지 화면은 모르므로 아이디 포함 여부는 저장할 때 서버가 본다 */}
                <PasswordRuleChecklist id="newPassword-rules" password={watch("newPassword")} />
              </div>
              <div className="space-y-2">
                <Label htmlFor="confirmPassword">새 비밀번호 확인</Label>
                <PasswordInput id="confirmPassword" autoComplete="new-password" {...register("confirmPassword")} />
                {errors.confirmPassword && (
                  <p className="text-sm text-destructive">{errors.confirmPassword.message}</p>
                )}
              </div>
              {errors.root && (
                <p className="text-sm text-destructive">
                  {errors.root.message}{" "}
                  <Link to="/forgot-password" className="underline">
                    비밀번호 찾기
                  </Link>
                </p>
              )}
              <Button type="submit" className="w-full" disabled={isSubmitting}>
                {isSubmitting && <Loader2 className="h-4 w-4 animate-spin" />}
                비밀번호 변경
              </Button>
            </form>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
