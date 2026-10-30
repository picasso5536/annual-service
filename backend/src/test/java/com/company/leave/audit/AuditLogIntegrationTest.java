package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.leave.audit.dto.AuditLogResponse;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.employee.repository.EmployeeText;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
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
 * 칸 길이를 넘는 값도 이벤트 로그가 실제 DB 에 저장되는지(SEC-M4).
 * 예전에는 INSERT 가 "value too long" 으로 실패하고 기록만 사라졌다. 모의 저장소로는 잡을 수 없어 실제 PostgreSQL 로 본다.
 *
 * <p>코드의 칸 길이 상수(AuditLog)가 실제 마이그레이션의 칸 길이와 같아야 이 테스트가 통과한다. 둘 중 하나만 바꾸면 잡힌다.
 * 사용자 이름(actor_name)·상세(detail)는 V33 부터 암호문을 담는 text 칸이라, 평문을 상수 길이로 자른 뒤 암호화했는지 본다.
 * 같은 까닭으로 사용자 검색은 이름이 맞는 직원 ID(actor_id)로 찾는다(docs/decisions/2026-10-29-personal-data-encryption.md 추가 결정 2).
 * 근거: docs/decisions/2026-10-14-security-review.md M4, docs/developer/developer-guide.md 13장.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("이벤트 로그 칸 길이(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AuditLogIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static final EmployeeRepository EMPLOYEES = mock(EmployeeRepository.class);

    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;

    /** 임시 PostgreSQL 에 실제 마이그레이션을 모두 적용하고, 이벤트 로그 저장소·서비스만 올린 작은 스프링 컨텍스트를 만든다. */
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
    }

    /** 스프링 컨텍스트를 닫는다(Docker 가 없어 만들지 못했으면 건너뜀). */
    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 기록이 저장되지 않으면 그 변경·내려받기는 아무 흔적이 없다. 실제 DB 에서 INSERT 가 성공하는지가 핵심이다.
    @Test
    @DisplayName("모든 칸이 한도를 넘어도(NUL 문자 포함) 행이 저장되고 칸 길이 안에 들어간다")
    void 한도를_넘는_값도_저장된다() {
        // when: 사용자 150자, 동작·대상 80자, 0 70개 붙인 번호, NUL 이 든 1100자 넘는 상세로 기록
        context.getBean(AuditService.class).record(null, "이".repeat(150), "a".repeat(80),
                "b".repeat(80), "0".repeat(70) + "2", "/api/employees/export?pad=" + "A".repeat(1100) + "\0", true);

        // then: 행이 저장됐고 각 칸은 한도(100·60·60·60·1000)에 딱 맞게 잘렸고 상세 끝에 잘림 표시(이름·상세는 풀어서 본다)
        Map<String, Object> row = jdbc.queryForMap("SELECT actor_name, action, entity_type, entity_id, detail "
                + "FROM audit_logs ORDER BY id DESC LIMIT 1");
        assertThat((String) row.get("actor_name")).startsWith("v1:");
        assertThat(TestCrypto.cipher().decrypt((String) row.get("actor_name"))).hasSize(100);
        assertThat((String) row.get("action")).hasSize(60);
        assertThat((String) row.get("entity_type")).hasSize(60);
        assertThat((String) row.get("entity_id")).hasSize(60);
        assertThat(TestCrypto.cipher().decrypt((String) row.get("detail"))).hasSize(1000).endsWith(AuditService.TRUNCATED_MARK);
    }

    // 처리자 이름은 암호문이라 DB 에서 글자로 찾지 못한다. 이름이 맞는 직원 ID 로 찾는 조건이 실제 DB 에서도 맞는지 본다.
    @Test
    void 사용자_이름_일부로_찾으면_그_직원이_처리한_기록만_나오고_상세의_글자로는_찾지_않는다() {
        // given: 홍길동(7)·김철수(8)이 처리한 기록. 홍길동 기록의 상세에는 "철수" 가 들어 있다
        when(EMPLOYEES.findAllTexts()).thenReturn(List.of(
                new EmployeeText(7L, "홍길동", "hong@company.com", null),
                new EmployeeText(8L, "김철수", "kim@company.com", null)));
        AuditService audit = context.getBean(AuditService.class);
        audit.record(7L, "홍길동", "SEARCH_TEST", "EMPLOYEE", "1", "김철수 정보 조회", true);
        audit.record(8L, "김철수", "SEARCH_TEST", "EMPLOYEE", "2", "조회", true);

        // when: "철수" 로 검색
        List<AuditLogResponse> found = audit.search("철수", PageRequest.of(0, 20)).getContent();

        // then: 김철수가 처리한 기록 하나만, 이름은 풀린 평문
        assertThat(found).extracting(AuditLogResponse::actorId, AuditLogResponse::actorName).containsExactly(tuple(8L, "김철수"));
    }

    /** 테스트 컨테이너 PostgreSQL 에 붙는 연결. */
    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    /** 앱 전체 대신 JPA·트랜잭션·이벤트 로그 저장소와 AuditService 만 준비하는 설정. */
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
            TestCrypto.useSpringBeans(emf);
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        AuditService auditService(AuditLogRepository repository) {
            return new AuditService(repository, EMPLOYEES);
        }
    }
}
