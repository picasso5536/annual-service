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
 *
 * <p>실제 PostgreSQL(Testcontainers)에서 V14 까지 올린 뒤 종류를 넣고 V15 이후를 적용해, 운영 DB 를 올릴 때
 * 기존 종류의 값이 어떻게 채워지는지 확인한다. Docker 가 없으면 건너뛴다. 커밋 17bebfb.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 종류 숨기기 열 추가(V15)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveTypeHiddenMigrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    // 코드(SICK·CONDOLENCE)로 숨기던 예전 동작이 V15 이후에도 그대로 이어져야 한다. 병가·경조사가 갑자기 동료에게 보이면 안 된다.
    @Test
    void 기존_병가와_경조사만_숨김으로_켜지고_나머지는_꺼진다() {
        // given: V14 까지 적용한 DB 에 연차·경조사·병가·공가와 관리자가 만든 난임치료 종류
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").target("14").load().migrate();

        종류(jdbc, "ANNUAL", "연차");
        종류(jdbc, "CONDOLENCE", "경조사 휴가");
        종류(jdbc, "SICK", "병가");
        종류(jdbc, "OFFICIAL", "공가");
        종류(jdbc, "FERTILITY", "난임치료"); // 관리자가 만든 종류: 이번 변경 뒤 화면에서 직접 켠다

        // when: 남은 마이그레이션(V15~) 적용
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();

        // then: 경조사·병가만 숨김 켜짐, 연차·공가·난임치료는 꺼짐
        assertThat(jdbc.queryForList(
                "SELECT code || '=' || hidden_from_coworkers FROM leave_types ORDER BY id", String.class))
                .containsExactly("ANNUAL=false", "CONDOLENCE=true", "SICK=true", "OFFICIAL=false", "FERTILITY=false");
    }

    // 준비: V15 전 스키마에 연차처럼 차감하는 휴가 종류 한 줄을 넣는다
    private static void 종류(JdbcTemplate jdbc, String code, String name) {
        jdbc.update("INSERT INTO leave_types (code, name, annual_deduction_mode) VALUES (?, ?, 'DEDUCT')", code, name);
    }
}
