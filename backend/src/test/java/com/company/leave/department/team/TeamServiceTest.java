package com.company.leave.department.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 팀 메뉴: 자동 승인 설정(사람마다 다룰 수 있는 것만)과 켤 때 이미 들어온 결재 처리, 팀원 현황.
 * 조직: 제품개발팀(개발팀장, 최상위) ⊃ 플랫폼파트(파트장). 경영지원팀(인사관리자).
 * <p>근거: docs/policy/policy-overview.md 6장 "자동 승인", docs/developer/developer-guide.md 11-3장(자동 승인),
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md. 팀원 현황의 종류 가리기는 SEC-L15(동료에게 종류 숨기기)와 같은 판단.
 * 팀원 현황에서 그 팀장보다 위에 있는 사람을 빼는 것은 docs/decisions/2026-10-28-security-review.md M2.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("팀 메뉴")
class TeamServiceTest {

    @Mock private EmployeeService employeeService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private PolicyService policyService;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private LeaveBalanceService balanceService;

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
                TransactionOperations.withoutTransaction());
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
    @Test
    @DisplayName("하위 팀장은 맡은 부서 설정만 다루고 본인 연차는 늘 자동이 아니다")
    void subLeadManagesOnlyLedDepartmentsAndOwnLeaveIsNotAlwaysAuto() {
        // when: 파트장의 설정 조회
        TeamDtos.Settings settings = service.settings(partLead.getId());

        // then: 플랫폼파트 하나만, 응답의 본인 휴가 늘 자동(ownLeaveAutoApproved)은 false
        assertThat(settings.departments()).singleElement()
                .satisfies(d -> assertThat(d.departmentName()).isEqualTo("플랫폼파트"));
        assertThat(settings.ownLeaveAutoApproved()).as("파트장 본인 휴가는 상위 부서 설정").isFalse();
    }

    // 위에 결재할 팀장이 없는 사람은 본인 휴가를 스스로 결재해야 해서 늘 자동이다(2026-10-21). 응답의 ownLeaveAutoApproved 로
    // 알려 준다(화면 안내 문구는 같은 날 없앴고 응답 값만 남았다, 개발 문서 11-3장).
    @Test
    @DisplayName("최상위 팀장과 인사관리자의 설정 응답은 본인 연차가 늘 자동이다")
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
    // 전체가 멈추지 않는다. 결과 종류(승인·날짜 지나 취소·남김·건너뜀·취소 확정)마다 세는 칸이 맞는지도 본다.
    @Test
    @DisplayName("켜면 그 스위치의 기존 결재를 건마다 처리하고 한 건이 실패해도 나머지를 처리한다")
    void turningOnProcessesPendingOneByOneDespiteFailures() {
        // given: 플랫폼파트 신청 대기 5건(승인·예외·잔여 부족으로 남김·건너뜀·날짜 지나 취소),
        // 취소 요청 2건(확정·이미 시작해 남김)
        AutoApprovalScope requestScope = new AutoApprovalScope(3L, AutoApprovalKind.REQUESTS);
        AutoApprovalScope cancelScope = new AutoApprovalScope(3L, AutoApprovalKind.CANCELLATIONS);
        when(leaveRequestService.pendingIdsFor(requestScope)).thenReturn(List.of(1L, 2L, 3L, 4L, 6L));
        when(leaveRequestService.pendingIdsFor(cancelScope)).thenReturn(List.of(5L, 7L));
        when(leaveRequestService.autoApprovePending(1L, requestScope)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(leaveRequestService.autoApprovePending(2L, requestScope)).thenThrow(new IllegalStateException("동시 처리"));
        when(leaveRequestService.autoApprovePending(3L, requestScope))
                .thenReturn(new PendingResult(PendingOutcome.LEFT_PENDING, "직원13 2027-05-04: 잔여 연차가 부족합니다."));
        when(leaveRequestService.autoApprovePending(4L, requestScope)).thenReturn(new PendingResult(PendingOutcome.SKIPPED, null));
        when(leaveRequestService.autoApprovePending(6L, requestScope)).thenReturn(new PendingResult(PendingOutcome.EXPIRED, null));
        when(leaveRequestService.autoApprovePending(5L, cancelScope)).thenReturn(new PendingResult(PendingOutcome.APPROVED, null));
        when(leaveRequestService.autoApprovePending(7L, cancelScope)).thenReturn(new PendingResult(PendingOutcome.LEFT_PENDING,
                "직원13 2026-10-19: 이미 시작한 휴가의 취소 요청이라 결재자가 직접 처리해야 합니다."));

        // when: 파트장이 두 스위치를 함께 켠다
        TeamDtos.SaveResult result = service.save(partLead.getId(), new TeamDtos.SaveRequest(
                List.of(new TeamDtos.DepartmentSwitches(3L, true, true))));

        // then: 두 스위치가 켜지고 승인 1·날짜 지나 취소 1·남김 2·취소 확정 1, 남은 사유 두 개.
        // 예외 난 건과 건너뛴 건은 어느 칸에도 세지 않는다
        assertThat(platformPart.isAutoApproveRequests()).isTrue();
        assertThat(platformPart.isAutoApproveCancellations()).isTrue();
        assertThat(result.approved()).isEqualTo(1);
        assertThat(result.expired()).isEqualTo(1);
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
        assertThat(result.approved() + result.expired() + result.leftPending() + result.cancelled()).isZero();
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
        verify(leaveRequestService, never()).pendingIdsFor(any());
    }

    // --- 팀원 현황 ---

    // 팀원 현황 한 화면에 여러 규칙이 겹친다: 하위 부서 포함, 본인·퇴사자 제외, 같은 부서는 이름순, 숨김 종류는 "휴가"로,
    // 오늘·이번 주(월~일) 구분, 결재 대기 수. 날짜는 오늘 기준이라 요일과 상관없이 같은 주 안의 다른 날을 골라 쓴다.
    @Test
    @DisplayName("팀원 현황은 맡은 부서 하위까지 본인을 빼고 잔여 오늘 이번 주 휴가와 결재 대기 수를 보여 준다")
    void memberStatusShowsSubtreeExceptSelfWithBalanceLeaveAndPending() {
        // given: 제품개발팀(+플랫폼파트) 소속 개발팀장·파트장·파트원·어제 퇴사자, 파트원은 오늘 병가(숨김 종류),
        // 파트장은 이번 주 다른 날 연차, 파트원 결재 대기 2건, 잔여는 모두 7.5일
        Employee resigned = employee(20L, platformPart, Role.EMPLOYEE);
        resigned.resign(LocalDate.now().minusDays(1));
        when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L, 3L));
        when(employeeService.employeeIdsInDepartments(Set.of(2L, 3L))).thenReturn(Set.of(2L, 7L, 13L, 20L));
        when(employeeRepository.findAllById(any())).thenReturn(List.of(devLead, partLead, partMember, resigned));
        LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, true, "#f00", 2);
        LocalDate today = LocalDate.now();
        LeaveRequest todaySick = leaveRequest(1L, partMember, sick, today);
        LocalDate otherDayThisWeek = today.getDayOfWeek() == DayOfWeek.MONDAY ? today.plusDays(1) : today.with(DayOfWeek.MONDAY);
        LeaveRequest weekAnnual = leaveRequest(2L, partLead, new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true,
                "#000", 1), otherDayThisWeek);
        when(requestRepository.findByStatusInOverlapping(any(), eq(today.with(DayOfWeek.MONDAY)),
                eq(today.with(DayOfWeek.MONDAY).plusDays(6)))).thenReturn(List.of(todaySick, weekAnnual));
        LeaveRequest pending = new LeaveRequest(partMember, sick, today.plusDays(30), today.plusDays(30), BigDecimal.ONE,
                BigDecimal.ZERO, today.getYear(), "");
        when(requestRepository.findForApproval(any(), any())).thenReturn(List.of(pending, pending));
        // 병가는 종류를 가린다고 판단된 경우
        when(leaveRequestService.leaveTypeVisibility(2L)).thenReturn(r -> !r.getLeaveType().getCode().equals("SICK"));
        when(balanceService.remainingWithoutCreating(anyLong(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new BigDecimal("7.5"));

        // when: 개발팀장이 팀원 현황 조회
        List<TeamDtos.Member> members = service.members(devLead.getId());

        // then: 파트원·파트장 두 명(본인·퇴사자 제외), 파트원은 잔여 7.5·대기 2·오늘 "휴가"(병가 숨김),
        // 파트장은 오늘 없음·이번 주 "연차"
        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("직원13", "직원7"); // 같은 부서는 이름순
        TeamDtos.Member partMemberStatus = members.get(0);
        // 화면의 부서 필터가 하위 팀을 나눠 보도록 부서 ID 도 준다
        assertThat(partMemberStatus.departmentId()).isEqualTo(partMember.getDepartmentId()).isNotNull();
        assertThat(partMemberStatus.remainingDays()).isEqualByComparingTo("7.5");
        assertThat(partMemberStatus.pendingCount()).isEqualTo(2);
        assertThat(partMemberStatus.today()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("휴가"));
        TeamDtos.Member partLeadStatus = members.get(1);
        assertThat(partLeadStatus.today()).isEmpty();
        assertThat(partLeadStatus.thisWeek()).singleElement()
                .satisfies(l -> assertThat(l.leaveTypeName()).isEqualTo("연차"));
    }

    // 보안 점검 2026-10-28 M2: 상위 팀장이 손자 팀까지 함께 맡으면 손자 팀 소속으로 중간 팀장의 팀원 현황에 나와 잔여·휴가가
    // 보였다. 중간 팀장의 범위에서 그 팀장보다 위에 있는 사람은 뺀다(진짜 팀원은 그대로).
    @Test
    @DisplayName("팀원 현황에는 손자 팀을 함께 맡은 상위 팀장이 나오지 않는다")
    void memberStatusOmitsUpperLeadAlsoLeadingGrandchildTeam() {
        // given: 플랫폼파트(3) 아래 개발1파트(4)를 개발팀장(제품개발팀장)이 함께 맡음, 파트장의 범위 소속은 파트장·파트원·개발팀장
        Department dev1Part = department(4L, "개발1파트", platformPart);
        dev1Part.assignLead(devLead);
        when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L, 4L));
        when(employeeService.employeeIdsInDepartments(Set.of(3L, 4L))).thenReturn(Set.of(2L, 7L, 13L));
        when(employeeRepository.findAllById(any())).thenAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            List<Employee> found = new java.util.ArrayList<>();
            ids.forEach(id -> found.add(employees.get(id)));
            return found;
        });

        // when: 파트장이 팀원 현황 조회
        List<TeamDtos.Member> members = service.members(partLead.getId());

        // then: 파트원만 보이고 개발팀장은 없다(본인도 뺀다)
        assertThat(members).extracting(TeamDtos.Member::name).containsExactly("직원13");
    }

    // 인사관리자라도 맡은 부서만 보인다(서비스 Javadoc). 부서장이 아닌 사람에게 전사 목록이 나오면 안 된다.
    @Test
    @DisplayName("맡은 부서가 없으면 팀원 현황은 비어 있다")
    void memberStatusEmptyWithoutLedDepartments() {
        // when & then: 부서장이 아닌 파트원(13)의 현황은 빈 목록
        assertThat(service.members(13L)).isEmpty();
    }

    // --- helpers ---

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

    /** 하루짜리 휴가를 만들어 승인 상태로 둔다. */
    private static LeaveRequest leaveRequest(Long id, Employee employee, LeaveType type, LocalDate day) {
        LeaveRequest r = new LeaveRequest(employee, type, day, day, BigDecimal.ONE, BigDecimal.ZERO, day.getYear(), "");
        ReflectionTestUtils.setField(r, "id", id);
        r.approve(employee, Instant.now());
        return r;
    }
}
