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
  /** 내 휴가에도 이 부서 설정이 적용됨(위에 결재할 팀장이 없는 최상위 팀장의 소속 부서) */
  appliesToMe: boolean;
}

/**
 * 내가 다룰 수 있는 자동 승인 설정: 내가 팀장인 부서마다. "내 연차 자동 승인"은 없다(최상위 팀장은 자기 부서 설정을 따름).
 * 위로 끝까지 팀장이 없는 부서는 자동 승인이 없다(인사관리자가 결재함에서 결재).
 */
export interface TeamSettings {
  departments: DepartmentAutoApproval[];
}

/** 저장 결과: 켜는 순간 이미 들어온 결재도 처리한 건수 */
export interface TeamSettingsSaveResult {
  settings: TeamSettings;
  approved: number;
  /** 날짜가 지나 자동 취소한 결재 대기 신청 */
  expired: number;
  /** 사람이 처리하도록 남은 수(승인 검사에 걸린 신청, 이미 시작한 휴가의 취소 요청) */
  leftPending: number;
  cancelled: number;
  /** 남은 건마다 "이름 날짜: 사유" */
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

export interface TeamSettingsSave {
  departments: { departmentId: number; requests: boolean; cancellations: boolean }[];
}

export const teamApi = {
  members: () => unwrap<TeamMember[]>(api.get("/team/members")),
  settings: () => unwrap<TeamSettings>(api.get("/team/settings")),
  save: (body: TeamSettingsSave) => unwrap<TeamSettingsSaveResult>(api.put("/team/settings", body)),
};
