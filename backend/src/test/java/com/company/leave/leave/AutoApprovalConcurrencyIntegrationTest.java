package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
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
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("자동 승인과 동시 신청·처리(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AutoApprovalConcurrencyIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    /** 내년 3월 첫 화요일과 그다음 화요일: 같은 달력 연도, 오늘 이후, 근무일 */
    private static final LocalDate DAY1 = LocalDate.now().plusYears(1).withMonth(3).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY));
    private static final LocalDate DAY2 = DAY1.plusWeeks(1);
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

    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        employeeId = jdbc.queryForObject("INSERT INTO employees (email, password_hash, name, hire_date, role) "
                + "VALUES ('emp@company.com', 'h', '홍길동', DATE '2020-01-01', 'EMPLOYEE') RETURNING id", Long.class);
        long leadId = jdbc.queryForObject("INSERT INTO employees (email, password_hash, name, hire_date, role) "
                + "VALUES ('lead@company.com', 'h', '김팀장', DATE '2015-01-01', 'TEAM_LEAD') RETURNING id", Long.class);
        typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('CONDOLENCE', '경조사 휴가', 0, false, 'NONE') RETURNING id", Long.class);
        long ruleId = jdbc.queryForObject("INSERT INTO special_leave_rules (name, days, leave_type_code, annual_limit) "
                + "VALUES ('생일 반차', 0.5, 'CONDOLENCE', 1) RETURNING id", Long.class);
        birthday = new SpecialLeaveRule("생일 반차", new BigDecimal("0.5"), "CONDOLENCE", 0, 1);
        ReflectionTestUtils.setField(birthday, "id", ruleId);
        // 팀원(홍길동)은 김팀장이 결재하는 부서의 설정을 따른다. 신청 자동 승인을 켜 둔다
        long departmentId = jdbc.queryForObject("INSERT INTO departments (name, lead_id, auto_approve_requests) "
                + "VALUES ('경영지원팀', ?, TRUE) RETURNING id", Long.class, leadId);
        jdbc.update("UPDATE employees SET department_id = ? WHERE id IN (?, ?)", departmentId, employeeId, leadId);
        deptRequests = new AutoApprovalScope(departmentId, AutoApprovalKind.REQUESTS);

        context = new AnnotationConfigApplicationContext(Config.class);
        service = context.getBean(LeaveRequestService.class);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void 휴가_신청_비우기() {
        jdbc.update("DELETE FROM leave_requests");
    }

    @AfterEach
    void 스레드_정리() {
        pool.shutdownNow();
    }

    @Test
    @Timeout(60)
    void 자동_승인이_켜진_생일_반차를_동시에_두_번_신청하면_하나만_자동_승인되고_하나는_거부된다() throws Exception {
        for (int round = 0; round < 20; round++) {
            휴가_신청_비우기();
            CyclicBarrier start = new CyclicBarrier(2);
            Future<Boolean> a = pool.submit(성공_여부(start, () -> 신청(DAY1)));
            Future<Boolean> b = pool.submit(성공_여부(start, () -> 신청(DAY2)));

            int succeeded = (a.get(10, TimeUnit.SECONDS) ? 1 : 0) + (b.get(10, TimeUnit.SECONDS) ? 1 : 0);

            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(신청_수("APPROVED")).as("%d번째", round + 1).isEqualTo(1);
            assertThat(신청_수("PENDING")).as("%d번째", round + 1).isZero();
            assertThat(jdbc.queryForObject("SELECT bool_and(auto_approved) FROM leave_requests", Boolean.class))
                    .isTrue();
        }
    }

    @Test
    @Timeout(60)
    void 스위치를_켜며_같은_직원의_결재_대기_두_건을_동시에_처리하면_하나만_승인되고_하나는_결재_대기로_남는다()
            throws Exception {
        for (int round = 0; round < 20; round++) {
            휴가_신청_비우기();
            long p1 = 결재_대기(DAY1);
            long p2 = 결재_대기(DAY2);
            CyclicBarrier start = new CyclicBarrier(2);
            Future<PendingOutcome> a = pool.submit(처리(start, p1));
            Future<PendingOutcome> b = pool.submit(처리(start, p2));

            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).as("%d번째", round + 1)
                    .containsExactlyInAnyOrder(PendingOutcome.APPROVED, PendingOutcome.LEFT_PENDING);
            assertThat(신청_수("APPROVED")).isEqualTo(1);
            assertThat(신청_수("PENDING")).isEqualTo(1);
        }
    }

    @Test
    @Timeout(60)
    void 스위치를_켜며_처리하는_중에_같은_직원이_새로_신청해도_멈추지_않고_횟수를_넘지_않는다() throws Exception {
        for (int round = 0; round < 20; round++) {
            휴가_신청_비우기();
            long p1 = 결재_대기(DAY1);
            CyclicBarrier start = new CyclicBarrier(2);
            Future<PendingOutcome> a = pool.submit(처리(start, p1));
            Future<Boolean> b = pool.submit(성공_여부(start, () -> 신청(DAY2)));

            assertThat(a.get(10, TimeUnit.SECONDS)).as("%d번째", round + 1).isEqualTo(PendingOutcome.APPROVED);
            assertThat(b.get(10, TimeUnit.SECONDS)).as("결재 대기도 횟수에 들어가 새 신청은 거부").isFalse();
            assertThat(신청_수("APPROVED")).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_requests", Integer.class)).isEqualTo(1);
        }
    }

    // --- helpers ---

    private static void 신청(LocalDate day) {
        service.create(employeeId, new LeaveRequestDtos.Create(typeId, day, day, "생일", null, null,
                birthday.getId(), HalfDayPart.AM));
    }

    private static Callable<PendingOutcome> 처리(CyclicBarrier start, long requestId) {
        return () -> {
            start.await(10, TimeUnit.SECONDS);
            return service.autoApprovePending(requestId, deptRequests).outcome();
        };
    }

    /** 스위치를 켜기 전에 들어와 있던 결재 대기 생일 반차 */
    private static long 결재_대기(LocalDate day) {
        return jdbc.queryForObject("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, "
                        + "applied_year, status, special_rule_id, special_rule_name, special_rule_days, half_day_part) "
                        + "VALUES (?, ?, ?, ?, 0.5, ?, 'PENDING', ?, '생일 반차', 0.5, 'AM') RETURNING id", Long.class,
                employeeId, typeId, day, day, day.getYear(), birthday.getId());
    }

    /** 출발선에서 같이 시작해 성공하면 true, 횟수 초과로 거부되면 false */
    private static Callable<Boolean> 성공_여부(CyclicBarrier start, Runnable action) {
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

    private static int 신청_수(String status) {
        return jdbc.queryForObject("SELECT count(*) FROM leave_requests WHERE status = ?", Integer.class, status);
    }

    /** 잠금을 기다리다 테스트가 멈추지 않게 문장마다 15초 제한 */
    private static DataSource dataSource() {
        String url = PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?")
                + "options=-c%20statement_timeout%3D" + Duration.ofSeconds(15).toMillis();
        return new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword());
    }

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
                    mock(BlackoutPeriodRepository.class), events,
                    new LeaveMessenger(notifications, events,
                            new AccountMailProperties("noreply@company.com", "http://localhost:5173")),
                    mock(AuditService.class));
        }
    }
}
