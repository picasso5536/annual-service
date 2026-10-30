package com.company.leave.leave;

import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 기동 시 1회: 자가 승인할 수 있는 사람(인사관리자·시스템 관리자, 최상위 부서 팀장)의 본인 결재 대기·취소 요청을
 * 자동 처리한다. 2026-10-21 부터 이들의 본인 신청은 설정과 상관없이 늘 자동이라, 그 전에 들어와 남은 것을 정리한다.
 * 날짜가 지난 신청은 자동 취소, 취소 요청은 이미 시작한 휴가여도 확정한다(본인 결재라 어차피 본인이 처리, 2026-10-21).
 * 건마다 따로 처리하고 실패해도 기동은 계속한다. 이미 처리된 건은 다시 건드리지 않는다(다음 기동 때 0건).
 * 기본 데이터 생성(@Order 1·2)·공휴일 기동 동기화(@Order 3) 뒤에 실행.
 */
@Order(4)
@Component
public class OwnApprovalStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OwnApprovalStartup.class);

    private final LeaveRequestService leaveRequestService;

    public OwnApprovalStartup(LeaveRequestService leaveRequestService) {
        this.leaveRequestService = leaveRequestService;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Long> ids;
        try {
            ids = leaveRequestService.waitingIdsForOwnApproval();
        } catch (RuntimeException ex) {
            log.warn("[본인 결재 자동 처리] 대상 조회 실패, 건너뜀", ex);
            return;
        }
        if (ids.isEmpty()) {
            return;
        }
        Map<PendingOutcome, Integer> counts = new EnumMap<>(PendingOutcome.class);
        for (Long id : ids) {
            try {
                PendingResult result = leaveRequestService.autoApproveOwnWaiting(id);
                counts.merge(result.outcome(), 1, Integer::sum);
                if (result.reason() != null) {
                    // 이유 문구는 신청자 이름으로 시작해 로그에 쓰지 않는다. 오류 코드는 자동 승인 쪽 로그에 남는다
                    log.info("[본인 결재 자동 처리] 신청 id={} 결재 대기로 남김", id);
                }
            } catch (RuntimeException ex) {
                log.warn("[본인 결재 자동 처리] 신청 id={} 처리 실패", id, ex);
            }
        }
        log.info("[본인 결재 자동 처리] 대상 {}건: 승인·취소 확정 {}, 날짜 지나 취소 {}, 남김 {}, 건너뜀 {}", ids.size(),
                counts.getOrDefault(PendingOutcome.APPROVED, 0), counts.getOrDefault(PendingOutcome.EXPIRED, 0),
                counts.getOrDefault(PendingOutcome.LEFT_PENDING, 0), counts.getOrDefault(PendingOutcome.SKIPPED, 0));
    }
}
