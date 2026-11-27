import { create } from "zustand";
import { roleIncludes, type Me, type Role } from "@/types";
import axios from "axios";
import { authApi } from "@/api/auth";
import { ABSENCE_LOGIN_BLOCKED, extractErrorCode, extractErrorMessage } from "@/api/client";
import { queryClient } from "@/lib/queryClient";
import { announceSignIn, rememberShownUser } from "@/lib/signedInUser";

interface AuthState {
  user: Me | null;
  initialized: boolean;
  /** 앱을 열 때 로그인 확인이 401 이 아닌 오류(서버 오류·네트워크)로 실패했으면 안내 문구. 로그인 화면으로 보내지 않고 다시 시도하게 한다 */
  loadError: string | null;
  /** 로그인 화면에 보여 줄 안내(예: 자동 로그아웃됨). 다시 로그인하면 지운다 */
  signedOutNotice: string | null;
  /**
   * 휴직 중이라 막혔을 때의 서버 안내(휴직 기간이 들어 있다). 있으면 로그인 화면 대신 휴직 안내 전체 화면을 보인다.
   * 로그인 시도 거부·켜져 있던 화면이 막힘·앱을 열 때 내 정보 확인 거부 세 경우 모두 여기에 넣는다(2026-11-19 사용자 요청).
   * 메모리에만 두므로 새로 고침하면 사라진다(세션이 남아 있으면 내 정보 확인이 다시 넣는다)
   */
  absenceBlock: string | null;
  login: (email: string, password: string) => Promise<void>;
  loadMe: () => Promise<void>;
  /** 로그인한 채로 내 정보(이름·부서·권한)만 다시 받는다. 실패하면 그대로 둔다(세션이 끊겼으면 다음 요청이 로그인 화면으로 보냄) */
  refreshMe: () => Promise<void>;
  logout: () => Promise<void>;
  hasAnyRole: (...roles: Role[]) => boolean;
  isManager: () => boolean;
}

/**
 * 인증 상태. 인증 정보 자체는 서버 세션(HttpOnly 쿠키)에만 있고 브라우저 저장소에 두지 않는다.
 * 로그인·로그아웃 시 서버가 CSRF 토큰을 폐기하므로 직후 새 토큰을 받는다.
 */
export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  initialized: false,
  loadError: null,
  signedOutNotice: null,
  absenceBlock: null,

  login: async (email, password) => {
    await authApi.csrf();
    const user = await authApi.login(email, password);
    await authApi.csrf();
    set({ user, initialized: true, loadError: null, signedOutNotice: null, absenceBlock: null });
    // 같은 브라우저의 다른 탭에 "이 사람이 로그인했다"고 알린다(다른 사람 화면이면 그 탭이 새로 열린다, lib/signedInUser)
    announceSignIn(user.id);
  },

  loadMe: async () => {
    try {
      await authApi.csrf();
      const user = await authApi.me();
      set({ user, initialized: true, loadError: null });
    } catch (err) {
      const sessionLost = axios.isAxiosError(err) && err.response?.status === 401;
      // 휴직 중이면 휴직 안내 화면으로(api/client 도 같은 값을 넣지만, 로그인 화면이 잠깐 비치지 않게 여기서 바로 넣는다)
      const onAbsence = extractErrorCode(err) === ABSENCE_LOGIN_BLOCKED;
      set({
        user: null,
        initialized: true,
        loadError:
          sessionLost || onAbsence
            ? null
            : extractErrorMessage(err, "서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요."),
        ...(onAbsence ? { absenceBlock: extractErrorMessage(err), signedOutNotice: null } : {}),
      });
    }
  },

  refreshMe: async () => {
    if (!get().user) return;
    try {
      const user = await authApi.me();
      set({ user });
    } catch {
      // 그대로 둔다
    }
  },

  logout: async () => {
    try {
      await authApi.logout();
    } finally {
      // 로그아웃 응답보다 이 탭의 실시간 연결에 온 "signed-out" 확인이 먼저 끝나 "다른 곳에서 로그아웃" 안내가 붙었어도 지운다
      set({ user: null, signedOutNotice: null });
      await authApi.csrf().catch(() => undefined);
    }
  },

  hasAnyRole: (...roles) => {
    const user = get().user;
    if (!user) return false;
    return roles.some((r) => roleIncludes(user.role, r));
  },

  isManager: () => {
    const user = get().user;
    if (!user) return false;
    return roleIncludes(user.role, "HR_ADMIN");
  },
}));

// 로그인한 사람이 바뀌면(로그아웃, 다른 계정 로그인, 세션이 끊겨 로그인 화면으로) 앞사람의 화면 데이터를 지운다.
// 그대로 두면 공용 PC에서 다음 사람에게 30초 동안 앞사람의 잔여 연차·결재 대기·알림이 보인다.
// 이 탭 화면의 사람도 lib/signedInUser 에 알려, 다른 탭의 로그인·/auth/me 응답이 다른 사람이면 화면을 새로 연다(Fable 점검 M6).
useAuthStore.subscribe((state, prev) => {
  if (state.user?.id !== prev.user?.id) {
    queryClient.clear();
    rememberShownUser(state.user?.id ?? null);
  }
});
