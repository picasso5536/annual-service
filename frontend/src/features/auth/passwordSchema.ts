import { z } from "zod";

/**
 * 비밀번호 규칙(서버 PasswordPolicy 와 동일, KISA 기준): 영문 대문자·소문자·숫자·특수문자(ASCII 기호)만,
 * 3종류 이상이면 8자·2종류면 10자 이상, 72자 이하, 아이디(이메일 @ 앞부분, 3자 이상일 때) 포함 금지.
 * 맞지 않으면 이유, 맞으면 null. loginId 를 모르면(재설정 링크) 아이디 검사는 서버가 한다.
 */
export function passwordProblem(password: string, loginId?: string): string | null {
  if (password.length === 0) return "비밀번호는 8자 이상이어야 합니다.";
  if (/[^\x21-\x7E]/.test(password)) {
    return "비밀번호에는 영문·숫자·특수문자만 쓸 수 있습니다(한글·공백은 쓸 수 없습니다).";
  }
  if (password.length < 8) return "비밀번호는 8자 이상이어야 합니다.";
  if (password.length > 72) return "비밀번호가 너무 깁니다. 72자까지 쓸 수 있습니다.";
  const kinds = [/[A-Z]/, /[a-z]/, /[0-9]/, /[!-/:-@[-`{-~]/].filter((re) => re.test(password)).length;
  if (kinds < 2) return "영문 대문자, 영문 소문자, 숫자, 특수문자 중 2종류 이상을 섞어 주세요.";
  if (kinds === 2 && password.length < 10) {
    return "2종류만 섞으면 10자 이상이어야 합니다. 3종류 이상 섞으면 8자부터 쓸 수 있습니다.";
  }
  const id = (loginId ?? "").split("@")[0].trim().toLowerCase();
  if (id.length >= 3 && password.toLowerCase().includes(id)) {
    return "비밀번호에 아이디(이메일 @ 앞부분)를 넣을 수 없습니다.";
  }
  return null;
}

/** 입력 칸 아래 체크리스트 한 줄. ok=null 이면 화면에서 확인할 수 없는 항목(재설정 링크의 아이디 포함 검사) */
export interface PasswordRuleCheck {
  label: string;
  ok: boolean | null;
}

/**
 * 규칙별 충족 여부(입력하는 동안 체크리스트로 보여 준다). 판단은 {@link passwordProblem} 과 같다:
 * 모든 항목이 충족이면 passwordProblem 도 null 이다(아이디 검사를 화면에서 못 하는 경우는 서버가 본다).
 */
export function passwordChecks(password: string, loginId?: string): PasswordRuleCheck[] {
  const kinds = [/[A-Z]/, /[a-z]/, /[0-9]/, /[!-/:-@[-`{-~]/].filter((re) => re.test(password)).length;
  const id = (loginId ?? "").split("@")[0].trim().toLowerCase();
  return [
    { label: "영문 대문자·소문자·숫자·특수문자 중 2종류 이상 조합", ok: kinds >= 2 },
    {
      label: "3종류 이상 조합이면 8자, 2종류면 10자 이상 (72자 이하)",
      ok: password.length <= 72 && password.length >= (kinds >= 3 ? 8 : 10),
    },
    { label: "한글·공백 사용 불가", ok: password.length > 0 && !/[^\x21-\x7E]/.test(password) },
    {
      label: "아이디(이메일 @ 앞부분) 포함 불가",
      ok: loginId === undefined ? null : password.length > 0 && !(id.length >= 3 && password.toLowerCase().includes(id)),
    },
  ];
}

const newPasswordField = (loginId?: string) =>
  z.string().superRefine((v, ctx) => {
    const problem = passwordProblem(v, loginId);
    if (problem) ctx.addIssue({ code: z.ZodIssueCode.custom, message: problem });
  });

/** 새 비밀번호 + 확인(재설정 링크: 누구의 계정인지 화면은 모른다) */
export const newPasswordSchema = z
  .object({
    newPassword: newPasswordField(),
    confirmPassword: z.string(),
  })
  .refine((v) => v.newPassword === v.confirmPassword, {
    message: "새 비밀번호가 일치하지 않습니다.",
    path: ["confirmPassword"],
  });

/** 현재 비밀번호 + 새 비밀번호 + 확인. loginId: 로그인한 사람의 이메일(관리 계정은 아이디) */
export const changePasswordSchema = (loginId?: string) =>
  z
    .object({
      currentPassword: z.string().min(1, "현재 비밀번호를 입력하세요."),
      newPassword: newPasswordField(loginId),
      confirmPassword: z.string(),
    })
    .refine((v) => v.newPassword === v.confirmPassword, {
      message: "새 비밀번호가 일치하지 않습니다.",
      path: ["confirmPassword"],
    })
    .refine((v) => v.newPassword !== v.currentPassword, {
      message: "현재 비밀번호와 다른 비밀번호를 입력하세요.",
      path: ["newPassword"],
    });

export type ChangePasswordValues = z.infer<ReturnType<typeof changePasswordSchema>>;
export type NewPasswordValues = z.infer<typeof newPasswordSchema>;
