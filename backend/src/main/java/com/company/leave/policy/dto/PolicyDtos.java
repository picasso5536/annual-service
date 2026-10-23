package com.company.leave.policy.dto;

import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.WorkHours;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class PolicyDtos {

    private PolicyDtos() {
    }

    /** 실행 시각을 화면·저장 모양 "HH:mm"으로 */
    public static final DateTimeFormatter RUN_TIME = DateTimeFormatter.ofPattern("HH:mm");

    public static String formatRunTime(LocalTime time) {
        return time == null ? null : time.format(RUN_TIME);
    }

    public record Response(
            Long id,
            GrantBasis grantBasis,
            int fiscalStartMonth,
            int fiscalStartDay,
            BigDecimal baseAnnualDays,
            int seniorityStepYears,
            BigDecimal seniorityIncrementDays,
            BigDecimal maxAnnualDays,
            boolean monthlyAccrualEnabled,
            int monthlyAccrualMax,
            boolean allowNegative,
            boolean halfDayEnabled,
            boolean hourlyEnabled,
            int minTeamStaff,
            int minAdvanceDays,
            int maxConsecutiveDays,
            boolean promotionEnabled,
            List<Integer> promotionMonths,
            boolean nextPeriodReservationEnabled,
            BlackoutConflictMode blackoutConflictMode,
            /** 연차 부여·소멸 실행 시각 "HH:mm"(한국 시각, 매일) */
            String grantRunTime,
            /** 당겨쓰기 상한(일). 마이너스 연차 허용이 켜져 있을 때만 쓴다 */
            BigDecimal negativeLimitDays,
            /** 근무 시간(반차·시간차 시각 기준) */
            WorkHoursDto workHours) {

        public static Response from(LeavePolicy p) {
            return new Response(p.getId(), p.getGrantBasis(), p.getFiscalStartMonth(),
                    p.getFiscalStartDay(), p.getBaseAnnualDays(), p.getSeniorityStepYears(),
                    p.getSeniorityIncrementDays(), p.getMaxAnnualDays(), p.isMonthlyAccrualEnabled(),
                    p.getMonthlyAccrualMax(), p.isAllowNegative(), p.isHalfDayEnabled(),
                    p.isHourlyEnabled(),
                    p.getMinTeamStaff(), p.getMinAdvanceDays(), p.getMaxConsecutiveDays(),
                    p.isPromotionEnabled(), p.getPromotionMonths(),
                    p.isNextPeriodReservationEnabled(), p.getBlackoutConflictMode(),
                    formatRunTime(p.getGrantRunTime()), p.getNegativeLimitDays(), WorkHoursDto.from(p.workHours()));
        }
    }

    /**
     * 근무 시간 "HH:mm"(V21). 오전 반차 = 출근~경계, 오후 반차 = 경계~퇴근. 시간차는 점심시간을 지나면 그만큼 늦게 끝난다.
     * 순서 규칙은 WorkHours, 형식은 PolicyService 가 본다.
     */
    public record WorkHoursDto(
            @Size(max = 5) String workStart,
            @Size(max = 5) String lunchStart,
            @Size(max = 5) String lunchEnd,
            @Size(max = 5) String workEnd,
            @Size(max = 5) String halfDaySplit) {

        public static WorkHoursDto from(WorkHours h) {
            return new WorkHoursDto(h.workStart().toString(), h.lunchStart().toString(), h.lunchEnd().toString(),
                    h.workEnd().toString(), h.halfDaySplit().toString());
        }
    }

    public record UpdateRequest(
            @NotNull GrantBasis grantBasis,
            @Min(1) @Max(12) int fiscalStartMonth,
            @Min(1) @Max(31) int fiscalStartDay,
            @NotNull BigDecimal baseAnnualDays,
            @Min(1) int seniorityStepYears,
            @NotNull BigDecimal seniorityIncrementDays,
            @NotNull BigDecimal maxAnnualDays,
            boolean monthlyAccrualEnabled,
            @Min(0) int monthlyAccrualMax,
            boolean allowNegative,
            boolean halfDayEnabled,
            boolean hourlyEnabled,
            @Min(0) int minTeamStaff,
            @Min(0) int minAdvanceDays,
            @Min(0) int maxConsecutiveDays,
            /** 다음 연차 기간 예약 허용. 보내지 않으면(이전 화면) 켜짐 */
            Boolean nextPeriodReservationEnabled,
            /** 금지 기간 등록 시 기존 휴가 처리 방식. 보내지 않으면 그대로 */
            BlackoutConflictMode blackoutConflictMode,
            /** 연차 부여·소멸 실행 시각 "HH:mm"(00:00~23:59). 보내지 않으면 그대로. 형식은 PolicyService 가 본다 */
            @Size(max = 5) String grantRunTime,
            /** 당겨쓰기 상한(일, 0.5일 단위 0.5~25). 보내지 않으면 그대로. 범위는 PolicyService 가 본다 */
            BigDecimal negativeLimitDays,
            /** 근무 시간. 보내지 않으면 그대로 */
            @Valid WorkHoursDto workHours) {

        public UpdateRequest(GrantBasis grantBasis, int fiscalStartMonth, int fiscalStartDay,
                             BigDecimal baseAnnualDays, int seniorityStepYears, BigDecimal seniorityIncrementDays,
                             BigDecimal maxAnnualDays, boolean monthlyAccrualEnabled, int monthlyAccrualMax,
                             boolean allowNegative, boolean halfDayEnabled, boolean hourlyEnabled,
                             int minTeamStaff, int minAdvanceDays, int maxConsecutiveDays,
                             Boolean nextPeriodReservationEnabled, BlackoutConflictMode blackoutConflictMode,
                             String grantRunTime, BigDecimal negativeLimitDays) {
            this(grantBasis, fiscalStartMonth, fiscalStartDay, baseAnnualDays, seniorityStepYears,
                    seniorityIncrementDays, maxAnnualDays, monthlyAccrualEnabled, monthlyAccrualMax, allowNegative,
                    halfDayEnabled, hourlyEnabled, minTeamStaff, minAdvanceDays, maxConsecutiveDays,
                    nextPeriodReservationEnabled, blackoutConflictMode, grantRunTime, negativeLimitDays, null);
        }

        public UpdateRequest(GrantBasis grantBasis, int fiscalStartMonth, int fiscalStartDay,
                             BigDecimal baseAnnualDays, int seniorityStepYears, BigDecimal seniorityIncrementDays,
                             BigDecimal maxAnnualDays, boolean monthlyAccrualEnabled, int monthlyAccrualMax,
                             boolean allowNegative, boolean halfDayEnabled, boolean hourlyEnabled,
                             int minTeamStaff, int minAdvanceDays, int maxConsecutiveDays,
                             Boolean nextPeriodReservationEnabled, BlackoutConflictMode blackoutConflictMode,
                             String grantRunTime) {
            this(grantBasis, fiscalStartMonth, fiscalStartDay, baseAnnualDays, seniorityStepYears,
                    seniorityIncrementDays, maxAnnualDays, monthlyAccrualEnabled, monthlyAccrualMax, allowNegative,
                    halfDayEnabled, hourlyEnabled, minTeamStaff, minAdvanceDays, maxConsecutiveDays,
                    nextPeriodReservationEnabled, blackoutConflictMode, grantRunTime, null, null);
        }

        public UpdateRequest(GrantBasis grantBasis, int fiscalStartMonth, int fiscalStartDay,
                             BigDecimal baseAnnualDays, int seniorityStepYears, BigDecimal seniorityIncrementDays,
                             BigDecimal maxAnnualDays, boolean monthlyAccrualEnabled, int monthlyAccrualMax,
                             boolean allowNegative, boolean halfDayEnabled, boolean hourlyEnabled,
                             int minTeamStaff, int minAdvanceDays, int maxConsecutiveDays,
                             Boolean nextPeriodReservationEnabled, BlackoutConflictMode blackoutConflictMode) {
            this(grantBasis, fiscalStartMonth, fiscalStartDay, baseAnnualDays, seniorityStepYears,
                    seniorityIncrementDays, maxAnnualDays, monthlyAccrualEnabled, monthlyAccrualMax, allowNegative,
                    halfDayEnabled, hourlyEnabled, minTeamStaff, minAdvanceDays, maxConsecutiveDays,
                    nextPeriodReservationEnabled, blackoutConflictMode, null, null, null);
        }

        public UpdateRequest(GrantBasis grantBasis, int fiscalStartMonth, int fiscalStartDay,
                             BigDecimal baseAnnualDays, int seniorityStepYears, BigDecimal seniorityIncrementDays,
                             BigDecimal maxAnnualDays, boolean monthlyAccrualEnabled, int monthlyAccrualMax,
                             boolean allowNegative, boolean halfDayEnabled, boolean hourlyEnabled,
                             int minTeamStaff, int minAdvanceDays, int maxConsecutiveDays,
                             Boolean nextPeriodReservationEnabled) {
            this(grantBasis, fiscalStartMonth, fiscalStartDay, baseAnnualDays, seniorityStepYears,
                    seniorityIncrementDays, maxAnnualDays, monthlyAccrualEnabled, monthlyAccrualMax, allowNegative,
                    halfDayEnabled, hourlyEnabled, minTeamStaff, minAdvanceDays, maxConsecutiveDays,
                    nextPeriodReservationEnabled, null, null, null, null);
        }

        public LeavePolicy.Settings toSettings() {
            return new LeavePolicy.Settings(grantBasis, fiscalStartMonth, fiscalStartDay,
                    baseAnnualDays, seniorityStepYears, seniorityIncrementDays, maxAnnualDays,
                    monthlyAccrualEnabled, monthlyAccrualMax, allowNegative, halfDayEnabled,
                    hourlyEnabled,
                    minTeamStaff, minAdvanceDays, maxConsecutiveDays,
                    !Boolean.FALSE.equals(nextPeriodReservationEnabled));
        }
    }
}
