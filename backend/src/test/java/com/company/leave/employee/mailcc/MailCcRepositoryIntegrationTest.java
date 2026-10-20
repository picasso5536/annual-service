package com.company.leave.employee.mailcc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V16 employee_mail_cc 와 저장소: 통째로 바꾸기, 같은 사람 두 번·본인 고르기는 DB 가 막음, 직원을 지우면 함께 지워짐.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 메일 참조 표(V16, 실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MailCcRepositoryIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static MailCcRepository repository;

    @BeforeAll
    static void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(ds);
        repository = new MailCcRepository(jdbc);
        for (long id = 1; id <= 4; id++) {
            jdbc.update("INSERT INTO employees (id, email, password_hash, name, hire_date) VALUES (?, ?, 'x', '직원', DATE '2024-01-02')",
                    id, "e" + id + "@company.com");
        }
    }

    @Test
    void 저장하면_통째로_바꾸고_고른_순서대로_읽는다() {
        repository.replace(1L, List.of(3L, 2L));
        assertThat(repository.findCcIds(1L)).containsExactlyInAnyOrder(3L, 2L);

        repository.replace(1L, List.of(4L));
        assertThat(repository.findCcIds(1L)).containsExactly(4L);

        repository.replace(1L, List.of());
        assertThat(repository.findCcIds(1L)).isEmpty();
    }

    @Test
    void 본인을_참조로_넣는_것은_DB가_막는다() {
        assertThatThrownBy(() -> repository.replace(2L, List.of(2L)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 직원_행을_지우면_참조도_함께_지워진다() {
        jdbc.update("INSERT INTO employees (id, email, password_hash, name, hire_date) VALUES (9, 'e9@company.com', 'x', '임시', DATE '2024-01-02')");
        repository.replace(3L, List.of(9L));

        jdbc.update("DELETE FROM employees WHERE id = 9");

        assertThat(repository.findCcIds(3L)).isEmpty();
    }
}
