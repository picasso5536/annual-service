package com.company.leave.leave.accrual;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 연차 계산이 읽는 휴직 정보(휴직 결정 8): 직원의 "비율 차감" 확정 휴직 기간과, 근무일을 셀 때 뺄 공휴일, 휴직 근로일에서 뺄
 * 연차 사용일. 구현은 휴직 기록·휴가·공휴일 표를 읽는다({@code absence.AbsenceAccrualSpans}). 계산만 하는 테스트는 {@link #NONE}.
 */
public interface AbsenceAccrualSource {

    /** 휴직 없음(계산만 하는 테스트 등). 공휴일도 없다. */
    AbsenceAccrualSource NONE = new AbsenceAccrualSource() {
        @Override
        public List<AbsenceSpan> reducingSpans(Long employeeId) {
            return List.of();
        }

        @Override
        public Set<LocalDate> holidays(LocalDate from, LocalDate to) {
            return Set.of();
        }
    };

    /** 이 직원의 확정(승인)된 "비율 차감" 휴직 기간(시작일순). 신청 때 남긴 종류 값으로 고른다. */
    List<AbsenceSpan> reducingSpans(Long employeeId);

    /** [from, to] 안의 공휴일(DB 에 등록된 날만). */
    Set<LocalDate> holidays(LocalDate from, LocalDate to);

    /**
     * [from, to] 안에서 이 직원이 연차를 차감하는 휴가(승인·취소 요청 중)를 쓴 날(2026-11-19 점검 L). 이 날은 휴직 근로일로 세지
     * 않는다: 늦게 확정된 휴직의 지난 날에 이미 쓴 연차가 그대로 남아 있으면 연차로도 빠지고 다음 연차도 줄어 두 번 세게 된다.
     * 반차·시간차도 그날 하루 전체를 뺀다(직원에게 유리한 쪽). 기본은 없음.
     */
    default Set<LocalDate> annualLeaveDays(Long employeeId, LocalDate from, LocalDate to) {
        return Set.of();
    }
}
