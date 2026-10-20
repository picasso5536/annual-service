package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 칸 길이를 넘는 값도 이벤트 로그가 실제 DB 에 저장되는지(2026-10-14 점검 M4).
 * 예전에는 INSERT 가 "value too long" 으로 실패하고 기록만 사라졌다. 모의 저장소로는 잡을 수 없어 실제 PostgreSQL 로 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("이벤트 로그 칸 길이(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AuditLogIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    @DisplayName("모든 칸이 한도를 넘어도(NUL 문자 포함) 행이 저장되고 칸 길이 안에 들어간다")
    void 한도를_넘는_값도_저장된다() {
        context.getBean(AuditService.class).record(null, "이".repeat(150), "a".repeat(80),
                "b".repeat(80), "0".repeat(70) + "2", "/api/employees/export?pad=" + "A".repeat(1100) + "\0", true);

        Map<String, Object> row = jdbc.queryForMap("SELECT actor_name, action, entity_type, entity_id, detail "
                + "FROM audit_logs ORDER BY id DESC LIMIT 1");
        assertThat((String) row.get("actor_name")).hasSize(100);
        assertThat((String) row.get("action")).hasSize(60);
        assertThat((String) row.get("entity_type")).hasSize(60);
        assertThat((String) row.get("entity_id")).hasSize(60);
        assertThat((String) row.get("detail")).hasSize(1000).endsWith(AuditService.TRUNCATED_MARK);
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = AuditLogRepository.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return AuditLogIntegrationTest.dataSource();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
            emf.setDataSource(dataSource);
            emf.setPackagesToScan("com.company.leave.audit.domain");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        AuditService auditService(AuditLogRepository repository) {
            return new AuditService(repository);
        }
    }
}
