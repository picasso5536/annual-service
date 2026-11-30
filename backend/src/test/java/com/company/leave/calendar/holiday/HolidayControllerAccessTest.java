package com.company.leave.calendar.holiday;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 공휴일 API 인가: 목록은 누구나(대시보드 다가오는 휴일), 수동 동기화는 인사관리자·시스템 관리자만. DB는 기동하지 않는다.
 * 수동 동기화는 기존 휴가의 차감 일수까지 바꾸므로 관리자만 해야 한다. 근거: HolidayController 의 @PreAuthorize,
 * docs/developer/developer-reference.html 8-14장(공휴일 동기화).
 */
@DisplayName("공휴일 API 인가")
class HolidayControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private HolidayRepository repository;
    private HolidaySyncService syncService;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러·가짜 저장소·가짜 동기화 서비스·실제 점검 모드를 올려 MockMvc 를 준비한다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        repository = mock(HolidayRepository.class);
        syncService = mock(HolidaySyncService.class);
        context.register(MethodSecurity.class);
        context.registerBean(HolidayRepository.class, () -> repository);
        context.registerBean(HolidaySyncService.class, () -> syncService);
        context.registerBean(com.company.leave.backup.MaintenanceMode.class);
        context.registerBean(HolidayController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(HolidayController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 대시보드 "다가오는 휴일"은 모든 직원 화면에 있으므로 목록이 막히면 대시보드가 깨진다.
    // 누군가 클래스 전체에 권한을 걸면 이 테스트가 바로 알려 준다
    @Test
    @DisplayName("사원과 팀장도 공휴일 목록을 볼 수 있다")
    void employeeAndLeadCanViewHolidays() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            authenticate(Set.of(role));
            // when & then: 2026년 목록 요청은 200
            mvc.perform(get("/api/holidays").param("year", "2026")).andExpect(status().isOk());
        }
        // then: 두 번 모두 2026-01-01 ~ 12-31 로 조회했다
        verify(repository, times(2)).findByDateBetweenOrderByDateAsc(LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31));
    }

    // 동기화는 휴가 차감 일수를 다시 계산해 잔액을 바꾼다. 일반 직원이 부르면 안 된다(동기화 권한이 바뀌면 바로 알 수 있게)
    @Test
    @DisplayName("사원과 팀장은 공휴일을 동기화할 수 없다")
    void employeeAndLeadCannotSyncHolidays() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 사원 또는 팀장으로 로그인
            authenticate(Set.of(role));
            // when & then: 수동 동기화 요청은 403
            mvc.perform(post("/api/holidays/sync").param("year", "2026")).andExpect(status().isForbidden());
        }
        // then: 동기화 서비스는 불리지 않았다
        verify(syncService, never()).syncManually(anyInt());
    }

    // 관리자 두 역할이 모두 통과하고, 점검 모드 감싸기를 거쳐 실제 동기화까지 가는지 본다
    @Test
    @DisplayName("인사관리자와 시스템 관리자는 공휴일을 동기화할 수 있다")
    void hrAndSystemAdminCanSyncHolidays() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자 또는 시스템 관리자로 로그인
            authenticate(Set.of(role));
            // when & then: 수동 동기화 요청은 200
            mvc.perform(post("/api/holidays/sync").param("year", "2026")).andExpect(status().isOk());
        }
        // then: 2026년 동기화가 두 번 불렸다
        verify(syncService, times(2)).syncManually(2026);
    }

    // 주어진 역할 중 가장 높은 역할로 로그인 상태를 만든다(시스템 관리자면 시스템 계정)
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
