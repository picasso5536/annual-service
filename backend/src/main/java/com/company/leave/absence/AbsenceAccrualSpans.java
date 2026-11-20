package com.company.leave.absence;

import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.leave.accrual.AbsenceAccrualSource;
import com.company.leave.leave.accrual.AbsenceSpan;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.repository.LeaveRequestRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 연차 계산({@code LeavePeriodCalculator})에 휴직 기록과 공휴일, 휴직 근로일에서 뺄 연차 사용일을 넘긴다(휴직 결정 8).
 * 확정(승인)되고 신청 때 종류가 "비율 차감"이던 휴직만 준다. 날짜·상태·종류 값은 평문 칸이라 SQL 로 고른다(사유 등 암호문
 * 칸은 쓰지 않는다).
 */
@Component
public class AbsenceAccrualSpans implements AbsenceAccrualSource {

    private final LeaveOfAbsenceRepository repository;
    private final HolidayRepository holidayRepository;
    /** 연차 사용일을 읽는다. null 이면 없음으로 본다(휴가와 상관없는 테스트용) */
    private final LeaveRequestRepository requestRepository;

    /** 연차 사용일을 보지 않는 구현(휴가와 상관없는 테스트용) */
    public AbsenceAccrualSpans(LeaveOfAbsenceRepository repository, HolidayRepository holidayRepository) {
        this(repository, holidayRepository, null);
    }

    @Autowired
    public AbsenceAccrualSpans(LeaveOfAbsenceRepository repository, HolidayRepository holidayRepository,
                               LeaveRequestRepository requestRepository) {
        this.repository = repository;
        this.holidayRepository = holidayRepository;
        this.requestRepository = requestRepository;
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

    /** 연차를 차감하는 승인·취소 요청 중 휴가의 날(여러 날 휴가는 [from, to] 안의 모든 날, 반차·시간차는 그날) */
    @Override
    public Set<LocalDate> annualLeaveDays(Long employeeId, LocalDate from, LocalDate to) {
        if (requestRepository == null) {
            return Set.of();
        }
        Set<LocalDate> days = new TreeSet<>();
        for (LeaveRequest r : requestRepository.findTakenDeductingBetween(employeeId, from, to)) {
            LocalDate start = r.getStartDate().isBefore(from) ? from : r.getStartDate();
            LocalDate end = r.getEndDate().isAfter(to) ? to : r.getEndDate();
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                days.add(d);
            }
        }
        return days;
    }
}
