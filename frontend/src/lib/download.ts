import { CLIENT_ID, loginUrlReturningHere, type ApiEnvelope } from "@/api/client";
import { useMaintenanceStore } from "@/store/maintenance";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";
import type { ProtectedDownloadResult } from "@/types";

/** 서버가 비밀번호를 보낸 메일 주소(일부 가림)를 담아 주는 응답 머리글(ProtectedExportService.MAIL_TO_HEADER) */
const MAIL_TO_HEADER = "X-Password-Mail-To";

/**
 * 파일 내려받기(백업). 서비스 워커가 /api 로 가는 페이지 이동을 가로채지 않도록 링크 대신 fetch 로 받아 저장한다.
 * axios 를 거치지 않으므로 api/client 와 같게 처리한다:
 * - 오류 응답이면 서버 문구로 Error 를 던진다(오류 JSON 을 .xlsx 로 저장하지 않게).
 * - 세션이 끊겼으면(401) 로그인 화면으로, 점검 중(503 MAINTENANCE)이면 점검 안내를 띄운다.
 *
 * @throws Error 사용자에게 보여 줄 문구
 */
export async function downloadFile(url: string, fileName: string, failMessage: string): Promise<void> {
  const res = await fetch(url, { credentials: "same-origin" });
  await save(res, fileName, failMessage);
}

/**
 * 본문(JSON)을 POST 로 보내 파일을 받는다(비밀번호를 건 엑셀, 2026-10-30). 사유는 개인정보일 수 있어 주소에 넣지 않는다.
 * axios 처럼 CSRF 토큰(XSRF-TOKEN 쿠키 → X-XSRF-TOKEN)과 탭 ID(X-Client-Id)를 싣는다.
 *
 * @param path /api 다음 경로(예: "/reports/leave-usage/export")
 * @returns 비밀번호를 보낸 메일 주소(일부 가림)
 * @throws Error 사용자에게 보여 줄 문구(메일 실패면 서버가 파일을 주지 않고 안내를 준다)
 */
export async function downloadPost(
  path: string,
  body: unknown,
  fileName: string,
  failMessage: string,
): Promise<ProtectedDownloadResult> {
  const headers: Record<string, string> = { "Content-Type": "application/json", "X-Client-Id": CLIENT_ID };
  const csrf = readCookie("XSRF-TOKEN");
  if (csrf) headers["X-XSRF-TOKEN"] = csrf;
  const res = await fetch(`/api${path}`, {
    method: "POST",
    credentials: "same-origin",
    headers,
    body: JSON.stringify(body),
  });
  await save(res, fileName, failMessage);
  const mailTo = res.headers.get(MAIL_TO_HEADER);
  return { mailTo: mailTo ? decodeURIComponent(mailTo) : null };
}

/** 응답이 오류면 서버 문구로 던지고, 아니면 파일로 저장한다 */
async function save(res: Response, fileName: string, failMessage: string): Promise<void> {
  if (!res.ok) {
    let body: ApiEnvelope<unknown> | undefined;
    try {
      body = (await res.json()) as ApiEnvelope<unknown>;
    } catch {
      // JSON 이 아닌 오류(프록시 등)
    }
    const code = body?.error?.code;
    if (res.status === 503 && code === "MAINTENANCE") useMaintenanceStore.getState().setActive(true);
    if (res.status === 401 && (!code || code === "UNAUTHORIZED")) {
      useUnsavedChangesStore.getState().discardAll();
      window.location.href = loginUrlReturningHere();
    }
    throw new Error(body?.error?.message ?? failMessage);
  }
  const href = URL.createObjectURL(await res.blob());
  const a = document.createElement("a");
  a.href = href;
  // 서버가 정한 이름(예: 연차_사용현황_2026_20261127.xlsx)이 있으면 그것으로, 없으면 화면이 넘긴 이름으로 저장한다
  a.download = serverFileName(res) ?? fileName;
  // 일부 브라우저는 문서에 붙인 링크만 내려받고, 바로 해제하면 받기 전에 사라진다
  document.body.appendChild(a);
  a.click();
  a.remove();
  window.setTimeout(() => URL.revokeObjectURL(href), 10_000);
}

/**
 * 응답 머리글 Content-Disposition 의 파일 이름. 한글 이름(filename*=UTF-8'')을 먼저, 없으면 filename="…" 을 쓴다.
 * 머리글이 없거나 읽을 수 없으면 null.
 */
function serverFileName(res: Response): string | null {
  const header = res.headers.get("Content-Disposition");
  if (!header) return null;
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(header)?.[1];
  if (encoded) {
    try {
      return decodeURIComponent(encoded.trim());
    } catch {
      // 잘못 인코딩된 이름이면 아래 filename 으로
    }
  }
  return /filename="([^"]+)"/i.exec(header)?.[1] ?? null;
}

function readCookie(name: string): string | null {
  const found = document.cookie.split("; ").find((c) => c.startsWith(`${name}=`));
  return found ? decodeURIComponent(found.slice(name.length + 1)) : null;
}
