package com.company.leave.policy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.WorkHours;
import com.company.leave.policy.dto.PolicyDtos;
import com.company.leave.policy.repository.LeavePolicyRepository;
import java.time.LocalTime;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PolicyService {

    /** 연차 부여·소멸 실행 시각 형식: 두 자리 시·분(00:00~23:59) */
    private static final Pattern RUN_TIME = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

    /** 연차 부여·소멸 실행 시각이 바뀌었음(커밋 뒤 스케줄 다시 등록, LeaveAccrualScheduler). */
    public record GrantRunTimeChanged(LocalTime time) {
    }

    private final LeavePolicyRepository policyRepository;
    private final ApplicationEventPublisher events;

    public PolicyService(LeavePolicyRepository policyRepository, ApplicationEventPublisher events) {
        this.policyRepository = policyRepository;
        this.events = events;
    }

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
        LocalTime runTime = parseRunTime(req.grantRunTime());
        WorkHours workHours = parseWorkHours(req.workHours());
        LeavePolicy policy = getActivePolicy();
        policy.changeWorkHours(workHours);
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

    /**
     * 근무 시간(각 "HH:mm"). 보내지 않으면(null) 그대로 둔다.
     *
     * @throws BusinessException 형식이 다르거나 순서가 맞지 않으면 INVALID_INPUT
     */
    static WorkHours parseWorkHours(PolicyDtos.WorkHoursDto dto) {
        if (dto == null) {
            return null;
        }
        try {
            return new WorkHours(time(dto.workStart(), "출근"), time(dto.lunchStart(), "점심 시작"),
                    time(dto.lunchEnd(), "점심 끝"), time(dto.workEnd(), "퇴근"), time(dto.halfDaySplit(), "오전·오후 경계"));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, ex.getMessage());
        }
    }

    private static LocalTime time(String value, String label) {
        if (value == null || !RUN_TIME.matcher(value.trim()).matches()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, label + " 시각을 00:00~23:59 사이에서 골라 주세요.");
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
