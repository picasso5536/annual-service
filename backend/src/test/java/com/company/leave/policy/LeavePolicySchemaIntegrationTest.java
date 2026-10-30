package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.policy.domain.LeavePolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.hibernate.SpringImplicitNamingStrategy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 남은 연차 이월을 없애며(2026-10-20, 보안 점검 L4) 엔티티에서 carry_over_enabled·max_carry_over_days 를 뺐지만
 * DB 열은 남겨 두었다. 실제 PostgreSQL 에 마이그레이션을 올린 뒤 ddl-auto: validate 로 전체 엔티티를 검사해도
 * 서버가 뜨는지(남는 열은 허용), 새 정책 행을 넣으면 두 열이 DB 기본값으로 채워지는지 확인한다.
 *
 * <p>결정 기록: docs/decisions/2026-10-20-no-carryover.md. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("연차 정책 테이블에 남겨 둔 이월 열(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeavePolicySchemaIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static LocalContainerEntityManagerFactoryBean factory;
    private static EntityManagerFactory emf;
    private static JdbcTemplate jdbc;

    // 공통 준비: 빈 PostgreSQL 16 에 모든 Flyway 마이그레이션을 올리고, 운영과 같은 validate 설정으로 엔티티 팩토리를 만든다.
    @BeforeAll
    static void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        factory = entityManagerFactory(ds);
        emf = factory.getObject();
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) {
            factory.destroy();
        }
    }

    // 열을 남긴 채 엔티티 필드만 지우면 운영 기동(ddl-auto: validate)이 깨질 수 있어, 실제 DB 로 확인한다.
    @Test
    void 엔티티에_없는_이월_열이_남아_있어도_스키마_검사를_통과한다() {
        // given: setUp 에서 마이그레이션 + validate 로 팩토리 생성
        // setUp 에서 validate 로 만들었다: 맞지 않으면 여기까지 오지 못한다
        // then: 팩토리가 열려 있고, 이월 두 열은 DB 에 그대로 남아 있음
        assertThat(emf.isOpen()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_name = 'leave_policy' AND column_name IN ('carry_over_enabled', 'max_carry_over_days')
                """, Integer.class)).isEqualTo(2);
    }

    // 엔티티가 두 열을 모르므로 INSERT 에 빠진다. NOT NULL 열이라 DB 기본값(FALSE·0)이 없으면 저장이 실패한다.
    @Test
    void 새_정책_행을_넣으면_이월_열은_꺼짐과_0으로_채워진다() {
        EntityManager em = emf.createEntityManager();
        try {
            // given & when: 기본 정책 한 행을 엔티티로 저장
            em.getTransaction().begin();
            LeavePolicy policy = LeavePolicy.createDefault();
            // 스프링 JPA 감사(AuditingEntityListener)가 없는 맨 Hibernate 라 생성·수정 시각을 직접 넣는다
            ReflectionTestUtils.setField(policy, "createdAt", Instant.now());
            ReflectionTestUtils.setField(policy, "updatedAt", Instant.now());
            em.persist(policy);
            em.getTransaction().commit();

            // then: 이월 스위치는 꺼짐, 이월 한도는 0 (이월 기능은 없으므로 읽히지도 않음)
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT carry_over_enabled, max_carry_over_days FROM leave_policy WHERE id = ?", policy.getId());
            assertThat(row.get("carry_over_enabled")).isEqualTo(false);
            assertThat(new BigDecimal(row.get("max_carry_over_days").toString())).isZero();
        } finally {
            em.close();
        }
    }

    /** 운영 설정(application.yml)과 같은 validate·이름 규칙으로 com.company.leave 아래 모든 엔티티를 검사한다. */
    private static LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
        LocalContainerEntityManagerFactoryBean bean = new LocalContainerEntityManagerFactoryBean();
        bean.setDataSource(ds);
        bean.setPackagesToScan("com.company.leave");
        bean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        bean.setJpaPropertyMap(Map.of(
                "hibernate.hbm2ddl.auto", "validate",
                "hibernate.physical_naming_strategy", CamelCaseToUnderscoresNamingStrategy.class.getName(),
                "hibernate.implicit_naming_strategy", SpringImplicitNamingStrategy.class.getName(),
                "hibernate.jdbc.time_zone", "Asia/Seoul",
                AvailableSettings.BEAN_CONTAINER, TestCrypto.beanContainer()));
        bean.afterPropertiesSet();
        return bean;
    }
}
