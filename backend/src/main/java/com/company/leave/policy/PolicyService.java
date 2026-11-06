package com.company.leave.policy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.dto.PolicyDtos;
import com.company.leave.policy.repository.LeavePolicyRepository;
import java.time.LocalTime;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PolicyService {

    /** 연차 부여·소멸 실행 시각 형식: 두 자리 시·분(00:00~23:59) */
    private static final Pattern RUN_TIME = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

    /** 연차 부여·소멸 실행 시각이 바뀌었음(커밋 뒤 스케줄 다시 등록, LeaveAccrualScheduler). */
    public record GrantRunTimeChanged(LocalTime time) {
    }

    private final LeavePolicyRepository policyRepository;
    private final ApplicationEventPublisher events;

    /** 활성 정책을 반환하며, 없으면 기본 정책을 생성한다. */
    @Transactional
    public LeavePolicy getActivePolicy() {
        return policyRepository.findFirstByActiveTrueOrderByIdAsc()
                .orElseGet(() -> policyRepository.save(LeavePolicy.createDefault()));
    }

    @Transactional
    public PolicyDtos.Response get() {
        return PolicyDtos.Response.from(getActivePolicy());
    }

    @Transactional
    public PolicyDtos.Response update(PolicyDtos.UpdateRequest req) {
        // 회계연도 시작일은 그 달에 있는 날이어야 한다(2월 30일·4월 31일 불가, 2월은 평년 기준 28일까지)
        int lastDay = java.time.YearMonth.of(2025, req.fiscalStartMonth()).lengthOfMonth();
        if (req.fiscalStartDay() > lastDay) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "회계연도 시작일: " + req.fiscalStartMonth() + "월은 "
                    + lastDay + "일까지 있습니다.");
        }
        // 기본 연차가 상한보다 크면 1년차부터 상한에 잘려 기본 연차 칸이 뜻을 잃는다(2026-11-06 사용자 요청: 저장을 막는다)
        if (req.baseAnnualDays().compareTo(req.maxAnnualDays()) > 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "기본 연차("
                    + req.baseAnnualDays().stripTrailingZeros().toPlainString() + "일)는 상한(최대 연차, "
                    + req.maxAnnualDays().stripTrailingZeros().toPlainString() + "일)보다 클 수 없습니다.");
        }
        LocalTime runTime = parseRunTime(req.grantRunTime());
        LeavePolicy policy = getActivePolicy();
        policy.apply(req.toSettings());
        policy.changeBlackoutConflictMode(req.blackoutConflictMode());
        try {
            policy.changeNegativeLimitDays(req.negativeLimitDays());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, ex.getMessage());
        }
        if (runTime != null && !runTime.equals(policy.getGrantRunTime())) {
            policy.changeGrantRunTime(runTime);
            events.publishEvent(new GrantRunTimeChanged(policy.getGrantRunTime()));
        }
        return PolicyDtos.Response.from(policy);
    }

    /**
     * 연차 부여·소멸 실행 시각 "HH:mm". 보내지 않으면(null) 그대로 둔다.
     *
     * @throws BusinessException 형식이 다르거나 범위를 벗어나면 INVALID_INPUT
     */
    public static LocalTime parseRunTime(String value) {
        if (value == null) {
            return null;
        }
        if (!RUN_TIME.matcher(value.trim()).matches()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "연차 부여·소멸 실행 시각은 00:00~23:59 사이에서 골라 주세요.");
        }
        return LocalTime.parse(value.trim());
    }

    /** 자동화 설정(연차 촉진 자동 발송 ON/OFF·발송 시기) 저장. 연차 정책 저장과 따로 한다. */
    @Transactional
    public LeavePolicy updateAutomation(boolean promotionEnabled, List<Integer> promotionMonths) {
        LeavePolicy policy = getActivePolicy();
        try {
            policy.applyAutomation(promotionEnabled, promotionMonths);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, ex.getMessage());
        }
        return policy;
    }
}
