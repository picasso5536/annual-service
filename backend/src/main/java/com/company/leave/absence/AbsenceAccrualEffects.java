package com.company.leave.absence;

import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.backup.MaintenanceMode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.leave.accrual.AbsenceAccrualSource;
import com.company.leave.leave.accrual.AbsenceSpan;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 휴직이 연차 계산에 주는 영향(휴직 결정 8): 확정·기간 변경·취소 뒤 부여 다시 계산과, 신청·승인·강제 등록·기간 변경 창의 미리보기.
 * 둘 다 같은 계산({@link LeavePeriodCalculator#entitlement(LocalDate, int, LeavePolicy, List)})을 쓴다.
 * "출근 인정" 종류(신청 때 남긴 값)는 아무것도 하지 않는다.
 */
@Component
public class AbsenceAccrualEffects {

    private static final Logger log = LoggerFactory.getLogger(AbsenceAccrualEffects.class);

    private final LeavePeriodCalculator periods;
    private final PolicyService policyService;
    private final AbsenceAccrualSource source;
    private final LeaveGrantService grants;
    private final MaintenanceMode maintenance;

    public AbsenceAccrualEffects(LeavePeriodCalculator periods, PolicyService policyService,
                                 AbsenceAccrualSource source, LeaveGrantService grants, MaintenanceMode maintenance) {
        this.periods = periods;
        this.policyService = policyService;
        this.source = source;
        this.grants = grants;
        this.maintenance = maintenance;
    }

    /**
     * 미리보기: 이 직원의 휴직 [start, end] 가 확정되면(absenceId 가 이미 확정된 휴직이면 그 기간이 [start, end] 로 바뀌면)
     * 달라지는 연차·월차 지급. 지금 확정된 "비율 차감" 휴직을 바탕으로 한다.
     *
     * @param countsAsAttendance 종류(기록이면 신청 때 남긴 값)가 출근 인정인지. 그러면 영향 없음
     * @param absenceId          기록된 휴직(승인·기간 변경 미리보기). 새 신청·강제 등록이면 null
     */
    public AbsenceDtos.AccrualImpact preview(Employee employee, boolean countsAsAttendance, Long absenceId,
                                             LocalDate start, LocalDate end) {
        if (countsAsAttendance) {
            return AbsenceDtos.AccrualImpact.NOT_REDUCING;
        }
        LocalDate hireDate = employee.getHireDate();
        if (hireDate == null) {
            return AbsenceDtos.AccrualImpact.of(List.of());
        }
        List<AbsenceSpan> before = source.reducingSpans(employee.getId());
        List<AbsenceSpan> after = new ArrayList<>();
        LocalDate from = start;
        LocalDate to = end;
        for (AbsenceSpan span : before) {
            if (absenceId != null && absenceId.equals(span.absenceId())) {
                // 기간 변경: 바뀌기 전 날들도 견줄 범위에 넣는다(앞당기면 돌아오는 연차)
                from = span.start().isBefore(from) ? span.start() : from;
                to = span.end().isAfter(to) ? span.end() : to;
                continue;
            }
            after.add(span);
        }
        after.add(new AbsenceSpan(absenceId, start, end));
        LeavePolicy policy = policyService.getActivePolicy();
        // 부여와 같이 연차를 차감하는 휴가를 쓴 날은 휴직 근로일로 세지 않는다(2026-11-19 점검 L). 바뀌기 전·뒤 기간을 함께 덮는다
        List<AbsenceSpan> both = new ArrayList<>(before);
        both.addAll(after);
        return AbsenceDtos.AccrualImpact.of(periods.accrualChanges(hireDate, policy, before, after, from, to,
                periods.annualLeaveDaysWithin(employee.getId(), both)));
    }

    /**
     * 확정·기간 변경·취소 뒤 부여를 다시 계산한다. 바뀐 날(바뀌기 전 기간과 지금 확정 기간을 합친 범위)에 기대는 기간
     * ({@link LeavePeriodCalculator#affectedGrantYears})만 {@link LeaveGrantService#regrantForAbsence} 로 다시 부여한다.
     * 관리자 수동 부여처럼 복원 중이면 막고(503), 연차 부여가 돌고 있으면 409 로 되돌린다(같은 트랜잭션이라 휴직 변경도 함께).
     *
     * @param absence       바뀐 뒤의 휴직(취소면 상태가 CANCELLED)
     * @param previousStart 바뀌기 전 확정 기간의 시작일. 새로 확정되면 null
     * @param previousEnd   바뀌기 전 확정 기간의 종료일. 새로 확정되면 null
     */
    public void recalculate(LeaveOfAbsence absence, LocalDate previousStart, LocalDate previousEnd) {
        if (absence.isCountsAsAttendance()) {
            return;
        }
        Employee employee = absence.getEmployee();
        LocalDate hireDate = employee.getHireDate();
        if (hireDate == null) {
            return;
        }
        LocalDate from = previousStart;
        LocalDate to = previousEnd;
        if (absence.getStatus() == AbsenceStatus.APPROVED) {
            from = from == null || absence.getStartDate().isBefore(from) ? absence.getStartDate() : from;
            to = to == null || absence.getEndDate().isAfter(to) ? absence.getEndDate() : to;
        }
        if (from == null || to == null) {
            return;
        }
        SortedSet<Integer> years = periods.affectedGrantYears(hireDate, from, to, policyService.getActivePolicy());
        List<Integer> regranted = maintenance.runDataJob(() -> grants.regrantForAbsence(employee.getId(), years));
        if (!regranted.isEmpty()) {
            // 로그에는 이름 대신 번호만 남긴다
            log.info("휴직 id={} 변경으로 연차 다시 부여: 직원 ID {}, 기간 {}", absence.getId(), employee.getId(), regranted);
        }
    }
}
