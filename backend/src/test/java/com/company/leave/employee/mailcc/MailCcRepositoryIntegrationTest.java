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
 * <p>서비스 검사를 건너뛴 잘못된 값도 DB 제약(기본 키, 본인 금지 CHECK, ON DELETE CASCADE)이 막는지 실제 PostgreSQL 로 본다.
 * 근거: docs/policy/policy-overview.md 8-1장, 마이그레이션 V16__employee_mail_cc.sql. Docker 가 없으면 건너뛴다.
 * (같은 사람 두 번을 직접 넣는 테스트는 이 클래스에 없다.)
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 메일 참조 표(V16, 실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MailCcRepositoryIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static MailCcRepository repository;

    /** 빈 PostgreSQL 에 마이그레이션을 모두 올리고 직원 1~4번을 넣는다. 테스트끼리 이 DB 를 함께 쓴다. */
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

    // 저장은 "더하기"가 아니라 "바꾸기"다. 예전 행이 남으면 해제한 사람에게도 계속 메일이 간다.
    @Test
    void 저장하면_통째로_바꾸고_고른_순서대로_읽는다() {
        // when: 3·2 저장 / then: 두 사람(순서는 검사하지 않는다)
        repository.replace(1L, List.of(3L, 2L));
        assertThat(repository.findCcIds(1L)).containsExactlyInAnyOrder(3L, 2L);

        // when: 4 만 저장 / then: 3·2 는 사라지고 4 만
        repository.replace(1L, List.of(4L));
        assertThat(repository.findCcIds(1L)).containsExactly(4L);

        // when: 빈 목록 저장 / then: 아무도 없음(재직자 전원에게 보내는 기본)
        repository.replace(1L, List.of());
        assertThat(repository.findCcIds(1L)).isEmpty();
    }

    // 서비스 검사가 빠지는 길(다른 코드에서 저장소 직접 호출)이 생겨도 본인에게 참조 메일이 가는 행은 생기지 않아야 한다.
    @Test
    void 본인을_참조로_넣는_것은_DB가_막는다() {
        // when & then: 2번이 2번을 고르면 CHECK 제약 위반
        assertThatThrownBy(() -> repository.replace(2L, List.of(2L)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 평소에는 직원 행을 지우지 않지만(퇴사는 상태만 바꿈), 지울 때 참조 행이 외래 키로 삭제를 막으면 안 된다.
    @Test
    void 직원_행을_지우면_참조도_함께_지워진다() {
        // given: 임시 직원 9번을 3번이 참조로 고름
        jdbc.update("INSERT INTO employees (id, email, password_hash, name, hire_date) VALUES (9, 'e9@company.com', 'x', '임시', DATE '2024-01-02')");
        repository.replace(3L, List.of(9L));

        // when: 9번 직원 행 삭제
        jdbc.update("DELETE FROM employees WHERE id = 9");

        // then: 3번의 참조 목록도 비었다
        assertThat(repository.findCcIds(3L)).isEmpty();
    }
}
