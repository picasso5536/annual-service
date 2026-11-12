package com.company.leave.config.init;

import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveTypeRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기본 정책, 휴가 종류, 경조사·공가 규정을 시드한다. 공휴일은 HolidayStartupSync 가 넣는다.
 */
@Order(2)
@Component
@RequiredArgsConstructor
public class LeaveDataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LeaveDataInitializer.class);

    private final LeaveTypeRepository leaveTypeRepository;
    private final PolicyService policyService;
    private final SpecialLeaveRuleRepository specialRuleRepository;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        policyService.getActivePolicy(); // 기본 정책 보장

        // 처음 설치할 때만(휴가 종류가 아직 없을 때) 기본 데이터를 넣는다. 관리자가 지운 규정을 재시작 때 되살리지 않게
        boolean firstInstall = leaveTypeRepository.count() == 0;
        if (firstInstall) {
            // 시간차는 정책에서 켜야 신청 가능(기본 꺼짐).
            // 차감 방식: 연차·반차·시간차는 일반 연차 차감, 병가는 연차 소진 완료 후 사용, 경조사·공가는 연차와 무관
            // 연차 사용 금지 기간에도 신청 가능: 연차와 무관인 경조사·공가(병가는 불가, V29 부터 차감 방식으로 정해짐)
            // 동료에게 종류 숨기기: 병가·경조사(건강·가족사가 드러남)
            leaveTypeRepository.saveAll(List.of(
                    type("ANNUAL", "연차", "1.0", true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#20529c", 1),
                    type("HALF_AM", "오전 반차", "0.5", true, DayPortion.HALF, AnnualDeductionMode.DEDUCT, "#22c55e", 2),
                    type("HALF_PM", "오후 반차", "0.5", true, DayPortion.HALF, AnnualDeductionMode.DEDUCT, "#06b6d4", 3),
                    type("HOURLY", "시간차", "0.125", true, DayPortion.HOURLY, AnnualDeductionMode.DEDUCT, "#0ea5e9", 3),
                    type("CONDOLENCE", "경조사 휴가", "0.0", true, DayPortion.FULL, AnnualDeductionMode.NONE, "#f59e0b", 4)
                            .hideFromCoworkers(true),
                    type("SICK", "병가", "0.0", false, DayPortion.FULL, AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5)
                            .hideFromCoworkers(true),
                    type("OFFICIAL", "공가", "0.0", true, DayPortion.FULL, AnnualDeductionMode.NONE, "#8b5cf6", 6)));
            log.info("기본 휴가 종류 7종 생성");
        }

        // 공휴일은 여기서 넣지 않는다. HolidayStartupSync(@Order(3))가 올해 공휴일이 없으면 API 를 먼저 시도하고, 받지 못했거나
        // 키가 없으면 올해 고정 양력 공휴일을 넣는다(2026-11-12, 예전의 하드코딩 2026년 19일 시드를 대신함)

        // 장기근속 포상 규칙은 기본으로 넣지 않는다. 관리자가 정책 › 포상·경조사에서 직접 등록한다

        if (firstInstall && specialRuleRepository.count() == 0) {
            specialRuleRepository.saveAll(List.of(
                    new SpecialLeaveRule("본인 결혼", new BigDecimal("5.0"), "CONDOLENCE", 1),
                    new SpecialLeaveRule("배우자 출산", new BigDecimal("10.0"), "CONDOLENCE", 2),
                    new SpecialLeaveRule("자녀 결혼", new BigDecimal("1.0"), "CONDOLENCE", 3),
                    new SpecialLeaveRule("부모/배우자 사망", new BigDecimal("5.0"), "CONDOLENCE", 4),
                    new SpecialLeaveRule("조부모/형제자매 사망", new BigDecimal("3.0"), "CONDOLENCE", 5),
                    // 공가도 경조사처럼 규정을 골라 신청한다. 나머지 항목은 관리자가 추가
                    new SpecialLeaveRule("예비군", new BigDecimal("1.0"), "OFFICIAL", 1)));
            log.info("경조사·공가 규정 시드 완료");
        }
    }

    private LeaveType type(String code, String name, String deduct, boolean paid, DayPortion portion,
                           AnnualDeductionMode mode, String color, int sort) {
        return new LeaveType(code, name, new BigDecimal(deduct), paid, portion, mode, color, sort);
    }
}
