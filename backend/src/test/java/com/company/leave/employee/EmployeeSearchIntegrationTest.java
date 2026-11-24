package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.employee.repository.EmployeeText;
import com.company.leave.position.Position;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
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
 * 사용자 관리 검색({@code EmployeeRepository.search})의 조건이 실제 PostgreSQL 에서 맞는 사람만 고르는지 본다.
 * 쿼리 생성 라이브러리 제거 전 동작 고정(2026-11-12): 그 라이브러리로 만든 예전 구현에서 먼저 통과시킨 테스트라,
 * 이를 바꾼 JPA(JPQL·Criteria API) 구현도 같은 결과를 내야 한다.
 * <ul>
 *   <li>권한 범위(allowedDepartmentIds): 주 소속 부서가 범위에 있거나, 범위 안 부서의 팀장 줄이 있는 사람(동시 소속)만.
 *       빈 집합이면 아무도 없다. 범위 밖 사람은 검색어로도 나오지 않는다(팀장이 다른 부서 사람을 보면 안 된다)</li>
 *   <li>범위에서 뺄 사람(excludedEmployeeIds): 그 팀장보다 위에 있는 사람(점검 2026-10-28 M2, LeadScope)</li>
 *   <li>부서 필터(departmentIds): 범위와 같은 소속 기준, 체크한 부서 그대로(하위 부서를 펼치지 않음)</li>
 *   <li>상태 필터, 검색어(직급 이름, 부서 이름은 그 부서와 하위 부서 전부, 권한 한글 이름·코드, "사원"=권한 줄 없는 사람,
 *       상태 한글 이름, 여러 단어는 모두 맞아야 함)</li>
 *   <li>암호문 칸 조회: 대소문자 무관 이메일 찾기, 모든 직원의 이름·이메일·전화번호 읽기</li>
 * </ul>
 * 근거: docs/decisions/2026-10-23-department-role-mapping.md(팀장 동시 소속), docs/decisions/2026-10-29-personal-data-encryption.md
 * (이름·이메일·전화번호는 자바에서 맞춰 봄), {@code EmployeeSearchCondition}·{@code SearchKeywords} 주석.
 * 이름순 정렬과 이름·이메일·전화번호 일부 검색은 {@link EmployeeEncryptedLookupIntegrationTest} 가 본다. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("사용자 관리 검색 조건(실제 PostgreSQL)")
class EmployeeSearchIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("employee_search");

    /** V1 이 넣는 관리 전용 계정의 이름(최상위 부서 소속, 시스템 관리자 줄) */
    private static final String ADMIN = "시스템관리자";

    private static AnnotationConfigApplicationContext context;
    private static EmployeeRepository employees;
    private static TransactionTemplate tx;
    private static JdbcTemplate jdbc;
    private static EntityManager em;

    private static Long devHq;
    private static Long dev1;
    private static Long dev2;
    private static Long sales;
    private static Long kang;
    private static Long seoyeon;

    /**
     * 부서 트리와 직원을 만든다. 테스트는 읽기만 하므로 한 번만 만든다.
     * <pre>
     * 전체(최상위)            오세영(인사관리자), 시스템관리자(V1)
     * ├─ 개발본부             강도윤(개발본부 팀장)
     * │  ├─ 개발1팀           정민수(개발1팀 팀장), 이서연(대리)
     * │  └─ 개발2팀           최지훈(과장, 퇴사), 팀장은 박현우(주 소속은 영업팀)
     * └─ 영업팀               박현우(개발2팀 팀장), 한지민
     * 부서 없음               윤하늘
     * </pre>
     */
    @BeforeAll
    static void setUp() {
        DataSource ds = dataSource();
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        context = new AnnotationConfigApplicationContext(Config.class);
        employees = context.getBean(EmployeeRepository.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        em = SharedEntityManagerCreator.createSharedEntityManager(context.getBean(EntityManagerFactory.class));

        Long root = jdbc.queryForObject("SELECT id FROM departments WHERE parent_id IS NULL", Long.class);
        devHq = department("개발본부", root);
        dev1 = department("개발1팀", devHq);
        dev2 = department("개발2팀", devHq);
        sales = department("영업팀", root);
        Long assistant = position("대리");
        Long manager = position("과장");

        Long oh = saveEmployee("seyoung@company.com", "오세영", null, root, null, EmployeeStatus.ACTIVE);
        kang = saveEmployee("doyoon@company.com", "강도윤", null, devHq, null, EmployeeStatus.ACTIVE);
        Long jung = saveEmployee("minsu@company.com", "정민수", null, dev1, null, EmployeeStatus.ACTIVE);
        seoyeon = saveEmployee("Seoyeon@Company.com", "이서연", "010-2222-3333", dev1, assistant, EmployeeStatus.ACTIVE);
        saveEmployee("jihoon@company.com", "최지훈", null, dev2, manager, EmployeeStatus.RESIGNED);
        Long park = saveEmployee("hyunwoo@company.com", "박현우", null, sales, null, EmployeeStatus.ACTIVE);
        saveEmployee("jimin@company.com", "한지민", null, sales, null, EmployeeStatus.ACTIVE);
        saveEmployee("haneul@company.com", "윤하늘", null, null, null, EmployeeStatus.ACTIVE);

        role(oh, root, "HR_ADMIN");
        role(kang, devHq, "TEAM_LEAD");
        role(jung, dev1, "TEAM_LEAD");
        role(park, dev2, "TEAM_LEAD");
    }

    @AfterAll
    static void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    // 팀장은 맡은 부서 사람만 봐야 한다. 주 소속이 다른 부서인 팀장(동시 소속)을 빠뜨리거나 범위 밖 사람이 섞이면 안 된다.
    @Test
    @DisplayName("권한 범위는 주 소속이 범위 안인 사람과 범위 안 부서의 팀장만 보여 주고 나머지는 숨긴다")
    void scopeShowsPrimaryMembersAndConcurrentLeadsOnly() {
        // given: 개발1팀·개발2팀만 볼 수 있는 범위
        EmployeeSearchCondition condition = scoped(null, null, null, Set.of(dev1, dev2), null);

        // when: 검색어 없이 검색
        List<String> names = names(condition);

        // then: 두 팀 소속과, 영업팀 소속이지만 개발2팀 팀장인 박현우만 나온다
        assertThat(names).containsExactlyInAnyOrder("정민수", "이서연", "최지훈", "박현우");
        // then: 위 부서 팀장·다른 부서·최상위 부서·부서 없는 사람은 숨는다
        assertThat(names).doesNotContain("강도윤", "한지민", "오세영", ADMIN, "윤하늘");
    }

    // 범위가 비었다는 것은 "볼 사람이 없다"는 뜻이다. 조건 없음(null)으로 다루면 회사 전체가 보인다.
    @Test
    @DisplayName("권한 범위가 빈 집합이면 아무도 나오지 않는다")
    void emptyScopeShowsNobody() {
        // given: 맡은 부서가 없는 범위
        EmployeeSearchCondition condition = scoped(null, null, null, Set.of(), null);

        // when: 검색
        Page<Employee> page = search(condition, 0, 20);

        // then: 결과도 전체 수도 0
        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isZero();
    }

    // 손자 팀을 맡은 상위 팀장이 그 팀 소속으로 범위에 들어오는 경우를 빼는 조건(점검 2026-10-28 M2).
    @Test
    @DisplayName("범위에서 뺄 사람은 범위 안 부서 소속이어도 나오지 않는다")
    void excludedEmployeesAreHiddenInsideScope() {
        // given: 개발본부와 하위 두 팀 범위, 개발본부 팀장 강도윤은 뺀다
        EmployeeSearchCondition condition = scoped(null, null, null, Set.of(devHq, dev1, dev2), Set.of(kang));

        // when: 검색
        List<String> names = names(condition);

        // then: 강도윤만 빠진다
        assertThat(names).containsExactlyInAnyOrder("정민수", "이서연", "최지훈", "박현우");
    }

    // 범위 조건이 걸려도 전체 수와 쪽 나누기는 걸러진 결과 기준이어야 화면의 쪽 수가 맞는다.
    @Test
    @DisplayName("권한 범위가 있어도 전체 수와 쪽 나누기는 걸러진 결과 기준이다")
    void scopedResultIsCountedAndPagedAfterFiltering() {
        // given: 개발1팀·개발2팀 범위(네 명)
        EmployeeSearchCondition condition = scoped(null, null, null, Set.of(dev1, dev2), null);

        // when: 세 명씩 둘째 쪽
        Page<Employee> second = search(condition, 1, 3);

        // then: 전체 4명, 둘째 쪽은 이름순 마지막 한 명
        assertThat(second.getTotalElements()).isEqualTo(4);
        assertThat(second.getContent()).extracting(Employee::getName).containsExactly("최지훈");
    }

    // 부서 트리에서 체크한 부서 필터도 범위와 같은 소속 기준(동시 소속 팀장 포함)이고, 하위 부서를 펼치지 않는다.
    @Test
    @DisplayName("부서 필터는 그 부서 소속과 그 부서의 팀장만, 하위 부서는 펼치지 않는다")
    void departmentFilterUsesMembershipWithoutSubtree() {
        // when: 개발2팀만 체크
        List<String> secondTeam = names(new EmployeeSearchCondition(null, Set.of(dev2), null));
        // when: 개발본부만 체크
        List<String> hq = names(new EmployeeSearchCondition(null, Set.of(devHq), null));

        // then: 개발2팀 소속 최지훈과 개발2팀 팀장 박현우
        assertThat(secondTeam).containsExactlyInAnyOrder("최지훈", "박현우");
        // then: 개발본부 자체 소속(팀장)만, 하위 팀 사람은 나오지 않는다
        assertThat(hq).containsExactly("강도윤");
    }

    // 퇴사자 목록과 재직자 목록이 서로 섞이지 않는지 본다.
    @Test
    @DisplayName("상태 필터는 퇴사자와 재직자를 나눈다")
    void statusFilterSeparatesResignedFromActive() {
        // when: 퇴사·재직 각각
        List<String> resigned = names(new EmployeeSearchCondition(null, null, EmployeeStatus.RESIGNED));
        List<String> active = names(new EmployeeSearchCondition(null, null, EmployeeStatus.ACTIVE));

        // then: 퇴사는 최지훈뿐, 재직에는 최지훈이 없고 나머지 모두(부서 없는 사람 포함)
        assertThat(resigned).containsExactly("최지훈");
        assertThat(active).containsExactlyInAnyOrder(ADMIN, "오세영", "강도윤", "정민수", "이서연", "박현우", "한지민", "윤하늘");
    }

    // 직급은 별도 표라 이름으로 찾는다. 직급이 없는 사람이 다른 조건으로 찾을 때 빠지지 않아야 한다(아래 "사원" 검색).
    @Test
    @DisplayName("검색어로 직급 이름을 찾는다")
    void keywordMatchesPositionName() {
        // when & then: "대리" → 이서연, "과장" → 최지훈
        assertThat(names(keyword("대리"))).containsExactly("이서연");
        assertThat(names(keyword("과장"))).containsExactly("최지훈");
    }

    // 상위 부서 이름으로 찾으면 하위 부서 사람도 나와야 한다. 동시 소속 팀장도 같은 소속 기준으로 들어온다.
    @Test
    @DisplayName("부서 이름으로 찾으면 그 부서와 하위 부서 전부의 소속(팀장 포함)이 나온다")
    void keywordMatchesDepartmentSubtree() {
        // when: 상위 부서 이름, 하위 부서 이름 일부
        List<String> hq = names(keyword("개발본부"));
        List<String> firstTeam = names(keyword("개발1"));
        List<String> salesTeam = names(keyword("영업"));

        // then: 개발본부 아래 모두와 개발2팀 팀장 박현우
        assertThat(hq).containsExactlyInAnyOrder("강도윤", "정민수", "이서연", "최지훈", "박현우");
        // then: 개발1팀만(위 부서 팀장은 아님)
        assertThat(firstTeam).containsExactlyInAnyOrder("정민수", "이서연");
        // then: 영업팀 주 소속 두 명
        assertThat(salesTeam).containsExactlyInAnyOrder("박현우", "한지민");
    }

    // 권한은 코드로 저장되고 화면은 한글로 보여 준다. 둘 다로 찾고, 사원은 "권한 줄이 없는 사람"이라 따로 다룬다.
    @Test
    @DisplayName("권한 한글 이름이나 코드로 찾고, 사원은 권한 줄이 없는 사람이다")
    void keywordMatchesRoleLabelOrCode() {
        // when & then: 팀장(한글·코드)
        assertThat(names(keyword("팀장"))).containsExactlyInAnyOrder("강도윤", "정민수", "박현우");
        assertThat(names(keyword("TEAM_LEAD"))).containsExactlyInAnyOrder("강도윤", "정민수", "박현우");
        // when & then: 인사관리자
        assertThat(names(keyword("인사"))).containsExactly("오세영");
        // when & then: 사원 = 권한 줄 없음(퇴사자, 직급·부서 없는 사람 포함)
        assertThat(names(keyword("사원"))).containsExactlyInAnyOrder("이서연", "최지훈", "한지민", "윤하늘");
    }

    // 상태도 한글 이름으로 찾는다.
    @Test
    @DisplayName("상태 한글 이름으로 찾는다")
    void keywordMatchesStatusLabel() {
        // when & then: "퇴사" → 최지훈
        assertThat(names(keyword("퇴사"))).containsExactly("최지훈");
    }

    // 결정 9: 상태 칸은 재직 · 휴직 · 퇴사로 보인다. 검색어도 화면대로 "휴직"은 오늘 휴직 중인 재직자만, "재직"은 그 사람을 뺀
    // 재직자만 찾아야 한다(고친 버그: "휴직"은 아무도 못 찾고 "재직"에 휴직자가 섞였다). 휴직자 집합은 서비스가 넘긴다.
    @Test
    @DisplayName("\"휴직\"은 오늘 휴직 중인 재직자만, \"재직\"은 그 사람을 뺀 재직자만 찾는다")
    void keywordSeparatesOnAbsenceFromActive() {
        // given: 이서연이 오늘 휴직 중(서비스가 넘기는 휴직자 집합)
        Set<Long> onAbsence = Set.of(seoyeon);

        // when: "휴직"·"재직"·"퇴사"로 검색, 휴직자가 없을 때 "휴직"으로 검색
        List<String> absent = names(keyword("휴직").withOnAbsence(onAbsence));
        List<String> active = names(keyword("재직").withOnAbsence(onAbsence));
        List<String> resigned = names(keyword("퇴사").withOnAbsence(onAbsence));
        List<String> nobodyAbsent = names(keyword("휴직"));

        // then: 휴직은 이서연만, 재직은 이서연을 뺀 재직자 전부, 퇴사는 그대로, 휴직자가 없으면 아무도 없다
        assertThat(absent).containsExactly("이서연");
        assertThat(active).containsExactlyInAnyOrder(ADMIN, "오세영", "강도윤", "정민수", "박현우", "한지민", "윤하늘");
        assertThat(resigned).containsExactly("최지훈");
        assertThat(nobodyAbsent).isEmpty();
    }

    // 단어끼리는 AND 다. OR 로 바뀌면 "개발본부 팀장"에 영업팀 사람까지 섞인다.
    @Test
    @DisplayName("여러 단어는 모두 맞아야 한다")
    void allWordsMustMatch() {
        // when: 부서 + 권한, 서로 맞는 사람이 없는 두 단어
        List<String> leadsInHq = names(keyword("개발본부 팀장"));
        List<String> none = names(keyword("대리 팀장"));

        // then: 개발본부 아래 팀장 셋, 겹치는 사람 없음
        assertThat(leadsInHq).containsExactlyInAnyOrder("강도윤", "정민수", "박현우");
        assertThat(none).isEmpty();
    }

    // 검색어가 범위를 넓히면 안 된다. 이름은 암호문이라 자바에서 고른 ID 로 찾는데, 그 ID 가 범위 조건을 건너뛰면 다른 부서 사람이 보인다.
    @Test
    @DisplayName("검색어가 있어도 권한 범위 밖 사람은 나오지 않는다")
    void keywordNeverWidensScope() {
        // given: 개발1팀만 볼 수 있는 범위
        Set<Long> scope = Set.of(dev1);

        // when: 권한 검색어, 범위 밖 사람 이름, 범위 밖 부서 이름
        List<String> leads = names(scoped("팀장", null, null, scope, null));
        List<String> outsiderByName = names(scoped("한지민", null, null, scope, null));
        List<String> outsiderByDepartment = names(scoped("영업", null, null, scope, null));

        // then: 범위 안 팀장만, 범위 밖 사람은 이름·부서로도 안 나온다
        assertThat(leads).containsExactly("정민수");
        assertThat(outsiderByName).isEmpty();
        assertThat(outsiderByDepartment).isEmpty();
    }

    // 중복 검사(사용자 등록·수정)가 쓴다. 이메일이 암호문이라 지문 칸으로 찾는다.
    @Test
    @DisplayName("대소문자가 다른 같은 이메일을 목록으로 찾는다")
    void findsAllByEmailIgnoringCase() {
        // when & then: 저장할 때와 다른 대소문자 → 그 한 명, 없는 이메일 → 빈 목록
        assertThat(employees.findAllByEmailIgnoreCase("SEOYEON@company.com")).extracting(Employee::getId)
                .containsExactly(seoyeon);
        assertThat(employees.findAllByEmailIgnoreCase("nobody@company.com")).isEmpty();
    }

    // 검색어를 자바에서 맞춰 보는 재료다. 값이 풀리지 않거나 사람이 빠지면 이름·이메일·전화번호 검색이 틀린다.
    @Test
    @DisplayName("모든 직원의 이름·이메일·전화번호를 풀린 값으로 읽는다")
    void readsAllDecryptedTexts() {
        // when: 모든 직원의 글자 칸
        List<EmployeeText> texts = employees.findAllTexts();

        // then: 직원 수만큼, 이서연은 원래 값 그대로
        assertThat(texts).extracting(EmployeeText::id).containsExactlyInAnyOrderElementsOf(employees.findAllIds());
        assertThat(texts).contains(new EmployeeText(seoyeon, "이서연", "Seoyeon@Company.com", "010-2222-3333"));
    }

    private static EmployeeSearchCondition keyword(String keyword) {
        return new EmployeeSearchCondition(keyword, null, null);
    }

    private static EmployeeSearchCondition scoped(String keyword, Set<Long> departmentIds, EmployeeStatus status,
                                                  Set<Long> allowed, Set<Long> excluded) {
        return new EmployeeSearchCondition(keyword, departmentIds, status, allowed, excluded);
    }

    private static List<String> names(EmployeeSearchCondition condition) {
        return search(condition, 0, 100).getContent().stream().map(Employee::getName).toList();
    }

    private static Page<Employee> search(EmployeeSearchCondition condition, int page, int size) {
        return tx.execute(status -> employees.search(condition, PageRequest.of(page, size)));
    }

    private static Long department(String name, Long parentId) {
        return jdbc.queryForObject("INSERT INTO departments (name, parent_id, sort_order) VALUES (?, ?, 0) RETURNING id",
                Long.class, name, parentId);
    }

    private static Long position(String name) {
        return jdbc.queryForObject("INSERT INTO positions (name, sort_order) VALUES (?, 0) RETURNING id", Long.class, name);
    }

    private static void role(Long employeeId, Long departmentId, String role) {
        jdbc.update("INSERT INTO role_assignments (employee_id, department_id, role) VALUES (?, ?, ?)",
                employeeId, departmentId, role);
    }

    // 이름·이메일·전화번호가 암호화되도록 엔티티로 저장한다. 작은 컨텍스트라 생성·수정 시각은 직접 넣는다
    private static Long saveEmployee(String email, String name, String phone, Long departmentId, Long positionId,
                                     EmployeeStatus status) {
        return tx.execute(s -> {
            Employee employee = Employee.builder().email(email).passwordHash("h").name(name).phone(phone)
                    .department(departmentId == null ? null : em.getReference(Department.class, departmentId))
                    .position(positionId == null ? null : em.getReference(Position.class, positionId))
                    .status(status).hireDate(LocalDate.of(2024, 1, 2)).build();
            ReflectionTestUtils.setField(employee, "createdAt", Instant.now());
            ReflectionTestUtils.setField(employee, "updatedAt", Instant.now());
            return employees.save(employee).getId();
        });
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    /** 직원 저장소와 테스트 키 부품만 올린다(EmployeeEncryptedLookupIntegrationTest 와 같은 구성) */
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = EmployeeRepository.class)
    @Import(TestCrypto.Beans.class)
    static class Config {

        @Bean
        DataSource dataSource() {
            return EmployeeSearchIntegrationTest.dataSource();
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
