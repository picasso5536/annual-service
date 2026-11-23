package com.company.leave.policy;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.batch.AutomationController;
import com.company.leave.batch.AutomationService;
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
 * 정책 API 인가: 연차 정책·포상·경조사·블랙아웃 조회는 누구나, 변경과 자동화(조회 포함)는 인사관리자·시스템 관리자만.
 * 블랙아웃 변경은 처리자 id 를 넘겨 공지 메일의 처리자로 쓴다. DB는 기동하지 않는다.
 *
 * <p>조회를 모두에게 여는 것은 휴가 신청 화면이 정책(반차·시간차 허용 등)·경조사 규정·금지 기간을 보여 줘야 하기 때문이다.
 * 자동화 탭은 촉진 대상 명단(직원 이름·남은 연차)이 들어 있어 조회도 관리자만 한다.
 * 한 사람이 권한을 여럿 가질 수 있고 가장 높은 권한으로 검사하며, 상위 권한이 하위 권한을 포함한다(69739e1, CLAUDE.md "Security").
 * 서비스는 모두 가짜이고 {@code @EnableMethodSecurity} 로 컨트롤러의 {@code @PreAuthorize} 만 검사한다.
 */
@DisplayName("정책 API 인가")
class PolicyControllersAccessTest {
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private static final String POLICY = """
            {"grantBasis":"HIRE_DATE","fiscalStartMonth":1,"fiscalStartDay":1,
             "baseAnnualDays":15,"seniorityStepYears":2,"seniorityIncrementDays":1,"maxAnnualDays":25,
             "monthlyAccrualEnabled":true,"monthlyAccrualMax":11,"allowNegative":false,
             "halfDayEnabled":true,"hourlyEnabled":true,
             "minTeamStaff":0,"minAdvanceDays":0,"maxConsecutiveDays":0,
             "nextPeriodReservationEnabled":true}
            """;
    private static final String AWARD = "{\"years\":10,\"bonusDays\":3,\"name\":\"10년 근속\"}";
    private static final String SPECIAL = "{\"name\":\"본인 결혼\",\"days\":5,\"leaveTypeCode\":\"FAMILY\"}";
    private static final String BLACKOUT = "{\"startDate\":\"2026-12-24\",\"endDate\":\"2026-12-31\",\"name\":\"결산\"}";
    private static final String AUTOMATION = "{\"promotionEnabled\":true,\"promotionMonths\":[6,2]}";
    // 위 JSON 들: 각 API 에 보내는 정상 요청 본문(검증을 통과해 인가만 결과를 가르도록)

    private AnnotationConfigApplicationContext context;
    private PolicyService policy;
    private PolicyRulesService rules;
    private AutomationService automation;
    private MockMvc mvc;

    // 공통 준비: 메서드 보안을 켠 작은 스프링 컨텍스트에 정책·규정·자동화 컨트롤러와 가짜 서비스를 올리고 MockMvc 로 감싼다.
    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext();
        policy = mock(PolicyService.class);
        rules = mock(PolicyRulesService.class);
        automation = mock(AutomationService.class);
        context.register(MethodSecurity.class);
        context.registerBean(PolicyService.class, () -> policy);
        context.registerBean(PolicyRulesService.class, () -> rules);
        context.registerBean(AutomationService.class, () -> automation);
        context.registerBean(PolicyController.class);
        context.registerBean(PolicyRulesController.class);
        context.registerBean(AutomationController.class);
        context.refresh();
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(PolicyController.class),
                        context.getBean(PolicyRulesController.class), context.getBean(AutomationController.class))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    // 신청 화면이 쓰는 조회 API 를 직원에게 막으면 휴가 신청 자체가 안 된다.
    @Test
    @DisplayName("일반 직원도 연차 정책과 포상 경조사 블랙아웃 목록을 볼 수 있다")
    void employeeCanViewPolicyAwardCondolenceAndBlackoutLists() throws Exception {
        // given: 일반 직원으로 로그인
        authenticate(Set.of(Role.EMPLOYEE));
        // when & then: 정책·포상·경조사·금지 기간 목록 조회 모두 200, 각 서비스 조회가 실제로 불림
        mvc.perform(get("/api/policy")).andExpect(status().isOk());
        mvc.perform(get("/api/policy/award-rules")).andExpect(status().isOk());
        mvc.perform(get("/api/policy/special-rules")).andExpect(status().isOk());
        mvc.perform(get("/api/policy/blackouts")).andExpect(status().isOk());
        verify(policy).get();
        verify(rules).listAwards();
        verify(rules).listSpecials();
        verify(rules).listBlackouts();
    }

    // 연차 정책·포상·경조사·금지 기간 변경은 회사 전체에 영향을 주므로 인사관리자 이상만. 팀장도 안 된다.
    @Test
    @DisplayName("일반 직원과 팀장은 정책과 규칙을 바꿀 수 없다")
    void employeeAndLeadCannotChangePolicyOrRules() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 이어서 팀장으로 로그인
            authenticate(Set.of(role));
            // when & then: 정책 저장, 포상·경조사·금지 기간의 추가·수정·삭제 모두 403
            mvc.perform(put("/api/policy").contentType(MediaType.APPLICATION_JSON).content(POLICY))
                    .andExpect(status().isForbidden());
            for (String[] rule : List.of(new String[] {"award-rules", AWARD}, new String[] {"special-rules", SPECIAL},
                    new String[] {"blackouts", BLACKOUT})) {
                mvc.perform(post("/api/policy/" + rule[0]).contentType(MediaType.APPLICATION_JSON).content(rule[1]))
                        .andExpect(status().isForbidden());
                mvc.perform(put("/api/policy/" + rule[0] + "/7").contentType(MediaType.APPLICATION_JSON)
                        .content(rule[1])).andExpect(status().isForbidden());
                mvc.perform(delete("/api/policy/" + rule[0] + "/7")).andExpect(status().isForbidden());
            }
        }
        // then: 서비스는 한 번도 불리지 않음
        verify(policy, never()).update(any());
        verifyNoInteractions(rules);
    }

    // 자동화 탭은 조회도 관리자 전용이다(촉진 대상 직원 명단·남은 연차가 보임).
    @Test
    @DisplayName("일반 직원과 팀장은 자동화를 보거나 바꿀 수 없다")
    void employeeAndLeadCannotViewOrChangeAutomation() throws Exception {
        for (Role role : List.of(Role.EMPLOYEE, Role.TEAM_LEAD)) {
            // given: 일반 직원, 이어서 팀장으로 로그인
            authenticate(Set.of(role));
            // when & then: 자동화 조회·촉진 미리보기·촉진 설정 저장 모두 403
            mvc.perform(get("/api/policy/automation")).andExpect(status().isForbidden());
            mvc.perform(get("/api/policy/automation/promotion/preview").param("months", "6"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/policy/automation/promotion").contentType(MediaType.APPLICATION_JSON)
                    .content(AUTOMATION)).andExpect(status().isForbidden());
        }
        // then: 자동화 서비스는 한 번도 불리지 않음
        verifyNoInteractions(automation);
    }

    // 인사관리자가 정책 화면의 저장·규정 관리를 실제로 쓸 수 있는지(막히면 정책을 바꿀 사람이 없다).
    @Test
    @DisplayName("인사관리자는 정책과 포상 경조사를 바꿀 수 있다")
    void hrCanChangePolicyAwardAndCondolence() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 정책 저장, 포상·경조사의 추가·수정(7번)·삭제(7번) 모두 200
        mvc.perform(put("/api/policy").contentType(MediaType.APPLICATION_JSON).content(POLICY))
                .andExpect(status().isOk());
        mvc.perform(post("/api/policy/award-rules").contentType(MediaType.APPLICATION_JSON).content(AWARD))
                .andExpect(status().isOk());
        mvc.perform(put("/api/policy/award-rules/7").contentType(MediaType.APPLICATION_JSON).content(AWARD))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/policy/award-rules/7")).andExpect(status().isOk());
        mvc.perform(post("/api/policy/special-rules").contentType(MediaType.APPLICATION_JSON).content(SPECIAL))
                .andExpect(status().isOk());
        mvc.perform(put("/api/policy/special-rules/7").contentType(MediaType.APPLICATION_JSON).content(SPECIAL))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/policy/special-rules/7")).andExpect(status().isOk());
        // then: 각 요청이 해당 서비스 메서드에 같은 번호로 전달됨
        verify(policy).update(any());
        verify(rules).createAward(any());
        verify(rules).updateAward(eq(7L), any());
        verify(rules).deleteAward(7L);
        verify(rules).createSpecial(any());
        verify(rules).updateSpecial(eq(7L), any());
        verify(rules).deleteSpecial(7L);
    }

    // 금지 기간 저장자는 공지에서 빠지고, 자동 반려·취소의 처리자로 감사 로그에 남는다. 로그인한 사람 id 를 넘겨야 한다.
    // 시스템 관리자(admin)도 인사관리자와 같이 금지 기간을 관리할 수 있다.
    @Test
    @DisplayName("블랙아웃을 바꾸면 처리한 관리자 id를 넘긴다")
    void blackoutChangePassesActingAdminId() throws Exception {
        for (Role role : List.of(Role.HR_ADMIN, Role.SYSTEM_ADMIN)) {
            // given: 인사관리자, 이어서 시스템 관리자로 로그인(둘 다 직원 번호 1)
            authenticate(Set.of(role));
            // when & then: 금지 기간 추가·수정(7번)·삭제(7번) 모두 200
            mvc.perform(post("/api/policy/blackouts").contentType(MediaType.APPLICATION_JSON).content(BLACKOUT))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/policy/blackouts/7").contentType(MediaType.APPLICATION_JSON).content(BLACKOUT))
                    .andExpect(status().isOk());
            mvc.perform(delete("/api/policy/blackouts/7")).andExpect(status().isOk());
        }
        // then: 두 역할 모두 처리자 id 1 로 추가·수정·삭제가 두 번씩
        verify(rules, times(2)).createBlackout(any(), eq(1L));
        verify(rules, times(2)).updateBlackout(eq(7L), any(), eq(1L));
        verify(rules, times(2)).deleteBlackout(7L, 1L);
    }

    // 인사관리자가 자동화 탭을 쓰고, 발송 시기를 바꿀 때 저장 전 미리보기(16543f7)도 받을 수 있는지 본다.
    @Test
    @DisplayName("인사관리자는 자동화를 보고 촉진 자동 발송을 설정할 수 있다")
    void hrCanViewAutomationAndConfigurePromotionAutoSend() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 자동화 조회·촉진 설정 저장·6·2개월 전 미리보기 모두 200
        mvc.perform(get("/api/policy/automation")).andExpect(status().isOk());
        mvc.perform(put("/api/policy/automation/promotion").contentType(MediaType.APPLICATION_JSON)
                .content(AUTOMATION)).andExpect(status().isOk());
        mvc.perform(get("/api/policy/automation/promotion/preview").param("months", "6", "2"))
                .andExpect(status().isOk());
        // then: 미리보기·저장에 발송 시기 [6, 2] 가 그대로 전달됨
        verify(automation).overview();
        verify(automation).previewPromotion(List.of(6, 2));
        verify(automation).updatePromotion(true, List.of(6, 2));
    }

    // 권한이 있어도 빈 값·범위 밖 값은 서비스까지 가기 전에 요청 검증(@Valid)에서 400 으로 막혀야 한다(500 방지).
    @Test
    @DisplayName("필수값이 빠진 요청은 400이고 서비스를 부르지 않는다")
    void missingRequiredFieldReturns400WithoutCallingService() throws Exception {
        // given: 인사관리자로 로그인
        authenticate(Set.of(Role.HR_ADMIN));
        // when & then: 이름 빈 금지 기간, 근속 0년 포상, 일수 없는 경조사, 발송 시기 없는 촉진 설정 → 모두 400
        mvc.perform(post("/api/policy/blackouts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"startDate\":\"2026-12-24\",\"endDate\":\"2026-12-31\",\"name\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/policy/award-rules").contentType(MediaType.APPLICATION_JSON)
                .content("{\"years\":0,\"bonusDays\":3}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/policy/special-rules").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"본인 결혼\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/policy/automation/promotion").contentType(MediaType.APPLICATION_JSON)
                .content("{\"promotionEnabled\":true}")).andExpect(status().isBadRequest());
        // then: 규정·자동화 서비스는 불리지 않음
        verifyNoInteractions(rules);
        verify(automation, never()).updatePromotion(anyBoolean(), any());
    }

    /** 주어진 역할 중 가장 높은 역할을 가진 직원(번호 1)으로 로그인한 상태를 만든다. 시스템 관리자면 admin 계정으로 본다. */
    private void authenticate(Set<Role> roles) {
        Employee employee = Employee.builder().email("user@company.com").name("사용자").role(Role.highest(roles))
                .systemAccount(roles.contains(Role.SYSTEM_ADMIN)).build();
        ReflectionTestUtils.setField(employee, "id", 1L);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
