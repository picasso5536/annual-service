package com.company.leave.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.calendar.dto.CalendarDtos;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
 * 일정 안내(V24) API 인가와 요청 모양: 참석 대상 선택지는 일정을 만드는 역할(팀장 이상)만 받고,
 * 일정 상세는 그 일정을 볼 수 있는 누구나(일반 직원 포함) 받는다. 삭제는 본문(안내)이 있어도 없어도 되고, 사용자가 쓴 메일 내용은 길이 제한(5000자)을 넘으면 400.
 * DB 는 기동하지 않는다. 규칙 출처: 2026-10-23 사용자 결정("일정 안내 메일 작성"), CalendarController 의 @PreAuthorize.
 */
@DisplayName("일정 안내 API 인가와 요청 모양")
class CalendarControllerEventNoticeAccessTest {

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private AnnotationConfigApplicationContext context;
    private CalendarService service;
    private MockMvc mvc;

    // 메서드 보안을 켠 컨텍스트에 컨트롤러와 가짜 서비스를 올린다
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        service = mock(CalendarService.class);
        context.register(MethodSecurity.class);
        context.registerBean(CalendarService.class, () -> service);
        context.registerBean(CalendarController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(CalendarController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 다음 테스트에 로그인 정보가 남지 않게 지운다
    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 선택지에는 전 직원 이름·팀이 들어 있다. 일정을 만들 수 없는 일반 직원에게는 줄 이유가 없다.
    @Test
    @DisplayName("일반 직원은 선택지를 받을 수 없다")
    void employeeCannotGetOptions() throws Exception {
        // given: 일반 직원으로 로그인
        authenticate(Role.EMPLOYEE);

        // when & then: 403, 서비스는 불리지 않는다
        mvc.perform(get("/api/calendar/audience-options")).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    // 일정을 누르면 상세 내용(안내 메일에 쓴 내용)을 본다(2026-10-26 사용자 결정). 볼 수 있는 일정인지는 서비스가 가린다.
    @Test
    @DisplayName("일반 직원도 일정 상세를 받는다")
    void employeeCanGetEventDetail() throws Exception {
        // given: 일반 직원으로 로그인, 상세 내용이 있는 일정
        authenticate(Role.EMPLOYEE);
        when(service.getDetail(eq(1L), any())).thenReturn(new CalendarDtos.EventDetail("E1", "분기 회의",
                java.time.LocalDate.of(2026, 11, 5), java.time.LocalDate.of(2026, 11, 5), null, null, "안녕하세요.", "김인사",
                null, null, "#4f46e5", true, false, List.of()));

        // when & then: 200, 상세 내용과 등록한 사람
        mvc.perform(get("/api/calendar/events/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("안녕하세요."))
                .andExpect(jsonPath("$.data.createdByName").value("김인사"));
    }

    // 팀장도 일정을 만들므로 선택지를 받는다(응답에 이메일은 없다). 실제로 고를 수 있는 팀은 맡은 팀으로 제한된다(attendeeDepartmentIds).
    @Test
    @DisplayName("팀장은 선택지를 받는다")
    void teamLeadGetsOptions() throws Exception {
        // given: 팀장으로 로그인, 팀 하나·사용자 하나
        authenticate(Role.TEAM_LEAD);
        when(service.audienceOptions(any())).thenReturn(new CalendarDtos.AudienceOptions(
                List.of(new CalendarDtos.AudienceDepartment(3L, "개발팀", null)),
                List.of(new CalendarDtos.AudienceEmployee(21L, "김개발", "개발팀", "대리", List.of(3L)))));

        // when & then: 200, 이름·팀만
        mvc.perform(get("/api/calendar/audience-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.departments[0].name").value("개발팀"))
                .andExpect(jsonPath("$.data.employees[0].teamNames").value("개발팀"))
                .andExpect(jsonPath("$.data.employees[0].departmentIds[0]").value(3))
                .andExpect(jsonPath("$.data.employees[0].email").doesNotExist());
    }

    // 예전 화면·스크립트는 본문 없이 지운다. 본문이 없으면 안내 없음(null)으로 넘어가야 한다.
    @Test
    @DisplayName("본문 없는 삭제는 안내 없이 넘어간다")
    void deleteWithoutBodyPassesNoNotice() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Role.HR_ADMIN);

        // when & then: 200, 서비스에는 notice=null
        mvc.perform(delete("/api/calendar/events/7")).andExpect(status().isOk());
        verify(service).delete(eq(7L), any(), isNull());
    }

    // 새 화면은 삭제 안내(메일 없이/메일 발송)를 본문으로 보낸다.
    @Test
    @DisplayName("본문이 있는 삭제는 안내를 넘긴다")
    void deleteWithBodyPassesNotice() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Role.HR_ADMIN);

        // when: 메일 발송 본문으로 삭제
        mvc.perform(delete("/api/calendar/events/7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sendMail\":true,\"recipients\":{\"departmentIds\":[3],\"employeeIds\":[]},"
                                + "\"subject\":\"일정 취소 안내\",\"body\":\"취소되었습니다.\"}"))
                .andExpect(status().isOk());

        // then: 제목·받는 사람이 그대로 넘어간다
        ArgumentCaptor<CalendarDtos.EventNotice> captor = ArgumentCaptor.forClass(CalendarDtos.EventNotice.class);
        verify(service).delete(eq(7L), any(), captor.capture());
        assertThat(captor.getValue().subject()).isEqualTo("일정 취소 안내");
        assertThat(captor.getValue().recipients().departments()).containsExactly(3L);
    }

    // 메일 내용은 사용자가 쓰는 글이라 상한이 있어야 한다(요청 1MB 필터와 따로, 5000자).
    @Test
    @DisplayName("메일 내용이 5000자를 넘으면 400이다")
    void mailContentOver5000CharsReturns400() throws Exception {
        // given: 인사관리자로 로그인, 5001자 내용
        authenticate(Role.HR_ADMIN);
        String body = "가".repeat(CalendarDtos.MAIL_BODY_MAX + 1);

        // when & then: 400, 서비스는 불리지 않는다
        mvc.perform(delete("/api/calendar/events/7").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sendMail\":true,\"recipients\":{\"departmentIds\":[3]},\"subject\":\"제목\","
                                + "\"body\":\"" + body + "\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    // 주어진 역할의 직원(시스템 관리자면 시스템 계정)을 로그인 상태로 둔다
    private void authenticate(Role role) {
        Employee employee = Employee.builder().email("user").name("직원").role(role)
                .systemAccount(role == Role.SYSTEM_ADMIN).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
