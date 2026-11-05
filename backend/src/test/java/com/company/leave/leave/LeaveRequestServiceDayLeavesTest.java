package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 캘린더 날짜 상세의 휴가 목록 보이는 범위.
 * 승인 휴가는 모두에게, 결재 대기 휴가는 본인·해당 팀장·인사관리자에게만 보이고, 사유는 응답에 없다.
 * 조직: 개발팀(팀장 2, 팀원 6·8), 영업팀(팀장 4, 팀원 9), 경영지원팀(인사관리자 11).
 *
 * <p>휴가 종류 가리기: "동료에게 종류 숨기기"를 켠 종류(기본 데이터는 병가·경조사)는 본인·그 직원을 맡은 팀장·인사관리자 외에는
 * "휴가"(회색)로만 보이고, 반차 표시는 남긴다. 날짜 상세와 캘린더 일정 제목이 같은 규칙이다.
 * 규칙 출처: docs/policy/policy-overview.md 11장(캘린더에서 보이는 것), docs/decisions/2026-10-14-security-review.md L15(17bebfb: 고정 코드 대신 종류 설정으로 판단),
 * c29447b(동료의 병가·경조사 가리기), b2329c3(가린 제목에 반차 표시), c00e36a(날짜 상세 API, 사유 미포함).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("캘린더 날짜 상세 휴가 목록")
class LeaveRequestServiceDayLeavesTest {

    // 모든 휴가가 걸친 날: 2027-05-04(화)
    private static final LocalDate TUE = LocalDate.of(2027, 5, 4);

    @Mock
    private LeaveRequestRepository requestRepository;
    @Mock
    private LeaveTypeService leaveTypeService;
    @Mock
    private EmployeeService employeeService;
    @Mock
    private LeaveBalanceService balanceService;
    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private PolicyService policyService;
    @Mock
    private LeaveAccrualCalculator accrualCalculator;
    @Mock
    private CalendarEventRepository calendarEventRepository;
    @Mock
    private NotificationService notificationService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private BlackoutPeriodRepository blackoutPeriodRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;

    // 기본 연차 종류(숨기기 꺼짐)
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    private Employee devLead;
    private Employee devMember;
    private Employee devColleague;
    private Employee salesLead;
    private Employee salesMember;
    private Employee hrAdmin;

    // 공통 준비: 개발팀(팀장 2, 팀원 6·8)·영업팀(팀장 4, 팀원 9)·경영지원팀(인사관리자 11), 화요일에 직원8의 승인 연차(800)와
    // 직원6의 결재 대기 연차(801)가 있다
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173"), null, null),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        Department devTeam = department(2L, "개발팀");
        Department salesTeam = department(4L, "영업팀");
        Department supportTeam = department(5L, "경영지원팀");
        devLead = employee(2L, devTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        devMember = employee(6L, devTeam, Role.EMPLOYEE);
        devColleague = employee(8L, devTeam, Role.EMPLOYEE);
        salesLead = employee(4L, salesTeam, Role.EMPLOYEE, Role.TEAM_LEAD);
        salesMember = employee(9L, salesTeam, Role.EMPLOYEE);
        hrAdmin = employee(11L, supportTeam, Role.EMPLOYEE, Role.HR_ADMIN);
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(devTeam));
        lenient().when(departmentRepository.findByLeadId(4L)).thenReturn(List.of(salesTeam));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L));
        lenient().when(departmentRepository.findSubtreeIds(4L)).thenReturn(List.of(4L));

        LeaveRequest approved = request(800L, devColleague, LeaveRequestStatus.APPROVED);
        LeaveRequest pending = request(801L, devMember, LeaveRequestStatus.PENDING);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE)))
                .thenReturn(List.of(approved, pending));
    }

    // 승인 휴가는 캘린더처럼 모두에게 보이지만, 결재 대기는 결재와 무관한 사람에게 보이면 안 된다.
    @Test
    @DisplayName("승인된 휴가는 다른 팀 일반 직원에게도 보이지만 결재 대기 휴가는 안 보인다")
    void approvedLeaveVisibleToOtherTeamButPendingIsNot() {
        // when & then: 다른 팀 일반 직원에게는 승인 건(800)만
        assertThat(visibleRequestIds(salesMember)).containsExactly(800L);
    }

    // 본인은 자기 결재 대기 휴가를 보고, 화면에서 "나"로 표시할 수 있어야 한다.
    @Test
    @DisplayName("결재 대기 휴가는 본인에게 보이고 나로 표시된다")
    void pendingLeaveVisibleToOwnerAndMarkedAsMine() {
        // when: 직원6 본인이 그날을 조회
        List<LeaveRequestDtos.DayLeave> leaves = service.leavesOnDay(devMember.getId(), TUE);

        // then: 승인 건과 본인 대기 건 모두, "나" 표시는 본인 건(801)만
        assertThat(leaves).extracting(LeaveRequestDtos.DayLeave::id).containsExactlyInAnyOrder(800L, 801L);
        assertThat(leaves).filteredOn(LeaveRequestDtos.DayLeave::mine)
                .extracting(LeaveRequestDtos.DayLeave::id).containsExactly(801L);
    }

    // 결재할 사람(맡은 팀장)은 결재 대기 휴가를 봐야 한다.
    @Test
    @DisplayName("결재 대기 휴가는 해당 팀장에게 보인다")
    void pendingLeaveVisibleToResponsibleLead() {
        // when & then: 개발팀장에게 두 건 모두
        assertThat(visibleRequestIds(devLead)).containsExactlyInAnyOrder(800L, 801L);
    }

    // 인사관리자는 모든 신청을 결재할 수 있어 결재 대기도 본다.
    @Test
    @DisplayName("결재 대기 휴가는 인사관리자에게 보인다")
    void pendingLeaveVisibleToHrAdmin() {
        // when & then: 인사관리자에게 두 건 모두
        assertThat(visibleRequestIds(hrAdmin)).containsExactlyInAnyOrder(800L, 801L);
    }

    // 같은 팀이어도 결재할 수 없는 동료에게 결재 대기는 보이지 않는다.
    @Test
    @DisplayName("결재 대기 휴가는 같은 팀 동료에게 안 보인다")
    void pendingLeaveHiddenFromTeammates() {
        // when & then: 같은 팀 직원8에게는 승인 건만
        assertThat(visibleRequestIds(devColleague)).containsExactly(800L);
    }

    // 팀장이어도 다른 팀 직원의 결재 대기는 결재할 수 없으니 보이지 않는다.
    @Test
    @DisplayName("결재 대기 휴가는 다른 팀 팀장에게 안 보인다")
    void pendingLeaveHiddenFromOtherTeamLead() {
        // when & then: 영업팀장에게는 승인 건만
        assertThat(visibleRequestIds(salesLead)).containsExactly(800L);
    }

    // 날짜 상세는 여러 사람이 보는 화면이라 휴가 사유(개인 사정)를 응답에 싣지 않는다.
    @Test
    @DisplayName("응답에 휴가 사유가 없다")
    void responseHasNoLeaveReason() {
        // when & then: 응답 항목에 사유(reason) 필드가 없고, 실제 응답에도 사유 글이 없다
        List<String> fields = Arrays.stream(LeaveRequestDtos.DayLeave.class.getRecordComponents())
                .map(RecordComponent::getName).toList();
        assertThat(fields).noneMatch(name -> name.toLowerCase().contains("reason"));

        assertThat(service.leavesOnDay(devLead.getId(), TUE).toString()).doesNotContain("개인 사정");
    }

    // --- 동료에게 종류 숨기기(기본 데이터의 병가·경조사) ---

    // 기본 데이터처럼 "동료에게 종류 숨기기"를 켠 병가·경조사(아래 테스트용)
    private final LeaveType sick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#ef4444", 5)
            .hideFromCoworkers(true);
    private final LeaveType condolence = new LeaveType("CONDOLENCE", "경조사 휴가", BigDecimal.ZERO, true, false, false,
            "#f59e0b", 4).hideFromCoworkers(true);

    // L15: 예전에는 병가·경조사 코드만 숨겨 관리자가 새로 만든 민감한 종류(예: 난임치료)는 그대로 보였다.
    @Test
    @DisplayName("관리자가 새로 만든 종류도 숨기기를 켜면 동료에게 휴가로만 보인다")
    void newCustomTypeWithHidingShownToColleaguesAsLeave() {
        // given: 숨기기를 켠 새 종류 "난임치료", 직원6의 승인 휴가
        LeaveType fertility = new LeaveType("FERTILITY", "난임치료", BigDecimal.ZERO, true, false, false, "#ec4899", 8)
                .hideFromCoworkers(true);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE)))
                .thenReturn(List.of(request(804L, devMember, LeaveRequestStatus.APPROVED, fertility)));

        // when & then: 같은 팀 동료·다른 팀 직원에게는 "휴가", 본인·맡은 팀장·인사관리자에게는 "난임치료"
        assertThat(typeShownTo(devColleague, 804L)).isEqualTo("휴가");
        assertThat(typeShownTo(salesMember, 804L)).isEqualTo("휴가");
        assertThat(typeShownTo(devMember, 804L)).isEqualTo("난임치료");
        assertThat(typeShownTo(devLead, 804L)).isEqualTo("난임치료");
        assertThat(typeShownTo(hrAdmin, 804L)).isEqualTo("난임치료");
    }

    // L15 반대쪽: 판단은 종류 설정으로만 한다. 코드가 SICK 이어도 숨기기를 끄면 누구에게나 보인다.
    @Test
    @DisplayName("숨기기를 끈 종류는 코드가 병가여도 누구에게나 보인다")
    void typeWithHidingOffVisibleToAllEvenIfSickCode() {
        // given: 숨기기를 끈 병가(코드 SICK)와 일반 종류 리프레시, 직원6의 승인 휴가 두 건
        LeaveType publicSick = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#ef4444", 5);
        LeaveType refresh = new LeaveType("REFRESH", "리프레시", BigDecimal.ZERO, true, false, false, "#22c55e", 9);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE))).thenReturn(List.of(
                request(805L, devMember, LeaveRequestStatus.APPROVED, publicSick),
                request(806L, devMember, LeaveRequestStatus.APPROVED, refresh)));

        // when & then: 다른 팀 직원에게도 "병가", "리프레시" 그대로
        assertThat(typeShownTo(salesMember, 805L)).isEqualTo("병가");
        assertThat(typeShownTo(salesMember, 806L)).isEqualTo("리프레시");
    }

    // L15: 캘린더 일정 제목도 날짜 상세와 같은 기준으로 가려야 한다(새로 만든 종류 포함).
    @Test
    @DisplayName("캘린더 일정에서도 숨기기를 켠 새 종류는 이름 휴가 제목으로 가린다")
    void calendarMasksHiddenCustomTypeAsNameLeave() {
        // given: 숨기기를 켠 "난임치료" 승인 휴가(804)
        LeaveType fertility = new LeaveType("FERTILITY", "난임치료", BigDecimal.ZERO, true, false, false, "#ec4899", 8)
                .hideFromCoworkers(true);
        LeaveRequest fertilityRequest = request(804L, devMember, LeaveRequestStatus.APPROVED, fertility);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(fertilityRequest));

        // when & then: 같은 팀 동료에게는 "직원6 - 휴가"로 가린 제목, 맡은 팀장에게는 가릴 것 없음
        assertThat(service.hiddenLeaveTitles(devColleague.getId(), List.of(804L)))
                .containsExactly(java.util.Map.entry(804L, "직원6 - 휴가"));
        assertThat(service.hiddenLeaveTitles(devLead.getId(), List.of(804L))).isEmpty();
    }

    // 건강·가족사가 드러나지 않게 다른 직원에게는 병가·경조사 종류를 "휴가"(숨김 색)로만 보여 준다(c29447b).
    @Test
    @DisplayName("동료의 병가는 다른 직원에게 종류 없이 휴가로만 보인다")
    void colleaguesSickLeaveShownToOthersAsPlainLeave() {
        // given: 그날 직원8 연차(800), 직원6 병가(802)·경조사(803)
        setUpDayWithSickAndCondolence();

        // when & then: 다른 팀 직원에게 병가·경조사 두 건 모두 "휴가"와 숨김 색, 같은 팀 동료에게도 경조사는 "휴가"
        assertThat(service.leavesOnDay(salesMember.getId(), TUE))
                .filteredOn(l -> l.id() >= 802L)
                .allSatisfy(l -> {
                    assertThat(l.leaveTypeName()).isEqualTo("휴가");
                    assertThat(l.leaveTypeColor()).isEqualTo(LeaveRequestDtos.HIDDEN_TYPE_COLOR);
                })
                .hasSize(2);
        assertThat(service.leavesOnDay(devColleague.getId(), TUE)).filteredOn(l -> l.id() == 803L)
                .extracting(LeaveRequestDtos.DayLeave::leaveTypeName).containsExactly("휴가"); // 같은 팀 동료도
    }

    // 결재·관리해야 하는 사람(본인·맡은 팀장·인사관리자)에게는 숨긴 종류도 그대로 보여야 한다.
    @Test
    @DisplayName("병가 경조사는 본인 맡은 팀장 인사관리자에게는 그대로 보인다")
    void sickAndCondolenceVisibleToOwnerLeadAndHr() {
        // given: 그날 직원8 연차, 직원6 병가·경조사
        setUpDayWithSickAndCondolence();

        // when & then: 본인·개발팀장·인사관리자에게는 "병가", 다른 팀 팀장에게는 "휴가"
        assertThat(typeShownTo(devMember, 802L)).isEqualTo("병가");
        assertThat(typeShownTo(devLead, 802L)).isEqualTo("병가");
        assertThat(typeShownTo(hrAdmin, 802L)).isEqualTo("병가");
        assertThat(typeShownTo(salesLead, 802L)).isEqualTo("휴가"); // 다른 팀 팀장은 맡은 사람이 아님
    }

    // 숨기기를 켜지 않은 연차 같은 일반 휴가는 누구에게나 종류가 보인다.
    @Test
    @DisplayName("연차 같은 일반 휴가는 누구에게나 종류가 보인다")
    void regularLeaveTypeVisibleToEveryone() {
        // when & then: 다른 팀 직원에게 직원8의 휴가가 "연차"로 보임
        assertThat(service.leavesOnDay(salesMember.getId(), TUE)).filteredOn(l -> l.id() == 800L)
                .extracting(LeaveRequestDtos.DayLeave::leaveTypeName).containsExactly("연차");
    }

    // 캘린더 일정 제목: 가릴 휴가만 "이름 - 휴가"로 돌려주고, 일반 휴가와 볼 권한이 있는 사람에게는 돌려주지 않는다.
    @Test
    @DisplayName("캘린더 일정에서 가릴 휴가는 이름 휴가 제목으로 돌려준다")
    void calendarReturnsMaskedLeaveAsNameLeaveTitle() {
        // given: 직원6 병가(802), 직원8 연차(800)
        LeaveRequest sickRequest = request(802L, devMember, LeaveRequestStatus.APPROVED, sick);
        LeaveRequest annualRequest = request(800L, devColleague, LeaveRequestStatus.APPROVED, annual);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(sickRequest, annualRequest));

        // when & then: 다른 팀 직원에게는 병가만 "직원6 - 휴가", 맡은 팀장에게는 가릴 것 없음
        assertThat(service.hiddenLeaveTitles(salesMember.getId(), List.of(800L, 802L)))
                .containsExactly(java.util.Map.entry(802L, "직원6 - 휴가"));
        assertThat(service.hiddenLeaveTitles(devLead.getId(), List.of(800L, 802L))).isEmpty();
    }

    // 종류를 가려도 반차·시간차 표시는 남긴다: 언제 자리에 없는지는 동료도 알아야 한다(b2329c3).
    @Test
    @DisplayName("가린 제목에도 반차 표시는 남긴다")
    void maskedTitleKeepsHalfDayLabel() {
        // given: 직원6의 경조사 오후 반차(생일 반차 같은)
        LeaveRequest birthdayHalfRequest = request(803L, devMember, LeaveRequestStatus.APPROVED, condolence);
        ReflectionTestUtils.setField(birthdayHalfRequest, "halfDayPart", com.company.leave.leave.domain.HalfDayPart.PM);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(birthdayHalfRequest));

        // when & then: 다른 팀 직원에게 "직원6 - 휴가 오후 반차"
        assertThat(service.hiddenLeaveTitles(salesMember.getId(), List.of(803L)))
                .containsExactly(java.util.Map.entry(803L, "직원6 - 휴가 오후 반차"));
    }

    // 그날 직원8 연차(800), 직원6 병가(802)·경조사(803)가 있는 상태로 바꾼다
    private void setUpDayWithSickAndCondolence() {
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE))).thenReturn(List.of(
                request(800L, devColleague, LeaveRequestStatus.APPROVED),
                request(802L, devMember, LeaveRequestStatus.APPROVED, sick),
                request(803L, devMember, LeaveRequestStatus.APPROVED, condolence)));
    }

    // 이 사람이 날짜 상세에서 보는 그 휴가의 종류 이름
    private String typeShownTo(Employee caller, long requestId) {
        return service.leavesOnDay(caller.getId(), TUE).stream().filter(l -> l.id() == requestId)
                .map(LeaveRequestDtos.DayLeave::leaveTypeName).findFirst().orElseThrow();
    }

    // --- helpers ---

    // 이 사람이 날짜 상세에서 보는 휴가 id 목록
    private List<Long> visibleRequestIds(Employee caller) {
        return service.leavesOnDay(caller.getId(), TUE).stream().map(LeaveRequestDtos.DayLeave::id).toList();
    }

    // 부서 하나(id·이름)
    private Department department(Long id, String name) {
        Department department = new Department(name, null, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 직원 id 와 소속 부서, 권한(가장 높은 것 하나)으로 직원을 만든다. 이름은 "직원{id}"
    private Employee employee(Long id, Department department, Role... roles) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(Role.highest(roles))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        lenient().when(employeeService.getEntity(id)).thenReturn(employee);
        return employee;
    }

    // 화요일 하루 연차(사유 "개인 사정")
    private LeaveRequest request(long id, Employee employee, LeaveRequestStatus status) {
        return request(id, employee, status, annual);
    }

    // 그 종류로 화요일 하루, 정한 상태의 신청
    private LeaveRequest request(long id, Employee employee, LeaveRequestStatus status, LeaveType type) {
        LeaveRequest request = new LeaveRequest(employee, type, TUE, TUE,
                BigDecimal.ONE, BigDecimal.ONE, 2027, "개인 사정");
        ReflectionTestUtils.setField(request, "id", id);
        ReflectionTestUtils.setField(request, "status", status);
        return request;
    }
}
