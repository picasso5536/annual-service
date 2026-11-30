package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

import com.company.leave.audit.AuditLogPartitions;
import com.company.leave.audit.AuditService;
import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.backup.BackupService.DbTarget;
import com.company.leave.backup.RestoreService.Source;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 PostgreSQL(임시 컨테이너)과 실제 pg_dump·pg_restore·psql 로 백업·복원을 확인한다.
 * Docker 가 없거나 PostgreSQL 16 클라이언트 도구가 없으면(BACKUP_PG_BIN, C:/tool/pgsql/bin, PATH 순) 건너뛴다.
 *
 * <p>지키는 규칙: 복원은 한 트랜잭션이라 실패해도 반만 복원된 상태가 없다, 옛 버전 백업은 복원 뒤 Flyway 로 지금 버전까지
 * 올린다, 복원 전 백업을 남겨 되돌릴 수 있다, 세션은 모두 지운다, 체크섬·버전·파일이 이상하면 DB 를 건드리지 않는다.
 * 가짜 도구로는 알 수 없는 pg_restore·psql 의 실제 동작을 본다. 근거: docs/developer/developer-reference.html 10-2장 "복원".
 */
@DisplayName("복원(실제 PostgreSQL)")
@Testcontainers(disabledWithoutDocker = true)
class RestoreIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("restore");

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path dir;

    private JdbcTemplate jdbc;
    private Flyway flyway;
    private BackupService backups;
    private RestoreService restore;
    private MaintenanceMode maintenance;

    /** pg 도구 폴더(비어 있으면 PATH). 실행해 보고 없으면 null. */
    private static String pgBin() {
        String env = System.getenv("BACKUP_PG_BIN");
        for (String candidate : Stream.of(env, "C:/tool/pgsql/bin", "").filter(c -> c != null).toList()) {
            try {
                BackupProcessRunner.Result r = new BackupProcessRunner().run(
                        List.of(new BackupProperties("x", candidate).tool("pg_restore"), "--version"), Map.of(),
                        Duration.ofSeconds(20));
                if (r.exitCode() == 0 && r.output().contains(" 16.")) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // 다음 후보
            }
        }
        return null;
    }

    /** 빈 스키마를 V8 까지 올리고, 실제 도구를 쓰는 백업·복원 서비스를 만든 뒤 금지 기간 "원래 데이터" 한 줄을 넣는다. */
    @BeforeEach
    void setUp() {
        String bin = pgBin();
        assumeTrue(bin != null, "PostgreSQL 16 클라이언트 도구(pg_dump·pg_restore·psql)가 없어 건너뜀");
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;");
        jdbc.execute("DROP ROLE IF EXISTS restore_probe");
        // 백업은 V8 시절에 만든다(복원한 뒤 지금 버전(코드의 마지막 마이그레이션)까지 다시 올라가는지 보려고)
        TestCrypto.flyway(ds).target("8").load().migrate();
        flyway = TestCrypto.flyway(ds).load();
        FlywayDbVersion version = new FlywayDbVersion(flyway);
        maintenance = new MaintenanceMode();
        backups = new BackupService(new BackupProperties(dir.toString(), bin), new BackupProcessRunner(),
                new DbTarget(PG.getHost(), PG.getMappedPort(5432), PG.getDatabaseName(), PG.getUsername(),
                        PG.getPassword()), Clock.system(ZoneId.of("Asia/Seoul")), version, JSON);
        restore = new RestoreService(backups, maintenance, version, version, jdbc, ds, mock(AuditService.class),
                mock(BackupMessenger.class), mock(ApplicationEventPublisher.class), TestCrypto.cipher(),
                new AuditLogPartitions(jdbc));
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2026-12-24', '2026-12-31', '원래 데이터')");
    }

    /** 금지 기간 이름(넣은 순서). 복원으로 데이터가 어느 시점으로 돌아갔는지 보는 표시로 쓴다. */
    private List<String> blackoutNames() {
        return jdbc.queryForList("SELECT name FROM blackout_periods ORDER BY id", String.class);
    }

    /** 백업 폴더에 있는 그 종류 백업 파일 수. */
    private long count(Kind kind) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith("_" + kind.code() + ".dump")).count();
        }
    }

    // 복원의 기본 흐름 전체. 앱 업데이트 뒤 예전 백업으로 복원하면 표 구조가 옛것이라, 복원 후 마이그레이션을 다시
    // 돌리지 않으면 앱이 뜨지 않는다(ddl-auto validate).
    @Test
    @DisplayName("데이터를 바꾼 뒤 복원하면 원래대로 돌아오고 낮은 버전 백업은 지금 버전으로 올린다")
    void restoreRevertsDataAndMigratesOlderBackup() throws Exception {
        // given: V8 시절 백업(정보 파일 버전 "8")
        BackupFile backup = backups.backup(Kind.MANUAL);
        assertThat(backups.readInfo(dir.resolve(backup.fileName())).orElseThrow().dbVersion()).isEqualTo("8");
        // given: 앱을 업데이트(V9 이후 전부)하고 데이터를 바꾸고 로그인 세션이 생김
        flyway.migrate();
        jdbc.update("DELETE FROM blackout_periods");
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2027-01-01', '2027-01-02', '바뀐 데이터')");
        jdbc.update("UPDATE backup_settings SET enabled = false");
        jdbc.update("INSERT INTO spring_session VALUES ('p1', 's1', 0, 0, 1800, 9999999999999, 'admin')");

        // when: V8 백업으로 복원
        RestoreService.Result result = restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자");

        // then: 데이터는 백업 시점으로, 버전은 8 → 최신, 올린 마이그레이션 수가 맞다
        assertThat(blackoutNames()).containsExactly("원래 데이터");
        assertThat(result.fromVersion()).isEqualTo("8");
        assertThat(result.toVersion()).isEqualTo(latestVersion());
        assertThat(result.migrationsApplied()).isEqualTo(migrationsAfter(8));
        // 백업에 없던 V9 표(V10 에서 보관 기간 칸으로 바뀜)는 지워졌다가 마이그레이션으로 기본값과 함께 다시 생김
        assertThat(jdbc.queryForObject("SELECT enabled FROM backup_settings", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT keep_months FROM backup_settings", Integer.class)).isEqualTo(6);
        // then: 세션은 비었고, 복원 전 백업이 하나 생겼고, 점검 모드는 꺼졌고, 임시 파일은 남지 않았다
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session", Integer.class)).isZero();
        assertThat(count(Kind.PRE_RESTORE)).isEqualTo(1);
        assertThat(maintenance.isActive()).isFalse();
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.endsWith(".tmp"));
        }
    }

    // 예전 백업을 복원하면 V10 이 다시 돈다. 관리자가 정해 둔 값이 기본값으로 바뀌면 안 된다.
    @Test
    @DisplayName("V10 은 저장된 월간 보관 개수를 보관 기간으로 옮기고 예전 칸을 지운다")
    void v10MovesMonthlyRetentionCountToRetentionPeriodAndDropsOldColumn() {
        // given: V9 구조에서 월간 보관 개수를 12로 저장
        TestCrypto.flyway(jdbc.getDataSource()).target("9").load().migrate();
        jdbc.update("UPDATE backup_settings SET keep_monthly = 12");

        // when: 최신까지 마이그레이션
        flyway.migrate();

        // then: 보관 기간 12개월로 옮겨졌고, 예전 일·주·월 칸은 없다
        assertThat(jdbc.queryForObject("SELECT keep_months FROM backup_settings", Integer.class)).isEqualTo(12);
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name = 'backup_settings'", String.class))
                .contains("keep_months").doesNotContain("keep_daily", "keep_weekly", "keep_monthly");
    }

    // 잘못된 백업으로 복원했을 때 되돌릴 길은 복원 전 백업뿐이다. 그 파일이 실제로 복원 가능한지 본다.
    @Test
    @DisplayName("복원 전 백업으로 다시 복원하면 복원하기 직전 상태로 돌아온다")
    void restoringPreRestoreBackupReturnsToPriorState() {
        // given: 최신 버전 백업 뒤 "복원 직전 데이터" 추가
        flyway.migrate();
        changeInitialAccount();
        BackupFile backup = backups.backup(Kind.MANUAL);
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2027-01-01', '2027-01-02', '복원 직전 데이터')");

        // when: 백업으로 복원(직전 데이터 사라짐) 후, 그때 생긴 복원 전 백업으로 다시 복원
        RestoreService.Result first = restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자");
        assertThat(blackoutNames()).containsExactly("원래 데이터");
        restore.restore(first.preRestoreFile(), Source.BACKUP, 1L, "관리자");

        // then: 복원 직전 데이터가 돌아왔다
        assertThat(blackoutNames()).containsExactly("원래 데이터", "복원 직전 데이터");
    }

    // 복원은 지금 DB 를 지우는 일이라, 시작하기 전에 확인할 수 있는 문제는 모두 확인하고 DB 를 건드리지 않아야 한다.
    // 이 앱이 모르는 더 새 버전의 표 구조는 되돌릴 방법이 없어 거부한다.
    @Test
    @DisplayName("체크섬이 다르거나 더 새 버전이거나 깨진 파일이면 거부하고 DB는 그대로다")
    void rejectsBadChecksumNewerVersionOrCorruptFileAndKeepsDb() throws Exception {
        // given: 최신 버전 백업 뒤 "나중 데이터" 추가
        flyway.migrate();
        BackupFile backup = backups.backup(Kind.MANUAL);
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2027-01-01', '2027-01-02', '나중 데이터')");
        Path info = BackupService.infoPath(dir.resolve(backup.fileName()));
        BackupInfo original = JSON.readValue(Files.readString(info), BackupInfo.class);

        // when & then: 정보 파일의 체크섬을 틀리게 바꾸면 BACKUP_CHECKSUM_MISMATCH
        Files.writeString(info, JSON.writeValueAsString(new BackupInfo(original.fileName(), original.createdAt(),
                original.kind(), original.dbVersion(), original.size(), "0".repeat(64))));
        assertThatThrownBy(() -> restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_CHECKSUM_MISMATCH));

        // when & then: 버전을 이 앱보다 높은 "99"로 바꾸면 BACKUP_NEWER_VERSION
        Files.writeString(info, JSON.writeValueAsString(new BackupInfo(original.fileName(), original.createdAt(),
                original.kind(), "99", original.size(), original.sha256())));
        assertThatThrownBy(() -> restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_NEWER_VERSION));

        // when & then: 덤프가 아닌 가져온 파일은 BACKUP_INVALID_FILE
        Files.writeString(dir.resolve("import").resolve("broken.dump"), "이건 백업 파일이 아님");
        assertThatThrownBy(() -> restore.restore("broken.dump", Source.IMPORT, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE));

        // then: 세 번 모두 DB 는 그대로이고 복원 전 백업도 만들지 않았다
        assertThat(blackoutNames()).containsExactly("원래 데이터", "나중 데이터");
        assertThat(count(Kind.PRE_RESTORE)).isZero();
    }

    // 2026-11-12 점검 M7: 그날 V1__baseline.sql 을 고쳐 그 전 백업은 복원 뒤 Flyway 검증에서 멈춘다. 예전에는 덤프를 넣은 뒤에야
    // 실패해 DB 가 옛 데이터로 바뀌었다. 실제 pg_restore 로 백업 안의 체크섬을 읽어 DB 를 건드리기 전에 거절하는지 본다
    @Test
    @DisplayName("V1 체크섬이 다른 옛 백업은 복원 전 확인에서 거절하고 DB는 그대로다")
    void rejectsBackupWithChangedBaselineChecksumAndKeepsDb() throws Exception {
        // given: 최신 버전에서, 기록의 V1 체크섬만 바꿔 11-12 전 백업처럼 만든 뒤 백업하고 기록은 되돌림
        flyway.migrate();
        changeInitialAccount();
        jdbc.update("UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'");
        BackupFile oldBackup = backups.backup(Kind.MANUAL);
        jdbc.update("UPDATE flyway_schema_history SET checksum = checksum - 1 WHERE version = '1'");
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2027-01-01', '2027-01-02', '나중 데이터')");

        // when & then: 확인과 복원 모두 "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다…"로 거절
        assertThatThrownBy(() -> restore.check(oldBackup.fileName(), Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).startsWith("2026-11-12 이전에 만든 백업이라 복원할 수 없습니다");
                });
        assertThatThrownBy(() -> restore.restore(oldBackup.fileName(), Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE));

        // then: DB 는 그대로이고 복원 전 백업도 만들지 않았다. 체크섬이 같은 지금 백업은 확인을 통과한다
        assertThat(blackoutNames()).containsExactly("원래 데이터", "나중 데이터");
        assertThat(count(Kind.PRE_RESTORE)).isZero();
        BackupFile current = backups.backup(Kind.MANUAL);
        assertThat(restore.check(current.fileName(), Source.BACKUP).dbVersion()).isEqualTo(latestVersion());
    }

    // 다른 서버에서 가져온 파일은 정보 파일(.json)이 없다. 그래도 "더 새 버전" 검사를 할 수 있어야 한다.
    @Test
    @DisplayName("정보 파일이 없는 백업은 백업 안의 기록으로 버전을 확인한다")
    void checksVersionFromHistoryInsideBackupWithoutInfoFile() throws Exception {
        // given: V8 백업을 정보 파일 없이 import 폴더에 복사, DB 는 최신으로 올림
        BackupFile backup = backups.backup(Kind.MANUAL);
        flyway.migrate();
        Path imported = dir.resolve("import").resolve("from-old-server.dump");
        Files.copy(dir.resolve(backup.fileName()), imported);

        // when: 복원 전 확인
        RestoreService.Check check = restore.check("from-old-server.dump", Source.IMPORT);

        // then: 덤프 안의 기록으로 버전 8, 지금 버전은 최신, 체크섬은 확인하지 못함, 종류는 가져온 파일
        assertThat(check.dbVersion()).isEqualTo("8");
        assertThat(check.currentVersion()).isEqualTo(latestVersion());
        assertThat(check.checksumVerified()).isFalse();
        assertThat(check.kind()).isEqualTo(Kind.IMPORTED);
    }

    // 표를 비운 뒤 넣다가 실패하면 DB 가 빈 채로 남을 수 있다. 한 트랜잭션으로 되돌려지는지 실제 psql 로 확인한다.
    @Test
    @DisplayName("복원 중간에 실패하면 한 트랜잭션이라 DB는 그대로다")
    void midRestoreFailureKeepsDbInSingleTransaction() throws Exception {
        flyway.migrate();
        changeInitialAccount();
        // given: 백업 안에 "이 역할에게 권한 주기"가 들어가게 한 뒤 역할을 지운다 → 복원 끝부분(권한)에서 실패
        jdbc.execute("CREATE ROLE restore_probe");
        jdbc.execute("GRANT SELECT ON blackout_periods TO restore_probe");
        BackupFile backup = backups.backup(Kind.MANUAL);
        jdbc.execute("REVOKE ALL ON blackout_periods FROM restore_probe");
        jdbc.execute("DROP ROLE restore_probe");
        jdbc.update("INSERT INTO blackout_periods (start_date, end_date, name) VALUES ('2027-01-01', '2027-01-02', '나중 데이터')");

        // when & then: 복원 실패, 안내에 복원 전 백업 파일 이름과 "되돌릴 수 있습니다"
        assertThatThrownBy(() -> restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_RESTORE_FAILED);
                    assertThat(e.getMessage()).contains("_pre-restore.dump").contains("되돌릴 수 있습니다");
                });

        // then: 데이터·설정 표는 복원 전 그대로, 점검 모드는 꺼졌고, 복원 전 백업은 남아 있다
        assertThat(blackoutNames()).containsExactly("원래 데이터", "나중 데이터");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM backup_settings", Integer.class)).isEqualTo(1);
        assertThat(maintenance.isActive()).isFalse();
        assertThat(count(Kind.PRE_RESTORE)).isEqualTo(1);
    }

    // 지난해에 만든 백업(V39 파티셔닝 뒤)에는 올해 이벤트 로그 칸이 없을 수 있다. DEFAULT 칸이 없어 그대로 두면
    // 복원 기록부터 저장되지 않으므로 복원 직후 올해·내년 칸을 만들어야 한다.
    @Test
    @DisplayName("올해 이벤트 로그 칸이 없는 백업을 복원하면 올해와 내년 칸을 만든다")
    void restoreCreatesMissingAuditLogPartitions() {
        // given: 최신 구조에서 올해·내년 칸을 지우고 지난해 칸만 둔 백업(지난해에 만든 백업과 같은 모양)
        flyway.migrate();
        changeInitialAccount();
        int thisYear = LocalDate.now(ZoneId.of("Asia/Seoul")).getYear();
        jdbc.execute("DROP TABLE " + AuditLogPartitions.partitionName(thisYear));
        jdbc.execute("DROP TABLE " + AuditLogPartitions.partitionName(thisYear + 1));
        jdbc.execute(AuditLogPartitions.createSql(thisYear - 1));
        BackupFile backup = backups.backup(Kind.MANUAL);

        // when: 그 백업으로 복원
        restore.restore(backup.fileName(), Source.BACKUP, 1L, "관리자");

        // then: 지난해·올해·내년 칸이 붙어 있고, 지금 시각 기록이 저장된다
        assertThat(jdbc.queryForList("SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid "
                + "WHERE i.inhparent = 'audit_logs'::regclass", String.class)).contains(
                AuditLogPartitions.partitionName(thisYear - 1), AuditLogPartitions.partitionName(thisYear),
                AuditLogPartitions.partitionName(thisYear + 1));
        assertThat(jdbc.update("INSERT INTO audit_logs (action) VALUES ('AFTER_RESTORE')")).isEqualTo(1);
    }

    /**
     * 첫 로그인 변경을 마친 것처럼 관리 전용 계정의 아이디를 admin 이 아닌 값(암호문)으로 바꾼다. 처음 계정이 남은 최신 버전
     * 백업은 복원 전 확인에서 거절되므로(2026-11-23 정적 점검 L7) 최신 버전에서 백업하는 테스트가 먼저 부른다.
     */
    private void changeInitialAccount() {
        jdbc.update("UPDATE employees SET email = ? WHERE system_account", TestCrypto.cipher().encrypt("sysop"));
    }

    /** 코드에 들어 있는 마지막 마이그레이션 버전(새 마이그레이션을 더해도 테스트를 고치지 않게). */
    private String latestVersion() {
        return java.util.Arrays.stream(flyway.info().all())
                .map(info -> info.getVersion().getVersion())
                .max(java.util.Comparator.comparingInt(Integer::parseInt))
                .orElseThrow();
    }

    /**
     * 코드에 들어 있는 마이그레이션 중 version 보다 뒤인 것의 수. 번호가 비어 있을 수 있어(여러 작업이 번호를 미리 나눠
     * 쓰면 앞 번호 없이 뒷 번호가 먼저 들어온다) "마지막 번호 − version" 으로 세지 않는다.
     */
    private int migrationsAfter(int version) {
        return (int) java.util.Arrays.stream(flyway.info().all())
                .filter(info -> Integer.parseInt(info.getVersion().getVersion()) > version)
                .count();
    }
}
