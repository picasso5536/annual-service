import { useState, type ReactNode } from "react";
import { MANAGED_SETTINGS, type ManagedSettingKey } from "@/lib/pageSections";
import { BlackoutTab, LeaveTypeTab, RulesTab } from "./PolicyPage";
import AbsenceTypeTab from "./AbsenceTypeTab";

/**
 * 운영 › 관리의 설정 화면 네 개: 휴가 종류·휴직 종류·포상 · 경조사 · 공가·블랙아웃. 예전엔 시스템 설정의 탭이었고,
 * 2026-11-19 사용자 요청으로 관리 두 번째 사이드바 "관리" 묶음의 화면이 됐다(주소·이름은 MANAGED_SETTINGS).
 * 내용은 시스템 설정 탭이던 컴포넌트를 그대로 쓴다. 예전 주소(/admin/policy?tab=types 등)는 PolicyPage 가 여기로 바꾼다.
 */

/** 화면 제목 아래 설명(예전 시스템 설정 탭 제목의 설명과 같다) */
const DESCRIPTIONS: Record<ManagedSettingKey, string> = {
  types: "휴가 종류의 단위·차감 방식·색을 관리합니다.",
  absence: "휴직 종류의 구분·연차 계산·최대 기간·사유 필수를 관리합니다.",
  rules: "장기근속 포상, 일반 포상 항목, 경조사·공가 규정을 관리합니다.",
  blackout: "연차를 쓸 수 없는 기간을 정합니다.",
};

/** 다른 관리 화면(포상 관리 등)처럼 제목 + 설명, 오른쪽에 화면의 주 버튼 자리(actions) */
function SettingHeader({ setting, actions }: { setting: ManagedSettingKey; actions?: ReactNode }) {
  return (
    <div className="flex items-end justify-between gap-4">
      <div>
        <h1 className="text-2xl font-bold">{MANAGED_SETTINGS[setting].label}</h1>
        <p className="text-sm text-muted-foreground">{DESCRIPTIONS[setting]}</p>
      </div>
      {actions}
    </div>
  );
}

/** 관리 › 휴가 종류(/admin/leave-types) */
export function LeaveTypesPage() {
  /** 넓은 화면 제목 줄 오른쪽 자리: "휴가 종류 추가"를 여기에 띄운다(2026-10-21 사용자 요청, 시스템 설정 탭 때와 같음) */
  const [headerActions, setHeaderActions] = useState<HTMLDivElement | null>(null);
  return (
    <div className="space-y-6">
      {/* 좁은 화면(1280px 미만)은 예전처럼 표 위 오른쪽에 버튼이 있어(LeaveTypeTab) 이 자리를 숨긴다 */}
      <SettingHeader setting="types" actions={<div ref={setHeaderActions} className="hidden shrink-0 xl:block" />} />
      <LeaveTypeTab headerActions={headerActions} />
    </div>
  );
}

/** 관리 › 휴직 종류(/admin/absence-types) */
export function AbsenceTypesPage() {
  return (
    <div className="space-y-6">
      <SettingHeader setting="absence" />
      <AbsenceTypeTab />
    </div>
  );
}

/** 관리 › 포상 · 경조사 · 공가(/admin/leave-rules) */
export function LeaveRulesPage() {
  return (
    <div className="space-y-6">
      <SettingHeader setting="rules" />
      <RulesTab />
    </div>
  );
}

/** 관리 › 블랙아웃(/admin/blackouts). 금지 기간 표 아래에 겹치는 기존 휴가 처리 방식 카드가 있다(BlackoutTab 안) */
export function BlackoutsPage() {
  return (
    <div className="space-y-6">
      <SettingHeader setting="blackout" />
      <BlackoutTab />
    </div>
  );
}
