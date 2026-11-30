package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.LeaveOfAbsenceService;
import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 메뉴 › 자동 승인 설정(TeamService.settings·save): 사람마다 다룰 수 있는 부서만 보이고, 켤 때 이미 들어온 결재를 처리한다.
 * 팀장이 공석인 최상위 부서는 인사관리자가 다룬다. 신청 스위치를 켜면 결재 대기 휴직도 휴가보다 먼저 승인한다
 * (docs/decisions/2026-11-17-leave-of-absence.md 결정 3·7, 2026-11-19).
 * 조직: 제품개발팀(개발팀장, 최상위) ⊃ 플랫폼파트(파트장). 경영지원팀(인사관리자).
 * <p>근거: docs/policy/policy-overview.md 6장 "자동 승인", docs/developer/developer-reference.html 8-9장(자동 승인),
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md.
 * <p>팀원 현황은 TeamServiceMembersTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 메뉴 자동 승인 설정")
class TeamServiceAutoApprovalTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;
    @Mock private LeaveOfAbsenceService absenceService;

    private TeamService service;
    private final LeavePolicy policy = LeavePolicy.createDefault();
    private final Map<Long, Employee> employees = new HashMap<>();

    private Department productTeam;
    private Department platformPart;
    private Department supportTeam;
    private Employee devLead;
    private Employee partLead;
    private Employee partMember;
    private Employee hrAdmin;

    /**
     * 위 조직과 부서장 지정을 만들고, 직원 조회·맡은 부서 조회·정책을 메모리 값으로 답하게 한다.
     * 트랜잭션은 실제로 열지 않는다(withoutTransaction).
     */
    @BeforeEach
    void setUp() {
        service = new TeamService(employeeService, employeeRepository, departmentRepository, policyService,
                leaveRequestService, requestRepository, balanceService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator()),
                TransactionOperations.withoutTransaction(), TestClock.CLOCK, absenceService);
        productTeam = department(2L, "제품개발팀", null);
        platformPart = department(3L, "플랫폼파트", productTeam);
        supportTeam = department(5L, "경영지원팀", null);
        devLead = employee(2L, productTeam, Role.TEAM_LEAD);
        partLead = employee(7L, platformPart, Role.TEAM_LEAD);
        partMember = employee(13L, platformPart, Role.EMPLOYEE);
        hrAdmin = employee(11L, supportTeam, Role.HR_ADMIN);
        productTeam.assignLead(devLead);
        platformPart.assignLead(partLead);
        supportTeam.assignLead(hrAdmin);

        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(productTeam));
        lenient().when(departmentRepository.findByLeadId(7L)).thenReturn(List.of(platformPart));
        lenient().when(departmentRepository.findByLeadId(11L)).thenReturn(List.of(supportTeam));
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
        lenient().when(leaveRequestService.ownLeaveAutoApproved(anyLong())).thenReturn(false);
        // 최상위 팀장(개발팀장)·인사관리자는 본인 신청이 설정과 상관없이 늘 자동이다(2026-10-21)
        lenient().when(leaveRequestService.ownLeaveAutoApproved(2L)).thenReturn(true);
        lenient().when(leaveRequestService.ownLeaveAutoApproved(11L)).thenReturn(true);
    }

    // --- 설정 ---

    // 설정은 부서장으로 지정된 부서마다 있다. 파트장 본인 휴가는 상위(제품개발팀) 설정을 따르므로 "늘 자동"이 아니다.
    // "늘 자동" 판단 자체는 LeaveRequestService.ownLeaveAutoApproved 가 하고 LeaveRequestServiceLeadScopeTest 가 본다.
    // 여기서는 그 값을 가짜로 두고, 설정 응답이 부를 사람의 판단을 그대로 옮겨 싣는지만 본다.
    @Test
    @DisplayName("하위 팀장은 맡은 부서 설정만 다루고 응답에는 본인 휴가 자동 여부를 결재 판단 그대로 싣는다")
    void subLeadManagesOnlyLedDepartmentsAndOwnLeaveIsNotAlwaysAuto() {
        // when: 파트장의 설정 조회(결재 판단은 파트장 본인 휴가가 늘 자동이 아니라고 답한다)
        TeamDtos.Settings settings = service.settings(partLead.getId());

        // then: 플랫폼파트 하나만, 응답의 본인 휴가 늘 자동(ownLeaveAutoApproved)은 결재 판단대로 false
        assertThat(settings.departments()).singleElement()
                .satisfies(d -> assertThat(d.departmentName()).isEqualTo("플랫폼파트"));
        assertThat(settings.ownLeaveAutoApproved()).as("파트장 본인 휴가는 상위 부서 설정").isFalse();
    }

    // 위에 결재할 팀장이 없는 사람은 본인 휴가를 스스로 결재해야 해서 늘 자동이다(2026-10-21). 응답의 ownLeaveAutoApproved 로
    // 알려 준다(화면 안내 문구는 같은 날 없앴고 응답 값만 남았다, 개발 문서 11-3장).
    // 판단은 LeaveRequestService 몫이라(가짜 값), 여기서는 그 값이 각 사람의 설정 응답에 그대로 실리는지 본다.
    @Test
    @DisplayName("최상위 팀장과 인사관리자의 설정 응답에는 본인 휴가 늘 자동이라는 결재 판단이 그대로 실린다")
    void topLeadAndHrSettingsShowOwnLeaveAlwaysAuto() {
        // when & then: 개발팀장·인사관리자 모두 true, 인사관리자의 설정 대상은 경영지원팀
        assertThat(service.settings(devLead.getId()).ownLeaveAutoApproved()).isTrue();
        TeamDtos.Settings hr = service.settings(hrAdmin.getId());
        assertThat(hr.ownLeaveAutoApproved()).isTrue();
        assertThat(hr.departments()).singleElement()
                .satisfies(d -> assertThat(d.departmentName()).isEqualTo("경영지원팀"));
    }

    @Test
    @DisplayName("맡은 부서가 없으면 다룰 설정이 없다")
    void noSettingsWithoutLedDepartments() {
        // when & then: 부서장이 아닌 파트원은 빈 목록
        assertThat(service.settings(partMember.getId()).departments()).isEmpty();
    }

    // 하위 팀장이 상위 부서 스위치를 켜면 자기 휴가가 자동 승인된다. 맡은 부서와 함께 보내도 어느 것도 바뀌면 안 된다(반쪽 저장 금지).
    @Test
    @DisplayName("맡지 않은 부서를 보내면 아무것도 바꾸지 않고 거부한다")
    void rejectsUnledDepartmentWithoutChanges() {
        // given: 파트장이 맡은 플랫폼파트(3)와 맡지 않은 제품개발팀(2)을 함께 켜는 요청
        TeamDtos.SaveRequest req = new TeamDtos.SaveRequest(List.of(
                new TeamDtos.DepartmentSwitches(3L, true, true),
                new TeamDtos.DepartmentSwitches(2L, true, true)));

        // when & then: FORBIDDEN, 두 부서 모두 꺼진 그대로
        assertRejected(() -> service.save(partLead.getId(), req));
        assertThat(platformPart.isAutoApproveRequests()).isFalse();
        assertThat(productTeam.isAutoApproveRequests()).isFalse();
    }

    // 켜는 순간 이미 들어온 결재도 처리한다(2026-10-20 사용자 결정). 건마다 따로 처리해야 동시 결재(@Version 충돌) 한 건 때문에
    // 전체가 멈추지 않는다. 결과 종류(승인·남김·건너뜀·취소 확정)마다 세는 칸이 맞는지도 본다.
    @Test
    @DisplayName("켜면 그 스위치의 기존 결재를 건마다 처리하고 한 건이 실패해도 나머지를 처리한다")
    void turningOnProcessesPendingOneByOneDespiteFailures() {
        // given: 플랫폼파트 신청 대기 4건(승인·예외·잔여 부족으로 남김·건너뜀),
        // 취소 요청 2건(확정·이미 시작해 남김)
        AutoApprovalScope requestScope = new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS);
        AutoApprovalScope cancelScope = new AutoApprovalScope(3L, AutoApprovalKind.CANCELLATIONS);
        when(leaveRequestService.pendingIdsFor(requestScope)).thenReturn(List.of(1L, 2L, 3L, 4L));
        when(leaveRequestService.pendingIdsFor(cancelScope)).thenReturn(List.of(5L, 7L));
        when(leaveRequestService.autoApprovePending(1L, requestScope)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(leaveRequestService.autoApprovePending(2L, requestScope)).thenThrow(new IllegalStateException("동시 처리"));
        when(leaveRequestService.autoApprovePending(3L, requestScope))
                .thenReturn(new PendingResult(PendingOutcome.LEFT_PENDING, "직원13 2027-05-04: 잔여 연차가 부족합니다."));
        when(leaveRequestService.autoApprovePending(4L, requestScope)).thenReturn(new PendingResult(PendingOutcome.SKIPPED, null));
        when(leaveRequestService.autoApprovePending(5L, cancelScope)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(leaveRequestService.autoApprovePending(7L, cancelScope)).thenReturn(new PendingResult(PendingOutcome.LEFT_PENDING,
                "직원13 2026-10-19: 이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다."));

        // when: 파트장이 두 스위치를 함께 켠다
        TeamDtos.SaveResult result = service.save(partLead.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, true))));

        // then: 두 스위치가 켜지고 승인 1·남김 2·취소 확정 1, 남은 사유 두 개.
        // 예외 난 건과 건너뛴 건은 어느 칸에도 세지 않는다
        assertThat(platformPart.isAutoApproveRequests()).isTrue();
        assertThat(platformPart.isAutoApproveCancellations()).isTrue();
        assertThat(result.approved()).isEqualTo(1);
        assertThat(result.leftPending()).isEqualTo(2);
        assertThat(result.cancelled()).isEqualTo(1);
        assertThat(result.leftReasons()).containsExactly("직원13 2027-05-04: 잔여 연차가 부족합니다.",
                "직원13 2026-10-19: 이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다.");
        assertThat(result.settings().departments()).singleElement()
                .satisfies(d -> assertThat(d.requests()).isTrue());
    }

    // 처리는 "꺼짐 → 켜짐"일 때만이다. 켜진 채 다시 저장할 때마다 처리하면, 결재자가 일부러 남겨 둔 건(검사에 걸린 건 등)을
    // 저장할 때마다 다시 건드린다.
    @Test
    @DisplayName("이미 켜져 있던 스위치를 다시 저장하거나 끄면 기존 결재를 건드리지 않는다")
    void resavingOrTurningOffLeavesPendingApprovalsAlone() {
        // given: 플랫폼파트 두 스위치가 이미 켜져 있다
        platformPart.changeAutoApproval(true, true);

        // when: 신청은 켠 채, 취소는 꺼서 저장
        TeamDtos.SaveResult result = service.save(partLead.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, false))));

        // then: 취소 스위치만 꺼지고, 처리 건수 0, 대상 조회도 하지 않는다
        assertThat(platformPart.isAutoApproveCancellations()).isFalse();
        assertThat(result.approved() + result.leftPending() + result.cancelled()).isZero();
        verify(leaveRequestService, never()).pendingIdsFor(any());
    }

    // 처리 범위는 켠 부서·켠 스위치 하나여야 한다. 하위 부서(플랫폼파트)는 자기 설정을 따르므로 함께 처리하면 안 된다.
    @Test
    @DisplayName("최상위 팀장이 자기 부서 스위치를 켜면 그 부서 범위로 처리한다")
    void topLeadTurningOnOwnSwitchProcessesThatDepartmentScope() {
        // given: 처리할 대기 건은 없다
        when(leaveRequestService.pendingIdsFor(any())).thenReturn(List.of());

        // when: 개발팀장이 제품개발팀 신청 스위치만 켠다
        service.save(devLead.getId(), new TeamDtos.SaveRequest(List.of(new TeamDtos.DepartmentSwitches(2L, true, false))));

        // then: 켜지고, 대상 조회는 (제품개발팀, 신청) 한 번뿐
        assertThat(productTeam.isAutoApproveRequests()).isTrue();
        verify(leaveRequestService).pendingIdsFor(new AutoApprovalScope(2L, AutoApprovalKind.REQUESTS));
        verify(leaveRequestService, Mockito.times(1)).pendingIdsFor(any());
    }

    // --- 최상위 부서 팀장 공석(2026-10-28 사용자 결정: 최상위에는 팀장 없이 인사관리자만 둔다) ---

    // 인사관리자가 회사 공석 줄을 보고 켜야 위로 끝까지 팀장이 없는 신청이 자동 승인될 수 있다. 맡은 부서 줄과 함께 나오고
    // 공석 줄에는 화면 안내용 표시(vacantTop)가 붙는다.
    @Test
    @DisplayName("인사관리자에게는 팀장 공석인 최상위 부서 줄이 공석 표시와 함께 보인다")
    void hrSeesVacantTopDepartmentRowMarkedVacant() {
        // given: 회사(최상위, 팀장 공석)
        Department company = department(1L, "회사", null);
        when(leaveRequestService.vacantTopDepartments()).thenReturn(List.of(company));

        // when: 인사관리자의 설정 조회
        TeamDtos.Settings settings = service.settings(hrAdmin.getId());

        // then: 맡은 경영지원팀과 회사 두 줄, 회사만 공석 표시
        assertThat(settings.departments()).extracting(TeamDtos.DepartmentSetting::departmentName)
                .containsExactlyInAnyOrder("경영지원팀", "회사");
        assertThat(settings.departments()).filteredOn(d -> d.departmentName().equals("회사")).singleElement()
                .satisfies(d -> assertThat(d.vacantTop()).isTrue());
        assertThat(settings.departments()).filteredOn(d -> d.departmentName().equals("경영지원팀")).singleElement()
                .satisfies(d -> assertThat(d.vacantTop()).isFalse());
    }

    // 저장 권한 검사도 화면과 같은 판단이어야 한다: 인사관리자는 공석 줄을 저장할 수 있고, 켜면 그 범위의 기존 결재를 처리한다.
    @Test
    @DisplayName("인사관리자는 팀장 공석인 최상위 부서 스위치를 켜고 기존 결재를 처리한다")
    void hrTurnsOnVacantTopSwitchAndProcessesPending() {
        // given: 회사(팀장 공석), 회사 신청 스위치를 따르는 결재 대기 한 건
        Department company = department(1L, "회사", null);
        when(leaveRequestService.vacantTopDepartments()).thenReturn(List.of(company));
        AutoApprovalScope companyRequestScope = new AutoApprovalScope(1L, AutoApprovalKind.REQUESTS);
        when(leaveRequestService.pendingIdsFor(companyRequestScope)).thenReturn(List.of(31L));
        when(leaveRequestService.autoApprovePending(31L, companyRequestScope))
                .thenReturn(new PendingResult(PendingOutcome.APPROVED, null));

        // when: 인사관리자가 회사 신청 스위치를 켠다
        TeamDtos.SaveResult result = service.save(hrAdmin.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(1L, true, false))));

        // then: 회사 행을 잠근 뒤 저장, 신청 스위치 켜짐, 결재 대기 1건 승인
        verify(departmentRepository).lockAllById(List.of(1L));
        assertThat(company.isAutoApproveRequests()).isTrue();
        assertThat(company.isAutoApproveCancellations()).isFalse();
        assertThat(result.approved()).isEqualTo(1);
    }

    // 공석 줄은 인사관리자·시스템 관리자 몫이다. 팀장일 뿐인 사람이 회사 스위치를 켜면 자기 본인 휴가가 자동 승인되므로 막는다.
    @Test
    @DisplayName("인사관리자가 아닌 팀장은 팀장 공석인 최상위 부서를 보지도 저장하지도 못한다")
    void nonHrLeadCannotSeeOrSaveVacantTopDepartment() {
        // given: 회사(팀장 공석)
        Department company = department(1L, "회사", null);
        lenient().when(leaveRequestService.vacantTopDepartments()).thenReturn(List.of(company));

        // when & then: 파트장의 설정에는 플랫폼파트만
        assertThat(service.settings(partLead.getId()).departments())
                .extracting(TeamDtos.DepartmentSetting::departmentName).containsExactly("플랫폼파트");
        // when & then: 회사 스위치 저장은 FORBIDDEN, 꺼진 그대로
        assertRejected(() -> service.save(partLead.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(1L, true, true)))));
        assertThat(company.isAutoApproveRequests()).isFalse();
    }

    // 보안 점검 L4 와 같은 흐름: 화면을 연 뒤 회사에 팀장이 지정되면(지정하며 자동 승인이 꺼짐) 잠근 뒤 다시 읽은 판단으로 막는다.
    @Test
    @DisplayName("잠근 뒤 최상위 부서에 팀장이 생겼으면 인사관리자의 저장을 막는다")
    void blocksHrSaveWhenTopGetsLeadAfterLock() {
        // given: 화면에서는 공석이었지만 잠근 뒤 다시 읽으니 팀장이 있어 공석 부서가 없다
        when(leaveRequestService.vacantTopDepartments()).thenReturn(List.of());

        // when & then: 인사관리자가 회사(1) 스위치를 켜는 저장은 FORBIDDEN
        assertRejected(() -> service.save(hrAdmin.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(1L, true, false)))));
        // then: 회사 행을 잠근 뒤에 공석 여부를 다시 읽었고(순서가 바뀌면 잠금 전 값으로 판단한다), 결재 처리는 하지 않는다
        InOrder order = inOrder(departmentRepository, leaveRequestService);
        order.verify(departmentRepository).lockAllById(List.of(1L));
        order.verify(leaveRequestService).vacantTopDepartments();
        verify(leaveRequestService, never()).pendingIdsFor(any());
    }

    // --- 결재 대기 휴직(2026-11-19, 휴직 결정 3·7) ---

    // 휴직도 "신청 자동 승인"을 따르므로 켜는 순간 결재 대기 휴직도 승인한다. 휴직을 먼저 처리해야 겹치는 결재 대기 휴가가
    // 승인됐다가 바로 취소되지 않고 반려된다. 승인·남김은 결과 칸에 세고, 남은 사유를 함께 돌려준다.
    @Test
    @DisplayName("신청 자동 승인을 켜면 결재 대기 휴직을 휴가보다 먼저 승인하고 남은 휴직은 사유와 함께 알린다")
    void turningOnApprovesPendingAbsencesBeforeLeave() {
        // given: 플랫폼파트 스위치를 따르는 결재 대기 휴직 두 건(승인·겹침으로 남김), 결재 대기 휴가는 없음
        AutoApprovalScope requestScope = new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS);
        LeaveOfAbsence first = absence(41L, partMember);
        LeaveOfAbsence second = absence(42L, partMember);
        when(absenceService.waitingFor(requestScope)).thenReturn(List.of(first, second));
        when(absenceService.autoApprovePending(41L, requestScope))
                .thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(absenceService.autoApprovePending(42L, requestScope)).thenReturn(new PendingResult(
                PendingOutcome.LEFT_PENDING, "직원13 휴직 2027-01-04 ~ 2027-01-31: 이미 확정된 휴직과 겹칩니다."));
        when(leaveRequestService.pendingIdsFor(requestScope)).thenReturn(List.of());

        // when: 파트장이 신청 스위치를 켠다
        TeamDtos.SaveResult result = service.save(partLead.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, false))));

        // then: 휴직 승인 1, 남김 1(사유 포함), 휴가 승인 0
        assertThat(result.approvedAbsences()).isEqualTo(1);
        assertThat(result.approved()).isZero();
        assertThat(result.leftPending()).isEqualTo(1);
        assertThat(result.leftReasons()).containsExactly("직원13 휴직 2027-01-04 ~ 2027-01-31: 이미 확정된 휴직과 겹칩니다.");
        // then: 휴직을 처리한 뒤에 휴가를 처리한다
        InOrder order = Mockito.inOrder(absenceService, leaveRequestService);
        order.verify(absenceService).autoApprovePending(42L, requestScope);
        order.verify(leaveRequestService).pendingIdsFor(requestScope);
    }

    // 켜기 전 확인 창이 "누구의 휴직이 승인되는지" 보여 주도록 설정 응답에 담는다. 이미 켜진 스위치는 처리할 것이 없으므로 비운다.
    // 취소 스위치에는 휴직이 없다(확정된 휴직 취소는 인사관리자만 한다).
    @Test
    @DisplayName("설정에는 꺼진 신청 스위치를 켜면 승인될 휴직이 보이고 켜져 있으면 비어 있다")
    void settingsListPendingAbsencesOnlyWhileRequestSwitchOff() {
        // given: 플랫폼파트 스위치를 따르는 결재 대기 휴직 한 건
        LeaveOfAbsence pending = absence(41L, partMember);
        when(absenceService.waitingFor(new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS)))
                .thenReturn(List.of(pending));

        // when: 꺼진 상태의 설정
        TeamDtos.DepartmentSetting off = service.settings(partLead.getId()).departments().get(0);
        // when: 켠 뒤 설정
        platformPart.changeAutoApproval(true, false);
        TeamDtos.DepartmentSetting on = service.settings(partLead.getId()).departments().get(0);

        // then: 꺼져 있을 때만 그 휴직(이름·종류·기간)이 보인다
        assertThat(off.waitingAbsences()).singleElement().satisfies(w -> {
            assertThat(w.employeeName()).isEqualTo("직원13");
            assertThat(w.typeName()).isEqualTo("육아휴직");
            assertThat(w.startDate()).isEqualTo(LocalDate.of(2027, 1, 4));
        });
        assertThat(on.waitingAbsences()).isEmpty();
    }

    // --- helpers ---

    /** 이 직원의 2027-01-04 ~ 01-31 육아휴직 결재 대기(id 고정) */
    private static LeaveOfAbsence absence(Long id, Employee employee) {
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 1);
        LeaveOfAbsence absence = LeaveOfAbsence.request(employee, childcare, LocalDate.of(2027, 1, 4),
                LocalDate.of(2027, 1, 31), null);
        ReflectionTestUtils.setField(absence, "id", id);
        return absence;
    }

    /** FORBIDDEN 으로 거부되는지 확인한다. */
    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다. */
    private Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 재직 직원("직원{id}")을 만들어 직원 조회 맵에 넣는다. */
    private Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .hireDate(LocalDate.of(2020, 3, 1)).department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        employees.put(id, e);
        return e;
    }
}
