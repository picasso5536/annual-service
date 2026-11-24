package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 팀장의 결재·조회 범위와 자가 승인(본인 결재) 범위.
 * <ul>
 *   <li>여러 팀을 맡은 팀장의 휴가를 그 아래 중간 팀장이 결재·조회하지 못한다: 팀장의 담당 범위에서 그 팀장보다 위에 있는
 *       사람(맡은 부서의 상위 부서 가운데 범위 밖 부서의 팀장)을 뺀다. 승인·반려·취소 결재, 잔액·상세 조회, 결재함, 종류 가림이
 *       모두 같은 판단({@code LeadScope})을 쓴다(docs/decisions/2026-10-28-security-review.md M2)</li>
 *   <li>본인 결재(자동 승인)는 최상위 부서(부모 없는 부서)의 팀장 본인과 인사관리자·시스템 관리자만. 최상위가 아닌 부서의 팀장은
 *       위로 끝까지 결재할 팀장이 없어도(최상위 팀장 공석·퇴사·관리 전용 계정) 결재 대기로 두고 인사관리자가 결재한다.
 *       중간 부서만 비면 지금처럼 위로 올라가 처음 만나는 재직 팀장이 결재한다(같은 문서 L8, 사용자 결정 2026-10-28,
 *       docs/policy/policy-overview.md 6장 "결재")</li>
 * </ul>
 * 조직: 회사(최상위, 대표) ⊃ 연구소(연구소장) ⊃ 플랫폼실(실장) ⊃ 개발1파트(연구소장이 함께 맡음), 개발2파트(파트장).
 * 회사 ⊃ 경영지원팀(부서장 없음, 인사관리자 소속). 연구소장은 연구소·개발1파트 두 곳에 소속된다(팀장은 맡은 부서 모두에 소속).
 * 직원: 플랫폼실원(플랫폼실), 개발1파트원(개발1파트), 연구소원(연구소). 날짜: TUE = 2027-05-04(앞날 근무일).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀장 결재·조회 범위와 본인 결재")
class LeaveRequestServiceLeadScopeTest {

    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);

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

    private Department company;
    private Department lab;
    private Department platformOffice;
    private Department dev1Part;
    private Department dev2Part;
    private Department supportTeam;

    private Employee admin;
    private Employee ceo;
    private Employee labHead;
    private Employee officeHead;
    private Employee partLead;
    private Employee officeStaff;
    private Employee dev1PartMember;
    private Employee labStaff;
    private Employee hrAdmin;

    // 공통 준비: 위 조직도와 직원, 부서장·하위 부서 조회, 활성 관리자(admin·인사관리자), 잔액(당겨쓰기 넉넉히), 저장 때 id 부여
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

        company = department(1L, "회사", null);
        lab = department(2L, "연구소", company);
        platformOffice = department(3L, "플랫폼실", lab);
        dev1Part = department(4L, "개발1파트", platformOffice);
        dev2Part = department(5L, "개발2파트", platformOffice);
        supportTeam = department(6L, "경영지원팀", company);

        admin = employee(100L, company, Role.SYSTEM_ADMIN);
        ReflectionTestUtils.setField(admin, "systemAccount", true);
        ceo = employee(101L, company, Role.TEAM_LEAD);
        labHead = employee(102L, lab, Role.TEAM_LEAD);
        officeHead = employee(103L, platformOffice, Role.TEAM_LEAD);
        partLead = employee(104L, dev2Part, Role.TEAM_LEAD);
        officeStaff = employee(105L, platformOffice, Role.EMPLOYEE);
        dev1PartMember = employee(106L, dev1Part, Role.EMPLOYEE);
        labStaff = employee(107L, lab, Role.EMPLOYEE);
        hrAdmin = employee(110L, supportTeam, Role.HR_ADMIN);

        company.assignLead(ceo);
        lab.assignLead(labHead);
        dev1Part.assignLead(labHead); // 연구소장이 손자 팀도 함께 맡는다 → 개발1파트에도 소속
        platformOffice.assignLead(officeHead);
        dev2Part.assignLead(partLead);
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(101L)).thenReturn(List.of(company));
        lenient().when(departmentRepository.findByLeadId(102L)).thenReturn(List.of(lab, dev1Part));
        lenient().when(departmentRepository.findByLeadId(103L)).thenReturn(List.of(platformOffice));
        lenient().when(departmentRepository.findByLeadId(104L)).thenReturn(List.of(dev2Part));
        lenient().when(departmentRepository.findSubtreeIds(1L)).thenReturn(List.of(1L, 2L, 3L, 4L, 5L, 6L));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L, 4L, 5L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L, 5L));
        lenient().when(departmentRepository.findSubtreeIds(4L)).thenReturn(List.of(4L));
        lenient().when(departmentRepository.findSubtreeIds(5L)).thenReturn(List.of(5L));
        lenient().when(departmentRepository.findSubtreeIds(6L)).thenReturn(List.of(6L));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(100L, 110L));
        // 부서 소속 직원 조회는 실제처럼 동시 소속(팀장 줄)까지 본다
        lenient().when(employeeService.employeeIdsInDepartments(any())).thenAnswer(inv -> {
            Collection<Long> deptIds = inv.getArgument(0);
            return employees.values().stream().filter(e -> e.belongsToAny(deptIds)).map(Employee::getId)
                    .collect(java.util.stream.Collectors.toSet());
        });
        lenient().when(requestRepository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(requests.get(inv.<Long>getArgument(0))));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(policy.isAllowNegative()).thenReturn(true);
        // 잔액이 이 테스트의 관심사가 아니라 당겨쓰기 상한을 넉넉히 둔다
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

    // --- M2: 위에 있는 팀장은 중간 팀장의 범위에서 빠진다 ---

    @Nested
    @DisplayName("여러 팀을 맡은 상위 팀장은 그 아래 중간 팀장의 범위에서 빠진다(M2)")
    class ExcludeUpperLead {

        // M2 의 본래 사례: 연구소장이 손자 팀(개발1파트)에도 소속되어 플랫폼실장이 연구소장의 휴가를 승인·반려할 수 있었다.
        @Test
        @DisplayName("중간 팀장은 손자 팀을 함께 맡은 상위 팀장의 신청을 승인도 반려도 못 한다")
        void middleLeadCannotApproveOrRejectUpperLeadRequest() {
            // given: 연구소장 본인의 결재 대기
            LeaveRequest request = pendingRequest(labHead);

            // when & then: 플랫폼실장의 승인·반려는 결재 권한 없음
            assertNoApprovalPermission(() -> service.approve(request.getId(), officeHead.getId()));
            assertNoApprovalPermission(() -> service.reject(request.getId(), officeHead.getId(), "사유"));
            // then: 결재 대기 그대로
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 취소 결재도 같은 판단을 쓴다: 위 팀장의 취소 요청을 아래 팀장이 확정·반려하면 안 된다.
        @Test
        @DisplayName("중간 팀장은 상위 팀장의 취소 요청도 승인도 반려도 못 한다")
        void middleLeadCannotApproveOrRejectUpperLeadCancelRequest() {
            // given: 연구소장의 승인된 휴가(50일 뒤)를 취소 요청 중
            LeaveRequest request = cancelRequest(labHead);

            // when & then: 플랫폼실장의 취소 승인·반려는 결재 권한 없음
            assertNoApprovalPermission(() -> service.approveCancellation(request.getId(), officeHead.getId()));
            assertNoApprovalPermission(() -> service.rejectCancellation(request.getId(), officeHead.getId(), "사유"));
            // then: 취소 요청 그대로
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
        }

        // 잔액·상세 조회(assertCanViewEmployeeData)도 결재와 같은 범위다: 위 팀장의 잔액은 볼 수 없다.
        @Test
        @DisplayName("중간 팀장은 상위 팀장의 잔액과 상세를 볼 수 없다")
        void middleLeadCannotViewUpperLeadBalanceOrDetail() {
            // when & then: 플랫폼실장이 연구소장 데이터를 보면 FORBIDDEN
            assertThatThrownBy(() -> service.assertCanViewEmployeeData(officeHead.getId(), labHead.getId()))
                    .isInstanceOfSatisfying(BusinessException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        }

        // 결재함 목록: 위 팀장을 대상에서 아예 빼서 조회한다(진짜 팀원·하위 팀장 건은 그대로 보인다).
        @Test
        @DisplayName("중간 팀장의 결재함에는 상위 팀장 신청이 없고 팀원과 하위 팀장 신청은 보인다")
        void middleLeadInboxHidesUpperLeadButShowsMembersAndSubLeads() {
            // given: 연구소장·개발1파트원·파트장·플랫폼실원의 결재 대기
            LeaveRequest upperLeadRequest = pendingRequest(labHead);
            LeaveRequest grandchildMemberRequest = pendingRequest(dev1PartMember);
            LeaveRequest childLeadRequest = pendingRequest(partLead);
            LeaveRequest memberRequest = pendingRequest(officeStaff);
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(upperLeadRequest, grandchildMemberRequest, childLeadRequest, memberRequest));

            // when: 플랫폼실장의 결재함
            List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(officeHead.getId());

            // then: 연구소장 건은 없고 나머지 셋은 보인다
            assertThat(inbox).extracting(LeaveRequestDtos.Response::id)
                    .containsExactlyInAnyOrder(grandchildMemberRequest.getId(), childLeadRequest.getId(), memberRequest.getId());
            // then: 조회 대상 직원에도 연구소장이 없다(플랫폼실·개발1파트·개발2파트 소속에서 위 팀장을 뺀 사람)
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Collection<Long>> targets = ArgumentCaptor.forClass(Collection.class);
            verify(requestRepository).findForApproval(targets.capture(), any());
            assertThat(targets.getValue()).containsExactlyInAnyOrder(
                    officeHead.getId(), partLead.getId(), officeStaff.getId(), dev1PartMember.getId());
        }

        // "동료에게 종류 숨기기" 판단도 담당 범위를 쓴다: 위 팀장의 병가·경조사 종류를 아래 팀장이 보면 안 된다.
        @Test
        @DisplayName("중간 팀장에게는 상위 팀장의 숨긴 휴가 종류가 가려진다")
        void middleLeadSeesUpperLeadHiddenLeaveTypeMasked() {
            // given: 동료에게 숨기는 종류(병가)로 낸 연구소장·개발1파트원의 휴가
            LeaveType sick = new LeaveType("SICK", "병가", new BigDecimal("1.0"), true, false, false, "#111", 2)
                    .hideFromCoworkers(true);
            LeaveRequest upperLeadRequest = oneDayRequest(labHead, sick);
            LeaveRequest memberRequest = oneDayRequest(dev1PartMember, sick);

            // when: 플랫폼실장의 종류 판단기
            Predicate<LeaveRequest> visible = service.leaveTypeVisibility(officeHead.getId());

            // then: 연구소장 건은 가리고, 맡은 팀원 건은 보인다
            assertThat(visible.test(upperLeadRequest)).isFalse();
            assertThat(visible.test(memberRequest)).isTrue();
        }

        // 고친 뒤에도 중간 팀장이 맡은 진짜 팀원(손자 팀 포함)과 하위 팀장은 그대로 결재·조회한다(빼는 범위가 넓어지지 않게).
        @Test
        @DisplayName("중간 팀장은 맡은 팀원과 하위 팀장을 그대로 결재하고 조회한다")
        void middleLeadStillApprovesAndViewsMembersAndSubLeads() {
            // given: 플랫폼실원·개발1파트원·파트장의 결재 대기
            LeaveRequest memberRequest = pendingRequest(officeStaff);
            LeaveRequest grandchildMemberRequest = pendingRequest(dev1PartMember);
            LeaveRequest childLeadRequest = pendingRequest(partLead);

            // when: 플랫폼실장이 셋 다 승인
            service.approve(memberRequest.getId(), officeHead.getId());
            service.approve(grandchildMemberRequest.getId(), officeHead.getId());
            service.approve(childLeadRequest.getId(), officeHead.getId());

            // then: 모두 승인, 세 사람의 데이터도 볼 수 있다
            assertThat(List.of(memberRequest, grandchildMemberRequest, childLeadRequest)).extracting(LeaveRequest::getStatus)
                    .containsOnly(LeaveRequestStatus.APPROVED);
            for (Employee e : List.of(officeStaff, dev1PartMember, partLead)) {
                assertThatCode(() -> service.assertCanViewEmployeeData(officeHead.getId(), e.getId()))
                        .doesNotThrowAnyException();
            }
        }

        // 연구소장 줄기의 정상 결재: 연구소장은 아래 플랫폼실장(맡은 연구소의 하위 부서 팀장)을 그대로 결재한다.
        // 손자 팀을 함께 맡아 플랫폼실이 "맡은 부서의 상위 부서"가 되어도, 플랫폼실은 연구소 범위 안이라 빼지 않는다.
        @Test
        @DisplayName("상위 팀장은 아래 중간 팀장과 손자 팀원을 그대로 결재한다")
        void upperLeadApprovesMiddleLeadAndGrandchildMembers() {
            // given: 플랫폼실장·개발1파트원의 결재 대기
            LeaveRequest midLeadRequest = pendingRequest(officeHead);
            LeaveRequest grandchildMemberRequest = pendingRequest(dev1PartMember);

            // when: 연구소장이 둘 다 승인
            service.approve(midLeadRequest.getId(), labHead.getId());
            service.approve(grandchildMemberRequest.getId(), labHead.getId());

            // then: 둘 다 승인, 플랫폼실장의 결재 경로는 연구소장
            assertThat(midLeadRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(grandchildMemberRequest.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(service.approvalRoute(officeHead.getId()))
                    .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, labHead.getName()));
        }

        // 연구소장 본인의 신청은 대표 소속 줄기로 위(대표)에게 간다. 대표는 결재·조회할 수 있다.
        @Test
        @DisplayName("상위 팀장의 신청은 그 위 대표가 결재한다")
        void upperLeadRequestIsApprovedByLeadAbove() {
            // given: 연구소장 본인의 결재 대기
            LeaveRequest request = pendingRequest(labHead);

            // when: 대표가 승인
            service.approve(request.getId(), ceo.getId());

            // then: 승인, 결재 경로는 대표, 대표는 연구소장 데이터를 볼 수 있다
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(service.approvalRoute(labHead.getId()))
                    .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, ceo.getName()));
            assertThatCode(() -> service.assertCanViewEmployeeData(ceo.getId(), labHead.getId()))
                    .doesNotThrowAnyException();
        }

        // 팀 › 팀원 현황의 "결재 대기 N건"은 맡은 범위 팀원의 대기 신청을 세고 결재 대기 화면으로 잇는다. 결재 요청 알림은
        // 하위 팀장에게 가더라도, 상위 팀장도 같은 범위(LeadScope)로 결재할 수 있어 결재 대기 화면에 그 신청이 있어야 한다.
        @Test
        @DisplayName("하위 팀장이 결재 팀장인 팀원의 신청도 상위 팀장의 결재 대기에 있다")
        void upperLeadInboxHasRequestsRoutedToSubLead() {
            // given: 결재 경로가 플랫폼실장인 플랫폼실원·개발2파트장의 결재 대기
            LeaveRequest staffRequest = pendingRequest(officeStaff);
            LeaveRequest subLeadRequest = pendingRequest(partLead);
            when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(staffRequest, subLeadRequest));
            assertThat(service.approvalRoute(officeStaff.getId()))
                    .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, officeHead.getName()));

            // when: 연구소장의 결재 대기 목록
            List<LeaveRequestDtos.Response> inbox = service.pendingForApprover(labHead.getId());

            // then: 두 건 모두 연구소장의 결재 대기에 있다
            assertThat(inbox).extracting(LeaveRequestDtos.Response::id)
                    .containsExactlyInAnyOrder(staffRequest.getId(), subLeadRequest.getId());
        }
    }

    // --- L8: 본인 결재는 최상위 부서 팀장만 ---

    @Nested
    @DisplayName("본인 결재는 최상위 부서 팀장과 인사관리자만(L8)")
    class OnlyTopLeadSelfApproves {

        // 최상위 부서(회사) 팀장의 본인 신청은 지금처럼 늘 자동 승인(본인 결재)이다.
        @Test
        @DisplayName("최상위 부서 팀장의 본인 신청은 자동 승인된다")
        void topDepartmentLeadOwnRequestIsAutoApproved() {
            // when: 대표가 본인 신청
            LeaveRequestDtos.Response res = service.create(ceo.getId(), createRequest());

            // then: 승인, 자동 표시, 결재 경로 SELF, 본인 신청 늘 자동 안내
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(service.approvalRoute(ceo.getId()).approverKind()).isEqualTo(ApproverKind.SELF);
            assertThat(service.ownLeaveAutoApproved(ceo.getId())).isTrue();
        }

        // 중간 부서(연구소) 팀장만 비면 바뀌지 않는다: 위로 올라가 처음 만나는 재직 팀장(대표)이 결재한다.
        @Test
        @DisplayName("중간 부서 팀장만 비면 그 위 최상위 팀장이 결재한다")
        void vacantMiddleLeadPassesApprovalToTopLead() {
            // given: 연구소 팀장 자리를 비움(연구소장은 개발1파트만 맡음)
            lab.assignLead(null);
            lenient().when(departmentRepository.findByLeadId(102L)).thenReturn(List.of(dev1Part));

            // when: 플랫폼실장이 신청
            LeaveRequestDtos.Response res = service.create(officeHead.getId(), createRequest());

            // then: 결재 대기, 결재 경로와 결재 요청 알림은 대표
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(service.approvalRoute(officeHead.getId()))
                    .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.LEAD, ceo.getName()));
            verify(notificationService).notify(eq(ceo.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                    anyString());
        }

        // L8 본래 사례: 최상위 팀장 자리가 비면 하위 팀장(연구소장)이 본인 휴가를 늘 자동 승인했다. 이제 사원처럼 인사관리자 결재.
        @Test
        @DisplayName("최상위 팀장이 공석이면 하위 팀장의 신청은 인사관리자 결재 대기가 된다")
        void vacantTopLeadSendsSubLeadRequestToHr() {
            // given: 회사 팀장 자리를 비움
            company.assignLead(null);

            // when: 연구소장이 본인 신청
            LeaveRequestDtos.Response res = service.create(labHead.getId(), createRequest());

            // then: 결재 대기(자동 아님), 결재 경로는 인사관리자, 본인 신청 늘 자동 안내 없음
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(res.autoApproved()).isFalse();
            assertThat(service.approvalRoute(labHead.getId()))
                    .isEqualTo(new LeaveRequestDtos.ApprovalRoute(ApproverKind.HR, null));
            assertThat(service.ownLeaveAutoApproved(labHead.getId())).isFalse();
            // then: 결재 요청 알림은 같은 처지의 사원처럼 인사관리자에게, 본인에게는 가지 않는다
            verify(notificationService).notify(eq(hrAdmin.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                    anyString());
            verify(notificationService, never()).notify(eq(labHead.getId()), eq("LEAVE_REQUESTED"), anyString(),
                    anyString(), anyString());
        }

        // 공석인 동안 하위 팀장은 본인 신청을 스스로 승인할 수 없고, 인사관리자는 결재할 수 있다(결재함에서 처리).
        @Test
        @DisplayName("최상위 팀장이 공석이면 하위 팀장은 본인 신청을 승인할 수 없고 인사관리자가 승인한다")
        void vacantTopLeadSubLeadCannotSelfApproveHrApproves() {
            // given: 회사 팀장 공석, 연구소장 본인의 결재 대기
            company.assignLead(null);
            LeaveRequest request = pendingRequest(labHead);

            // when & then: 본인 승인은 결재 권한 없음
            assertNoApprovalPermission(() -> service.approve(request.getId(), labHead.getId()));
            // when: 인사관리자가 승인
            service.approve(request.getId(), hrAdmin.getId());
            // then: 승인, 처리자 인사관리자
            assertThat(request.getStatus()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(request.getApprover()).isSameAs(hrAdmin);
        }

        // 재직 중이 아닌 최상위 팀장은 결재자가 아니다(공석과 같음): 하위 팀장의 본인 신청은 인사관리자 결재 대기.
        // 퇴사 처리는 팀장 자리를 비우므로 정상 흐름에선 생기지 않지만, 팀장 행이 남은 퇴사자에게 결재가 가면 멈춘다.
        @Test
        @DisplayName("최상위 팀장 자리에 퇴사자가 남아 있으면 하위 팀장의 신청은 인사관리자 결재 대기가 된다")
        void resignedTopLeadSendsSubLeadRequestToHr() {
            // given: 대표가 회사 팀장 행이 남은 채 퇴사 상태
            ceo.resign(LocalDate.now(TestClock.CLOCK).minusDays(1));

            // when: 연구소장이 본인 신청
            LeaveRequestDtos.Response res = service.create(labHead.getId(), createRequest());

            // then: 결재 대기, 결재 경로 인사관리자
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(service.approvalRoute(labHead.getId()).approverKind()).isEqualTo(ApproverKind.HR);
        }

        // 최상위 부서 팀장 자리에 관리 전용 계정(admin)이 있으면 결재 팀장으로 보지 않는다: 하위 팀장은 인사관리자 결재 대기.
        @Test
        @DisplayName("최상위 팀장이 관리 전용 계정이면 하위 팀장의 신청은 인사관리자 결재 대기가 된다")
        void topLeadSystemAccountSendsSubLeadRequestToHr() {
            // given: 회사 팀장 자리에 admin
            company.assignLead(admin);

            // when: 연구소장이 본인 신청
            LeaveRequestDtos.Response res = service.create(labHead.getId(), createRequest());

            // then: 결재 대기, 결재 경로 인사관리자
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            assertThat(service.approvalRoute(labHead.getId()).approverKind()).isEqualTo(ApproverKind.HR);
        }

        // 취소도 같은 판단: 공석 동안 하위 팀장의 본인 취소는 바로 확정되지 않고 인사관리자에게 취소 요청이 간다.
        @Test
        @DisplayName("최상위 팀장이 공석이면 하위 팀장의 본인 취소는 취소 요청으로 인사관리자에게 간다")
        void vacantTopLeadSubLeadCancelGoesToHrAsCancelRequest() {
            // given: 회사 팀장 공석, 연구소장의 30일 뒤 승인 휴가
            company.assignLead(null);
            LeaveRequest approvedRequest = approvedLeave(labHead, LocalDate.now(TestClock.CLOCK).plusDays(30));

            // when: 연구소장이 본인 취소
            service.cancel(approvedRequest.getId(), labHead.getId(), "일정 변경");

            // then: 취소 요청 중, 인사관리자에게 취소 요청 알림
            assertThat(approvedRequest.getStatus()).isEqualTo(LeaveRequestStatus.CANCEL_REQUESTED);
            verify(notificationService).notify(eq(hrAdmin.getId()), eq("LEAVE_CANCEL_REQUESTED"), anyString(),
                    anyString(), anyString());
        }

        // 서버가 뜰 때 정리하는 본인 결재 대상에도 같은 판단: 최상위 팀장 것은 넣고, 하위 팀장의 대기는 넣지 않는다(공석이 돼도).
        @Test
        @DisplayName("기동 때 본인 결재 정리는 최상위 부서 팀장 것만 고른다")
        void startupSelfApprovalCleanupPicksOnlyTopDepartmentLeads() {
            // given: 대표의 결재 대기, 연구소장의 결재 대기
            LeaveRequest ceoPending = pendingRequest(ceo);
            LeaveRequest labHeadPending = pendingRequest(labHead);
            when(requestRepository.findByStatusIn(any())).thenReturn(List.of(ceoPending, labHeadPending));

            // when & then: 대표 건만 대상
            assertThat(service.waitingIdsForOwnApproval()).containsExactly(ceoPending.getId());
            // given: 회사 팀장도 비움(대표는 이제 어느 부서도 맡지 않는다)
            company.assignLead(null);
            when(departmentRepository.findByLeadId(101L)).thenReturn(List.of());
            // when & then: 대표 건은 빠지고 연구소장 건도 여전히 대상이 아니라 아무것도 없다
            assertThat(service.waitingIdsForOwnApproval()).isEmpty();
        }
    }

    // --- helpers ---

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

    /** TUE 하루짜리 연차 결재 대기 */
    private LeaveRequest pendingRequest(Employee employee) {
        return oneDayRequest(employee, annual);
    }

    /** TUE 하루짜리 결재 대기 */
    private LeaveRequest oneDayRequest(Employee employee, LeaveType type) {
        LeaveRequest request = new LeaveRequest(employee, type, TUE, TUE, BigDecimal.ONE, BigDecimal.ONE, 2027, "사유");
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
    private LeaveRequest cancelRequest(Employee employee) {
        LeaveRequest request = approvedLeave(employee, LocalDate.now(TestClock.CLOCK).plusDays(50));
        request.requestCancel("변경");
        return request;
    }

    // 05-04 연차 1일 신청서
    private static LeaveRequestDtos.Create createRequest() {
        return new LeaveRequestDtos.Create(1L, TUE, TUE, "사유");
    }

    // 결재 권한 없음(LEAVE_NO_APPROVAL_PERMISSION)으로 거부되는지 확인
    private static void assertNoApprovalPermission(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_NO_APPROVAL_PERMISSION));
    }
}
