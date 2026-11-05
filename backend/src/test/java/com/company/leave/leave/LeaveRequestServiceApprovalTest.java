package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.dto.LeaveRequestDtos.ApproverKind;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 결재(단일 결재): 권한 있는 한 명이 승인하면 확정.
 * <ul>
 *   <li>팀장: 맡은 부서(하위 포함) 직원의 신청. 본인 신청은 상위 부서 팀장에게 가고, 최상위 부서(부모 없는 부서) 팀장만
 *       자가 승인(보안 점검 2026-10-28 L8: 자가 승인 테스트는 제품개발팀을 최상위 부서로 올려서 본다)</li>
 *   <li>인사관리자·시스템 관리자: 모든 신청(본인 포함), 강제 취소·강제 등록</li>
 * </ul>
 * 조직: 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장).
 * 본사 ⊃ 경영지원팀(인사관리자), 영업팀(영업팀장), 총무팀(부서장 없음).
 *
 * <p>지키는 규칙과 근거(docs/policy/policy-overview.md):
 * <ul>
 *   <li>결재 권한·결재 요청 경로·결재함: 6장 "결재". 단일 결재 전환(f15931c), 하위 팀장 자가 승인 차단(1ab353e)</li>
 *   <li>승인 때 다시 하는 검사: 같은 날 두 번 승인(dddd8e3), 오류 분석 L2(취소 요청 중 반차 옆의 반차)·L3(동시 승인 문구)·
 *       L4(금지 기간과 겹친 결재 대기)(d9016c8). 5장 "기본"·"금지 기간을 새로 정할 때 이미 있는 휴가"</li>
 *   <li>취소·강제 취소: 7장 "취소". 자가 승인할 수 있는 사람의 본인 취소는 바로 확정(5c1059e, 2026-10-21)</li>
 *   <li>강제 등록: 8장 "인사관리자 직접 처리". 본인 휴가 강제 등록은 이벤트 로그에 따로 남김
 *       (docs/decisions/2026-10-28-security-review.md L7)</li>
 *   <li>결재 메일(받는 사람·참조·한 대화로 묶기·처리자 표시): 34ed854, fdb36e8, 1fe7892</li>
 *   <li>금지 기간 등록 때 기존 휴가 처리(@Nested 금지_기간_등록): 5장 "금지 기간을 새로 정할 때 이미 있는 휴가"</li>
 * </ul>
 * 날짜: TUE = 2027-05-04(화, 앞날 근무일), PAST_TUE = 2026-09-01(지난 화요일, 강제 등록용), PAST_SAT = 2026-09-05(토).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 결재")
class LeaveRequestServiceApprovalTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    private static final LocalDate PAST_TUE = LocalDate.of(2026, 9, 1);
    private static final LocalDate PAST_SAT = LocalDate.of(2026, 9, 5);

    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveTypeService leaveTypeService;
    @Mock private EmployeeService employeeService;
    @Mock private LeaveBalanceService balanceService;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveAccrualCalculator accrualCalculator;
    @Mock private CalendarEventRepository calendarEventRepository;
    @Mock private NotificationService notificationService;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock private LeavePolicy policy;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;

    private LeaveRequestService service;

    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final Map<Long, Employee> employees = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private final LeaveBalance balance = new LeaveBalance(0L, 2027);

    private Department headOffice;
    private Department productTeam;
    private Department platformPart;
    private Department generalAffairsTeam;

    private Employee systemAdmin;
    private Employee hrAdmin;
    private Employee devLead;
    private Employee partLead;
    private Employee deputyPartLead;
    private Employee devMember;
    private Employee partMember;
    private Employee salesLead;
    private Employee generalAffairsMember;

    // 공통 준비: 위 조직도와 직원, 부서장·하위 부서 조회, 활성 관리자(admin·인사관리자), 잔액(당겨쓰기 넉넉히 허용), 저장 때 id 부여
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher,
                        new AccountMailProperties("noreply@company.com", "http://localhost:5173"), null, null),
                auditService, TestClock.CLOCK);

        headOffice = department(1L, "본사", null);
        productTeam = department(2L, "제품개발팀", headOffice);
        platformPart = department(3L, "플랫폼파트", productTeam);
        Department supportTeam = department(5L, "경영지원팀", headOffice);
        Department salesTeam = department(9L, "영업팀", headOffice);
        generalAffairsTeam = department(10L, "총무팀", headOffice);

        systemAdmin = employee(1L, headOffice, Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(systemAdmin, "systemAccount", true);
        hrAdmin = employee(11L, supportTeam, Role.EMPLOYEE, Role.TEAM_LEAD, Role.HR_ADMIN);
        devLead = employee(2L, productTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        partLead = employee(7L, platformPart, Role.EMPLOYEE, Role.TEAM_LEAD);
        deputyPartLead = employee(20L, platformPart, Role.EMPLOYEE); // 직위만 부파트장, 부서장은 아님(팀장 줄 없음)
        devMember = employee(6L, productTeam, Role.EMPLOYEE);
        partMember = employee(13L, platformPart, Role.EMPLOYEE);
        salesLead = employee(8L, salesTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        generalAffairsMember = employee(14L, generalAffairsTeam, Role.EMPLOYEE);

        productTeam.assignLead(devLead);
        platformPart.assignLead(partLead);
        supportTeam.assignLead(hrAdmin);
        salesTeam.assignLead(salesLead);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(productTeam));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(platformPart));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(supportTeam));
        lenient().when(departmentRepository.findByLeadId(8L)).thenReturn(List.of(salesTeam));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));
        lenient().when(departmentRepository.findSubtreeIds(9L)).thenReturn(List.of(9L));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(1L, 11L));
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다(상한 검사는 LeaveRequestServiceNegativeLimitTest)
        lenient().when(policy.getNegativeLimitDays()).thenReturn(new BigDecimal("1000"));
        lenient().when(policy.isNextPeriodReservationEnabled()).thenReturn(true);
        lenient().when(policy.allows(any())).thenReturn(true);
        lenient().when(balanceService.getOrCreate(anyLong(), anyInt())).thenReturn(balance);
        lenient().when(balanceService.remainingWithoutCreating(anyLong(), anyInt()))
                .thenAnswer(inv -> balance.remaining());
        lenient().when(requestRepository.sumPendingDeductedDays(anyLong(), anyInt())).thenReturn(BigDecimal.ZERO);
        lenient().when(leaveTypeService.getEntity(1L)).thenReturn(annual);
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            long id = 1000L + requests.size();
            ReflectionTestUtils.setField(r, "id", id);
            requests.put(id, r);
            return r;
        });
    }

    // --- 결재 권한 ---

    // 같은 날 종일 연차가 두 건 결재 대기로 들어와 둘 다 승인되고 두 번 차감되던 버그(dddd8e3)를 막는다.
    @Test
    @DisplayName("같은 날 두 번 들어온 신청은 하나만 승인되고 두 번 차감되지 않는다")
    void approvesOnlyOneOfDuplicateSameDayRequestsAndDeductsOnce() {
        // given: 더블클릭·탭 두 개로 파트원의 같은 날(05-04) 종일 연차가 두 건 결재 대기가 됨
        LeaveRequest firstRequest = pendingRequest(partMember);
        LeaveRequest secondRequest = pendingRequest(partMember);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(firstRequest, secondRequest));

        // when: 파트장이 첫 번째 건을 승인
        service.approve(firstRequest.getId(), partLead.getId()); // 다른 건은 아직 결재 대기라 막지 않는다

        // when & then: 두 번째 건은 이미 승인된 휴가와 겹쳐 승인할 수 없다
        assertThatThrownBy(() -> service.approve(secondRequest.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        // then: 두 번째 건은 결재 대기 그대로, 차감은 1일 한 번뿐
        assertThat(secondRequest.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
    }

    // 오류 분석 L2: 승인 때는 취소 요청 중인 휴가를 승인된 휴가로 보고 오전+오후 규칙만 본다(새 신청만 취소 요청 중인 날을 모두 막는다).
    @Test
    @DisplayName("같은 날 오전 반차를 취소 요청하는 동안에도 먼저 낸 오후 반차는 승인된다")
    void approvesEarlierPmHalfDayWhileSameDayAmHalfDayIsCancelRequested() {
        // given: 05-04 승인된 오전 반차를 취소 요청하는 중, 같은 날 오후 반차는 먼저 내 둔 결재 대기
        LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
        LeaveType afternoonHalf = new LeaveType("HALF_PM", "오후 반차", new BigDecimal("0.5"), true, true, true, "#000", 3);
        LeaveRequest morningRequest = oneDayRequest(partMember, morningHalf);
        morningRequest.approve(partLead, TestClock.CLOCK.instant());
        morningRequest.requestCancel("일정 변경");
        LeaveRequest afternoonRequest = oneDayRequest(partMember, afternoonHalf);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(morningRequest, afternoonRequest));

        // when: 파트장이 오후 반차를 승인
        service.approve(afternoonRequest.getId(), partLead.getId());

        // then: 오후 반차는 승인되고 오전 반차는 취소 요청 상태 그대로
        assertThat(afternoonRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(morningRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
    }

    // L2 수정의 반대쪽 경계: 취소 요청 중인 것을 승인된 휴가로 봐도 같은 쪽(오전+오전) 반차면 겹치므로 여전히 막는다.
    @Test
    @DisplayName("취소 요청 중인 같은 쪽 반차가 있으면 승인할 때도 겹침으로 막는다")
    void blocksApprovalWhenSameSideHalfDayIsCancelRequested() {
        // given: 05-04 오전 반차가 승인 후 취소 요청 중, 같은 날 오전 반차 한 건이 또 결재 대기
        LeaveType morningHalf = new LeaveType("HALF_AM", "오전 반차", new BigDecimal("0.5"), true, true, true, "#000", 2);
        LeaveRequest earlier = oneDayRequest(partMember, morningHalf);
        earlier.approve(partLead, TestClock.CLOCK.instant());
        earlier.requestCancel("일정 변경");
        LeaveRequest later = oneDayRequest(partMember, morningHalf);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE)).thenReturn(List.of(earlier, later));

        // when & then: 나중 오전 반차 승인은 날짜 겹침으로 거부
        assertThatThrownBy(() -> service.approve(later.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_DATE_OVERLAP));
        // then: 결재 대기 그대로
        assertThat(later.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 오류 분석 L3: 동시 승인의 늦은 쪽에 잔여 부족 같은 엉뚱한 문구 대신 "이미 처리된 신청"을 알려 준다.
    @Test
    @DisplayName("잠금을 기다리는 동안 다른 결재자가 먼저 처리했으면 이미 처리된 신청이라고 알린다")
    void reportsAlreadyProcessedWhenAnotherApproverWinsLock() {
        // given: 불러온 신청은 아직 결재 대기지만 DB 에서는 이미 승인됨(동시 승인의 늦은 쪽, 오류 분석 L3)
        LeaveRequest request = pendingRequest(partMember);
        when(requestRepository.findCurrentStatus(request.getId())).thenReturn(Optional.of(LeaveRequestStatus.APPROVED));

        // when & then: 인사관리자의 승인은 "이미 처리된 신청입니다. 목록을 새로고침해 주세요."로 거부
        assertThatThrownBy(() -> service.approve(request.getId(), hrAdmin.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING);
                    assertThat(ex.getMessage()).isEqualTo("이미 처리된 신청입니다. 목록을 새로고침해 주세요.");
                });
        // then: 잔액 차감도 캘린더 일정 생성도 없다
        assertThat(balance.getUsed()).as("차감하지 않는다").isEqualByComparingTo("0");
        verify(calendarEventRepository, never()).save(any());
    }

    // 오류 분석 L4: 자동 반려를 피해 남은 금지 기간 속 결재 대기가 승인되던 것을 막는다.
    @Test
    @DisplayName("금지 기간과 겹치는 결재 대기는 승인할 수 없다")
    void cannotApprovePendingRequestOverlappingBlackout() {
        // given: 05-04 결재 대기가 금지 기간과 겹친 채 남아 있음(금지 기간 저장과 같은 때 낸 신청 등, 오류 분석 L4)
        LeaveRequest request = pendingRequest(partMember);
        when(blackoutPeriodRepository.existsOverlap(TUE, TUE)).thenReturn(true);

        // when & then: 파트장 승인은 금지 기간 오류로 거부
        assertThatThrownBy(() -> service.approve(request.getId(), partLead.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT);
                    assertThat(ex.getMessage()).contains("금지 기간");
                });
        // then: 결재 대기 그대로, 차감 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
    }

    // L4 검사의 예외: 금지 기간 허용 종류(연차와 무관인 경조사 등)는 금지 기간 안이어도 승인할 수 있어야 한다.
    @Test
    @DisplayName("금지 기간에도 쓸 수 있는 종류는 금지 기간 안이어도 승인된다")
    void approvesBlackoutExemptTypeInsideBlackout() {
        // given: 금지 기간에도 쓸 수 있는 경조사 05-04 결재 대기, 그날이 금지 기간
        LeaveType condolence = new LeaveType("FAMILY", "경조사", new BigDecimal("1.0"), true, false, false, "#000", 4);
        LeaveRequest request = oneDayRequest(partMember, condolence);
        lenient().when(blackoutPeriodRepository.existsOverlap(TUE, TUE)).thenReturn(true);

        // when: 파트장이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 단일 결재(f15931c): 담당 팀장 한 명의 승인으로 확정되고 그때 차감과 캘린더 등록이 일어난다.
    @Test
    @DisplayName("팀원 신청은 담당 팀장이 승인하면 바로 확정된다")
    void memberRequestIsFinalWhenOwnLeadApproves() {
        // given: 파트원의 05-04 연차 1일 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 플랫폼파트 부서장(파트장)이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 승인 확정, 처리자는 파트장, 1일 차감, 캘린더 일정 생성
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(partLead);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        verify(calendarEventRepository).save(any());
    }

    // 팀장의 결재 권한은 맡은 부서(하위 포함)에만 있다. 다른 팀 팀장은 승인도 반려도 못 한다.
    @Test
    @DisplayName("다른 팀 팀장은 승인할 수 없다")
    void otherTeamLeadCannotApprove() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when & then: 영업팀장은 승인·반려 모두 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(request.getId(), salesLead.getId()));
        assertNoApprovalPermission(() -> service.reject(request.getId(), salesLead.getId(), "사유"));
        // then: 결재 대기 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
    }

    // 인사관리자는 모든 신청을 결재하고, 2단계 결재가 아니라 그 한 번으로 확정된다.
    @Test
    @DisplayName("인사관리자가 승인해도 바로 확정된다")
    void requestIsFinalWhenHrAdminApproves() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 바로 승인 확정, 처리자는 인사관리자
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(hrAdmin);
    }

    // 팀장은 하위 부서 직원의 신청도 결재한다(개발팀장 → 플랫폼파트원).
    @Test
    @DisplayName("상위 부서 팀장도 하위 부서 팀원의 신청을 승인한다")
    void parentLeadApprovesChildDepartmentMemberRequest() {
        // given: 제품개발팀의 하위 부서인 플랫폼파트 직원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 상위 부서 팀장(개발팀장)이 승인
        service.approve(request.getId(), devLead.getId());

        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 결재자는 직위가 아니라 부서장(팀장 줄)으로 정해진다: 부파트장 직위인 팀원의 신청도 그 부서 부서장이 결재한다.
    @Test
    @DisplayName("부서장이 아닌 부파트장의 신청도 그 부서 팀장이 승인한다")
    void departmentLeadApprovesDeputyPartLeadRequest() {
        // given: 플랫폼파트 부파트장(부서장 아님)의 결재 대기
        LeaveRequest request = pendingRequest(deputyPartLead);

        // when: 플랫폼파트 부서장(파트장)이 승인
        service.approve(request.getId(), partLead.getId());

        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 하위 팀장은 본인 신청을 자가 승인할 수 없다(1ab353e). 상위 부서 팀장이나 인사관리자가 결재한다.
    @Test
    @DisplayName("팀장 신청은 본인이 승인할 수 없고 상위 부서 팀장이나 인사관리자가 승인한다")
    void leadCannotApproveOwnRequestButParentLeadOrHrCan() {
        // given: 파트장 본인의 결재 대기 두 건
        LeaveRequest upperLeadTarget = pendingRequest(partLead);
        LeaveRequest hrTarget = pendingRequest(partLead);

        // when & then: 파트장이 본인 신청을 승인하려 하면 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(upperLeadTarget.getId(), partLead.getId()));
        // when: 개발팀장과 인사관리자가 한 건씩 승인
        service.approve(upperLeadTarget.getId(), devLead.getId());
        service.approve(hrTarget.getId(), hrAdmin.getId());

        // then: 두 건 모두 승인
        assertThat(upperLeadTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(hrTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 결재 요청은 위로 올라가며 처음 만나는 부서장에게만 간다: 하위 팀장의 신청 → 개발팀장(인사관리자·본인 아님).
    @Test
    @DisplayName("팀장이 신청하면 상위 부서 팀장에게 결재 요청이 간다")
    void leadRequestGoesToParentDepartmentLead() {
        // when: 파트장이 05-04 연차를 신청
        service.create(partLead.getId(), createForm());

        // then: 결재 요청 알림은 개발팀장(2)에게만, 인사관리자(11)와 본인(7)에게는 가지 않는다
        verify(notificationService).notify(eq(2L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
        verify(notificationService, never()).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
        verify(notificationService, never()).notify(eq(7L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
    }

    // 결재 경로는 바로 위 부서장이 비어 있으면 건너뛰고 그 위 부서장으로 올라가야 한다.
    @Test
    @DisplayName("바로 위 부서에 부서장이 없으면 그 위 부서장이 결재한다")
    void nextAncestorLeadApprovesWhenParentHasNoLead() {
        // given: 플랫폼파트 부서장을 비움
        platformPart.assignLead(null);

        // when & then: 파트원의 결재자는 개발팀장으로 안내된다
        assertThat(service.approvalRoute(partMember.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, devLead.getName()));
        // when: 파트원이 신청
        service.create(partMember.getId(), createForm());
        // then: 결재 요청 알림이 개발팀장에게 간다
        verify(notificationService).notify(eq(2L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
    }

    // 한 사람이 두 부서장을 겸할 때 결재가 자기 자신에게 돌아오지 않고 그 위 부서장으로 가야 한다.
    @Test
    @DisplayName("상위 부서장을 겸하는 팀장의 신청은 그 위 부서장에게 간다")
    void requestOfLeadAlsoLeadingParentGoesToNextAncestorLead() {
        // given: 본사 부서장은 대표, 파트장이 플랫폼파트·제품개발팀 부서장을 겸임
        Employee ceo = employee(30L, headOffice, Role.EMPLOYEE, Role.TEAM_LEAD);
        headOffice.assignLead(ceo);
        productTeam.assignLead(partLead); // 파트장이 플랫폼파트·제품개발팀 부서장 겸임

        // when & then: 파트장 신청의 결재자는 본사 대표
        assertThat(service.approvalRoute(partLead.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, ceo.getName()));
    }

    // 최상위 부서(부모 없는 부서) 팀장만 자가 승인할 수 있고(L8), 그 사실을 감사 로그(self_approve)에 따로 남긴다.
    @Test
    @DisplayName("최상위 부서 팀장은 본인 신청을 자가 승인하고 감사 로그에 남는다")
    void topLeadSelfApprovesOwnRequestAndIsAudited() {
        // given: 제품개발팀을 최상위 부서로 두고, 그 팀장(개발팀장) 본인의 결재 대기
        makeTopDepartment(productTeam);
        LeaveRequest request = pendingRequest(devLead);

        // when: 본인이 승인
        service.approve(request.getId(), devLead.getId());

        // then: 승인되고 처리자는 본인, 감사 로그에 "자가 승인"
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(devLead);
        verify(auditService).record(eq("self_approve"), eq("leave-requests"), eq(String.valueOf(request.getId())),
                contains("자가 승인"), eq(true));
    }

    // 최상위 팀장은 자가 승인 대상이라 결재함에 본인 신청도 보여야 한다(하위 팀장은 반대, 아래 테스트).
    @Test
    @DisplayName("최상위 부서 팀장의 결재함에는 본인 신청도 보인다")
    void topLeadInboxShowsOwnRequest() {
        // given: 제품개발팀이 최상위 부서, 개발팀장 본인과 개발팀원의 결재 대기, 결재함 범위는 제품개발팀·플랫폼파트 직원
        makeTopDepartment(productTeam);
        LeaveRequest selfRequest = pendingRequest(devLead);
        LeaveRequest memberRequest = pendingRequest(devMember);
        when(employeeService.employeeIdsInDepartments(Set.of(2L, 3L))).thenReturn(Set.of(2L, 6L, 7L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(selfRequest, memberRequest));

        // when: 개발팀장의 결재함 조회
        List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(devLead.getId());

        // then: 두 건 모두 보이고(늦게 들어온 팀원 건이 위), 본인 건에는 본인 신청 표시, 결재 경로는 SELF
        assertThat(inbox).extracting(LeaveRequestDtos.Response::id).containsExactly(memberRequest.getId(), selfRequest.getId());
        assertThat(inbox).extracting(LeaveRequestDtos.Response::ownRequest).containsExactly(false, true);
        assertThat(service.approvalRoute(devLead.getId()).approverKind()).isEqualTo(ApproverKind.SELF);
    }

    // 결재함 정렬(b65c13a): 결재가 들어온 때 최신순. 취소 요청은 처음 신청한 때가 아니라 취소를 요청한 때로 본다.
    @Test
    @DisplayName("결재함은 결재가 들어온 때 최신순이고 취소 요청은 취소를 요청한 때로 본다")
    void inboxIsNewestFirstAndCancelRequestsUseCancelRequestTime() {
        // given: 먼저 신청(아침), 나중 신청(아침+1시간), 열흘 전에 신청했다가 아침+30분에 취소를 요청한 건
        Instant morningTime = Instant.parse("2026-10-13T00:00:00Z");
        LeaveRequest earlierApplication = pendingRequest(partMember);
        ReflectionTestUtils.setField(earlierApplication, "createdAt", morningTime);
        LeaveRequest laterApplication = pendingRequest(devMember);
        ReflectionTestUtils.setField(laterApplication, "createdAt", morningTime.plusSeconds(3600));
        LeaveRequest cancelRequested = pendingRequest(devLead);
        cancelRequested.approve(hrAdmin, morningTime);
        cancelRequested.requestCancel("변경");
        ReflectionTestUtils.setField(cancelRequested, "createdAt", morningTime.minusSeconds(86400 * 10));
        ReflectionTestUtils.setField(cancelRequested, "updatedAt", morningTime.plusSeconds(1800));
        when(employeeService.allEmployeeIds()).thenReturn(List.of(2L, 6L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(earlierApplication, cancelRequested, laterApplication));

        // when: 인사관리자의 결재함 조회
        List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(hrAdmin.getId());

        // then: 나중 신청 → 취소 요청 → 먼저 신청 순, 취소 요청 건이 들어온 때는 취소 요청 시각
        assertThat(inbox).extracting(LeaveRequestDtos.Response::id)
                .containsExactly(laterApplication.getId(), cancelRequested.getId(), earlierApplication.getId());
        assertThat(inbox.get(1).requestedAt()).isEqualTo(morningTime.plusSeconds(1800));
    }

    // 하위 팀장은 본인 신청을 결재할 수 없으므로 결재함에도 본인 신청이 보이면 안 된다.
    @Test
    @DisplayName("하위 팀장의 결재함에는 본인 신청이 보이지 않는다")
    void subLeadInboxHidesOwnRequest() {
        // given: 파트장 본인과 파트원의 결재 대기
        LeaveRequest selfRequest = pendingRequest(partLead);
        LeaveRequest memberRequest = pendingRequest(partMember);
        when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(7L, 13L, 20L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(selfRequest, memberRequest));

        // when & then: 파트장 결재함에는 파트원 건만 보인다
        assertThat(service.pendingForApprover(partLead.getId())).extracting(LeaveRequestDtos.Response::id)
                .containsExactly(memberRequest.getId());
    }

    // 인사관리자는 본인 신청도 결재할 수 있고, 자가 승인으로 감사 로그에 남는다.
    @Test
    @DisplayName("인사관리자는 본인 신청을 승인할 수 있다")
    void hrAdminCanApproveOwnRequest() {
        // given: 인사관리자 본인의 결재 대기
        LeaveRequest request = pendingRequest(hrAdmin);

        // when: 본인이 승인
        service.approve(request.getId(), hrAdmin.getId());

        // then: 승인되고 감사 로그 self_approve
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService).record(eq("self_approve"), anyString(), anyString(), anyString(), eq(true));
    }

    // 인사관리자 결재함은 전 직원 대상이며 결재 대기와 취소 요청을 함께 보여 준다.
    @Test
    @DisplayName("인사관리자 결재함에는 전 직원의 대기와 취소 요청이 보인다")
    void hrInboxShowsEveryonesPendingAndCancelRequests() {
        // given: 파트원의 결재 대기와 개발팀장의 취소 요청
        LeaveRequest pending = pendingRequest(partMember);
        LeaveRequest cancelRequested = pendingRequest(devLead);
        cancelRequested.approve(hrAdmin, TestClock.CLOCK.instant());
        cancelRequested.requestCancel("변경");
        when(employeeService.allEmployeeIds()).thenReturn(List.of(2L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(pending, cancelRequested));

        // when & then: 인사관리자 결재함에 두 건 모두 보인다
        assertThat(service.pendingForApprover(hrAdmin.getId())).extracting(LeaveRequestDtos.Response::id)
                .containsExactlyInAnyOrder(pending.getId(), cancelRequested.getId());
    }

    // 위로 끝까지 부서장이 없으면 결재는 인사관리자에게 가고, 관계없는 팀장은 결재할 수 없다.
    @Test
    @DisplayName("팀장이 없는 부서 직원의 신청은 인사관리자에게 가고 인사관리자만 승인한다")
    void leaderlessDepartmentRequestGoesToHrAndOnlyHrApproves() {
        // when & then: 총무팀원(총무팀·본사 모두 부서장 없음)의 결재 경로는 인사관리자
        assertThat(service.approvalRoute(generalAffairsMember.getId()).approverKind()).isEqualTo(ApproverKind.HR);
        // when: 총무팀원이 신청
        service.create(generalAffairsMember.getId(), createForm());
        // then: 결재 요청 알림이 인사관리자에게 간다
        verify(notificationService).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());

        // given: 총무팀원의 결재 대기
        LeaveRequest request = pendingRequest(generalAffairsMember);
        // when & then: 개발팀장은 결재 권한 없음
        assertNoApprovalPermission(() -> service.approve(request.getId(), devLead.getId()));
        // when: 인사관리자가 승인
        service.approve(request.getId(), hrAdmin.getId());
        // then: 승인된다
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // SYSTEM_ADMIN(관리 전용 계정)은 결재에서 인사관리자와 같다: 모든 결재가 보이고 승인·반려할 수 있다.
    @Test
    @DisplayName("시스템 관리자는 인사관리자와 같이 모든 신청을 결재한다")
    void systemAdminApprovesAllRequestsLikeHr() {
        // given: 파트원과 파트장의 결재 대기
        LeaveRequest memberItem = pendingRequest(partMember);
        LeaveRequest leadItem = pendingRequest(partLead);
        when(employeeService.allEmployeeIds()).thenReturn(List.of(7L, 13L));
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(memberItem, leadItem));

        // when & then: 시스템 관리자 결재함에 두 건 모두 보인다
        assertThat(service.pendingForApprover(systemAdmin.getId())).hasSize(2);
        // when: 팀원 건은 승인, 팀장 건은 반려
        service.approve(memberItem.getId(), systemAdmin.getId());
        service.reject(leadItem.getId(), systemAdmin.getId(), "사유");

        // then: 각각 승인·반려
        assertThat(memberItem.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(leadItem.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
    }

    // 이미 승인된 신청을 다른 결재자가 또 승인해 두 번 처리(차감)되지 않게 막는다.
    @Test
    @DisplayName("이미 처리된 신청은 다시 승인할 수 없다")
    void cannotApproveAlreadyProcessedRequest() {
        // given: 파트장이 이미 승인한 신청
        LeaveRequest request = pendingRequest(partMember);
        service.approve(request.getId(), partLead.getId());

        // when & then: 인사관리자가 다시 승인하면 "이미 처리된 신청"
        assertThatThrownBy(() -> service.approve(request.getId(), hrAdmin.getId()))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NOT_PENDING);
                    assertThat(ex.getMessage()).contains("이미 처리된 신청");
                });
    }

    // 담당 팀장은 팀원의 취소 요청도 결재한다(승인하면 취소, 반려하면 승인 상태로 복귀). 다른 팀 팀장은 못 한다.
    @Test
    @DisplayName("팀장은 팀원의 취소 요청을 승인하거나 반려한다")
    void leadApprovesOrRejectsMemberCancelRequest() {
        // given: 파트원의 30일·40일 뒤 승인 휴가 두 건이 각각 취소 요청 중
        LeaveRequest approveTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        approveTarget.requestCancel("일정 변경");
        LeaveRequest rejectTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(40));
        rejectTarget.requestCancel("일정 변경");

        // when: 파트장이 하나는 취소 승인, 하나는 취소 반려
        service.approveCancellation(approveTarget.getId(), partLead.getId());
        service.rejectCancellation(rejectTarget.getId(), partLead.getId(), "인력 부족");

        // then: 승인 건은 취소, 반려 건은 원래대로 승인 상태
        assertThat(approveTarget.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(rejectTarget.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        // when & then: 영업팀장은 파트원의 취소 요청을 승인할 권한이 없다
        assertNoApprovalPermission(() -> service.approveCancellation(pendingCancelRequest(partMember).getId(), salesLead.getId()));
    }

    // 시작 전 승인 휴가를 본인이 취소하면 결재 팀장에게 취소 요청이 가고, 다른 사람이 확정하면 그 팀장에게 결과 안내가 간다.
    @Test
    @DisplayName("승인된 휴가의 취소 요청은 결재 팀장에게 가고 확정되면 팀장에게 안내가 간다")
    void cancelRequestGoesToApproverLeadWhoIsNotifiedOnConfirm() {
        // given: 파트원의 30일 뒤 승인 휴가(플랫폼파트 취소 자동 승인은 꺼짐)
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when: 파트원이 취소
        service.cancel(request.getId(), partMember.getId(), "일정 변경");
        // then: 파트장에게 취소 요청 알림
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(), anyString());

        // when: 인사관리자가 취소 요청을 승인
        service.approveCancellation(request.getId(), hrAdmin.getId());
        // then: 취소되고 파트장에게 취소 안내
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 담당 팀장이 직접 처리했으면 그 팀장에게 "팀원 휴가 취소" 안내를 또 보내지 않는다.
    @Test
    @DisplayName("담당 팀장이 직접 취소 요청을 승인하면 자기에게 팀원 취소 안내를 보내지 않는다")
    void leadApprovingCancelDoesNotNotifyThemselves() {
        // given: 파트원의 승인 휴가가 취소 요청 중
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        request.requestCancel("일정 변경");

        // when: 파트장이 취소 요청을 승인
        service.approveCancellation(request.getId(), partLead.getId());

        // then: 취소, 파트원에게 취소 승인 알림, 파트장 본인에게 취소 안내는 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(13L), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(), anyString());
        verify(notificationService, never())
                .notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
    }

    // 결재 대기 중 본인 철회는 바로 취소되고, 결재하려던 팀장에게 철회 알림이 간다.
    @Test
    @DisplayName("결재 대기 중 본인이 취소하면 결재 팀장에게 알린다")
    void notifiesApproverLeadWhenOwnerCancelsPendingRequest() {
        // given: 파트원의 결재 대기
        LeaveRequest request = pendingRequest(partMember);

        // when: 파트원이 사유 없이 철회
        service.cancel(request.getId(), partMember.getId(), null);

        // then: 취소되고 파트장에게 철회(LEAVE_WITHDRAWN) 알림
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        verify(notificationService).notify(eq(7L), eq("LEAVE_WITHDRAWN"), anyString(), anyString(), anyString());
    }

    // --- 강제 취소 ---

    // 강제 취소(7장): 인사관리자는 이미 시작한 휴가도 사유와 함께 취소하며, 차감분과 병가 소멸분까지 되돌린다.
    @Test
    @DisplayName("인사관리자는 이미 시작한 승인 휴가도 사유와 함께 강제 취소하고 잔액과 소멸분을 되돌린다")
    void hrForceCancelsStartedLeaveWithReasonAndRestoresBalanceAndForfeit() {
        // given: 파트원의 사흘 전 승인 휴가, 1일 사용 + 0.5일 소멸 기록
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(3));
        balance.addUsed(BigDecimal.ONE);
        balance.forfeit(new BigDecimal("0.5"));
        request.recordForfeit(new BigDecimal("0.5"));

        // when: 인사관리자가 "근태 정정" 사유로 취소
        service.cancel(request.getId(), hrAdmin.getId(), "근태 정정");

        // then: 취소, 사유 저장, 사용·소멸 모두 0으로 환원, 캘린더 삭제, 신청자·팀장 알림, 감사 로그 force_cancel
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.getCancelReason()).isEqualTo("근태 정정");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        assertThat(balance.getExpired()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(request.getId());
        verify(notificationService).notify(eq(13L), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(7L), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
        verify(auditService).record(eq("force_cancel"), eq("leave-requests"), anyString(), contains("근태 정정"), eq(true));
    }

    // 강제 취소는 사유가 꼭 있어야 한다(null·공백 모두 거부).
    @Test
    @DisplayName("강제 취소는 사유가 없으면 거부한다")
    void rejectsForceCancelWithoutReason() {
        // given: 파트원의 열흘 전 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(10));

        // when & then: 사유 없이(null, 공백) 강제 취소하면 입력 오류
        for (String reason : new String[] {null, " "}) {
            assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), reason))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        }
        // then: 승인 상태 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 인사관리자 본인 휴가를 내 휴가에서 취소하면 "본인" 규칙을 따른다(bc366c1): 이미 시작했으면 취소할 수 없다.
    // 강제 취소 창(force)에서 보낸 것만 강제 취소다(아래 테스트, 2026-10-27).
    @Test
    @DisplayName("인사관리자도 본인의 시작된 휴가는 사원처럼 취소할 수 없다")
    void hrCannotCancelOwnStartedLeaveLikeEmployee() {
        // given: 인사관리자 본인의 어제 시작한 승인 휴가
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).minusDays(1));

        // when & then: 본인 취소는 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), "출근함"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
        // then: 승인 그대로, 강제 취소 감사 로그 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
    }

    // 2026-10-21(5c1059e): 자가 승인할 수 있는 사람의 본인 취소는 취소 요청 없이 바로 확정(취소 자동 승인). 강제 취소로 처리되면 안 된다.
    @Test
    @DisplayName("인사관리자 본인의 승인 휴가 취소는 강제 취소가 아니라 본인 결재로 바로 확정된다")
    void hrOwnApprovedLeaveCancelIsSelfApprovedNotForceCancel() {
        // given: 인사관리자 본인의 30일 뒤 승인 휴가
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when: 본인이 취소
        service.cancel(request.getId(), hrAdmin.getId(), "일정 변경");

        // then: 바로 취소(자동 표시), 강제 취소 알림·감사 로그 없이 취소 자동 승인 감사 로그만
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.isAutoApproved()).isTrue();
        verify(notificationService, never())
                .notify(anyLong(), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(), anyString());
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
        verify(auditService).record(eq("auto_approve_cancel"), eq("leave-requests"), anyString(), anyString(),
                eq(true));
    }

    // 2026-10-27 사용자 요청: 인사관리자가 휴가 목록에서 자기 연차를 강제 취소하지 못했다. 강제 취소 창(force)이면
    // 다른 직원 휴가와 같이 시작 전후 상관없이 사유와 함께 강제 취소한다.
    @Test
    @DisplayName("인사관리자는 강제 취소 창에서 본인의 이미 시작한 휴가도 강제 취소한다")
    void hrForceCancelsOwnStartedLeaveFromForceCancelDialog() {
        // given: 인사관리자 본인의 어제 시작한 승인 휴가, 1일 사용
        LeaveRequest request = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).minusDays(1));
        balance.addUsed(BigDecimal.ONE);

        // when: 강제 취소 창에서 "근태 정정" 사유로 취소
        service.cancel(request.getId(), hrAdmin.getId(), "근태 정정", true);

        // then: 취소, 사유 저장, 사용 환원, 캘린더 삭제, 감사 로그 force_cancel
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.getCancelReason()).isEqualTo("근태 정정");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(request.getId());
        verify(auditService).record(eq("force_cancel"), eq("leave-requests"), anyString(), contains("근태 정정"), eq(true));
    }

    // 강제 취소 표시는 관리자에게만 뜻이 있다. 사원이 보내도 본인 규칙(시작한 휴가는 취소 불가) 그대로다.
    @Test
    @DisplayName("사원이 강제 취소 표시를 보내도 본인 규칙대로 시작한 휴가는 취소할 수 없다")
    void employeeForceFlagStillCannotCancelStartedLeave() {
        // given: 파트원 본인의 어제 시작한 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(1));

        // when & then: force 를 붙여 보내도 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), partMember.getId(), "출근함", true))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
        // then: 승인 그대로, 강제 취소 감사 로그 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService, never()).record(eq("force_cancel"), anyString(), anyString(), anyString(), anyBoolean());
    }

    // 이미 취소 요청 중인 본인 휴가를 다시 취소하면 상태 충돌로 알려 준다(중복 요청 방지).
    @Test
    @DisplayName("인사관리자 본인의 취소 요청을 다시 취소하면 이미 요청 상태라고 알린다")
    void hrCancellingOwnCancelRequestAgainReportsAlreadyRequested() {
        // given: 인사관리자 본인의 50일 뒤 휴가가 취소 요청 중(본인 결재 자동 처리 전에 남아 있던 건)
        LeaveRequest request = pendingCancelRequest(hrAdmin);

        // when & then: 다시 취소하면 CONFLICT
        assertThatThrownBy(() -> service.cancel(request.getId(), hrAdmin.getId(), null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
        // then: 취소 요청 상태 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
    }

    // 7장: 직원은 시작한 휴가(시작일이 오늘인 것 포함)를 취소할 수 없다.
    @Test
    @DisplayName("일반 직원은 시작된 휴가를 취소할 수 없다")
    void employeeCannotCancelStartedLeave() {
        // given: 파트원의 오늘 시작하는 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK));

        // when & then: 본인 취소는 이미 시작한 휴가라 거부
        assertThatThrownBy(() -> service.cancel(request.getId(), partMember.getId(), "변경"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_ALREADY_STARTED));
    }

    // 강제 취소는 인사관리자 권한이다. 팀장은 팀원의 승인 휴가를 직접 취소할 수 없다(취소 요청 결재만 한다).
    @Test
    @DisplayName("팀장은 다른 직원의 승인 휴가를 직접 취소할 수 없다")
    void leadCannotCancelOthersApprovedLeave() {
        // given: 파트원의 30일 뒤 승인 휴가
        LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when & then: 파트장이 취소하면 권한 없음
        assertThatThrownBy(() -> service.cancel(request.getId(), partLead.getId(), "변경"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        // then: 승인 그대로
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // --- 강제 등록 ---

    // 8장 강제 등록: 지난 날짜도 바로 승인 상태로 넣고 차감·캘린더·알림을 승인과 같게 처리한다.
    @Test
    @DisplayName("인사관리자는 지난 날짜의 휴가를 바로 승인 상태로 등록한다")
    void hrRegistersPastLeaveDirectlyAsApproved() {
        // when: 인사관리자가 파트원의 지난 화요일(2026-09-01) 연차를 등록
        LeaveRequestDtos.Response response = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: 승인 상태, 처리자는 인사관리자, 1일 차감, 캘린더 일정, 파트원에게 등록 알림·파트장에게 승인 안내
        LeaveRequest request = requests.get(response.id());
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(request.getApprover()).isSameAs(hrAdmin);
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        verify(calendarEventRepository).save(any());
        verify(notificationService).notify(eq(13L), eq("LEAVE_REGISTERED"), anyString(), anyString(), anyString());
        verify(notificationService).notify(eq(7L), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
    }

    // 강제 등록은 사용 통제(금지 기간·최소 사전 신청일)를 적용하지 않는다. 같은 조건의 직원 신청은 두 통제에 각각 막혀 대조가 된다.
    @Test
    @DisplayName("강제 등록은 블랙아웃과 사전 신청 기한을 적용하지 않는다")
    void forceRegisterIgnoresBlackoutAndAdvanceNotice() {
        // given: 모든 날이 금지 기간, 최소 사전 신청 14일(오늘 2026-10-21 기준 11-04 전은 기한 안)
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(true);
        when(policy.getMinAdvanceDays()).thenReturn(14);

        // when: 인사관리자가 지난 화요일을 강제 등록(금지 기간이자 기한 안이지만 예외 없이 통과해야 한다)
        LeaveRequestDtos.Response registered = service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));
        // then: 바로 승인 상태로 등록된다
        assertThat(registered.status()).isEqualTo(LeaveRequestStatus.APPROVED);

        // when & then: 같은 조건에서 직원 본인 신청은 금지 기간으로 막힌다
        assertThatThrownBy(() -> service.create(partMember.getId(), createForm()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_BLACKOUT));

        // given: 금지 기간을 없애 사전 신청 기한만 남김
        when(blackoutPeriodRepository.existsOverlap(any(), any())).thenReturn(false);
        LocalDate twoDaysLater = LocalDate.now(TestClock.CLOCK).plusDays(2); // 2026-10-23(금), 14일 기한 안
        // when & then: 직원 본인이 이틀 뒤를 신청하면 최소 사전 신청 기한으로 막힌다
        assertThatThrownBy(() -> service.create(partMember.getId(), new LeaveRequestDtos.Create(1L, twoDaysLater, twoDaysLater, "사유")))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_MIN_ADVANCE));
    }

    // 강제 등록도 근무일만 넣는다(주말·공휴일은 차감할 날이 없다).
    @Test
    @DisplayName("강제 등록도 주말이나 공휴일에는 할 수 없다")
    void forceRegisterRejectsWeekendOrHoliday() {
        // when & then: 토요일(2026-09-05) 등록은 기간 오류
        assertThatThrownBy(() -> service.register(hrAdmin.getId(), registerForm(partMember, PAST_SAT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD));
        // then: 저장하지 않는다
        verify(requestRepository, never()).save(any());
    }

    // 강제 등록은 인사관리자·시스템 관리자만 할 수 있다.
    @Test
    @DisplayName("팀장은 강제 등록을 할 수 없고 시스템 관리자는 할 수 있다")
    void leadCannotForceRegisterButSystemAdminCan() {
        // when & then: 파트장 등록은 권한 없음
        assertThatThrownBy(() -> service.register(partLead.getId(), registerForm(partMember, PAST_TUE)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));

        // when: 시스템 관리자가 등록
        LeaveRequestDtos.Response response = service.register(systemAdmin.getId(), registerForm(partMember, PAST_TUE));
        // then: 승인 상태로 등록된다
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
    }

    // 보안 점검 2026-10-28 L7: 인사관리자가 본인 휴가를 강제 등록하면 금지 기간·사전 신청·연속 한도를 건너뛴다.
    // 막지는 않되(사용자 결정) 포상 본인 지급(self_grant)처럼 이벤트 로그에 본인 등록을 따로 남겨 나중에 찾을 수 있게 한다.
    @Test
    @DisplayName("인사관리자가 본인 휴가를 강제 등록하면 본인 등록으로 이벤트 로그에 남는다")
    void hrForceRegisteringOwnLeaveIsLoggedAsSelfRegistration() {
        // when: 인사관리자가 자기 지난 화요일 연차를 강제 등록
        LeaveRequestDtos.Response response = service.register(hrAdmin.getId(), registerForm(hrAdmin, PAST_TUE));

        // then: 등록은 지금처럼 승인 상태로 되고, 이벤트 로그에 "self_register"(본인 휴가 강제 등록)가 남는다
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        verify(auditService).record(eq("self_register"), eq("leave-requests"), eq(String.valueOf(response.id())),
                contains("본인 휴가 강제 등록"), eq(true));
    }

    // L7 의 반대쪽: 다른 직원을 등록하는 평소의 강제 등록에는 본인 표시를 남기지 않는다(엉뚱한 기록이 섞이지 않게).
    @Test
    @DisplayName("다른 직원의 휴가를 강제 등록하면 본인 등록 기록은 남지 않는다")
    void forceRegisteringOthersLeaveIsNotLoggedAsSelfRegistration() {
        // when: 인사관리자가 파트원의 지난 화요일 연차를 강제 등록
        service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

        // then: self_register 기록이 없다
        verify(auditService, never()).record(eq("self_register"), anyString(), anyString(), anyString(),
                anyBoolean());
    }

    // --- 관리 전용 계정·경고·조회 ---

    // 관리 전용 계정(admin)도 새 기능 테스트용으로 휴가를 신청하고 등록 대상이 될 수 있다(d0fb939).
    @Test
    @DisplayName("관리 전용 계정도 테스트용으로 휴가를 신청하고 등록 대상이 될 수 있다")
    void adminAccountCanApplyAndBeForceRegisteredForTesting() {
        // when: admin 본인 신청, 인사관리자가 admin 의 지난 화요일 휴가를 등록
        LeaveRequestDtos.Response requested = service.create(systemAdmin.getId(), createForm());
        LeaveRequestDtos.Response registered = service.register(hrAdmin.getId(), registerForm(systemAdmin, PAST_TUE));

        // then: 관리 전용 계정도 자가 승인할 수 있어 본인 신청은 바로 자동 승인된다(2026-10-21)
        assertThat(requested.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(registered.status()).isEqualTo(LeaveRequestStatus.APPROVED);
        // then: 앞날 근무일(2027-05-11 화) 미리보기도 막히지 않는다(관리 전용 계정이라는 불가 사유가 없다)
        LocalDate nextTuesday = TUE.plusWeeks(1);
        LeaveRequestDtos.Eligibility preview = service.eligibility(systemAdmin.getId(), 1L, nextTuesday, nextTuesday, null, null);
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.reason()).isNull();
    }

    // 결재할 사람이 아무도 없어도 신청은 잃지 않게 저장하고, 신청자에게 경고와 알림으로 알려 준다.
    @Test
    @DisplayName("결재할 사람이 아무도 없으면 신청은 저장되고 경고한다")
    void savesRequestWithWarningWhenNoApproverExists() {
        // given: 재직 중인 인사관리자·시스템 관리자가 없음(총무팀·본사도 부서장 없음)
        when(employeeService.activeAdminIds()).thenReturn(List.of());

        // when: 총무팀원이 신청
        LeaveRequestDtos.Response response = service.create(generalAffairsMember.getId(), createForm());

        // then: 결재 대기로 저장, 경고 문구, 신청자에게 LEAVE_NO_HR_APPROVER 알림
        assertThat(response.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(response.requestWarning()).contains("결재할 팀장이나 인사관리자가 없습니다");
        verify(notificationService).notify(eq(14L), eq("LEAVE_NO_HR_APPROVER"), anyString(), anyString(), anyString());
    }

    // 관리 전용 계정이 부서장으로 지정돼 있어도 결재 경로에서는 건너뛴다(사람이 결재하는 계정이 아니므로).
    @Test
    @DisplayName("관리 전용 계정이 부서장이어도 결재 팀장으로 보지 않는다")
    void adminAccountIsNotApproverEvenAsDepartmentLead() {
        // given: 플랫폼파트 부서장을 admin 으로 지정
        platformPart.assignLead(systemAdmin);

        // when & then: 파트원의 결재자는 그 위 개발팀장
        assertThat(service.approvalRoute(partMember.getId()))
                .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, devLead.getName()));
    }

    // 다른 직원의 연차 정보 조회 권한: 인사관리자·시스템 관리자와 상위 팀장은 되고, 관계없는 팀장은 안 된다.
    @Test
    @DisplayName("인사관리자 시스템 관리자 상위 팀장은 다른 직원의 연차 정보를 조회할 수 있다")
    void hrSystemAdminAndParentLeadCanViewOthersLeaveInfo() {
        // when & then: 인사관리자(경영지원팀) → 관계없는 부서의 파트원, 시스템 관리자 → 개발팀장,
        //              개발팀장 → 하위 파트장 조회는 통과, 영업팀장 → 파트원은 거부
        assertThatCode(() -> service.assertCanViewEmployeeData(hrAdmin.getId(), partMember.getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.assertCanViewEmployeeData(systemAdmin.getId(), devLead.getId()))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.assertCanViewEmployeeData(devLead.getId(), partLead.getId()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> service.assertCanViewEmployeeData(salesLead.getId(), partMember.getId()))
                .isInstanceOf(BusinessException.class);
    }

    // --- 휴가 목록 ---

    // 휴가 목록은 신청한 때 최신순(b65c13a)이고, 검색어가 없으면 부서 이름 검색용 부서 전체 조회를 하지 않는다.
    @Test
    @DisplayName("휴가 목록은 신청한 때 최신순으로 찾고 검색어가 없으면 부서를 읽지 않는다")
    void leaveListIsNewestFirstAndSkipsDepartmentsWithoutKeyword() {
        // given: 조회 결과는 빈 페이지
        when(requestRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        // when: 인사관리자가 검색어 없이 승인 상태로 목록 조회
        service.search(hrAdmin.getId(), null, Set.of(LeaveRequestStatus.APPROVED), null, null, List.of(), 0, 20);

        // then: createdAt 내림차순 → id 내림차순으로 찾고, 부서 전체 조회는 없다
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(requestRepository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort())
                .containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        verify(departmentRepository, never()).findAll();
    }


    // --- 결재 메일 ---

    // 결재 메일: 단계마다 누가 받는지(받는 사람·참조), 한 대화로 묶이는지, 처리자가 어떻게 보이는지(34ed854, fdb36e8, 1fe7892).
    @Nested
    @DisplayName("결재 메일")
    class ApprovalMail {

        private static final String PART_MEMBER_EMAIL = "e13@company.com";
        private static final String PART_LEAD_EMAIL = "e7@company.com";

        // 신청하면 신청자(접수)와 결재 팀장(결재 요청)에게 메일이 따로 가고, 같은 제목이라 한 대화로 묶인다.
        @Test
        @DisplayName("신청하면 신청자에게 접수 메일 결재 팀장에게 결재 요청 메일이 간다")
        void applyingMailsReceiptToApplicantAndRequestToApproverLead() {
            // when: 파트원이 신청
            service.create(partMember.getId(), createForm());

            // then: 파트원·파트장에게 한 통씩, 같은 제목, 신청자 메일은 "결재 대기" 상태, 팀장 메일은 결재자용 Message-ID
            List<LeaveMail> mails = sentMails();
            assertThat(mails).extracting(LeaveMail::to)
                    .containsExactlyInAnyOrder(List.of(PART_MEMBER_EMAIL), List.of(PART_LEAD_EMAIL));
            assertThat(mailTo(mails, PART_MEMBER_EMAIL).subject()).startsWith("[연차관리] 휴가 - 직원13 연차");
            assertThat(mailTo(mails, PART_MEMBER_EMAIL).text()).contains("처리 상태: 결재 대기").doesNotContain("결재: ");
            assertThat(mailTo(mails, PART_LEAD_EMAIL).subject()).isEqualTo(mailTo(mails, PART_MEMBER_EMAIL).subject());
            assertThat(mailTo(mails, PART_LEAD_EMAIL).messageId()).endsWith(".approver@company.com>");
        }

        // 메일은 받는 사람마다 따로 보내므로 표의 "수신자" 칸에 받는 사람 자신의 이름이 들어가야 한다.
        @Test
        @DisplayName("메일은 받는 사람마다 따로 가고 표의 수신자에 자기 이름이 들어간다")
        void mailsEachRecipientSeparatelyWithOwnNameInTable() {
            // when: 파트원이 신청
            service.create(partMember.getId(), createForm());

            // then: 신청자 메일 수신자는 직원13, 팀장 메일 수신자는 직원7, 팀장 메일 제목은 "휴가 결재 요청"
            List<LeaveMail> mails = sentMails();
            assertThat(mailTo(mails, PART_MEMBER_EMAIL).text()).contains("수신자: 직원13\n");
            assertThat(mailTo(mails, PART_LEAD_EMAIL).text()).contains("수신자: 직원7\n");
            assertThat(mailTo(mails, PART_LEAD_EMAIL).html()).contains(">휴가 결재 요청</h1>").contains(">직원7</td>");
        }

        // 담당 팀장이 직접 승인하면 팀장은 이미 아니까 신청자에게만 답장 메일을 보내고 팀장 안내 알림도 없다.
        @Test
        @DisplayName("담당 팀장이 승인하면 신청자에게만 답장 메일이 간다")
        void leadApprovalMailsOnlyApplicant() {
            // given: 파트원의 결재 대기
            LeaveRequest request = pendingRequest(partMember);

            // when: 파트장이 승인
            service.approve(request.getId(), partLead.getId());

            // then: 신청자에게만 한 통(참조 없음, 접수 메일에 대한 답장 "RE:"), 파트장 승인 안내 알림은 없다
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).isEmpty();
                assertThat(m.subject()).startsWith("RE: [연차관리] 휴가 - 직원13");
                assertThat(m.inReplyTo()).isEqualTo("<leave-" + request.getId() + "-0.applicant@company.com>");
                assertThat(m.text()).contains("직원13님의 휴가가 승인되었습니다").contains("처리자: 직원7 (팀장)");
            });
            verify(notificationService, never())
                    .notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
        }

        // 담당 팀장이 아닌 사람이 처리하면 신청자에게 한 통 보내며 담당 팀장을 참조(CC)로 건다(fdb36e8).
        @Test
        @DisplayName("인사관리자가 승인하면 신청자에게 한 통을 보내며 담당 팀장을 참조로 건다")
        void hrApprovalMailsApplicantOnceWithLeadCc() {
            // given: 파트원의 결재 대기
            LeaveRequest request = pendingRequest(partMember);

            // when: 인사관리자가 승인
            service.approve(request.getId(), hrAdmin.getId());

            // then: 신청자에게 한 통(참조 파트장), 접수·결재 요청 메일과 같은 대화, 처리자 "직원11 (인사관리자)"
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
                assertThat(m.inReplyTo()).isEqualTo("<leave-" + request.getId() + "-0.applicant@company.com>");
                assertThat(m.references()).containsExactly(
                        "<leave-" + request.getId() + "-0.applicant@company.com>",
                        "<leave-" + request.getId() + "-0.approver@company.com>");
                assertThat(m.text()).contains("직원13님의 휴가가 승인되었습니다")
                        .contains("수신자: 직원13").doesNotContain("참조:")
                        .contains("처리자: 직원11 (인사관리자)")
                        .contains("내 휴가 확인하기:").contains("캘린더 보기:");
            });
            // 앱 알림은 지금처럼 신청자·팀장에게 따로
            verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_APPROVED"), anyString(), anyString(), anyString());
            verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
        }

        // 상위 부서 팀장도 담당 팀장이 아니므로 담당 팀장(파트장)을 참조로 건다.
        @Test
        @DisplayName("상위 부서 팀장이 승인해도 담당 팀장을 참조로 건다")
        void parentLeadApprovalAlsoCcsOwnLead() {
            // given: 파트원의 결재 대기
            LeaveRequest request = pendingRequest(partMember);

            // when: 상위 부서 팀장(개발팀장)이 승인
            service.approve(request.getId(), devLead.getId());

            // then: 신청자에게 보내며 파트장 참조, 처리자 "직원2 (팀장)"
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
                assertThat(m.text()).contains("처리자: 직원2 (팀장)");
            });
        }

        // 담당 팀장 이메일이 없으면 참조를 빼고 신청자에게만 보내되, 앱 알림은 그대로 보낸다.
        @Test
        @DisplayName("담당 팀장에게 이메일이 없으면 신청자에게만 보내고 앱 알림은 간다")
        void leadWithoutEmailGetsInAppNoticeAndOnlyApplicantIsMailed() {
            // given: 파트장 이메일 없음, 파트원의 결재 대기
            ReflectionTestUtils.setField(partLead, "email", null);
            LeaveRequest request = pendingRequest(partMember);

            // when: 인사관리자가 승인
            service.approve(request.getId(), hrAdmin.getId());

            // then: 신청자에게만(참조 없음, 팀장용 "캘린더 보기" 링크도 없음), 파트장 앱 알림은 간다
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).isEmpty();
                assertThat(m.text()).doesNotContain("참조:").doesNotContain("캘린더 보기:");
            });
            verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(), anyString());
        }

        // 자가 승인도 신청자에게는 일반 승인과 같게 안내한다("자가 승인"이라는 말을 메일에 쓰지 않는다).
        @Test
        @DisplayName("자가 승인 메일도 승인되었다고 안내하고 처리자 줄에 본인이 남는다")
        void selfApprovalMailSaysApprovedWithSelfAsProcessor() {
            // given: 최상위 부서(제품개발팀) 팀장 본인의 결재 대기
            makeTopDepartment(productTeam);
            LeaveRequest request = pendingRequest(devLead);

            // when: 본인이 승인
            service.approve(request.getId(), devLead.getId());

            // then: 승인 안내, 처리자는 본인 "직원2 (팀장)", "자가 승인" 문구 없음
            assertThat(sentMails()).singleElement()
                    .satisfies(m -> assertThat(m.text()).contains("직원2님의 휴가가 승인되었습니다")
                            .contains("처리자: 직원2 (팀장)").doesNotContain("자가 승인"));
        }

        // 반려 메일에는 반려한 사람과 반려 사유가 들어가야 한다.
        @Test
        @DisplayName("반려하면 신청자에게 반려 사유와 함께 메일이 간다")
        void rejectionMailsApplicantWithReason() {
            // given: 파트원의 결재 대기
            LeaveRequest request = pendingRequest(partMember);

            // when: 파트장이 "프로젝트 마감"으로 반려
            service.reject(request.getId(), partLead.getId(), "프로젝트 마감");

            // then: 신청자에게 반려자와 사유가 담긴 메일 한 통
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.text()).contains("직원7님이 휴가 신청을 반려했습니다").contains("반려 사유: 프로젝트 마감");
            });
        }

        // 강제 취소(601ae68)는 "강제로 취소되었습니다"와 사유를 알리고 담당 팀장을 참조로 건다.
        @Test
        @DisplayName("강제 취소하면 신청자에게 사유와 함께 보내며 담당 팀장을 참조로 건다")
        void forceCancelMailsApplicantWithReasonAndLeadCc() {
            // given: 파트원의 이틀 전 시작한 승인 휴가
            LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(2));

            // when: 인사관리자가 "근태 정정"으로 강제 취소
            service.cancel(request.getId(), hrAdmin.getId(), "근태 정정");

            // then: 신청자에게 한 통(참조 파트장), 강제 취소 문구·사유·문의 안내, 파트장 앱 알림
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
                assertThat(m.text()).contains("직원13님의 휴가가 직원11님에 의해 강제로 취소되었습니다.")
                        .contains("취소 사유: 근태 정정").contains("문제가 있을 시 담당자에게 문의하세요.");
            });
            verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
        }

        // 강제 등록 메일(821ab4e, d27ed71): 대상자에게 등록을 알리고 담당 팀장은 참조, 표에는 참조 줄 없이 "대상자" 칸.
        // 지난 날짜라 등록 전용 문구다(2026-10-23 사용자 답변, 오늘 이후 등록 문구는 LeaveMailTemplatesTest).
        @Test
        @DisplayName("강제 등록하면 신청자에게 등록 메일을 보내며 담당 팀장을 참조로 건다")
        void forceRegisterMailsApplicantWithLeadCc() {
            // when: 인사관리자가 파트원의 지난 화요일 휴가를 등록
            service.register(hrAdmin.getId(), registerForm(partMember, PAST_TUE));

            // then: 신청자에게 한 통(참조 파트장), 대화의 첫 메일(신청자 Message-ID), 지난 날짜 등록 문구와 대상자 표시
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
                assertThat(m.messageId()).endsWith(".applicant@company.com>");
                assertThat(m.text()).contains("직원11님이 직원13님의 지난 날짜 휴가를 등록했습니다")
                        .contains("수신자: 직원13").doesNotContain("참조:").contains("대상자: 직원13");
            });
        }

        // 시스템 관리자가 처리하면 처리자 자격을 "시스템 관리자"로 쓰고, 관리 전용 계정 자신에게는 메일을 보내지 않는다.
        @Test
        @DisplayName("시스템 관리자가 승인하면 시스템 관리자로 안내하고 관리 전용 계정에는 메일을 보내지 않는다")
        void systemAdminApprovalSaysSystemAdminAndSkipsAdminAccountMail() {
            // given: 총무팀원의 결재 대기(담당 팀장이 없어 참조도 없음)
            LeaveRequest request = pendingRequest(generalAffairsMember);

            // when: 시스템 관리자가 승인
            service.approve(request.getId(), systemAdmin.getId());

            // then: 총무팀원에게만 한 통, 처리자 "직원1 (시스템 관리자)"
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly("e14@company.com");
                assertThat(m.text()).contains("직원14님의 휴가가 승인되었습니다").contains("처리자: 직원1 (시스템 관리자)");
            });
        }

        // 1fe7892: 승인·반려·강제 취소 결과 메일마다 처리자가 "이름 (자격)"으로 맞게 들어간다(부서는 일부러 쓰지 않는다).
        @Test
        @DisplayName("승인 반려 강제 취소 메일에는 처리자의 이름과 자격이 들어간다")
        void approveRejectForceCancelMailsShowProcessorNameAndRole() {
            // when: 파트원 휴가 세 건을 파트장 승인, 인사관리자 반려, 인사관리자 강제 취소
            service.approve(pendingRequest(partMember).getId(), partLead.getId());
            service.reject(pendingRequest(partMember).getId(), hrAdmin.getId(), "마감");
            service.cancel(approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(2)).getId(), hrAdmin.getId(), "근태 정정");

            // then: 신청자 메일 세 통의 처리자가 차례로 직원7(팀장), 직원11(인사관리자), 직원11(인사관리자)
            assertThat(sentMails()).filteredOn(m -> m.to().contains(PART_MEMBER_EMAIL)).extracting(LeaveMail::text)
                    .satisfiesExactly(
                            approved -> assertThat(approved).contains("처리자: 직원7 (팀장)"),
                            rejected -> assertThat(rejected).contains("처리자: 직원11 (인사관리자)"),
                            forced -> assertThat(forced).contains("처리자: 직원11 (인사관리자)"));
        }

        // 취소 요청을 승인하거나 반려한 메일에도 처리자가 들어간다.
        @Test
        @DisplayName("취소 요청을 승인하거나 반려하면 처리자가 메일에 들어간다")
        void cancelRequestDecisionMailShowsProcessor() {
            // given: 파트원의 승인 휴가 두 건이 각각 취소 요청 중
            LeaveRequest approveTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
            approveTarget.requestCancel("일정 변경");
            LeaveRequest rejectTarget = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(40));
            rejectTarget.requestCancel("일정 변경");

            // when: 파트장은 취소 승인, 인사관리자는 취소 반려
            service.approveCancellation(approveTarget.getId(), partLead.getId());
            service.rejectCancellation(rejectTarget.getId(), hrAdmin.getId(), "인력 부족");

            // then: 취소 완료 안내(처리자 파트장)와 취소 반려 안내(처리자 인사관리자)
            assertThat(sentMails()).extracting(LeaveMail::text).satisfiesExactly(
                    approved -> assertThat(approved)
                            .contains("직원13님의 휴가 취소 요청이 승인되어 휴가가 취소되었습니다")
                            .contains("처리자: 직원7 (팀장)"),
                    rejected -> assertThat(rejected)
                            .contains("직원11님이 휴가 취소 요청을 반려했습니다")
                            .contains("처리자: 직원11 (인사관리자)"));
        }

        // 취소 요청을 담당 팀장이 아닌 인사관리자가 승인하면 신청자에게 보내며 담당 팀장을 참조로 건다.
        @Test
        @DisplayName("인사관리자가 취소 요청을 승인하면 신청자에게 보내며 담당 팀장을 참조로 건다")
        void hrCancelApprovalMailsApplicantWithLeadCc() {
            // given: 파트원의 승인 휴가가 취소 요청 중
            LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
            request.requestCancel("일정 변경");

            // when: 인사관리자가 취소 요청을 승인
            service.approveCancellation(request.getId(), hrAdmin.getId());

            // then: 신청자에게 한 통(참조 파트장), 신청자·파트장 앱 알림
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).containsExactly(PART_LEAD_EMAIL);
                assertThat(m.text()).contains("처리자: 직원11 (인사관리자)");
            });
            verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(), anyString());
            verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(), anyString(), anyString());
        }

        // 담당 팀장이 직접 취소 요청을 승인하면 참조 없이 신청자에게만 간다.
        @Test
        @DisplayName("담당 팀장이 취소 요청을 승인하면 신청자에게만 간다")
        void leadCancelApprovalMailsOnlyApplicant() {
            // given: 파트원의 승인 휴가가 취소 요청 중
            LeaveRequest request = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
            request.requestCancel("일정 변경");

            // when: 파트장이 취소 요청을 승인
            service.approveCancellation(request.getId(), partLead.getId());

            // then: 신청자에게만 한 통, 참조 없음
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly(PART_MEMBER_EMAIL);
                assertThat(m.cc()).isEmpty();
            });
        }

        // 결재 대기 철회는 신청자 본인이 처리자다. 결재 팀장에게 철회 안내 메일이 간다.
        @Test
        @DisplayName("신청자가 대기 중인 신청을 철회하면 처리자는 신청자 본인이다")
        void applicantWithdrawingPendingRequestIsTheProcessor() {
            // when: 파트원이 자기 결재 대기 신청을 철회
            service.cancel(pendingRequest(partMember).getId(), partMember.getId(), null);

            // then: 파트장 메일의 처리자는 "직원13 (신청자)", 남은 결재 대기는 없음
            assertThat(mailTo(sentMails(), PART_LEAD_EMAIL).text()).contains("처리자: 직원13 (신청자)")
                    .contains("결재 대기 중인 연차 없음");
        }

        // 철회 안내 메일에 받는 결재자의 결재함에 남은 건수를 알려 준다(LeaveMessenger 의 waiting).
        @Test
        @DisplayName("철회 안내 메일에는 받는 결재자의 결재함에 남은 건수가 들어간다")
        void withdrawalMailShowsApproverRemainingInboxCount() {
            // given: 파트장 결재함에 파트원의 다른 결재 대기 한 건이 남아 있음
            LeaveRequest remainingRequest = pendingRequest(partMember);
            when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(7L, 13L, 20L));
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(remainingRequest));

            // when: 파트원이 또 다른 결재 대기를 철회
            service.cancel(pendingRequest(partMember).getId(), partMember.getId(), null);

            // then: 파트장 메일에 "결재 대기 중인 연차 1건"
            assertThat(mailTo(sentMails(), PART_LEAD_EMAIL).text()).contains("결재 대기 중인 연차 1건");
        }

        // 발행된 이벤트 중 휴가 결재 메일만 모은다
        private List<LeaveMail> sentMails() {
            ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
            return events.getAllValues().stream()
                    .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
        }

        // 특정 주소로 간 첫 메일
        private LeaveMail mailTo(List<LeaveMail> mails, String to) {
            return mails.stream().filter(m -> m.to().contains(to)).findFirst().orElseThrow();
        }
    }

    // --- helpers ---

    // 테스트용 부서(id 고정)
    private Department department(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 이 부서를 부모 없는 최상위 부서로 만든다: 자가 승인은 최상위 부서 팀장만(L8)이라 본사 아래 제품개발팀을 올린다
    private void makeTopDepartment(Department department) {
        ReflectionTestUtils.setField(department, "parent", null);
    }

    // 테스트용 직원: 이메일 e{id}@company.com, 이름 직원{id}, 주어진 역할 중 가장 높은 하나(한 사람 한 역할)
    private Employee employee(Long id, Department department, Role... roles) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(Role.highest(roles))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    // 금지 기간을 새로 정하거나 늘릴 때 겹치는 기존 휴가 처리(5장 "금지 기간을 새로 정할 때 이미 있는 휴가", 2bbe221·19f9243).
    @Nested
    @DisplayName("연차 사용 금지 기간 등록 시 기존 휴가 처리")
    class BlackoutRegistration {

        /** 금지 기간 2027-05-03(월) ~ 05-07(금). TUE(05-04)가 안에 있다 */
        private static final LocalDate MON = LocalDate.of(2027, 5, 3);
        private static final LocalDate FRI = LocalDate.of(2027, 5, 7);
        private final List<LeaveRequestService.DateRange> fullRange = List.of(new LeaveRequestService.DateRange(MON, FRI));

        // 금지 기간(05-03~05-07)과 겹치는 휴가로 조회될 신청들을 정한다
        private void overlappingLeaves(LeaveRequest... found) {
            when(requestRepository.findByStatusInOverlapping(any(), eq(MON), eq(FRI))).thenReturn(List.of(found));
        }

        // 발행된 이벤트 중 휴가 메일만 모은다
        private List<LeaveMail> sentMails() {
            ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
            verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
            return events.getAllValues().stream()
                    .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
        }

        // 기본 방식(승인된 휴가만 유지): 결재 대기는 자동 반려, 승인 휴가는 그대로 두고 유지 명단에 넣는다.
        @Test
        @DisplayName("승인된 휴가만 유지 정책이면 결재 대기는 자동 반려하고 승인은 그대로 둔다")
        void keepApprovedPolicyAutoRejectsPendingAndKeepsApproved() {
            // given: 05-04 파트원의 결재 대기와 개발팀원의 승인 휴가가 금지 기간과 겹침
            LeaveRequest pending = pendingRequest(partMember);
            LeaveRequest approvedItem = approvedLeave(devMember, TUE);
            overlappingLeaves(pending, approvedItem);

            // when: 인사관리자가 "릴리스" 금지 기간(05-03~05-07)을 승인 유지 방식으로 저장
            LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                    BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

            // then: 결재 대기는 금지 기간 사유로 반려(처리자는 저장한 인사관리자), 승인 휴가는 유지
            assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
            assertThat(pending.getRejectReason()).isEqualTo("연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)");
            assertThat(pending.getApprover()).as("처리자는 금지 기간을 등록한 관리자").isSameAs(hrAdmin);
            assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(plan.kept()).containsExactly(approvedItem);
            // 당사자에게 반려 메일·알림, 감사 로그
            assertThat(sentMails()).singleElement().satisfies(m -> {
                assertThat(m.to()).containsExactly("e13@company.com");
                assertThat(m.text()).contains("반려 사유: 연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)\n")
                        // 휴가가 모두 금지 기간 안이라 다시 신청할 날이 없다: 문의 안내만
                        .contains("휴가 신청을 반려했습니다.\n자세한 내용은 관리자에게 문의하세요.")
                        .doesNotContain("다시 신청");
            });
            verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(), anyString(), anyString());
            verify(auditService).record(eq("blackout_reject"), eq("leave-requests"), eq(String.valueOf(pending.getId())),
                    anyString(), eq(true));
        }

        // "모두 취소" 방식: 승인·취소 요청 중 휴가도 자동 취소해 연차를 돌려주고, 자동 취소 메일은 담당 팀장을 참조로 건다.
        @Test
        @DisplayName("모두 취소 정책이면 승인과 취소 요청 중인 휴가도 자동 취소하고 연차를 돌려주며 담당 팀장을 참조로 건다")
        void cancelAllPolicyCancelsApprovedAndCancelRequestedWithRefundAndLeadCc() {
            // given: 05-04 파트원의 승인 휴가, 개발팀원의 취소 요청 중 휴가, 두 건으로 2일 사용
            LeaveRequest approvedItem = approvedLeave(partMember, TUE);
            LeaveRequest cancelRequested = approvedLeave(devMember, TUE);
            cancelRequested.requestCancel("변경");
            balance.addUsed(new BigDecimal("2"));
            overlappingLeaves(approvedItem, cancelRequested);

            // when: 모두 취소 방식으로 저장
            LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                    BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

            // then: 두 건 취소, 2일 환원, 캘린더 삭제, 강제 취소 안내 메일(참조 파트장)·알림, 감사 로그 두 건
            assertThat(plan.cancel()).containsExactly(approvedItem, cancelRequested);
            assertThat(approvedItem.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(cancelRequested.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(approvedItem.getCancelReason()).startsWith("연차 사용 금지 기간 지정 (릴리스");
            assertThat(balance.getUsed()).as("두 건의 차감 환원").isEqualByComparingTo("0");
            verify(calendarEventRepository).deleteByLeaveRequestId(approvedItem.getId());
            assertThat(sentMails()).filteredOn(m -> m.to().contains("e13@company.com")).singleElement()
                    .satisfies(m -> {
                        assertThat(m.cc()).containsExactly("e7@company.com");
                        assertThat(m.text()).contains("취소 사유: 연차 사용 금지 기간 지정 (릴리스")
                                .contains("연차 사용 금지 기간(2027-05-03 ~ 2027-05-07) 등록으로 인해 연차 사용이 강제로 취소되었습니다.")
                                .contains("차감된 연차는 복원되었습니다.\n자세한 내용은 관리자에게 문의하세요.")
                                .doesNotContain("문제가 있을 시 담당자에게");
                    });
            verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_FORCE_CANCELLED"), anyString(), anyString(),
                    anyString());
            verify(auditService, Mockito.times(2)).record(eq("blackout_cancel"), eq("leave-requests"), anyString(),
                    anyString(), eq(true));
        }

        // 19f9243: 이미 시작했거나 지난 휴가는 금지 기간에 들어가도 반려·취소하지 않는다(이미 쓴 연차를 되돌리지 않음).
        @Test
        @DisplayName("이미 시작했거나 지난 휴가는 모두 취소 정책이어도 건드리지 않는다")
        void cancelAllPolicyLeavesStartedOrPastLeaveAlone() {
            // given: 지난주~다음주 금지 기간. 사흘 전 승인 휴가, 어제 시작한 결재 대기, 이틀 뒤 승인 휴가
            LocalDate lastWeek = LocalDate.now(TestClock.CLOCK).minusDays(7);
            LocalDate nextWeek = LocalDate.now(TestClock.CLOCK).plusDays(7);
            List<LeaveRequestService.DateRange> pastIncluded = List.of(new LeaveRequestService.DateRange(lastWeek, nextWeek));
            LeaveRequest pastApproved = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(3));
            LeaveRequest pastPending = pendingRequest(devMember);
            ReflectionTestUtils.setField(pastPending, "startDate", LocalDate.now(TestClock.CLOCK).minusDays(1));
            ReflectionTestUtils.setField(pastPending, "endDate", LocalDate.now(TestClock.CLOCK).plusDays(1)); // 이미 시작함
            LeaveRequest upcoming = approvedLeave(devMember, LocalDate.now(TestClock.CLOCK).plusDays(2));
            when(requestRepository.findByStatusInOverlapping(any(), eq(lastWeek), eq(nextWeek)))
                    .thenReturn(List.of(pastApproved, pastPending, upcoming));

            // when: 모두 취소 방식으로 저장
            LeaveRequestService.BlackoutPlan plan = service.applyBlackout("점검", lastWeek, nextWeek, pastIncluded,
                    BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

            // then: 지난·이미 시작한 두 건은 그대로(유지 명단), 이틀 뒤 휴가만 취소
            assertThat(plan.kept()).containsExactly(pastApproved, pastPending);
            assertThat(plan.cancel()).containsExactly(upcoming);
            assertThat(pastApproved.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(pastPending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(upcoming.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        }

        // 금지 기간 허용 종류(경조사 등)는 처리 대상에도 유지 명단에도 넣지 않는다.
        @Test
        @DisplayName("금지 기간에도 신청할 수 있는 종류는 처리하지 않고 목록에도 넣지 않는다")
        void blackoutExemptTypesAreNeitherProcessedNorListed() {
            // given: 05-04 경조사(금지 기간 허용) 결재 대기
            LeaveType condolence = new LeaveType("CONDOLENCE", "경조사", BigDecimal.ZERO, true,
                    com.company.leave.leave.domain.DayPortion.FULL,
                    com.company.leave.leave.domain.AnnualDeductionMode.NONE, "#000", 4);
            LeaveRequest condolencePending = new LeaveRequest(partMember, condolence, TUE, TUE, BigDecimal.ONE, BigDecimal.ZERO, 2027, "결혼");
            overlappingLeaves(condolencePending);

            // when: 모두 취소 방식으로 저장
            LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, fullRange,
                    BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

            // then: 결재 대기 그대로, 반려·유지 명단 모두 비어 있음
            assertThat(condolencePending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(plan.reject()).isEmpty();
            assertThat(plan.kept()).isEmpty();
        }

        // 기간을 늘려 수정하면 새로 늘어난 날짜와 겹치는 휴가만 처리하고, 원래 기간 휴가는 유지 명단(경고)으로만 보여 준다.
        @Test
        @DisplayName("늘려 수정할 때는 새로 늘어난 날짜와 겹치는 휴가만 처리하고 원래 기간 휴가는 유지 목록으로 둔다")
        void extendingProcessesOnlyNewlyOverlappedLeaveAndKeepsOriginalRange() {
            // given: 원래 기간(05-03~05-05)의 결재 대기·승인 휴가, 새로 늘어난 05-07의 승인 휴가
            LeaveRequest originalPending = pendingRequest(partMember); // 05-04
            LeaveRequest originalApproved = approvedLeave(devMember, TUE);
            LeaveRequest extendedDayApproved = approvedLeave(generalAffairsMember, FRI);
            overlappingLeaves(originalPending, originalApproved, extendedDayApproved);
            // 원래 05-03 ~ 05-05 → 05-03 ~ 05-07: 새로 늘어난 날짜는 05-06 ~ 05-07
            List<LeaveRequestService.DateRange> extendedRanges =
                    List.of(new LeaveRequestService.DateRange(LocalDate.of(2027, 5, 6), FRI));

            // when: 모두 취소 방식, 처리할 날짜는 늘어난 05-06~05-07만
            LeaveRequestService.BlackoutPlan plan = service.applyBlackout("릴리스", MON, FRI, extendedRanges,
                    BlackoutConflictMode.CANCEL_ALL, hrAdmin.getId());

            // then: 늘어난 날의 승인 휴가만 취소, 원래 기간 휴가는 그대로 유지 명단
            assertThat(plan.cancel()).containsExactly(extendedDayApproved);
            assertThat(plan.reject()).isEmpty();
            assertThat(plan.kept()).containsExactly(originalPending, originalApproved);
            assertThat(originalApproved.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(originalPending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 일부만 겹쳐도 신청 건 전체를 반려하고, 겹치지 않는 근무일이 있으면 다시 신청하라는 안내를 사유가 아닌 안내 문장으로 준다(4ffecce).
        @Test
        @DisplayName("일부만 겹쳐도 신청 건 전체를 처리하고 겹치지 않는 근무일이 있으면 메일 안내 문장에서 다시 신청하라고 한다")
        void partialOverlapProcessesWholeRequestAndMailSuggestsReapplying() {
            // given: 04-29(목) ~ 05-04(화) 결재 대기. 금지 기간 밖 근무일은 04-29, 04-30 (05-01·02 주말)
            LeaveRequest spanningPending = pendingRequest(partMember);
            ReflectionTestUtils.setField(spanningPending, "startDate", LocalDate.of(2027, 4, 29));
            overlappingLeaves(spanningPending);

            // when: 승인 유지 방식으로 저장
            service.applyBlackout("릴리스", MON, FRI, fullRange, BlackoutConflictMode.KEEP_APPROVED, hrAdmin.getId());

            // then: 신청 건 전체가 반려된다
            assertThat(spanningPending.getStatus()).isEqualTo(LeaveRequestStatus.REJECTED);
            // 사유에는 금지 기간만, 다시 신청 안내는 메일·알림의 안내 문장으로
            assertThat(spanningPending.getRejectReason()).isEqualTo("연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)");
            assertThat(sentMails()).singleElement().satisfies(m -> assertThat(m.text())
                    .contains("휴가 신청을 반려했습니다.\n금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다."
                            + " (자세한 내용은 관리자에게 문의하세요)")
                    .contains("반려 사유: 연차 사용 금지 기간 지정 (릴리스, 2027-05-03 ~ 2027-05-07)\n"));
            verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_REJECTED"), anyString(),
                    org.mockito.ArgumentMatchers.contains("금지 기간과 겹치지 않는 날에 다시 신청해 주시기 바랍니다."), anyString());
        }

        // 저장 전 미리보기(명단·건수)는 실제 저장과 같은 계산을 쓰되 아무것도 바꾸거나 알리지 않아야 한다.
        @Test
        @DisplayName("미리보기는 같은 계산으로 나누기만 하고 저장하거나 알리지 않는다")
        void previewSplitsWithSameLogicWithoutSavingOrNotifying() {
            // given: 05-04 결재 대기
            LeaveRequest pending = pendingRequest(partMember);
            overlappingLeaves(pending);

            // when: 승인 유지 방식으로 미리보기 계산
            LeaveRequestService.BlackoutPlan plan = service.planBlackout(MON, FRI, fullRange, BlackoutConflictMode.KEEP_APPROVED);

            // then: 반려 명단에 들어가지만 상태는 결재 대기 그대로, 알림·감사 로그 없음
            assertThat(plan.reject()).containsExactly(pending);
            assertThat(pending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            verifyNoInteractions(notificationService, auditService);
        }
    }

    // 05-04(TUE) 종일 연차 1일 결재 대기(2027 기간에서 차감)
    private LeaveRequest pendingRequest(Employee employee) {
        LeaveRequest request = new LeaveRequest(employee, annual, TUE, TUE,
                BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    /** TUE 하루짜리 결재 대기(반차 종류면 0.5일) */
    private LeaveRequest oneDayRequest(Employee employee, LeaveType type) {
        BigDecimal days = type.getDeductDays();
        LeaveRequest request = new LeaveRequest(employee, type, TUE, TUE, days, days, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    // 지정한 날 하루짜리 연차를 인사관리자가 승인해 둔 상태
    private LeaveRequest approvedLeave(Employee employee, LocalDate start) {
        LeaveRequest request = pendingRequest(employee);
        ReflectionTestUtils.setField(request, "startDate", start);
        ReflectionTestUtils.setField(request, "endDate", start);
        request.approve(hrAdmin, TestClock.CLOCK.instant());
        return request;
    }

    // 50일 뒤 승인 휴가를 취소 요청 중으로
    private LeaveRequest pendingCancelRequest(Employee employee) {
        LeaveRequest request = approvedLeave(employee, LocalDate.now(TestClock.CLOCK).plusDays(50));
        request.requestCancel("변경");
        return request;
    }

    // 05-04 연차 1일 신청서
    private static LeaveRequestDtos.Create createForm() {
        return new LeaveRequestDtos.Create(1L, TUE, TUE, "사유");
    }

    // 인사관리자 강제 등록서(지정한 날 하루, 연차)
    private static LeaveRequestDtos.Register registerForm(Employee employee, LocalDate date) {
        return new LeaveRequestDtos.Register(employee.getId(), 1L, date, date, "병원", null, null);
    }

    // 결재 권한 없음(LEAVE_NO_APPROVAL_PERMISSION)으로 거부되는지 확인
    private static void assertNoApprovalPermission(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NO_APPROVAL_PERMISSION));
    }
}
