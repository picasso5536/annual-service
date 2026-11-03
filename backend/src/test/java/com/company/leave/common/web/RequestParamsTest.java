package com.company.leave.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.EmployeeController;
import com.company.leave.employee.EmployeeExcelService;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.excel.ProtectedExportService;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveRequestController;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.security.UserPrincipal;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 목록 주소 조건의 빈 값 정리({@link RequestParams}): 결재함 휴가 목록(GET /api/leave-requests 의 statuses·departmentIds)과
 * 사용자 목록(GET /api/employees 의 departmentIds).
 * <p>지키는 규칙: 빈 값(null)은 빼고, 남는 것이 없으면 "조건 없음(전부)" — 주소에 그 조건이 아예 없을 때와 같다.
 * <p>근거: 2026-11-03 ZAP Z2 열린 항목(docs/decisions/2026-11-03-zap-active-scan.md). 고치기 전에 같은 요청을 보내 보니
 * {@code ?statuses=PENDING&statuses=} 는 [PENDING, null], {@code ?statuses=,} 는 [null] 로 서비스에 들어가 {@code IN} 조건이 됐다.
 * [null] 은 아무것도 맞지 않아 "전부"가 아니라 빈 목록이 됐다. 하나뿐인 {@code ?statuses=} 는 원래부터 빈 목록(전부)이었다.
 */
@DisplayName("목록 주소 조건의 빈 값")
class RequestParamsTest {

    private LeaveRequestService leaveRequestService;
    private EmployeeService employeeService;
    private MockMvc mvc;

    /** 실제 두 컨트롤러에 가짜 서비스(빈 페이지를 돌려줌)를 붙이고 인사관리자로 로그인한다. */
    @BeforeEach
    void setUp() {
        leaveRequestService = mock(LeaveRequestService.class);
        employeeService = mock(EmployeeService.class);
        when(leaveRequestService.search(anyLong(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(Page.empty());
        when(employeeService.search(any(), any())).thenReturn(Page.empty());
        mvc = MockMvcBuilders.standaloneSetup(
                        new LeaveRequestController(leaveRequestService, mock(LeaveBalanceService.class)),
                        new EmployeeController(employeeService, mock(EmployeeExcelService.class),
                                mock(SessionTerminator.class), mock(ProtectedExportService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        Employee hr = Employee.builder().email("hr@company.com").name("인사").role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(hr, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(hr);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // 빈 값만 빼야 한다. 순서를 바꾸거나 고른 값을 잃으면 화면이 고른 것과 다른 목록을 보인다.
    @Test
    @DisplayName("null 만 빼고 순서를 지키며 null 목록은 빈 목록이다")
    void dropsOnlyNullsKeepingOrderAndNullListIsEmpty() {
        // when & then: null 은 빠지고, null 목록·null 뿐인 목록은 빈 목록
        assertThat(RequestParams.withoutNulls(Arrays.asList(3L, null, 1L))).containsExactly(3L, 1L);
        assertThat(RequestParams.withoutNulls(Arrays.asList((Long) null, null))).isEmpty();
        assertThat(RequestParams.withoutNulls(null)).isEmpty();
        assertThat(RequestParams.withoutNullsSet(Arrays.asList(LeaveRequestStatus.PENDING, null)))
                .containsExactly(LeaveRequestStatus.PENDING);
    }

    // 결재함 목록: 고른 상태·부서 옆에 빈 값이 섞여도 고른 것만, 빈 값뿐이면 전부(조건 없음)여야 한다.
    @Test
    @DisplayName("결재함 목록은 빈 값을 빼고 남는 것이 없으면 조건 없음이다")
    void approvalListDropsBlanksAndNoneLeftMeansNoFilter() throws Exception {
        // when: 고른 값 + 빈 값
        mvc.perform(get("/api/leave-requests?statuses=PENDING&statuses=&departmentIds=3&departmentIds="))
                .andExpect(status().isOk());

        // then: 고른 값만 넘어간다
        assertThat(approvalFilters()).containsExactly(Set.of(LeaveRequestStatus.PENDING), List.of(3L));

        // when: 빈 값뿐(쉼표만)
        clearInvocations(leaveRequestService);
        mvc.perform(get("/api/leave-requests?statuses=,&departmentIds=,")).andExpect(status().isOk());

        // then: 빈 조건 = 조건이 아예 없을 때와 같다
        assertThat(approvalFilters()).containsExactly(Set.of(), List.of());
        clearInvocations(leaveRequestService);
        mvc.perform(get("/api/leave-requests")).andExpect(status().isOk());
        assertThat(approvalFilters()).containsExactly(Set.of(), List.of());
    }

    // 사용자 목록: 부서 트리에서 고른 부서 옆 빈 값은 빼고, 빈 값뿐이면 부서 조건 없음(전 직원)이어야 한다.
    @Test
    @DisplayName("사용자 목록의 부서 조건도 빈 값을 빼고 남는 것이 없으면 조건 없음이다")
    void userListDepartmentFilterDropsBlanksAndNoneLeftMeansNoFilter() throws Exception {
        // when & then: 고른 부서 + 빈 값 → 고른 부서만
        mvc.perform(get("/api/employees?departmentIds=3&departmentIds=")).andExpect(status().isOk());
        assertThat(userDepartmentFilter()).containsExactly(3L);

        // when & then: 빈 값뿐 → 부서 조건 없음
        clearInvocations(employeeService);
        mvc.perform(get("/api/employees?departmentIds=,")).andExpect(status().isOk());
        assertThat(userDepartmentFilter()).isEmpty();
    }

    /** 결재함 목록 서비스에 넘어간 [상태, 부서] */
    @SuppressWarnings("unchecked")
    private List<Collection<?>> approvalFilters() {
        ArgumentCaptor<Set<LeaveRequestStatus>> statuses = ArgumentCaptor.forClass(Set.class);
        ArgumentCaptor<Collection<Long>> departments = ArgumentCaptor.forClass(Collection.class);
        verify(leaveRequestService).search(anyLong(), any(), statuses.capture(), any(), any(), departments.capture(),
                anyInt(), anyInt());
        return List.of(statuses.getValue(), departments.getValue());
    }

    /** 사용자 목록 서비스에 넘어간 부서 조건 */
    private Set<Long> userDepartmentFilter() {
        ArgumentCaptor<EmployeeSearchCondition> condition = ArgumentCaptor.forClass(EmployeeSearchCondition.class);
        verify(employeeService).search(condition.capture(), any());
        return condition.getValue().departmentIds();
    }
}
