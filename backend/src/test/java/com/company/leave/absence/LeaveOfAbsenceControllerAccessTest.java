package com.company.leave.absence;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 휴직 API 인가: 신청·내 기록·철회는 누구나, 결재(대기 목록·대기 수·승인·반려)와 휴직 목록은 팀장 이상(건마다 결재할 수
 * 있는지·목록 범위는 서비스가 다시 본다, 휴가 목록과 같음), 직접 등록·기간 변경(조기 복직·연장)·취소는 인사관리자·시스템 관리자만.
 * 겹치는 휴가 미리보기(결정 7)는 그 동작과 같은 권한이다: 본인 신청 미리보기는 누구나(본인 것만), 승인·기간 변경 미리보기는
 * 팀장 이상(건마다 서비스가 다시 본다), 직접 등록 미리보기는 인사관리자만. DB 는 기동하지 않는다.
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 3("결재는 연차와 똑같다")·4·5("기간 변경(조기 복직·연장)과 취소는 인사관리자만"),
 * LeaveOfAbsenceController 의 @PreAuthorize.
 */
@DisplayName("휴직 API 인가")
class LeaveOfAbsenceControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private LeaveOfAbsenceService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(LeaveOfAbsenceService.class);
        when(service.list(any(), any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(Page.empty());
        context.register(MethodSecurity.class);
        context.registerBean(LeaveOfAbsenceService.class, () -> service);
        context.registerBean(LeaveOfAbsenceController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(LeaveOfAbsenceController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    /** 인사관리자만 쓰는 요청들 */
    private static List<MockHttpServletRequestBuilder> hrRequests() {
        return List.of(
                json(post("/api/absences/register"),
                        "{\"employeeId\":11,\"typeId\":1,\"startDate\":\"2027-01-04\",\"endDate\":\"2027-01-31\"}"),
                json(post("/api/absences/5/end-date"), "{\"endDate\":\"2027-03-31\"}"),
                json(post("/api/absences/5/cancel"), "{\"reason\":\"복직 일정 변경\"}"),
                get("/api/absences/impact").param("employeeId", "11").param("startDate", "2027-01-04")
                        .param("endDate", "2027-01-31"));
    }

    /** 결재자(팀장 이상)가 쓰는 요청들. 휴직 목록도 휴가 목록처럼 팀장 이상(범위는 서비스가 정한다) */
    private static List<MockHttpServletRequestBuilder> approverRequests() {
        return List.of(
                get("/api/absences"),
                get("/api/absences/pending"),
                get("/api/absences/pending/count"),
                post("/api/absences/5/approve"),
                json(post("/api/absences/5/reject"), "{\"reason\":\"인원 부족\"}"),
                get("/api/absences/5/impact"));
    }

    /** 누구나 쓰는 요청들 */
    private static List<MockHttpServletRequestBuilder> employeeRequests() {
        return List.of(
                get("/api/absences/me"),
                json(post("/api/absences"), "{\"typeId\":1,\"startDate\":\"2027-01-04\",\"endDate\":\"2027-01-31\"}"),
                post("/api/absences/5/withdraw"),
                get("/api/absences/impact/me").param("startDate", "2027-01-04").param("endDate", "2027-01-31"));
    }

    // 사원은 신청·철회만 한다. 결재와 인사관리자 요청은 403 이고 서비스까지 가지 않는다.
    @Test
    @DisplayName("사원은 신청과 철회만 하고 결재와 인사관리자 요청은 할 수 없다")
    void employeeCannotReachApproverOrHrEndpoints() throws Exception {
        // given: 사원으로 로그인
        authenticate(Role.EMPLOYEE, 11L);
        for (MockHttpServletRequestBuilder request : employeeRequests()) {
            // when & then: 신청·내 기록·철회는 200
            mvc.perform(request).andExpect(status().isOk());
        }
        for (MockHttpServletRequestBuilder request : approverRequests()) {
            // when & then: 결재 요청은 403
            mvc.perform(request).andExpect(status().isForbidden());
        }
        for (MockHttpServletRequestBuilder request : hrRequests()) {
            // when & then: 인사관리자 요청은 403
            mvc.perform(request).andExpect(status().isForbidden());
        }
        // then: 목록·승인·직접 등록은 서비스에 가지 않았다
        verify(service, times(0)).list(any(), any(), any(), any(), any(), anyInt(), anyInt());
        verify(service, times(0)).approve(anyLong(), anyLong());
        verify(service, times(0)).register(anyLong(), any());
        verify(service, times(0)).changeEndDate(anyLong(), anyLong(), any(), any());
    }

    // 결재는 연차와 같아 팀장도 결재함·승인·반려와 휴직 목록에 닿아야 한다(맡은 직원인지는 서비스가 본다).
    // 인사관리자 요청은 403.
    @Test
    @DisplayName("팀장은 휴직 목록과 결재 대기 승인 반려에 닿고 인사관리자 요청은 할 수 없다")
    void teamLeadReachesApprovalButNotHrEndpoints() throws Exception {
        // given: 팀장으로 로그인
        authenticate(Role.TEAM_LEAD, 10L);
        for (MockHttpServletRequestBuilder request : approverRequests()) {
            // when & then: 결재 요청은 200
            mvc.perform(request).andExpect(status().isOk());
        }
        for (MockHttpServletRequestBuilder request : hrRequests()) {
            // when & then: 인사관리자 요청은 403
            mvc.perform(request).andExpect(status().isForbidden());
        }
        // then: 목록과 승인은 팀장 본인 이름으로 서비스에 갔다(범위는 서비스가 이 ID 로 정한다)
        verify(service).list(eq(10L), any(), any(), any(), any(), anyInt(), anyInt());
        verify(service).approve(5L, 10L);
    }

    // 인사관리자와 시스템 관리자는 결재와 인사관리자 요청을 모두 쓴다(시스템 관리자는 인사관리자를 포함한다).
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 결재와 인사관리자 요청을 모두 쓸 수 있다")
    void hrAndSystemAdminReachEverything() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(role, 1L);
            for (MockHttpServletRequestBuilder request : approverRequests()) {
                // when & then: 200
                mvc.perform(request).andExpect(status().isOk());
            }
            for (MockHttpServletRequestBuilder request : hrRequests()) {
                // when & then: 200
                mvc.perform(request).andExpect(status().isOk());
            }
        }
        // then: 기간 변경과 취소가 두 번씩 불렸다
        verify(service, times(2)).changeEndDate(eq(1L), eq(5L), eq(LocalDate.of(2027, 3, 31)), any());
        verify(service, times(2)).cancel(1L, 5L, "복직 일정 변경");
    }

    // 반려·취소 사유가 비거나 기간 변경의 새 종료일이 없으면 서비스 전에 400 이다(@NotBlank·@NotNull). 사유 없는 반려·취소가 남지 않게.
    @Test
    @DisplayName("반려와 취소는 사유가 비고 기간 변경은 새 종료일이 없으면 서비스 전에 400")
    void blankReasonRejectedBeforeService() throws Exception {
        // given: 인사관리자
        authenticate(Role.HR_ADMIN, 1L);
        // when & then: 빈 반려 사유, 빈 취소 사유 → 400
        mvc.perform(json(post("/api/absences/5/reject"), "{\"reason\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/absences/5/cancel"), "{}")).andExpect(status().isBadRequest());
        // when & then: 새 종료일 없는 기간 변경 → 400
        mvc.perform(json(post("/api/absences/5/end-date"), "{}")).andExpect(status().isBadRequest());
        // then: 서비스는 불리지 않았다
        verify(service, times(0)).reject(anyLong(), anyLong(), any());
        verify(service, times(0)).cancel(anyLong(), anyLong(), any());
        verify(service, times(0)).changeEndDate(anyLong(), anyLong(), any(), any());
    }

    // 휴직 결정 7 미리보기: 각 미리보기는 그 동작과 같은 권한이다. 사원의 미리보기는 늘 본인 것만(로그인한 ID 로) 보고,
    // /impact/me 가 /{id}/impact 로 잘못 잡히지 않아야 한다. 기간 변경 미리보기는 결재자 경로를 쓰지만 서비스가 인사관리자인지 본다.
    @Test
    @DisplayName("겹치는 휴가 미리보기는 사원은 본인 것만 결재 미리보기는 팀장 이상 등록 미리보기는 인사관리자만")
    void impactPreviewsFollowTheirActionsPermissions() throws Exception {
        // given: 사원으로 로그인
        authenticate(Role.EMPLOYEE, 11L);
        // when & then: 본인 미리보기는 200, 결재·등록 미리보기는 403
        mvc.perform(get("/api/absences/impact/me").param("startDate", "2027-01-04").param("endDate", "2027-01-31"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/absences/5/impact")).andExpect(status().isForbidden());
        mvc.perform(get("/api/absences/impact").param("employeeId", "12").param("startDate", "2027-01-04")
                .param("endDate", "2027-01-31")).andExpect(status().isForbidden());
        // then: 본인 미리보기는 로그인한 ID 로 서비스에 갔고, 다른 미리보기는 서비스에 가지 않았다
        verify(service).myImpact(11L, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 31), null);
        verify(service, times(0)).absenceImpact(anyLong(), anyLong(), any());
        verify(service, times(0)).registerImpact(anyLong(), anyLong(), any(), any(), any());

        // given: 팀장으로 로그인
        authenticate(Role.TEAM_LEAD, 10L);
        // when & then: 연장 미리보기(endDate)는 결재자 경로로 서비스까지 간다(인사관리자인지는 서비스가 본다)
        mvc.perform(get("/api/absences/5/impact").param("endDate", "2027-03-31")).andExpect(status().isOk());
        // then: 팀장 본인 ID 와 새 종료일이 넘어갔다
        verify(service).absenceImpact(10L, 5L, LocalDate.of(2027, 3, 31));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    // 주어진 권한·ID 의 직원으로 로그인 상태를 만든다(시스템 관리자면 시스템 계정)
    private void authenticate(Role role, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(role)
                .systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
