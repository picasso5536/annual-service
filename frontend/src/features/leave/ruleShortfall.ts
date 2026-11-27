import type { ConfirmOptions } from "@/components/ui/confirm";
import { formatDays } from "@/lib/leaveFormat";

/**
 * 경조사·공가 규정의 최대 일수보다 적게 고른 신청·등록이면 그 일수, 아니면 null(확인 없이 진행).
 * requested 는 서버와 같은 셈이다(근무일 기준 규정은 근무일, 달력일 기준은 주말·공휴일 포함). 0.5일 규정은 늘 규정 일수와 같아 묻지 않는다.
 * 직원 신청 창(LeaveRequestForm)과 휴가 직접 등록 창(LeaveRegisterDialog)이 같이 쓴다.
 */
export function shortOfRule(
  rule: { days: number } | undefined,
  halfDayRule: boolean,
  requested: number | null | undefined,
): number | null {
  if (!rule || halfDayRule || requested == null) return null;
  return requested > 0 && requested < rule.days ? requested : null;
}

/**
 * 규정보다 적게 고를 때 한 번 더 묻는 확인 창(2026-11-27 사용자 요청). 문구는 두 창이 같고, 동작 이름만 다르다
 * (직원 신청 창 "신청", 휴가 직접 등록 창 "등록").
 */
export function shortOfRuleConfirm(
  rule: { name: string; days: number },
  requested: number,
  action: "신청" | "등록",
): ConfirmOptions {
  return {
    title: `${action} 일수 확인`,
    warning: `${rule.name} 규정의 최대 휴가일은 ${formatDays(rule.days)}일입니다. 정말 ${formatDays(requested)}일만 ${action}하시겠습니까?`,
    confirmText: action,
    cancelText: "돌아가기",
  };
}
