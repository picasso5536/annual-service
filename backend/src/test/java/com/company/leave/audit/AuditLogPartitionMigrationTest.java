package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.hibernate.SpringImplicitNamingStrategy;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V39: 이벤트 로그(audit_logs) 연도별 파티셔닝(2026-11-23 결정, docs/decisions/2026-11-23-audit-log-period-and-partitioning.md 2단계).
 * V38 까지 쓰던 DB(기록이 든 평범한 표)를 V39 로 올렸을 때 다음을 확인한다.
 * <ul>
 *   <li>가장 이른 기록의 한국 연도부터 내년까지 칸이 생기고, DEFAULT 칸은 없다</li>
 *   <li>기존 기록은 번호(id)·내용 그대로 한국 시간 연도에 맞는 칸으로 옮겨진다(12월 31일 23:59:59 와 1월 1일 0시 경계)</li>
 *   <li>새 기록 번호는 옛 시퀀스가 마지막으로 준 번호 다음부터 이어지고, 번호를 직접 넣으면 막힌다(GENERATED ALWAYS)</li>
 *   <li>운영과 같은 ddl-auto: validate 로 전체 엔티티를 검사해도 통과하고, 엔티티로 기록을 저장할 수 있다</li>
 *   <li>칸 준비({@link AuditLogPartitions})가 없는 연도 칸만 만들고, 칸이 없는 연도의 기록은 저장되지 않는다</li>
 * </ul>
 * 실제 PostgreSQL(Testcontainers)이 필요해 Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("이벤트 로그 연도별 파티셔닝(V39)")
class AuditLogPartitionMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("audit_log_partition");

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 옛 시퀀스를 이 번호까지 쓴 것으로 둔다(지워졌거나 되돌린 INSERT 로 기록 수보다 번호가 앞서 있는 상태) */
    private static final long LAST_GIVEN_ID = 10;

    private static LocalContainerEntityManagerFactoryBean factory;
    private static EntityManagerFactory emf;
    private static JdbcTemplate jdbc;
    private static int thisYear;
    private static long lastSecondOf2024Id;
    private static long newYear2025Id;
    /** V39 직후 처음 넣은 기록의 번호 */
    private static long firstNewId;

    // 공통 준비: V38 까지 올린 DB 에 한국 시간 2024년 마지막 초·2025년 첫 순간 기록을 넣고 옛 시퀀스를 10번까지 쓴 뒤,
    // 남은 마이그레이션(V39~)을 적용하고 새 기록 하나를 넣는다. 끝으로 운영과 같은 validate 설정으로 엔티티 팩토리를 만든다
    @BeforeAll
    static void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        thisYear = LocalDate.now(SEOUL).getYear();
        TestCrypto.flyway(ds).target("38").load().migrate();

        lastSecondOf2024Id = insertOld("2024-12-31 23:59:59+09", "2024년 마지막 초");
        newYear2025Id = insertOld("2025-01-01 00:00:00+09", "2025년 첫 순간");
        jdbc.queryForObject("SELECT setval('audit_logs_id_seq', ?)", Long.class, LAST_GIVEN_ID);

        TestCrypto.flyway(ds).load().migrate();
        firstNewId = jdbc.queryForObject("INSERT INTO audit_logs (action) VALUES ('AFTER_V39') RETURNING id", Long.class);
        factory = entityManagerFactory(ds);
        emf = factory.getObject();
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) {
            factory.destroy();
        }
    }

    // 칸이 빠진 연도가 있으면 옮기는 INSERT 가 실패하고, 내년 칸이 없으면 새해 0시부터 기록이 저장되지 않는다.
    // DEFAULT 칸이 있으면 나중에 그 연도 칸을 만들 때 오류가 나므로 두지 않기로 했다(❓4).
    @Test
    @DisplayName("가장 이른 기록의 연도부터 내년까지 칸이 생기고 DEFAULT 칸은 없다")
    void createsPartitionsFromEarliestYearToNextYearWithoutDefault() {
        // when: 부모에 붙은 칸 이름
        List<String> names = jdbc.queryForList("SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid "
                + "WHERE i.inhparent = 'audit_logs'::regclass", String.class);

        // then: 2024 ~ 내년이 모두 있고 2023 은 없다, 부모는 범위 파티션이고 DEFAULT 칸이 없다
        assertThat(names).contains(IntStream.rangeClosed(2024, thisYear + 1)
                .mapToObj(AuditLogPartitions::partitionName).toArray(String[]::new));
        assertThat(names).doesNotContain("audit_logs_y2023");
        assertThat(jdbc.queryForObject("SELECT partstrat FROM pg_partitioned_table WHERE partrelid = 'audit_logs'::regclass",
                String.class)).isEqualTo("r");
        assertThat(jdbc.queryForObject("SELECT partdefid FROM pg_partitioned_table WHERE partrelid = 'audit_logs'::regclass",
                Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT to_regclass('audit_logs_old')", String.class)).isNull();
    }

    // 칸 경계를 UTC 로 잡으면 한국 1월 1일 0시~9시 기록이 지난해 칸으로 간다. 옮기면서 번호가 바뀌면 이벤트 로그 번호가 어긋난다.
    @Test
    @DisplayName("기존 기록은 번호 그대로 한국 시간 연도 칸으로 옮겨진다")
    void movesExistingRowsKeepingIdsIntoKoreanYearPartitions() {
        // when: 두 기록이 들어간 칸과 내용
        Map<String, Object> last2024 = jdbc.queryForMap(
                "SELECT tableoid::regclass::text AS part, action FROM audit_logs WHERE id = ?", lastSecondOf2024Id);
        Map<String, Object> first2025 = jdbc.queryForMap(
                "SELECT tableoid::regclass::text AS part, action FROM audit_logs WHERE id = ?", newYear2025Id);

        // then: 2024-12-31 23:59:59(서울)은 2024년 칸, 2025-01-01 0시(서울)는 2025년 칸, 내용도 그대로
        assertThat(last2024).containsEntry("part", "audit_logs_y2024").containsEntry("action", "2024년 마지막 초");
        assertThat(first2025).containsEntry("part", "audit_logs_y2025").containsEntry("action", "2025년 첫 순간");
    }

    // 번호가 처음부터 다시 시작하면 칸이 달라 PK 로 막히지 않는 같은 번호가 생긴다. 사람이 번호를 넣는 것도 막기로 했다(❓5).
    @Test
    @DisplayName("새 기록 번호는 옛 시퀀스 다음부터 이어지고 번호를 직접 넣으면 막힌다")
    void newIdsContinueAndManualIdIsRejected() {
        // when & then: V39 직후 첫 기록은 11번
        assertThat(firstNewId).isEqualTo(LAST_GIVEN_ID + 1);

        // when & then: 번호를 넣은 INSERT 는 GENERATED ALWAYS 오류(SQLSTATE 428C9)
        assertThatThrownBy(() -> jdbc.update("INSERT INTO audit_logs (id, action) VALUES (999, 'MANUAL_ID')"))
                .isInstanceOf(DataAccessException.class)
                .satisfies(ex -> assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(ex)).getSQLState())
                        .isEqualTo("428C9"));
    }

    // ddl-auto: validate 는 운영에서도 켜져 있다. 파티션 부모 표를 표로 알아보지 못하면 서버가 아예 뜨지 않는다.
    @Test
    @DisplayName("전체 엔티티가 스키마 검사를 통과하고 엔티티로 기록을 저장하면 올해 칸에 들어간다")
    void schemaValidationPassesAndEntitySavesIntoThisYearPartition() {
        // given: setUp 에서 validate 로 팩토리를 만들었다(맞지 않으면 여기까지 오지 못한다)
        EntityManager em = emf.createEntityManager();
        try {
            // when: 엔티티로 기록 하나 저장
            em.getTransaction().begin();
            AuditLog log = new AuditLog(1L, "홍길동", "ENTITY_SAVE", "employees", "1", "상세", true);
            em.persist(log);
            em.getTransaction().commit();

            // then: DB 가 번호를 매겼고(첫 새 기록보다 뒤), 올해 칸에 들어갔다
            assertThat(log.getId()).isGreaterThan(firstNewId);
            assertThat(jdbc.queryForObject("SELECT tableoid::regclass::text FROM audit_logs WHERE id = ?", String.class,
                    log.getId())).isEqualTo(AuditLogPartitions.partitionName(thisYear));
        } finally {
            em.close();
        }
    }

    // 매일 00:20 작업이 하는 일. 있는 칸은 건드리지 않고, 만든 칸에는 부모의 인덱스가 따라 생겨야 한다.
    // DEFAULT 칸이 없으므로 칸이 없는 연도의 기록은 저장되지 않는다(그래서 내년 칸을 미리 만든다).
    @Test
    @DisplayName("칸 준비는 없는 연도 칸만 만들고 칸이 없는 연도의 기록은 저장되지 않는다")
    void ensureCreatesOnlyMissingYearsAndRowsWithoutPartitionFail() {
        // given: 5년 뒤 6월 1일(서울)로 맞춘 칸 준비, 그해와 다음 해 칸은 아직 없다
        int future = thisYear + 5;
        AuditLogPartitions partitions = new AuditLogPartitions(jdbc,
                Clock.fixed(Instant.parse(future + "-06-01T00:00:00Z"), ZoneOffset.UTC));

        // when: 두 번 준비
        AuditLogPartitions.Result first = partitions.ensure();
        AuditLogPartitions.Result second = partitions.ensure();

        // then: 처음에는 두 칸을 만들고, 두 번째는 둘 다 있다고만 한다. 만든 칸에도 created_at 인덱스가 있다
        assertThat(first.created()).containsExactly(future, future + 1);
        assertThat(second.created()).isEmpty();
        assertThat(second.present()).containsExactly(future, future + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE tablename = ? AND indexdef LIKE '%(created_at)'",
                Integer.class, AuditLogPartitions.partitionName(future))).isEqualTo(1);
        // then: 그해 기록은 저장되고, 칸이 없는 20년 뒤 기록은 "칸 없음" 오류(SQLSTATE 23514)
        jdbc.update("INSERT INTO audit_logs (action, created_at) VALUES ('FUTURE', ?::timestamptz)",
                future + "-03-01 09:00:00+09");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO audit_logs (action, created_at) VALUES ('NO_PARTITION', ?::timestamptz)",
                (thisYear + 20) + "-03-01 09:00:00+09"))
                .isInstanceOf(DataAccessException.class)
                .satisfies(ex -> assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(ex)).getSQLState())
                        .isEqualTo("23514"));
    }

    /** V38 의 평범한 표에 기록 하나를 넣고 번호를 돌려준다. */
    private static long insertOld(String createdAt, String action) {
        return jdbc.queryForObject("INSERT INTO audit_logs (action, created_at) VALUES (?, ?::timestamptz) RETURNING id",
                Long.class, action, createdAt);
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
