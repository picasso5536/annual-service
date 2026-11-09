package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 보안 점검 L5: 연 1회 생일 반차를 동시에 두 번 신청하거나, 결재 대기 두 건을 동시에 승인하면 둘 다 0회로 보고 통과했다.
 * 실제 PostgreSQL 에서 직원 잠금으로 같은 직원의 신청·승인이 하나씩 되어 횟수를 넘지 않는지 확인한다.
 * 저장소는 실제, 정책·알림 같은 주변 서비스는 모의 객체다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 4장 "경조사·공가 규정"(연간 사용 횟수, 승인할 때 다시 센다),
 * docs/decisions/2026-10-14-security-review.md L5(887884d: 같은 직원의 신청·강제 등록·승인을 advisory lock 으로 하나씩, 승인 때 승인된 횟수를 다시 셈).
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("경조사 연간 횟수와 동시 신청·승인(실제 PostgreSQL)")
class SpecialRuleLimitConcurrencyIntegrationTest {

    // 클래스 전체가 함께 쓰는 PostgreSQL 16 컨테이너
    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("special_rule_limit");

    /** 내년 3월 첫 화요일과 그다음 화요일: 같은 달력 연도, 오늘 이후, 근무일 */
    private static final LocalDate DAY1 = LocalDate.now().plusYears(1).withMonth(3).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY));
    private static final LocalDate DAY2 = DAY1.plusWeeks(1);

    // 한 번만 준비: 직원 홍길동·인사관리자 김인사, 경조사 휴가 종류, 연 1회 생일 반차 규정
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static LeaveRequestService service;
    private static TransactionTemplate tx;
    private static long employeeId;
    private static long hrId;
    private static long typeId;
    /** 생일 반차 0.5일, 연 1회 */
    private static SpecialLeaveRule birthday;

    // 동시에 신청·승인을 던질 스레드(테스트마다 새로)
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    // 한 번만: 마이그레이션 적용, 직원·종류·규정 행 추가, 실제 휴가 신청 서비스 조립
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        employeeId = insertEmployee("emp@company.com", "홍길동", "EMPLOYEE");
        hrId = insertEmployee("hr@company.com", "김인사", "HR_ADMIN");
        typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('CONDOLENCE', '경조사 휴가', 0, false, 'NONE') RETURNING id", Long.class);
        long ruleId = jdbc.queryForObject("INSERT INTO special_leave_rules (name, days, leave_type_code, annual_limit) "
                + "VALUES ('생일 반차', 0.5, 'CONDOLENCE', 1) RETURNING id", Long.class);
        birthday = new SpecialLeaveRule("생일 반차", new BigDecimal("0.5"), "CONDOLENCE", 0, 1);
        ReflectionTestUtils.setField(birthday, "id", ruleId);

        context = new AnnotationConfigApplicationContext(Config.class);
        service = context.getBean(LeaveRequestService.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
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

    // --- 신청 ---

    // L5: 두 번째 신청이 첫 번째 커밋 전에 0회로 보고 통과했다. 이제 직원 잠금에서 기다렸다가 1회를 보고 거부된다.
    // 미리보기(GET)는 저장하지 않으므로 잠금을 잡지 않아 화면이 멈추지 않아야 한다.
    @Test
    @DisplayName("먼저 들어온 신청이 끝날 때까지 다음 신청은 기다렸다가 횟수 초과로 거부되고 미리보기는 기다리지 않는다")
    @Timeout(30)
    void nextApplyWaitsThenFailsLimitWhilePreviewDoesNotWait()
            throws Exception {
        CountDownLatch applied = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        // given: 첫 번째 신청(DAY1 생일 반차)을 저장하고 커밋하기 전에 멈춘다(직원 잠금을 쥔 채로)
        Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
            apply(DAY1);
            applied.countDown();
            await(commit);
        }));
        assertThat(applied.await(10, TimeUnit.SECONDS)).isTrue();

        // when: 두 번째 신청(DAY2) — 잠금이 없으면 첫 번째가 아직 커밋 전이라 0회로 보고 바로 저장된다
        Future<?> second = pool.submit(() -> apply(DAY2));
        // then: 두 번째는 1초 안에 끝나지 않음(잠금에서 기다리는 중)
        assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
        // then: 미리보기는 저장하지 않으므로 잠그지 않는다 — 5초 안에 답이 온다
        Future<LeaveRequestDtos.Eligibility> preview = pool.submit(() -> service.eligibility(employeeId, typeId,
                DAY2, DAY2, null, birthday.getId(), HalfDayPart.AM));
        assertThat(preview.get(5, TimeUnit.SECONDS)).isNotNull();

        // when: 첫 번째 커밋
        commit.countDown();
        first.get(10, TimeUnit.SECONDS);
        // then: 기다리던 두 번째는 연간 횟수 초과로 거부, 결재 대기는 한 건뿐
        assertRejectedForLimit(second);
        assertThat(countRequests("PENDING")).isEqualTo(1);
    }

    // L5: 같은 순간에 들어온 두 신청이 모두 저장되면 안 된다. 경합은 매번 다르게 나므로 20번 되풀이한다.
    @Test
    @DisplayName("같은 직원의 생일 반차를 동시에 두 번 신청하면 하나만 저장된다")
    @Timeout(60)
    void concurrentBirthdayHalfDayAppliesSaveOnlyOne() throws Exception {
        for (int round = 0; round < 20; round++) {
            // given: 매 회 신청을 비우고 두 스레드가 출발선에서 함께 출발
            clearLeaveRequests();
            CyclicBarrier start = new CyclicBarrier(2);
            // when: DAY1·DAY2 생일 반차를 동시에 신청
            Future<Boolean> a = pool.submit(succeeded(start, () -> apply(DAY1)));
            Future<Boolean> b = pool.submit(succeeded(start, () -> apply(DAY2)));

            int succeeded = (a.get(10, TimeUnit.SECONDS) ? 1 : 0) + (b.get(10, TimeUnit.SECONDS) ? 1 : 0);

            // then: 성공은 하나, 나머지는 횟수 초과, 결재 대기 한 건
            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(countRequests("PENDING")).as("%d번째", round + 1).isEqualTo(1);
        }
    }

    // --- 승인 ---

    // L5 승인 쪽: 예전에 쌓인 결재 대기 두 건을 승인할 때도 잠금에서 기다렸다가 승인된 횟수를 다시 세어 거부해야 한다.
    @Test
    @DisplayName("먼저 시작한 승인이 끝날 때까지 같은 직원의 다른 승인은 기다렸다가 횟수 초과로 거부된다")
    @Timeout(30)
    void secondApprovalWaitsThenFailsLimit() throws Exception {
        // given: 결재 대기 생일 반차 두 건, 인사관리자가 첫 건을 승인하고 커밋 전에 멈춤
        long p1 = createPending(DAY1);
        long p2 = createPending(DAY2);
        CountDownLatch approved = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
            service.approve(p1, hrId);
            approved.countDown();
            await(commit);
        }));
        assertThat(approved.await(10, TimeUnit.SECONDS)).isTrue();

        // when: 같은 직원의 둘째 건 승인
        Future<?> second = pool.submit(() -> service.approve(p2, hrId));
        // then: 1초 안에 끝나지 않음(잠금에서 기다리는 중)
        assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

        // when: 첫 승인 커밋
        commit.countDown();
        first.get(10, TimeUnit.SECONDS);
        // then: 둘째 승인은 횟수 초과로 거부되고 결재 대기로 남음, 첫 건만 승인
        assertRejectedForLimit(second);
        assertThat(statusOf(p1)).isEqualTo("APPROVED");
        assertThat(statusOf(p2)).isEqualTo("PENDING");
    }

    // L5 승인 쪽 경합: 결재 대기 두 건을 동시에 승인하면 하나만 승인돼야 한다(20번 되풀이).
    @Test
    @DisplayName("같은 직원의 결재 대기 두 건을 동시에 승인하면 하나만 승인된다")
    @Timeout(60)
    void concurrentApprovalOfTwoPendingApprovesOnlyOne() throws Exception {
        for (int round = 0; round < 20; round++) {
            // given: 매 회 결재 대기 두 건을 새로 넣음
            clearLeaveRequests();
            long p1 = createPending(DAY1);
            long p2 = createPending(DAY2);
            CyclicBarrier start = new CyclicBarrier(2);
            // when: 두 건을 동시에 승인
            Future<Boolean> a = pool.submit(succeeded(start, () -> service.approve(p1, hrId)));
            Future<Boolean> b = pool.submit(succeeded(start, () -> service.approve(p2, hrId)));

            int succeeded = (a.get(10, TimeUnit.SECONDS) ? 1 : 0) + (b.get(10, TimeUnit.SECONDS) ? 1 : 0);

            // then: 승인 성공은 하나, 승인된 신청도 한 건
            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(countRequests("APPROVED")).as("%d번째", round + 1).isEqualTo(1);
        }
    }

    // --- helpers ---

    // 직원이 DAY 하루 오전 반차로 생일 반차를 신청한다
    private static void apply(LocalDate day) {
        service.create(employeeId, new LeaveRequestDtos.Create(typeId, day, day, "생일", null,
                birthday.getId(), HalfDayPart.AM));
    }

    /** 예전(잠금·승인 재확인 전)에 쌓였을 수 있는 결재 대기 생일 반차 */
    private static long createPending(LocalDate day) {
        return jdbc.queryForObject("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, "
                        + "applied_year, status, special_rule_id, special_rule_name, special_rule_days, half_day_part) "
                        + "VALUES (?, ?, ?, ?, 0.5, ?, 'PENDING', ?, '생일 반차', 0.5, 'AM') RETURNING id", Long.class,
                employeeId, typeId, day, day, day.getYear(), birthday.getId());
    }

    /** 출발선에서 같이 시작해 성공하면 true, 횟수 초과로 거부되면 false */
    private static Callable<Boolean> succeeded(CyclicBarrier start, Runnable action) {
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

    private static void assertRejectedForLimit(Future<?> future) {
        assertThatThrownBy(() -> future.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(BusinessException.class)
                .cause().satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ErrorCode.LEAVE_SPECIAL_RULE_LIMIT));
    }

    // 그 상태인 신청 수
    private static int countRequests(String status) {
        return jdbc.queryForObject("SELECT count(*) FROM leave_requests WHERE status = ?", Integer.class, status);
    }

    // 신청 하나의 상태
    private static String statusOf(long id) {
        return jdbc.queryForObject("SELECT status FROM leave_requests WHERE id = ?", String.class, id);
    }

    // 2020-01-01 입사 직원 추가. 사원이 아니면 최상위 부서(없으면 만든다)에 권한 줄을 둔다(V20)
    // 이메일·이름은 암호문, email_hash 는 지문으로 넣는다(V34)
    private static long insertEmployee(String email, String name, String role) {
        Map<String, String> sealed = TestCrypto.employee(email, name);
        long id = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, 'h', ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2020-01-01"));
        if (!"EMPLOYEE".equals(role)) {
            Long root = jdbc.query("SELECT id FROM departments WHERE parent_id IS NULL ORDER BY id LIMIT 1",
                    rs -> rs.next() ? rs.getLong(1) : null);
            if (root == null) {
                root = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('본사') RETURNING id", Long.class);
            }
            jdbc.update("INSERT INTO role_assignments (employee_id, department_id, role) VALUES (?, ?, ?)",
                    id, root, role);
        }
        return id;
    }

    // 다른 스레드가 신호를 줄 때까지 기다린다(20초 넘으면 실패)
    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("기다리다 시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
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
            return SpecialRuleLimitConcurrencyIntegrationTest.dataSource();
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
            when(policies.getActivePolicy()).thenReturn(LeavePolicy.createDefault());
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
