package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.FieldCipher;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 마이그레이션 V1 이 넣은 처음 관리 계정이 V36 까지 올린 뒤에도 올바른 모양인지 실제 PostgreSQL 로 본다(2026-11-12 선임 지시).
 * <p>V1 의 평문 줄은 같은 Flyway 실행에서 V11(권한 칸) → V20(최상위 부서의 권한 줄) → V34(이름·아이디 암호화, email_hash)
 * → V35(입사일 암호화) → V36(권한 표 이름 role_assignments) 을 지난다. 하나라도 어긋나면 새로 설치한 서버에서 아무도 로그인하지 못한다.
 * <p>근거: docs/decisions/2026-11-12-initial-admin-account.md, backend/src/main/resources/db/migration/README.md.
 * Docker 가 없으면 건너뛴다(이 저장소에서는 병합 전에만 돌린다).
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("처음 관리 계정 마이그레이션(V1 → V36)")
class InitialAdminAccountMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("initial_admin");

    private static AnnotationConfigApplicationContext context;
    private static EmployeeRepository employees;
    private static TransactionTemplate tx;
    private static JdbcTemplate jdbc;

    /** 빈 DB 에 마이그레이션을 모두 올린다(새 서버 설치와 같다). 다른 데이터는 넣지 않는다 */
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
        employees = context.getBean(EmployeeRepository.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 평문으로 넣은 줄이 V34·V35 에서 암호화되지 않으면 앱이 읽을 때 풀기 오류가 나고, email_hash 가 틀리면 로그인이 안 된다.
    @Test
    @DisplayName("V36 끝에서 관리 계정의 이름·아이디·입사일은 암호문이고 email_hash 는 admin 의 지문이다")
    void adminRowIsEncryptedWithAdminEmailHashAfterAllMigrations() {
        // when: 새로 올린 DB 의 직원 표
        Map<String, Object> row = jdbc.queryForMap("SELECT email, name, hire_date, email_hash, system_account, "
                + "password_change_required, status FROM employees");

        // then: 한 줄뿐이고 개인정보 칸은 모두 암호문, 풀면 V1 의 값이다
        assertThat(jdbc.queryForObject("SELECT count(*) FROM employees", Integer.class)).isEqualTo(1);
        assertThat(FieldCipher.isEncrypted((String) row.get("email"))).isTrue();
        assertThat(FieldCipher.isEncrypted((String) row.get("name"))).isTrue();
        assertThat(FieldCipher.isEncrypted((String) row.get("hire_date"))).isTrue();
        assertThat(TestCrypto.cipher().decrypt((String) row.get("email"))).isEqualTo("admin");
        assertThat(TestCrypto.cipher().decrypt((String) row.get("name"))).isEqualTo("시스템관리자");
        // then: 입사일은 설치한 날(DB 의 오늘)
        assertThat(TestCrypto.cipher().decrypt((String) row.get("hire_date")))
                .isEqualTo(jdbc.queryForObject("SELECT to_char(CURRENT_DATE, 'YYYY-MM-DD')", String.class));
        // then: 지문은 admin 의 지문, 시스템 계정, 비밀번호 변경 요구, 재직
        assertThat(row.get("email_hash")).isEqualTo(TestCrypto.blindIndex().email("admin"));
        assertThat(row.get("system_account")).isEqualTo(true);
        assertThat(row.get("password_change_required")).isEqualTo(true);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
    }

    // V20 이 시스템 관리자 줄을 최상위 부서에 붙인다. 최상위가 "전체" 하나가 아니면 V20 이 "본사"를 더 만들거나 줄을 엉뚱한 부서에 붙인다.
    @Test
    @DisplayName("부서는 최상위 전체 하나이고 관리 계정은 그 부서 소속에 SYSTEM_ADMIN 줄을 가진다")
    void onlyTopDepartmentExistsAndAdminHasSystemAdminRowThere() {
        // when: 부서와 권한 줄
        Map<String, Object> department = jdbc.queryForMap("SELECT id, name, parent_id FROM departments");
        Long adminId = jdbc.queryForObject("SELECT id FROM employees", Long.class);

        // then: 부서는 "전체" 하나(상위 없음), 관리 계정의 소속도 그 부서
        assertThat(jdbc.queryForObject("SELECT count(*) FROM departments", Integer.class)).isEqualTo(1);
        assertThat(department.get("name")).isEqualTo("전체");
        assertThat(department.get("parent_id")).isNull();
        assertThat(jdbc.queryForObject("SELECT department_id FROM employees", Long.class)).isEqualTo(department.get("id"));
        // then: 권한 줄은 (관리 계정, 전체, SYSTEM_ADMIN) 하나, 예전 표·칸은 없다
        assertThat(jdbc.queryForList("SELECT employee_id || '-' || department_id || '-' || role FROM role_assignments",
                String.class)).containsExactly(adminId + "-" + department.get("id") + "-SYSTEM_ADMIN");
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.employee_roles') IS NULL", Boolean.class)).isTrue();
    }

    // 로그인은 아이디를 email_hash 로 찾는다(EmployeeRepositoryImpl.findByEmail). 처음 로그인이 안 되면 설치가 끝나지 않는다.
    @Test
    @DisplayName("admin 아이디로 찾으면 관리 계정이 나오고 비밀번호 admin1234! 가 맞으며 첫 로그인 변경 상태다")
    void findByEmailFindsAdminWithDefaultPasswordAndInitialState() {
        // when: 로그인처럼 아이디로 찾는다(대소문자를 달리 써도)
        Employee admin = tx.execute(status -> employees.findByEmail("admin").orElseThrow());
        Employee upper = tx.execute(status -> employees.findByEmail(" ADMIN ").orElseThrow());

        // then: 같은 계정이고 엔티티로 읽은 값이 맞다(권한·시스템 계정·첫 로그인 변경 상태)
        assertThat(upper.getId()).isEqualTo(admin.getId());
        assertThat(admin.getName()).isEqualTo("시스템관리자");
        assertThat(admin.isSystemAccount()).isTrue();
        assertThat(admin.getRole()).isEqualTo(Role.SYSTEM_ADMIN);
        assertThat(admin.isPasswordChangeRequired()).isTrue();
        assertThat(admin.isLoginIdChangeRequired()).isTrue();
        assertThat(new BCryptPasswordEncoder().matches("admin1234!", admin.getPasswordHash())).isTrue();
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    /** 직원 저장소(QueryDSL 조각 포함)와 테스트 키 부품만 올린다(EmployeeEncryptedLookupIntegrationTest 와 같은 구성) */
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = EmployeeRepository.class)
    @Import(TestCrypto.Beans.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return InitialAdminAccountMigrationTest.dataSource();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
            emf.setDataSource(dataSource);
            emf.setPackagesToScan("com.company.leave");
            emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            TestCrypto.useSpringBeans(emf);
            return emf;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        /** EmployeeRepository 의 QueryDSL 조각(EmployeeRepositoryImpl)이 쓴다 */
        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManagerFactory emf) {
            return new JPAQueryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf));
        }
    }
}
