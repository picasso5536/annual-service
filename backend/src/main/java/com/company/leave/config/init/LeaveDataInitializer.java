package com.company.leave.config.init;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.holiday.HolidayApiProperties;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveTypeRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기본 정책, 휴가 종류, 공휴일을 시드한다.
 */
@Order(2)
@Component
public class LeaveDataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LeaveDataInitializer.class);

    private final LeaveTypeRepository leaveTypeRepository;
    private final HolidayRepository holidayRepository;
    private final PolicyService policyService;
    private final SpecialLeaveRuleRepository specialRuleRepository;
    private final HolidayApiProperties holidayApiProperties;

    public LeaveDataInitializer(LeaveTypeRepository leaveTypeRepository,
                                HolidayRepository holidayRepository,
                                PolicyService policyService,
                                SpecialLeaveRuleRepository specialRuleRepository,
                                HolidayApiProperties holidayApiProperties) {
        this.leaveTypeRepository = leaveTypeRepository;
        this.holidayRepository = holidayRepository;
        this.policyService = policyService;
        this.specialRuleRepository = specialRuleRepository;
        this.holidayApiProperties = holidayApiProperties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        policyService.getActivePolicy(); // 기본 정책 보장

        // 처음 설치할 때만(휴가 종류가 아직 없을 때) 기본 데이터를 넣는다. 관리자가 지운 규정을 재시작 때 되살리지 않게
        boolean firstInstall = leaveTypeRepository.count() == 0;
        if (firstInstall) {
            // 시간차는 정책에서 켜야 신청 가능(기본 꺼짐).
            // 차감 방식: 연차·반차·시간차는 일반 연차 차감, 병가는 연차 소진 완료 후 사용, 경조사·공가는 연차와 무관
            // 연차 사용 금지 기간에도 신청 가능: 경조사·공가(병가는 불가)
            // 동료에게 종류 숨기기: 병가·경조사(건강·가족사가 드러남)
            leaveTypeRepository.saveAll(List.of(
                    type("ANNUAL", "연차", "1.0", true, DayPortion.FULL, AnnualDeductionMode.DEDUCT, "#4f46e5", 1),
                    type("HALF_AM", "오전 반차", "0.5", true, DayPortion.HALF, AnnualDeductionMode.DEDUCT, "#22c55e", 2),
                    type("HALF_PM", "오후 반차", "0.5", true, DayPortion.HALF, AnnualDeductionMode.DEDUCT, "#06b6d4", 3),
                    type("HOURLY", "시간차", "0.125", true, DayPortion.HOURLY, AnnualDeductionMode.DEDUCT, "#0ea5e9", 3),
                    type("CONDOLENCE", "경조사 휴가", "0.0", true, DayPortion.FULL, AnnualDeductionMode.NONE, "#f59e0b", 4)
                            .allowDuringBlackout(true).hideFromCoworkers(true),
                    type("SICK", "병가", "0.0", false, DayPortion.FULL, AnnualDeductionMode.EXHAUST_FIRST, "#ef4444", 5)
                            .hideFromCoworkers(true),
                    type("OFFICIAL", "공가", "0.0", true, DayPortion.FULL, AnnualDeductionMode.NONE, "#8b5cf6", 6)
                            .allowDuringBlackout(true)));
            log.info("기본 휴가 종류 7종 생성");
        }

        // 공휴일 API 키가 있으면 HolidayStartupSync 가 API 로 채운다. 하드코딩 2026년 시드는 키가 없을 때(로컬 개발)만 쓰는 대체 수단
        if (holidayRepository.count() == 0 && !holidayApiProperties.configured()) {
            seedHolidays2026();
            log.info("2026년 공휴일 시드 완료(공휴일 API 키 없음 → 하드코딩 대체 데이터)");
        }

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

    private void seedHolidays2026() {
        save(LocalDate.of(2026, 1, 1), "신정");
        save(LocalDate.of(2026, 2, 16), "설날 연휴");
        save(LocalDate.of(2026, 2, 17), "설날");
        save(LocalDate.of(2026, 2, 18), "설날 연휴");
        save(LocalDate.of(2026, 3, 1), "삼일절");
        save(LocalDate.of(2026, 3, 2), "삼일절 대체공휴일");
        save(LocalDate.of(2026, 5, 5), "어린이날");
        save(LocalDate.of(2026, 5, 24), "부처님오신날");
        save(LocalDate.of(2026, 5, 25), "부처님오신날 대체공휴일");
        save(LocalDate.of(2026, 6, 6), "현충일");
        save(LocalDate.of(2026, 8, 15), "광복절");
        save(LocalDate.of(2026, 8, 17), "광복절 대체공휴일");
        save(LocalDate.of(2026, 9, 24), "추석 연휴");
        save(LocalDate.of(2026, 9, 25), "추석");
        save(LocalDate.of(2026, 9, 26), "추석 연휴");
        save(LocalDate.of(2026, 10, 3), "개천절");
        save(LocalDate.of(2026, 10, 5), "개천절 대체공휴일");
        save(LocalDate.of(2026, 10, 9), "한글날");
        save(LocalDate.of(2026, 12, 25), "크리스마스");
    }

    private void save(LocalDate date, String name) {
        if (!holidayRepository.existsByDate(date)) {
            holidayRepository.save(new Holiday(date, name));
        }
    }
}
