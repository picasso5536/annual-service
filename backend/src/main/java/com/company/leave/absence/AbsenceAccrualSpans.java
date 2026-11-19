package com.company.leave.absence;

import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.leave.accrual.AbsenceAccrualSource;
import com.company.leave.leave.accrual.AbsenceSpan;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 연차 계산({@code LeavePeriodCalculator})에 휴직 기록과 공휴일을 넘긴다(휴직 결정 8). 확정(승인)되고 신청 때 종류가
 * "비율 차감"이던 휴직만 준다. 날짜·상태·종류 값은 평문 칸이라 SQL 로 고른다(사유 등 암호문 칸은 쓰지 않는다).
 */
@Component
public class AbsenceAccrualSpans implements AbsenceAccrualSource {

    private final LeaveOfAbsenceRepository repository;
    private final HolidayRepository holidayRepository;

    public AbsenceAccrualSpans(LeaveOfAbsenceRepository repository, HolidayRepository holidayRepository) {
        this.repository = repository;
        this.holidayRepository = holidayRepository;
    }

    @Override
    public List<AbsenceSpan> reducingSpans(Long employeeId) {
        return repository.findAccrualReducing(employeeId).stream()
                .map(a -> new AbsenceSpan(a.getId(), a.getStartDate(), a.getEndDate()))
                .toList();
    }

    @Override
    public Set<LocalDate> holidays(LocalDate from, LocalDate to) {
        return holidayRepository.findByDateBetweenOrderByDateAsc(from, to).stream()
                .map(Holiday::getDate)
                .collect(Collectors.toSet());
    }
}
