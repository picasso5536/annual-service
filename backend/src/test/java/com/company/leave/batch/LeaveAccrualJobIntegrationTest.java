package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.LeaveGrantService;
import com.company.leave.leave.LeavePromotionService;
import com.company.leave.leave.accrual.LeaveAccrualCalculator;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.ServiceAwardLookup;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.repository.LeaveBalanceRepository;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 매일 01:00 연차 부여 작업({@link LeaveAccrualScheduler#dailyRecompute})을 실제 PostgreSQL 에서 돌려,
 * 지난 기간 잔여 소멸·당겨쓴 연차 갚기·두 번 실행·자동화 탭 기록이 DB 에 맞게 남는지 확인한다.
 * 실행 시각(cron)은 {@code LeaveAccrualSchedulerTest} 가 본다. 여기서는 작업 메서드를 바로 부른다.
 *
 * <p>계산기와 부여 서비스에는 같은 시계({@link TestClock})를 넣는다. 정한 시각이 없으면 지금(한국 시각)이라,
 * 대부분의 테스트는 입사일을 오늘 기준으로 만든다: 근속 3년이 지나 두어 달 전에 새 연차 기간이 시작된 직원.
 * 기간 연도는 같은 계산기로 구해 날짜에 따라 바뀌지 않게 한다. 날짜 경계 테스트는 시계를 기산일 전날·당일 01:00 으로
 * 옮겨 가며 같은 작업을 돌린다.
 * 정책(기본은 입사일 기준 기본값)과 촉진 발송은 모의 객체다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("매일 연차 부여 작업(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveAccrualJobIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LeavePolicy POLICY = LeavePolicy.createDefault();
    private static final TestClock CLOCK = new TestClock();
    private static final LeavePeriodCalculator PERIODS = new LeavePeriodCalculator(new LeaveAccrualCalculator(),
            new WorkdayCalculator(), ServiceAwardLookup.NONE, CLOCK);
    /** 근속 3년, 지금 기간은 두어 달 전 입사 기념일(1일)에 시작 */
    private static final LocalDate HIRE = LocalDate.now(SEOUL).minusYears(3).minusMonths(2).withDayOfMonth(1);
    /** 모의 정책 서비스가 돌려줄 정책(회계연도 경계 테스트만 바꾼다) */
    private static volatile LeavePolicy policy = POLICY;
    private static final int CUR = PERIODS.currentYear(HIRE, POLICY);
    private static final int PREV = CUR - 1;

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static LeaveAccrualScheduler scheduler;
    private static long annualTypeId;

    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        annualTypeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('ANNUAL_IT', '연차', 1, true, 'DEDUCT') RETURNING id", Long.class);
        context = new AnnotationConfigApplicationContext(Config.class);
        scheduler = context.getBean(LeaveAccrualScheduler.class);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void 비우기() {
        jdbc.update("DELETE FROM leave_requests");
        jdbc.update("DELETE FROM leave_balances");
        jdbc.update("DELETE FROM employees");
        jdbc.update("DELETE FROM scheduled_job_runs");
        CLOCK.reset();
        policy = POLICY;
    }

    @Test
    void 지난_기간에_남은_연차는_소멸하고_이번_기간은_근속_연차로_새로_부여된다() {
        long emp = 직원("a@example.test", "ACTIVE");
        잔액_넣기(emp, PREV, "15", "5");

        scheduler.dailyRecompute();

        잔액 prev = 잔액(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("10");
        assertThat(prev.remaining()).isEqualByComparingTo("0");
        잔액 cur = 잔액(emp, CUR);
        assertThat(cur.granted()).isEqualByComparingTo(PERIODS.entitlement(HIRE, CUR, POLICY))
                .isGreaterThanOrEqualTo(new BigDecimal("15"));
        assertThat(cur.carriedOver()).as("이월 없음").isEqualByComparingTo("0");
        assertThat(cur.remaining()).isEqualByComparingTo(cur.granted());
    }

    @Test
    void 당겨쓴_연차는_이번_기간에서_갚고_지난_기간_기록은_음수로_그대로_둔다() {
        long emp = 직원("b@example.test", "ACTIVE");
        잔액_넣기(emp, PREV, "15", "17");

        scheduler.dailyRecompute();

        잔액 prev = 잔액(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("0");
        assertThat(prev.remaining()).isEqualByComparingTo("-2");
        잔액 cur = 잔액(emp, CUR);
        assertThat(cur.carriedOver()).isEqualByComparingTo("-2");
        assertThat(cur.remaining()).isEqualByComparingTo(cur.granted().subtract(new BigDecimal("2")));
    }

    @Test
    void 지난_기간_날짜로_결재_대기_중인_몫은_소멸하지_않고_남긴다() {
        long emp = 직원("c@example.test", "ACTIVE");
        잔액_넣기(emp, PREV, "15", "5");
        결재_대기(emp, PREV, "2");

        scheduler.dailyRecompute();

        잔액 prev = 잔액(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("8");
        assertThat(prev.remaining()).as("승인되면 뺄 몫").isEqualByComparingTo("2");
    }

    @Test
    void 그보다_오래된_기간에_남은_연차도_소멸한다() {
        long emp = 직원("d@example.test", "ACTIVE");
        잔액_넣기(emp, PREV - 1, "15", "3");
        잔액_넣기(emp, PREV, "15", "15");

        scheduler.dailyRecompute();

        assertThat(잔액(emp, PREV - 1).expired()).isEqualByComparingTo("12");
        assertThat(잔액(emp, PREV - 1).remaining()).isEqualByComparingTo("0");
        assertThat(잔액(emp, PREV).expired()).isEqualByComparingTo("0");
    }

    @Test
    void 같은_날_두_번_실행해도_두_번_소멸하거나_두_번_갚지_않는다() {
        long plus = 직원("e@example.test", "ACTIVE");
        잔액_넣기(plus, PREV, "15", "5");
        long minus = 직원("f@example.test", "ACTIVE");
        잔액_넣기(minus, PREV, "15", "17");

        scheduler.dailyRecompute();
        List<Map<String, Object>> first = 전체_잔액();
        scheduler.dailyRecompute();

        assertThat(전체_잔액()).isEqualTo(first);
        assertThat(잔액(plus, PREV).expired()).isEqualByComparingTo("10");
        assertThat(잔액(minus, CUR).carriedOver()).isEqualByComparingTo("-2");
    }

    @Test
    void 퇴사자는_부여하지도_소멸하지도_않는다() {
        long gone = 직원("g@example.test", "RESIGNED");
        잔액_넣기(gone, PREV, "15", "5");

        scheduler.dailyRecompute();

        assertThat(잔액(gone, PREV).expired()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_balances WHERE employee_id = ? AND year = ?",
                Integer.class, gone, CUR)).isZero();
    }

    @Test
    void 실행_결과가_자동화_탭_기록에_성공과_재직자_수로_남는다() {
        직원("h@example.test", "ACTIVE");
        직원("i@example.test", "ACTIVE");
        직원("j@example.test", "RESIGNED");

        scheduler.dailyRecompute();

        Map<String, Object> run = jdbc.queryForMap(
                "SELECT success, message, finished_at FROM scheduled_job_runs WHERE job = ?", JobRunRecorder.LEAVE_GRANT);
        assertThat(run.get("success")).isEqualTo(true);
        assertThat(run.get("message")).isEqualTo("재직자 2명 부여·재계산");
        assertThat(run.get("finished_at")).isNotNull();
    }

    // --- 날짜 경계: 기산일 전날·당일 01:00 에 같은 작업을 돌린다 ---

    @Test
    void 기산일_전날_01시_작업은_지난_기간을_그대로_두고_당일_01시_작업이_소멸과_새_부여를_한다() {
        // 2023-03-10 입사: 2025년 기간 = 2025-03-10 ~ 2026-03-09, 2026-03-10 에 근속 3년
        long emp = 직원("k@example.test", "ACTIVE", LocalDate.of(2023, 3, 10));
        잔액_넣기(emp, 2025, "15", "5");

        CLOCK.set(LocalDate.of(2026, 3, 9));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2025).expired()).isEqualByComparingTo("0");
        assertThat(잔액(emp, 2025).remaining()).isEqualByComparingTo("10");
        assertThat(잔액_행_수(emp, 2026)).as("새 기간은 아직 없다").isZero();

        CLOCK.set(LocalDate.of(2026, 3, 10));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2025).expired()).isEqualByComparingTo("10");
        assertThat(잔액(emp, 2025).remaining()).isEqualByComparingTo("0");
        assertThat(잔액(emp, 2026).granted()).as("근속 3년: 15 + 1").isEqualByComparingTo("16");
    }

    @Test
    void 입사일이_2월_29일이면_평년_2월_28일_01시_작업에서_새_기간이_시작된다() {
        // 2024-02-29 입사: 2026년 기간 = 2026-02-28 ~ 2027-02-27, 2027-02-28 에 근속 3년
        long emp = 직원("l@example.test", "ACTIVE", LocalDate.of(2024, 2, 29));
        잔액_넣기(emp, 2026, "15", "4");

        CLOCK.set(LocalDate.of(2027, 2, 27));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2026).expired()).isEqualByComparingTo("0");
        assertThat(잔액_행_수(emp, 2027)).isZero();

        CLOCK.set(LocalDate.of(2027, 2, 28));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2026).expired()).isEqualByComparingTo("11");
        assertThat(잔액(emp, 2027).granted()).as("근속 3년: 15 + 1").isEqualByComparingTo("16");
    }

    @Test
    void 회계연도_기준이면_회계_시작일_전날은_그대로이고_당일_01시_작업이_소멸과_새_부여를_한다() {
        policy = fiscalPolicy(4, 1);
        // 2020-09-01 입사: 2026년 기간 = 2026-04-01 ~ 2027-03-31
        long emp = 직원("m@example.test", "ACTIVE", LocalDate.of(2020, 9, 1));
        잔액_넣기(emp, 2026, "17", "7");

        CLOCK.set(LocalDate.of(2027, 3, 31));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2026).granted()).as("근속 5년: 15 + 2").isEqualByComparingTo("17");
        assertThat(잔액(emp, 2026).expired()).isEqualByComparingTo("0");
        assertThat(잔액_행_수(emp, 2027)).isZero();

        CLOCK.set(LocalDate.of(2027, 4, 1));
        scheduler.dailyRecompute();

        assertThat(잔액(emp, 2026).expired()).isEqualByComparingTo("10");
        assertThat(잔액(emp, 2027).granted()).as("근속 6년: 15 + 2").isEqualByComparingTo("17");
        assertThat(잔액(emp, 2027).carriedOver()).isEqualByComparingTo("0");
    }

    // --- helpers ---

    /** 날짜 경계 테스트용 시계: 정한 날이 있으면 그날 한국 시각 01:00(매일 작업 시각), 없으면 지금 */
    static final class TestClock extends Clock {
        private volatile Instant fixed;

        void set(LocalDate seoulDate) {
            fixed = seoulDate.atTime(1, 0).atZone(SEOUL).toInstant();
        }

        void reset() {
            fixed = null;
        }

        @Override
        public ZoneId getZone() {
            return SEOUL;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            Instant at = fixed;
            return at != null ? at : Instant.now();
        }
    }

    private static LeavePolicy fiscalPolicy(int month, int day) {
        LeavePolicy p = LeavePolicy.createDefault();
        p.apply(new LeavePolicy.Settings(
                GrantBasis.FISCAL_YEAR, month, day,
                BigDecimal.valueOf(15), 2, BigDecimal.ONE, BigDecimal.valueOf(25),
                true, 11,
                false, true, false, 0, 0, 0,
                true));
        return p;
    }

    private static int 잔액_행_수(long employeeId, int year) {
        return jdbc.queryForObject("SELECT count(*) FROM leave_balances WHERE employee_id = ? AND year = ?",
                Integer.class, employeeId, year);
    }

    record 잔액(BigDecimal granted, BigDecimal used, BigDecimal carriedOver, BigDecimal expired) {
        BigDecimal remaining() {
            return granted.add(carriedOver).subtract(used).subtract(expired);
        }
    }

    private static long 직원(String email, String status) {
        return 직원(email, status, HIRE);
    }

    private static long 직원(String email, String status, LocalDate hireDate) {
        return jdbc.queryForObject("INSERT INTO employees (email, password_hash, name, hire_date, role, status) "
                + "VALUES (?, 'h', ?, ?, 'EMPLOYEE', ?) RETURNING id", Long.class, email, email, hireDate, status);
    }

    private static void 잔액_넣기(long employeeId, int year, String granted, String used) {
        jdbc.update("INSERT INTO leave_balances (employee_id, year, granted, used) VALUES (?, ?, ?, ?)",
                employeeId, year, new BigDecimal(granted), new BigDecimal(used));
    }

    /** year 기간에서 뺄 결재 대기 연차(기간 시작 열흘 뒤부터) */
    private static void 결재_대기(long employeeId, int year, String days) {
        LocalDate start = PERIODS.startOf(HIRE, year, POLICY).plusDays(10);
        BigDecimal d = new BigDecimal(days);
        jdbc.update("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, applied_year, "
                        + "status, deducted_days) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)",
                employeeId, annualTypeId, start, start.plusDays(d.intValue() - 1), d, year, d);
    }

    private static 잔액 잔액(long employeeId, int year) {
        return jdbc.queryForObject("SELECT granted, used, carried_over, expired FROM leave_balances "
                        + "WHERE employee_id = ? AND year = ?",
                (rs, i) -> new 잔액(rs.getBigDecimal("granted"), rs.getBigDecimal("used"),
                        rs.getBigDecimal("carried_over"), rs.getBigDecimal("expired")),
                employeeId, year);
    }

    private static List<Map<String, Object>> 전체_잔액() {
        return jdbc.queryForList("SELECT employee_id, year, granted, used, carried_over, expired FROM leave_balances "
                + "ORDER BY employee_id, year");
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = {LeaveBalanceRepository.class, EmployeeRepository.class})
    @EnableJpaAuditing
    static class Config {

        @Bean
        DataSource dataSource() {
            return LeaveAccrualJobIntegrationTest.dataSource();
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

        /** EmployeeRepository 의 QueryDSL 조각(EmployeeRepositoryImpl)이 쓴다 */
        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManagerFactory emf) {
            return new JPAQueryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf));
        }

        @Bean
        LeaveAccrualScheduler leaveAccrualScheduler(EmployeeRepository employees, LeaveBalanceRepository balances,
                                                    LeaveRequestRepository requests, DataSource dataSource,
                                                    PlatformTransactionManager tx) {
            PolicyService policies = mock(PolicyService.class);
            when(policies.getActivePolicy()).thenAnswer(inv -> policy);
            LeaveGrantService grants = new LeaveGrantService(employees, balances,
                    new LeaveBalanceService(balances, requests, employees, policies, PERIODS),
                    PERIODS, policies, requests, tx, CLOCK);
            return new LeaveAccrualScheduler(grants, mock(LeavePromotionService.class), policies,
                    new JobRunRecorder(new JdbcTemplate(dataSource)));
        }
    }
}
