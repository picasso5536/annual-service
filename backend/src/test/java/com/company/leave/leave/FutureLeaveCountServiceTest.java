package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.repository.LeaveRequestRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 연차 기간을 다시 계산하지 않는 휴가 건수(Fable 점검 2026-11-12 L10, 사용자 결정: 막지 않고 저장 전에 경고).
 * 휴가는 신청할 때 연차 기간을 저장하므로 부여 기준·회계연도 시작일·입사일을 바꿔도 이미 낸 휴가는 옛 기간에 남는다.
 * 경고에 세는 휴가는 결재 대기·승인·취소 요청 중이면서 종료일이 오늘(서울)이나 그 뒤인 것: 아직 시작하지 않은 휴가와
 * 진행 중인 휴가(2026-11-12 재점검 N5, 전에는 진행 중인 휴가를 빠뜨렸다).
 */
@DisplayName("끝나지 않은 휴가 수")
class FutureLeaveCountServiceTest {

    /** 서울 2026-11-13 00:30 = 전날 15:30 UTC. UTC 로 날짜를 읽으면 11월 12일이 되어 하루가 어긋난다 */
    private static final Clock SEOUL_LATE_NIGHT =
            Clock.fixed(Instant.parse("2026-11-12T15:30:00Z"), ZoneId.of("Asia/Seoul"));

    private LeaveRequestRepository repository;
    private FutureLeaveCountService service;

    @BeforeEach
    void setUp() {
        repository = mock(LeaveRequestRepository.class);
        service = new FutureLeaveCountService(repository, SEOUL_LATE_NIGHT);
    }

    // 반려·취소된 휴가는 연차를 쓰지 않으므로 세면 경고가 부풀려진다. 취소 요청 중은 반려되면 승인으로 돌아가 센다.
    // 진행 중인 휴가(오늘이 시작일과 종료일 사이)도 취소하면 저장된 기간으로 돌려주므로 종료일로 센다(재점검 N5).
    // 날짜는 서울 기준 오늘이어야 한다: UTC 로 읽으면 자정~09시 사이에 어제가 되어 어제 끝난 휴가까지 센다.
    @Test
    @DisplayName("전체 건수는 대기 승인 취소 요청 상태로 서울 기준 오늘이나 그 뒤에 끝나는 휴가를 센다")
    @SuppressWarnings("unchecked")
    void countAllUsesActiveStatusesAndSeoulToday() {
        // given: 저장소는 조건에 맞는 휴가 3건을 돌려준다(서울 시각 2026-11-13 00:30)
        when(repository.countByStatusInAndEndDateGreaterThanEqual(any(), any())).thenReturn(3L);
        // when: 전체 건수를 센다
        long count = service.countAll();
        // then: 3건, 넘긴 상태는 대기·승인·취소 요청이고 기준일은 서울 날짜 11월 13일(그날 끝나는 휴가부터 센다)
        assertThat(count).isEqualTo(3L);
        ArgumentCaptor<Collection<LeaveRequestStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(repository).countByStatusInAndEndDateGreaterThanEqual(statuses.capture(),
                eq(LocalDate.of(2026, 11, 13)));
        assertThat(statuses.getValue()).containsExactlyInAnyOrderElementsOf(EnumSet.of(
                LeaveRequestStatus.PENDING, LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED));
    }

    // 입사일 변경은 그 직원의 휴가만 영향받는다. 다른 직원 휴가를 세면 경고가 틀린 숫자를 보여 준다.
    @Test
    @DisplayName("한 직원 건수는 그 직원의 휴가만 같은 상태와 날짜 조건으로 센다")
    void countForUsesEmployeeAndSameRule() {
        // given: 7번 직원의 조건에 맞는 휴가 1건
        when(repository.countByEmployeeIdAndStatusInAndEndDateGreaterThanEqual(eq(7L), any(), any())).thenReturn(1L);
        // when: 7번 직원의 건수를 센다
        long count = service.countFor(7L);
        // then: 1건, 상태는 전체 건수와 같은 묶음, 기준일은 서울 날짜(그날 끝나는 휴가부터)
        assertThat(count).isEqualTo(1L);
        verify(repository).countByEmployeeIdAndStatusInAndEndDateGreaterThanEqual(7L, FutureLeaveCountService.ACTIVE,
                LocalDate.of(2026, 11, 13));
    }
}
