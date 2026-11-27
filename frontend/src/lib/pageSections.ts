/**
 * 탭(보기)이 있는 화면의 탭 이름. 화면의 탭과 상단 위치 표시("시스템 > 연차 정책")가 같이 쓴다.
 * 탭은 주소의 검색어로 고른다(?tab=, 캘린더는 ?view=). 첫 항목이 기본 탭이다.
 */
export interface PageSection {
  value: string;
  label: string;
}

/**
 * 시스템 설정(/admin/policy?tab=). 휴가 종류·휴직 종류·포상 · 경조사 · 공가는 운영 › 관리로 옮겼다
 * (2026-11-19 사용자 요청, MOVED_POLICY_TABS). 블랙아웃도 같은 날 옮겼다가 2026-11-27 사용자 요청(UI 테스트 S09-06)으로
 * 다시 시스템 관리의 탭이 됐다(그동안의 주소 /admin/blackouts 는 App 이 이 탭으로 바꾼다)
 */
export const POLICY_TABS: PageSection[] = [
  { value: "policy", label: "연차 정책" },
  { value: "blackout", label: "블랙아웃" },
  { value: "positions", label: "직급" },
  { value: "holidays", label: "공휴일" },
  { value: "promotion", label: "촉진 · 미사용" },
  { value: "automation", label: "자동화" },
  { value: "backup", label: "백업" },
];

/** 관리 › 휴가 관리(/admin/leaves?tab=). 휴가 종류·포상 · 경조사 · 공가·휴가 목록을 한 화면의 탭으로 묶었다(2026-11-19 사용자 요청) */
export const LEAVES_PATH = "/admin/leaves";
/** 관리 › 휴직 관리(/admin/absences?tab=). 휴직 종류도 이 화면의 탭이다(2026-11-19 사용자 요청) */
export const ABSENCES_PATH = "/admin/absences";
/** 시스템 관리 › 블랙아웃(2026-11-27 운영 › 관리에서 되돌림) */
export const BLACKOUTS_PATH = "/admin/policy?tab=blackout";

/**
 * 휴가 관리 화면의 탭. 휴가 종류·포상 · 경조사 · 공가는 인사관리자·시스템 관리자만, 휴가 목록(예전 결재 › 휴가 목록)은
 * 팀장도 본다(맡은 팀 범위, 2026-11-19 사용자 결정). 인사관리자의 기본 탭은 휴가 종류, 팀장은 휴가 목록 하나
 */
export const LEAVE_MANAGE_TABS: PageSection[] = [
  { value: "types", label: "휴가 종류" },
  { value: "rules", label: "포상 · 경조사 · 공가" },
  { value: "list", label: "휴가 목록" },
];

/** 휴가 관리 탭: 인사관리자·시스템 관리자(manager)가 아니면(팀장) 휴가 목록 하나만 */
export function leaveManageTabs(manager: boolean): PageSection[] {
  return manager ? LEAVE_MANAGE_TABS : LEAVE_MANAGE_TABS.filter((t) => t.value === "list");
}

/** 예전 결재 › 휴가 목록 주소(/approvals?tab=list)가 옮겨 간 곳(2026-11-19 사용자 요청) */
export const LEAVE_LIST_PATH = `${LEAVES_PATH}?tab=list`;

/** 휴직 관리 화면의 탭(인사관리자·시스템 관리자). 휴직 종류는 예전 관리 › 휴직 종류(2026-11-19 사용자 요청으로 합침) */
export const ABSENCE_MANAGE_TABS: PageSection[] = [
  { value: "manage", label: "휴직 관리" },
  { value: "types", label: "휴직 종류" },
];

/**
 * 시스템 설정에서 운영 › 관리로 옮긴 탭(2026-11-19 사용자 요청)의 새 주소와 화면 이름. 키는 예전 시스템 설정 탭 값이다:
 * 예전 주소(/admin/policy?tab=types …, 알림·메일·즐겨찾기)를 새 주소로 바꿀 때 쓴다.
 * 같은 날 후속 요청으로 휴가 종류·포상 · 경조사 · 공가는 휴가 관리의 탭, 휴직 종류는 휴직 관리의 탭이 됐다.
 * 블랙아웃(?tab=blackout)은 2026-11-27 다시 시스템 관리의 탭이 되어 여기서 뺐다.
 */
export const MOVED_POLICY_TABS = {
  types: { to: LEAVES_PATH, label: "휴가 관리" },
  absence: { to: `${ABSENCES_PATH}?tab=types`, label: "휴직 관리" },
  rules: { to: `${LEAVES_PATH}?tab=rules`, label: "휴가 관리" },
} as const satisfies Record<string, { to: string; label: string }>;

type MovedPolicyTab = keyof typeof MOVED_POLICY_TABS;

/** 예전 시스템 설정 탭(?tab=types 등)이 옮겨 간 새 주소와 화면 이름. 옮기지 않은 탭이면 null */
export function movedPolicyTab(tab: string | null | undefined): { to: string; label: string } | null {
  const v = tab?.toLowerCase();
  return v && Object.prototype.hasOwnProperty.call(MOVED_POLICY_TABS, v) ? MOVED_POLICY_TABS[v as MovedPolicyTab] : null;
}

/** 예전 시스템 설정 탭(?tab=types 등)이 옮겨 간 새 주소. 옮기지 않은 탭이면 null */
export function movedPolicyTabPath(tab: string | null | undefined): string | null {
  return movedPolicyTab(tab)?.to ?? null;
}

/** 내 휴가(/my-leaves?tab=) */
export const MY_LEAVES_TABS: PageSection[] = [
  { value: "requests", label: "신청 내역" },
  { value: "awards", label: "포상" },
  { value: "absence", label: "휴직" },
];

/** 포상 관리(/admin/awards?tab=). 포상 신청 결재는 결재함 › 포상 결재 탭(2026-10-27 사용자 결정) */
export const AWARD_TABS: PageSection[] = [
  { value: "grant", label: "지급" },
  { value: "history", label: "기록 · 회수" },
  // 관리 › 휴가 관리 › 포상 · 경조사 · 공가와 같은 카드(두 곳 모두, 2026-10-26 사용자 결정. 2026-11-19 시스템 설정에서 옮김)
  { value: "items", label: "포상 항목" },
  // 포상 신청 자동 승인 스위치. 예전엔 포상 항목 탭 맨 위에 있었다(2026-11-19 사용자 요청으로 따로 탭)
  { value: "auto", label: "자동 승인" },
];

/**
 * 결재 화면(/approvals?tab=, 예전 결재함). 2026-11-19부터 탭은 화면에 두지 않고 운영 › 관리의 두 번째 사이드바
 * "결재" 묶음으로 보여 준다(layouts/adminNav.tsx). "포상 결재"는 인사관리자·시스템 관리자에게만(approvalTabs).
 * "휴직 결재"(?tab=absence-list)는 휴가 목록과 같은 범위(인사관리자는 전 직원, 팀장은 맡은 직원, 2026-11-17 사용자 요청)의
 * 결재 대기 휴직 신청 목록이고(2026-11-23 사용자 요청: 확정·반려·취소는 휴직 관리에서 본다), 승인·반려도 이 목록에서 한다. 같은 날 사용자 요청으로
 * 이름을 "휴직 목록"에서 "휴직 결재"로 바꿨다(주소는 알림·메일이 연결하므로 그대로). 휴직은 휴가와 같은 결재자가 결재한다(결정 3).
 * "휴가 목록"(?tab=list)은 관리 › 휴가 관리의 탭으로 옮겼다(2026-11-19 사용자 요청, 예전 주소는 ApprovalsPage 가 바꾼다).
 */
export const APPROVAL_TABS: PageSection[] = [
  { value: "pending", label: "휴가 결재" },
  { value: "award", label: "포상 결재" },
  { value: "absence-list", label: "휴직 결재" },
];

/** 결재함 탭: 포상을 결재하는 인사관리자·시스템 관리자(manager)만 "포상 결재"가 있다(팀장은 포상을 결재하지 않음, 2026-10-23) */
export function approvalTabs(manager: boolean): PageSection[] {
  return manager ? APPROVAL_TABS : APPROVAL_TABS.filter((t) => t.value !== "award");
}

/** 없어진 결재 항목의 예전 주소(알림·메일에 남아 있다): ?tab=absence(예전 휴직 결재 화면)는 지금의 휴직 결재(?tab=absence-list)로(2026-11-19) */
const APPROVAL_TAB_ALIASES: Record<string, string> = { absence: "absence-list" };

/** 결재 화면의 지금 탭. 예전 주소(?tab=absence)도 바뀐 탭으로 읽는다. 없거나 모르는 값이면 첫 탭 */
export function approvalSectionOf(tabs: PageSection[], value: string | null | undefined): PageSection {
  const v = value?.toLowerCase();
  return sectionOf(tabs, (v && APPROVAL_TAB_ALIASES[v]) || v);
}

/** 팀(/team?tab=) */
export const TEAM_TABS: PageSection[] = [
  { value: "members", label: "팀원 현황" },
  { value: "settings", label: "설정" },
];

/** 리포트(/admin/reports?tab=) */
export const REPORT_TABS: PageSection[] = [
  { value: "excel", label: "연차현황표" },
  { value: "status", label: "회사 현황" },
];

/** 리포트 탭: 맡은 팀만 보는 팀장(limited)에게는 "회사 현황" 대신 "팀 현황"(2026-10-26 사용자 결정) */
export function reportTabs(limited: boolean): PageSection[] {
  return limited ? REPORT_TABS.map((t) => (t.value === "status" ? { ...t, label: "팀 현황" } : t)) : REPORT_TABS;
}

/** 개인 설정(/settings?tab=) */
export const SETTINGS_TABS: PageSection[] = [
  { value: "profile", label: "기본 정보" },
  { value: "password", label: "비밀번호" },
  { value: "mail-cc", label: "휴가 메일 참조" },
];

/** 캘린더 보기(/calendar?view=, 값은 소문자로 주소에 들어간다) */
export const CALENDAR_VIEWS: PageSection[] = [
  { value: "all", label: "전체" },
  { value: "schedule", label: "일정" },
  { value: "department", label: "부서" },
  { value: "personal", label: "개인" },
];

/** 주소의 값으로 탭을 찾는다. 없거나 모르는 값이면 기본(첫) 탭 */
export function sectionOf(sections: PageSection[], value: string | null | undefined): PageSection {
  return sections.find((s) => s.value === value?.toLowerCase()) ?? sections[0];
}
