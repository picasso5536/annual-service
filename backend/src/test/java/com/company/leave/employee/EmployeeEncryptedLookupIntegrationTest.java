package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.FieldCipher;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManagerFactory;
import java.text.Collator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 이메일·이름·전화번호가 암호문인 직원 표에서 로그인 찾기와 사용자 검색이 실제 PostgreSQL 로도 맞는지 본다.
 * 지키는 규칙: 로그인 이메일은 지문(email_hash)으로 찾아 대소문자·앞뒤 공백을 가리지 않는다, 이메일을 바꾸면 저장할 때
 * 지문도 바뀐다(엔티티 리스너), 대소문자만 다른 같은 이메일은 DB 유일 제약이 막는다, 검색과 이름순 정렬은 자바에서 한다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md 추가 결정 2·3, docs/developer/topics/auth-security.md 5-1장.
 * Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("암호화된 직원 표의 로그인 찾기와 검색(실제 PostgreSQL)")
class EmployeeEncryptedLookupIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("encrypted_lookup");

    private static AnnotationConfigApplicationContext context;
    private static EmployeeRepository employees;
    private static TransactionTemplate tx;
    private static JdbcTemplate jdbc;

    /** 마이그레이션을 모두 올리고 직원 셋을 엔티티로 저장한다(변환기·지문 리스너를 지나게) */
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
        employees = context.getBean(EmployeeRepository.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        saveEmployee("Hong@Company.com", "홍길동", "010-1234-5678");
        saveEmployee("kim@company.com", "김철수", null);
        saveEmployee("lee@partner.co.kr", "이영희", null);
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 스프링 JPA 감사가 없는 작은 컨텍스트라 생성·수정 시각은 직접 넣는다
    private static Employee saveEmployee(String email, String name, String phone) {
        Employee employee = Employee.builder().email(email).passwordHash("h").name(name).phone(phone)
                .hireDate(LocalDate.of(2024, 1, 2)).build();
        ReflectionTestUtils.setField(employee, "createdAt", Instant.now());
        ReflectionTestUtils.setField(employee, "updatedAt", Instant.now());
        return tx.execute(status -> employees.save(employee));
    }

    // 로그인은 DB 에서 이메일을 글자로 비교할 수 없다(암호문은 매번 다르다). 지문이 틀리면 아무도 로그인하지 못한다.
    @Test
    @DisplayName("로그인 이메일은 대소문자와 앞뒤 공백을 달리 써도 찾고 DB에는 암호문만 있다")
    void findsLoginEmailIgnoringCaseAndSpacesAndStoresCiphertext() {
        // when: 저장할 때와 다른 대소문자, 앞뒤 공백
        Employee found = employees.findByEmail("  HONG@company.COM ").orElseThrow();

        // then: 그 직원이 나오고 이메일·이름·전화번호·입사일은 풀린 원래 값이다
        assertThat(found.getEmail()).isEqualTo("Hong@Company.com");
        assertThat(found.getName()).isEqualTo("홍길동");
        assertThat(found.getPhone()).isEqualTo("010-1234-5678");
        assertThat(found.getHireDate()).isEqualTo(LocalDate.of(2024, 1, 2));
        // then: DB 칸에는 평문이 없다(입사일 V35 포함)
        Map<String, Object> row = jdbc.queryForMap("SELECT email, name, phone, hire_date FROM employees WHERE id = ?",
                found.getId());
        assertThat(row.values()).allMatch(v -> FieldCipher.isEncrypted((String) v));
        assertThat(employees.findByEmail("nobody@company.com")).isEmpty();
    }

    // 지문은 엔티티 리스너가 저장 직전에 채운다. 바꾼 이메일의 지문이 안 바뀌면 새 이메일로 로그인할 수 없다.
    @Test
    @DisplayName("이메일을 바꾸면 지문도 바뀌어 새 이메일로만 찾는다")
    void changingEmailUpdatesHashAndFindsOnlyNewEmail() {
        // given: 이 테스트만 쓰는 직원
        Long id = saveEmployee("before@company.com", "박변경", null).getId();

        // when: 엔티티의 이메일만 바꾸고 커밋(변경 감지로 UPDATE)
        tx.executeWithoutResult(status -> employees.findById(id).orElseThrow().changeEmail("after@company.com"));

        // then: 새 이메일로 찾고 예전 이메일로는 못 찾는다
        assertThat(employees.findByEmail("AFTER@company.com")).map(Employee::getId).contains(id);
        assertThat(employees.findByEmail("before@company.com")).isEmpty();
    }

    // 예전에는 이메일 칸 자체에 유일 제약이 있었다. 암호문은 매번 달라 그 제약이 의미가 없어 지문 칸으로 옮겼다.
    @Test
    @DisplayName("대소문자만 다른 같은 이메일은 두 번 저장할 수 없다")
    void cannotSaveSameEmailDifferingOnlyInCase() {
        // when & then: kim@company.com 이 있는데 KIM@Company.com 저장
        assertThatThrownBy(() -> saveEmployee("KIM@Company.com", "김철수2", null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 사용자 관리 검색은 이름·이메일·전화번호 일부로 찾는다. DB 에서 못 하니 자바에서 고른 ID 로 다시 찾는 길을 본다.
    @Test
    @DisplayName("이름 일부나 이메일 일부로 찾는다")
    void searchesByPartialNameOrEmail() {
        // when & then: 이름 일부
        assertThat(search("길동", 0, 20).getContent()).extracting(Employee::getName).containsExactly("홍길동");
        // when & then: 이메일 일부(대소문자 무관)
        assertThat(search("PARTNER", 0, 20).getContent()).extracting(Employee::getName).containsExactly("이영희");
        // when & then: 전화번호 일부
        assertThat(search("1234-5678", 0, 20).getContent()).extracting(Employee::getName).containsExactly("홍길동");
    }

    // 이름순 정렬도 자바에서 한다. 페이지를 나눈 뒤 정렬하면 쪽마다 순서가 어긋나므로 전체를 정렬한 뒤 나누는지 본다.
    @Test
    @DisplayName("이름 가나다순으로 정렬한 뒤 페이지를 나눈다")
    void sortsByNameThenPaginates() {
        // given: 저장된 모든 직원 이름의 가나다순
        Collator korean = Collator.getInstance(Locale.KOREAN);
        List<String> sorted = employees.findAll().stream().map(Employee::getName)
                .sorted(Comparator.comparing(name -> name, korean)).toList();

        // when: 검색어 없이 두 명씩 첫 쪽·둘째 쪽
        Page<Employee> first = search(null, 0, 2);
        Page<Employee> second = search(null, 1, 2);

        // then: 전체 순서를 두 명씩 자른 것과 같고 전체 수도 맞다
        assertThat(first.getContent()).extracting(Employee::getName).containsExactlyElementsOf(sorted.subList(0, 2));
        assertThat(second.getContent()).extracting(Employee::getName)
                .containsExactlyElementsOf(sorted.subList(2, Math.min(4, sorted.size())));
        assertThat(first.getTotalElements()).isEqualTo(sorted.size());
    }

    // 회사 메일 도메인인지 보는 기능(domainForLog 등)이 이메일 끝을 비교한다. LIKE 대신 자바에서 비교한다.
    @Test
    @DisplayName("이메일 끝 도메인으로 있는지 본다")
    void checksExistenceByEmailDomain() {
        // when & then: 대소문자 무관하게 끝이 맞으면 있음
        assertThat(employees.existsByEmailEndingWithIgnoreCase("@PARTNER.co.kr")).isTrue();
        assertThat(employees.existsByEmailEndingWithIgnoreCase("@none.com")).isFalse();
    }

    private static Page<Employee> search(String keyword, int page, int size) {
        return tx.execute(status -> employees.search(new EmployeeSearchCondition(keyword, null, null), PageRequest.of(page, size)));
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    /** 직원 저장소(QueryDSL 조각 포함)와 테스트 키 부품만 올린다 */
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = EmployeeRepository.class)
    @Import(TestCrypto.Beans.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return EmployeeEncryptedLookupIntegrationTest.dataSource();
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
