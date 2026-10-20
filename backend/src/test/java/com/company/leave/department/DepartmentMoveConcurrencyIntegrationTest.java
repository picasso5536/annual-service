package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.dto.DepartmentRequests;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.repository.EmployeeRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 보안 점검 M3: "A 를 B 아래로", "B 를 A 아래로" 를 동시에 보내면 둘 다 성공해 A·B 가 서로를 상위로 가리키는 고리가 생겼다.
 * 실제 PostgreSQL 에서 이동이 잠금으로 한 번에 하나씩 되는지, 고리가 이미 있어도 하위 부서 조회·상위 부서 따라가기가 끝나는지 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("부서 동시 이동과 부서 고리(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DepartmentMoveConcurrencyIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static DepartmentService service;
    private static DepartmentRepository departments;
    private static TransactionTemplate tx;

    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private long a;
    private long b;

    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
        service = context.getBean(DepartmentService.class);
        departments = context.getBean(DepartmentRepository.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void 최상위_부서_A와_B() {
        jdbc.update("UPDATE departments SET parent_id = NULL");
        jdbc.update("DELETE FROM departments");
        a = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('A') RETURNING id", Long.class);
        b = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('B') RETURNING id", Long.class);
    }

    @AfterEach
    void 스레드_정리() {
        pool.shutdownNow();
    }

    @Test
    @Timeout(30)
    void 먼저_시작한_이동이_끝날_때까지_다음_이동은_기다렸다가_고리가_되면_거부된다() throws Exception {
        CountDownLatch movedA = new CountDownLatch(1);
        CountDownLatch commitA = new CountDownLatch(1);
        // 첫 번째: A 를 B 아래로 옮기고 커밋하기 전에 멈춘다(잠금을 쥔 채로)
        Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
            service.move(a, new DepartmentRequests.Move(b));
            movedA.countDown();
            await(commitA);
        }));
        assertThat(movedA.await(10, TimeUnit.SECONDS)).isTrue();

        // 두 번째: B 를 A 아래로. 잠금이 없으면 A 의 이동이 아직 커밋 전이라 검사를 통과해 바로 끝난다
        Future<?> second = pool.submit(() -> service.move(b, new DepartmentRequests.Move(a)));
        assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

        commitA.countDown();
        first.get(10, TimeUnit.SECONDS);
        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(BusinessException.class)
                .cause().satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ErrorCode.DEPARTMENT_CYCLE));

        assertThat(parentOf(a)).isEqualTo(b);
        assertThat(parentOf(b)).isNull();
    }

    @Test
    @Timeout(60)
    void 서로를_상위로_옮기는_두_이동을_동시에_보내면_하나만_성공하고_고리가_생기지_않는다() throws Exception {
        for (int round = 0; round < 20; round++) {
            최상위_부서_A와_B();
            CyclicBarrier start = new CyclicBarrier(2);
            Future<Boolean> ab = pool.submit(() -> moveAfter(start, a, b));
            Future<Boolean> ba = pool.submit(() -> moveAfter(start, b, a));

            int succeeded = (ab.get(10, TimeUnit.SECONDS) ? 1 : 0) + (ba.get(10, TimeUnit.SECONDS) ? 1 : 0);

            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(parentOf(a) == null || parentOf(b) == null).as("%d번째: 고리 없음", round + 1).isTrue();
        }
    }

    @Test
    @Timeout(30)
    void 고리가_이미_있어도_하위_부서_조회는_한_바퀴_돌고_끝난다() {
        만든_고리();

        assertThat(departments.findSubtreeIds(a)).containsExactlyInAnyOrder(a, b);
        assertThat(departments.findSubtreeIds(b)).containsExactlyInAnyOrder(a, b);
    }

    @Test
    @Timeout(30)
    void 고리가_이미_있어도_상위_부서_따라가기는_지나온_부서에서_멈춘다() {
        만든_고리();

        List<Long> chain = tx.execute(s -> departments.findById(a).orElseThrow().selfAndAncestors().stream()
                .map(Department::getId).toList());

        assertThat(chain).containsExactly(a, b);
    }

    @Test
    @Timeout(30)
    void 고리가_이미_있으면_고리_안으로의_이동도_거부된다() {
        만든_고리();
        long c = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('C') RETURNING id", Long.class);

        assertThatThrownBy(() -> service.move(a, new DepartmentRequests.Move(b)))
                .isInstanceOf(BusinessException.class);
        // 고리 밖으로 꺼내는 이동은 된다(고리를 푸는 방법)
        service.move(a, new DepartmentRequests.Move(c));
        assertThat(parentOf(a)).isEqualTo(c);
    }

    /** SQL 로 A → B → A 고리를 직접 만든다(이 수정 전 동시 이동으로 생기던 상태) */
    private void 만든_고리() {
        jdbc.update("UPDATE departments SET parent_id = ? WHERE id = ?", b, a);
        jdbc.update("UPDATE departments SET parent_id = ? WHERE id = ?", a, b);
    }

    private boolean moveAfter(CyclicBarrier start, long id, long newParentId) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            service.move(id, new DepartmentRequests.Move(newParentId));
            return true;
        } catch (BusinessException e) {
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DEPARTMENT_CYCLE);
            return false;
        }
    }

    private Long parentOf(long id) {
        return jdbc.queryForObject("SELECT parent_id FROM departments WHERE id = ?", Long.class, id);
    }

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

    /** 고리 때문에 끝나지 않는 쿼리가 생겨도 테스트가 멈추지 않게 문장마다 5초 제한 */
    private static DataSource dataSource() {
        String url = PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?")
                + "options=-c%20statement_timeout%3D" + Duration.ofSeconds(5).toMillis();
        return new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword());
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = DepartmentRepository.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return DepartmentMoveConcurrencyIntegrationTest.dataSource();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
            emf.setDataSource(dataSource);
            emf.setPackagesToScan("com.company.leave.department.domain", "com.company.leave.employee.domain");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        DepartmentService departmentService(DepartmentRepository departmentRepository) {
            return new DepartmentService(departmentRepository, mock(EmployeeRepository.class),
                    mock(CalendarEventRepository.class));
        }
    }
}
