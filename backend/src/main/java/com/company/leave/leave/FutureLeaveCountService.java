package com.company.leave.leave;

import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.repository.LeaveRequestRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 기간을 다시 계산하지 않는 휴가 건수(Fable 점검 2026-11-12 L10, 사용자 결정: 막지 않고 경고).
 * <p>
 * 휴가 신청은 신청할 때 연차 기간(applied_year, 기산일을 걸친 다음 기간 몫)을 저장한다. 부여 기준·회계연도 시작일·입사일을
 * 바꿔도 이미 낸 휴가는 다시 계산하지 않으므로, 저장 전에 화면이 "끝나지 않은 휴가 N건"을 알리는 데 쓴다.
 * 대상은 결재 대기·승인·취소 요청 중이면서 종료일이 오늘(서울)이나 그 뒤인 신청이다: 아직 시작하지 않은 휴가와 진행 중인 휴가.
 * 진행 중인 휴가도 취소하면 저장된 기간으로 돌려주므로 센다(2026-11-12 재점검 N5, 전에는 시작일이 오늘 뒤인 것만 셌다).
 * 반려·취소된 신청은 연차를 쓰지 않는다.
 */
@Service
public class FutureLeaveCountService {

    /** 아직 날짜를 차지하고 연차 기간이 저장된 상태(반려·취소는 뺀다) */
    static final Set<LeaveRequestStatus> ACTIVE = EnumSet.of(
            LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED);

    private final LeaveRequestRepository requestRepository;
    /** 오늘 날짜를 읽는 시계(운영은 서울 시각, 테스트는 고정 시계를 넣는다) */
    private final Clock clock;

    @Autowired
    public FutureLeaveCountService(LeaveRequestRepository requestRepository) {
        this(requestRepository, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    FutureLeaveCountService(LeaveRequestRepository requestRepository, Clock clock) {
        this.requestRepository = requestRepository;
        this.clock = clock;
    }

    /** 모든 직원의 끝나지 않은 휴가 수(진행 중 포함, 부여 기준·회계연도 시작일 변경 전 안내). */
    @Transactional(readOnly = true)
    public long countAll() {
        return requestRepository.countByStatusInAndEndDateGreaterThanEqual(ACTIVE, LocalDate.now(clock));
    }

    /** 이 직원의 끝나지 않은 휴가 수(진행 중 포함, 입사일 변경 전 안내). */
    @Transactional(readOnly = true)
    public long countFor(Long employeeId) {
        return requestRepository.countByEmployeeIdAndStatusInAndEndDateGreaterThanEqual(employeeId, ACTIVE,
                LocalDate.now(clock));
    }
}
