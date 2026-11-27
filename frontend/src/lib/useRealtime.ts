import { useEffect } from "react";
import axios from "axios";
import { useQueryClient } from "@tanstack/react-query";
import { authApi } from "@/api/auth";
import { CLIENT_ID } from "@/api/client";
import { useAuthStore } from "@/store/auth";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";

/** 신호가 몰려 오면 한 번에 묶어 다시 불러온다 */
const REFRESH_DELAY_MS = 400;
/** 다시 불러오기 사이의 최소 간격. 누가 저장을 계속 보내도 이 탭은 2초에 한 번만 다시 불러온다(보안 점검 L11) */
const REFRESH_MIN_GAP_MS = 2_000;
/** 연결을 서버가 거절했을 때(점검 중 등) 다시 시도하기까지 */
const RETRY_MS = 10_000;

/**
 * "signed-out" 신호를 받고 확인해 보니 로그인이 끊겼을 때 로그인 화면에 보이는 안내. 서버는 이유를 싣지 않으므로
 * (다른 곳의 로그아웃·비밀번호 변경·재설정, 퇴사 처리, 휴직 시작 등) 어느 경우에도 맞는 문장으로 둔다.
 */
export const SIGNED_OUT_ELSEWHERE_NOTICE =
  "다른 곳에서 로그아웃되었거나 계정 상태가 바뀌어 로그아웃되었습니다. 다시 로그인해 주세요.";

/**
 * 실시간 갱신(SSE, GET /api/realtime). 누가 데이터를 바꾸면 서버가 "바뀜" 신호만 보내고,
 * 이 탭은 지금 화면에 떠 있는 데이터만 다시 불러온다(TanStack Query invalidate → 보이는 쿼리만 다시 요청).
 *
 * - 내가 바꾼 신호(origin = 이 탭)는 무시한다. 저장한 화면이 이미 스스로 다시 불러왔다.
 *   서버는 탭 ID 를 바꾼 사람의 연결에만 싣고 다른 사람에게는 빈 값을 보낸다(보안 점검 L20).
 * - 신호는 0.4초 묶어 한 번에, 다시 불러오기는 2초에 한 번까지만 한다(보안 점검 L11).
 * - 보이지 않는 탭은 연결을 끊는다(HTTP 로 운영할 때 탭이 많으면 연결 수 제한에 걸린다).
 *   다시 보이면 연결해 한 번 새로 불러온다. 로그인 유지는 하지 않는다(입력이 없으면 자동 로그아웃, useIdleLogout).
 * - 연결이 끊겼다 붙으면(서버 재시작, 30분마다 다시 연결) 놓친 신호가 있을 수 있어 한 번 새로 불러온다.
 * - 로그인이 끊겨 연결이 거절되면 로그인 화면으로 보낸다.
 * - 다른 곳에서 로그아웃(모든 기기)·비밀번호 변경·퇴사 처리로 로그인이 끊기면 서버가 "signed-out" 을 보낸다.
 *   로그인 상태를 바로 확인해 끊겼으면 로그인 화면으로({@link SIGNED_OUT_ELSEWHERE_NOTICE} 안내), 아직 살아 있으면 다시 연결한다.
 *   그 밖의 401(세션 만료로 연결 거절 등)은 안내 없이 로그인 화면으로 간다.
 *   비밀번호를 바꾼 그 브라우저(남긴 세션)의 연결에는 서버가 보내지 않는다.
 * - 한 사람의 연결은 10개까지다. 넘으면 서버가 가장 오래된 연결에 "replaced" 를 보내고 닫는다.
 *   그 탭은 다시 연결하지 않고 있다가, 다시 보일 때 연결해 한 번 새로 불러온다.
 */
export function useRealtime(enabled: boolean) {
  const qc = useQueryClient();

  useEffect(() => {
    if (!enabled) return;
    let source: EventSource | null = null;
    let missed = false;
    let stopped = false;
    let refreshTimer: ReturnType<typeof setTimeout> | undefined;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    /** 연달아 연결이 거절된 횟수. 첫 번째는 바로 확인(다른 곳에서 로그아웃된 탭을 다시 열었을 때 곧바로 로그인 화면으로) */
    let refused = 0;

    /** 마지막으로 다시 불러온 시각 */
    let lastRefresh = 0;

    // 이미 예약돼 있으면 새 신호는 그 예약에 묶는다. 예약을 미루지 않는다: 미루면 0.4초보다 촘촘히 오는 신호에
    // 다시 불러오기가 끝없이 밀려 화면이 아예 갱신되지 않았다
    const refresh = () => {
      if (refreshTimer !== undefined) return;
      const wait = Math.max(REFRESH_DELAY_MS, lastRefresh + REFRESH_MIN_GAP_MS - Date.now());
      refreshTimer = setTimeout(() => {
        refreshTimer = undefined;
        lastRefresh = Date.now();
        void qc.invalidateQueries();
      }, wait);
    };

    const close = () => {
      source?.close();
      source = null;
    };

    // 서버가 연결을 거절했다(로그아웃됨·점검 중 등): 로그인 상태를 확인하고 다시 연결.
    // signedOut 은 서버의 "signed-out" 신호로 확인하는 경우다. 그때 끊겼으면 로그인 화면에 이유를 알린다
    const retryLater = (delay = RETRY_MS, signedOut = false) => {
      clearTimeout(retryTimer);
      retryTimer = setTimeout(async () => {
        if (stopped) return;
        try {
          await authApi.me();
          open();
        } catch (err) {
          if (axios.isAxiosError(err) && err.response?.status === 401) {
            // 로그인이 끊겨 저장할 수 없으니 "저장하시겠습니까?"는 묻지 않는다
            useUnsavedChangesStore.getState().discardAll();
            // → 로그인 화면(돌아올 주소 기억). 이 탭이 이미 로그인 상태를 지웠으면(이 탭의 로그아웃·처음 관리 계정 변경)
            // 그쪽 안내를 따르고 덧붙이지 않는다
            useAuthStore.setState((s) => ({
              user: null,
              ...(signedOut && !stopped && s.user ? { signedOutNotice: SIGNED_OUT_ELSEWHERE_NOTICE } : {}),
            }));
          } else {
            retryLater(RETRY_MS, signedOut);
          }
        }
      }, delay);
    };

    const open = () => {
      if (source || stopped || document.visibilityState !== "visible") return;
      const es = new EventSource("/api/realtime");
      source = es;
      es.addEventListener("connected", () => {
        refused = 0;
        if (missed) {
          missed = false;
          refresh();
        }
      });
      es.addEventListener("change", (e) => {
        let origin = "";
        try {
          origin = JSON.parse((e as MessageEvent<string>).data).origin ?? "";
        } catch {
          // 형식이 달라도 다시 불러오면 된다
        }
        if (origin !== CLIENT_ID) refresh();
      });
      // 같은 사람의 연결이 너무 많아(10개 넘음) 서버가 가장 오래된 이 연결을 닫았다.
      // 스스로 다시 연결하면 다른 탭을 밀어내는 반복이 생기므로, 이 창이 다시 보일 때(visibilitychange)만 연결한다
      es.addEventListener("replaced", () => {
        es.close();
        if (source === es) source = null;
        missed = true;
      });
      es.addEventListener("signed-out", () => {
        es.close();
        if (source === es) source = null;
        missed = true;
        retryLater(0, true);
      });
      es.onerror = () => {
        missed = true;
        // 네트워크가 끊긴 경우는 브라우저가 알아서 다시 연결한다(CONNECTING). 응답 오류면 CLOSED
        if (es.readyState === EventSource.CLOSED && source === es) {
          source = null;
          retryLater(refused++ === 0 ? 0 : RETRY_MS);
        }
      };
    };

    const onVisibility = () => {
      if (document.visibilityState === "visible") {
        open();
      } else {
        close();
        missed = true;
      }
    };

    onVisibility();
    document.addEventListener("visibilitychange", onVisibility);
    return () => {
      stopped = true;
      document.removeEventListener("visibilitychange", onVisibility);
      close();
      clearTimeout(refreshTimer);
      clearTimeout(retryTimer);
    };
  }, [enabled, qc]);
}
