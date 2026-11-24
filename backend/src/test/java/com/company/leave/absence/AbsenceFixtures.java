package com.company.leave.absence;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.ApprovedAbsenceSpan;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.employee.domain.Employee;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직 중 판단({@link AbsenceStatusLookup})을 쓰는 테스트가 함께 쓰는 도구. 메모리 목록 위에서 저장소의 휴직 조회 네 가지를
 * 저장소 쿼리와 같은 규칙으로 흉내 낸다: 확정(APPROVED)만, 시작일 ≤ 그날 ≤ 종료일(양 끝 포함), 겹침은 맞닿는 것 제외.
 */
public final class AbsenceFixtures {

    private AbsenceFixtures() {
    }

    /** 주어진 휴직 기록 목록(나중에 더해도 반영된다)과 시계로 휴직 중을 판단하는 조회 */
    public static AbsenceStatusLookup lookup(List<LeaveOfAbsence> absences, Clock clock) {
        return new AbsenceStatusLookup(repository(absences), clock);
    }

    /** 메모리 목록 위의 휴직 저장소(휴직 조회 네 가지만, 엄격한 미사용 검사 없음) */
    public static LeaveOfAbsenceRepository repository(List<LeaveOfAbsence> absences) {
        LeaveOfAbsenceRepository repository = mock(LeaveOfAbsenceRepository.class,
                withSettings().strictness(Strictness.LENIENT));
        when(repository.findApprovedCovering(anyLong(), any())).thenAnswer(inv -> {
            Long employeeId = inv.getArgument(0);
            LocalDate date = inv.getArgument(1);
            return absences.stream()
                    .filter(a -> a.getEmployee().getId().equals(employeeId)
                            && a.getStatus() == AbsenceStatus.APPROVED
                            && !a.getStartDate().isAfter(date) && !a.getEndDate().isBefore(date))
                    .findFirst();
        });
        when(repository.findOverlapping(anyLong(), anyCollection(), any(), any())).thenAnswer(inv -> {
            Long employeeId = inv.getArgument(0);
            Collection<AbsenceStatus> statuses = inv.getArgument(1);
            LocalDate start = inv.getArgument(2);
            LocalDate end = inv.getArgument(3);
            return absences.stream()
                    .filter(a -> a.getEmployee().getId().equals(employeeId) && statuses.contains(a.getStatus())
                            && !a.getStartDate().isAfter(end) && !a.getEndDate().isBefore(start))
                    .sorted(Comparator.comparing(LeaveOfAbsence::getStartDate))
                    .toList();
        });
        when(repository.findEmployeeIdsOnApprovedAbsence(any())).thenAnswer(inv -> {
            LocalDate date = inv.getArgument(0);
            return absences.stream()
                    .filter(a -> a.getStatus() == AbsenceStatus.APPROVED
                            && !a.getStartDate().isAfter(date) && !a.getEndDate().isBefore(date))
                    .map(a -> a.getEmployee().getId())
                    .distinct()
                    .toList();
        });
        when(repository.findApprovedSpansOn(any())).thenAnswer(inv -> {
            LocalDate date = inv.getArgument(0);
            return absences.stream()
                    .filter(a -> a.getStatus() == AbsenceStatus.APPROVED
                            && !a.getStartDate().isAfter(date) && !a.getEndDate().isBefore(date))
                    .map(a -> new ApprovedAbsenceSpan(a.getEmployee().getId(), a.getStartDate(), a.getEndDate()))
                    .toList();
        });
        return repository;
    }

    /** 이 직원의 육아휴직 기록(주어진 기간·상태) */
    public static LeaveOfAbsence absence(Employee employee, LocalDate start, LocalDate end, AbsenceStatus status) {
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 1);
        LeaveOfAbsence absence = LeaveOfAbsence.request(employee, childcare, start, end, null);
        ReflectionTestUtils.setField(absence, "status", status);
        return absence;
    }

    /** 확정(승인)된 육아휴직 기록 */
    public static LeaveOfAbsence approved(Employee employee, LocalDate start, LocalDate end) {
        return absence(employee, start, end, AbsenceStatus.APPROVED);
    }
}
