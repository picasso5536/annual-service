package com.company.leave.dashboard.dto;

import com.company.leave.leave.dto.LeaveBalanceResponse;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class DashboardDtos {

    private DashboardDtos() {
    }

    /**
     * 그래프 한 달: 그 달에 쉰 날의 사용 일수와 그 달에 하루라도 쉰 사람 수(사용 인원).
     *
     * @param year  연도(고른 기간이 해를 걸치면 달 이름에 붙인다)
     * @param people 그 달에 승인된 휴가로 쉰 날이 있는 사람 수
     */
    public record MonthlyUsage(int year, int month, BigDecimal days, long people) {
    }

    /** 휴가 유형별 비중: 종류 이름·색과 고른 기간 안에 쉰 일수 */
    public record LeaveTypeUsage(String name, String colorHex, BigDecimal days) {
    }

    public record DepartmentUsage(String departmentName, BigDecimal days) {
    }

    public record AdminDashboard(
            long totalEmployees,
            int onLeaveToday,
            long pendingApprovals,
            BigDecimal totalGranted,
            /** 일반 포상으로 더한 일수의 합계 */
            BigDecimal totalAwarded,
            BigDecimal totalUsed,
            /** 지난 기간에 당겨쓴 연차를 갚은 몫의 합계(0 이하, 양수 이월은 없음). 사용률 분모 = 부여 + 포상 + carriedOver(당겨쓴 연차 차감) */
            BigDecimal totalCarriedOver,
            double usageRate,
            /** 그래프(월별·유형별·부서별) 기간의 첫 달·끝 달("2026-01") */
            String rangeFrom,
            String rangeTo,
            List<MonthlyUsage> monthlyUsage,
            List<DepartmentUsage> departmentUsage,
            List<LeaveTypeUsage> leaveTypeUsage,
            /** 지난달 대비: 지난달 말일에 재직하던 인원(입사일·퇴사일로 셈, 지금 휴직자는 뺌) */
            long employeesLastMonth,
            /** 지난달 대비: 지난달 같은 날(없으면 그달 말일) 승인 휴가 건수 */
            int onLeaveSameDayLastMonth,
            /** 지난달 대비: 지금 연차 기간 사용 중 지난달 말일 이후 날짜의 몫을 뺀 사용률 */
            double usageRateLastMonth) {
    }

    /**
     * 리포트 › 회사 현황의 직원별 사용: 직원마다 지금 쓰고 있는 연차 기간의 잔액(관리자 대시보드 사용률과 같은 기준).
     *
     * @param awarded   일반 포상으로 더한 일수
     * @param usageRate 사용 ÷ (부여 + 포상 + carriedOver(당겨쓴 연차 차감)) × 100, 소수 첫째 자리. 쓸 수 있던 연차가 없으면 0
     */
    public record EmployeeUsage(
            Long employeeId,
            String name,
            String departmentName,
            LocalDate periodStart,
            LocalDate periodEnd,
            BigDecimal granted,
            BigDecimal awarded,
            BigDecimal carriedOver,
            BigDecimal used,
            BigDecimal remaining,
            double usageRate) {
    }

    public record PersonalDashboard(
            LeaveBalanceResponse balance,
            long pendingCount,
            List<LeaveRequestDtos.Response> upcoming,
            int teamOnLeaveToday,
            List<TeamLeave> teamLeaves) {
    }

    /**
     * 팀 일정 카드(이번 주 팀 일정): 이번 주(월~일)와 겹치는 같은 부서 사람(본인 포함)의 승인된 휴가. 사유는 넣지 않는다.
     *
     * @param portion        종일·반차·시간차
     * @param leaveTypeColor 종류 색(목록의 점). 동료에게 숨긴 종류면 null(가린 "휴가"라 색도 보이지 않게)
     * @param halfDayPart    반차면 오전·오후, 아니면 null
     */
    public record TeamLeave(Long employeeId, String employeeName, String leaveTypeName, DayPortion portion,
                            LocalDate startDate, LocalDate endDate, String leaveTypeColor, HalfDayPart halfDayPart) {
    }
}
