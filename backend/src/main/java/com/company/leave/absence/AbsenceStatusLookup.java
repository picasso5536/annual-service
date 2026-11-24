package com.company.leave.absence;

import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.ApprovedAbsenceSpan;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * "이 직원이 지금 휴직 중인가"를 정하는 한 곳(docs/decisions/2026-11-17-leave-of-absence.md 결정 1·7).
 * 휴직 중 = 그날이 <b>확정(승인)된</b> 휴직의 시작일 ~ 종료일(양 끝 포함) 안이다. 결재 대기 휴직은 휴직 중이 아니다.
 * "오늘"은 한국 날짜다(테스트는 고정 시계).
 * <p>쓰는 곳: 로그인 거부(AuthService), 켜져 있던 화면 막기(AccountStateFilter), 휴직 기간 휴가 신청 막기(LeaveRequestService),
 * 휴직 중인 팀장 = 공석(ApprovalRouting), 촉진·안내·참조 메일에서 빼기,
 * 팀 최소 보류 인원에서 그날 휴직자를 쉬는 사람으로 세기(LeaveRequestService), 사용자 목록·사용자 엑셀의 상태 "휴직".
 */
@Component
public class AbsenceStatusLookup {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 휴직 기능이 없는 것처럼 아무도 휴직 중이 아닌 조회(휴직을 다루지 않는 단위 테스트용 기본값) */
    private static final AbsenceStatusLookup NONE = new AbsenceStatusLookup(null, Clock.system(SEOUL));

    /** null 이면 {@link #none()}: 언제나 휴직 아님 */
    private final LeaveOfAbsenceRepository repository;
    private final Clock clock;

    @Autowired
    public AbsenceStatusLookup(LeaveOfAbsenceRepository repository) {
        this(repository, Clock.system(SEOUL));
    }

    public AbsenceStatusLookup(LeaveOfAbsenceRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** 아무도 휴직 중이 아닌 조회. 휴직과 상관없는 테스트·예전 생성자의 기본값 */
    public static AbsenceStatusLookup none() {
        return NONE;
    }

    /** 오늘(한국 날짜) */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /** 이날 이 직원의 확정된 휴직(겹침 금지라 많아야 하나). 없으면 빈 값 */
    public Optional<LeaveOfAbsence> currentAbsence(Long employeeId, LocalDate date) {
        if (repository == null || employeeId == null || date == null) {
            return Optional.empty();
        }
        return repository.findApprovedCovering(employeeId, date);
    }

    /** 오늘 이 직원의 확정된 휴직. 없으면 빈 값 */
    public Optional<LeaveOfAbsence> currentAbsence(Long employeeId) {
        return currentAbsence(employeeId, today());
    }

    /** 오늘 휴직 중인지 */
    public boolean onAbsenceToday(Long employeeId) {
        return currentAbsence(employeeId).isPresent();
    }

    /** [start, end] 와 하루라도 겹치는 이 직원의 확정된 휴직 중 가장 이른 것(맞닿는 것은 겹치지 않음). 없으면 빈 값 */
    public Optional<LeaveOfAbsence> approvedOverlapping(Long employeeId, LocalDate start, LocalDate end) {
        if (repository == null || employeeId == null || start == null || end == null) {
            return Optional.empty();
        }
        return repository.findOverlapping(employeeId, EnumSet.of(AbsenceStatus.APPROVED), start, end).stream()
                .findFirst();
    }

    /**
     * [start, end] 와 하루라도 겹치는 이 직원의 결재 대기 휴직 중 가장 이른 것. 휴가 신청을 막는 데만 쓴다(2026-11-20 점검 L5):
     * 결재 대기 휴직은 휴직 중이 아니지만(로그인·공석 판단에는 들지 않음), 그 기간에 휴가를 새로 넣을 수는 없다.
     */
    public Optional<LeaveOfAbsence> pendingOverlapping(Long employeeId, LocalDate start, LocalDate end) {
        if (repository == null || employeeId == null || start == null || end == null) {
            return Optional.empty();
        }
        return repository.findOverlapping(employeeId, EnumSet.of(AbsenceStatus.PENDING), start, end).stream()
                .findFirst();
    }

    /** 이날 휴직 중인 직원 ID(촉진·안내 메일에서 한꺼번에 뺄 때). 쿼리 한 번 */
    public Set<Long> employeeIdsOnAbsence(LocalDate date) {
        if (repository == null || date == null) {
            return Set.of();
        }
        return new HashSet<>(repository.findEmployeeIdsOnApprovedAbsence(date));
    }

    /**
     * [from, to](양 끝 포함)와 하루라도 겹치는 모든 직원의 확정(승인)된 휴직. 결재 대기·반려·취소된 휴직은 들지 않는다.
     * 팀 최소 보류 인원에서 날마다 휴직자를 빼는 데 쓴다. 쿼리 한 번
     */
    public List<LeaveOfAbsence> approvedBetween(LocalDate from, LocalDate to) {
        if (repository == null || from == null || to == null) {
            return List.of();
        }
        return repository.findApprovedBetween(from, to);
    }

    /** 오늘 휴직 중인 직원 ID */
    public Set<Long> employeeIdsOnAbsenceToday() {
        return employeeIdsOnAbsence(today());
    }

    /**
     * 오늘 휴직 중인 직원 ID → 그 확정된 휴직의 기간(사용자 목록의 "휴직" 표시). 쿼리 한 번이며 오늘 휴직 중인 사람만큼만 읽는다.
     * 겹침 금지라 한 사람에 많아야 하나지만, 혹시 둘이면 시작일이 이른 것을 쓴다.
     */
    public Map<Long, ApprovedAbsenceSpan> approvedAbsencesToday() {
        if (repository == null) {
            return Map.of();
        }
        Map<Long, ApprovedAbsenceSpan> byEmployee = new HashMap<>();
        for (ApprovedAbsenceSpan span : repository.findApprovedSpansOn(today())) {
            byEmployee.merge(span.employeeId(), span,
                    (a, b) -> a.startDate().isAfter(b.startDate()) ? b : a);
        }
        return byEmployee;
    }

    /** 휴직 중 로그인·화면 사용을 막을 때의 안내(결정 7): "휴직 기간(2027-01-04 ~ 2027-06-30)에는 이용할 수 없습니다. …" */
    public static String blockedMessage(LeaveOfAbsence absence) {
        return "휴직 기간(" + absence.getStartDate() + " ~ " + absence.getEndDate()
                + ")에는 이용할 수 없습니다. 인사관리자에게 문의하세요.";
    }

    /** 휴직 기간과 겹치는 휴가 신청·등록을 막을 때의 안내(결정 7) */
    public static String leaveBlockedMessage(LeaveOfAbsence absence) {
        return "휴직 기간(" + absence.getStartDate() + " ~ " + absence.getEndDate() + ")에는 휴가를 신청할 수 없습니다.";
    }

    /** 결재 대기 휴직과 겹치는 휴가 신청·등록을 막을 때의 안내(2026-11-20 점검 L5) */
    public static String leaveBlockedByPendingMessage(LeaveOfAbsence absence) {
        return "결재 대기 중인 휴직 기간(" + absence.getStartDate() + " ~ " + absence.getEndDate()
                + ")에는 휴가를 신청할 수 없습니다. 휴직이 반려되거나 취소되면 신청할 수 있습니다.";
    }
}
