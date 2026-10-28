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
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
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
    private final LeaveType 연차 = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    private Employee 개발팀장;
    private Employee 개발팀원;
    private Employee 개발동료;
    private Employee 영업팀장;
    private Employee 영업팀원;
    private Employee 인사관리자;

    // 공통 준비: 개발팀(팀장 2, 팀원 6·8)·영업팀(팀장 4, 팀원 9)·경영지원팀(인사관리자 11), 화요일에 직원8의 승인 연차(800)와
    // 직원6의 결재 대기 연차(801)가 있다
    @BeforeEach
    void setUp() {
        service = new LeaveRequestService(requestRepository, leaveTypeService, employeeService, balanceService,
                holidayRepository, new WorkdayCalculator(), policyService,
                new LeavePeriodCalculator(new LeaveAccrualCalculator(), new WorkdayCalculator(),
                        com.company.leave.leave.accrual.ServiceAwardLookup.NONE, TestClock.CLOCK),
                calendarEventRepository, notificationService, departmentRepository, blackoutPeriodRepository,
                eventPublisher,
                new LeaveMessenger(notificationService, eventPublisher, new com.company.leave.mail.AccountMailProperties(
                        "noreply@company.com", "http://localhost:5173")),
                org.mockito.Mockito.mock(com.company.leave.audit.AuditService.class), TestClock.CLOCK);

        Department 개발팀 = 부서(2L, "개발팀");
        Department 영업팀 = 부서(4L, "영업팀");
        Department 경영지원팀 = 부서(5L, "경영지원팀");
        개발팀장 = 직원(2L, 개발팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        개발팀원 = 직원(6L, 개발팀, Role.EMPLOYEE);
        개발동료 = 직원(8L, 개발팀, Role.EMPLOYEE);
        영업팀장 = 직원(4L, 영업팀, Role.EMPLOYEE, Role.TEAM_LEAD);
        영업팀원 = 직원(9L, 영업팀, Role.EMPLOYEE);
        인사관리자 = 직원(11L, 경영지원팀, Role.EMPLOYEE, Role.HR_ADMIN);
        lenient().when(departmentRepository.findByLeadId(2L)).thenReturn(List.of(개발팀));
        lenient().when(departmentRepository.findByLeadId(4L)).thenReturn(List.of(영업팀));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L));
        lenient().when(departmentRepository.findSubtreeIds(4L)).thenReturn(List.of(4L));

        LeaveRequest 승인 = 신청(800L, 개발동료, LeaveRequestStatus.APPROVED);
        LeaveRequest 대기 = 신청(801L, 개발팀원, LeaveRequestStatus.PENDING);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE)))
                .thenReturn(List.of(승인, 대기));
    }

    // 승인 휴가는 캘린더처럼 모두에게 보이지만, 결재 대기는 결재와 무관한 사람에게 보이면 안 된다.
    @Test
    void 승인된_휴가는_다른_팀_일반_직원에게도_보이지만_결재_대기_휴가는_안_보인다() {
        // when & then: 다른 팀 일반 직원에게는 승인 건(800)만
        assertThat(보이는_신청(영업팀원)).containsExactly(800L);
    }

    // 본인은 자기 결재 대기 휴가를 보고, 화면에서 "나"로 표시할 수 있어야 한다.
    @Test
    void 결재_대기_휴가는_본인에게_보이고_나로_표시된다() {
        // when: 직원6 본인이 그날을 조회
        List<LeaveRequestDtos.DayLeave> leaves = service.leavesOnDay(개발팀원.getId(), TUE);

        // then: 승인 건과 본인 대기 건 모두, "나" 표시는 본인 건(801)만
        assertThat(leaves).extracting(LeaveRequestDtos.DayLeave::id).containsExactlyInAnyOrder(800L, 801L);
        assertThat(leaves).filteredOn(LeaveRequestDtos.DayLeave::mine)
                .extracting(LeaveRequestDtos.DayLeave::id).containsExactly(801L);
    }

    // 결재할 사람(맡은 팀장)은 결재 대기 휴가를 봐야 한다.
    @Test
    void 결재_대기_휴가는_해당_팀장에게_보인다() {
        // when & then: 개발팀장에게 두 건 모두
        assertThat(보이는_신청(개발팀장)).containsExactlyInAnyOrder(800L, 801L);
    }

    // 인사관리자는 모든 신청을 결재할 수 있어 결재 대기도 본다.
    @Test
    void 결재_대기_휴가는_인사관리자에게_보인다() {
        // when & then: 인사관리자에게 두 건 모두
        assertThat(보이는_신청(인사관리자)).containsExactlyInAnyOrder(800L, 801L);
    }

    // 같은 팀이어도 결재할 수 없는 동료에게 결재 대기는 보이지 않는다.
    @Test
    void 결재_대기_휴가는_같은_팀_동료에게_안_보인다() {
        // when & then: 같은 팀 직원8에게는 승인 건만
        assertThat(보이는_신청(개발동료)).containsExactly(800L);
    }

    // 팀장이어도 다른 팀 직원의 결재 대기는 결재할 수 없으니 보이지 않는다.
    @Test
    void 결재_대기_휴가는_다른_팀_팀장에게_안_보인다() {
        // when & then: 영업팀장에게는 승인 건만
        assertThat(보이는_신청(영업팀장)).containsExactly(800L);
    }

    // 날짜 상세는 여러 사람이 보는 화면이라 휴가 사유(개인 사정)를 응답에 싣지 않는다.
    @Test
    void 응답에_휴가_사유가_없다() {
        // when & then: 응답 항목에 사유(reason) 필드가 없고, 실제 응답에도 사유 글이 없다
        List<String> fields = Arrays.stream(LeaveRequestDtos.DayLeave.class.getRecordComponents())
                .map(RecordComponent::getName).toList();
        assertThat(fields).noneMatch(name -> name.toLowerCase().contains("reason"));

        assertThat(service.leavesOnDay(개발팀장.getId(), TUE).toString()).doesNotContain("개인 사정");
    }

    // --- 동료에게 종류 숨기기(기본 데이터의 병가·경조사) ---

    // 기본 데이터처럼 "동료에게 종류 숨기기"를 켠 병가·경조사(아래 테스트용)
    private final LeaveType 병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#ef4444", 5)
            .hideFromCoworkers(true);
    private final LeaveType 경조사 = new LeaveType("CONDOLENCE", "경조사 휴가", BigDecimal.ZERO, true, false, false,
            "#f59e0b", 4).hideFromCoworkers(true);

    // L15: 예전에는 병가·경조사 코드만 숨겨 관리자가 새로 만든 민감한 종류(예: 난임치료)는 그대로 보였다.
    @Test
    void 관리자가_새로_만든_종류도_숨기기를_켜면_동료에게_휴가로만_보인다() {
        // given: 숨기기를 켠 새 종류 "난임치료", 직원6의 승인 휴가
        LeaveType 난임치료 = new LeaveType("FERTILITY", "난임치료", BigDecimal.ZERO, true, false, false, "#ec4899", 8)
                .hideFromCoworkers(true);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE)))
                .thenReturn(List.of(신청(804L, 개발팀원, LeaveRequestStatus.APPROVED, 난임치료)));

        // when & then: 같은 팀 동료·다른 팀 직원에게는 "휴가", 본인·맡은 팀장·인사관리자에게는 "난임치료"
        assertThat(종류(개발동료, 804L)).isEqualTo("휴가");
        assertThat(종류(영업팀원, 804L)).isEqualTo("휴가");
        assertThat(종류(개발팀원, 804L)).isEqualTo("난임치료");
        assertThat(종류(개발팀장, 804L)).isEqualTo("난임치료");
        assertThat(종류(인사관리자, 804L)).isEqualTo("난임치료");
    }

    // L15 반대쪽: 판단은 종류 설정으로만 한다. 코드가 SICK 이어도 숨기기를 끄면 누구에게나 보인다.
    @Test
    void 숨기기를_끈_종류는_코드가_병가여도_누구에게나_보인다() {
        // given: 숨기기를 끈 병가(코드 SICK)와 일반 종류 리프레시, 직원6의 승인 휴가 두 건
        LeaveType 공개_병가 = new LeaveType("SICK", "병가", BigDecimal.ZERO, false, false, false, "#ef4444", 5);
        LeaveType 리프레시 = new LeaveType("REFRESH", "리프레시", BigDecimal.ZERO, true, false, false, "#22c55e", 9);
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE))).thenReturn(List.of(
                신청(805L, 개발팀원, LeaveRequestStatus.APPROVED, 공개_병가),
                신청(806L, 개발팀원, LeaveRequestStatus.APPROVED, 리프레시)));

        // when & then: 다른 팀 직원에게도 "병가", "리프레시" 그대로
        assertThat(종류(영업팀원, 805L)).isEqualTo("병가");
        assertThat(종류(영업팀원, 806L)).isEqualTo("리프레시");
    }

    // L15: 캘린더 일정 제목도 날짜 상세와 같은 기준으로 가려야 한다(새로 만든 종류 포함).
    @Test
    void 캘린더_일정에서도_숨기기를_켠_새_종류는_이름_휴가_제목으로_가린다() {
        // given: 숨기기를 켠 "난임치료" 승인 휴가(804)
        LeaveType 난임치료 = new LeaveType("FERTILITY", "난임치료", BigDecimal.ZERO, true, false, false, "#ec4899", 8)
                .hideFromCoworkers(true);
        LeaveRequest 신청건 = 신청(804L, 개발팀원, LeaveRequestStatus.APPROVED, 난임치료);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(신청건));

        // when & then: 같은 팀 동료에게는 "직원6 - 휴가"로 가린 제목, 맡은 팀장에게는 가릴 것 없음
        assertThat(service.hiddenLeaveTitles(개발동료.getId(), List.of(804L)))
                .containsExactly(java.util.Map.entry(804L, "직원6 - 휴가"));
        assertThat(service.hiddenLeaveTitles(개발팀장.getId(), List.of(804L))).isEmpty();
    }

    // 건강·가족사가 드러나지 않게 다른 직원에게는 병가·경조사 종류를 "휴가"(숨김 색)로만 보여 준다(c29447b).
    @Test
    void 동료의_병가는_다른_직원에게_종류_없이_휴가로만_보인다() {
        // given: 그날 직원8 연차(800), 직원6 병가(802)·경조사(803)
        병가와_경조사가_있는_날();

        // when & then: 다른 팀 직원에게 병가·경조사 두 건 모두 "휴가"와 숨김 색, 같은 팀 동료에게도 경조사는 "휴가"
        assertThat(service.leavesOnDay(영업팀원.getId(), TUE))
                .filteredOn(l -> l.id() >= 802L)
                .allSatisfy(l -> {
                    assertThat(l.leaveTypeName()).isEqualTo("휴가");
                    assertThat(l.leaveTypeColor()).isEqualTo(LeaveRequestDtos.HIDDEN_TYPE_COLOR);
                })
                .hasSize(2);
        assertThat(service.leavesOnDay(개발동료.getId(), TUE)).filteredOn(l -> l.id() == 803L)
                .extracting(LeaveRequestDtos.DayLeave::leaveTypeName).containsExactly("휴가"); // 같은 팀 동료도
    }

    // 결재·관리해야 하는 사람(본인·맡은 팀장·인사관리자)에게는 숨긴 종류도 그대로 보여야 한다.
    @Test
    void 병가_경조사는_본인_맡은_팀장_인사관리자에게는_그대로_보인다() {
        // given: 그날 직원8 연차, 직원6 병가·경조사
        병가와_경조사가_있는_날();

        // when & then: 본인·개발팀장·인사관리자에게는 "병가", 다른 팀 팀장에게는 "휴가"
        assertThat(종류(개발팀원, 802L)).isEqualTo("병가");
        assertThat(종류(개발팀장, 802L)).isEqualTo("병가");
        assertThat(종류(인사관리자, 802L)).isEqualTo("병가");
        assertThat(종류(영업팀장, 802L)).isEqualTo("휴가"); // 다른 팀 팀장은 맡은 사람이 아님
    }

    // 숨기기를 켜지 않은 연차 같은 일반 휴가는 누구에게나 종류가 보인다.
    @Test
    void 연차_같은_일반_휴가는_누구에게나_종류가_보인다() {
        // when & then: 다른 팀 직원에게 직원8의 휴가가 "연차"로 보임
        assertThat(service.leavesOnDay(영업팀원.getId(), TUE)).filteredOn(l -> l.id() == 800L)
                .extracting(LeaveRequestDtos.DayLeave::leaveTypeName).containsExactly("연차");
    }

    // 캘린더 일정 제목: 가릴 휴가만 "이름 - 휴가"로 돌려주고, 일반 휴가와 볼 권한이 있는 사람에게는 돌려주지 않는다.
    @Test
    void 캘린더_일정에서_가릴_휴가는_이름_휴가_제목으로_돌려준다() {
        // given: 직원6 병가(802), 직원8 연차(800)
        LeaveRequest 병가신청 = 신청(802L, 개발팀원, LeaveRequestStatus.APPROVED, 병가);
        LeaveRequest 연차신청 = 신청(800L, 개발동료, LeaveRequestStatus.APPROVED, 연차);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(병가신청, 연차신청));

        // when & then: 다른 팀 직원에게는 병가만 "직원6 - 휴가", 맡은 팀장에게는 가릴 것 없음
        assertThat(service.hiddenLeaveTitles(영업팀원.getId(), List.of(800L, 802L)))
                .containsExactly(java.util.Map.entry(802L, "직원6 - 휴가"));
        assertThat(service.hiddenLeaveTitles(개발팀장.getId(), List.of(800L, 802L))).isEmpty();
    }

    // 종류를 가려도 반차·시간차 표시는 남긴다: 언제 자리에 없는지는 동료도 알아야 한다(b2329c3).
    @Test
    void 가린_제목에도_반차_표시는_남긴다() {
        // given: 직원6의 경조사 오후 반차(생일 반차 같은)
        LeaveRequest 생일반차 = 신청(803L, 개발팀원, LeaveRequestStatus.APPROVED, 경조사);
        ReflectionTestUtils.setField(생일반차, "halfDayPart", com.company.leave.leave.domain.HalfDayPart.PM);
        lenient().when(requestRepository.findAllById(any())).thenReturn(List.of(생일반차));

        // when & then: 다른 팀 직원에게 "직원6 - 휴가 오후 반차"
        assertThat(service.hiddenLeaveTitles(영업팀원.getId(), List.of(803L)))
                .containsExactly(java.util.Map.entry(803L, "직원6 - 휴가 오후 반차"));
    }

    // 그날 직원8 연차(800), 직원6 병가(802)·경조사(803)가 있는 상태로 바꾼다
    private void 병가와_경조사가_있는_날() {
        lenient().when(requestRepository.findByStatusInOverlapping(any(), eq(TUE), eq(TUE))).thenReturn(List.of(
                신청(800L, 개발동료, LeaveRequestStatus.APPROVED),
                신청(802L, 개발팀원, LeaveRequestStatus.APPROVED, 병가),
                신청(803L, 개발팀원, LeaveRequestStatus.APPROVED, 경조사)));
    }

    // 이 사람이 날짜 상세에서 보는 그 휴가의 종류 이름
    private String 종류(Employee caller, long requestId) {
        return service.leavesOnDay(caller.getId(), TUE).stream().filter(l -> l.id() == requestId)
                .map(LeaveRequestDtos.DayLeave::leaveTypeName).findFirst().orElseThrow();
    }

    // --- helpers ---

    // 이 사람이 날짜 상세에서 보는 휴가 id 목록
    private List<Long> 보이는_신청(Employee caller) {
        return service.leavesOnDay(caller.getId(), TUE).stream().map(LeaveRequestDtos.DayLeave::id).toList();
    }

    // 부서 하나(id·이름)
    private Department 부서(Long id, String name) {
        Department department = new Department(name, null, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    // 직원 id 와 소속 부서, 권한(가장 높은 것 하나)으로 직원을 만든다. 이름은 "직원{id}"
    private Employee 직원(Long id, Department department, Role... roles) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(Role.highest(roles))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        lenient().when(employeeService.getEntity(id)).thenReturn(employee);
        return employee;
    }

    // 화요일 하루 연차(사유 "개인 사정")
    private LeaveRequest 신청(long id, Employee employee, LeaveRequestStatus status) {
        return 신청(id, employee, status, 연차);
    }

    // 그 종류로 화요일 하루, 정한 상태의 신청
    private LeaveRequest 신청(long id, Employee employee, LeaveRequestStatus status, LeaveType type) {
        LeaveRequest request = new LeaveRequest(employee, type, TUE, TUE,
                BigDecimal.ONE, BigDecimal.ONE, 2027, "개인 사정");
        ReflectionTestUtils.setField(request, "id", id);
        ReflectionTestUtils.setField(request, "status", status);
        return request;
    }
}
