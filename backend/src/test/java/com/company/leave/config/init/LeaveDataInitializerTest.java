package com.company.leave.config.init;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;

/**
 * 기본 데이터 시드: 기본 정책 보장, 처음 설치(휴가 종류가 없을 때)에만 휴가 종류 7종·경조사·공가(예비군) 규정
 * (근속 포상 규칙은 만들지 않는다), 공휴일 API 키가 없고 공휴일이 비어 있을 때만 2026년 공휴일(하드코딩 대체 데이터).
 * 관리자가 지운 규정을 재시작 때 되살리지 않는다. 시드는 마이그레이션이 아니라 기동 초기화가 넣는다(CLAUDE.md Startup).
 * 휴가 종류 성격(차감 방식·금지 기간 허용·동료에게 숨기기)의 근거: docs/policy/policy-overview.md, SEC-L15(병가·경조사 숨기기 기본 켬).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("기본 휴가 데이터 시드")
class LeaveDataInitializerTest {

    @Mock private LeaveTypeRepository leaveTypeRepository;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
    @Mock private SpecialLeaveRuleRepository specialRuleRepository;

    // 기본 휴가 종류의 성격이 하나라도 틀리면 새 설치에서 잔액 차감·금지 기간·동료 표시가 정책과 다르게 동작한다.
    @Test
    @DisplayName("처음 설치하면 기본 휴가 종류 7종을 만든다")
    void freshInstallCreatesSevenDefaultLeaveTypes() {
        // given: 휴가 종류·공휴일·규정이 모두 없는 새 설치
        givenEmptyRepositories();

        // when: 공휴일 API 키 없이 기동 초기화를 실행한다
        runInitializer(null);

        // then: 7종이 이 순서로 만들어진다. 연차 차감은 연차·반차·시간차, 연차 소진 뒤 사용은 병가,
        // 연차와 무관·금지 기간 허용은 경조사·공가, 동료에게 숨기기는 경조사·병가, 시간차는 HOURLY, 무급은 병가
        List<LeaveType> types = savedList(leaveTypeRepository);
        assertThat(types).extracting(LeaveType::getCode)
                .containsExactly("ANNUAL", "HALF_AM", "HALF_PM", "HOURLY", "CONDOLENCE", "SICK", "OFFICIAL");
        assertThat(types).filteredOn(LeaveType::isDeductFromAnnual).extracting(LeaveType::getCode)
                .containsExactly("ANNUAL", "HALF_AM", "HALF_PM", "HOURLY");
        assertThat(types).filteredOn(LeaveType::isRequiresAnnualExhausted).extracting(LeaveType::getCode)
                .containsExactly("SICK");
        assertThat(types).filteredOn(t -> t.getAnnualDeductionMode() == AnnualDeductionMode.NONE)
                .extracting(LeaveType::getCode).containsExactly("CONDOLENCE", "OFFICIAL");
        assertThat(types).filteredOn(LeaveType::isAllowedDuringBlackout).extracting(LeaveType::getCode)
                .containsExactly("CONDOLENCE", "OFFICIAL");
        assertThat(types).filteredOn(LeaveType::isHiddenFromCoworkers).extracting(LeaveType::getCode)
                .containsExactly("CONDOLENCE", "SICK");
        assertThat(types).filteredOn(t -> t.getCode().equals("HOURLY")).extracting(LeaveType::getPortion)
                .containsExactly(DayPortion.HOURLY);
        assertThat(types).filteredOn(t -> !t.isPaid()).extracting(LeaveType::getCode).containsExactly("SICK");
    }

    // 새 설치에서 바로 경조사·예비군 신청을 받을 수 있게 기본 규정을 넣는다. 예비군은 공가 1일이다.
    @Test
    @DisplayName("처음 설치하면 경조사 규정과 공가 예비군 규정을 만들고 근속 포상 규칙은 만들지 않는다")
    void freshInstallCreatesCondolenceAndReserveRulesButNoServiceAwards() {
        // given: 새 설치
        givenEmptyRepositories();

        // when: 기동 초기화를 실행한다
        runInitializer(null);

        // then: 포상 규칙은 관리자가 직접 등록한다(초기화는 포상 규칙 저장소를 쓰지 않는다)
        // then: 경조사 5개는 경조사 휴가, 예비군은 공가 1일 규정으로 만들어진다
        List<SpecialLeaveRule> rules = savedList(specialRuleRepository);
        assertThat(rules).extracting(SpecialLeaveRule::getName)
                .containsExactly("본인 결혼", "배우자 출산", "자녀 결혼", "부모/배우자 사망", "조부모/형제자매 사망", "예비군");
        assertThat(rules).filteredOn(r -> r.getName().equals("예비군"))
                .extracting(SpecialLeaveRule::getLeaveTypeCode, r -> r.getDays().stripTrailingZeros().toPlainString())
                .containsExactly(org.assertj.core.groups.Tuple.tuple("OFFICIAL", "1"));
        assertThat(rules).filteredOn(r -> !r.getName().equals("예비군"))
                .extracting(SpecialLeaveRule::getLeaveTypeCode).containsOnly("CONDOLENCE");
    }

    // 정책 행이 하나도 없으면 신청·부여가 모두 실패한다. 처음 기동 때 기본 정책 행이 반드시 생겨야 한다.
    @Test
    @DisplayName("기본 정책은 항상 보장한다")
    void alwaysEnsuresDefaultPolicy() {
        // given: 새 설치
        givenEmptyRepositories();

        // when: 기동 초기화를 실행한다
        runInitializer(null);

        // then: 기본 정책을 읽어(없으면 만들어) 보장한다
        verify(policyService).getActivePolicy();
    }

    // 재기동할 때마다 기본 데이터를 다시 넣으면 관리자가 고친 휴가 종류·규정·공휴일이 덮이거나 중복된다.
    @Test
    @DisplayName("이미 데이터가 있으면 아무것도 만들지 않는다")
    void createsNothingWhenDataExists() {
        // given: 휴가 종류 7개와 공휴일 19개가 이미 있다
        when(leaveTypeRepository.count()).thenReturn(7L);
        when(holidayRepository.count()).thenReturn(19L);

        // when: 기동 초기화를 실행한다
        runInitializer(null);

        // then: 휴가 종류·규정·공휴일을 저장하지 않고, 정책 보장만 한다
        verify(leaveTypeRepository, never()).saveAll(anyList());
        verify(specialRuleRepository, never()).saveAll(anyList());
        verify(holidayRepository, never()).save(any());
        verify(policyService).getActivePolicy();
    }

    // 예전에는 "규정이 비어 있으면 넣기"라 관리자가 일부러 모두 지운 규정이 재시작 때 되살아났다(커밋 b74142a). 이제 처음 설치일 때만 넣는다.
    @Test
    @DisplayName("관리자가 경조사 공가 규정을 모두 지워도 재시작 때 되살리지 않는다")
    void doesNotRestoreDeletedSpecialRulesOnRestart() {
        // given: 이미 설치된 상태(휴가 종류 있음), 규정은 비어 있을 수 있다
        when(leaveTypeRepository.count()).thenReturn(7L); // 이미 설치된 상태
        when(holidayRepository.count()).thenReturn(19L);

        // when: 기동 초기화를 실행한다
        runInitializer(null);

        // then: 규정이 비었는지 묻지도 않고, 저장도 하지 않는다
        verify(specialRuleRepository, never()).count();
        verify(specialRuleRepository, never()).saveAll(anyList());
    }

    // 공휴일 API 키가 없는 로컬 개발에서도 휴가 일수 계산이 공휴일을 빼도록 2026년 공휴일 19일을 대신 넣는다.
    @Test
    @DisplayName("공휴일 API 키가 없고 공휴일이 비어 있으면 2026년 공휴일을 넣는다")
    void insertsHolidays2026WithoutApiKeyWhenEmpty() {
        // given: 공휴일이 하나도 없는 새 설치
        givenEmptyRepositories();

        // when: 공휴일 API 키 없이 기동 초기화를 실행한다
        runInitializer(null);

        // then: 19일을 저장하고, 신정·한글날·성탄절이 들어 있다
        ArgumentCaptor<Holiday> saved = ArgumentCaptor.forClass(Holiday.class);
        verify(holidayRepository, times(19)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Holiday::getDate)
                .contains(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 10, 9), LocalDate.of(2026, 12, 25));
    }

    // API 키가 있으면 기동 동기화가 실제 공휴일을 받아 온다. 하드코딩 값을 먼저 넣으면 실제 값과 섞인다.
    @Test
    @DisplayName("공휴일 API 키가 있으면 대체 공휴일을 넣지 않는다")
    void skipsFallbackHolidaysWithApiKey() {
        // given: 새 설치
        givenEmptyRepositories();

        // when: 공휴일 API 키가 있는 상태로 기동 초기화를 실행한다
        runInitializer("real-key-from-env");

        // then: 대체 공휴일을 하나도 넣지 않는다
        verify(holidayRepository, never()).save(any());
    }

    // 같은 날짜를 두 번 넣으면 중복 오류나 일수 계산 오류가 난다. 날짜마다 있는지 보고 넣는다.
    @Test
    @DisplayName("이미 있는 날짜의 공휴일은 다시 넣지 않는다")
    void skipsHolidaysOnExistingDates() {
        // given: 새 설치지만 1월 1일은 이미 있다
        givenEmptyRepositories();
        when(holidayRepository.existsByDate(LocalDate.of(2026, 1, 1))).thenReturn(true);

        // when: 공휴일 API 키 없이 기동 초기화를 실행한다
        runInitializer(null);

        // then: 1월 1일을 뺀 18일만 저장한다
        verify(holidayRepository, times(18)).save(any());
    }

    // 휴가 종류·공휴일·규정이 모두 비어 있는 새 설치 상태로 만든다
    private void givenEmptyRepositories() {
        when(leaveTypeRepository.count()).thenReturn(0L);
        when(holidayRepository.count()).thenReturn(0L);
        when(specialRuleRepository.count()).thenReturn(0L);
    }

    // 주어진 공휴일 API 키(null 이면 없음)로 초기화를 만들어 기동 때처럼 실행한다
    private void runInitializer(String holidayApiKey) {
        new LeaveDataInitializer(leaveTypeRepository, holidayRepository, policyService, specialRuleRepository,
                new HolidayApiProperties("https://example.invalid", holidayApiKey))
                .run(new DefaultApplicationArguments());
    }

    // 저장소에 한 번에 저장(saveAll)된 목록을 꺼낸다
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> List<T> savedList(org.springframework.data.repository.CrudRepository repository) {
        ArgumentCaptor<List> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(captor.capture());
        return (List<T>) captor.getValue();
    }
}
