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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 * 사람(인사관리자·위에 결재할 팀장이 없는 팀장)의 본인 신청은 설정과 상관없이 늘 자동이다(2026-10-21). 그 밖(팀장이 위로
 * 끝까지 없는 부서의 사원)은 수동이다.
 * 조직: 본사(부서장 없음) ⊃ 제품개발팀(개발팀장, 최상위 팀장) ⊃ 플랫폼파트(파트장), 데이터파트(부서장 없음).
 * 본사 ⊃ 경영지원팀(인사관리자), 총무팀(부서장 없음).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("자동 승인")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServiceAutoApprovalTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);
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

    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
    private final Map<Long, Employee> employees = new HashMap<>();
    private final Map<Long, LeaveRequest> requests = new HashMap<>();
    private final LeaveBalance balance = new LeaveBalance(0L, 2027);

    private Department 제품개발팀;
    private Department 플랫폼파트;
    private Department 경영지원팀;
    private Department 총무팀;

    private Employee 인사관리자;
    private Employee 개발팀장;
    private Employee 파트장;
    private Employee 파트원;
    private Employee 데이터파트원;
    private Employee 총무팀원;

    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher,
                        new AccountMailProperties("noreply@company.com", "http://localhost:5173")),
                auditService);

        Department 본사 = 부서(1L, "본사", null);
        제품개발팀 = 부서(2L, "제품개발팀", 본사);
        플랫폼파트 = 부서(3L, "플랫폼파트", 제품개발팀);
        Department 데이터파트 = 부서(4L, "데이터파트", 제품개발팀);
        경영지원팀 = 부서(5L, "경영지원팀", 본사);
        총무팀 = 부서(10L, "총무팀", 본사);

        인사관리자 = 직원(11L, 경영지원팀, Role.HR_ADMIN);
        개발팀장 = 직원(2L, 제품개발팀, Role.TEAM_LEAD);
        파트장 = 직원(7L, 플랫폼파트, Role.TEAM_LEAD);
        파트원 = 직원(13L, 플랫폼파트, Role.EMPLOYEE);
        데이터파트원 = 직원(15L, 데이터파트, Role.EMPLOYEE);
        총무팀원 = 직원(14L, 총무팀, Role.EMPLOYEE);

        제품개발팀.assignLead(개발팀장);
        플랫폼파트.assignLead(파트장);
        경영지원팀.assignLead(인사관리자);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(제품개발팀));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(플랫폼파트));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(경영지원팀));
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
        lenient().when(leaveTypeService.getEntity(1L)).thenReturn(연차);
        lenient().when(requestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            long id = 1000L + requests.size();
            ReflectionTestUtils.setField(r, "id", id);
            requests.put(id, r);
            return r;
        });
    }

    // --- 어느 설정을 따르나 ---

    @Nested
    @DisplayName("따르는 설정")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 따르는_설정 {

        @Test
        void 사원은_직속_부서_설정을_따라_그_팀장_이름으로_자동_승인된다() {
            플랫폼파트.changeAutoApproval(true, false);

            LeaveRequestDtos.Response res = service.create(파트원.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).isEqualTo(파트장.getName());
        }

        @Test
        void 상위_부서만_켜져_있으면_직속_부서에_팀장이_있는_사원은_따르지_않는다() {
            제품개발팀.changeAutoApproval(true, true);

            LeaveRequestDtos.Response res = service.create(파트원.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
        }

        @Test
        void 직속_부서에_팀장이_없으면_위로_처음_팀장이_있는_부서_설정을_따른다() {
            제품개발팀.changeAutoApproval(true, false);

            LeaveRequestDtos.Response res = service.create(데이터파트원.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(개발팀장.getName());
        }

        @Test
        void 하위_팀장은_자기_부서가_아니라_상위_부서_설정을_따른다() {
            플랫폼파트.changeAutoApproval(true, true);

            assertThat(service.create(파트장.getId(), 신청서(TUE)).status()).isEqualTo(LeaveRequestStatus.PENDING);

            제품개발팀.changeAutoApproval(true, false);
            LeaveRequestDtos.Response res = service.create(파트장.getId(), 신청서(WED));
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(개발팀장.getName());
        }

        @Test
        void 최상위_팀장의_본인_신청은_부서_설정이_꺼져_있어도_자가_자동_승인된다() {
            LeaveRequestDtos.Response res = service.create(개발팀장.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).as("자가 승인").isEqualTo(개발팀장.getName());
            verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                    contains("자동 승인(본인 결재)"), eq(true));
            verify(auditService, never()).record(eq("self_approve"), anyString(), anyString(), anyString(),
                    Mockito.anyBoolean());
            // 결재자 안내를 받을 위 팀장이 없다
            verify(notificationService, never()).notify(anyLong(), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(),
                    anyString());
        }

        @Test
        void 최상위_팀장의_본인_취소도_설정과_상관없이_바로_확정된다() {
            LeaveRequest 승인 = 승인된_휴가(개발팀장, LocalDate.now().plusDays(30));

            service.cancel(승인.getId(), 개발팀장.getId(), "일정 변경");

            assertThat(승인.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(승인.isAutoApproved()).isTrue();
            verify(notificationService, never()).notify(anyLong(), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                    anyString());
        }

        @Test
        void 인사관리자의_본인_신청은_부서_설정과_상관없이_자동_승인된다() {
            LeaveRequestDtos.Response res = service.create(인사관리자.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(인사관리자.getName());
            verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                    contains("자동 승인(본인 결재)"), eq(true));
        }

        @Test
        void 팀장이_아닌_인사관리자도_본인_신청은_자동_승인된다() {
            Employee 인사담당 = 직원(16L, 총무팀, Role.HR_ADMIN);

            LeaveRequestDtos.Response res = service.create(인사담당.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).isEqualTo(인사담당.getName());
        }

        @Test
        void 위에_팀장이_있는_부서의_인사관리자도_본인_신청은_자동_승인된다() {
            // 인사관리자는 누구의 신청이든 결재할 수 있어 자기 신청도 자기가 결재하게 된다
            Employee 파트_인사담당 = 직원(18L, 플랫폼파트, Role.HR_ADMIN);

            LeaveRequestDtos.Response res = service.create(파트_인사담당.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.approverName()).isEqualTo(파트_인사담당.getName());
        }

        @Test
        void 본인_신청도_승인_검사에_걸리면_결재_대기로_남는다() {
            LeaveRequest 이미_승인 = 승인된_휴가(개발팀장, TUE);
            when(requestRepository.findActiveOverlapping(개발팀장.getId(), TUE, TUE))
                    .thenReturn(List.of(), List.of(이미_승인));

            LeaveRequestDtos.Response res = service.create(개발팀장.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
        }

        @Test
        void 팀장이_위로_끝까지_없는_부서는_자동_승인_없이_인사관리자가_결재함에서_결재한다() {
            // 다른 설정이 모두 켜져 있어도 따르지 않는다
            제품개발팀.changeAutoApproval(true, true);
            경영지원팀.changeAutoApproval(true, true);

            LeaveRequestDtos.Response res = service.create(총무팀원.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
            verify(notificationService).notify(eq(11L), eq("LEAVE_REQUESTED"), anyString(), anyString(), anyString());
            when(employeeService.allEmployeeIds()).thenReturn(List.of(총무팀원.getId()));
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(requests.get(res.id())));
            assertThat(service.pendingForApprover(인사관리자.getId())).extracting(LeaveRequestDtos.Response::id)
                    .containsExactly(res.id());
        }

        @Test
        void 직속_부서_팀장이_수동이면_상위_팀장이_켜_두었어도_결재_대기이고_상위_팀장_결재함에서도_결재할_수_있다() {
            제품개발팀.changeAutoApproval(true, true); // 플랫폼파트는 꺼짐(수동)

            LeaveRequestDtos.Response res = service.create(파트원.getId(), 신청서(TUE));

            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            when(employeeService.employeeIdsInDepartments(any())).thenReturn(Set.of(파트장.getId(), 파트원.getId()));
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(requests.get(res.id())));
            assertThat(service.pendingForApprover(개발팀장.getId())).extracting(LeaveRequestDtos.Response::id)
                    .containsExactly(res.id());

            LeaveRequestDtos.Response approved = service.approve(res.id(), 개발팀장.getId());

            assertThat(approved.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(approved.autoApproved()).isFalse();
            assertThat(approved.approverName()).isEqualTo(개발팀장.getName());
        }
    }

    // --- 신청 자동 승인 ---

    @Test
    void 자동_승인하면_연차를_차감하고_캘린더에_올리며_결재자에게는_결재_요청_대신_안내를_보낸다() {
        플랫폼파트.changeAutoApproval(true, false);

        service.create(파트원.getId(), 신청서(TUE));

        assertThat(balance.getUsed()).isEqualByComparingTo("1");
        ArgumentCaptor<CalendarEvent> event = ArgumentCaptor.forClass(CalendarEvent.class);
        verify(calendarEventRepository).save(event.capture());
        assertThat(event.getValue().getCreatedBy()).isEqualTo(파트장.getId());
        verify(notificationService).notify(eq(파트원.getId()), eq("LEAVE_APPROVED"), anyString(),
                contains("자동 승인(" + 파트장.getName() + " 팀장 설정)"), eq("/my-leaves"));
        verify(notificationService).notify(eq(파트장.getId()), eq("LEAVE_APPROVED_INFO"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_SUBMITTED"), anyString(), anyString(),
                anyString());
        // 메일: 신청자에게 승인 안내(대화의 첫 메일), 팀장에게 자동 승인 안내
        assertThat(받은_메일("e13@company.com").text()).contains("자동 승인 설정에 따라 신청과 함께 승인되었습니다")
                .contains("결재 방식: 자동 승인 (" + 파트장.getName() + " 팀장 설정)");
        assertThat(받은_메일("e13@company.com").messageId()).isNotNull();
        assertThat(받은_메일("e7@company.com").text()).contains("따로 결재할 필요는 없습니다");
        verify(auditService).record(eq("auto_approve"), eq("leave-requests"), anyString(),
                contains("자동 승인(" + 파트장.getName() + " 팀장 설정)"), eq(true));
    }

    @Test
    void 꺼져_있으면_지금처럼_결재_대기로_남고_결재_요청을_보낸다() {
        LeaveRequestDtos.Response res = service.create(파트원.getId(), 신청서(TUE));

        assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(notificationService).notify(eq(파트장.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(auditService, never()).record(eq("auto_approve"), anyString(), anyString(), anyString(),
                Mockito.anyBoolean());
    }

    @Test
    void 승인_검사에_걸리면_아무것도_바꾸지_않고_결재_대기로_남기며_평소처럼_결재_요청을_보낸다() {
        플랫폼파트.changeAutoApproval(true, false);
        // 신청 검사(대기 포함)는 통과했지만 승인 검사 때 같은 날 승인된 종일 휴가가 보인다
        LeaveRequest 이미_승인 = 승인된_휴가(파트원, TUE);
        when(requestRepository.findActiveOverlapping(파트원.getId(), TUE, TUE))
                .thenReturn(List.of(), List.of(이미_승인));

        LeaveRequestDtos.Response res = service.create(파트원.getId(), 신청서(TUE));

        assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        assertThat(res.autoApproved()).isFalse();
        assertThat(res.approverName()).isNull();
        assertThat(balance.getUsed()).as("반쯤 처리되지 않음").isEqualByComparingTo("0");
        verify(calendarEventRepository, never()).save(any());
        verify(notificationService).notify(eq(파트장.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_APPROVED"), anyString(), anyString(),
                anyString());
    }

    @Test
    void 여러_날짜_묶음_신청은_건마다_자동_승인한다() {
        플랫폼파트.changeAutoApproval(true, false);

        List<LeaveRequestDtos.Response> created = service.createMany(파트원.getId(), new LeaveRequestDtos.CreateMany(
                1L, List.of(new DateSpan(TUE, TUE), new DateSpan(FRI, FRI)), "가족 여행", null, null, null, null));

        assertThat(created).hasSize(2).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(r.autoApproved()).isTrue();
        });
        assertThat(balance.getUsed()).isEqualByComparingTo("2");
        verify(calendarEventRepository, Mockito.times(2)).save(any());
        verify(auditService, Mockito.times(2)).record(eq("auto_approve"), anyString(), anyString(), anyString(),
                eq(true));
    }

    @Test
    void 사람이_승인하면_자동_승인_표시가_없다() {
        LeaveRequest 대기 = 대기_신청(파트원, TUE);

        service.approve(대기.getId(), 파트장.getId());

        assertThat(대기.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
        assertThat(대기.isAutoApproved()).isFalse();
    }

    // --- 취소 자동 승인 ---

    @Test
    void 취소_자동_승인이_켜져_있으면_취소_요청_없이_바로_확정하고_연차를_돌려준다() {
        플랫폼파트.changeAutoApproval(false, true);
        LeaveRequest 승인 = 승인된_휴가(파트원, LocalDate.now().plusDays(30));
        balance.addUsed(BigDecimal.ONE);

        LeaveRequestDtos.Response res = service.cancel(승인.getId(), 파트원.getId(), "일정 변경");

        assertThat(res.status()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(res.autoApproved()).as("취소가 자동이었다").isTrue();
        assertThat(승인.getCancelReason()).isEqualTo("일정 변경");
        assertThat(balance.getUsed()).isEqualByComparingTo("0");
        verify(calendarEventRepository).deleteByLeaveRequestId(승인.getId());
        verify(notificationService).notify(eq(파트원.getId()), eq("LEAVE_CANCEL_APPROVED"), anyString(), anyString(),
                anyString());
        verify(notificationService).notify(eq(파트장.getId()), eq("LEAVE_CANCELLED_INFO"), anyString(),
                contains("취소 자동 승인"), anyString());
        verify(notificationService, never()).notify(anyLong(), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                anyString());
        verify(auditService).record(eq("auto_approve_cancel"), eq("leave-requests"), anyString(), anyString(),
                eq(true));
    }

    @Test
    void 취소_자동_승인이_꺼져_있으면_지금처럼_취소_요청으로_남는다() {
        플랫폼파트.changeAutoApproval(true, false);
        LeaveRequest 승인 = 승인된_휴가(파트원, LocalDate.now().plusDays(30));

        service.cancel(승인.getId(), 파트원.getId(), "일정 변경");

        assertThat(승인.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
        verify(notificationService).notify(eq(파트장.getId()), eq("LEAVE_CANCEL_REQUESTED"), anyString(), anyString(),
                anyString());
    }

    @Test
    void 사람이_취소를_승인하면_자동_표시가_지워진다() {
        플랫폼파트.changeAutoApproval(true, false);
        LeaveRequestDtos.Response 자동 = service.create(파트원.getId(), 신청서(TUE));
        LeaveRequest request = requests.get(자동.id());
        request.requestCancel("변경");
        assertThat(request.isAutoApproved()).as("취소 요청 중에도 승인은 자동이었다").isTrue();

        service.approveCancellation(request.getId(), 파트장.getId());

        assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        assertThat(request.isAutoApproved()).isFalse();
    }

    // --- 켤 때 이미 들어온 결재 ---

    @Nested
    @DisplayName("켤 때 이미 들어온 결재")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 켤_때_이미_들어온_결재 {

        private final AutoApprovalScope 플랫폼파트_신청 =
                new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS);
        private final AutoApprovalScope 플랫폼파트_취소 =
                new AutoApprovalScope(3L, AutoApprovalKind.CANCELLATIONS);

        @Test
        void 켜면_결재_대기_신청이_승인되고_검사에_걸린_건은_사유와_함께_남는다() {
            LeaveRequest 통과 = 대기_신청(파트원, TUE);
            LeaveRequest 걸림 = 대기_신청(파트원, WED);
            lenient().when(requestRepository.findActiveOverlapping(파트원.getId(), WED, WED))
                    .thenReturn(List.of(승인된_휴가(파트원, WED)));
            플랫폼파트.changeAutoApproval(true, false);

            PendingResult ok = service.autoApprovePending(통과.getId(), 플랫폼파트_신청);
            PendingResult left = service.autoApprovePending(걸림.getId(), 플랫폼파트_신청);

            assertThat(ok.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(통과.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(통과.isAutoApproved()).isTrue();
            assertThat(통과.getApprover()).isSameAs(파트장);
            assertThat(left.outcome()).isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(left.reason()).startsWith(파트원.getName() + " " + WED + ": ");
            assertThat(걸림.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(balance.getUsed()).as("통과한 한 건만 차감").isEqualByComparingTo("1");
            // 같은 직원 잠금을 잡고 처리한다(L5)
            verify(requestRepository, Mockito.times(2)).lockEmployee(eq(LeaveRequestRepository.EMPLOYEE_LOCK_CLASS),
                    eq(Long.hashCode(파트원.getId())));
        }

        @Test
        void 다른_스위치를_따르는_신청이나_이미_처리된_신청은_건너뛴다() {
            LeaveRequest 하위_팀장_신청 = 대기_신청(파트장, TUE); // 제품개발팀 설정을 따른다
            LeaveRequest 이미_승인 = 승인된_휴가(파트원, WED);
            플랫폼파트.changeAutoApproval(true, false);

            assertThat(service.autoApprovePending(하위_팀장_신청.getId(), 플랫폼파트_신청).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(service.autoApprovePending(이미_승인.getId(), 플랫폼파트_신청).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(하위_팀장_신청.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        @Test
        void 부서_스위치를_켜도_자가_승인_대상의_본인_결재는_건너뛰고_하위_팀장_대기는_처리된다() {
            LeaveRequest 본인_대기 = 대기_신청(개발팀장, TUE);
            LeaveRequest 파트장_대기 = 대기_신청(파트장, WED);
            제품개발팀.changeAutoApproval(true, true);
            AutoApprovalScope 제품개발팀_신청 = new AutoApprovalScope(2L, AutoApprovalKind.REQUESTS);

            assertThat(service.autoApprovePending(본인_대기.getId(), 제품개발팀_신청).outcome())
                    .as("본인 결재는 부서 설정을 따르지 않는다").isEqualTo(PendingOutcome.SKIPPED);
            assertThat(service.autoApprovePending(파트장_대기.getId(), 제품개발팀_신청).outcome())
                    .isEqualTo(PendingOutcome.APPROVED);
            assertThat(파트장_대기.getApprover()).isSameAs(개발팀장);
        }

        @Test
        void 처리_전에_스위치가_다시_꺼졌으면_건너뛴다() {
            LeaveRequest 대기 = 대기_신청(파트원, TUE);

            assertThat(service.autoApprovePending(대기.getId(), 플랫폼파트_신청).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(대기.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        @Test
        void 취소_자동_승인을_켜면_기존_취소_요청이_확정되고_연차가_돌아오며_캘린더에서_지워진다() {
            LeaveRequest 취소요청 = 승인된_휴가(파트원, LocalDate.now().plusDays(20));
            취소요청.requestCancel("일정 변경");
            balance.addUsed(BigDecimal.ONE);
            플랫폼파트.changeAutoApproval(false, true);

            PendingResult result = service.autoApprovePending(취소요청.getId(), 플랫폼파트_취소);

            assertThat(result.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(취소요청.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(취소요청.isAutoApproved()).isTrue();
            assertThat(취소요청.getCancelReason()).isEqualTo("일정 변경");
            assertThat(balance.getUsed()).isEqualByComparingTo("0");
            verify(calendarEventRepository).deleteByLeaveRequestId(취소요청.getId());
        }

        @Test
        void 이미_시작한_휴가의_취소_요청은_확정하지_않고_사유와_함께_사람이_처리하도록_남긴다() {
            LeaveRequest 어제_시작 = 승인된_휴가(파트원, LocalDate.now().minusDays(1));
            어제_시작.requestCancel("병원 일정 취소");
            LeaveRequest 오늘_시작 = 승인된_휴가(파트원, LocalDate.now());
            오늘_시작.requestCancel("출근함");
            balance.addUsed(new BigDecimal("2"));
            플랫폼파트.changeAutoApproval(false, true);

            PendingResult 어제 = service.autoApprovePending(어제_시작.getId(), 플랫폼파트_취소);
            PendingResult 오늘 = service.autoApprovePending(오늘_시작.getId(), 플랫폼파트_취소);

            assertThat(어제.outcome()).isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(오늘.outcome()).as("시작일이 오늘이어도 이미 시작").isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(어제.reason()).isEqualTo(파트원.getName() + " " + LocalDate.now().minusDays(1)
                    + ": 이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다.");
            assertThat(어제_시작.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(오늘_시작.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            assertThat(balance.getUsed()).isEqualByComparingTo("2");
            verify(calendarEventRepository, never()).deleteByLeaveRequestId(anyLong());
        }

        @Test
        void 날짜가_지난_결재_대기_신청은_승인하지_않고_자동_취소하며_신청자에게_알린다() {
            LocalDate 어제 = LocalDate.now().minusDays(1);
            LeaveRequest 지난_대기 = 대기_신청(파트원, 어제);
            LeaveRequest 오늘_대기 = 대기_신청(파트원, LocalDate.now());
            플랫폼파트.changeAutoApproval(true, false);

            PendingResult 지난 = service.autoApprovePending(지난_대기.getId(), 플랫폼파트_신청);
            PendingResult 오늘 = service.autoApprovePending(오늘_대기.getId(), 플랫폼파트_신청);

            assertThat(지난.outcome()).isEqualTo(PendingOutcome.EXPIRED);
            assertThat(지난_대기.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(지난_대기.getCancelReason()).isEqualTo("신청한 날짜가 지나 자동 취소되었습니다.");
            assertThat(지난_대기.isAutoApproved()).isFalse();
            assertThat(오늘.outcome()).as("시작일이 오늘이면 아직 지나지 않았다").isEqualTo(PendingOutcome.APPROVED);
            assertThat(balance.getUsed()).as("지난 건은 차감하지 않음").isEqualByComparingTo("1");
            verify(notificationService).notify(eq(파트원.getId()), eq("LEAVE_EXPIRED"), eq("휴가 신청이 자동 취소되었습니다."),
                    contains("신청한 날짜가 지나 자동 취소되었습니다."), eq("/my-leaves"));
            assertThat(받은_메일("e13@company.com").text())
                    .contains("결재 전에 신청한 날짜가 지나 자동으로 취소되었습니다")
                    .contains("처리자: 자동 취소 (" + 파트장.getName() + " 팀장 설정)")
                    .contains("취소 사유: 신청한 날짜가 지나 자동 취소되었습니다.");
            verify(auditService).record(eq("auto_expire"), eq("leave-requests"), eq(String.valueOf(지난_대기.getId())),
                    contains("날짜 지나 자동 취소(" + 파트장.getName() + " 팀장 설정)"), eq(true));
        }

        @Test
        void 취소_자동_승인이_꺼져_있으면_취소_요청은_그대로다() {
            LeaveRequest 취소요청 = 승인된_휴가(파트원, LocalDate.now().plusDays(20));
            취소요청.requestCancel("일정 변경");
            플랫폼파트.changeAutoApproval(true, false);

            assertThat(service.autoApprovePending(취소요청.getId(), 플랫폼파트_취소).outcome())
                    .isEqualTo(PendingOutcome.SKIPPED);
            assertThat(취소요청.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            verify(calendarEventRepository, never()).deleteByLeaveRequestId(anyLong());
        }

        @Test
        void 처리할_대상은_스위치_종류에_맞는_상태만_고른다() {
            when(employeeService.employeeIdsInDepartments(Set.of(3L))).thenReturn(Set.of(파트장.getId(), 파트원.getId()));
            LeaveRequest 대기 = 대기_신청(파트원, TUE);
            when(requestRepository.findForApproval(any(), eq(java.util.EnumSet.of(LeaveRequestStatus.PENDING))))
                    .thenReturn(List.of(대기));

            assertThat(service.pendingIdsFor(플랫폼파트_신청)).containsExactly(대기.getId());
            verify(requestRepository).findForApproval(eq(Set.of(파트장.getId(), 파트원.getId())),
                    eq(java.util.EnumSet.of(LeaveRequestStatus.PENDING)));
        }
    }

    // --- 기동 때 본인 결재 정리(2026-10-21) ---

    @Nested
    @DisplayName("기동 때 본인 결재 정리")
    @DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
    class 기동_때_본인_결재_정리 {

        @Test
        void 대상은_자가_승인할_수_있는_사람의_결재_대기와_취소_요청뿐이다() {
            LeaveRequest 팀장_대기 = 대기_신청(개발팀장, TUE);
            LeaveRequest 인사_취소요청 = 승인된_휴가(인사관리자, LocalDate.now().plusDays(10));
            인사_취소요청.requestCancel("변경");
            LeaveRequest 사원_대기 = 대기_신청(파트원, WED);
            LeaveRequest 파트장_대기 = 대기_신청(파트장, FRI);
            when(requestRepository.findByStatusIn(any()))
                    .thenReturn(List.of(팀장_대기, 인사_취소요청, 사원_대기, 파트장_대기));

            assertThat(service.waitingIdsForOwnApproval())
                    .containsExactlyInAnyOrder(팀장_대기.getId(), 인사_취소요청.getId());
        }

        @Test
        void 결재_대기는_자동_승인하고_날짜가_지난_것은_자동_취소하며_취소_요청은_확정한다() {
            LeaveRequest 앞날 = 대기_신청(개발팀장, TUE);
            LeaveRequest 지난날 = 대기_신청(개발팀장, LocalDate.now().minusDays(2));
            LeaveRequest 취소요청 = 승인된_휴가(인사관리자, LocalDate.now().plusDays(10));
            취소요청.requestCancel("변경");

            assertThat(service.autoApproveOwnWaiting(앞날.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(service.autoApproveOwnWaiting(지난날.getId()).outcome()).isEqualTo(PendingOutcome.EXPIRED);
            assertThat(service.autoApproveOwnWaiting(취소요청.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);

            assertThat(앞날.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(앞날.getApprover()).isSameAs(개발팀장);
            assertThat(지난날.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(지난날.getCancelReason()).isEqualTo(LeaveRequestService.EXPIRED_REASON);
            assertThat(취소요청.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
        }

        @Test
        void 이미_시작한_휴가의_취소_요청도_본인_결재면_확정하고_두_번_불러도_처리된_건은_건너뛴다() {
            // 2026-10-21: 본인 결재는 어차피 본인이 처리하므로 지난 휴가의 취소 요청도 확정(팀원 취소 요청은 남김)
            LeaveRequest 지난주 = 승인된_휴가(개발팀장, LocalDate.now().minusDays(5));
            지난주.requestCancel("출근함");
            balance.addUsed(BigDecimal.ONE);

            assertThat(service.autoApproveOwnWaiting(지난주.getId()).outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(지난주.getStatus()).isEqualTo(LeaveRequestStatus.CANCELLED);
            assertThat(지난주.isAutoApproved()).isTrue();
            assertThat(balance.getUsed()).as("연차 복구").isEqualByComparingTo("0");
            verify(calendarEventRepository).deleteByLeaveRequestId(지난주.getId());
            assertThat(service.autoApproveOwnWaiting(지난주.getId()).outcome()).as("두 번째").isEqualTo(PendingOutcome.SKIPPED);
        }

        @Test
        void 자가_승인_대상이_아니면_건너뛴다() {
            LeaveRequest 사원_대기 = 대기_신청(파트원, TUE);
            플랫폼파트.changeAutoApproval(true, true);

            assertThat(service.autoApproveOwnWaiting(사원_대기.getId()).outcome()).isEqualTo(PendingOutcome.SKIPPED);
            assertThat(사원_대기.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    // --- helpers ---

    private LeaveMail 받은_메일(String to) {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, Mockito.atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream()
                .filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast)
                .filter(m -> m.to().contains(to))
                .findFirst().orElseThrow();
    }

    private Department 부서(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    private Employee 직원(Long id, Department department, Role role) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role)
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    private LeaveRequest 대기_신청(Employee employee, LocalDate day) {
        LeaveRequest request = new LeaveRequest(employee, 연차, day, day, BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
        long id = 1000L + requests.size();
        ReflectionTestUtils.setField(request, "id", id);
        requests.put(id, request);
        return request;
    }

    private LeaveRequest 승인된_휴가(Employee employee, LocalDate day) {
        LeaveRequest request = 대기_신청(employee, day);
        request.approve(인사관리자, Instant.now());
        return request;
    }

    private static LeaveRequestDtos.Create 신청서(LocalDate day) {
        return new LeaveRequestDtos.Create(1L, day, day, "사유");
    }
}
