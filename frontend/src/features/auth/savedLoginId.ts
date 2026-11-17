import { INITIAL_SYSTEM_LOGIN_ID } from "./passwordSchema";

/** "아이디 저장"으로 기억해 둔 아이디(이 브라우저에만. 비밀번호는 저장하지 않는다) */
const SAVED_LOGIN_ID_KEY = "savedLoginId";

export function readSavedLoginId(): string {
  try {
    return localStorage.getItem(SAVED_LOGIN_ID_KEY) ?? "";
  } catch {
    return "";
  }
}

export function writeSavedLoginId(id: string | null) {
  try {
    if (id) localStorage.setItem(SAVED_LOGIN_ID_KEY, id);
    else localStorage.removeItem(SAVED_LOGIN_ID_KEY);
  } catch {
    // 저장소를 못 쓰면 기억하지 않는다
  }
}

/**
 * 처음 관리 계정의 아이디를 바꾼 뒤: 이 브라우저가 처음 아이디(admin)를 기억하고 있으면 새 아이디로 바꿔 둔다.
 * 다른 아이디를 기억하고 있거나 기억하지 않았으면 그대로 둔다.
 */
export function replaceSavedInitialLoginId(newLoginId: string) {
  if (readSavedLoginId().trim().toLowerCase() === INITIAL_SYSTEM_LOGIN_ID) {
    writeSavedLoginId(newLoginId.trim());
  }
}
