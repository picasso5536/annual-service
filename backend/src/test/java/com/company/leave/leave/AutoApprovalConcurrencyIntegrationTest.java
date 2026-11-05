package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.dto.LeaveRequestDtos;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.notification.NotificationService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.domain.SpecialLeaveRule;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 자동 승인(2026-10-20)과 직원 잠금(점검 L5): 자동 승인이 켜진 신청이 동시에 들어오거나, 스위치를 켜며 기존 결재 대기를
 * 처리하는 중에 같은 직원의 다른 처리가 겹쳐도 하나씩 되어 연간 횟수를 넘지 않고, 서로 기다리다 멈추지 않는지 실제
 * PostgreSQL 에서 확인한다. 직원은 팀원이라 결재 팀장(김팀장)이 있는 부서의 설정을 따른다.
 * 정책·알림 같은 주변 서비스는 모의 객체다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 6장 "자동 승인 (팀 설정)"(승인 때 하는 검사는 그대로, 걸리면 결재 대기로 남음,
 * 켜는 순간 이미 들어온 결재 대기도 처리)·4장 "경조사·공가 규정"(연간 횟수, 결재 대기도 센다),
 * docs/decisions/2026-10-20-auto-approval-and-mail-cc.md, docs/decisions/2026-10-14-security-review.md L5(같은 직원의 처리는 advisory lock 으로 하나씩).
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("자동 승인과 동시 신청·처리(실제 PostgreSQL)")
class AutoApprovalConcurrencyIntegrationTest {

    // 클래스 전체가 함께 쓰는 PostgreSQL 16 컨테이너
    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    /** 내년 3월 첫 화요일과 그다음 화요일: 같은 달력 연도, 오늘 이후, 근무일 */
    private static final LocalDate DAY1 = LocalDate.now().plusYears(1).withMonth(3).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY));
    private static final LocalDate DAY2 = DAY1.plusWeeks(1);
    // 정책은 기본값(모의 정책 서비스가 돌려준다)
    private static final LeavePolicy POLICY = LeavePolicy.createDefault();
    /** 직원이 속한(김팀장이 결재하는) 부서의 신청 자동 승인 스위치(부서 id 는 setUp 에서 정해진다) */
    private static AutoApprovalScope deptRequests;

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static LeaveRequestService service;
    private static long employeeId;
    private static long typeId;
    /** 생일 반차 0.5일, 연 1회 */
    private static SpecialLeaveRule birthday;

    // 동시에 신청·처리를 던질 스레드(테스트마다 새로)
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    // 한 번만: 마이그레이션 적용, 팀원 홍길동·김팀장, 경조사 종류, 연 1회 생일 반차, 신청 자동 승인을 켠 경영지원팀, 실제 신청 서비스 조립
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        employeeId = insertEmployee("emp@company.com", "홍길동", "2020-01-01");
        long leadId = insertEmployee("lead@company.com", "김팀장", "2015-01-01");
        typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('CONDOLENCE', '경조사 휴가', 0, false, 'NONE') RETURNING id", Long.class);
        long ruleId = jdbc.queryForObject("INSERT INTO special_leave_rules (name, days, leave_type_code, annual_limit) "
                + "VALUES ('생일 반차', 0.5, 'CONDOLENCE', 1) RETURNING id", Long.class);
        birthday = new SpecialLeaveRule("생일 반차", new BigDecimal("0.5"), "CONDOLENCE", 0, 1);
        ReflectionTestUtils.setField(birthday, "id", ruleId);
        // 팀원(홍길동)은 김팀장이 결재하는 부서의 설정을 따른다. 신청 자동 승인을 켜 둔다
        long departmentId = jdbc.queryForObject("INSERT INTO departments (name, auto_approve_requests) "
                + "VALUES ('경영지원팀', TRUE) RETURNING id", Long.class);
        jdbc.update("INSERT INTO role_assignments (employee_id, department_id, role) VALUES (?, ?, 'TEAM_LEAD')",
                leadId, departmentId);
        jdbc.update("UPDATE employees SET department_id = ? WHERE id IN (?, ?)", departmentId, employeeId, leadId);
        deptRequests = new AutoApprovalScope(departmentId, AutoApprovalKind.REQUESTS);

        context = new AnnotationConfigApplicationContext(Config.class);
        service = context.getBean(LeaveRequestService.class);
    }

    // 직원 추가. 이메일·이름은 암호문, email_hash 는 지문으로 넣는다(V34)
    private static long insertEmployee(String email, String name, String hireDate) {
        Map<String, String> sealed = TestCrypto.employee(email, name);
        return jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, 'h', ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date(hireDate));
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 테스트마다 휴가 신청을 비워 생일 반차 0회에서 시작
    @BeforeEach
    void clearLeaveRequests() {
        jdbc.update("DELETE FROM leave_requests");
    }

    // 테스트가 끝나면 남은 스레드를 멈춘다
    @AfterEach
    void shutdownThreads() {
        pool.shutdownNow();
    }

    // 자동 승인은 신청 저장과 승인이 한 번에 일어난다: 동시에 들어온 두 신청이 모두 0회로 보고 자동 승인되면 연 1회를 넘는다.
    // 경합은 매번 다르게 나므로 20번 되풀이한다.
    @Test
    @DisplayName("자동 승인이 켜진 생일 반차를 동시에 두 번 신청하면 하나만 자동 승인되고 하나는 거부된다")
    @Timeout(60)
    void concurrentBirthdayHalfDayAutoApprovesOneRejectsOther() throws Exception {
        for (int round = 0; round < 20; round++) {
            // given: 매 회 신청을 비우고 두 스레드가 출발선에서 함께 출발
            clearLeaveRequests();
            CyclicBarrier start = new CyclicBarrier(2);
            // when: 자동 승인이 켜진 부서의 팀원이 DAY1·DAY2 생일 반차를 동시에 신청
            Future<Boolean> a = pool.submit(succeeds(start, () -> apply(DAY1)));
            Future<Boolean> b = pool.submit(succeeds(start, () -> apply(DAY2)));

            // then: 성공은 하나이고 그 건은 자동 승인, 다른 하나는 횟수 초과로 저장되지 않아 결재 대기도 없음
            int succeeded = (a.get(10, TimeUnit.SECONDS) ? 1 : 0) + (b.get(10, TimeUnit.SECONDS) ? 1 : 0);

            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(requestCount("APPROVED")).as("%d번째", round + 1).isEqualTo(1);
            assertThat(requestCount("PENDING")).as("%d번째", round + 1).isZero();
            assertThat(jdbc.queryForObject("SELECT bool_and(auto_approved) FROM leave_requests", Boolean.class))
                    .isTrue();
        }
    }

    // 스위치를 켜는 순간 기존 결재 대기를 한 건씩 자동 승인한다: 같은 직원의 두 건이 동시에 처리돼도 하나만 승인돼야 한다.
    // 검사에 걸린 건은 거부가 아니라 결재 대기로 남는다(정책 6장).
    @Test
    @DisplayName("스위치를 켜며 같은 직원의 결재 대기 두 건을 동시에 처리하면 하나만 승인되고 하나는 결재 대기로 남는다")
    @Timeout(60)
    void enablingSwitchConcurrentlyApprovesOnlyOnePending()
            throws Exception {
        for (int round = 0; round < 20; round++) {
            // given: 매 회 스위치를 켜기 전부터 있던 결재 대기 생일 반차 두 건
            clearLeaveRequests();
            long p1 = insertPending(DAY1);
            long p2 = insertPending(DAY2);
            CyclicBarrier start = new CyclicBarrier(2);
            // when: 두 건을 동시에 자동 승인 처리
            Future<PendingOutcome> a = pool.submit(processPending(start, p1));
            Future<PendingOutcome> b = pool.submit(processPending(start, p2));

            // then: 하나는 승인, 하나는 결재 대기로 남음
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).as("%d번째", round + 1)
                    .containsExactlyInAnyOrder(PendingOutcome.APPROVED, PendingOutcome.LEFT_PENDING);
            assertThat(requestCount("APPROVED")).isEqualTo(1);
            assertThat(requestCount("PENDING")).isEqualTo(1);
        }
    }

    // 기존 결재 대기 처리와 같은 직원의 새 신청이 겹쳐도 서로 잠금을 기다리다 멈추지 않고, 순서와 상관없이 연 1회를 지킨다.
    @Test
    @DisplayName("스위치를 켜며 처리하는 중에 같은 직원이 새로 신청해도 멈추지 않고 횟수를 넘지 않는다")
    @Timeout(60)
    void newRequestDuringSwitchProcessingNeitherBlocksNorExceedsLimit() throws Exception {
        for (int round = 0; round < 20; round++) {
            clearLeaveRequests();
            // given: 매 회 결재 대기 생일 반차 한 건
            long p1 = insertPending(DAY1);
            CyclicBarrier start = new CyclicBarrier(2);
            // when: 그 건의 자동 승인 처리와 DAY2 새 신청을 동시에
            Future<PendingOutcome> a = pool.submit(processPending(start, p1));
            Future<Boolean> b = pool.submit(succeeds(start, () -> apply(DAY2)));

            // then: 결재 대기 건은 늘 승인, 새 신청은 결재 대기도 횟수에 들어가 어느 순서든 거부, 신청은 한 건뿐
            assertThat(a.get(10, TimeUnit.SECONDS)).as("%d번째", round + 1).isEqualTo(PendingOutcome.APPROVED);
            assertThat(b.get(10, TimeUnit.SECONDS)).as("결재 대기도 횟수에 들어가 새 신청은 거부").isFalse();
            assertThat(requestCount("APPROVED")).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_requests", Integer.class)).isEqualTo(1);
        }
    }

    // --- helpers ---

    // 팀원이 DAY 하루 오전 반차로 생일 반차를 신청한다(부서 설정으로 자동 승인 대상)
    private static void apply(LocalDate day) {
        service.create(employeeId, new LeaveRequestDtos.Create(typeId, day, day, "생일", null,
                birthday.getId(), HalfDayPart.AM));
    }

    // 출발선에서 같이 시작해 결재 대기 한 건을 부서의 신청 자동 승인 설정으로 처리하고 결과(승인·대기로 남음 등)를 돌려준다
    private static Callable<PendingOutcome> processPending(CyclicBarrier start, long requestId) {
        return () -> {
            start.await(10, TimeUnit.SECONDS);
            return service.autoApprovePending(requestId, deptRequests).outcome();
        };
    }

    /** 스위치를 켜기 전에 들어와 있던 결재 대기 생일 반차 */
    private static long insertPending(LocalDate day) {
        return jdbc.queryForObject("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, "
                        + "applied_year, status, special_rule_id, special_rule_name, special_rule_days, half_day_part) "
                        + "VALUES (?, ?, ?, ?, 0.5, ?, 'PENDING', ?, '생일 반차', 0.5, 'AM') RETURNING id", Long.class,
                employeeId, typeId, day, day, day.getYear(), birthday.getId());
    }

    /** 출발선에서 같이 시작해 성공하면 true, 횟수 초과로 거부되면 false */
    private static Callable<Boolean> succeeds(CyclicBarrier start, Runnable action) {
        return () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                action.run();
                return true;
            } catch (BusinessException e) {
                assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT);
                return false;
            }
        };
    }

    // 그 상태인 신청 수
    private static int requestCount(String status) {
        return jdbc.queryForObject("SELECT count(*) FROM leave_requests WHERE status = ?", Integer.class, status);
    }

    /** 잠금을 기다리다 테스트가 멈추지 않게 문장마다 15초 제한 */
    private static DataSource dataSource() {
        String url = PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?")
                + "options=-c%20statement_timeout%3D" + Duration.ofSeconds(15).toMillis();
        return new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword());
    }

    // 테스트 전용 최소 스프링 구성: 저장소와 신청 서비스는 실제, 정책·알림·잔액·공휴일 등은 모의 객체
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = LeaveRequestRepository.class)
    @EnableJpaAuditing
    static class Config {

        @Bean
        DataSource dataSource() {
            return AutoApprovalConcurrencyIntegrationTest.dataSource();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
            emf.setDataSource(dataSource);
            emf.setPackagesToScan("com.company.leave");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            TestCrypto.useSpringBeans(emf);
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        LeaveRequestService leaveRequestService(LeaveRequestRepository requestRepository, EntityManagerFactory emf) {
            EntityManager em = SharedEntityManagerCreator.createSharedEntityManager(emf);
            EmployeeService employees = mock(EmployeeService.class);
            when(employees.getEntity(any())).thenAnswer(inv -> em.find(Employee.class, inv.getArgument(0)));
            LeaveTypeService types = mock(LeaveTypeService.class);
            when(types.getEntity(any())).thenAnswer(inv -> em.find(LeaveType.class, inv.getArgument(0)));
            when(types.specialRulesOf(any())).thenAnswer(inv -> List.of(birthday));
            PolicyService policies = mock(PolicyService.class);
            when(policies.getActivePolicy()).thenReturn(POLICY);
            NotificationService notifications = mock(NotificationService.class);
            ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
            WorkdayCalculator workdays = new WorkdayCalculator();
            return new LeaveRequestService(requestRepository, types, employees, mock(LeaveBalanceService.class),
                    mock(HolidayRepository.class), workdays, policies,
                    new LeavePeriodCalculator(new LeaveAccrualCalculator(), workdays),
                    mock(CalendarEventRepository.class), notifications, mock(DepartmentRepository.class),
                    mock(BlackoutPeriodRepository.class),
                    new LeaveMessenger(notifications, events,
                            new AccountMailProperties("noreply@company.com", "http://localhost:5173"), null, null),
                    mock(AuditService.class));
        }
    }
}
