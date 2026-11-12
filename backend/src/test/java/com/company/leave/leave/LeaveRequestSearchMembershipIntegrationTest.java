package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.repository.LeaveRequestRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 결재함 "휴가 목록"(LeaveRequestSearch)의 팀장 범위·부서 필터·검색어 부서 조건이 동시 소속(맡은 부서의 팀장 줄)까지
 * 보는지 실제 PostgreSQL 에서 확인한다. 결재 범위(LeadScope.covers)와 같은 기준이어야, 결재 대기에 보이는 휴가가
 * 휴가 목록에서도 보인다. 범위 밖 사람이 새로 끼어들지 않는지도 함께 본다.
 *
 * <p>근거: Fable 점검 2026-11-12 L7(예전에는 주 소속 부서만 봐서 2-1팀·5팀을 맡은 김팀장의 휴가가 2팀장의 결재 대기에는
 * 보이는데 휴가 목록에는 안 보였다), docs/decisions/2026-10-23-department-role-mapping.md(팀장은 맡은 모든 부서에 소속).
 * Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 목록 검색의 동시 소속(실제 PostgreSQL)")
class LeaveRequestSearchMembershipIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("leave_search_membership");

    private static AnnotationConfigApplicationContext context;
    private static LeaveRequestRepository requests;
    private static TransactionTemplate tx;
    private static JdbcTemplate jdbc;

    private static long team2;
    private static long team21;
    private static long team5;
    private static long team3;
    /** 2팀장(주 소속 2팀) */
    private static long lead2Leave;
    /** 김팀장: 2-1팀과 5팀을 맡고 주 소속은 5팀 */
    private static long kimLeave;
    /** 2-1팀 사원 */
    private static long member21Leave;
    /** 5팀 사원(김팀장 팀원이지만 2팀 범위 밖) */
    private static long member5Leave;
    /** 3팀 사원(어느 범위에도 안 드는 사람) */
    private static long outsiderLeave;

    // 한 번만: 마이그레이션, 부서 전체 › 2팀 › 2-1팀, 전체 › 5팀, 전체 › 3팀, 사람마다 휴가 한 건
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        long top = jdbc.queryForObject("SELECT id FROM departments WHERE parent_id IS NULL", Long.class);
        team2 = insertDepartment("2팀", top);
        team21 = insertDepartment("2-1팀", team2);
        team5 = insertDepartment("5팀", top);
        team3 = insertDepartment("3팀", top);

        long lead2 = insertEmployee("lead2@company.com", "이팀장", team2);
        long kim = insertEmployee("kim@company.com", "김팀장", team5);
        long member21 = insertEmployee("m21@company.com", "박사원", team21);
        long member5 = insertEmployee("m5@company.com", "최사원", team5);
        long outsider = insertEmployee("m3@company.com", "정사원", team3);
        insertLead(lead2, team2);
        insertLead(kim, team21);
        insertLead(kim, team5);

        long typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('ANNUAL_IT', '연차', 1, true, 'DEDUCT') RETURNING id", Long.class);
        lead2Leave = insertLeave(lead2, typeId);
        kimLeave = insertLeave(kim, typeId);
        member21Leave = insertLeave(member21, typeId);
        member5Leave = insertLeave(member5, typeId);
        outsiderLeave = insertLeave(outsider, typeId);

        context = new AnnotationConfigApplicationContext(Config.class);
        requests = context.getBean(LeaveRequestRepository.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    private static long insertDepartment(String name, long parentId) {
        return jdbc.queryForObject("INSERT INTO departments (name, parent_id) VALUES (?, ?) RETURNING id", Long.class,
                name, parentId);
    }

    // 직원 추가. 이메일·이름·입사일은 암호문, email_hash 는 지문으로 넣는다(V34·V35)
    private static long insertEmployee(String email, String name, long departmentId) {
        Map<String, String> sealed = TestCrypto.employee(email, name);
        return jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date, "
                        + "department_id) VALUES (?, ?, 'h', ?, ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2020-01-01"),
                departmentId);
    }

    private static void insertLead(long employeeId, long departmentId) {
        jdbc.update("INSERT INTO role_assignments (employee_id, department_id, role) VALUES (?, ?, 'TEAM_LEAD')",
                employeeId, departmentId);
    }

    private static long insertLeave(long employeeId, long typeId) {
        return jdbc.queryForObject("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, "
                        + "applied_year, status, deducted_days) VALUES (?, ?, DATE '2026-12-01', DATE '2026-12-01', 1, "
                        + "2026, 'PENDING', 1) RETURNING id", Long.class, employeeId, typeId);
    }

    /** 서비스와 같은 정렬·페이지로 찾은 휴가 ID(페이지를 나누니 건수 쿼리도 같은 조건으로 돈다) */
    private static List<Long> search(String keyword, Collection<Long> scope, Collection<Long> departmentIds,
                                     List<DepartmentNode> departments) {
        return tx.execute(status -> requests.findAll(
                        LeaveRequestSearch.of(keyword, null, null, null, scope, Set.of(), departmentIds, departments,
                                List.of()),
                        PageRequest.of(0, 20, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))))
                .map(LeaveRequest::getId).getContent());
    }

    // L7 의 바로 그 사례: 2팀장 범위(2팀·2-1팀)에 김팀장이 2-1팀 팀장으로 들어오는데 휴가 목록에서만 빠졌다
    @Test
    @DisplayName("팀장 범위에는 맡은 하위 팀의 팀장(주 소속은 다른 팀)의 휴가도 나오고 범위 밖 사람은 안 나온다")
    void leadScopeIncludesLeadOfSubTeamWithOtherPrimaryDepartment() {
        // given: 2팀장이 볼 수 있는 부서 = 2팀과 하위 2-1팀
        Set<Long> scope = Set.of(team2, team21);

        // when: 조건 없이 휴가 목록
        List<Long> found = search(null, scope, null, List.of());

        // then: 2팀장·김팀장(2-1팀 동시 소속)·2-1팀 사원은 나오고, 5팀 사원·3팀 사원은 안 나온다
        assertThat(found).containsExactlyInAnyOrder(lead2Leave, kimLeave, member21Leave);
    }

    // 부서 트리에서 체크한 부서도 같은 소속 기준이어야 한다. 체크한 그대로라 상위 부서 팀장은 끼지 않는다
    @Test
    @DisplayName("부서 필터는 그 부서를 맡은 팀장도 소속으로 보고 다른 부서 사람은 넣지 않는다")
    void departmentFilterCountsLeadOfThatDepartment() {
        // when: 범위 없이(인사관리자) 2-1팀만 체크
        List<Long> team21Only = search(null, null, List.of(team21), List.of());
        // when: 5팀만 체크
        List<Long> team5Only = search(null, null, List.of(team5), List.of());

        // then: 2-1팀 = 김팀장(동시 소속)과 2-1팀 사원. 상위 2팀장·5팀 사원·3팀 사원은 아님
        assertThat(team21Only).containsExactlyInAnyOrder(kimLeave, member21Leave);
        // then: 5팀 = 김팀장(주 소속)과 5팀 사원
        assertThat(team5Only).containsExactlyInAnyOrder(kimLeave, member5Leave);
    }

    // 검색어 "2-1팀"은 부서 이름으로 맞는 부서(와 하위)의 소속을 찾는다. 이 길도 주 소속만 보던 같은 문제였다
    @Test
    @DisplayName("검색어의 부서 조건도 그 부서를 맡은 팀장을 찾는다")
    void keywordDepartmentMatchesLeadOfThatDepartment() {
        // given: 검색어의 부서 조건에 쓰는 부서 트리
        List<DepartmentNode> tree = List.of(
                new DepartmentNode(team2, null, "2팀"), new DepartmentNode(team21, team2, "2-1팀"),
                new DepartmentNode(team5, null, "5팀"), new DepartmentNode(team3, null, "3팀"));

        // when: 범위 없이 "2-1팀" 으로 검색
        List<Long> found = search("2-1팀", null, null, tree);

        // then: 김팀장과 2-1팀 사원만
        assertThat(found).containsExactlyInAnyOrder(kimLeave, member21Leave);
        assertThat(found).doesNotContain(outsiderLeave, member5Leave, lead2Leave);
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    /** 휴가 신청 저장소와 테스트 키 부품만 올린다 */
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = LeaveRequestRepository.class)
    @org.springframework.context.annotation.Import(TestCrypto.Beans.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return LeaveRequestSearchMembershipIntegrationTest.dataSource();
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
    }
}
