package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.employee.domain.Employee;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Role;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import javax.sql.DataSource;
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
 * "내 연차 자동 승인"(본인 설정)을 없애며(2026-10-20) 엔티티에서 self_auto_approve_requests·self_auto_approve_cancellations 를
 * 뺐지만 V17 로 이미 만든 DB 열은 남겨 두었다. 실제 PostgreSQL 에 마이그레이션을 올린 뒤 ddl-auto: validate 로 전체 엔티티를
 * 검사해도 서버가 뜨는지(남는 열은 허용), 새 직원 행을 넣으면 두 열이 DB 기본값(FALSE)으로 채워지는지 확인한다.
 * <p>근거: docs/decisions/2026-10-20-auto-approval-and-mail-cc.md, 본인 결재는 설정과 상관없이 늘 자동
 * (docs/policy/policy-overview.md 6장 "자동 승인"). Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("직원 테이블에 남겨 둔 내 연차 자동 승인 열(실제 PostgreSQL)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeSchemaIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    private static LocalContainerEntityManagerFactoryBean factory;
    private static EntityManagerFactory emf;
    private static JdbcTemplate jdbc;

    /** 빈 PostgreSQL 에 모든 마이그레이션을 올리고, 운영과 같은 validate 설정으로 엔티티 매니저를 만든다(맞지 않으면 여기서 실패). */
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

    // ddl-auto: validate 는 운영에서도 켜져 있다. 엔티티와 DB 가 어긋나면 서버가 아예 뜨지 않으므로 실제 DB 로 확인한다.
    @Test
    void 엔티티에_없는_내_연차_자동_승인_열이_남아_있어도_스키마_검사를_통과한다() {
        // when & then: 엔티티 매니저가 열려 있고, 두 열은 DB 에 그대로 남아 있다
        // setUp 에서 validate 로 만들었다: 맞지 않으면 여기까지 오지 못한다
        assertThat(emf.isOpen()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_name = 'employees'
                   AND column_name IN ('self_auto_approve_requests', 'self_auto_approve_cancellations')
                """, Integer.class)).isEqualTo(2);
    }

    // 엔티티가 열을 모르니 INSERT 에 값이 빠진다. NOT NULL 열에 기본값이 없으면 직원 등록이 실패하므로 기본값을 확인한다.
    @Test
    void 새_직원_행을_넣으면_남겨_둔_열은_꺼짐으로_채워진다() {
        EntityManager em = emf.createEntityManager();
        try {
            // given: 새 인사관리자 직원(권한 줄은 최상위 부서)
            // when: 엔티티로 저장
            em.getTransaction().begin();
            Department root = new Department("본사", null, 0);
            ReflectionTestUtils.setField(root, "createdAt", Instant.now());
            ReflectionTestUtils.setField(root, "updatedAt", Instant.now());
            em.persist(root);
            Employee employee = Employee.builder().email("new@company.com").passwordHash("h").name("새 직원")
                    .hireDate(LocalDate.of(2026, 10, 1)).department(root).role(Role.HR_ADMIN).build();
            // 스프링 JPA 감사(AuditingEntityListener)가 없는 맨 Hibernate 라 생성·수정 시각을 직접 넣는다
            ReflectionTestUtils.setField(employee, "createdAt", Instant.now());
            ReflectionTestUtils.setField(employee, "updatedAt", Instant.now());
            em.persist(employee);
            em.getTransaction().commit();

            // then: 남겨 둔 두 열이 FALSE 로 들어가 있다
            Map<String, Object> row = jdbc.queryForMap("SELECT self_auto_approve_requests, self_auto_approve_cancellations "
                    + "FROM employees WHERE id = ?", employee.getId());
            assertThat(row.get("self_auto_approve_requests")).isEqualTo(false);
            assertThat(row.get("self_auto_approve_cancellations")).isEqualTo(false);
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
