package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 비밀번호 찾기 요청이 실제 트랜잭션 프록시·DB 에서 동작하는지. 모의 저장소 테스트로는 트랜잭션 없이
 * 삭제 쿼리(@Modifying)를 실행해 실패하는 문제를 잡지 못한다.
 * 근거: 2026-10-13 보안 점검 1번(docs/decisions/2026-10-13-security-review.md). IP 제한을 붙이면서 트랜잭션이 빠져
 * 재직자는 500, 없는 이메일은 200 으로 응답이 달라 재직자 이메일이 드러났다(커밋 9a758cb).
 * 지금은 토큰 발급만 짧은 트랜잭션(TransactionTemplate)으로 감싼다(SEC-M1, developer-guide 4장).
 * Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("비밀번호 찾기 요청(실제 PostgreSQL)")
class PasswordResetRequestIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("password_reset");

    private static final String EMAIL = "user@company.com";
    private static final EmployeeRepository EMPLOYEES = mock(EmployeeRepository.class);
    /** 요청 횟수 제한(이메일 30분 1번)의 시계. 두 번째 요청이 제한에 걸리지 않게 30분 앞으로 돌린다 */
    private static final ResetRequestLimiterTest.AdjustableClock LIMITER_CLOCK =
            new ResetRequestLimiterTest.AdjustableClock(Instant.parse("2027-01-04T00:00:00Z"));

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static Long employeeId;

    // 공통 준비: 실제 DB 에 마이그레이션을 적용하고 재직 직원 한 명을 넣은 뒤, 실제 트랜잭션 관리자를 쓰는 서비스를 띄운다
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        Map<String, String> sealed = TestCrypto.employee(EMAIL, "직원");
        Long id = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, 'x', ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2024-01-02"));
        Employee employee = Employee.builder().email(EMAIL).passwordHash("x").name("직원")
                .hireDate(LocalDate.of(2024, 1, 2)).build();
        ReflectionTestUtils.setField(employee, "id", id);
        employeeId = id;
        when(EMPLOYEES.findByEmail(any())).thenReturn(Optional.of(employee));
        context = new AnnotationConfigApplicationContext(Config.class);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 발급마다 "이전 미사용 토큰 삭제"(@Modifying) 쿼리를 실제로 실행하게 해, 트랜잭션이 빠지면 예외로 드러나게 한다.
    // 같은 이메일은 30분에 1번만 받으므로(ResetRequestLimiter) 제한 시계를 30분 돌린 뒤 다시 요청해야 두 번째 발급이 실제로 일어난다.
    @Test
    @DisplayName("재직 중인 계정이면 IP와 함께 요청해도 오류 없이 재설정 토큰이 저장되고 다시 요청하면 새 토큰으로 바뀐다")
    void activeAccountRequestWithIpStoresResetTokenWithoutError() {
        // given: 같은 재직 직원 이메일로 IP 와 함께 한 번 요청해 토큰 하나가 저장된다
        PasswordResetService service = context.getBean(PasswordResetService.class);
        service.requestReset(EMAIL, "10.0.0.1");
        String first = jdbc.queryForObject("SELECT token_hash FROM password_reset_tokens", String.class);

        // when: 이메일 제한(30분)이 지난 뒤 다시 요청한다
        LIMITER_CLOCK.advance(Duration.ofMinutes(30));
        service.requestReset(EMAIL, "10.0.0.1");

        // then: 이전 미사용 토큰은 지워지고 새 토큰 하나만 남는다
        assertThat(jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT token_hash FROM password_reset_tokens", String.class))
                .isNotEqualTo(first);
    }

    // 매일 정리 작업의 DELETE 문(2026-11-16)이 실제 DB 에서 조건을 지우는 순간에 보는지. 아직 쓸 수 있는 링크가 지워지면 메일 링크가 바로 죽는다.
    @Test
    @DisplayName("정리 작업은 썼거나 만료된 토큰만 지우고 아직 쓸 수 있는 토큰은 남긴다")
    void cleanupDeletesOnlyUsedOrExpiredTokens() {
        // given: 이미 쓴 토큰, 쓰지 않았지만 만료된 토큰, 아직 쓸 수 있는 토큰 하나씩
        jdbc.update("DELETE FROM password_reset_tokens");
        Instant now = Instant.now();
        insertToken("u", now.minusSeconds(600), now.plusSeconds(1200), now.minusSeconds(300));
        insertToken("e", now.minusSeconds(86_400), now.minusSeconds(84_600), null);
        insertToken("v", now.minusSeconds(60), now.plusSeconds(1740), null);

        // when: 정리 작업이 부르는 삭제 쿼리를 지금 시각으로 실행
        int deleted = context.getBean(PasswordResetTokenRepository.class).deleteUsedOrExpired(now);

        // then: 2건이 지워지고 쓸 수 있는 토큰만 남는다(다른 테스트에 영향이 없게 비운다)
        try {
            assertThat(deleted).isEqualTo(2);
            assertThat(jdbc.queryForList("SELECT left(token_hash, 1) FROM password_reset_tokens", String.class))
                    .isEqualTo(List.of("v"));
        } finally {
            jdbc.update("DELETE FROM password_reset_tokens");
        }
    }

    // 준비: 첫 글자로 구분할 수 있는 토큰 한 줄(해시 64자)
    private static void insertToken(String mark, Instant createdAt, Instant expiresAt, Instant usedAt) {
        jdbc.update("INSERT INTO password_reset_tokens (employee_id, token_hash, expires_at, used_at, created_at) "
                + "VALUES (?, ?, ?, ?, ?)", employeeId, mark.repeat(64), Timestamp.from(expiresAt),
                usedAt != null ? Timestamp.from(usedAt) : null, Timestamp.from(createdAt));
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = PasswordResetTokenRepository.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return PasswordResetRequestIntegrationTest.dataSource();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
            emf.setDataSource(dataSource);
            emf.setPackagesToScan("com.company.leave.auth.password.domain");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        PasswordResetService passwordResetService(PasswordResetTokenRepository tokens,
                                                  PlatformTransactionManager transactionManager) {
            return new PasswordResetService(tokens, EMPLOYEES, mock(PasswordEncoder.class),
                    mock(ApplicationEventPublisher.class), mock(SessionTerminator.class), new ResetRequestLimiter(LIMITER_CLOCK),
                    mock(AuditService.class), Clock.systemUTC(), new TransactionTemplate(transactionManager));
        }
    }
}
