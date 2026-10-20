import { api, unwrap } from "./client";
import type { DayLeaveDto } from "./calendar";

/** 신청·취소 자동 승인 스위치 한 쌍 */
export interface AutoApprovalSwitches {
  requests: boolean;
  cancellations: boolean;
}

export interface DepartmentAutoApproval extends AutoApprovalSwitches {
  departmentId: number;
  departmentName: string;
}

/**
 * 내가 다룰 수 있는 자동 승인 설정.
 * self: 자가 승인할 수 있는 사람(위에 결재할 팀장이 없음)만, leadless: 인사관리자·시스템 관리자만. 그 외 null
 */
export interface TeamSettings {
  departments: DepartmentAutoApproval[];
  self: AutoApprovalSwitches | null;
  leadless: AutoApprovalSwitches | null;
}

/** 저장 결과: 켜는 순간 이미 들어온 결재도 처리한 건수 */
export interface TeamSettingsSaveResult {
  settings: TeamSettings;
  approved: number;
  leftPending: number;
  cancelled: number;
  /** 결재 대기로 남은 신청마다 "이름 날짜: 사유" */
  leftReasons: string[];
}

export interface TeamMember {
  id: number;
  name: string;
  departmentName: string | null;
  position: string | null;
  /** 지금 연차 기간의 남은 연차 */
  remainingDays: number;
  today: DayLeaveDto[];
  thisWeek: DayLeaveDto[];
  /** 결재 대기 수(신청 + 취소 요청) */
  pendingCount: number;
}

export const teamApi = {
  members: () => unwrap<TeamMember[]>(api.get("/team/members")),
  settings: () => unwrap<TeamSettings>(api.get("/team/settings")),
  save: (body: { departments: { departmentId: number; requests: boolean; cancellations: boolean }[]; self: AutoApprovalSwitches | null; leadless: AutoApprovalSwitches | null }) =>
    unwrap<TeamSettingsSaveResult>(api.put("/team/settings", body)),
};
