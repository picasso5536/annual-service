package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V11: 여러 권한(employee_roles) → 권한 하나(employees.role). 가진 권한 중 가장 높은 것 하나만 남는다.
 * <p>예전 DB 를 올렸을 때 누구의 권한도 낮아지거나 비지 않아야 한다. 근거: docs/policy/policy-overview.md 14장
 * "권한은 한 사람당 하나", 마이그레이션 V11__employee_single_role.sql. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("권한 하나로 옮기기(V11)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SingleRoleMigrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    // 여러 권한을 하나로 합칠 때 가장 높은 것을 고르지 않으면 인사관리자가 팀장·사원으로 내려가 관리 화면을 잃는다.
    // 권한이 하나도 없던 사람도 빈 값이 아니라 사원이 되어야 로그인할 수 있다.
    @Test
    void 기존_데이터는_가장_높은_권한_하나만_남고_예전_표는_없어진다() {
        // given: V10 까지 올린 DB 에 권한 조합이 다른 다섯 명(시스템 관리자, 셋 다, 둘, 하나, 없음)
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("10").load().migrate();

        사람(jdbc, 1, "admin", "SYSTEM_ADMIN");
        사람(jdbc, 2, "hr@company.com", "EMPLOYEE", "TEAM_LEAD", "HR_ADMIN");
        사람(jdbc, 3, "lead@company.com", "EMPLOYEE", "TEAM_LEAD");
        사람(jdbc, 4, "emp@company.com", "EMPLOYEE");
        사람(jdbc, 5, "none@company.com");

        // when: V11 부터 V19 까지 올린다(V20 에서 권한이 매핑 테이블로 옮겨 가며 employees.role 이 없어진다)
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("19").load().migrate();

        // then: 각자 가장 높은 권한 하나, 없던 사람은 사원, employee_roles 표는 사라진다
        assertThat(jdbc.queryForList("SELECT email || '=' || role FROM employees ORDER BY id", String.class))
                .containsExactly("admin=SYSTEM_ADMIN", "hr@company.com=HR_ADMIN", "lead@company.com=TEAM_LEAD",
                        "emp@company.com=EMPLOYEE", "none@company.com=EMPLOYEE");
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.employee_roles') IS NULL", Boolean.class)).isTrue();
    }

    /** V11 이전 구조로 직원 한 명과 그 사람의 권한 행들(employee_roles)을 직접 넣는다. */
    private static void 사람(JdbcTemplate jdbc, long id, String email, String... roles) {
        jdbc.update("INSERT INTO employees (id, email, password_hash, name, hire_date) VALUES (?, ?, 'x', '직원', DATE '2024-01-02')",
                id, email);
        for (String role : roles) {
            jdbc.update("INSERT INTO employee_roles (employee_id, role) VALUES (?, ?)", id, role);
        }
    }
}
