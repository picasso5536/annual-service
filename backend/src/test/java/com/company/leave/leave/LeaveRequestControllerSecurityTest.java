package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.domain.LeaveRequestStatus;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 실제 메서드 인가 프록시와 HTTP 예외 처리를 검증한다. DB·Flyway는 기동하지 않는다.
 *
 * <p>휴가 신청 API({@code /api/leave-requests}) 중 역할이 갈리는 곳을 지킨다(policy-overview 6장 결재, 8장 인사관리자 직접 처리).
 * <ul>
 *   <li>결재함·승인·반려·취소 결재·휴가 목록·남의 잔액: 팀장 이상(TEAM_LEAD·HR_ADMIN·SYSTEM_ADMIN). 일반 직원은 403.
 *       결재는 한 번이면 확정되는 단일 결재다(commit f15931c).</li>
 *   <li>강제 등록: 인사관리자·시스템 관리자만. 팀장도 403.</li>
 *   <li>취소: 역할 제한 없이 서비스가 본인·대리 취소 가능 여부를 판단한다.</li>
 * </ul>
 * 로그인 사용자는 1번 직원이며 {@code UserPrincipal} 이 상위 역할에 하위 역할 권한을 펼쳐 넣는다.
 */
@DisplayName("휴가 결재 API 인가")
class LeaveRequestControllerSecurityTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private LeaveRequestService service;
    private LeaveBalanceService balances;
    private MockMvc mvc;

    // 메서드 보안(@PreAuthorize)이 켜진 작은 컨텍스트에 컨트롤러와 mock 서비스만 올리고, 실제 예외 처리기로 MockMvc 구성
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(LeaveRequestService.class);
        balances = mock(LeaveBalanceService.class);
        context.register(MethodSecurity.class);
        context.registerBean(LeaveRequestService.class, () -> service);
        context.registerBean(LeaveBalanceService.class, () -> balances);
        context.registerBean(LeaveRequestController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(LeaveRequestController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 단일 결재: 팀장·인사관리자·시스템 관리자 누구든 결재함을 보고 승인·반려·취소 결재를 할 수 있어야 한다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자와 팀장은 결재함 승인 반려 취소 결재 API를 쓸 수 있다")
    void hrSystemAdminAndLeadCanUseApprovalApis() throws Exception {
        // when & then: 세 역할 각각 결재함 조회와 10번 휴가 승인·반려·취소 승인·취소 반려가 모두 200
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN, Role.TEAM_LEAD)) {
            authenticate(Set.of(role));
            mvc.perform(get("/api/leave-requests/pending")).andExpect(status().isOk());
            for (String action : List.of("approve", "reject", "cancel/approve", "cancel/reject")) {
                mvc.perform(post("/api/leave-requests/10/" + action).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"변경\"}")).andExpect(status().isOk());
            }
        }
        // then: 역할마다 한 번씩(3회) 로그인한 1번 직원 이름으로 서비스까지 전달됨(반려는 사유까지)
        verify(service, org.mockito.Mockito.times(3)).approve(10L, 1L);
        verify(service, org.mockito.Mockito.times(3)).reject(10L, 1L, "변경");
        verify(service, org.mockito.Mockito.times(3)).approveCancellation(10L, 1L);
        verify(service, org.mockito.Mockito.times(3)).rejectCancellation(10L, 1L, "변경");
    }

    // 일반 직원은 결재자가 아니다. 서비스에 닿기 전에 메서드 보안에서 막혀야 한다.
    @Test
    @DisplayName("일반 직원은 결재 API에서 서비스 호출 전에 403을 받는다")
    void employeeGets403FromApprovalApisBeforeService() throws Exception {
        // given: 일반 직원으로 로그인
        authenticate(Set.of(Role.EMPLOYEE));
        // when & then: 결재함·승인·반려·취소 결재 모두 403
        assertApprovalForbidden();
        // then: 휴가·잔액 서비스는 한 번도 호출되지 않음
        verifyNoInteractions(service, balances);
    }

    // 강제 등록(남의 휴가를 결재 없이 등록)은 인사관리자 권한이다. 팀장은 결재자여도 쓸 수 없다(policy-overview 8장).
    @Test
    @DisplayName("강제 등록은 인사관리자와 시스템 관리자만 쓸 수 있다")
    void forceRegisterOnlyForHrAndSystemAdmin() throws Exception {
        // given: 20번 직원의 2026-09-01 하루 휴가 강제 등록 요청
        String body = """
                {"employeeId":20,"leaveTypeId":1,"startDate":"2026-09-01","endDate":"2026-09-01","reason":"병원"}
                """;
        // when & then: 팀장·일반 직원은 403
        for (Role role : List.of(Role.TEAM_LEAD, Role.EMPLOYEE)) {
            authenticate(Set.of(role));
            mvc.perform(post("/api/leave-requests/register").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden());
        }
        // then: 여기까지 서비스 호출 없음
        verifyNoInteractions(service);
        // when & then: 인사관리자·시스템 관리자는 200
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            authenticate(Set.of(role));
            mvc.perform(post("/api/leave-requests/register").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());
        }
        // then: 두 번 모두 등록이 서비스까지 전달됨
        verify(service, org.mockito.Mockito.times(2)).register(eq(1L), any());
    }

    // 결재함 "휴가 목록": 결재자만 보고, 검색 조건을 그대로 넘기며, 한 쪽 크기는 아무리 크게 요청해도 100건으로 묶는다.
    @Test
    @DisplayName("휴가 목록은 결재자만 보고 상태와 기간과 고른 부서를 받아 넘기며 한 쪽은 최대 100건이다")
    void leaveListForApproversPassesFiltersAndCapsPageAt100() throws Exception {
        // given: 검색 결과는 빈 페이지
        when(service.search(anyLong(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(Page.empty());
        // when & then: 일반 직원은 403, 서비스 호출 없음
        authenticate(Set.of(Role.EMPLOYEE));
        mvc.perform(get("/api/leave-requests")).andExpect(status().isForbidden());
        verifyNoInteractions(service);

        // when & then: 팀장이 검색어·상태 2개·2026년 기간·부서 3·4번, 한 쪽 500건으로 조회하면 200
        authenticate(Set.of(Role.TEAM_LEAD));
        mvc.perform(get("/api/leave-requests").param("keyword", "연구소")
                        .param("statuses", "APPROVED,CANCEL_REQUESTED")
                        .param("from", "2026-01-01").param("to", "2026-12-31").param("size", "500")
                        .param("departmentIds", "3,4"))
                .andExpect(status().isOk());
        // then: 조건은 그대로, 첫 페이지, 크기는 100으로 줄여 서비스에 전달
        verify(service).search(1L, "연구소",
                Set.of(LeaveRequestStatus.APPROVED, LeaveRequestStatus.CANCEL_REQUESTED),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), List.of(3L, 4L), 0, 100);
    }

    // 취소 API 는 역할 제한이 없고 서비스가 판단한다. 서비스의 FORBIDDEN 이 그대로 403 으로 나가야 한다.
    @Test
    @DisplayName("서비스가 대리 취소를 거부하면 403으로 응답한다")
    void returns403WhenServiceRejectsProxyCancel() throws Exception {
        // given: 시스템 관리자로 로그인, 서비스가 이 취소를 권한 없음으로 거부
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        when(service.cancel(anyLong(), anyLong(), any(), anyBoolean()))
                .thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
        // when & then: 본문 없이 10번 휴가 취소 → 403
        mvc.perform(post("/api/leave-requests/10/cancel")).andExpect(status().isForbidden());
        // then: 사유 없이(null), 강제 취소 표시 없이 서비스까지는 전달됨
        verify(service).cancel(10L, 1L, null, false);
    }

    // 시스템 관리자는 결재에서 인사관리자와 같다. 남의 잔액 조회도 허용하되, 볼 수 있는 직원인지 검사는 늘 거친다.
    @Test
    @DisplayName("시스템 관리자는 다른 직원의 잔액을 조회할 수 있다")
    void systemAdminCanViewOtherEmployeesBalance() throws Exception {
        // given: 시스템 관리자로 로그인
        authenticate(Set.of(Role.SYSTEM_ADMIN));
        // when & then: 20번 직원의 2027 기간 잔액 조회 → 200
        mvc.perform(get("/api/leave-requests/balances/20").param("year", "2027"))
                .andExpect(status().isOk());
        // then: 조회 권한 검사(팀장이면 자기 팀원만) 뒤 20번 직원 2027 기간 잔액을 읽음
        verify(service).assertCanViewEmployeeData(1L, 20L);
        verify(balances).getResponse(20L, 2027);
    }

    // 결재함 조회와 승인·반려·취소 승인·취소 반려가 모두 403 인지 확인
    private void assertApprovalForbidden() throws Exception {
        mvc.perform(get("/api/leave-requests/pending")).andExpect(status().isForbidden());
        for (String action : List.of("approve", "reject", "cancel/approve", "cancel/reject")) {
            mvc.perform(post("/api/leave-requests/10/" + action).contentType(MediaType.APPLICATION_JSON)
                    .content("{}")).andExpect(status().isForbidden());
        }
    }

    // 전에는 @Valid 가 없어 길이 검사가 돌지 않고, 강제 취소 사유가 DB 컬럼(500자)에 걸려 엉뚱한 409 가 났다(보안 점검 L1).
    // 한도는 그 뒤 알림 문구가 넘치지 않게 200자로 줄였다(2026-10-21 오류 분석 M1). 본문이 없는 본인 취소는 계속 돼야 한다.
    @Test
    @DisplayName("취소 사유가 200자를 넘으면 서비스 호출 전에 400이고 본문 없는 취소는 그대로 된다")
    void cancelReasonOver200Returns400AndBodylessCancelWorks() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 201자 사유로 취소 → 400, 서비스 호출 없음
        mvc.perform(post("/api/leave-requests/10/cancel").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"" + "가".repeat(201) + "\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);

        // when & then: 딱 200자 사유, 본문 없는 취소는 모두 200
        mvc.perform(post("/api/leave-requests/10/cancel").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"" + "가".repeat(200) + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/leave-requests/10/cancel")).andExpect(status().isOk());
        // then: 200자 사유와 사유 없음(null)이 그대로 서비스에 전달됨
        verify(service).cancel(10L, 1L, "가".repeat(200), false);
        verify(service).cancel(10L, 1L, null, false);
    }

    // 2026-10-27: 강제 취소 창은 force=true 를 보내 관리자 본인 휴가도 강제 취소한다. 본문의 표시가 서비스까지 가야 한다.
    @Test
    @DisplayName("강제 취소 표시는 서비스까지 전달된다")
    void forceCancelFlagReachesService() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 사유와 force=true 로 취소 → 200
        mvc.perform(post("/api/leave-requests/10/cancel").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"근태 정정\",\"force\":true}"))
                .andExpect(status().isOk());
        // then: 사유와 강제 취소 표시가 그대로 서비스에 전달됨
        verify(service).cancel(10L, 1L, "근태 정정", true);
    }

    // 1번 직원을 주어진 역할로 로그인시킨다. 시스템 관리자면 시스템 계정(admin)으로 만든다.
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("admin").name("관리자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
