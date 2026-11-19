import axios, { AxiosError } from "axios";
import { useMaintenanceStore } from "@/store/maintenance";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";
import { checkMeResponse } from "@/lib/signedInUser";

/**
 * 백엔드 표준 응답 형태.
 */
export interface ApiEnvelope<T> {
  success: boolean;
  data: T;
  error: { code: string; message: string; details?: unknown } | null;
}

/**
 * 이 탭의 ID. 데이터를 바꾸는 요청에 X-Client-Id 로 실어 보내면, 서버가 실시간 신호에 그대로 담아 준다
 * → 바꾼 탭은 자기 신호를 무시한다(이미 스스로 다시 불러옴). randomUUID 는 HTTPS·localhost 에서만 있다.
 */
export const CLIENT_ID: string =
  typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
    ? crypto.randomUUID()
    : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;

/**
 * 인증은 서버 세션(HttpOnly 쿠키)으로 처리되어 브라우저가 자동 전송한다.
 * CSRF: 서버가 내려준 XSRF-TOKEN 쿠키 값을 axios 가 X-XSRF-TOKEN 헤더로 자동 첨부(같은 출처 요청).
 */
export const api = axios.create({
  baseURL: "/api",
  headers: { "Content-Type": "application/json", "X-Client-Id": CLIENT_ID },
  xsrfCookieName: "XSRF-TOKEN",
  xsrfHeaderName: "X-XSRF-TOKEN",
});

// 앱 초기 로그인 확인(/auth/me)과 로그인 시도 자체의 401 은 호출부에서 처리
const SKIP_REDIRECT_URLS = ["/auth/me", "/auth/login"];

/**
 * 세션이 없어서(만료·로그아웃·퇴사 처리) 받은 401 인지. 서버는 이때 오류 코드 UNAUTHORIZED 를 준다.
 * 그 외 코드의 401(예: 로그인 실패)은 입력 오류라 로그인 페이지로 보내지 않는다.
 */
function isSessionLost(error: AxiosError): boolean {
  if (error.response?.status !== 401) return false;
  const code = (error.response.data as ApiEnvelope<unknown> | undefined)?.error?.code;
  return !code || code === "UNAUTHORIZED";
}

/**
 * 지금 화면(경로+쿼리)으로 돌아오는 로그인 주소. 페이지를 새로 여는 이동이라 라우터 state 대신 ?from= 에 싣는다
 * (LoginPage 가 safeReturnPath 로 받는다).
 */
export function loginUrlReturningHere(): string {
  const here = window.location.pathname + window.location.search;
  return here === "/" || here.startsWith("/login") ? "/login" : `/login?${new URLSearchParams({ from: here })}`;
}

/**
 * 이동해도 되는 이 사이트 안의 경로인지(로그인 뒤 돌아갈 곳, 알림 링크). 아니면 null.
 * 브라우저는 주소의 탭·줄바꿈을 지우고 "\"를 "/"로 읽으므로 "/\t/evil.com"·"/\evil.com"도 다른 사이트가 된다:
 * 그런 문자는 아예 받지 않고, 실제로 풀어 본 주소가 같은 사이트일 때만 경로를 돌려준다.
 */
export function safeReturnPath(path: string | null | undefined): string | null {
  // eslint-disable-next-line no-control-regex
  if (!path || !path.startsWith("/") || /[\u0000-\u001f\u007f\\]/.test(path)) return null;
  try {
    const url = new URL(path, window.location.origin);
    return url.origin === window.location.origin ? url.pathname + url.search + url.hash : null;
  } catch {
    return null;
  }
}

/**
 * 403 이 한꺼번에 여러 개 와도 내 정보는 한 번만 다시 받는다. store/auth 가 이 파일을 쓰므로 순환을 피해 늦게 불러온다.
 */
/** 휴직 중(확정된 휴직 기간 안)이라 서버가 로그인·화면 사용을 막을 때의 오류 코드(403). 안내에 휴직 기간이 들어 있다 */
export const ABSENCE_LOGIN_BLOCKED = "ABSENCE_LOGIN_BLOCKED";

/**
 * 휴직 중이라 막혔다: 저장하지 않은 입력을 버리고 로그인 상태를 지워 로그인 화면으로 보내며, 로그인 화면은 서버 안내
 * (휴직 기간)로 휴직 안내 전체 화면을 보인다(자동 로그아웃 등 앞의 안내는 지운다).
 * 페이지를 새로 열지 않고 상태만 바꾼다(새로 열면 안내가 사라진다). 여러 요청이 한꺼번에 막혀도 같은 상태가 될 뿐이다.
 * store/auth 가 이 파일을 쓰므로 순환을 피해 늦게 불러온다.
 */
function signOutForAbsence(message: string) {
  useUnsavedChangesStore.getState().discardAll();
  void import("@/store/auth").then(({ useAuthStore }) => {
    useAuthStore.setState({
      user: null,
      initialized: true,
      loadError: null,
      signedOutNotice: null,
      absenceBlock: message,
    });
  });
}

let roleRefresh: Promise<void> | null = null;
function refreshRoleSoon() {
  roleRefresh ??= import("@/store/auth")
    .then(({ useAuthStore }) => useAuthStore.getState().refreshMe())
    .finally(() => {
      roleRefresh = null;
    });
}

api.interceptors.response.use(
  (res) => {
    // 내 정보 응답(세션 연장·실시간 재연결·새로 받기)이 이 탭 화면의 사람과 다르면 같은 브라우저에서 다른 사람이
    // 로그인한 것이다: 이 탭의 화면을 버리고 새로 연다(Fable 점검 M6, lib/signedInUser)
    if (res.config.url === "/auth/me") {
      checkMeResponse((res.data as ApiEnvelope<{ id?: unknown } | null> | undefined)?.data?.id);
    }
    return res;
  },
  (error: AxiosError) => {
    const url = error.config?.url ?? "";
    // 시스템 점검(데이터 복원 중) → 화면 전체에 점검 안내(MaintenanceOverlay)
    if (
      error.response?.status === 503 &&
      (error.response.data as ApiEnvelope<unknown> | undefined)?.error?.code === "MAINTENANCE"
    ) {
      useMaintenanceStore.getState().setActive(true);
    }
    // 권한 없음(403 FORBIDDEN): 이 탭이 열린 뒤 권한이 바뀌었을 수 있다(예: 팀장 → 사원). 내 정보를 다시 받아
    // 화면의 권한을 맞추면 ProtectedRoute 가 접근 금지 화면으로 바꾼다(2026-10-22 사용자 테스트)
    if (
      error.response?.status === 403 &&
      (error.response.data as ApiEnvelope<unknown> | undefined)?.error?.code === "FORBIDDEN"
    ) {
      refreshRoleSoon();
    }
    // 휴직 시작일이 되어 켜져 있던 화면이 막혔다(휴직 결정 7). 로그인 시도 자체의 거부는 로그인 화면이 직접 휴직 안내로 바꾼다
    const body = error.response?.data as ApiEnvelope<unknown> | undefined;
    if (error.response?.status === 403 && body?.error?.code === ABSENCE_LOGIN_BLOCKED && url !== "/auth/login") {
      signOutForAbsence(body.error.message);
    }
    if (
      isSessionLost(error) &&
      !SKIP_REDIRECT_URLS.includes(url) &&
      window.location.pathname !== "/login"
    ) {
      // 세션 만료·강제 종료 → 로그인 페이지로(다시 로그인하면 보던 화면으로)
      useUnsavedChangesStore.getState().discardAll();
      window.location.href = loginUrlReturningHere();
    }
    return Promise.reject(error);
  },
);

/** 응답 envelope 에서 data 만 추출하고, 오류 메시지를 표준화한다. */
export function unwrap<T>(promise: Promise<{ data: ApiEnvelope<T> }>): Promise<T> {
  return promise.then((res) => res.data.data);
}

/** axios 오류에서 서버 오류 코드(ErrorCode 이름)를 뽑아낸다. 없으면 null. */
export function extractErrorCode(err: unknown): string | null {
  if (axios.isAxiosError(err)) {
    const body = err.response?.data as ApiEnvelope<unknown> | undefined;
    return body?.error?.code ?? null;
  }
  return null;
}

/** axios 오류에서 사용자에게 보여줄 메시지를 뽑아낸다. */
export function extractErrorMessage(err: unknown, fallback = "요청 처리 중 오류가 발생했습니다."): string {
  if (axios.isAxiosError(err)) {
    const body = err.response?.data as ApiEnvelope<unknown> | undefined;
    if (body?.error?.message) return body.error.message;
  }
  return fallback;
}
