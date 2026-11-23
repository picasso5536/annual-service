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

/**
 * 처음 설치한 관리 전용 계정의 아이디. 첫 로그인 때 바꿔야 하고, 새 아이디와 새 비밀번호에는 이 글자를 넣을 수 없다
 * (대소문자 무시, 서버 Employee.INITIAL_SYSTEM_LOGIN_ID · InitialAccountService)
 */
export const INITIAL_SYSTEM_LOGIN_ID = "admin";
/** 새 아이디 최대 길이(서버 InitialAccountService.MAX_LOGIN_ID_LENGTH) */
export const MAX_LOGIN_ID_LENGTH = 255;

/**
 * 처음 관리 계정의 새 아이디 규칙(서버 InitialAccountService.checkedLoginId 와 같은 문장): 비어 있지 않음, 255자 이하,
 * admin 이 들어간 아이디 금지(대소문자 무시, sysAdmin·admin2 도), @ 금지, 줄바꿈·탭 같은 보이지 않는 글자 금지.
 * 다른 사용자와 겹치는지는 서버가 본다. 맞지 않으면 이유, 맞으면 null.
 */
export function loginIdProblem(loginId: string): string | null {
  const id = loginId.trim();
  if (id.length === 0) return "새 아이디를 입력하세요.";
  if (id.length > MAX_LOGIN_ID_LENGTH) return `아이디가 너무 깁니다. ${MAX_LOGIN_ID_LENGTH}자까지 쓸 수 있습니다.`;
  if (id.toLowerCase().includes(INITIAL_SYSTEM_LOGIN_ID)) {
    return `아이디에는 ${INITIAL_SYSTEM_LOGIN_ID} 을 넣을 수 없습니다. 다른 아이디를 입력하세요.`;
  }
  // @ 가 있으면 메일 주소로 쓰여 메일이 그리로 가므로 막는다(2026-11-12 사용자 결정)
  if (id.includes("@")) return "아이디에는 @ 를 쓸 수 없습니다.";
  // 제어 문자: 서버 @SingleLine(Character.isISOControl)과 같은 범위 0x00–0x1F, 0x7F–0x9F
  if (/[\u0000-\u001f\u007f-\u009f]/.test(id)) {
    return "새 아이디에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.";
  }
  return null;
}

/**
 * 처음 관리 계정 변경에서만 더 보는 비밀번호 규칙: admin 이 들어가면 안 된다(대소문자 무시, 서버
 * InitialAccountService.requireNoInitialIdInPassword 와 같은 문장). 모든 사용자 공통 규칙({@link passwordProblem})에는 넣지 않는다.
 */
export function initialPasswordProblem(password: string): string | null {
  if (password.toLowerCase().includes(INITIAL_SYSTEM_LOGIN_ID)) {
    return `비밀번호에는 ${INITIAL_SYSTEM_LOGIN_ID} 을 넣을 수 없습니다. 다른 비밀번호를 입력하세요.`;
  }
  return null;
}

/** 처음 관리 계정 변경 창의 체크리스트에 덧붙이는 줄(공통 규칙 뒤) */
export function initialPasswordChecks(password: string): PasswordRuleCheck[] {
  return [
    {
      label: `${INITIAL_SYSTEM_LOGIN_ID} 포함 불가(대소문자 무시)`,
      ok: password.length > 0 && initialPasswordProblem(password) === null,
    },
  ];
}

/**
 * 처음 관리 계정 변경: 현재 비밀번호 + 새 아이디 + 새 비밀번호 + 확인. 새 비밀번호의 아이디 포함 검사는 새 아이디로 한다
 * (바꾼 뒤에 쓸 아이디라서). 새 비밀번호에는 admin 도 넣을 수 없다({@link initialPasswordProblem}).
 */
export const initialAccountSchema = z
  .object({
    currentPassword: z.string().min(1, "현재 비밀번호를 입력하세요."),
    newLoginId: z.string(),
    newPassword: z.string(),
    confirmPassword: z.string(),
  })
  .superRefine((v, ctx) => {
    const idProblem = loginIdProblem(v.newLoginId);
    if (idProblem) ctx.addIssue({ code: z.ZodIssueCode.custom, message: idProblem, path: ["newLoginId"] });
    const passwordIssue = passwordProblem(v.newPassword, v.newLoginId.trim()) ?? initialPasswordProblem(v.newPassword);
    if (passwordIssue) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: passwordIssue, path: ["newPassword"] });
    } else if (v.newPassword === v.currentPassword) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "현재 비밀번호와 다른 비밀번호를 입력하세요.", path: ["newPassword"] });
    }
    if (v.newPassword !== v.confirmPassword) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "새 비밀번호가 일치하지 않습니다.", path: ["confirmPassword"] });
    }
  });

export type ChangePasswordValues = z.infer<ReturnType<typeof changePasswordSchema>>;
export type InitialAccountValues = z.infer<typeof initialAccountSchema>;
export type NewPasswordValues = z.infer<typeof newPasswordSchema>;
