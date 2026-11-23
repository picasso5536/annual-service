package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 휴가 종류 API 인가: 목록은 누구나, 추가·수정은 인사관리자·시스템 관리자만. 삭제 API 는 없다(2026-10-27 사용자 결정:
 * 지난 휴가가 종류를 가리키므로 지우지 않고 비활성화한다). DB는 기동하지 않는다.
 *
 * <p>목록은 신청 창에서 모든 직원이 써야 하고, 종류(차감 방식·단위·금지 기간 허용)는 연차 계산 규칙이라
 * 인사 담당만 바꾼다({@code @PreAuthorize("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')")}).
 * 팀장도 바꿀 수 없다. 요청 본문 검증(@Valid)으로 필수값이 빠지면 서비스까지 가지 않고 400 이 나는지도 본다.
 * 권한 하나·상위 권한 포함 규칙은 커밋 69739e1, 차감 방식 필수값은 baedca7.
 */
@DisplayName("휴가 종류 API 인가")
class LeaveTypeControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String CREATE = """
            {"code":"REFRESH","name":"리프레시","deductDays":1,"paid":true,"annualDeductionMode":"NONE",
             "colorHex":"#22c55e"}
            """;
    private static final String UPDATE = """
            {"name":"리프레시","deductDays":1,"paid":true,"annualDeductionMode":"NONE",
             "colorHex":"#22c55e","active":true}
            """;

    private AnnotationConfigApplicationContext context;
    private LeaveTypeService service;
    private MockMvc mvc;

    // 준비: 메서드 보안만 켠 스프링 컨텍스트에 가짜 서비스와 실제 컨트롤러를 올리고 MockMvc 로 호출한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(LeaveTypeService.class);
        context.register(MethodSecurity.class);
        context.registerBean(LeaveTypeService.class, () -> service);
        context.registerBean(LeaveTypeController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(LeaveTypeController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 신청 창의 종류 고르기는 모든 직원이 쓰므로 목록은 권한 제한이 없다. includeInactive 기본값(false)도 확인한다.
    @Test
    @DisplayName("일반 직원도 휴가 종류 목록을 보고 비활성 포함 여부를 넘긴다")
    void employeeCanListTypesAndPassesIncludeInactive() throws Exception {
        // given: 일반 직원으로 로그인
        authenticate(Set.of(Role.EMPLOYEE));
        // when: 목록을 기본값으로 한 번, 비활성 포함으로 한 번 조회
        mvc.perform(get("/api/leave-types")).andExpect(status().isOk());
        mvc.perform(get("/api/leave-types").param("includeInactive", "true")).andExpect(status().isOk());
        // then: 둘 다 200, 서비스에 false·true 가 그대로 전달
        verify(service).list(false);
        verify(service).list(true);
    }

    // 휴가 종류는 회사 전체의 연차 규칙이라 팀장도 바꾸면 안 된다(팀장 권한은 결재까지).
    @Test
    @DisplayName("일반 직원과 팀장은 휴가 종류를 바꿀 수 없다")
    void employeeAndLeadCannotChangeTypes() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 팀장 순서로 로그인
            authenticate(Set.of(role));
            // when & then: 추가·수정 모두 403
            mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/leave-types/3").contentType(MediaType.APPLICATION_JSON).content(UPDATE))
                    .andExpect(status().isForbidden());
        }
        // then: 서비스는 한 번도 호출되지 않음
        verify(service, never()).create(any());
        verify(service, never()).update(anyLong(), any());
    }

    // 인사관리자, 그리고 그보다 상위인 시스템 관리자(admin 계정)는 휴가 종류를 관리할 수 있다.
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 휴가 종류를 추가 수정할 수 있다")
    void hrAndSystemAdminCanCreateAndUpdateTypes() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자, 시스템 관리자 순서로 로그인
            authenticate(Set.of(role));
            // when & then: 추가·수정 모두 200
            mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/leave-types/3").contentType(MediaType.APPLICATION_JSON).content(UPDATE))
                    .andExpect(status().isOk());
        }
        // then: 두 역할 각각 한 번씩, 서비스에 3번 종류로 전달
        verify(service, times(2)).create(any());
        verify(service, times(2)).update(eq(3L), any());
    }

    // 2026-10-27 사용자 결정: 휴가 종류는 지우지 않고 비활성화한다. 예전 삭제 API 는 쓴 종류를 지우려다 엉뚱한
    // 409 로 막혔고, 안 쓴 종류는 흔적 없이 지웠다. 인사관리자가 불러도 삭제 API 가 없어야 한다.
    @Test
    @DisplayName("휴가 종류 삭제 API는 없다")
    void thereIsNoTypeDeleteApi() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: DELETE 는 지원하지 않는 방식(405)
        mvc.perform(delete("/api/leave-types/3")).andExpect(status().isMethodNotAllowed());
    }

    // 커밋 baedca7: 예전 두 스위치 대신 차감 방식이 필수값이 됐다. 빠진 요청이 기본값으로 저장되면 안 된다.
    @Test
    @DisplayName("차감 방식이 빠지면 400이고 저장하지 않는다")
    void missingDeductionModeReturns400WithoutSaving() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 차감 방식을 뺀 추가·수정 요청은 400
        mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"annualDeductionMode\":\"NONE\",", "")))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/leave-types/3").contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE.replace("\"annualDeductionMode\":\"NONE\",", "")))
                .andExpect(status().isBadRequest());
        // then: 서비스까지 가지 않음
        verify(service, never()).create(any());
        verify(service, never()).update(anyLong(), any());
    }

    // 코드·이름·색은 화면 표시와 종류 구분에 꼭 필요한 값(@NotBlank)이다. 권한이 있어도 빠지면 거부한다.
    @Test
    @DisplayName("코드 이름 색이 빠지면 400이고 저장하지 않는다")
    void missingCodeNameOrColorReturns400WithoutSaving() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 정상 요청에서 한 값만 뺀 추가(코드 없음, 이름 없음, 색 빈 값)와 이름이 없는 수정은 각각 400
        // (한 요청에 두 값을 함께 빼면 어느 검사가 막았는지 알 수 없다)
        mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"code\":\"REFRESH\",", "")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"name\":\"리프레시\",", "")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/leave-types").contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE.replace("\"#22c55e\"", "\"\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/leave-types/3").contentType(MediaType.APPLICATION_JSON)
                        .content(UPDATE.replace("\"name\":\"리프레시\",", "")))
                .andExpect(status().isBadRequest());
        // then: 서비스까지 가지 않음
        verify(service, never()).create(any());
        verify(service, never()).update(anyLong(), any());
    }

    // 준비: 주어진 역할 중 가장 높은 것 하나를 가진 1번 직원으로 로그인한 상태를 만든다(SYSTEM_ADMIN 이면 시스템 계정)
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
