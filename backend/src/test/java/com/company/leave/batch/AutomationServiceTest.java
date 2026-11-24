package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.backup.BackupSettings;
import com.company.leave.backup.BackupSettingsService;
import com.company.leave.calendar.holiday.HolidaySyncService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeavePromotionService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 정책 → 자동화 탭 정보: 자동 작업 5개(순서·상태·마지막 실행), 촉진 자동 발송 설정과 미리보기, 설정 저장.
 * 비밀번호 재설정 링크 정리(매일 04:30)는 2026-11-16 에 더했다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 9장 "연차 사용 촉진"·10장 "자동으로 도는 작업".
 * 모든 자동 작업은 이 탭에 보여야 한다(CLAUDE.md: JobRunRecorder 로 기록하고 AutomationService 에 등록).
 * 연차 부여 실행 시각은 연차 정책 탭에서 정하고(d616ab0), 다른 자동 작업과 같은 시각이면 막지 않고 안내만 한다.
 * 실행 기록에는 직원 이름 대신 번호("직원 #12")만 남기고 탭에서 이름으로 바꿔 보여 준다
 * (docs/decisions/2026-10-29-personal-data-encryption.md, 2026-10-30).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("자동화 탭 정보")
class AutomationServiceTest {

    @Mock private PolicyService policyService;
    @Mock private LeavePromotionService promotionService;
    @Mock private HolidaySyncService holidaySyncService;
    @Mock private JobRunRecorder recorder;
    @Mock private BackupSettingsService backupSettingsService;
    @Mock private EmployeeRepository employeeRepository;
    @InjectMocks private AutomationService service;

    private final LeavePolicy policy = LeavePolicy.createDefault();

    // 공통 준비: 기본 정책(촉진 켜짐·6·2개월 전, 부여 01:00), 실행 기록 없음, 촉진 대상 없음,
    // 공휴일 API 키 있음, 자동 백업 기본값(켜짐·매일 02:00)
    @BeforeEach
    void setUp() {
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(recorder.lastRuns()).thenReturn(Map.of());
        lenient().when(promotionService.autoPreview()).thenReturn(List.of());
        lenient().when(holidaySyncService.isConfigured()).thenReturn(true);
        lenient().when(backupSettingsService.current()).thenReturn(BackupSettings.defaults());
    }

    // 자동화 탭의 줄 순서·실행 시각·상태가 정책 문서 10장과 맞는지 본다. 공휴일·연차 부여는 끌 수 없는 작업(항상)이다.
    @Test
    @DisplayName("자동 작업은 공휴일 연차 부여 촉진 자동 백업 링크 정리 이벤트 로그 칸 준비 순서로 실행 시각과 함께 보여준다")
    void listsJobsInOrderWithRunTimes() {
        // when: 기본 설정으로 자동화 탭 조회
        AutomationService.Overview o = service.overview();

        // then: 공휴일(00:10, 항상) → 연차 부여(01:00, 항상) → 촉진(09:00, 켜짐) → 자동 백업(02:00, 켜짐)
        // → 비밀번호 재설정 링크 정리(04:30, 항상) → 이벤트 로그 연도 칸 준비(00:20, 항상)
        assertThat(o.jobs()).extracting(AutomationService.Job::key).containsExactly(
                JobRunRecorder.HOLIDAY_SYNC, JobRunRecorder.LEAVE_GRANT, JobRunRecorder.PROMOTION_AUTO,
                JobRunRecorder.BACKUP_AUTO, JobRunRecorder.RESET_TOKEN_CLEANUP, JobRunRecorder.AUDIT_PARTITION);
        assertThat(o.jobs()).extracting(AutomationService.Job::schedule)
                .containsExactly("매일 00:10", "매일 01:00", "매일 09:00", "매일 02:00", "매일 04:30", "매일 00:20");
        assertThat(o.jobs()).extracting(AutomationService.Job::state).containsExactly(
                AutomationService.State.ALWAYS, AutomationService.State.ALWAYS, AutomationService.State.ON,
                AutomationService.State.ON, AutomationService.State.ALWAYS, AutomationService.State.ALWAYS);
    }

    // 키가 없으면 매일 건너뛰므로 "항상" 대신 "설정 없음"으로 보여 관리자가 키 설정을 알아채게 한다.
    @Test
    @DisplayName("공휴일 API 키가 없으면 공휴일 동기화는 설정 없음이다")
    void holidaySyncIsNotConfiguredWithoutApiKey() {
        // given: 공휴일 API 키 없음
        when(holidaySyncService.isConfigured()).thenReturn(false);

        // when & then: 첫 줄(공휴일 동기화) 상태가 설정 없음
        assertThat(service.overview().jobs().get(0).state()).isEqualTo(AutomationService.State.NOT_CONFIGURED);
    }

    // 촉진 줄 설명에 지금 고른 발송 시기가 들어가야 관리자가 언제 메일이 나가는지 탭에서 바로 안다.
    @Test
    @DisplayName("촉진 자동 발송을 켜면 켜짐이고 발송 시기를 설명에 넣는다")
    void promotionAutoSendOnShowsEnabledWithSchedule() {
        // given: 꺼 두었던 촉진 자동 발송을 기본값(6·2개월 전)과 다른 사용 기한 3개월 전·1개월 전으로 켬
        policy.applyAutomation(false, List.of(6, 2));
        policy.applyAutomation(true, List.of(3, 1));

        // when: 자동화 탭 조회
        AutomationService.Overview o = service.overview();

        // then: 설정값 그대로, 세 번째 줄(촉진) 켜짐, 설명에 "기한 3개월 전·1개월 전"
        assertThat(o.promotionEnabled()).isTrue();
        assertThat(o.promotionMonths()).containsExactly(3, 1);
        AutomationService.Job promotion = o.jobs().get(2);
        assertThat(promotion.state()).isEqualTo(AutomationService.State.ON);
        assertThat(promotion.description()).contains("기한 3개월 전·1개월 전");
    }

    // 끄는 설정이 탭 상태에 반영되는지(꺼진 작업을 켜짐으로 보이면 관리자가 오해한다).
    @Test
    @DisplayName("촉진 자동 발송을 끄면 꺼짐이다")
    void promotionAutoSendOffShowsDisabled() {
        // given: 촉진 자동 발송 끔
        policy.applyAutomation(false, List.of(6, 2));

        // when: 자동화 탭 조회
        AutomationService.Overview o = service.overview();

        // then: 설정 꺼짐, 촉진 줄 상태 꺼짐
        assertThat(o.promotionEnabled()).isFalse();
        assertThat(o.jobs().get(2).state()).isEqualTo(AutomationService.State.OFF);
    }

    // 실행 기록이 다른 작업 줄에 붙거나, 한 번도 안 돈 작업에 가짜 결과가 보이면 안 된다.
    @Test
    @DisplayName("마지막 실행 결과를 작업별로 붙이고 기록이 없으면 비워 둔다")
    void attachesLatestRunPerJobOrLeavesEmpty() {
        // given: 연차 부여만 실행 기록이 있음(3초 걸려 성공, "재직자 20명 부여·재계산")
        Instant start = Instant.parse("2026-10-02T16:00:00Z");
        Instant end = Instant.parse("2026-10-02T16:00:03Z");
        when(recorder.lastRuns()).thenReturn(Map.of(JobRunRecorder.LEAVE_GRANT,
                new JobRunRecorder.Run(JobRunRecorder.LEAVE_GRANT, start, end, true, "재직자 20명 부여·재계산")));

        // when: 자동화 탭 조회
        List<AutomationService.Job> jobs = service.overview().jobs();

        // then: 연차 부여 줄에 시작·끝·성공·문구가 붙고, 기록 없는 공휴일 줄은 모두 비어 있음
        AutomationService.Job grant = jobs.get(1);
        assertThat(grant.lastStartedAt()).isEqualTo(start);
        assertThat(grant.lastFinishedAt()).isEqualTo(end);
        assertThat(grant.lastSuccess()).isTrue();
        assertThat(grant.lastMessage()).isEqualTo("재직자 20명 부여·재계산");
        AutomationService.Job holiday = jobs.get(0);
        assertThat(holiday.lastStartedAt()).isNull();
        assertThat(holiday.lastSuccess()).isNull();
        assertThat(holiday.lastMessage()).isNull();
    }

    // 자동화 탭에서 다음 자동 발송 때 누가 받을지 미리 보여 준다.
    @Test
    @DisplayName("촉진 자동 발송 미리보기를 함께 돌려준다")
    void returnsPromotionAutoSendPreview() {
        // given: 사용 기한 2026-11-30 인 홍길동(남은 연차 2일)이 자동 발송 대상
        LeavePromotionService.AutoTarget target = new LeavePromotionService.AutoTarget(1L, "홍길동", "개발팀",
                LocalDate.of(2026, 11, 30), "1개월 28일", 2);
        when(promotionService.autoPreview()).thenReturn(List.of(target));

        // when & then: 탭 정보의 미리보기에 그 대상이 그대로 들어감
        assertThat(service.overview().promotionPreview()).containsExactly(target);
    }

    // 저장 뒤 화면이 다시 조회하지 않아도 되게, 저장하고 새 탭 정보를 바로 돌려준다.
    @Test
    @DisplayName("촉진 자동 발송 설정을 저장하고 새 정보를 돌려준다")
    void savesPromotionAutoSendAndReturnsUpdatedInfo() {
        // when: 켜짐·3개월 전으로 저장
        AutomationService.Overview o = service.updatePromotion(true, List.of(3));

        // then: 정책에 그 값이 저장되고, 작업 6개가 담긴 탭 정보가 돌아옴
        verify(policyService).updateAutomation(true, List.of(3));
        assertThat(o.jobs()).hasSize(6);
    }

    // 부여 시각은 고정 01:00 이 아니라 연차 정책 탭 설정값이다(d616ab0). 탭 표시도 그 값을 따라야 한다.
    @Test
    @DisplayName("연차 부여 소멸 줄은 정책에서 정한 실행 시각을 보여준다")
    void grantRowShowsPolicyRunTime() {
        // given: 연차 부여 시각을 03:30 으로 바꿈
        policy.changeGrantRunTime(LocalTime.of(3, 30));

        // when & then: 연차 부여 줄이 "매일 03:30"
        assertThat(service.overview().jobs().get(1).schedule()).isEqualTo("매일 03:30");
    }

    // 같은 시각에 돌면 서로 DB 를 붙잡을 수 있어 경고는 하되, 정책 문서대로 저장을 막지는 않는다.
    // 조사는 괄호 앞 작업 이름에 맞춘다: 받침 없는 "동기화"는 와, 받침 있는 "발송"·"백업"은 과(최종 점검 L4, 전에는 늘 "과").
    @Test
    @DisplayName("연차 부여 시각이 다른 자동 작업과 같으면 막지 않고 안내한다")
    void grantTimeClashWarnsWithoutBlocking() {
        // when & then: 00:10(공휴일)·09:00(촉진)·02:00(자동 백업)은 각각 안내, 겹치는 작업이 없는 03:30 은 안내 없음
        assertThat(service.grantRunTimeWarnings("00:10"))
                .containsExactly("공휴일 동기화(매일 00:10)와 같은 시각에 실행됩니다. 서로 겹치지 않는 시각을 권장합니다.");
        assertThat(service.grantRunTimeWarnings("09:00"))
                .containsExactly("연차 촉진 자동 발송(매일 09:00)과 같은 시각에 실행됩니다. 서로 겹치지 않는 시각을 권장합니다.");
        // 자동 백업 기본값: 매일 02:00
        assertThat(service.grantRunTimeWarnings("02:00"))
                .containsExactly("자동 백업(매일 02:00)과 같은 시각에 실행됩니다. 서로 겹치지 않는 시각을 권장합니다.");
        assertThat(service.grantRunTimeWarnings("03:30")).isEmpty();
    }

    // 꺼진 자동 백업은 돌지 않으므로 겹칠 일이 없다.
    @Test
    @DisplayName("자동 백업이 꺼져 있으면 같은 시각이어도 안내하지 않는다")
    void noClashWarningWhenAutoBackupOff() {
        // given: 자동 백업 꺼짐(시각은 매일 02:00 그대로)
        BackupSettings off = BackupSettings.defaults();
        off.update(false, "0 0 2 * * *", 6);
        when(backupSettingsService.current()).thenReturn(off);

        // when & then: 부여 시각 02:00 이어도 안내 없음
        assertThat(service.grantRunTimeWarnings("02:00")).isEmpty();
    }

    // 백업 cron 이 하루 여러 번이면 첫 실행 시각만 비교하면 놓친다. 하루 중 모든 실행 시각과 비교해야 한다.
    @Test
    @DisplayName("자동 백업이 여러 시각에 돌면 그중 하나만 같아도 안내한다")
    void warnsWhenAnyAutoBackupTimeClashes() {
        // given: 자동 백업 6시간마다(00·06·12·18시)
        BackupSettings every6h = BackupSettings.defaults();
        every6h.update(true, "0 0 0/6 * * *", 6);
        when(backupSettingsService.current()).thenReturn(every6h);

        // when & then: 18:00 은 자동 백업과 겹친다는 안내 하나, 01:00 은 겹치는 작업 없음
        assertThat(service.grantRunTimeWarnings("18:00")).singleElement().asString().startsWith("자동 백업(");
        assertThat(service.grantRunTimeWarnings("01:00")).isEmpty();
    }

    // 없는 시각은 500 이 아니라 사용자에게 보이는 입력 오류(400)여야 한다.
    @Test
    @DisplayName("연차 부여 시각 형식이 틀리면 입력 오류다")
    void invalidGrantTimeFormatIsInputError() {
        // when & then: "25:00" → INVALID_INPUT
        assertThatThrownBy(() -> service.grantRunTimeWarnings("25:00"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
    }

    // 촉진 줄 설명 문구 모양. monthsLabel 은 정렬하지 않고 받은 순서대로 잇는다. 큰 값부터 오는 것은
    // 유일한 호출처가 넘기는 LeavePolicy.getPromotionMonths() 가 읽을 때 큰 값부터 정렬해 돌려주기 때문이다.
    @Test
    @DisplayName("발송 시기 설명은 정책이 큰 값부터 돌려준 순서대로 가운뎃점으로 잇는다")
    void scheduleDescriptionJoinsPolicyOrderWithMiddleDot() {
        // when & then: [6, 2] → "기한 6개월 전·2개월 전", [1] → "기한 1개월 전"
        assertThat(AutomationService.monthsLabel(List.of(6, 2))).isEqualTo("기한 6개월 전·2개월 전");
        assertThat(AutomationService.monthsLabel(List.of(1))).isEqualTo("기한 1개월 전");

        // given: 정책에 시기가 작은 값부터("2,6") 저장돼 있어도
        LeavePolicy leavePolicy = LeavePolicy.createDefault();
        org.springframework.test.util.ReflectionTestUtils.setField(leavePolicy, "promotionMonths", "2,6");
        // when & then: 정책이 큰 값부터 돌려주므로 설명은 "기한 6개월 전·2개월 전"
        assertThat(leavePolicy.getPromotionMonths()).containsExactly(6, 2);
        assertThat(AutomationService.monthsLabel(leavePolicy.getPromotionMonths())).isEqualTo("기한 6개월 전·2개월 전");
    }

    // 실행 기록 표는 암호화하지 않아 이름 대신 번호만 남긴다. 관리자는 누가 실패했는지 알아야 하므로 탭에서는 이름으로 보여야 한다.
    @Test
    @DisplayName("실행 기록의 직원 번호는 지금 이름으로 바꿔 보여준다")
    void replacesEmployeeRefsWithCurrentNames() {
        // given: 연차 부여 부분 실패 기록(직원 #7, #8), 7은 홍길동·8은 김철수
        Instant at = Instant.parse("2026-10-02T16:00:00Z");
        when(recorder.lastRuns()).thenReturn(Map.of(JobRunRecorder.LEAVE_GRANT, new JobRunRecorder.Run(
                JobRunRecorder.LEAVE_GRANT, at, at, false, "실패: 연차 부여: 18명 부여, 2명 실패(직원 #7, 직원 #8)")));
        when(employeeRepository.findAllById(List.of(7L, 8L))).thenReturn(List.of(employee(7L, "홍길동"), employee(8L, "김철수")));

        // when: 자동화 탭 조회
        AutomationService.Job grant = service.overview().jobs().get(1);

        // then: 문구의 번호 자리에 이름
        assertThat(grant.lastMessage()).isEqualTo("실패: 연차 부여: 18명 부여, 2명 실패(홍길동, 김철수)");
    }

    // 찾지 못한 번호를 지우면 몇 명이 실패했는지 문구가 어긋난다. 번호가 없는 문구는 직원을 찾지도 않는다(매번 전 직원 복호화 방지).
    @Test
    @DisplayName("찾지 못한 직원 번호는 그대로 두고 번호가 없는 문구는 직원을 찾지 않는다")
    void keepsUnknownRefsAndSkipsLookupWithoutRefs() {
        // given: 9번 직원은 없음
        when(employeeRepository.findAllById(List.of(9L))).thenReturn(List.of());

        // when & then: "직원 #9" 는 그대로
        assertThat(service.withNames("1명 실패(직원 #9)")).isEqualTo("1명 실패(직원 #9)");

        // when & then: 번호 없는 문구·빈 문구는 그대로이고 직원을 더 찾지 않음
        assertThat(service.withNames("재직자 20명 부여·재계산")).isEqualTo("재직자 20명 부여·재계산");
        assertThat(service.withNames(null)).isNull();
        verify(employeeRepository, never()).findAllById(List.of());
        verify(employeeRepository).findAllById(any());
    }

    private static Employee employee(Long id, String name) {
        Employee e = Employee.builder().email(name + "@company.com").passwordHash("h").name(name)
                .hireDate(LocalDate.of(2020, 1, 1)).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
