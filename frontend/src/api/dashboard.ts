import { api, unwrap } from "./client";
import { downloadPost } from "@/lib/download";
import type { HalfDayPart, LeaveBalance, LeavePortion, LeaveRequest, UsageExportBody } from "@/types";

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
  /** 그래프(월별·유형별·부서별) 기간의 첫 달·끝 달("2026-01"). 숫자 카드·직원별 표는 기간과 상관없이 지금 기준 */
  rangeFrom: string;
  rangeTo: string;
  /** 기간의 달마다(빈 달 포함): 사용 일수와 그 달에 쉰 사람 수 */
  monthlyUsage: { year: number; month: number; days: number; people: number }[];
  departmentUsage: { departmentName: string; days: number }[];
  /** 휴가 종류마다 기간 안에 쉰 일수, 많은 종류부터 */
  leaveTypeUsage: { name: string; colorHex: string | null; days: number }[];
  /** 지난달 대비: 지난달 말일 재직 인원 */
  employeesLastMonth: number;
  /** 지난달 대비: 지난달 같은 날 승인 휴가 건수 */
  onLeaveSameDayLastMonth: number;
  /** 지난달 대비: 지난달 말 기준 사용률(지금 기간 사용 중 그 뒤 날짜 몫을 뺌) */
  usageRateLastMonth: number;
}

/** 리포트 그래프 기간(yyyy-MM). 비우면 서버가 올해 1월~12월 */
export interface ReportRange {
  from: string;
  to: string;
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
  admin: (range?: ReportRange) =>
    unwrap<AdminDashboard>(api.get("/dashboard/admin", { params: range ? { from: range.from, to: range.to } : {} })),
  employeeUsage: () => unwrap<EmployeeUsage[]>(api.get("/dashboard/admin/employees")),
};

/** 리포트 범위: 인사관리자·시스템 관리자는 전체, 팀장은 맡은 부서(하위 포함) */
export interface ReportScope {
  all: boolean;
  departmentIds: number[];
}

export const reportApi = {
  scope: () => unwrap<ReportScope>(api.get("/reports/scope")),
  /**
   * 연차현황표 엑셀(비밀번호를 건 파일). 부서·사용자를 고르면 그 대상만(둘을 합침), 아무것도 고르지 않으면 전체.
   * 비밀번호는 메일로만 오고, 메일이 실패하면 파일도 오지 않는다.
   * 저장 이름은 서버가 정한 "연차_사용현황_연도_내려받은날.xlsx"(Content-Disposition)이고, 아래 이름은 머리글이 없을 때만 쓴다.
   */
  usageExport: (body: UsageExportBody) =>
    downloadPost(
      "/reports/leave-usage/export",
      body,
      `연차_사용현황_${body.year}.xlsx`,
      "리포트를 내려받지 못했습니다.",
    ),
};
