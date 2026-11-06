package com.company.leave.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.common.crypto.TestCrypto;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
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
 * 매일 연차 부여 작업(정책의 실행 시각, 기본 01:00; {@link LeaveAccrualScheduler#dailyRecompute})을 실제 PostgreSQL 에서 돌려,
 * 지난 기간 잔여 소멸·당겨쓴 연차 갚기·두 번 실행·자동화 탭 기록이 DB 에 맞게 남는지 확인한다.
 * 실행 시각(cron)은 {@code LeaveAccrualSchedulerTest} 가 본다. 여기서는 작업 메서드를 바로 부른다.
 *
 * <p>계산기와 부여 서비스에는 같은 시계({@link TestClock})를 넣는다. 정한 시각이 없으면 지금(한국 시각)이라,
 * 대부분의 테스트는 입사일을 오늘 기준으로 만든다: 근속 3년이 지나 두어 달 전에 새 연차 기간이 시작된 직원.
 * 기간 연도는 같은 계산기로 구해 날짜에 따라 바뀌지 않게 한다. 날짜 경계 테스트는 시계를 기산일 전날·당일 01:00 으로
 * 옮겨 가며 같은 작업을 돌린다.
 * 정책(기본은 입사일 기준 기본값)과 촉진 발송은 모의 객체다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 1장(2월 29일 입사자 기념일)·2장(부여)·3장(소멸·당겨쓴 연차 갚기)·10장(자동 작업),
 * docs/decisions/2026-10-20-no-carryover.md, docs/decisions/2026-10-13-negative-leave-repayment.md.
 * 같은 규칙을 모의 저장소로 보는 단위 테스트는 {@code LeaveGrantServicePeriodTest}, 여기서는 실제 DB 의 잔액 행과 실행 기록을 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("매일 연차 부여 작업(실제 PostgreSQL)")
class LeaveAccrualJobIntegrationTest {

    // 클래스 전체가 함께 쓰는 PostgreSQL 16 컨테이너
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
    // 위 직원의 지금 기간과 바로 전 기간(시작 연도로 부른다)
    private static final int CUR = PERIODS.currentYear(HIRE, POLICY);
    private static final int PREV = CUR - 1;

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static LeaveAccrualScheduler scheduler;
    private static long annualTypeId;

    // 한 번만: 마이그레이션 적용, 연차에서 차감하는 휴가 종류 하나 추가, 실제 부여 서비스로 스케줄러 조립
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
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

    // 테스트마다 휴가·잔액·직원·실행 기록을 비우고 시계(지금)와 정책(입사일 기준 기본값)을 되돌린다
    @BeforeEach
    void clearTables() {
        jdbc.update("DELETE FROM leave_requests");
        jdbc.update("DELETE FROM leave_balances");
        jdbc.update("DELETE FROM employees");
        jdbc.update("DELETE FROM scheduled_job_runs");
        CLOCK.reset();
        policy = POLICY;
    }

    // 기본 흐름: 새 기간이 시작된 직원은 지난 기간 잔여가 소멸하고 이번 기간은 근속 연차로 새로 부여된다(이월 없음).
    @Test
    @DisplayName("지난 기간에 남은 연차는 소멸하고 이번 기간은 근속 연차로 새로 부여된다")
    void previousRemainderExpiresAndCurrentPeriodGrantedBySeniority() {
        // given: 근속 3년, 두어 달 전 새 기간 시작, 지난 기간 15일 중 5일 사용(잔여 10일)
        long emp = insertEmployee("a@example.test", "ACTIVE");
        insertBalance(emp, PREV, "15", "5");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 지난 기간 10일 소멸, 이번 기간은 근속 연차(15일 이상)만큼 부여되고 이월 0
        BalanceRow prev = balance(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("10");
        assertThat(prev.remaining()).isEqualByComparingTo("0");
        BalanceRow cur = balance(emp, CUR);
        assertThat(cur.granted()).isEqualByComparingTo(PERIODS.entitlement(HIRE, CUR, POLICY))
                .isGreaterThanOrEqualTo(new BigDecimal("15"));
        assertThat(cur.carriedOver()).as("이월 없음").isEqualByComparingTo("0");
        assertThat(cur.remaining()).isEqualByComparingTo(cur.granted());
    }

    // 당겨쓴 연차는 새 기간에서 갚는다: 지난 기간은 음수 기록을 그대로 두고 이번 기간 이월을 음수로 넣는다.
    @Test
    @DisplayName("당겨쓴 연차는 이번 기간에서 갚고 지난 기간 기록은 음수로 그대로 둔다")
    void borrowedLeaveIsRepaidFromCurrentAndPreviousStaysNegative() {
        // given: 지난 기간 15일에 17일 사용(잔여 -2일)
        long emp = insertEmployee("b@example.test", "ACTIVE");
        insertBalance(emp, PREV, "15", "17");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 지난 기간은 소멸 없이 -2 그대로, 이번 기간 이월 -2로 그만큼 잔여가 줄어듦
        BalanceRow prev = balance(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("0");
        assertThat(prev.remaining()).isEqualByComparingTo("-2");
        BalanceRow cur = balance(emp, CUR);
        assertThat(cur.carriedOver()).isEqualByComparingTo("-2");
        assertThat(cur.remaining()).isEqualByComparingTo(cur.granted().subtract(new BigDecimal("2")));
    }

    // 지난 기간 날짜로 결재 대기 중인 연차는 기산일 뒤 승인돼도 뺄 수 있게 소멸하지 않고 남긴다(정책 3장).
    @Test
    @DisplayName("지난 기간 날짜로 결재 대기 중인 몫은 소멸하지 않고 남긴다")
    void pendingDaysInPreviousPeriodAreNotExpired() {
        // given: 지난 기간 15일 중 5일 사용(잔여 10일), 그 기간 날짜로 2일 결재 대기
        long emp = insertEmployee("c@example.test", "ACTIVE");
        insertBalance(emp, PREV, "15", "5");
        insertPending(emp, PREV, "2");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 10일 중 8일만 소멸, 결재 대기 2일은 잔여로 남김
        BalanceRow prev = balance(emp, PREV);
        assertThat(prev.expired()).isEqualByComparingTo("8");
        assertThat(prev.remaining()).as("승인되면 뺄 몫").isEqualByComparingTo("2");
    }

    // 바로 전 기간보다 오래된 기간(서버가 오래 꺼져 있었던 경우 등)에 남은 연차도 소멸한다.
    @Test
    @DisplayName("그보다 오래된 기간에 남은 연차도 소멸한다")
    void remainderInOlderPeriodsAlsoExpires() {
        // given: 두 기간 전 15일 중 3일 사용(잔여 12일), 지난 기간은 다 씀
        long emp = insertEmployee("d@example.test", "ACTIVE");
        insertBalance(emp, PREV - 1, "15", "3");
        insertBalance(emp, PREV, "15", "15");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 두 기간 전 잔여 12일 소멸, 지난 기간은 소멸할 것 없음
        assertThat(balance(emp, PREV - 1).expired()).isEqualByComparingTo("12");
        assertThat(balance(emp, PREV - 1).remaining()).isEqualByComparingTo("0");
        assertThat(balance(emp, PREV).expired()).isEqualByComparingTo("0");
    }

    // 같은 날 다시 돌아도(수동 실행·복원 뒤 재계산) 결과가 같아야 한다: 두 번 소멸하거나 두 번 갚으면 안 된다.
    @Test
    @DisplayName("같은 날 두 번 실행해도 두 번 소멸하거나 두 번 갚지 않는다")
    void runningTwiceSameDayDoesNotExpireOrRepayTwice() {
        // given: 잔여 10일 남은 직원과 2일 당겨쓴 직원
        long plus = insertEmployee("e@example.test", "ACTIVE");
        insertBalance(plus, PREV, "15", "5");
        long minus = insertEmployee("f@example.test", "ACTIVE");
        insertBalance(minus, PREV, "15", "17");

        // when: 같은 날 두 번 실행
        scheduler.dailyRecompute();
        List<Map<String, Object>> first = allBalances();
        scheduler.dailyRecompute();

        // then: 두 번째 실행 뒤 잔액 표가 첫 실행 뒤와 똑같음(소멸 10일, 이월 -2 그대로)
        assertThat(allBalances()).isEqualTo(first);
        assertThat(balance(plus, PREV).expired()).isEqualByComparingTo("10");
        assertThat(balance(minus, CUR).carriedOver()).isEqualByComparingTo("-2");
    }

    // 부여·소멸은 재직자만 대상이다: 퇴사자의 잔액은 건드리지 않는다.
    @Test
    @DisplayName("퇴사자는 부여하지도 소멸하지도 않는다")
    void resignedEmployeeIsNeitherGrantedNorExpired() {
        // given: 퇴사자, 지난 기간 잔여 10일
        long gone = insertEmployee("g@example.test", "RESIGNED");
        insertBalance(gone, PREV, "15", "5");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 소멸 없음, 이번 기간 잔액 행도 생기지 않음
        assertThat(balance(gone, PREV).expired()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_balances WHERE employee_id = ? AND year = ?",
                Integer.class, gone, CUR)).isZero();
    }

    // 자동화 탭은 scheduled_job_runs 기록을 보여 준다: 성공 여부, "재직자 N명 부여·재계산" 문구, 끝난 시각.
    @Test
    @DisplayName("실행 결과가 자동화 탭 기록에 성공과 재직자 수로 남는다")
    void runIsRecordedAsSuccessWithActiveCount() {
        // given: 재직자 2명, 퇴사자 1명
        insertEmployee("h@example.test", "ACTIVE");
        insertEmployee("i@example.test", "ACTIVE");
        insertEmployee("j@example.test", "RESIGNED");

        // when: 매일 부여 작업 실행
        scheduler.dailyRecompute();

        // then: 성공, "재직자 2명 부여·재계산"(퇴사자 제외), 끝난 시각 기록
        Map<String, Object> run = jdbc.queryForMap(
                "SELECT success, message, finished_at FROM scheduled_job_runs WHERE job = ?", JobRunRecorder.LEAVE_GRANT);
        assertThat(run.get("success")).isEqualTo(true);
        assertThat(run.get("message")).isEqualTo("재직자 2명 부여·재계산");
        assertThat(run.get("finished_at")).isNotNull();
    }

    // --- 날짜 경계: 기산일 전날·당일 01:00 에 같은 작업을 돌린다 ---

    // 날짜 경계: 기산일 전날 작업은 아무것도 바꾸지 않고, 당일 01:00 작업에서 소멸과 새 부여가 일어난다.
    @Test
    @DisplayName("기산일 전날 01시 작업은 지난 기간을 그대로 두고 당일 01시 작업이 소멸과 새 부여를 한다")
    void anniversaryEveRunKeepsPeriodAndAnniversaryRunExpiresAndGrants() {
        // given: 2023-03-10 입사 — 2025년 기간 = 2025-03-10 ~ 2026-03-09, 2026-03-10 에 근속 3년. 2025년 기간 15일 중 5일 사용
        long emp = insertEmployee("k@example.test", "ACTIVE", LocalDate.of(2023, 3, 10));
        insertBalance(emp, 2025, "15", "5");

        // when: 기산일 전날(2026-03-09) 01:00 작업
        CLOCK.set(LocalDate.of(2026, 3, 9));
        scheduler.dailyRecompute();

        // then: 2025년 기간 잔여 10일 그대로, 2026년 기간 행은 아직 없음
        assertThat(balance(emp, 2025).expired()).isEqualByComparingTo("0");
        assertThat(balance(emp, 2025).remaining()).isEqualByComparingTo("10");
        assertThat(balanceRowCount(emp, 2026)).as("새 기간은 아직 없다").isZero();

        // when: 기산일 당일(2026-03-10) 01:00 작업
        CLOCK.set(LocalDate.of(2026, 3, 10));
        scheduler.dailyRecompute();

        // then: 2025년 잔여 10일 소멸, 2026년 기간은 근속 3년 16일 부여
        assertThat(balance(emp, 2025).expired()).isEqualByComparingTo("10");
        assertThat(balance(emp, 2025).remaining()).isEqualByComparingTo("0");
        assertThat(balance(emp, 2026).granted()).as("근속 3년: 15 + 1").isEqualByComparingTo("16");
    }

    // 2월 29일 입사자는 평년에 2월 28일을 기념일로 본다(정책 1장): 그날 01:00 작업에서 새 기간이 시작돼야 한다.
    @Test
    @DisplayName("입사일이 2월 29일이면 평년 2월 28일 01시 작업에서 새 기간이 시작된다")
    void feb29HireStartsNewPeriodOnFeb28InCommonYear() {
        // given: 2024-02-29 입사 — 2026년 기간 = 2026-02-28 ~ 2027-02-27, 2027-02-28 에 근속 3년. 2026년 기간 4일 사용
        long emp = insertEmployee("l@example.test", "ACTIVE", LocalDate.of(2024, 2, 29));
        insertBalance(emp, 2026, "15", "4");

        // when: 기간 마지막 날(2027-02-27) 01:00 작업
        CLOCK.set(LocalDate.of(2027, 2, 27));
        scheduler.dailyRecompute();

        // then: 소멸 없음, 2027년 기간 행 없음
        assertThat(balance(emp, 2026).expired()).isEqualByComparingTo("0");
        assertThat(balanceRowCount(emp, 2027)).isZero();

        // when: 평년 기념일(2027-02-28) 01:00 작업
        CLOCK.set(LocalDate.of(2027, 2, 28));
        scheduler.dailyRecompute();

        // then: 2026년 기간 잔여 11일(근속 2년 15일 − 4일) 소멸, 2027년 기간 16일 부여
        assertThat(balance(emp, 2026).expired()).isEqualByComparingTo("11");
        assertThat(balance(emp, 2027).granted()).as("근속 3년: 15 + 1").isEqualByComparingTo("16");
    }

    // 회계연도 기준(4월 1일 시작)도 같다: 시작일 전날은 그대로, 시작일 01:00 작업에서 소멸과 새 부여가 일어난다.
    @Test
    @DisplayName("회계연도 기준이면 회계 시작일 전날은 그대로이고 당일 01시 작업이 소멸과 새 부여를 한다")
    void fiscalYearStartRunExpiresAndGrantsButEveDoesNot() {
        // given: 회계연도 기준(4월 1일 시작)
        policy = fiscalPolicy(4, 1);
        // 2020-09-01 입사: 2026년 기간 = 2026-04-01 ~ 2027-03-31, 그 기간 17일 중 7일 사용
        long emp = insertEmployee("m@example.test", "ACTIVE", LocalDate.of(2020, 9, 1));
        insertBalance(emp, 2026, "17", "7");

        // when: 회계연도 마지막 날(2027-03-31) 01:00 작업
        CLOCK.set(LocalDate.of(2027, 3, 31));
        scheduler.dailyRecompute();

        // then: 2026년 기간은 근속 5년 17일로 다시 계산될 뿐 소멸 없음, 2027년 행 없음
        assertThat(balance(emp, 2026).granted()).as("근속 5년: 15 + 2").isEqualByComparingTo("17");
        assertThat(balance(emp, 2026).expired()).isEqualByComparingTo("0");
        assertThat(balanceRowCount(emp, 2027)).isZero();

        // when: 새 회계연도 시작일(2027-04-01) 01:00 작업
        CLOCK.set(LocalDate.of(2027, 4, 1));
        scheduler.dailyRecompute();

        // then: 2026년 잔여 10일 소멸, 2027년 17일 부여, 이월 0
        assertThat(balance(emp, 2026).expired()).isEqualByComparingTo("10");
        assertThat(balance(emp, 2027).granted()).as("근속 6년: 15 + 2").isEqualByComparingTo("17");
        assertThat(balance(emp, 2027).carriedOver()).isEqualByComparingTo("0");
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

    // 회계연도 기준 정책: 시작 월·일만 정하고 부여 일수 규칙은 기본값(15일, 2년마다 1일, 상한 25일)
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

    // 그 직원·연도의 잔액 행 수(새 기간 행이 생겼는지 볼 때)
    private static int balanceRowCount(long employeeId, int year) {
        return jdbc.queryForObject("SELECT count(*) FROM leave_balances WHERE employee_id = ? AND year = ?",
                Integer.class, employeeId, year);
    }

    // DB 에서 읽은 잔액 한 행. 잔여 = 부여 + 이월 − 사용 − 소멸
    record BalanceRow(BigDecimal granted, BigDecimal used, BigDecimal carriedOver, BigDecimal expired) {
        BigDecimal remaining() {
            return granted.add(carriedOver).subtract(used).subtract(expired);
        }
    }

    // 기본 입사일(근속 3년, 두어 달 전 새 기간 시작) 직원 추가
    private static long insertEmployee(String email, String status) {
        return insertEmployee(email, status, HIRE);
    }

    // 입사일을 정한 일반 직원(EMPLOYEE) 추가
    private static long insertEmployee(String email, String status, LocalDate hireDate) {
        // 권한 줄(role_assignments)이 없으면 사원이다(V20). 이메일·이름은 암호문, email_hash 는 지문(V34)
        Map<String, String> sealed = TestCrypto.employee(email, email);
        return jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date, status) "
                + "VALUES (?, ?, 'h', ?, ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date(hireDate.toString()), status);
    }

    // 그 기간에 부여·승인된 사용 일수를 넣은 잔액 행(이월·소멸은 0)
    private static void insertBalance(long employeeId, int year, String granted, String used) {
        jdbc.update("INSERT INTO leave_balances (employee_id, year, granted, used) VALUES (?, ?, ?, ?)",
                employeeId, year, new BigDecimal(granted), new BigDecimal(used));
    }

    /** year 기간에서 뺄 결재 대기 연차(기간 시작 열흘 뒤부터) */
    private static void insertPending(long employeeId, int year, String days) {
        LocalDate start = PERIODS.startOf(HIRE, year, POLICY).plusDays(10);
        BigDecimal d = new BigDecimal(days);
        jdbc.update("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, applied_year, "
                        + "status, deducted_days) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)",
                employeeId, annualTypeId, start, start.plusDays(d.intValue() - 1), d, year, d);
    }

    // 그 직원·연도의 잔액 행 읽기
    private static BalanceRow balance(long employeeId, int year) {
        return jdbc.queryForObject("SELECT granted, used, carried_over, expired FROM leave_balances "
                        + "WHERE employee_id = ? AND year = ?",
                (rs, i) -> new BalanceRow(rs.getBigDecimal("granted"), rs.getBigDecimal("used"),
                        rs.getBigDecimal("carried_over"), rs.getBigDecimal("expired")),
                employeeId, year);
    }

    // 모든 잔액 행(두 번 실행해도 그대로인지 비교할 때)
    private static List<Map<String, Object>> allBalances() {
        return jdbc.queryForList("SELECT employee_id, year, granted, used, carried_over, expired FROM leave_balances "
                + "ORDER BY employee_id, year");
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    // 테스트 전용 최소 스프링 구성: JPA 저장소와 실제 부여 서비스, 정책·촉진은 모의 객체, 실행 기록은 실제 DB
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = {LeaveBalanceRepository.class, EmployeeRepository.class})
    @Import(TestCrypto.Beans.class)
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
            TestCrypto.useSpringBeans(emf);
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
                    new JobRunRecorder(new JdbcTemplate(dataSource), null, null, mock(AuditService.class)), null, null);
        }
    }
}
