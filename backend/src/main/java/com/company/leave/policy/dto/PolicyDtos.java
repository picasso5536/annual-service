package com.company.leave.policy.dto;

import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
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
            BigDecimal negativeLimitDays) {

        public static Response from(LeavePolicy p) {
            return new Response(p.getId(), p.getGrantBasis(), p.getFiscalStartMonth(),
                    p.getFiscalStartDay(), p.getBaseAnnualDays(), p.getSeniorityStepYears(),
                    p.getSeniorityIncrementDays(), p.getMaxAnnualDays(), p.isMonthlyAccrualEnabled(),
                    p.getMonthlyAccrualMax(), p.isAllowNegative(), p.isHalfDayEnabled(),
                    p.isHourlyEnabled(),
                    p.getMinTeamStaff(), p.getMinAdvanceDays(), p.getMaxConsecutiveDays(),
                    p.isPromotionEnabled(), p.getPromotionMonths(),
                    p.isNextPeriodReservationEnabled(), p.getBlackoutConflictMode(),
                    formatRunTime(p.getGrantRunTime()), p.getNegativeLimitDays());
        }
    }

    /** 일수 칸(기본 연차·가산량·상한)의 최댓값. DB NUMERIC(4,1) 안이고 실제 정책보다 넉넉하다(2026-10-28 보안 점검 L2) */
    public static final String MAX_POLICY_DAYS = "99.5";
    /** 사전 신청·연속 사용 한도(일)의 최댓값: 1년 */
    public static final int MAX_POLICY_DAY_COUNT = 365;
    /** 근속 가산 주기(년)의 최댓값 */
    public static final int MAX_SENIORITY_STEP_YEARS = 50;
    /** 1년 미만 월차 상한(일): 근로기준법 최대 11일(화면에서는 숨긴 칸, 기본 11) */
    public static final int MAX_MONTHLY_ACCRUAL = 11;
    /** 팀 최소 보류 인원(명)의 최댓값 */
    public static final int MAX_MIN_TEAM_STAFF = 999;

    /**
     * 연차 정책 저장. 숫자 칸마다 위아래 범위가 있다(2026-10-28 보안 점검 L2: 음수·아주 큰 값이 저장되거나 DB 제약에 걸려
     * 409 엉뚱한 안내가 났다). 화면(PolicyPage)의 입력 범위와 같다. 화면에서 숨긴 칸(월차 켜짐·상한 11, 반차·예약 스위치)은
     * 저장된 값을 그대로 보내므로 기본값이 통과해야 한다.
     */
    public record UpdateRequest(
            @NotNull GrantBasis grantBasis,
            @Min(1) @Max(12) int fiscalStartMonth,
            @Min(1) @Max(31) int fiscalStartDay,
            @NotNull(message = "기본 연차를 입력해 주세요.")
            @DecimalMin(value = "0", message = "기본 연차는 0~99.5일 사이로 정해 주세요.")
            @DecimalMax(value = MAX_POLICY_DAYS, message = "기본 연차는 0~99.5일 사이로 정해 주세요.")
            BigDecimal baseAnnualDays,
            @Min(value = 1, message = "가산 주기는 1~50년 사이로 정해 주세요.")
            @Max(value = MAX_SENIORITY_STEP_YEARS, message = "가산 주기는 1~50년 사이로 정해 주세요.")
            int seniorityStepYears,
            @NotNull(message = "가산량을 입력해 주세요.")
            @DecimalMin(value = "0", message = "가산량은 0~99.5일 사이로 정해 주세요.")
            @DecimalMax(value = MAX_POLICY_DAYS, message = "가산량은 0~99.5일 사이로 정해 주세요.")
            BigDecimal seniorityIncrementDays,
            @NotNull(message = "상한(최대 연차)을 입력해 주세요.")
            // 근로기준법 제60조: 1년 이상 근속하면 15일은 줘야 하므로 상한을 그 아래로 두지 못하게 한다(2026-11-17 사용자 결정, 기본값 25)
            @DecimalMin(value = "15", message = "상한(최대 연차)은 15~99.5일 사이로 정해 주세요.")
            @DecimalMax(value = MAX_POLICY_DAYS, message = "상한(최대 연차)은 15~99.5일 사이로 정해 주세요.")
            BigDecimal maxAnnualDays,
            boolean monthlyAccrualEnabled,
            @Min(value = 0, message = "1년 미만 월차 상한은 0~11일 사이로 정해 주세요.")
            @Max(value = MAX_MONTHLY_ACCRUAL, message = "1년 미만 월차 상한은 0~11일 사이로 정해 주세요.")
            int monthlyAccrualMax,
            boolean allowNegative,
            boolean halfDayEnabled,
            boolean hourlyEnabled,
            @Min(value = 0, message = "팀 최소 보류 인원은 0~999명 사이로 정해 주세요.")
            @Max(value = MAX_MIN_TEAM_STAFF, message = "팀 최소 보류 인원은 0~999명 사이로 정해 주세요.")
            int minTeamStaff,
            @Min(value = 0, message = "최소 며칠 전까지 신청은 0~365일 사이로 정해 주세요.")
            @Max(value = MAX_POLICY_DAY_COUNT, message = "최소 며칠 전까지 신청은 0~365일 사이로 정해 주세요.")
            int minAdvanceDays,
            @Min(value = 0, message = "연속 사용 한도는 0~365일 사이로 정해 주세요.")
            @Max(value = MAX_POLICY_DAY_COUNT, message = "연속 사용 한도는 0~365일 사이로 정해 주세요.")
            int maxConsecutiveDays,
            /** 다음 연차 기간 예약 허용. 보내지 않으면(이전 화면) 켜짐 */
            Boolean nextPeriodReservationEnabled,
            /** 금지 기간 등록 시 기존 휴가 처리 방식. 보내지 않으면 그대로 */
            BlackoutConflictMode blackoutConflictMode,
            /** 연차 부여·소멸 실행 시각 "HH:mm"(00:00~23:59). 보내지 않으면 그대로. 형식은 PolicyService 가 본다 */
            @Size(max = 5) String grantRunTime,
            /** 당겨쓰기 상한(일, 0.5일 단위 0.5~25). 보내지 않으면 그대로. 범위는 PolicyService 가 본다 */
            BigDecimal negativeLimitDays) {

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
                    nextPeriodReservationEnabled, blackoutConflictMode, grantRunTime, null);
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
                    nextPeriodReservationEnabled, blackoutConflictMode, null, null);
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
                    nextPeriodReservationEnabled, null, null, null);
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
