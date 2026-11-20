import { create } from "zustand";

/**
 * 넓은 화면의 메뉴(첫 번째 사이드바)와 두 번째 사이드바(시스템 관리·운영 › 관리)를 접었는지(2026-11-20 사용자 요청).
 * 접으면 아이콘만 남는다. 이 브라우저에 기억한다(저장소를 쓸 수 없으면 펼친 채로 시작).
 */
const MAIN_KEY = "annualLeave.sidebarCollapsed";
const SECOND_KEY = "annualLeave.secondSidebarCollapsed";

function read(key: string): boolean {
  try {
    return localStorage.getItem(key) === "1";
  } catch {
    return false;
  }
}

function write(key: string, value: boolean) {
  try {
    localStorage.setItem(key, value ? "1" : "0");
  } catch {
    // 저장소를 쓸 수 없으면 기억하지 않는다
  }
}

interface SidebarState {
  mainCollapsed: boolean;
  secondCollapsed: boolean;
  toggleMain: () => void;
  toggleSecond: () => void;
}

export const useSidebarStore = create<SidebarState>((set, get) => ({
  mainCollapsed: read(MAIN_KEY),
  secondCollapsed: read(SECOND_KEY),
  toggleMain: () => {
    const next = !get().mainCollapsed;
    write(MAIN_KEY, next);
    set({ mainCollapsed: next });
  },
  toggleSecond: () => {
    const next = !get().secondCollapsed;
    write(SECOND_KEY, next);
    set({ secondCollapsed: next });
  },
}));
