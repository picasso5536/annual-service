package com.company.leave.notification;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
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
 * 알림 API: 누구나 쓰되 항상 로그인한 본인의 알림만 다룬다(다른 사람 id 를 받지 않음). DB는 기동하지 않는다.
 * 주소나 요청에 직원 ID 를 받지 않고 로그인 정보에서 꺼내므로, 남의 알림을 보거나 읽음 처리할 길이 없다.
 * 근거: docs/developer/developer-reference.html 11-2장(화면 알림), CLAUDE.md(컨트롤러는 SecurityUtils.currentEmployeeId 사용).
 */
@DisplayName("알림 API")
class NotificationControllerAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private NotificationService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올리고, 직원 7번(일반 직원)으로 로그인해 둔다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(NotificationService.class);
        context.register(MethodSecurity.class);
        context.registerBean(NotificationService.class, () -> service);
        context.registerBean(NotificationController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(NotificationController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        authenticate(Set.of(Role.EMPLOYEE), 7L);
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 종 아이콘은 기본 개수로 부르고, 화면에 따라 개수를 줄일 수 있다. 어느 쪽이든 로그인한 본인(7) 것만 조회해야 한다
    @Test
    @DisplayName("알림 목록은 본인 것을 기본 20건 조회하고 건수를 바꿀 수 있다")
    void listsOwnNotificationsDefault20WithAdjustableSize() throws Exception {
        // when & then: 개수 없이, 그리고 limit=5 로 목록을 요청하면 둘 다 200
        mvc.perform(get("/api/notifications")).andExpect(status().isOk());
        mvc.perform(get("/api/notifications").param("limit", "5")).andExpect(status().isOk());
        // then: 본인 ID 로 20건, 5건을 조회했다
        verify(service).list(7L, 20);
        verify(service).list(7L, 5);
    }

    // 화면의 종 아이콘 숫자는 응답의 data.count 를 읽는다. 키 이름이 바뀌면 숫자가 사라진다
    @Test
    @DisplayName("읽지 않은 알림 수를 count로 돌려준다")
    void returnsUnreadCountAsCount() throws Exception {
        // given: 본인의 읽지 않은 알림이 3건
        when(service.unreadCount(7L)).thenReturn(3L);
        // when & then: 200 이고 data.count 가 3
        mvc.perform(get("/api/notifications/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(3));
    }

    // 모두 읽음이 다른 사람 알림까지 바꾸면 그 사람이 알림을 놓친다
    @Test
    @DisplayName("모두 읽음은 본인 알림에만 적용한다")
    void markAllReadAppliesOnlyToOwnNotifications() throws Exception {
        // when & then: 모두 읽음 요청은 200
        mvc.perform(post("/api/notifications/read-all")).andExpect(status().isOk());
        // then: 본인 ID 로만 읽음 처리했다
        verify(service).markAllRead(7L);
    }

    // 주어진 역할 중 가장 높은 역할, 주어진 ID 의 직원으로 로그인 상태를 만든다
    private void authenticate(Set<Role> roles, Long id) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles)).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
