package com.company.leave.leave.accrual;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 연차 계산이 읽는 휴직 정보(휴직 결정 8): 직원의 "비율 차감" 확정 휴직 기간과, 근무일을 셀 때 뺄 공휴일.
 * 구현은 휴직 기록과 공휴일 표를 읽는다({@code absence.AbsenceAccrualSpans}). 계산만 하는 테스트는 {@link #NONE}.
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
}
