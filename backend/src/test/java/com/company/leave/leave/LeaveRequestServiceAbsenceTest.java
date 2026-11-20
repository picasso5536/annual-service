package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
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

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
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
import com.company.leave.leave.accrual.ServiceAwardLookup;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직과 휴가(docs/decisions/2026-11-17-leave-of-absence.md 결정 7).
 * <ul>
 *   <li>확정(승인)된 휴직 기간과 하루라도 겹치는 휴가는 신청·미리보기·인사관리자 강제 등록 모두 막는다. 안내에 휴직 기간을 넣는다.
 *       결재 대기 휴직 기간도 막는다(2026-11-20 점검 L5, 안내가 다르다). 맞닿는 날(휴직 시작 전날)과 반려된 휴직은 막지 않는다</li>
 *   <li>휴직 중인 팀장은 공석으로 본다: 결재 요청은 윗 부서 팀장(끝까지 없으면 인사관리자)에게 가고, 자동 승인도 결재가 실제로
 *       간 부서의 설정을 따른다. 휴직이 어제 끝났으면 다시 그 팀장이 결재한다. 최상위 팀장이 휴직 중이면 팀 설정의 공석 줄이 된다</li>
 * </ul>
 * 고정 오늘은 2026-10-21(수, {@link TestClock}). 휴직 기록은 메모리 목록({@link AbsenceFixtures})으로 저장소 조회 규칙대로 찾는다.
 * <p>조직: 회사(최상위, 대표) ⊃ 본부(본부장) ⊃ 개발팀(개발팀장). 직원: 개발팀원, 인사관리자(회사 소속).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴직과 휴가: 신청 막기·휴직 중인 팀장")
class LeaveRequestServiceAbsenceTest {

    /** 11-02(월) ~ 11-03(화)는 근무일. 휴직은 11-03(화)부터 */
    private static final LocalDate MON_NOV_2 = LocalDate.of(2026, 11, 2);
    private static final LocalDate TUE_NOV_3 = LocalDate.of(2026, 11, 3);
    private static final LocalDate ABSENCE_END = LocalDate.of(2026, 11, 30);
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);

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
    private final List<LeaveOfAbsence> absences = new ArrayList<>();
    private final LeaveBalance balance = new LeaveBalance(0L, 2026);

    private Department company;
    private Department division;
    private Department devTeam;
    private Employee ceo;
    private Employee divisionHead;
    private Employee devLead;
    private Employee devMember;
    private Employee hrAdmin;

    // 공통 준비: 위 조직도와 직원, 고정 오늘로 휴직을 판단하는 휴가 서비스, 잔액(당겨쓰기 넉넉히), 저장 때 id 부여
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher,
                        new AccountMailProperties("noreply@company.com", "http://localhost:5173"), null, null),
                auditService, AbsenceFixtures.lookup(absences, TestClock.CLOCK), TestClock.CLOCK);

        company = department(1L, "회사", null);
        division = department(2L, "본부", company);
        devTeam = department(3L, "개발팀", division);
        ceo = employee(101L, company, Role.TEAM_LEAD);
        divisionHead = employee(102L, division, Role.TEAM_LEAD);
        devLead = employee(103L, devTeam, Role.TEAM_LEAD);
        devMember = employee(104L, devTeam, Role.EMPLOYEE);
        hrAdmin = employee(110L, company, Role.HR_ADMIN);
        company.assignLead(ceo);
        division.assignLead(divisionHead);
        devTeam.assignLead(devLead);

        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(101L)).thenReturn(List.of(company));
        lenient().when(departmentRepository.findByLeadId(102L)).thenReturn(List.of(division));
        lenient().when(departmentRepository.findByLeadId(103L)).thenReturn(List.of(devTeam));
        lenient().when(departmentRepository.findSubtreeIds(1L)).thenReturn(List.of(1L, 2L, 3L));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc()).thenReturn(List.of(company));

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(110L));
        lenient().when(employeeService.employeeIdsInDepartments(any())).thenAnswer(inv -> {
            Collection<Long> deptIds = inv.getArgument(0);
            return employees.values().stream().filter(e -> e.belongsToAny(deptIds)).map(Employee::getId)
                    .collect(Collectors.toSet());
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

    @Nested
    @DisplayName("휴직 기간의 휴가 막기")
    class LeaveDuringAbsence {

        // 결정 7 "휴직 기간에는 연차를 신청할 수 없다". 하루만 겹쳐도 막아야 한다(휴직 첫날 11-03 이 걸친 신청).
        @Test
        @DisplayName("확정된 휴직과 하루만 겹쳐도 신청을 휴직 기간 안내로 막는다")
        void rejectsApplicationOverlappingApprovedAbsenceByOneDay() {
            // given: 개발팀원의 확정 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.approved(devMember, TUE_NOV_3, ABSENCE_END));

            // when & then: 11-02 ~ 11-03 신청은 LEAVE_INVALID_PERIOD, 안내에 휴직 기간
            assertThatThrownBy(() -> service.create(devMember.getId(), form(MON_NOV_2, TUE_NOV_3)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage())
                                .isEqualTo("휴직 기간(2026-11-03 ~ 2026-11-30)에는 휴가를 신청할 수 없습니다.");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 미리보기와 실제 신청이 같은 길(plan)을 지나야 화면 안내와 결과가 어긋나지 않는다(CLAUDE.md "plan 은 하나").
        @Test
        @DisplayName("신청 미리보기도 같은 안내로 신청할 수 없다고 보인다")
        void previewShowsSameRejection() {
            // given: 개발팀원의 확정 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.approved(devMember, TUE_NOV_3, ABSENCE_END));

            // when: 11-02 ~ 11-03 미리보기
            LeaveRequestDtos.Eligibility preview = service.eligibility(devMember.getId(), 1L, MON_NOV_2, TUE_NOV_3,
                    null, null);

            // then: 신청 불가, 같은 안내
            assertThat(preview.allowed()).isFalse();
            assertThat(preview.reason()).isEqualTo("휴직 기간(2026-11-03 ~ 2026-11-30)에는 휴가를 신청할 수 없습니다.");
        }

        // 휴직 시작 전날까지는 일하는 날이라 휴가를 쓸 수 있어야 한다. 경계를 하루 넓게 잡는 실수를 막는다.
        @Test
        @DisplayName("휴직 시작 전날까지의 신청은 된다")
        void allowsLeaveEndingDayBeforeAbsence() {
            // given: 개발팀원의 확정 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.approved(devMember, TUE_NOV_3, ABSENCE_END));

            // when: 11-02 하루 신청
            LeaveRequestDtos.Response res = service.create(devMember.getId(), form(MON_NOV_2, MON_NOV_2));

            // then: 결재 대기로 저장된다
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        }

        // 결정 7 "강제 등록도 안 된다": 인사관리자 등록은 사용 통제(금지 기간 등)를 건너뛰지만 휴직은 건너뛰지 않는다.
        @Test
        @DisplayName("인사관리자 강제 등록도 확정된 휴직 기간과 겹치면 막는다")
        void hrRegisterIsRejectedDuringAbsence() {
            // given: 개발팀원의 확정 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.approved(devMember, TUE_NOV_3, ABSENCE_END));

            // when & then: 인사관리자가 11-10 하루를 등록하면 휴직 기간 안내로 막힌다
            LocalDate nov10 = LocalDate.of(2026, 11, 10);
            assertThatThrownBy(() -> service.register(hrAdmin.getId(), new LeaveRequestDtos.Register(
                    devMember.getId(), 1L, nov10, nov10, "사유", null, null)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getMessage())
                            .isEqualTo("휴직 기간(2026-11-03 ~ 2026-11-30)에는 휴가를 신청할 수 없습니다."));
        }

        // 2026-11-20 점검 L5(사용자 결정): 결재 대기 휴직 기간에도 휴가를 새로 넣을 수 없다. 열려 있으면 승인이 늦는 동안
        // 근무일마다 시간차를 넣어 입사 첫해 월차를 지킬 수 있었다. 휴직은 하루 단위라 같은 날 나눠 쓰는 조합도 없다.
        @Test
        @DisplayName("결재 대기 휴직과 겹치는 신청도 결재 대기 휴직 안내로 막는다")
        void rejectsApplicationOverlappingPendingAbsence() {
            // given: 개발팀원의 결재 대기 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.absence(devMember, TUE_NOV_3, ABSENCE_END, AbsenceStatus.PENDING));

            // when & then: 11-03 하루 신청은 LEAVE_INVALID_PERIOD, 안내에 결재 대기 휴직 기간
            assertThatThrownBy(() -> service.create(devMember.getId(), form(TUE_NOV_3, TUE_NOV_3)))
                    .isInstanceOfSatisfying(BusinessException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.LEAVE_INVALID_PERIOD);
                        assertThat(ex.getMessage()).isEqualTo("결재 대기 중인 휴직 기간(2026-11-03 ~ 2026-11-30)에는 "
                                + "휴가를 신청할 수 없습니다. 휴직이 반려되거나 취소되면 신청할 수 있습니다.");
                    });
            // then: 저장하지 않는다
            verify(requestRepository, never()).save(any());
        }

        // 반려·취소된 휴직은 없던 것과 같다. 결재 대기만 보도록 하지 않으면 끝난 신청이 휴가를 계속 막는다.
        @Test
        @DisplayName("반려된 휴직 기간에는 다시 휴가를 신청할 수 있다")
        void allowsApplicationOverRejectedAbsence() {
            // given: 개발팀원의 반려된 휴직 11-03 ~ 11-30
            absences.add(AbsenceFixtures.absence(devMember, TUE_NOV_3, ABSENCE_END, AbsenceStatus.REJECTED));

            // when: 11-03 하루 신청
            LeaveRequestDtos.Response res = service.create(devMember.getId(), form(TUE_NOV_3, TUE_NOV_3));

            // then: 결재 대기로 저장된다
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
        }
    }

    @Nested
    @DisplayName("휴직 중인 팀장은 공석")
    class LeadOnAbsence {

        // 결정 7 "휴직 중인 팀장은 공석으로 보고 결재가 윗 부서·인사로 간다". 로그인할 수 없는 팀장에게 결재가 쌓이면 안 된다.
        @Test
        @DisplayName("개발팀장이 오늘 휴직 중이면 팀원 신청의 결재 요청은 본부장에게 간다")
        void memberRequestGoesToParentLeadWhenLeadIsOnAbsence() {
            // given: 개발팀장의 확정 휴직 10-01 ~ 12-31(오늘 포함)
            absences.add(AbsenceFixtures.approved(devLead, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));

            // when: 개발팀원이 11-02 신청
            LeaveRequestDtos.Response res = service.create(devMember.getId(), form(MON_NOV_2, MON_NOV_2));

            // then: 결재 대기, 결재 요청 알림은 본부장에게만
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.PENDING);
            verify(notificationService).notify(eq(divisionHead.getId()), eq("LEAVE_REQUESTED"), anyString(),
                    anyString(), anyString());
            verify(notificationService, never()).notify(eq(devLead.getId()), eq("LEAVE_REQUESTED"), anyString(),
                    anyString(), anyString());
        }

        // 복직 다음 날부터는 원래 팀장이 결재해야 한다. "어제 끝남"을 휴직 중으로 보면 하루 동안 결재가 엉뚱한 곳으로 간다.
        @Test
        @DisplayName("개발팀장의 휴직이 어제 끝났으면 다시 개발팀장에게 결재 요청이 간다")
        void leadApprovesAgainAfterAbsenceEndedYesterday() {
            // given: 개발팀장의 확정 휴직 09-01 ~ 10-20(어제 끝)
            absences.add(AbsenceFixtures.approved(devLead, LocalDate.of(2026, 9, 1), TODAY.minusDays(1)));

            // when: 개발팀원이 11-02 신청
            service.create(devMember.getId(), form(MON_NOV_2, MON_NOV_2));

            // then: 결재 요청 알림은 개발팀장에게
            verify(notificationService).notify(eq(devLead.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                    anyString());
            verify(notificationService, never()).notify(eq(divisionHead.getId()), eq("LEAVE_REQUESTED"), anyString(),
                    anyString(), anyString());
        }

        // 자동 승인은 결재가 실제로 간 부서의 설정을 따른다(팀장 공석과 같다). 휴직 중인 팀장의 부서 설정을 쓰면 안 된다.
        @Test
        @DisplayName("개발팀장이 휴직 중이면 본부의 자동 승인 설정으로 본부장 이름으로 자동 승인된다")
        void autoApprovalUsesDepartmentWhereRoutingLands() {
            // given: 개발팀장 휴직 중, 개발팀 자동 승인 꺼짐, 본부 자동 승인 켜짐
            absences.add(AbsenceFixtures.approved(devLead, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
            division.changeAutoApproval(true, false);

            // when: 개발팀원이 11-02 신청
            LeaveRequestDtos.Response res = service.create(devMember.getId(), form(MON_NOV_2, MON_NOV_2));

            // then: 자동 승인, 결재자는 본부장
            assertThat(res.status()).isEqualTo(LeaveRequestStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.approverName()).isEqualTo(divisionHead.getName());
        }

        // 휴직 중인 팀장을 하나만 건너뛰고 멈추면 안 된다: 위로 올라가며 휴직 중인 팀장을 모두 건너뛴다(끝까지 없으면 인사관리자).
        @Test
        @DisplayName("개발팀장과 본부장이 모두 휴직 중이면 결재 요청은 그 위 대표에게 간다")
        void skipsEveryAbsentLeadUpTheTree() {
            // given: 개발팀장·본부장 모두 오늘 휴직 중
            absences.add(AbsenceFixtures.approved(devLead, TODAY, TODAY.plusDays(30)));
            absences.add(AbsenceFixtures.approved(divisionHead, TODAY.minusDays(30), TODAY));

            // when: 개발팀원이 11-02 신청
            service.create(devMember.getId(), form(MON_NOV_2, MON_NOV_2));

            // then: 결재 요청 알림은 대표에게
            verify(notificationService).notify(eq(ceo.getId()), eq("LEAVE_REQUESTED"), anyString(), anyString(),
                    anyString());
        }

        // 최상위 팀장이 휴직 중이면 위로 끝까지 팀장이 없는 신청은 최상위(팀장 공석) 설정을 따른다. 그 스위치를 인사관리자가
        // 팀 › 설정에서 볼 수 있어야 한다(같은 판단).
        @Test
        @DisplayName("대표(최상위 팀장)가 휴직 중이면 회사가 팀장 공석인 최상위 부서로 잡힌다")
        void topDepartmentIsVacantWhileTopLeadIsOnAbsence() {
            // given: 대표의 확정 휴직(오늘 포함)
            absences.add(AbsenceFixtures.approved(ceo, TODAY, TODAY.plusDays(10)));

            // when & then: 공석인 최상위 부서에 회사가 든다
            assertThat(service.vacantTopDepartments()).containsExactly(company);
        }
    }

    // --- 테스트 도구 ---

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

    private static LeaveRequestDtos.Create form(LocalDate start, LocalDate end) {
        return new LeaveRequestDtos.Create(1L, start, end, "사유");
    }
}
