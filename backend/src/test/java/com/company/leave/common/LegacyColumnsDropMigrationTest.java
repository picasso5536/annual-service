package com.company.leave.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.policy.domain.LeavePolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.hibernate.SpringImplicitNamingStrategy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V37: 쓰지 않는 옛 칸 9개 지우기(2026-11-16 사용자 결정). 예전에는 엔티티에서만 빼고 칸은 DB 에 남겨 두었고
 * {@code EmployeeSchemaIntegrationTest}·{@code LeavePolicySchemaIntegrationTest} 가 "남은 칸이 있어도 validate 통과"를 지켰다.
 * 이제 칸을 지우므로 그 두 테스트 대신 이 테스트가 다음을 확인한다.
 * <ul>
 *   <li>V36 까지 쓰던 DB(옛 칸에 값이 든 행)를 V37 로 올리면 9개 칸이 없어지고 행과 나머지 값은 그대로다</li>
 *   <li>leave_requests.forfeited_days 는 남는다(예전 병가 소멸분을 취소 때 되돌리는 데 쓴다)</li>
 *   <li>운영과 같은 ddl-auto: validate 로 전체 엔티티를 검사해도 통과하고, 새 정책 행을 저장할 수 있다</li>
 * </ul>
 * 실제 PostgreSQL(Testcontainers)이 필요해 Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("쓰지 않는 옛 칸 지우기(V37)")
class LegacyColumnsDropMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("legacy_columns_drop");

    private static LocalContainerEntityManagerFactoryBean factory;
    private static EntityManagerFactory emf;
    private static JdbcTemplate jdbc;
    private static long requestId;

    // 공통 준비: V36 까지 올린 DB 에 옛 칸 값이 든 직원·휴가 종류·휴가·정책 행을 넣고, 남은 마이그레이션(V37~)을 적용한 뒤
    // 운영과 같은 validate 설정으로 엔티티 팩토리를 만든다(맞지 않으면 여기서 실패)
    @BeforeAll
    static void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        TestCrypto.flyway(ds).target("36").load().migrate();

        Map<String, String> sealed = TestCrypto.employee("old@company.com", "옛 직원");
        long employeeId = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date, "
                        + "self_auto_approve_requests, self_auto_approve_cancellations) VALUES (?, ?, 'x', ?, ?, TRUE, TRUE) "
                        + "RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2024-01-02"));
        long typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, annual_deduction_mode, deduct_from_annual, "
                + "requires_annual_exhausted) VALUES ('SICK', '병가', 'EXHAUST_FIRST', FALSE, TRUE) RETURNING id", Long.class);
        requestId = jdbc.queryForObject("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, "
                + "applied_year, status, forfeited_days, lead_approver_id, lead_approved_at) VALUES (?, ?, DATE '2026-03-02', "
                + "DATE '2026-03-02', 1, 2026, 'APPROVED', 0.5, ?, now()) RETURNING id", Long.class, employeeId, typeId, employeeId);
        jdbc.update("INSERT INTO leave_policy (active, carry_over_enabled, max_carry_over_days, lead_approval_required) "
                + "VALUES (FALSE, TRUE, 3, TRUE)");

        TestCrypto.flyway(ds).load().migrate();
        factory = entityManagerFactory(ds);
        emf = factory.getObject();
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) {
            factory.destroy();
        }
    }

    // 지운다고 정한 9개 칸이 실제로 없어져야 한다. 하나라도 남으면 다음에 "남은 칸" 정리를 또 해야 한다.
    @Test
    @DisplayName("옛 칸 9개가 모두 없어진다")
    void dropsAllNineLegacyColumns() {
        // when & then: information_schema 에 9개 칸이 하나도 없다
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_schema = 'public' AND (
                       (table_name = 'employees' AND column_name IN ('self_auto_approve_requests', 'self_auto_approve_cancellations'))
                    OR (table_name = 'leave_policy' AND column_name IN ('lead_approval_required', 'carry_over_enabled', 'max_carry_over_days'))
                    OR (table_name = 'leave_requests' AND column_name IN ('lead_approver_id', 'lead_approved_at'))
                    OR (table_name = 'leave_types' AND column_name IN ('deduct_from_annual', 'requires_annual_exhausted')))
                """, Integer.class)).isZero();
    }

    // forfeited_days 는 이름이 비슷한 옛 칸과 같이 지우기 쉽지만, 예전 병가 기록을 취소할 때 되돌리는 데 아직 쓴다.
    @Test
    @DisplayName("행과 남는 칸의 값은 그대로이고 소멸 일수 칸은 남는다")
    void keepsRowsAndForfeitedDays() {
        // when & then: 옛 칸을 쓰던 휴가 행이 그대로 있고 소멸 일수 0.5, 병가 종류의 차감 방식도 그대로다
        assertThat(new BigDecimal(jdbc.queryForObject("SELECT forfeited_days FROM leave_requests WHERE id = ?",
                String.class, requestId))).isEqualByComparingTo("0.5");
        assertThat(jdbc.queryForObject("SELECT annual_deduction_mode FROM leave_types WHERE code = 'SICK'", String.class))
                .isEqualTo("EXHAUST_FIRST");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM employees WHERE system_account = FALSE", Integer.class))
                .isEqualTo(1);
    }

    // ddl-auto: validate 는 운영에서도 켜져 있다. 엔티티에 지운 칸이 남아 있으면 서버가 아예 뜨지 않는다.
    @Test
    @DisplayName("전체 엔티티가 스키마 검사를 통과하고 새 정책 행을 저장할 수 있다")
    void schemaValidationPassesAndNewPolicyRowSaves() {
        // given: setUp 에서 validate 로 팩토리를 만들었다(맞지 않으면 여기까지 오지 못한다)
        EntityManager em = emf.createEntityManager();
        try {
            // when: 기본 정책 한 행을 엔티티로 저장
            em.getTransaction().begin();
            LeavePolicy policy = LeavePolicy.createDefault();
            // 스프링 JPA 감사(AuditingEntityListener)가 없는 맨 Hibernate 라 생성·수정 시각을 직접 넣는다
            ReflectionTestUtils.setField(policy, "createdAt", Instant.now());
            ReflectionTestUtils.setField(policy, "updatedAt", Instant.now());
            ReflectionTestUtils.setField(policy, "active", false);
            em.persist(policy);
            em.getTransaction().commit();

            // then: 팩토리가 열려 있고 정책 행이 저장됐다
            assertThat(emf.isOpen()).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM leave_policy WHERE id = ?", Integer.class,
                    policy.getId())).isEqualTo(1);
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
