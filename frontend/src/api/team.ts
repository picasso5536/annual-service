import { api, unwrap } from "./client";
import type { DayLeaveDto } from "./calendar";

/** 신청·취소 자동 승인 스위치 한 쌍 */
export interface AutoApprovalSwitches {
  requests: boolean;
  cancellations: boolean;
}

/** 스위치를 켜면 처리될 결재 한 건 */
export interface WaitingApproval {
  requestId: number;
  employeeName: string;
  leaveTypeName: string;
  startDate: string;
  endDate: string;
  days: number;
}

/** 신청 스위치를 켜면 함께 승인될 결재 대기 휴직 한 건(이 부서 설정을 따르는 것) */
export interface WaitingAbsence {
  absenceId: number;
  employeeName: string;
  typeName: string;
  startDate: string;
  endDate: string;
}

export interface DepartmentAutoApproval extends AutoApprovalSwitches {
  departmentId: number;
  departmentName: string;
  /** 신청 스위치를 켜면 처리될 결재 대기(날짜가 지난 것 포함, 승인 검사에 걸리면 남음). 켜져 있으면 빈 목록 */
  waitingRequests: WaitingApproval[];
  /** 취소 스위치를 켜면 확정될 취소 요청(시작 전 휴가만). 켜져 있으면 빈 목록 */
  waitingCancellations: WaitingApproval[];
  /** 신청 스위치를 켜면 함께 승인될 결재 대기 휴직(겹치는 휴가는 반려·취소). 켜져 있으면 빈 목록 */
  waitingAbsences: WaitingAbsence[];
  /**
   * 팀장 공석인 최상위 부서: 위로 끝까지 결재 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장 없는 부서 사원 휴가)에 적용.
   * 인사관리자·시스템 관리자가 다룬다(2026-10-28)
   */
  vacantTop: boolean;
}

/**
 * 내가 다룰 수 있는 자동 승인 설정: 내가 팀장인 부서마다(그 부서 팀장이 결재하는 팀원 신청에 적용).
 * 인사관리자·시스템 관리자에게는 팀장 공석인 최상위 부서도 나온다(위로 끝까지 팀장이 없는 신청에 적용, 꺼져 있으면 인사관리자가
 * 결재함에서 결재).
 */
export interface TeamSettings {
  departments: DepartmentAutoApproval[];
  /** 내 본인 신청·취소는 설정과 상관없이 늘 자동(인사관리자·위에 결재할 팀장이 없는 팀장, 2026-10-21) */
  ownLeaveAutoApproved: boolean;
}

/** 저장 결과: 켜는 순간 이미 들어온 결재도 처리한 건수 */
export interface TeamSettingsSaveResult {
  settings: TeamSettings;
  approved: number;
  /** 사람이 처리하도록 남은 수(승인 검사에 걸린 신청, 이미 시작한 휴가의 취소 요청) */
  leftPending: number;
  cancelled: number;
  /** 남은 건마다 "이름 날짜: 사유" */
  leftReasons: string[];
  /** 신청 스위치를 켜면서 승인한 결재 대기 휴직 수(못 한 것은 leftPending·leftReasons 에 함께) */
  approvedAbsences: number;
}

export interface TeamMember {
  id: number;
  name: string;
  /** 대표 소속 부서 */
  departmentId: number | null;
  /** 소속 부서 전부(여러 팀을 맡은 팀장은 맡은 팀 모두). 부서 필터가 이 중 하나라도 맞으면 보인다 */
  departmentIds: number[];
  /** 내가 맡은 부서 중 이 사람이 속한 부서(하위 포함). 여러 팀을 맡았을 때 팀마다 따로 본다 */
  teamIds: number[];
  departmentName: string | null;
  position: string | null;
  /** 지금 연차 기간의 남은 연차 */
  remainingDays: number;
  today: DayLeaveDto[];
  thisWeek: DayLeaveDto[];
  /** 결재 대기 수(신청 + 취소 요청) */
  pendingCount: number;
}

/** 같은 부서 동료(사원용 팀원 현황). 남은 연차·결재 대기는 없다. 결재 대기 휴가는 동료에게 보이지 않는다 */
export interface TeamColleague {
  id: number;
  name: string;
  departmentName: string | null;
  position: string | null;
  today: DayLeaveDto[];
  thisWeek: DayLeaveDto[];
}

export interface TeamSettingsSave {
  departments: { departmentId: number; requests: boolean; cancellations: boolean }[];
}

export const teamApi = {
  members: () => unwrap<TeamMember[]>(api.get("/team/members")),
  colleagues: () => unwrap<TeamColleague[]>(api.get("/team/colleagues")),
  settings: () => unwrap<TeamSettings>(api.get("/team/settings")),
  save: (body: TeamSettingsSave) => unwrap<TeamSettingsSaveResult>(api.put("/team/settings", body)),
};
