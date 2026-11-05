package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.domain.CalendarEvent;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.DateSpan;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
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
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 자동 승인(팀 설정, 2026-10-20). 팀원 신청은 그 신청을 결재할 팀장이 있는 부서의 설정을 따르고, 자가 승인할 수 있는
 * 사람(인사관리자·최상위 부서 팀장)의 본인 신청은 설정과 상관없이 늘 자동이다(2026-10-21, 최상위 부서로 좁힘은 보안 점검
 * 2026-10-28 L8). 그 밖(팀장이 위로 끝까지 없는 부서의 사원)은 수동이다.
 * 조직: 제품개발팀(최상위 부서, 개발팀장) ⊃ 플랫폼파트(파트장), 데이터파트(부서장 없음).
 * 본사(최상위 부서, 부서장 없음) ⊃ 경영지원팀(인사관리자), 총무팀(부서장 없음).
 *
 * <p>규칙 근거: docs/policy/policy-overview.md 6장 "자동 승인 (팀 설정, 2026-10-20)"·7장 "취소",
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md. 커밋: 97e9378(팀 설정 도입), 3b7365f(팀장 없는 부서 자동 승인 제거,
 * 지난 날짜 대기 자동 취소, 시작한 휴가의 취소 요청 남김), a3184c7, 5c1059e(본인 결재는 늘 자동), 1596ccd(기동 때 정리).
 * 날짜: TUE = 2027-05-04, WED = 05-05, FRI = 05-07(공휴일 조회가 비어 있어 모두 근무일로 본다.
 * WED 는 실제로는 어린이날이지만 여기서는 공휴일이 아닌 근무일로 다룬다).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("자동 승인")
class LeaveRequestServiceAutoApprovalTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);
    // 실제로는 어린이날(공휴일)이지만 이 테스트는 공휴일 조회를 비워 두어(mock) 평범한 근무일로 쓴다.
    // 공휴일 조회를 채우는 테스트를 여기 넣으면 이 날은 근무일이 아니게 되니 다른 날짜를 써야 한다.
    private static final LocalDate WED = LocalDate.of(2027, 5, 5);
    private static final LocalDate FRI = LocalDate.of(2027, 5, 7);

    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveTypeService leaveTypeService;
    @Mock private EmployeeService employeeService;
    @Mock private LeaveBalanceService balanceService;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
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

    private Department productTeam;
    private Department platformPart;
    private Department supportTeam;
    private Department generalAffairsTeam;

    private Employee hrAdmin;
    private Employee devLead;
    private Employee partLead;
    private Employee partMember;
    private Employee dataPartMember;
    private Employee generalAffairsMember;

    // 공통 준비: 위 조직도와 직원, 부서장·하위 부서 조회, 인사관리자 한 명, 잔액(당겨쓰기 넉넉히), 저장 때 id 부여. 모든 부서 스위치는 꺼진 채 시작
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

        Department headOffice = department(1L, "본사", null);
        // 자가 승인은 최상위 부서(부모 없는 부서) 팀장만이라(L8) 제품개발팀을 부모 없는 부서로 둔다
        productTeam = department(2L, "제품개발팀", null);
        platformPart = department(3L, "플랫폼파트", productTeam);
        Department dataPart = department(4L, "데이터파트", productTeam);
        supportTeam = department(5L, "경영지원팀", headOffice);
        generalAffairsTeam = department(10L, "총무팀", headOffice);

        hrAdmin = employee(11L, supportTeam, Role.HR_ADMIN);
        devLead = employee(2L, productTeam, Role.TEAM_LEAD);
        partLead = employee(7L, platformPart, Role.TEAM_LEAD);
        partMember = employee(13L, platformPart, Role.EMPLOYEE);
        dataPartMember = employee(15L, dataPart, Role.EMPLOYEE);
        generalAffairsMember = employee(14L, generalAffairsTeam, Role.EMPLOYEE);

        productTeam.assignLead(devLead);
        platformPart.assignLead(partLead);
        supportTeam.assignLead(hrAdmin);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(productTeam));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(platformPart));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(supportTeam));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L, 4L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(11L));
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

    // --- 어느 설정을 따르나 ---

    // 어느 부서의 스위치를 따르는지(6장 자동 승인 표)
    @Nested
    @DisplayName("따르는 설정")
    class FollowedSetting {

        // 기본 경우: 사원은 직속 부서(팀장 있음)의 설정을 따르고, 승인자는 그 팀장 이름으로 남는다.
        @Test
        @DisplayName("사원은 직속 부서 설정을 따라 그 팀장 이름으로 자동 승인된다")
        void employeeFollowsOwnDepartmentSettingAndIsApprovedInLeadsName() {
            // given: 플랫폼파트 신청 자동 승인 켬
            platformPart.changeAutoApproval(true, false);

            // when: 파트원이 05-04 연차 신청
            LeaveRequestDtos.Response res = service.create(partMember.getId(), createRequest(TUE));

            // then: 바로 승인, 자동 표시, 승인자 파트장
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).isEqualTo(partLead.getName());
        }

        // 직속 부서에 팀장이 있으면 그 부서 설정만 본다. 상위 부서가 켜져 있어도 따르지 않는다.
        @Test
        @DisplayName("상위 부서만 켜져 있으면 직속 부서에 팀장이 있는 사원은 따르지 않는다")
        void ignoresParentSettingWhenOwnDepartmentHasLead() {
            // given: 상위 제품개발팀만 켬(플랫폼파트는 꺼짐)
            productTeam.changeAutoApproval(true, true);

            // when: 파트원 신청
            LeaveRequestDtos.Response res = service.create(partMember.getId(), createRequest(TUE));

            // then: 결재 대기, 자동 아님
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
        }

        // 직속 부서에 팀장이 없으면 결재할 팀장을 찾아 올라간 부서(제품개발팀)의 설정을 따른다.
        @Test
        @DisplayName("직속 부서에 팀장이 없으면 위로 처음 팀장이 있는 부서 설정을 따른다")
        void followsNearestAncestorWithLeadWhenOwnDepartmentHasNone() {
            // given: 제품개발팀 신청 자동 승인 켬
            productTeam.changeAutoApproval(true, false);

            // when: 부서장 없는 데이터파트의 직원이 신청
            LeaveRequestDtos.Response res = service.create(dataPartMember.getId(), createRequest(TUE));

            // then: 승인, 승인자 개발팀장
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(devLead.getName());
        }

        // 하위 팀장의 신청은 그것을 결재할 상위 팀장의 부서 설정을 따른다(자기 부서 설정이 아니다).
        @Test
        @DisplayName("하위 팀장은 자기 부서가 아니라 상위 부서 설정을 따른다")
        void subLeadFollowsParentDepartmentSettingNotOwn() {
            // given: 파트장 자기 부서(플랫폼파트)만 켬
            platformPart.changeAutoApproval(true, true);

            // when & then: 파트장 신청은 결재 대기
            assertThat(service.create(partLead.getId(), createRequest(TUE)).status()).isEqualTo(LeaveRequestStatus.PENDING);

            // when: 상위 제품개발팀도 켜고 다른 날 다시 신청
            productTeam.changeAutoApproval(true, false);
            LeaveRequestDtos.Response res = service.create(partLead.getId(), createRequest(WED));
            // then: 승인, 승인자 개발팀장
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(devLead.getName());
        }

        // 5c1059e(2026-10-21): 위에 결재할 팀장이 없는 최상위 팀장의 본인 신청은 부서 설정과 상관없이 늘 자동 승인(본인 결재).
        @Test
        @DisplayName("최상위 팀장의 본인 신청은 부서 설정이 꺼져 있어도 자가 자동 승인된다")
        void topLeadOwnRequestSelfApprovedEvenWhenSettingOff() {
            // when: 개발팀장(제품개발팀 스위치 꺼짐)이 본인 신청
            LeaveRequestDtos.Response res = service.create(devLead.getId(), createRequest(TUE));

            // then: 승인, 자동 표시, 승인자 본인, 감사 로그는 "자동 승인(본인 결재)"(self_approve 아님), 결재자 안내 없음
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).as("자가 승인").isEqualTo(devLead.getName());
            verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                    contains("자동 승인(본인 결재)"), eq(true));
            verify(auditService, never()).record(eq("self_approve"), anyString(), anyString(), anyString(),
                    Mockito.anyBoolean());
            // 결재자 안내를 받을 위 팀장이 없다
            verify(notificationService, never()).notify(anyLong(), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(),
                    anyString());
        }

        // 본인 결재 대상의 본인 취소(시작 전)도 설정과 상관없이 취소 요청 없이 바로 확정된다.
        @Test
        @DisplayName("최상위 팀장의 본인 취소도 설정과 상관없이 바로 확정된다")
        void topLeadOwnCancelConfirmedImmediatelyRegardlessOfSetting() {
            // given: 개발팀장 본인의 30일 뒤 승인 휴가
            LeaveRequest approvedLeaveRequest = approvedLeave(devLead, LocalDate.now(TestClock.CLOCK).plusDays(30));

            // when: 본인이 취소
            service.cancel(approvedLeaveRequest.getId(), devLead.getId(), "일정 변경");

            // then: 바로 취소, 자동 표시, 취소 요청 알림 없음
            assertThat(approvedLeaveRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(approvedLeaveRequest.isAutoApproved()).isTrue();
            verify(notificationService, never()).notify(anyLong(), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                    anyString());
        }

        // 인사관리자의 본인 신청도 부서 설정과 상관없이 늘 자동 승인된다.
        @Test
        @DisplayName("인사관리자의 본인 신청은 부서 설정과 상관없이 자동 승인된다")
        void hrAdminOwnRequestAutoApprovedRegardlessOfSetting() {
            // when: 인사관리자(경영지원팀 부서장) 본인 신청
            LeaveRequestDtos.Response res = service.create(hrAdmin.getId(), createRequest(TUE));

            // then: 승인, 승인자 본인, 감사 로그 "자동 승인(본인 결재)"
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(hrAdmin.getName());
            verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                    contains("자동 승인(본인 결재)"), eq(true));
        }

        // 부서장이 아닌 인사관리자도 본인 결재 대상이다(인사관리자는 모든 신청을 결재할 수 있으므로).
        @Test
        @DisplayName("팀장이 아닌 인사관리자도 본인 신청은 자동 승인된다")
        void hrAdminWhoIsNotLeadOwnRequestAutoApproved() {
            // given: 부서장이 아닌 총무팀 인사관리자
            Employee hrStaff = employee(16L, generalAffairsTeam, Role.HR_ADMIN);

            // when: 본인 신청
            LeaveRequestDtos.Response res = service.create(hrStaff.getId(), createRequest(TUE));

            // then: 자동 승인, 승인자 본인
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).isEqualTo(hrStaff.getName());
        }

        // 위에 결재할 팀장이 있는 부서의 인사관리자도 팀장에게 가지 않고 본인 결재로 자동 승인된다.
        @Test
        @DisplayName("위에 팀장이 있는 부서의 인사관리자도 본인 신청은 자동 승인된다")
        void hrAdminUnderLedDepartmentOwnRequestAutoApproved() {
            // given: 플랫폼파트(부서장 파트장) 소속 인사관리자. 인사관리자는 누구의 신청이든 결재할 수 있어 자기 신청도 자기가 결재하게 된다
            Employee partHrStaff = employee(18L, platformPart, Role.HR_ADMIN);

            // when: 본인 신청
            LeaveRequestDtos.Response res = service.create(partHrStaff.getId(), createRequest(TUE));

            // then: 승인, 승인자 본인
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(partHrStaff.getName());
        }

        // 늘 자동이어도 승인 검사는 그대로 한다. 걸리면 결재 대기로 남는다.
        @Test
        @DisplayName("본인 신청도 승인 검사에 걸리면 결재 대기로 남는다")
        void ownRequestStaysPendingWhenApprovalCheckFails() {
            // given: 신청 검사 때는 겹치는 휴가가 없다가 승인 검사 때 같은 날 승인 휴가가 보임
            LeaveRequest alreadyApproved = approvedLeave(devLead, TUE);
            when(requestRepository.findActiveOverlapping(devLead.getId(), TUE, TUE))
                    .thenReturn(List.of(), List.of(alreadyApproved));

            // when: 개발팀장 본인 신청
            LeaveRequestDtos.Response res = service.create(devLead.getId(), createRequest(TUE));

            // then: 결재 대기, 자동 아님
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
        }

        // 3b7365f: 위로 끝까지 팀장이 없는 부서의 사원은 자동 승인이 없고 인사관리자가 결재함에서 직접 결재한다.
        @Test
        @DisplayName("팀장이 위로 끝까지 없는 부서는 자동 승인 없이 인사관리자가 결재함에서 결재한다")
        void departmentWithoutAnyLeadAboveIsApprovedManuallyByHr() {
            // given: 다른 부서 설정이 모두 켜져 있어도 따르지 않는다(총무팀·본사는 부서장 없음)
            productTeam.changeAutoApproval(true, true);
            supportTeam.changeAutoApproval(true, true);

            // when: 총무팀원 신청
            LeaveRequestDtos.Response res = service.create(generalAffairsMember.getId(), createRequest(TUE));

            // then: 결재 대기, 인사관리자에게 결재 요청, 인사관리자 결재함에 보인다
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
            verify(notificationService).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
            when(employeeService.allEmployeeIds()).thenReturn(List.of(generalAffairsMember.getId()));
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(requests.get(res.id())));
            assertThat(service.pendingForApprover(hrAdmin.getId())).extracting(LeaveRequestDtos.Response::id)
                    .containsExactly(res.id());
        }

        // 직속 팀장이 수동이면 상위 팀장이 켜 두었어도 결재 대기. 상위 팀장 결재함에도 보이고 사람이 승인할 수 있다.
        @Test
        @DisplayName("직속 부서 팀장이 수동이면 상위 팀장이 켜 두었어도 결재 대기이고 상위 팀장 결재함에서도 결재할 수 있다")
        void staysPendingWhenDirectLeadIsManualAndUpperLeadCanAlsoApprove() {
            // given: 상위 제품개발팀만 켬
            productTeam.changeAutoApproval(true, true); // 플랫폼파트는 꺼짐(수동)

            // when: 파트원 신청
            LeaveRequestDtos.Response res = service.create(partMember.getId(), createRequest(TUE));

            // then: 결재 대기, 개발팀장 결재함에 보인다
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            when(employeeService.employeeIdsInDepartments(any())).thenReturn(Set.of(partLead.getId(), partMember.getId()));
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(requests.get(res.id())));
            assertThat(service.pendingForApprover(devLead.getId())).extracting(LeaveRequestDtos.Response::id)
                    .containsExactly(res.id());

            // when: 개발팀장이 직접 승인
            LeaveRequestDtos.Response approved = service.approve(res.id(), devLead.getId());

            // then: 승인, 자동 아님, 승인자 개발팀장
            assertThat(approved.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(approved.autoApproved()).isFalse();
            assertThat(approved.approverName()).isEqualTo(devLead.getName());
        }
    }

    // --- 신청 자동 승인 ---

    // 자동 승인은 사람 승인과 같은 결과(차감·캘린더)를 내고, 결재자에게는 결재 요청 대신 "자동 승인됨" 안내를 보낸다.
    @Test
    @DisplayName("자동 승인하면 연차를 차감하고 캘린더에 올리며 결재자에게는 결재 요청 대신 안내를 보낸다")
    void autoApprovalDeductsAddsCalendarAndNotifiesApprover() {
        // given: 플랫폼파트 신청 자동 승인 켬
        platformPart.changeAutoApproval(true, false);

        // when: 파트원 신청
        service.create(partMember.getId(), createRequest(TUE));

        // then: 1일 차감, 캘린더 일정(만든 사람 파트장), 신청자 승인 알림, 파트장 안내, 결재 요청·접수 알림 없음, 메일·감사 로그
        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        ArgumentCaptor<CalendarEvent> event = ArgumentCaptor.forClass(CalendarEvent.class);
        verify(calendarEventRepository).save(event.capture());
        assertThat(event.getValue().getCreatedBy()).isEqualTo(partLead.getId());
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_APPROVED"), anyString(),
                contains("자동 승인(" + "담당자 | " + partLead.getName() + " (플랫폼파트))"), eq("/my-leaves"));
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_SUBMITTED"), anyString(), anyString(),
                anyString());
        // 메일: 신청자에게 승인 안내(대화의 첫 메일), 팀장에게 자동 승인 안내
        assertThat(mailTo("e13@company.com").text()).contains("자동 승인 설정으로 인해 자동승인 되었습니다")
                .contains("결재 방식: 자동 승인 (" + "담당자 | " + partLead.getName() + " (플랫폼파트))");
        assertThat(mailTo("e13@company.com").messageId()).isNotNull();
        assertThat(mailTo("e7@company.com").text()).contains("팀 설정에 따라 ").contains("님의 신청을 자동 승인하였습니다");
        verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                contains("자동 승인(" + "담당자 | " + partLead.getName() + " (플랫폼파트))"), eq(true));
    }

    // 메일·알림의 "자동 승인 (담당자 | 이름 (부서, 직위))"(2026-10-22 사용자 요청). 직위가 비어 있으면 괄호에 부서만 남아야 한다.
    @Test
    @DisplayName("자동 승인 담당자 표시는 이름과 부서 직위이고 직위가 없으면 부서만이다")
    void autoApproverLabelIsNameDepartmentAndPositionOrDepartmentOnly() {
        // given: 직위 없는 파트장과, 같은 사람에게 직위 "파트장"을 넣은 경우
        LeaveRequestService.AutoApproval noPositionApproval = new LeaveRequestService.AutoApproval(partLead, platformPart, true, true, false);
        String noPositionLabel = noPositionApproval.label();
        partLead.assignPosition(new com.company.leave.position.Position("파트장", 0));

        // when & then: 직위가 있으면 "부서, 직위", 없으면 부서만
        assertThat(noPositionLabel).isEqualTo("담당자 | " + partLead.getName() + " (플랫폼파트)");
        assertThat(noPositionApproval.label()).isEqualTo("담당자 | " + partLead.getName() + " (플랫폼파트, 파트장)");
    }

    // 꺼져 있으면 예전과 똑같이 결재 대기와 결재 요청이다.
    @Test
    @DisplayName("꺼져 있으면 지금처럼 결재 대기로 남고 결재 요청을 보낸다")
    void staysPendingAndSendsApprovalRequestWhenOff() {
        // when: 스위치가 모두 꺼진 채 파트원 신청
        LeaveRequestDtos.Response res = service.create(partMember.getId(), createRequest(TUE));

        // then: 결재 대기, 차감 없음, 파트장에게 결재 요청, 자동 승인 감사 로그 없음
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(auditService, never()).record(eq("auto_approve"), anyString(), anyString(), anyString(),
                Mockito.anyBoolean());
    }

    // 자동 승인 중 승인 검사에 걸리면 반쯤 처리된 상태 없이 결재 대기로 두고 평소처럼 결재 요청을 보낸다.
    @Test
    @DisplayName("승인 검사에 걸리면 아무것도 바꾸지 않고 결재 대기로 남기며 평소처럼 결재 요청을 보낸다")
    void leavesPendingUnchangedAndSendsRequestWhenApprovalCheckFails() {
        // given: 플랫폼파트 신청 자동 승인 켬
        platformPart.changeAutoApproval(true, false);
        // 신청 검사(대기 포함)는 통과했지만 승인 검사 때 같은 날 승인된 종일 휴가가 보인다
        LeaveRequest alreadyApproved = approvedLeave(partMember, TUE);
        when(requestRepository.findActiveOverlapping(partMember.getId(), TUE, TUE))
                .thenReturn(List.of(), List.of(alreadyApproved));

        // when: 파트원 신청
        LeaveRequestDtos.Response res = service.create(partMember.getId(), createRequest(TUE));

        // then: 결재 대기, 자동 아님, 승인자 없음, 차감·캘린더 없음, 결재 요청은 가고 승인 알림은 없음
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(res.autoApproved()).isFalse();
        assertThat(res.approverName()).isNull();
        assertThat(balance.getUsed()).as("반쯤 처리되지 않음").isEqualByComparingTo("0");
        verify(calendarEventRepository, never()).save(any());
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_APPROVED"), anyString(), anyString(),
                anyString());
    }

    // 여러 날짜 묶음 신청은 건마다 따로 자동 승인한다(결재·알림은 건마다, multi-date-selection 결정).
    @Test
    @DisplayName("여러 날짜 묶음 신청은 건마다 자동 승인한다")
    void autoApprovesEachSpanOfBatchRequest() {
        // given: 플랫폼파트 신청 자동 승인 켬
        platformPart.changeAutoApproval(true, false);

        // when: 05-04, 05-07 두 묶음 신청
        List<LeaveRequestDtos.Response> created = service.createMany(partMember.getId(), new LeaveRequestDtos.CreateMany(
                1L, List.of(new DateSpan(TUE, TUE), new DateSpan(FRI, FRI)), "가족 여행", null, null, null));

        // then: 두 건 모두 자동 승인, 2일 차감, 캘린더·감사 로그 두 건씩
        assertThat(created).hasSize(2).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(r.autoApproved()).isTrue();
        });
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
        verify(calendarEventRepository, Mockito.times(2)).save(any());
        verify(auditService, Mockito.times(2)).record(eq("auto_approve"), anyString(), anyString(), anyString(),
                eq(true));
    }

    // 사람이 결재하면 자동 승인 표시가 붙지 않는다(목록의 "자동 승인" 표시 구분).
    @Test
    @DisplayName("사람이 승인하면 자동 승인 표시가 없다")
    void manualApprovalHasNoAutoApprovalMark() {
        // given: 파트원의 결재 대기
        LeaveRequest pendingLeaveRequest = pendingRequest(partMember, TUE);

        // when: 파트장이 승인
        service.approve(pendingLeaveRequest.getId(), partLead.getId());

        // then: 승인, 자동 표시 없음
        assertThat(pendingLeaveRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(pendingLeaveRequest.isAutoApproved()).isFalse();
    }

    // --- 취소 자동 승인 ---

    // 취소 자동 승인: 시작 전 승인 휴가를 본인이 취소하면 취소 요청 없이 바로 취소하고 연차를 돌려준다.
    @Test
    @DisplayName("취소 자동 승인이 켜져 있으면 취소 요청 없이 바로 확정하고 연차를 돌려준다")
    void cancelAutoApprovalOnConfirmsCancelAndRestoresLeave() {
        // given: 플랫폼파트 취소 자동 승인만 켬, 파트원의 30일 뒤 승인 휴가(1일 사용)
        platformPart.changeAutoApproval(false, true);
        LeaveRequest approvedLeaveRequest = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));
        balance.addUsed(BigDecimal.ONE);

        // when: 파트원이 취소
        LeaveRequestDtos.Response res = service.cancel(approvedLeaveRequest.getId(), partMember.getId(), "일정 변경");

        // then: 바로 취소(자동 표시), 사유 저장, 1일 환원, 캘린더 삭제, 신청자·팀장 안내, 취소 요청 알림 없음, 감사 로그
        assertThat(res.status()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(res.autoApproved()).as("취소가 자동이었다").isTrue();
        assertThat(approvedLeaveRequest.getCancelReason()).isEqualTo("일정 변경");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(approvedLeaveRequest.getId());
        verify(notificationService).notify(eq(partMember.getId()), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(),
                anyString());
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(),
                contains("취소 자동 승인"), anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(auditService).record(eq("auto_approve_cancel"), eq("leave-requests"), anyString(), anyString(),
                eq(true));
    }

    // 신청 스위치만 켜져 있고 취소 스위치가 꺼져 있으면 취소는 예전처럼 취소 요청으로 남는다.
    @Test
    @DisplayName("취소 자동 승인이 꺼져 있으면 지금처럼 취소 요청으로 남는다")
    void cancelAutoApprovalOffLeavesCancelRequest() {
        // given: 신청 자동 승인만 켬, 파트원의 30일 뒤 승인 휴가
        platformPart.changeAutoApproval(true, false);
        LeaveRequest approvedLeaveRequest = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(30));

        // when: 파트원이 취소
        service.cancel(approvedLeaveRequest.getId(), partMember.getId(), "일정 변경");

        // then: 취소 요청 상태, 파트장에게 취소 요청 알림
        assertThat(approvedLeaveRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
        verify(notificationService).notify(eq(partLead.getId()), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                anyString());
    }

    // 자동 승인됐던 휴가라도 취소를 사람이 승인하면 "자동" 표시를 지운다(취소는 사람이 처리했으므로).
    @Test
    @DisplayName("사람이 취소를 승인하면 자동 표시가 지워진다")
    void manualCancelApprovalClearsAutoMark() {
        // given: 자동 승인된 파트원 휴가를 취소 요청(이때는 아직 자동 표시)
        platformPart.changeAutoApproval(true, false);
        LeaveRequestDtos.Response autoResponse = service.create(partMember.getId(), createRequest(TUE));
        LeaveRequest request = requests.get(autoResponse.id());
        request.requestCancel("변경");
        assertThat(request.isAutoApproved()).as("취소 요청 중에도 승인은 자동이었다").isTrue();

        // when: 파트장이 취소 요청을 승인
        service.approveCancellation(request.getId(), partLead.getId());

        // then: 취소, 자동 표시 없음
        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.isAutoApproved()).isFalse();
    }

    // --- 켤 때 이미 들어온 결재 ---

    // 스위치를 켜는 순간 이미 들어와 있던 결재 대기·취소 요청 처리(6장 "켜는 순간")
    @Nested
    @DisplayName("켤 때 이미 들어온 결재")
    class PendingApprovalsWhenSwitchedOn {

        // 플랫폼파트(id 3)의 신청 스위치와 취소 스위치
        private final AutoApprovalScope platformPartRequests =
                new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS);
        private final AutoApprovalScope platformPartCancels =
                new AutoApprovalScope(3L, AutoApprovalKind.CANCELLATIONS);

        // 켜면 기존 결재 대기도 승인하되, 검사에 걸린 건은 "이름 날짜: 사유"와 함께 결재 대기로 남긴다.
        @Test
        @DisplayName("켜면 결재 대기 신청이 승인되고 검사에 걸린 건은 사유와 함께 남는다")
        void switchingOnApprovesPendingAndKeepsFailedWithReason() {
            // given: 05-04, 05-05 파트원 결재 대기. 05-05에는 승인된 휴가가 있어 승인 검사에 걸림. 플랫폼파트 신청 스위치 켬
            LeaveRequest passedRequest = pendingRequest(partMember, TUE);
            LeaveRequest stuckRequest = pendingRequest(partMember, WED);
            lenient().when(requestRepository.findActiveOverlapping(partMember.getId(), WED, WED))
                    .thenReturn(List.of(approvedLeave(partMember, WED)));
            platformPart.changeAutoApproval(true, false);

            // when: 두 건을 차례로 처리
            PendingResult ok = service.autoApprovePending(passedRequest.getId(), platformPartRequests);
            PendingResult left = service.autoApprovePending(stuckRequest.getId(), platformPartRequests);

            // then: 05-04는 자동 승인(승인자 파트장), 05-05는 사유와 함께 남음, 1일만 차감
            assertThat(ok.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(passedRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(passedRequest.isAutoApproved()).isTrue();
            assertThat(passedRequest.getApprover()).isSameAs(partLead);
            assertThat(left.outcome()).isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(left.reason()).startsWith(partMember.getName() + " " + WED + ": ");
            assertThat(stuckRequest.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.getUsed()).as("통과한 한 건만 차감").isEqualByComparingTo("1");
            // 같은 직원 잠금을 잡고 처리한다(보안 점검 L5)
            verify(requestRepository, Mockito.times(2)).lockEmployee(eq(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS),
                    eq(Long.hashCode(partMember.getId())));
        }

        // 이 스위치를 따르지 않는 신청(하위 팀장 신청은 상위 부서 설정)이나 이미 처리된 신청은 건드리지 않는다.
        @Test
        @DisplayName("다른 스위치를 따르는 신청이나 이미 처리된 신청은 건너뛴다")
        void skipsRequestsFollowingOtherSwitchOrAlreadyProcessed() {
            // given: 파트장 결재 대기(제품개발팀 설정을 따름), 이미 승인된 파트원 휴가, 플랫폼파트 신청 스위치 켬
            LeaveRequest subLeadRequest = pendingRequest(partLead, TUE); // 제품개발팀 설정을 따른다
            LeaveRequest alreadyApproved = approvedLeave(partMember, WED);
            platformPart.changeAutoApproval(true, false);

            // when & then: 둘 다 건너뜀
            assertThat(service.autoApprovePending(subLeadRequest.getId(), platformPartRequests).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(service.autoApprovePending(alreadyApproved.getId(), platformPartRequests).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            // then: 파트장 신청은 결재 대기 그대로
            assertThat(subLeadRequest.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 부서 스위치 처리에서 본인 결재 대상(최상위 팀장)의 본인 신청은 건너뛴다(본인 결재는 따로 늘 자동). 하위 팀장 대기는 처리한다.
        @Test
        @DisplayName("부서 스위치를 켜도 자가 승인 대상의 본인 결재는 건너뛰고 하위 팀장 대기는 처리된다")
        void departmentSwitchSkipsSelfApproverOwnButProcessesSubLead() {
            // given: 개발팀장 본인과 파트장의 결재 대기, 제품개발팀 스위치 켬
            LeaveRequest ownPending = pendingRequest(devLead, TUE);
            LeaveRequest partLeadPending = pendingRequest(partLead, WED);
            productTeam.changeAutoApproval(true, true);
            AutoApprovalScope productTeamRequests = new AutoApprovalScope(2L, AutoApprovalKind.REQUESTS);

            // when & then: 본인 결재는 건너뛰고 파트장 대기는 승인(승인자 개발팀장)
            assertThat(service.autoApprovePending(ownPending.getId(), productTeamRequests).outcome())
                    .as("본인 결재는 부서 설정을 따르지 않는다").isEqualTo(PendingOutcome.SKIPPED);
            assertThat(service.autoApprovePending(partLeadPending.getId(), productTeamRequests).outcome())
                    .isEqualTo(PendingOutcome.APPROVED);
            assertThat(partLeadPending.getApprover()).isSameAs(devLead);
        }

        // 켠 뒤 처리 전에 스위치를 다시 껐으면 건너뛴다(처리할 때 스위치를 다시 본다).
        @Test
        @DisplayName("처리 전에 스위치가 다시 꺼졌으면 건너뛴다")
        void skipsWhenSwitchTurnedOffBeforeProcessing() {
            // given: 파트원 결재 대기, 플랫폼파트 스위치는 꺼져 있음
            LeaveRequest pendingLeaveRequest = pendingRequest(partMember, TUE);

            // when & then: 건너뜀, 결재 대기 그대로
            assertThat(service.autoApprovePending(pendingLeaveRequest.getId(), platformPartRequests).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(pendingLeaveRequest.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 취소 스위치를 켜면 시작 전 휴가의 기존 취소 요청을 확정해 연차를 돌려주고 캘린더에서 지운다.
        @Test
        @DisplayName("취소 자동 승인을 켜면 기존 취소 요청이 확정되고 연차가 돌아오며 캘린더에서 지워진다")
        void enablingCancelAutoApprovalConfirmsExistingCancelRequests() {
            // given: 파트원의 20일 뒤 휴가가 취소 요청 중(1일 사용), 플랫폼파트 취소 스위치 켬
            LeaveRequest cancelRequestedLeave = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(20));
            cancelRequestedLeave.requestCancel("일정 변경");
            balance.addUsed(BigDecimal.ONE);
            platformPart.changeAutoApproval(false, true);

            // when: 처리
            PendingResult result = service.autoApprovePending(cancelRequestedLeave.getId(), platformPartCancels);

            // then: 취소, 자동 표시, 사유 유지, 1일 환원, 캘린더 삭제
            assertThat(result.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(cancelRequestedLeave.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(cancelRequestedLeave.isAutoApproved()).isTrue();
            assertThat(cancelRequestedLeave.getCancelReason()).isEqualTo("일정 변경");
            assertThat(balance.getUsed()).isEqualByComparingTo("0");
            verify(calendarEventRepository).deleteByLeaveRequestId(cancelRequestedLeave.getId());
        }

        // 3b7365f: 이미 시작한 휴가(시작일이 어제·오늘)의 팀원 취소 요청은 자동 확정하지 않고 결재함에 남긴다.
        @Test
        @DisplayName("이미 시작한 휴가의 취소 요청은 확정하지 않고 사유와 함께 사람이 처리하도록 남긴다")
        void leavesCancelRequestOfStartedLeaveForManualHandling() {
            // given: 어제·오늘 시작한 휴가의 취소 요청 두 건(2일 사용), 취소 스위치 켬
            LeaveRequest startedYesterday = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(1));
            startedYesterday.requestCancel("병원 일정 취소");
            LeaveRequest startedToday = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK));
            startedToday.requestCancel("출근함");
            balance.addUsed(new BigDecimal("2"));
            platformPart.changeAutoApproval(false, true);

            // when: 두 건 처리
            PendingResult yesterday = service.autoApprovePending(startedYesterday.getId(), platformPartCancels);
            PendingResult today = service.autoApprovePending(startedToday.getId(), platformPartCancels);

            // then: 둘 다 남고 사유 안내, 취소 요청 상태·차감·캘린더 그대로
            assertThat(yesterday.outcome()).isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(today.outcome()).as("시작일이 오늘이어도 이미 시작").isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(yesterday.reason()).isEqualTo(partMember.getName() + " " + LocalDate.now(TestClock.CLOCK).minusDays(1)
                    + ": 이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다.");
            assertThat(startedYesterday.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(startedToday.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(balance.getUsed()).isEqualByComparingTo("2");
            verify(calendarEventRepository, never()).deleteByLeaveRequestId(anyLong());
        }

        // 2026-10-26 사용자 결정: 팀장이 결재함에서 지난 날짜 결재 대기를 직접 승인할 수 있으므로, 스위치를 켤 때도
        // 날짜가 지난 결재 대기를 승인한다(예전 3b7365f 는 자동 취소했다). 켜기 전에 화면이 대상을 보여 준다.
        @Test
        @DisplayName("날짜가 지난 결재 대기 신청도 켤 때 자동 승인한다")
        void autoApprovesPastDatedPendingRequestsWhenSwitchedOn() {
            // given: 어제와 오늘 날짜의 결재 대기, 신청 스위치 켬
            LocalDate yesterday = LocalDate.now(TestClock.CLOCK).minusDays(1);
            LeaveRequest pastPending = pendingRequest(partMember, yesterday);
            LeaveRequest todayPending = pendingRequest(partMember, LocalDate.now(TestClock.CLOCK));
            platformPart.changeAutoApproval(true, false);

            // when: 두 건 처리
            PendingResult pastResult = service.autoApprovePending(pastPending.getId(), platformPartRequests);
            PendingResult today = service.autoApprovePending(todayPending.getId(), platformPartRequests);

            // then: 둘 다 자동 승인(2일 차감), 기한 경과 취소 없음
            assertThat(pastResult.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(today.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(pastPending.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(pastPending.isAutoApproved()).isTrue();
            assertThat(balance.getUsed()).isEqualByComparingTo("2");
            verify(auditService, never()).record(eq("auto_expire"), any(), any(), any(), Mockito.anyBoolean());
        }

        // 켜기 전에 "누구의 휴가가 승인되는지" 보여 주는 목록(2026-10-26 사용자 요청). 처리할 때와 같은 기준이어야
        // 안내와 실제 결과가 어긋나지 않는다: 취소 스위치는 시작 전 휴가의 취소 요청만 확정한다.
        @Test
        @DisplayName("켜면 처리될 결재 목록은 지난 날짜 신청을 포함하고 취소는 시작 전만 담는다")
        void previewIncludesPastRequestsAndOnlyNotStartedCancels() {
            // given: 플랫폼파트 파트원의 어제 결재 대기, 어제 시작한 휴가와 20일 뒤 휴가의 취소 요청
            when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(partLead.getId(), partMember.getId()));
            LeaveRequest pastPending = pendingRequest(partMember, LocalDate.now(TestClock.CLOCK).minusDays(1));
            LeaveRequest startedLeave = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).minusDays(1));
            startedLeave.requestCancel("출근");
            LeaveRequest futureLeave = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(20));
            futureLeave.requestCancel("변경");
            when(requestRepository.findForApproval(any(), eq(java.util.EnumSet.of(LeaveRequestStatus.PENDING))))
                    .thenReturn(List.of(pastPending));
            when(requestRepository.findForApproval(any(), eq(java.util.EnumSet.of(LeaveRequestStatus.CANCEL_REQUESTED))))
                    .thenReturn(List.of(startedLeave, futureLeave));

            // when & then: 신청 스위치는 어제 결재 대기, 취소 스위치는 20일 뒤 휴가만
            assertThat(service.waitingFor(platformPartRequests)).containsExactly(pastPending);
            assertThat(service.waitingFor(platformPartCancels)).containsExactly(futureLeave);
        }

        // 신청 스위치만 켰으면 취소 스위치 처리에서는 취소 요청을 건드리지 않는다.
        @Test
        @DisplayName("취소 자동 승인이 꺼져 있으면 취소 요청은 그대로다")
        void cancelRequestsUntouchedWhenCancelAutoApprovalOff() {
            // given: 20일 뒤 휴가가 취소 요청 중, 신청 스위치만 켬
            LeaveRequest cancelRequestedLeave = approvedLeave(partMember, LocalDate.now(TestClock.CLOCK).plusDays(20));
            cancelRequestedLeave.requestCancel("일정 변경");
            platformPart.changeAutoApproval(true, false);

            // when & then: 취소 스위치로 처리하면 건너뜀
            assertThat(service.autoApprovePending(cancelRequestedLeave.getId(), platformPartCancels).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            // then: 취소 요청 그대로, 캘린더 삭제 없음
            assertThat(cancelRequestedLeave.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            verify(calendarEventRepository, never()).deleteByLeaveRequestId(anyLong());
        }

        // 켤 때 처리 대상은 스위치 종류에 맞는 상태만 고른다: 신청 스위치는 플랫폼파트 직원의 결재 대기만.
        @Test
        @DisplayName("처리할 대상은 스위치 종류에 맞는 상태만 고른다")
        void selectsOnlyStatusesMatchingSwitchKind() {
            // given: 플랫폼파트 직원은 파트장·파트원, 파트원의 결재 대기 한 건
            when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(partLead.getId(), partMember.getId()));
            LeaveRequest pendingLeaveRequest = pendingRequest(partMember, TUE);
            when(requestRepository.findForApproval(any(), eq(java.util.EnumSet.of(LeaveRequestStatus.PENDING))))
                    .thenReturn(List.of(pendingLeaveRequest));

            // when & then: 신청 스위치 대상은 그 결재 대기 하나
            assertThat(service.pendingIdsFor(platformPartRequests)).containsExactly(pendingLeaveRequest.getId());
            // then: 플랫폼파트 직원의 PENDING 상태만 조회했다
            verify(requestRepository).findForApproval(eq(Set.of(partLead.getId(), partMember.getId())),
                    eq(java.util.EnumSet.of(LeaveRequestStatus.PENDING)));
        }
    }

    // --- 기동 때 본인 결재 정리(2026-10-21) ---

    // 1596ccd: 본인 결재 규칙(2026-10-21) 전에 남은 본인 결재 대기·취소 요청을 서버가 뜰 때 한 번 정리
    @Nested
    @DisplayName("기동 때 본인 결재 정리")
    class StartupSelfApprovalCleanup {

        // 기동 정리 대상은 자가 승인할 수 있는 사람(최상위 팀장·인사관리자)의 결재 대기·취소 요청뿐이다.
        @Test
        @DisplayName("대상은 자가 승인할 수 있는 사람의 결재 대기와 취소 요청뿐이다")
        void targetsOnlySelfApproversPendingAndCancelRequests() {
            // given: 개발팀장 대기, 인사관리자 취소 요청, 파트원 대기, 파트장 대기
            LeaveRequest leadPending = pendingRequest(devLead, TUE);
            LeaveRequest hrCancelRequested = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).plusDays(10));
            hrCancelRequested.requestCancel("변경");
            LeaveRequest staffPending = pendingRequest(partMember, WED);
            LeaveRequest partLeadPending = pendingRequest(partLead, FRI);
            when(requestRepository.findByStatusIn(any()))
                    .thenReturn(List.of(leadPending, hrCancelRequested, staffPending, partLeadPending));

            // when & then: 개발팀장·인사관리자 건만 대상
            assertThat(service.waitingIdsForOwnApproval())
                    .containsExactlyInAnyOrder(leadPending.getId(), hrCancelRequested.getId());
        }

        // 정리 방식: 결재 대기는 자동 승인, 날짜가 지난 대기는 자동 취소, 취소 요청은 확정.
        @Test
        @DisplayName("결재 대기는 자동 승인하고 날짜가 지난 것은 자동 취소하며 취소 요청은 확정한다")
        void approvesPendingCancelsPastAndConfirmsCancelRequests() {
            // given: 개발팀장의 앞날·이틀 전 결재 대기, 인사관리자의 10일 뒤 휴가 취소 요청
            LeaveRequest futureRequest = pendingRequest(devLead, TUE);
            LeaveRequest pastRequest = pendingRequest(devLead, LocalDate.now(TestClock.CLOCK).minusDays(2));
            LeaveRequest cancelRequestedLeave = approvedLeave(hrAdmin, LocalDate.now(TestClock.CLOCK).plusDays(10));
            cancelRequestedLeave.requestCancel("변경");

            // when & then: 차례로 승인·날짜 지나 취소·확정
            assertThat(service.autoApproveOwnWaiting(futureRequest.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(service.autoApproveOwnWaiting(pastRequest.getId()).outcome()).isEqualTo(PendingOutcome.EXPIRED);
            assertThat(service.autoApproveOwnWaiting(cancelRequestedLeave.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);

            // then: 앞날 건은 승인(승인자 본인), 지난 건은 만료 사유로 취소, 취소 요청은 취소
            assertThat(futureRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(futureRequest.getApprover()).isSameAs(devLead);
            assertThat(pastRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(pastRequest.getCancelReason()).isEqualTo(LeaveRequestService.EXPIRED_REASON);
            assertThat(cancelRequestedLeave.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        }

        // 본인 결재는 이미 시작한 휴가의 취소 요청도 확정하고(팀원 취소 요청은 남김), 두 번 돌려도 처리된 건은 건너뛴다.
        @Test
        @DisplayName("이미 시작한 휴가의 취소 요청도 본인 결재면 확정하고 두 번 불러도 처리된 건은 건너뛴다")
        void confirmsStartedOwnCancelAndSkipsProcessedOnSecondRun() {
            // given: 개발팀장의 닷새 전 시작한 휴가를 취소 요청(1일 사용). 본인 결재는 어차피 본인이 처리하므로 확정한다(2026-10-21)
            LeaveRequest lastWeekLeave = approvedLeave(devLead, LocalDate.now(TestClock.CLOCK).minusDays(5));
            lastWeekLeave.requestCancel("출근함");
            balance.addUsed(BigDecimal.ONE);

            // when & then: 확정된다
            assertThat(service.autoApproveOwnWaiting(lastWeekLeave.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);
            // then: 취소, 자동 표시, 1일 복구, 캘린더 삭제
            assertThat(lastWeekLeave.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(lastWeekLeave.isAutoApproved()).isTrue();
            assertThat(balance.getUsed()).as("연차 복구").isEqualByComparingTo("0");
            verify(calendarEventRepository).deleteByLeaveRequestId(lastWeekLeave.getId());
            // when & then: 두 번째로 불러도 이미 처리된 건이라 건너뜀
            assertThat(service.autoApproveOwnWaiting(lastWeekLeave.getId()).outcome()).as("두 번째").isEqualTo(PendingOutcome.SKIPPED);
        }

        // 자가 승인 대상이 아닌 사원의 신청은 부서 스위치가 켜져 있어도 기동 정리에서 건너뛴다.
        @Test
        @DisplayName("자가 승인 대상이 아니면 건너뛴다")
        void skipsNonSelfApprovers() {
            // given: 파트원 결재 대기, 플랫폼파트 스위치 모두 켬
            LeaveRequest staffPending = pendingRequest(partMember, TUE);
            platformPart.changeAutoApproval(true, true);

            // when & then: 건너뜀, 결재 대기 그대로
            assertThat(service.autoApproveOwnWaiting(staffPending.getId()).outcome()).isEqualTo(PendingOutcome.SKIPPED);
            assertThat(staffPending.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    // --- helpers ---

    // 이 주소로 간 첫 휴가 메일
    private LeaveMail mailTo(String to) {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast)
                .filter(m -> m.to().contains(to))
                .findFirst().orElseThrow();
    }

    // 테스트용 부서(id 고정)
    private Department department(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 테스트용 직원: 이메일 e{id}@company.com, 이름 직원{id}
    private Employee employee(Long id, Department department, Role role) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role)
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    // 지정한 날 하루짜리 연차 1일 결재 대기
    private LeaveRequest pendingRequest(Employee employee, LocalDate day) {
        LeaveRequest request = new LeaveRequest(employee, annual, day, day, BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    // 지정한 날 하루짜리 연차를 인사관리자가 승인해 둔 상태
    private LeaveRequest approvedLeave(Employee employee, LocalDate day) {
        LeaveRequest request = pendingRequest(employee, day);
        request.approve(hrAdmin, TestClock.CLOCK.instant());
        return request;
    }

    // 지정한 날 연차 1일 신청서
    private static LeaveRequestDtos.Create createRequest(LocalDate day) {
        return new LeaveRequestDtos.Create(1L, day, day, "사유");
    }
}
