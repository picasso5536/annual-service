package com.company.leave.leave;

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
 * V15: 휴가 종류에 "동료에게 종류 숨기기"(hidden_from_coworkers). 예전에 코드로 숨기던 병가·경조사는 켜지고,
 * 나머지(관리자가 만든 종류 포함)는 꺼진 채로 시작한다(보안 점검 L15).
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 종류 숨기기 열 추가(V15)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveTypeHiddenMigrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    @Test
    void 기존_병가와_경조사만_숨김으로_켜지고_나머지는_꺼진다() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("14").load().migrate();

        종류(jdbc, "ANNUAL", "연차");
        종류(jdbc, "CONDOLENCE", "경조사 휴가");
        종류(jdbc, "SICK", "병가");
        종류(jdbc, "OFFICIAL", "공가");
        종류(jdbc, "FERTILITY", "난임치료"); // 관리자가 만든 종류: 이번 변경 뒤 화면에서 직접 켠다

        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.queryForList(
                "SELECT code || '=' || hidden_from_coworkers FROM leave_types ORDER BY id", String.class))
                .containsExactly("ANNUAL=false", "CONDOLENCE=true", "SICK=true", "OFFICIAL=false", "FERTILITY=false");
    }

    private static void 종류(JdbcTemplate jdbc, String code, String name) {
        jdbc.update("INSERT INTO leave_types (code, name, annual_deduction_mode) VALUES (?, ?, 'DEDUCT')", code, name);
    }
}
