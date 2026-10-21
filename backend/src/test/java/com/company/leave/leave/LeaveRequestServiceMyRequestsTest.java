package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

/**
 * 내 휴가 › 신청 내역: "지난 휴가 보기"를 끄면 끝나는 날이 오늘 이후인 휴가만 서버가 골라 준다(페이지가 비지 않게).
 *
 * <p>화면의 '지난 휴가 보기' 체크박스와 함께 추가됨(commit 4d05759).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("내 휴가 신청 내역의 지난 휴가 보기")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveRequestServiceMyRequestsTest {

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
    @Mock private ApplicationEventPublisher eventPublisher;

    private LeaveRequestService service;
    private final PageRequest 첫_페이지 = PageRequest.of(0, 20);

    // 저장소만 mock 인 실제 LeaveRequestService(계산기는 실제 객체)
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
    }

    // "지난 휴가 보기"를 켜면 날짜로 거르지 않은 전체 신청 내역(최신 신청순)을 준다.
    @Test
    void 지난_휴가도_보면_전체_목록을_그대로_준다() {
        // given: 10번 직원의 전체 신청 내역 조회
        when(requestRepository.findByEmployeeIdOrderByCreatedAtDescIdDesc(10L, 첫_페이지)).thenReturn(Page.empty());

        // when: 지난 휴가 보기를 켜고 첫 페이지 조회
        service.myRequests(10L, true, 첫_페이지);

        // then: 끝나는 날로 거르는 조회는 쓰지 않음
        verify(requestRepository, never())
                .findByEmployeeIdAndEndDateGreaterThanEqualOrderByCreatedAtDescIdDesc(anyLong(), any(), any());
    }

    // 화면에서 걸러 내면 페이지가 비거나 덜 찬다. 그래서 서버 쿼리에서 끝나는 날 ≥ 오늘로 거른다(오늘 끝나는 휴가는 포함).
    @Test
    void 지난_휴가를_빼면_끝나는_날이_오늘_이후인_것만_찾는다() {
        // given: 끝나는 날로 거른 조회 결과가 비어 있음
        when(requestRepository.findByEmployeeIdAndEndDateGreaterThanEqualOrderByCreatedAtDescIdDesc(
                eq(10L), any(), eq(첫_페이지))).thenReturn(Page.empty());

        // when & then: 지난 휴가 보기를 끄고 조회하면 빈 페이지
        assertThat(service.myRequests(10L, false, 첫_페이지)).isEmpty();

        // then: 기준일은 오늘이고, 전체 내역 조회는 쓰지 않음
        verify(requestRepository).findByEmployeeIdAndEndDateGreaterThanEqualOrderByCreatedAtDescIdDesc(
                10L, LocalDate.now(TestClock.CLOCK), 첫_페이지);
        verify(requestRepository, never()).findByEmployeeIdOrderByCreatedAtDescIdDesc(anyLong(), any());
    }
}
