package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.PromotionNotice;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.leave.repository.PromotionNoticeRepository;
import com.company.leave.leave.repository.PromotionNoticeSummary;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 사용 촉진: 사용 기한이 N개월 안에 끝나고 남은 연차가 있는 직원을 찾아, 고른 직원에게 알림·메일을 보내고
 * 발송 이력을 남긴다. 사용 기한은 오늘 기준 상대 날짜로 둔다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 9장(연차 사용 촉진) — 대상은 사용 기한이 1~6개월 안에 끝나고 남은 연차가 있는 재직자,
 * 결재 대기 일수는 남은 연차에서 빼지 않고 따로 보여 준다(f59f276), 이름·부서 검색과 부서 트리 필터(eda9e36·70eb730),
 * 자동 발송은 정한 시기(사용 기한 N개월 전)마다 한 번, 같은 시기에 이미 보냈으면 수동 발송이어도 건너뜀(f879e66),
 * 자동화 탭에서 저장 전 시기로 대상 미리보기(16543f7).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 사용 촉진")
class LeavePromotionServiceTest {

    // 사용 기한은 모두 이 날짜 기준 상대 날짜로 만든다
    private static final LocalDate TODAY = LocalDate.now();

    @Mock private LeaveBalanceService balanceService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private PromotionNoticeRepository noticeRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private NotificationService notificationService;
    @Mock private PolicyService policyService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private DepartmentRepository departmentRepository;

    private LeavePromotionService service;
    // 잔액 서비스가 돌려줄 "재직자별 지금 연차 기간과 잔액" 목록(테스트마다 채운다)
    private final List<LeaveBalanceService.PeriodBalance> balances = new ArrayList<>();
    private final Map<Long, Employee> employees = new HashMap<>();
    private Employee hrAdmin;

    // 공통 준비: 보낸 사람 김인사(id 99, 인사관리자), 결재 대기 0일, 발송 이력 없음, 정책은 기본값(자동 발송 시기 기본)
    @BeforeEach
    void setUp() {
        service = new LeavePromotionService(balanceService, requestRepository, noticeRepository, employeeRepository,
                notificationService, policyService, eventPublisher,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), departmentRepository);
        hrAdmin = employee(99L, "김인사", "hr@company.com");
        hrAdmin.changeCompanyRoles(java.util.List.of(Role.HR_ADMIN), null);
        lenient().when(balanceService.balancesAsOf(any(), eq(true), eq(true))).thenReturn(balances);
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(noticeRepository.summarize(any())).thenReturn(List.of());
        lenient().when(employeeRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(employees.get(inv.<Long>getArgument(0))));
        lenient().when(policyService.getActivePolicy()).thenReturn(LeavePolicy.createDefault());
    }

    // 대상 조건: 사용 기한이 고른 개월 수 안 + 남은 연차 있음. 남은 연차가 모두 결재 대기여도 아직 승인 전이라 대상이다.
    @Test
    @DisplayName("사용 기한이 고른 개월 안이고 남은 연차가 있는 직원만 대상이다")
    void targetsOnlyEmployeesWithRemainingLeaveExpiringWithinChosenMonths() {
        // given: 두달(기한 2개월 뒤, 남은 10일), 다씀(1개월 뒤, 남은 0일), 일곱달(7개월 뒤), 다신청(20일 뒤, 남은 2일 모두 결재 대기)
        period(employee(1L, "두달", "a@company.com"), TODAY.plusMonths(2), "15", "5");
        period(employee(2L, "다씀", "b@company.com"), TODAY.plusMonths(1), "15", "15");
        period(employee(3L, "일곱달", "c@company.com"), TODAY.plusMonths(7), "15", "0");
        period(employee(4L, "다신청", "d@company.com"), TODAY.plusDays(20), "15", "13");
        when(requestRepository.sumPendingDeductedDays(eq(4L), anyInt())).thenReturn(new BigDecimal("2"));

        // when & then: 남은 연차를 모두 결재 대기로 신청해 둔 직원도 남은 연차가 있으면 대상(결재 대기 일수로 따로 보여 줌).
        // 6개월·3개월이면 다신청·두달, 1개월이면 다신청만(사용 기한 가까운 순). 다 쓴 직원과 7개월 뒤 직원은 빠진다
        assertThat(service.targets(6)).extracting(LeavePromotionService.Target::name).containsExactly("다신청", "두달");
        assertThat(service.targets(3)).extracting(LeavePromotionService.Target::name).containsExactly("다신청", "두달");
        assertThat(service.targets(1)).extracting(LeavePromotionService.Target::name).containsExactly("다신청");
    }

    // 목록은 사용 기한이 가까운 순이고, 결재 대기 일수는 남은 연차에서 빼지 않고 따로 보여 준다(f59f276).
    @Test
    @DisplayName("사용 기한이 가까운 순이고 결재 대기 일수를 따로 보여준다")
    void sortsByNearestExpiryAndShowsPendingDaysSeparately() {
        // given: 나중(기한 5개월 뒤), 먼저(기한 10일 뒤, 16일 중 4일 사용, 결재 대기 2.125일)
        period(employee(1L, "나중", "a@company.com"), TODAY.plusMonths(5), "15", "5");
        period(employee(2L, "먼저", "b@company.com"), TODAY.plusDays(10), "16", "4");
        when(requestRepository.sumPendingDeductedDays(eq(2L), anyInt())).thenReturn(new BigDecimal("2.125"));

        // when: 6개월 안 대상 조회
        List<LeavePromotionService.Target> targets = service.targets(6);

        // then: 먼저가 앞, 남은 연차 12일(대기는 빼지 않음), 결재 대기 2.125일, 남은 기간 10일
        assertThat(targets).extracting(LeavePromotionService.Target::name).containsExactly("먼저", "나중");
        LeavePromotionService.Target earlierTarget = targets.get(0);
        assertThat(earlierTarget.remaining()).isEqualByComparingTo("12");
        assertThat(earlierTarget.pending()).isEqualByComparingTo("2.125");
        assertThat(earlierTarget.daysLeft()).isEqualTo(10);
        assertThat(earlierTarget.timeLeft()).isEqualTo("10일");
    }

    // 발송 이력 요약은 "이번 연차 기간" 것만 보여 준다: 지난 기간에 보낸 횟수는 섞이면 안 된다.
    @Test
    @DisplayName("이번 연차 기간에 보낸 횟수와 최근 발송 시각을 보여준다")
    void showsSendCountAndLastSentTimeInCurrentPeriod() {
        // given: 이번 기간에 2번(마지막 2026-09-01), 지난 기간에 5번 보낸 이력
        LeaveBalanceService.PeriodBalance pb = period(employee(1L, "홍길동", "a@company.com"), TODAY.plusMonths(2), "15", "5");
        Instant last = Instant.parse("2026-09-01T00:00:00Z");
        when(noticeRepository.summarize(any())).thenReturn(List.of(
                new PromotionNoticeSummary(1L, pb.balance().getYear(), 2, last),
                new PromotionNoticeSummary(1L, pb.balance().getYear() - 1, 5, Instant.now())));

        // when: 대상 조회
        LeavePromotionService.Target t = service.targets(6).get(0);

        // then: 보낸 횟수 2, 최근 발송 2026-09-01(지난 기간 이력 제외)
        assertThat(t.noticeCount()).isEqualTo(2);
        assertThat(t.lastNotifiedAt()).isEqualTo(last);
    }

    // 촉진 목록 검색은 다른 목록과 같은 규칙: 단어마다 이름 또는 부서에 맞아야 하고, 상위 부서로 찾으면 하위 부서 직원도 나온다.
    @Test
    @DisplayName("이름이나 부서로 찾고 상위 부서로 찾으면 하위 부서도 나온다")
    void searchesByNameOrDepartmentIncludingChildDepartments() {
        // given: 연구소 › 개발팀, 영업팀. 김개발(개발팀), 박영업(영업팀), 이소장(연구소)
        Department lab = department(1L, "연구소", null);
        Department devTeam = department(2L, "개발팀", lab);
        Department salesTeam = department(3L, "영업팀", null);
        when(departmentRepository.findAll()).thenReturn(List.of(lab, devTeam, salesTeam));
        period(inDepartment(employee(1L, "김개발", "a@company.com"), devTeam), TODAY.plusMonths(2), "15", "5");
        period(inDepartment(employee(2L, "박영업", "b@company.com"), salesTeam), TODAY.plusMonths(3), "15", "5");
        period(inDepartment(employee(3L, "이소장", "c@company.com"), lab), TODAY.plusMonths(4), "15", "5");

        // when & then: 이름 일부·부서 이름으로 찾기, "연구소"는 하위 개발팀 포함, "연구소 김"은 두 단어 모두 맞는 김개발만,
        // 빈칸 검색어는 전원, 2개월로 좁히면 연구소 쪽은 김개발만
        assertThat(service.targets(6, "박영")).extracting(LeavePromotionService.Target::name).containsExactly("박영업");
        assertThat(service.targets(6, "개발팀")).extracting(LeavePromotionService.Target::name).containsExactly("김개발");
        assertThat(service.targets(6, "연구소")).extracting(LeavePromotionService.Target::name)
                .containsExactly("김개발", "이소장");
        assertThat(service.targets(6, "연구소 김")).extracting(LeavePromotionService.Target::name).containsExactly("김개발");
        assertThat(service.targets(6, "  ")).hasSize(3);
        assertThat(service.targets(2, "연구소")).extracting(LeavePromotionService.Target::name).containsExactly("김개발");
    }

    // 화면 부서 트리 필터는 체크한 부서 그대로만 본다(하위 부서를 따로 펼치지 않음, 70eb730). 검색어의 상위 부서 규칙과 다르다.
    @Test
    @DisplayName("부서 트리에서 고른 부서 소속만 나오고 하위 부서는 따로 펼치지 않는다")
    void departmentTreeFilterShowsOnlyChosenDepartmentMembers() {
        // given: 연구소 › 개발팀, 영업팀 소속 직원과 부서 없는 무소속 직원
        Department lab = department(1L, "연구소", null);
        Department devTeam = department(2L, "개발팀", lab);
        Department salesTeam = department(3L, "영업팀", null);
        period(inDepartment(employee(1L, "김개발", "a@company.com"), devTeam), TODAY.plusMonths(2), "15", "5");
        period(inDepartment(employee(2L, "박영업", "b@company.com"), salesTeam), TODAY.plusMonths(3), "15", "5");
        period(inDepartment(employee(3L, "이소장", "c@company.com"), lab), TODAY.plusMonths(4), "15", "5");
        // employee() 는 기본으로 저장 전 부서(id 없음)를 붙이므로 무소속은 부서를 비운다
        period(inDepartment(employee(4L, "무소속", "d@company.com"), null), TODAY.plusMonths(5), "15", "5");

        // when & then: 연구소만 고르면 이소장만(개발팀 제외), 연구소·개발팀이면 둘 다, 아무것도 안 고르면 전원 4명
        assertThat(service.targets(6, null, List.of(1L))).extracting(LeavePromotionService.Target::name)
                .containsExactly("이소장");
        assertThat(service.targets(6, null, List.of(1L, 2L))).extracting(LeavePromotionService.Target::name)
                .containsExactly("김개발", "이소장");
        assertThat(service.targets(6, null, List.of())).hasSize(4);
    }

    // 2026-11-03 ZAP Z2 와 같은 꼴: "?departmentIds=" 의 빈 값은 null 로 들어오고, Set.copyOf 가 null 에서 NPE(500)였다.
    // 빈 값은 버리고, 남는 부서가 없으면 부서 조건 없음(전원)이다.
    @Test
    @DisplayName("고른 부서에 빈 값이 섞여도 오류 없이 나머지 부서로 거른다")
    void ignoresNullDepartmentIdsAndFiltersByTheRest() {
        // given: 개발팀·영업팀 소속 직원
        Department devTeam = department(2L, "개발팀", null);
        Department salesTeam = department(3L, "영업팀", null);
        period(inDepartment(employee(1L, "김개발", "a@company.com"), devTeam), TODAY.plusMonths(2), "15", "5");
        period(inDepartment(employee(2L, "박영업", "b@company.com"), salesTeam), TODAY.plusMonths(3), "15", "5");

        // when & then: 개발팀 + 빈 값이면 김개발만, 빈 값만이면 둘 다
        assertThat(service.targets(6, null, java.util.Arrays.asList(2L, null)))
                .extracting(LeavePromotionService.Target::name).containsExactly("김개발");
        assertThat(service.targets(6, null, java.util.Collections.singletonList(null))).hasSize(2);
    }

    // 남은 기간 문구는 서버가 계산해 화면·알림·메일이 같은 문구를 쓴다. 말일·딱 맞는 개월·당일 경계를 본다.
    @Test
    @DisplayName("남은 기간은 서버가 개월과 일로 계산한다")
    void serverComputesRemainingTimeInMonthsAndDays() {
        // given: 오늘 2026-10-02
        LocalDate d = LocalDate.of(2026, 10, 2);

        // when & then: 12-31까지 "2개월 29일", 다음 해 1-2까지 "3개월", 10-14까지 "12일", 기한 당일은 "오늘 하루"
        assertThat(LeavePromotionService.timeLeft(d, LocalDate.of(2026, 12, 31))).isEqualTo("2개월 29일");
        assertThat(LeavePromotionService.timeLeft(d, LocalDate.of(2027, 1, 2))).isEqualTo("3개월");
        assertThat(LeavePromotionService.timeLeft(d, LocalDate.of(2026, 10, 14))).isEqualTo("12일");
        assertThat(LeavePromotionService.timeLeft(d, d)).isEqualTo("오늘 하루");
    }

    // 수동 발송 한 건의 전체 내용: 앱 알림 문구, 메일 수신자·제목·본문(보낸 관리자 표시 포함), 발송 이력 저장.
    @Test
    @DisplayName("고른 직원에게 알림과 메일을 보내고 발송 이력을 남긴다")
    void sendsNoticeAndMailToChosenEmployeesAndRecordsHistory() {
        // given: 홍길동, 기한 2개월 뒤, 15일 중 5일 사용(남은 10일), 결재 대기 2.125일
        LeaveBalanceService.PeriodBalance pb = period(employee(1L, "홍길동", "hong@company.com"), TODAY.plusMonths(2), "15", "5");
        when(requestRepository.sumPendingDeductedDays(eq(1L), anyInt())).thenReturn(new BigDecimal("2.125"));

        // when: 김인사가 홍길동에게 보냄
        LeavePromotionService.SendResult result = service.send(List.of(1L), 99L);

        // then: 1명 발송·메일 1명, 내 휴가로 가는 알림 문구, 메일 제목·본문(수신자·발송자·남은 연차·결재 대기·사용 기한 D-day)
        assertThat(result).isEqualTo(new LeavePromotionService.SendResult(1, 1, 0));
        verify(notificationService).notify(eq(1L), eq("LEAVE_PROMOTION"), eq("연차 사용 촉진 안내"),
                eq("남은 연차 10일(결재 대기 2.125일), 사용 기한 " + pb.period().end() + "("
                        + LeavePromotionService.timeLeft(TODAY, pb.period().end()) + " 남음). 기한 전에 휴가를 신청해 주세요."),
                eq("/my-leaves"));
        ArgumentCaptor<LeaveMail> mail = ArgumentCaptor.forClass(LeaveMail.class);
        verify(eventPublisher).publishEvent(mail.capture());
        assertThat(mail.getValue().to()).containsExactly("hong@company.com");
        assertThat(mail.getValue().subject()).isEqualTo("[연차관리] 연차 사용 촉진 안내 - 남은 연차 10일 (사용 기한 "
                + pb.period().end() + ")");
        assertThat(mail.getValue().text()).contains("수신자: 홍길동", "발송자: 김인사 (인사관리자)",
                "사용하지 않은 연차가 10일 남아 있습니다. (결재 대기 중인 휴가 2.125일)", "결재 대기: 2.125일", "남은 연차: 10일",
                "사용 기한: " + pb.period().end() + " (" + LeavePromotionService.timeLeft(TODAY, pb.period().end())
                        + " 남음, D-" + (pb.period().end().toEpochDay() - TODAY.toEpochDay()) + ")");
        // then: 발송 이력에 직원·사용 기한·남은 10일·메일 주소·보낸 관리자(99)가 남음
        ArgumentCaptor<PromotionNotice> notice = ArgumentCaptor.forClass(PromotionNotice.class);
        verify(noticeRepository).save(notice.capture());
        assertThat(notice.getValue().getEmployeeId()).isEqualTo(1L);
        assertThat(notice.getValue().getPeriodEnd()).isEqualTo(pb.period().end());
        assertThat(notice.getValue().getRemainingDays()).isEqualByComparingTo("10");
        assertThat(notice.getValue().getEmail()).isEqualTo("hong@company.com");
        assertThat(notice.getValue().getSentBy()).isEqualTo(99L);
    }

    // 화면에서 고른 뒤 그 사이 연차를 다 써 대상이 아니게 된 직원은 보낼 때 다시 확인해 건너뛴다.
    @Test
    @DisplayName("그 사이 대상이 아니게 된 직원은 건너뛴다")
    void skipsEmployeesNoLongerEligible() {
        // given: 대상(남은 10일), 다씀(남은 0일)
        period(employee(1L, "대상", "a@company.com"), TODAY.plusMonths(2), "15", "5");
        period(employee(2L, "다씀", "b@company.com"), TODAY.plusMonths(2), "15", "15");

        // when: 대상·다씀·대상(중복 선택)으로 보냄
        LeavePromotionService.SendResult result = service.send(List.of(1L, 2L, 1L), 99L);

        // then: 1명 발송(중복은 한 번), 다씀은 건너뜀 1명, 이력도 한 건
        assertThat(result).isEqualTo(new LeavePromotionService.SendResult(1, 1, 1));
        verify(noticeRepository, times(1)).save(any());
    }

    // 메일 주소가 없는 직원도 앱 알림은 받아야 한다. 이력에는 보낸 주소가 없음으로 남긴다.
    @Test
    @DisplayName("메일 주소가 없으면 알림만 보내고 이력에 주소를 비운다")
    void sendsOnlyNoticeAndBlankAddressWhenNoEmail() {
        // given: 메일 주소 없는 직원, 남은 10일
        period(employee(1L, "주소없음", null), TODAY.plusMonths(2), "15", "5");

        // when: 보냄
        LeavePromotionService.SendResult result = service.send(List.of(1L), 99L);

        // then: 알림 1명·메일 0명, 메일 이벤트 없음, 이력의 주소는 비어 있음
        assertThat(result).isEqualTo(new LeavePromotionService.SendResult(1, 0, 0));
        verify(eventPublisher, never()).publishEvent(any());
        ArgumentCaptor<PromotionNotice> notice = ArgumentCaptor.forClass(PromotionNotice.class);
        verify(noticeRepository).save(notice.capture());
        assertThat(notice.getValue().getEmail()).isNull();
    }

    // 빈 선택으로 보내기를 누르면 아무 일도 하지 않고 입력 오류로 안내한다.
    @Test
    @DisplayName("아무도 고르지 않으면 보낼 수 없다")
    void cannotSendWithoutSelection() {
        // when & then: 아무도 고르지 않고 보내면 입력 오류(400)
        assertThatThrownBy(() -> service.send(List.of(), 99L))
                .isInstanceOfSatisfying(BusinessException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
    }

    // 자동 발송(f879e66): 발송 시기(6개월 전·2개월 전)에 들어온 직원에게, 들어와 있는 시기 중 가장 가까운 시기로 한 번씩 보낸다.
    @Test
    @DisplayName("자동 발송은 발송 시기에 들어온 직원에게 가장 가까운 시기로 한 번씩 보낸다")
    void autoSendSendsOncePerEmployeeForNearestWindow() {
        // given: 발송 시기 6·2개월 전, 다섯달(기한 5개월 뒤), 한달(1개월 뒤), 다씀(남은 0일)
        enableAutoSend(6, 2);
        period(employee(1L, "다섯달", "a@company.com"), TODAY.plusMonths(5), "15", "5");
        period(employee(2L, "한달", "b@company.com"), TODAY.plusMonths(1), "15", "5");
        period(employee(3L, "다씀", "c@company.com"), TODAY.plusMonths(1), "15", "15");

        // when: 자동 발송 실행
        LeavePromotionService.AutoResult result = service.autoSend();

        // then: 2명 발송·메일 2명. 한달은 2개월 전 시기, 다섯달은 6개월 전 시기로 이력(보낸 관리자 없음)
        assertThat(result).isEqualTo(new LeavePromotionService.AutoResult(2, 2, 0));
        ArgumentCaptor<PromotionNotice> notices = ArgumentCaptor.forClass(PromotionNotice.class);
        verify(noticeRepository, times(2)).save(notices.capture());
        assertThat(notices.getAllValues()).extracting(PromotionNotice::getEmployeeId, PromotionNotice::getAutoMonths,
                        PromotionNotice::getSentBy)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, 2, null),
                        org.assertj.core.groups.Tuple.tuple(1L, 6, null));
        // then: 메일 발송자는 "자동 발송 (사용 기한 2개월 전 안내)"
        ArgumentCaptor<LeaveMail> mails = ArgumentCaptor.forClass(LeaveMail.class);
        verify(eventPublisher, times(2)).publishEvent(mails.capture());
        assertThat(mails.getAllValues().get(0).text()).contains("발송자: 자동 발송 (사용 기한 2개월 전 안내)");
    }

    // 법정 촉진처럼 시기마다 한 번: 같은 시기 안에 관리자가 이미 수동으로 보냈으면 자동 발송은 건너뛴다.
    @Test
    @DisplayName("같은 시기에 이미 보낸 직원은 관리자 수동 발송이어도 건너뛴다")
    void autoSendSkipsEmployeesAlreadySentInSameWindowEvenManually() {
        // given: 발송 시기 6·2개월 전, 한달(기한 1개월 뒤), 열흘 전 관리자 수동 발송 이력(2개월 전 시기 안)
        enableAutoSend(6, 2);
        LeaveBalanceService.PeriodBalance pb = period(employee(1L, "한달", "a@company.com"), TODAY.plusMonths(1), "15", "5");
        when(noticeRepository.findByEmployeeIdIn(any())).thenReturn(List.of(
                sentNotice(1L, pb.balance().getYear(), TODAY.minusDays(10), null))); // 2개월 전 시기 안의 수동 발송

        // when: 자동 발송 실행
        LeavePromotionService.AutoResult result = service.autoSend();

        // then: 보낸 사람 0명, 이미 보내 건너뜀 1명, 이력 저장 없음, 미리보기도 비어 있음
        assertThat(result).isEqualTo(new LeavePromotionService.AutoResult(0, 0, 1));
        verify(noticeRepository, never()).save(any());
        assertThat(service.autoPreview()).isEmpty();
    }

    // 앞 시기(6개월 전)에 보낸 이력이나 지난 연차 기간 이력은 이번 시기(2개월 전) 발송을 막지 않는다.
    @Test
    @DisplayName("앞 시기에 보낸 것은 다음 시기 발송을 막지 않는다")
    void sendInEarlierWindowDoesNotBlockLaterWindow() {
        // given: 한달(기한 1개월 뒤), 넉 달 전 6개월 전 시기 자동 발송 이력, 사흘 전 지난 기간 수동 발송 이력
        enableAutoSend(6, 2);
        LeaveBalanceService.PeriodBalance pb = period(employee(1L, "한달", "a@company.com"), TODAY.plusMonths(1), "15", "5");
        when(noticeRepository.findByEmployeeIdIn(any())).thenReturn(List.of(
                sentNotice(1L, pb.balance().getYear(), TODAY.minusMonths(4), 6), // 6개월 전 시기에 보냄
                sentNotice(1L, pb.balance().getYear() - 1, TODAY.minusDays(3), null))); // 지난 연차 기간 발송은 무관

        // when & then: 미리보기는 2개월 전 시기로 한 명, 실제 자동 발송도 1명
        assertThat(service.autoPreview()).extracting(LeavePromotionService.AutoTarget::stageMonths).containsExactly(2);
        assertThat(service.autoSend().sent()).isEqualTo(1);
    }

    // 발송 시기에 아직 들어오지 않은 직원에게는 자동으로 보내지 않는다.
    @Test
    @DisplayName("발송 시기 밖의 직원은 자동으로 보내지 않는다")
    void autoSendSkipsEmployeesOutsideWindows() {
        // given: 발송 시기 2개월 전뿐, 다섯달(기한 5개월 뒤)
        enableAutoSend(2);
        period(employee(1L, "다섯달", "a@company.com"), TODAY.plusMonths(5), "15", "5");

        // when & then: 자동 발송 0명, 알림도 없음
        assertThat(service.autoSend()).isEqualTo(new LeavePromotionService.AutoResult(0, 0, 0));
        verify(notificationService, never()).notify(any(), any(), any(), any(), any());
    }

    // 자동화 탭 미리보기는 대상과 시기만 보여 주고 실제로 보내거나 이력을 남기면 안 된다.
    @Test
    @DisplayName("미리보기는 보내지 않고 대상과 발송 시기만 알려준다")
    void previewShowsTargetsAndWindowsWithoutSending() {
        // given: 발송 시기 6·2개월 전, 다섯달(기한 5개월 뒤)
        enableAutoSend(6, 2);
        period(employee(1L, "다섯달", "a@company.com"), TODAY.plusMonths(5), "15", "5");

        // when & then: 미리보기에 다섯달·6개월 전 시기가 나오고, 이력 저장·알림은 없음
        assertThat(service.autoPreview()).extracting(LeavePromotionService.AutoTarget::name,
                LeavePromotionService.AutoTarget::stageMonths).containsExactly(org.assertj.core.groups.Tuple.tuple("다섯달", 6));
        verify(noticeRepository, never()).save(any());
        verify(notificationService, never()).notify(any(), any(), any(), any(), any());
    }

    // 자동화 탭에서 시기를 바꾸는 중(저장 전)에도 그 시기 기준 대상을 미리 본다(16543f7).
    @Test
    @DisplayName("저장하기 전 발송 시기로 미리 보면 그 시기 기준 대상이 나온다")
    void previewWithUnsavedWindowsUsesThoseWindows() {
        // given: 자동 발송 켬, 다섯달(기한 5개월 뒤)
        enableAutoSend(2); // 저장된 시기는 2개월 전뿐
        period(employee(1L, "다섯달", "a@company.com"), TODAY.plusMonths(5), "15", "5");

        // when & then: 저장된 시기 기준으로는 아직 대상이 아님
        assertThat(service.autoPreview()).isEmpty(); // 저장된 시기 기준: 아직 아님
        // when & then: 바꾸는 중인 시기로 보면 다섯달이 6개월 전 시기 대상, 시기를 모두 빼면 대상 없음
        assertThat(service.autoPreview(List.of(2, 6, 6, 9, 0)))  // 바꾸는 중: 6개월 전 추가(범위 밖·중복은 무시)
                .extracting(LeavePromotionService.AutoTarget::name, LeavePromotionService.AutoTarget::stageMonths)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("다섯달", 6));
        assertThat(service.autoPreview(List.of())).isEmpty();
        // then: 미리보기는 보내지 않음
        verify(noticeRepository, never()).save(any());
    }

    // 휴직 결정 7 "연차 촉진 메일은 보내지 않는다": 휴직 중에는 로그인할 수 없어 연차를 쓸 수도 없다. 화면 목록에서 빠지고,
    // 그 전에 골라 둔 상태로 보내도(수동) 건너뛴다. 자동 발송도 같은 목록을 쓴다.
    @Test
    @DisplayName("오늘 휴직 중인 직원은 촉진 대상에서 빠지고 골라 보내도 건너뛴다")
    void employeeOnAbsenceTodayIsExcludedFromTargetsAndSend() {
        // given: 휴직(오늘 앞뒤 5일 확정 휴직)과 근무(휴직 없음), 둘 다 사용 기한 2개월 뒤·남은 10일
        Employee onAbsence = employee(1L, "휴직", "a@company.com");
        period(onAbsence, TODAY.plusMonths(2), "15", "5");
        period(employee(2L, "근무", "b@company.com"), TODAY.plusMonths(2), "15", "5");
        List<LeaveOfAbsence> absences = List.of(
                AbsenceFixtures.approved(onAbsence, TODAY.minusDays(5), TODAY.plusDays(5)));
        LeavePromotionService withAbsences = new LeavePromotionService(balanceService, requestRepository,
                noticeRepository, employeeRepository, notificationService, policyService, eventPublisher,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), departmentRepository,
                AbsenceFixtures.lookup(absences, Clock.systemDefaultZone()),
                Clock.systemDefaultZone());

        // when & then: 대상 목록에는 근무만
        assertThat(withAbsences.targets(6)).extracting(LeavePromotionService.Target::name).containsExactly("근무");

        // when: 휴직·근무 둘 다 골라 보낸다
        LeavePromotionService.SendResult result = withAbsences.send(List.of(1L, 2L), 99L);

        // then: 근무 1명만 보내고 휴직은 건너뜀, 휴직자에게는 알림도 없다
        assertThat(result).isEqualTo(new LeavePromotionService.SendResult(1, 1, 1));
        verify(notificationService, never()).notify(eq(1L), any(), any(), any(), any());
    }

    // --- helpers ---

    // 부서 하나(id·이름·상위 부서)
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // 직원을 그 부서 소속으로 바꾼다
    private static Employee inDepartment(Employee e, Department d) {
        ReflectionTestUtils.setField(e, "department", d);
        return e;
    }

    // 정책에서 자동 발송을 켜고 발송 시기(사용 기한 N개월 전)를 정한다
    private void enableAutoSend(Integer... months) {
        LeavePolicy policy = LeavePolicy.createDefault();
        policy.applyAutomation(true, List.of(months));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
    }

    // 발송 이력 한 건: 그날 보냄, autoMonths 가 없으면 관리자(99) 수동 발송
    private static PromotionNotice sentNotice(Long employeeId, int year, LocalDate sentOn, Integer autoMonths) {
        PromotionNotice n = new PromotionNotice(employeeId, year, sentOn.plusMonths(1), BigDecimal.TEN, 30,
                "a@company.com", autoMonths == null ? 99L : null, autoMonths);
        ReflectionTestUtils.setField(n, "sentAt", sentOn.atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).toInstant());
        return n;
    }

    // 재직 직원(기본 부서는 id 없는 "개발팀")
    private Employee employee(Long id, String name, String email) {
        Employee e = Employee.builder().email(email).passwordHash("h").name(name)
                .department(new Department("개발팀", null, 0)).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }

    /** 사용 기한이 end 인 지금 기간(1년). 이월 없음. */
    private LeaveBalanceService.PeriodBalance period(Employee e, LocalDate end, String granted, String used) {
        LocalDate start = end.minusYears(1).plusDays(1);
        LeaveBalance b = new LeaveBalance(e.getId(), start.getYear());
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        LeaveBalanceService.PeriodBalance pb = new LeaveBalanceService.PeriodBalance(
                e, new LeavePeriodCalculator.Period(start.getYear(), start, end), b);
        balances.add(pb);
        return pb;
    }
}
