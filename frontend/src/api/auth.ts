import { api, unwrap } from "./client";
import type { Me } from "@/types";

export const authApi = {
  /** CSRF 토큰 쿠키(XSRF-TOKEN) 발급. 앱 시작·로그인·로그아웃 직후 호출. */
  csrf: () => unwrap<null>(api.get("/auth/csrf")),

  /** 성공 시 서버가 세션 쿠키를 설정하고 사용자 정보를 돌려준다. */
  login: (email: string, password: string) => unwrap<Me>(api.post("/auth/login", { email, password })),

  /** 로그아웃: 모든 기기의 로그인을 끊는다 */
  logout: () => unwrap<null>(api.post("/auth/logout")),

  /** 자동 로그아웃(입력 없이 시간이 지남): 이 브라우저의 로그인만 끊는다 */
  idleLogout: () => unwrap<null>(api.post("/auth/idle-logout")),

  me: () => unwrap<Me>(api.get("/auth/me")),

  /**
   * 처음 관리 계정(아이디 admin)의 첫 로그인 변경: 아이디와 비밀번호를 함께 바꾼다.
   * 성공하면 서버가 이 사람의 모든 로그인을 끝내므로 새 아이디로 다시 로그인한다.
   */
  changeInitialAccount: (currentPassword: string, newLoginId: string, newPassword: string) =>
    unwrap<null>(api.post("/auth/initial-account", { currentPassword, newLoginId, newPassword })),

  /** 비밀번호 찾기: 등록 여부와 관계없이 항상 같은 응답 */
  requestPasswordReset: (email: string) =>
    unwrap<null>(api.post("/auth/password-reset/request", { email })),

  /** 재설정 화면을 열 때 링크가 아직 쓸 수 있는지만 확인(만료·사용됨·무효면 오류) */
  checkPasswordReset: (token: string) => unwrap<null>(api.post("/auth/password-reset/check", { token })),
  confirmPasswordReset: (token: string, newPassword: string) =>
    unwrap<null>(api.post("/auth/password-reset/confirm", { token, newPassword })),
};
