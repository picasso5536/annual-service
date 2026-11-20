package com.company.leave.leave.accrual;

import java.time.LocalDate;

/**
 * 다음 연차를 줄이는 휴직 기간 하나(양 끝 포함): 확정(승인)되고 신청 때 종류가 "비율 차감"이던 휴직
 * (docs/decisions/2026-11-17-leave-of-absence.md 결정 8).
 *
 * @param absenceId 휴직 기록 id. 아직 저장하지 않은 미리보기 휴직이면 null
 */
public record AbsenceSpan(Long absenceId, LocalDate start, LocalDate end) {
}
