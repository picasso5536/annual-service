package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 보안 점검 M3: "A 를 B 아래로", "B 를 A 아래로" 를 동시에 보내면 둘 다 성공해 A·B 가 서로를 상위로 가리키는 고리가 생겼다.
 * 실제 PostgreSQL 에서 이동이 잠금으로 한 번에 하나씩 되는지, 고리가 이미 있어도 하위 부서 조회·상위 부서 따라가기가 끝나는지 확인한다.
 * <p>근거: SEC-M3(docs/decisions/2026-10-14-security-review.md),
 * docs/developer/developer-guide.md 17장(부서 이동, 부서 구조 잠금). Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("부서 동시 이동과 부서 고리(실제 PostgreSQL)")
class DepartmentMoveConcurrencyIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("department_move");

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static DepartmentService service;
    private static DepartmentRepository departments;
    private static TransactionTemplate tx;

    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private long a;
    private long b;

    /** 마이그레이션을 올린 PostgreSQL 위에 부서 저장소·서비스·트랜잭션만 있는 작은 스프링 컨텍스트를 띄운다. */
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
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

    /** 부서를 모두 지우고 최상위 부서 A·B 두 개만 새로 만든다(반복 테스트에서도 매 회 부른다). */
    @BeforeEach
    void createTopDepartmentsAAndB() {
        jdbc.update("UPDATE departments SET parent_id = NULL");
        jdbc.update("DELETE FROM departments");
        a = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('A') RETURNING id", Long.class);
        b = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('B') RETURNING id", Long.class);
    }

    /** 기다리던 작업 스레드를 멈춘다. */
    @AfterEach
    void shutdownThreads() {
        pool.shutdownNow();
    }

    // SEC-M3 재현을 순서대로 고정한다. 잠금이 없으면 두 번째 이동이 첫 이동의 커밋 전 상태를 보고 검사를 통과해 고리가 생긴다.
    // 잠금을 빼면 이 테스트가 실패한다(개발 문서 17장).
    @Test
    @DisplayName("먼저 시작한 이동이 끝날 때까지 다음 이동은 기다렸다가 고리가 되면 거부된다")
    @Timeout(30)
    void secondMoveWaitsForFirstAndIsRejectedIfItMakesCycle() throws Exception {
        // given: 첫 이동(A → B 아래)이 잠금을 쥔 채 커밋 전에 멈춰 있다
        CountDownLatch movedA = new CountDownLatch(1);
        CountDownLatch commitA = new CountDownLatch(1);
        // 첫 번째: A 를 B 아래로 옮기고 커밋하기 전에 멈춘다(잠금을 쥔 채로)
        Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
            service.move(a, new DepartmentRequests.Move(b));
            movedA.countDown();
            await(commitA);
        }));
        assertThat(movedA.await(10, TimeUnit.SECONDS)).isTrue();

        // when: 두 번째 이동(B → A 아래)을 보낸다
        // 두 번째: B 를 A 아래로. 잠금이 없으면 A 의 이동이 아직 커밋 전이라 검사를 통과해 바로 끝난다
        Future<?> second = pool.submit(() -> service.move(b, new DepartmentRequests.Move(a)));
        // then: 1초 안에 끝나지 않는다(잠금을 기다리는 중)
        assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

        // when: 첫 이동을 커밋한다
        commitA.countDown();
        first.get(10, TimeUnit.SECONDS);
        // then: 기다리던 두 번째 이동은 커밋된 A → B 를 보고 DEPARTMENT_CYCLE 로 거부, A 의 상위는 B, B 는 최상위 그대로
        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(BusinessException.class)
                .cause().satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ErrorCode.DEPARTMENT_CYCLE));

        assertThat(parentOf(a)).isEqualTo(b);
        assertThat(parentOf(b)).isNull();
    }

    // 순서를 고정하지 않은 실제 경합. 타이밍에 따라 한 번은 통과할 수 있어 20번 되풀이한다(잠금을 빼면 실패한다, 개발 문서 17장).
    @Test
    @DisplayName("서로를 상위로 옮기는 두 이동을 동시에 보내면 하나만 성공하고 고리가 생기지 않는다")
    @Timeout(60)
    void concurrentMutualMovesLetOnlyOneSucceedWithoutCycle() throws Exception {
        for (int round = 0; round < 20; round++) {
            // given: 최상위 A·B 를 새로 만든다
            createTopDepartmentsAAndB();
            // when: 두 스레드가 같은 순간에 A → B 아래, B → A 아래 이동을 보낸다
            CyclicBarrier start = new CyclicBarrier(2);
            Future<Boolean> ab = pool.submit(() -> moveAfter(start, a, b));
            Future<Boolean> ba = pool.submit(() -> moveAfter(start, b, a));

            // then: 매번 정확히 하나만 성공하고, A·B 중 적어도 하나는 최상위다(고리 없음)
            int succeeded = (ab.get(10, TimeUnit.SECONDS) ? 1 : 0) + (ba.get(10, TimeUnit.SECONDS) ? 1 : 0);

            assertThat(succeeded).as("%d번째", round + 1).isEqualTo(1);
            assertThat(parentOf(a) == null || parentOf(b) == null).as("%d번째: 고리 없음", round + 1).isTrue();
        }
    }

    // 고치기 전에 생긴 고리가 DB 에 남아 있을 수 있다. 재귀 CTE 가 UNION(중복 제거)이 아니면 끝없이 돌아 팀장 범위 계산·이동이 멈춘다.
    @Test
    @DisplayName("고리가 이미 있어도 하위 부서 조회는 한 바퀴 돌고 끝난다")
    @Timeout(30)
    void subtreeQueryEndsAfterOneLoopOnExistingCycle() {
        // given: A ↔ B 고리
        createCycle();

        // when & then: 어느 쪽에서 조회해도 A·B 두 개로 끝난다(문장 5초 제한에 걸리지 않음)
        assertThat(departments.findSubtreeIds(a)).containsExactlyInAnyOrder(a, b);
        assertThat(departments.findSubtreeIds(b)).containsExactlyInAnyOrder(a, b);
    }

    // 리포트 부서 경로·결재 팀장 찾기가 상위로 올라간다. getParent() 를 그대로 따라가면 고리에서 무한 반복한다.
    @Test
    @DisplayName("고리가 이미 있어도 상위 부서 따라가기는 지나온 부서에서 멈춘다")
    @Timeout(30)
    void ancestorWalkStopsAtVisitedDepartmentOnExistingCycle() {
        // given: A ↔ B 고리
        createCycle();

        // when: 실제 엔티티로 A 에서 위로 따라간다
        List<Long> chain = tx.execute(s -> departments.findById(a).orElseThrow().selfAndAncestors().stream()
                .map(Department::getId).toList());

        // then: A, B 에서 멈춘다(A 를 다시 넣지 않음)
        assertThat(chain).containsExactly(a, b);
    }

    // 남아 있는 고리를 관리자가 화면에서 풀 수 있어야 한다. 고리 안 이동은 막고, 고리 밖 부서 아래로 옮기는 것은 허용한다.
    @Test
    @DisplayName("고리가 이미 있으면 고리 안으로의 이동도 거부된다")
    @Timeout(30)
    void moveIntoExistingCycleIsRejected() {
        // given: A ↔ B 고리와 고리 밖 최상위 부서 C
        createCycle();
        long c = jdbc.queryForObject("INSERT INTO departments (name) VALUES ('C') RETURNING id", Long.class);

        // when & then: A 를 B 아래로(고리 안) → 거부
        assertThatThrownBy(() -> service.move(a, new DepartmentRequests.Move(b)))
                .isInstanceOf(BusinessException.class);
        // when: 고리 밖으로 꺼내는 이동은 된다(고리를 푸는 방법)
        service.move(a, new DepartmentRequests.Move(c));
        // then: A 의 상위는 C
        assertThat(parentOf(a)).isEqualTo(c);
    }

    /** SQL 로 A → B → A 고리를 직접 만든다(이 수정 전 동시 이동으로 생기던 상태) */
    private void createCycle() {
        jdbc.update("UPDATE departments SET parent_id = ? WHERE id = ?", b, a);
        jdbc.update("UPDATE departments SET parent_id = ? WHERE id = ?", a, b);
    }

    /** 두 스레드가 함께 출발하도록 기다렸다가 이동한다. 성공하면 true, 고리로 거부되면 false(그 밖의 오류는 실패). */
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

    /** DB 에 커밋된 상위 부서 id(최상위면 null). */
    private Long parentOf(long id) {
        return jdbc.queryForObject("SELECT parent_id FROM departments WHERE id = ?", Long.class, id);
    }

    /** 신호를 최대 20초 기다린다. 넘으면 실패로 끝내 테스트가 멈춰 있지 않게 한다. */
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

    /** 부서 저장소(JPA)·트랜잭션과 실제 DepartmentService 만 올리는 설정. 직원·일정 저장소는 가짜로 둔다. */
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
            emf.setPackagesToScan("com.company.leave.department.domain", "com.company.leave.employee.domain",
                    "com.company.leave.position");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            TestCrypto.useSpringBeans(emf);
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        DepartmentService departmentService(DepartmentRepository departmentRepository) {
            return new DepartmentService(departmentRepository, mock(EmployeeRepository.class),
                    mock(CalendarEventRepository.class), mock(CalendarEventAttendeeRepository.class));
        }
    }
}
