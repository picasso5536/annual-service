import { api, unwrap } from "./client";
import type { HalfDayPart, LeaveBalance, LeavePortion, LeaveRequest } from "@/types";

export interface PersonalDashboard {
  balance: LeaveBalance;
  pendingCount: number;
  upcoming: LeaveRequest[];
  teamOnLeaveToday: number;
  /** 이번 주(월~일) 같은 부서 동료(본인 제외)의 승인된 휴가, 시작일 순 */
  teamLeaves: TeamLeave[];
}

export interface TeamLeave {
  employeeId: number;
  employeeName: string;
  leaveTypeName: string;
  portion: LeavePortion;
  startDate: string;
  endDate: string;
  /** 종류 색(목록의 점). 동료에게 숨긴 종류면 null */
  leaveTypeColor: string | null;
  /** 반차면 오전·오후 */
  halfDayPart: HalfDayPart | null;
}

export interface AdminDashboard {
  totalEmployees: number;
  onLeaveToday: number;
  pendingApprovals: number;
  totalGranted: number;
  /** 일반 포상으로 더한 일수의 합계 */
  totalAwarded: number;
  totalUsed: number;
  /** 지난 기간에 당겨쓴 연차를 갚은 몫의 합계(0 이하, 양수 이월은 없음). 사용률 분모 = 부여 + 포상 + carriedOver(당겨쓴 연차 차감) */
  totalCarriedOver: number;
  usageRate: number;
  monthlyUsage: { month: number; days: number }[];
  departmentUsage: { departmentName: string; days: number }[];
}

/** 리포트 › 회사 현황의 직원별 사용: 직원마다 지금 연차 기간의 잔액(회사 사용률과 같은 기준) */
export interface EmployeeUsage {
  employeeId: number;
  name: string;
  departmentName: string | null;
  periodStart: string;
  periodEnd: string;
  granted: number;
  /** 일반 포상으로 더한 일수 */
  awarded: number;
  carriedOver: number;
  used: number;
  remaining: number;
  /** 사용 ÷ (부여 + 포상 + carriedOver(당겨쓴 연차 차감)) × 100, 소수 첫째 자리 */
  usageRate: number;
}

export const dashboardApi = {
  personal: () => unwrap<PersonalDashboard>(api.get("/dashboard/me")),
  admin: () => unwrap<AdminDashboard>(api.get("/dashboard/admin")),
  employeeUsage: () => unwrap<EmployeeUsage[]>(api.get("/dashboard/admin/employees")),
};

/** 리포트 범위: 인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서(하위 포함) */
export interface ReportScope {
  all: boolean;
  departmentIds: number[];
}

export const reportApi = {
  scope: () => unwrap<ReportScope>(api.get("/reports/scope")),
  /** 부서·사용자를 고르면 그 대상만(둘을 합침), 아무것도 고르지 않으면 전체 */
  usageExportUrl: (year: number, departmentIds: number[] = [], employeeIds: number[] = []) => {
    const params = new URLSearchParams({ year: String(year) });
    departmentIds.forEach((id) => params.append("departmentIds", String(id)));
    employeeIds.forEach((id) => params.append("employeeIds", String(id)));
    return `/api/reports/leave-usage/export?${params}`;
  },
};
