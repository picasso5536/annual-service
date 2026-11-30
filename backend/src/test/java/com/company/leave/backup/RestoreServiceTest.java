package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.AuditLogPartitions;
import com.company.leave.audit.AuditService;
import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.backup.RestoreService.Source;
import com.company.leave.common.crypto.CryptoProperties;
import com.company.leave.common.crypto.DataKeys;
import com.company.leave.common.crypto.FieldCipher;
import com.company.leave.common.crypto.TestCrypto;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 복원 순서와 실패 처리(pg 도구는 가짜). 실제 DB 로 복원하는 확인은 {@link RestoreIntegrationTest}.
 *
 * <p>순서: 파일 확인 → 점검 모드 → 실행 중인 연차 부여·공휴일 동기화 기다림(최대 1분, BUG-H4) → 복원 전 백업 → 한 트랜잭션 복원
 * → Flyway → 세션 삭제 → 감사 기록·복원 이벤트·안내. 실패 안내에는 도구 출력·서버 경로를 싣지 않는다(SEC-L13).
 * 파일 확인에는 백업 안의 마이그레이션 체크섬 대조가 들어 있다: 다르면(2026-11-12 전 백업) DB 를 건드리기 전에 거절한다
 * (2026-11-12 점검 M7, docs/decisions/2026-11-12-initial-admin-account.md). 처음 관리 계정(아이디 admin)이 남은 백업도
 * 거절하고(2026-11-23 정적 점검 L7), 복원 전 백업 뒤 실패해도 실패 기록 전에 이벤트 로그 칸을 확인한다(같은 점검 L1).
 * 근거: docs/developer/developer-reference.html 10-1장(복원과 데이터 작업이 동시에 돌지 않음)·10-2장 "복원".
 */
@DisplayName("복원 순서와 실패 처리")
class RestoreServiceTest {

    private static final String NAME = "annual_leave_20261001_020000_auto.dump";
    private static final String PRE = "annual_leave_20261008_100000_pre-restore.dump";
    private static final LocalDateTime BACKUP_AT = LocalDateTime.of(2026, 10, 1, 2, 0);

    @TempDir
    Path dir;

    private BackupService backups;
    private final MaintenanceMode maintenance = new MaintenanceMode();
    private SchemaMigrator migrator;
    private JdbcTemplate jdbc;
    private AuditService audit;
    private BackupMessenger messenger;
    private ApplicationEventPublisher events;
    private final AuditLogPartitions partitions = mock(AuditLogPartitions.class);
    private RestoreService service;
    private Path file;
    /** 실행한 도구와 그때 점검 모드였는지 */
    private final List<String> calls = new ArrayList<>();
    private int psqlExit = 0;

    /**
     * 체크섬이 맞는 V8 자동 백업 하나, 실행한 도구와 그때 점검 모드였는지를 calls 에 적는 가짜 도구,
     * 세션 3개를 지우는 DB, 이 앱 버전 "9" 로 복원 서비스를 만든다.
     */
    @BeforeEach
    void setUp() throws Exception {
        file = Files.writeString(dir.resolve(NAME), "PGDMP");
        backups = mock(BackupService.class);
        when(backups.resolve(NAME)).thenReturn(file);
        when(backups.describe(file, false)).thenReturn(Optional.of(new BackupFile(NAME, BACKUP_AT, 5, Kind.AUTO)));
        when(backups.readInfo(file)).thenReturn(Optional.of(new BackupInfo(NAME, BACKUP_AT.toString(), "auto", "8", 5,
                BackupService.sha256(file))));
        when(backups.tool(anyString())).thenAnswer(i -> i.getArgument(0));
        when(backups.workDir()).thenReturn(dir);
        when(backups.connectionArgs()).thenReturn(List.of("-h", "db", "-p", "5432", "-U", "leave", "-d", "annual_leave"));
        when(backups.passwordEnv()).thenReturn(Map.of("PGPASSWORD", "pw"));
        when(backups.backup(Kind.PRE_RESTORE)).thenAnswer(i -> {
            calls.add("pre-restore backup, maintenance=" + maintenance.isActive());
            return new BackupFile(PRE, LocalDateTime.of(2026, 10, 8, 10, 0), 5, Kind.PRE_RESTORE);
        });
        when(backups.runTool(any(), anyMap(), any(Duration.class))).thenAnswer(i -> {
            List<String> cmd = i.getArgument(0);
            calls.add(cmd.get(0) + (cmd.contains("--list") ? " --list" : "") + ", maintenance=" + maintenance.isActive());
            int exit = cmd.get(0).equals("psql") ? psqlExit : 0;
            return new BackupProcessRunner.Result(exit, exit == 0 ? "" : "ERROR:  role \"x\" does not exist\nmore");
        });
        migrator = mock(SchemaMigrator.class);
        when(migrator.migrate()).thenReturn(1);
        jdbc = mock(JdbcTemplate.class);
        when(jdbc.update("DELETE FROM spring_session")).thenReturn(3);
        audit = mock(AuditService.class);
        messenger = mock(BackupMessenger.class);
        events = mock(ApplicationEventPublisher.class);
        DbVersionSource version = () -> "9";
        service = new RestoreService(backups, maintenance, version, migrator, jdbc, mock(DataSource.class), audit,
                messenger, events, TestCrypto.cipher(), partitions);
    }

    // 복원 전 백업을 점검 모드 전에 뜨면 그 사이 저장된 신청이 백업에도 복원 결과에도 없게 된다.
    // 한 트랜잭션·오류 시 즉시 중단이어야 반만 복원된 DB 가 생기지 않는다.
    @Test
    @DisplayName("확인 뒤 점검 모드에서 복원 전 백업을 만들고 한 트랜잭션으로 복원한다")
    void backsUpThenRestoresInOneTransactionUnderMaintenanceAfterChecks() {
        // when: 백업 폴더의 파일로 복원
        RestoreService.Result result = service.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 복원 전 백업은 점검 모드로 새 요청을 막은 뒤에 뜬다: 그 사이 저장된 것도 백업에 남는다
        assertThat(calls).containsExactly(
                "pg_restore --list, maintenance=false",
                "pre-restore backup, maintenance=true",
                "pg_restore, maintenance=true",
                "psql, maintenance=true");
        // then: 끝나면 점검 모드가 풀리고, 결과에 버전 8 → 9·마이그레이션 1개·세션 3개, psql 은 한 트랜잭션·오류 시 중단, 비밀번호는 환경변수로
        assertThat(maintenance.isActive()).isFalse();
        assertThat(result).isEqualTo(new RestoreService.Result(NAME, PRE, "8", "9", 1, 3));
        verify(backups).runTool(argThat(cmd -> cmd.contains("--single-transaction") && cmd.contains("ON_ERROR_STOP=1")
                && !String.join(" ", cmd).contains("pw")), eq(Map.of("PGPASSWORD", "pw")), any(Duration.class));
    }

    // 옛 표 구조로 앱이 돌지 않게 마이그레이션이 먼저다. 지난해 백업에는 올해 이벤트 로그 칸이 없을 수 있어 칸을 만든 뒤에
    // 감사 기록을 쓴다(V39 파티셔닝). 세션을 지워 백업 시점 로그인을 끊고, 복원된 DB 에 감사 기록을 남긴 뒤
    // 복원 이벤트(자동 백업 재예약·연차 재계산 등)와 안내를 보낸다.
    @Test
    @DisplayName("복원한 뒤 마이그레이션 이벤트 로그 칸 만들기 세션 삭제 감사 로그 알림 순서로 처리한다")
    void afterRestoreRunsMigrationSessionPurgeAuditAndNotifyInOrder() {
        // when: 복원
        service.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 마이그레이션 → 이벤트 로그 칸 만들기 → 세션 삭제 → 성공 감사 기록(파일·복원 전 백업·버전) → 복원 이벤트 → 안내 순서
        InOrder order = inOrder(migrator, partitions, jdbc, audit, events, messenger);
        order.verify(migrator).migrate();
        order.verify(partitions).ensureQuietly();
        order.verify(jdbc).update("DELETE FROM spring_session");
        order.verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null),
                argThat(d -> d.contains(NAME) && d.contains("복원 전 백업: " + PRE) && d.contains("DB 버전 8 → 9")),
                eq(true));
        order.verify(events).publishEvent(new RestoreService.Restored(NAME));
        order.verify(messenger).restored("관리자", NAME, BACKUP_AT, PRE);
    }

    // BUG-H4: 연차 부여 도중 복원하면 작업이 복원 전에 읽은 직원·정책으로 복원된 DB 에 계속 써서 엉뚱한 부여·소멸이 생겼다.
    @Test
    @DisplayName("연차 부여가 도는 중이면 끝날 때까지 기다리다가 안 끝나면 복원하지 않는다")
    void waitsForRunningGrantAndAbortsIfItDoesNotFinish() {
        // given: 연차 부여가 실행 중이고, 기다리는 시간은 1분 대신 0.2초
        assertThat(maintenance.tryStartJob()).isTrue(); // 01:00 연차 부여가 도는 중
        service.jobWait = Duration.ofMillis(200);

        // when & then: 끝나지 않아 "자동 작업 실행 중"으로 거절
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_IN_PROGRESS);
                    assertThat(e.getMessage()).contains("자동 작업(연차 부여·공휴일 동기화)이 실행 중");
                });

        // then: 복원 전 백업도 복원도 하지 않았고 점검 모드는 풀렸다. 실패는 감사 기록에 남는다
        assertThat(calls).containsExactly("pg_restore --list, maintenance=false");
        assertThat(maintenance.isActive()).isFalse();
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null),
                argThat(d -> d.contains("자동 작업")), eq(false));
        maintenance.jobFinished();
    }

    // 실행 중인 작업이 있다고 바로 거절하면 01:00 근처에는 복원할 수 없다. 기다려서 끝나면 이어서 복원한다(BUG-H4).
    @Test
    @DisplayName("연차 부여가 기다리는 동안 끝나면 그대로 복원한다")
    void restoresWhenRunningGrantFinishesWhileWaiting() {
        // given: 연차 부여 실행 중, 0.3초 뒤에 끝남
        assertThat(maintenance.tryStartJob()).isTrue();
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            maintenance.jobFinished();
        });

        // when: 복원
        RestoreService.Result result = service.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 거절되지 않고 복원 전 백업까지 만들어 끝까지 복원했다
        assertThat(result.preRestoreFile()).isEqualTo(PRE);
    }

    // 반대 방향도 막아야 한다: 복원이 시작된 뒤 01:00 이 되어 연차 부여가 시작되면 같은 문제가 생긴다(BUG-H4).
    @Test
    @DisplayName("복원하는 동안에는 연차 부여를 새로 시작할 수 없다")
    void grantCannotStartDuringRestore() {
        // given: 복원 도중(마이그레이션 단계)에 연차 부여 시작을 시도해 결과를 적어 둠
        when(migrator.migrate()).thenAnswer(i -> {
            calls.add("job start allowed=" + maintenance.tryStartJob());
            return 1;
        });

        // when: 복원
        service.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 복원 중에는 시작이 거절됐고, 끝난 뒤에는 시작할 수 있다
        assertThat(calls).contains("job start allowed=false");
        assertThat(maintenance.tryStartJob()).as("복원이 끝나면 다시 시작할 수 있다").isTrue();
        maintenance.jobFinished();
    }

    // 실패한 채 점검 모드가 남으면 앱 전체가 503 으로 멈춘다. 되돌릴 파일 이름을 알려 줘야 관리자가 바로 되돌린다.
    @Test
    @DisplayName("복원 중간에 실패하면 점검 모드를 풀고 복원 전 백업을 안내하며 실패를 기록한다")
    void midRestoreFailureEndsMaintenancePointsToBackupAndRecords() {
        // given: psql 이 종료 코드 3과 DB 역할 이름이 든 출력으로 실패
        psqlExit = 3;

        // when & then: BACKUP_RESTORE_FAILED, 안내에는 복원 전 백업 파일 이름만
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_RESTORE_FAILED);
                    assertThat(e.getMessage()).isEqualTo(
                            "복원에 실패했습니다. 복원 전 백업(" + PRE + ")으로 되돌릴 수 있습니다.");
                });
        // then: 점검 모드는 풀렸고, 마이그레이션·복원 완료 안내는 하지 않았다
        assertThat(maintenance.isActive()).isFalse();
        verify(migrator, never()).migrate();
        verify(messenger, never()).restored(anyString(), anyString(), any(), anyString());
        // then: 이벤트 로그에는 종료 코드만. psql 출력(DB 역할·호스트 등)은 서버 로그에만 남긴다(SEC-L13)
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null),
                argThat(d -> d.contains("psql 종료 코드 3") && !d.contains("does not exist") && !d.contains("more")),
                eq(false));
        assertThat(dir.toFile().list()).containsExactly(NAME); // 임시 SQL 파일 정리
    }

    // 2026-11-23 정적 점검 L1: 복원 전 백업 뒤 Flyway 가 실패하면 DB 는 지난해 백업 내용일 수 있어 올해 이벤트 로그 칸이 없다.
    // 예전에는 성공 경로에서만 칸을 확인해, 실패 기록과 그 뒤 기록이 모두 저장되지 않았다. 실패 기록보다 먼저 칸을 확인해야 한다
    @Test
    @DisplayName("복원 뒤 마이그레이션이 실패해도 실패 기록 전에 이벤트 로그 칸을 확인한다")
    void migrationFailureEnsuresAuditPartitionsBeforeRecordingFailure() {
        // given: 덤프는 들어갔지만 Flyway 마이그레이션이 실패
        when(migrator.migrate()).thenThrow(new IllegalStateException("Validate failed"));

        // when & then: 복원 실패, 복원 전 백업으로 되돌릴 수 있다는 안내
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_RESTORE_FAILED));

        // then: 칸 확인 → 실패 기록 순서, 점검 모드는 풀렸다
        InOrder order = inOrder(partitions, audit);
        order.verify(partitions).ensureQuietly();
        order.verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null), anyString(), eq(false));
        assertThat(maintenance.isActive()).isFalse();
    }

    // 파일이 깨졌거나 바뀌었으면 복원 전에 알아야 한다. 확인 단계에서 거절하면 점검 모드·복원 전 백업 비용도 들지 않는다.
    @Test
    @DisplayName("체크섬이 다르면 복원 전 백업도 만들지 않고 거부한다")
    void rejectsChecksumMismatchWithoutPreRestoreBackup() throws Exception {
        // given: 정보 파일을 만든 뒤 백업 파일 내용이 바뀜
        Files.writeString(file, "PGDMP-changed");

        // when & then: BACKUP_CHECKSUM_MISMATCH
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_CHECKSUM_MISMATCH));
        // then: 도구를 하나도 실행하지 않았고, 실패는 감사 기록에 남는다
        assertThat(calls).isEmpty();
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null), anyString(), eq(false));
    }

    // 이 앱이 모르는 마이그레이션이 적용된 표 구조는 앱이 다룰 수 없다. 버전 숫자를 문구에 넣어 원인을 알게 한다.
    @Test
    @DisplayName("더 새 버전에서 만든 백업은 거부한다")
    void rejectsBackupFromNewerVersion() throws Exception {
        // given: 정보 파일의 DB 버전이 10(이 앱은 9)
        when(backups.readInfo(file)).thenReturn(Optional.of(new BackupInfo(NAME, BACKUP_AT.toString(), "auto", "10", 5,
                BackupService.sha256(file))));

        // when & then: BACKUP_NEWER_VERSION, 두 버전을 함께 안내
        assertThatThrownBy(() -> service.check(NAME, Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_NEWER_VERSION);
                    assertThat(e.getMessage()).contains("백업 DB 버전 10, 이 앱 9");
                });
    }

    // 예전에는 지금 DB 버전과 비교해 "더 새 버전"으로 거부했다. 그러면 업그레이드에 실패한 DB 를 되돌릴 수 없었다.
    @Test
    @DisplayName("지금 DB 보다 새 버전이어도 이 앱이 아는 버전이면 복원할 수 있다")
    void restoresNewerThanDbVersionWhenAppKnowsIt() throws Exception {
        // given: 복원 뒤 DB 업그레이드가 실패해 DB 가 7에 머문 상황: 이 앱(9)으로 만든 복원 전 백업으로 되돌릴 수 있어야 한다
        DbVersionSource behind = new DbVersionSource() {
            @Override
            public String current() {
                return "7";
            }

            @Override
            public String latestAvailable() {
                return "9";
            }
        };
        RestoreService rollback = new RestoreService(backups, maintenance, behind, migrator, jdbc,
                mock(DataSource.class), audit, messenger, events, TestCrypto.cipher(), partitions);
        when(backups.readInfo(file)).thenReturn(Optional.of(new BackupInfo(NAME, BACKUP_AT.toString(), "pre-restore",
                "9", 5, BackupService.sha256(file))));

        // when & then: 버전 9 백업이 확인을 통과한다
        assertThat(rollback.check(NAME, Source.BACKUP).dbVersion()).isEqualTo("9");
    }

    /** 마이그레이션 파일 체크섬을 아는 이 앱 버전 "9"(V1 은 111, V2 는 222). */
    private RestoreService serviceWithChecksums() {
        DbVersionSource withChecksums = new DbVersionSource() {
            @Override
            public String current() {
                return "9";
            }

            @Override
            public Map<String, Integer> migrationChecksums() {
                return Map.of("1", 111, "2", 222);
            }
        };
        return new RestoreService(backups, maintenance, withChecksums, migrator, jdbc, mock(DataSource.class), audit,
                messenger, events, TestCrypto.cipher(), partitions);
    }

    // 2026-11-12 점검 M7: 그날 V1__baseline.sql 을 고쳐 그 전 백업은 복원 뒤 Flyway 검증에서 멈춘다. 예전에는 덤프를 다 넣은 뒤에
    // 실패해 DB 는 옛 데이터로 바뀌고 "복원에 실패했습니다"만 나갔다. DB 를 건드리기 전, 복원 전 백업도 뜨기 전에 거절해야 한다
    @Test
    @DisplayName("백업 안의 V1 체크섬이 이 앱과 다르면 복원 전 백업도 복원도 하지 않고 거절한다")
    void rejectsBackupWithDifferentBaselineChecksumBeforeTouchingDb() {
        // given: 이 앱의 V1 체크섬은 111인데 백업 안의 기록은 999(11-12 전 백업), V2 는 같음
        RestoreService checked = serviceWithChecksums();
        when(backups.migrationChecksumsInDump(file)).thenReturn(Map.of("1", 999, "2", 222));

        // when & then: 복원하면 BACKUP_INVALID_FILE, "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다…DB 는 그대로입니다."
        assertThatThrownBy(() -> checked.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).isEqualTo(
                            "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다(DB 기준 구조가 바뀜). DB 는 그대로입니다.");
                });

        // then: 파일 확인(pg_restore --list)까지만 했고 복원 전 백업·복원·마이그레이션은 없다. 점검 모드도 켜지지 않았다
        assertThat(calls).containsExactly("pg_restore --list, maintenance=false");
        verify(backups, never()).backup(Kind.PRE_RESTORE);
        verify(migrator, never()).migrate();
        assertThat(maintenance.isActive()).isFalse();
        // then: 실패는 감사 기록에 같은 이유로 남는다
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null),
                argThat(d -> d.contains("2026-11-12 이전에 만든 백업")), eq(false));
    }

    // 2026-11-20 점검 L3: testenv·다른 서버의 백업(다른 마스터 키)을 복원하면 이름·이메일을 풀 수 없어 시스템 계정까지 누구도
    // 로그인하지 못하고 화면으로 되돌릴 수 없었다. 복원 전 백업도 뜨기 전, DB 를 건드리기 전에 거절해야 한다
    @Test
    @DisplayName("다른 마스터 키로 만든 백업은 복원 전 백업도 복원도 하지 않고 거절한다")
    void rejectsBackupMadeWithOtherMasterKeyBeforeTouchingDb() {
        // given: 백업 안 시스템 계정 이름이 다른 서버의 키로 암호화돼 있다
        FieldCipher otherServer = new FieldCipher(new DataKeys(new CryptoProperties("ff".repeat(32))));
        when(backups.encryptedEmployeeNameInDump(file)).thenReturn(Optional.of(otherServer.encrypt("시스템관리자")));

        // when & then: BACKUP_INVALID_FILE, 그 서버의 master_key 가 있어야 한다는 안내
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).isEqualTo(RestoreService.OTHER_MASTER_KEY)
                            .contains("secrets/master_key").endsWith("DB 는 그대로입니다.");
                });

        // then: 파일 확인까지만 했고 복원 전 백업·복원·마이그레이션은 없다. 점검 모드도 켜지지 않았다
        assertThat(calls).containsExactly("pg_restore --list, maintenance=false");
        verify(backups, never()).backup(Kind.PRE_RESTORE);
        verify(migrator, never()).migrate();
        assertThat(maintenance.isActive()).isFalse();
    }

    // 같은 서버의 백업까지 막으면 평소 복원이 안 된다. 지금 키로 풀리는 백업은 확인을 그대로 통과해야 한다
    @Test
    @DisplayName("지금 마스터 키로 만든 백업은 키 확인을 통과한다")
    void passesBackupMadeWithSameMasterKey() {
        // given: 백업 안 이름이 지금 서버의 키로 암호화돼 있다
        when(backups.encryptedEmployeeNameInDump(file)).thenReturn(Optional.of(TestCrypto.cipher().encrypt("시스템관리자")));

        // when: 복원 전 확인
        RestoreService.Check check = service.check(NAME, Source.BACKUP);

        // then: 거절 없이 확인 결과가 나온다
        assertThat(check.fileName()).isEqualTo(NAME);
    }

    // 2026-11-23 정적 점검 L7: 첫 로그인 변경 전에 만든 백업을 복원하면 문서에 공개된 admin 과 처음 비밀번호가 되살아난다.
    // 아이디 비교는 로그인 때 아이디 변경을 강제하는 기준(대소문자·앞뒤 공백 무시)과 같아야 하고, DB 를 건드리기 전에 막아야 한다
    @Test
    @DisplayName("처음 관리 계정이 남은 백업은 복원 전 백업도 복원도 하지 않고 거절한다")
    void rejectsBackupWithInitialAdminAccountBeforeTouchingDb() {
        // given: 백업 안 관리 전용 계정의 아이디가 지금 키로 암호화된 " Admin "(대소문자·공백만 다른 처음 아이디)
        when(backups.encryptedSystemAccountLoginIdsInDump(file)).thenReturn(List.of(TestCrypto.cipher().encrypt(" Admin ")));

        // when & then: 확인 창(check)과 복원 모두 BACKUP_INVALID_FILE, 처음 계정이 되살아난다는 안내
        assertThatThrownBy(() -> service.check(NAME, Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessage()).isEqualTo(RestoreService.INITIAL_ADMIN_ACCOUNT));
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).isEqualTo(RestoreService.INITIAL_ADMIN_ACCOUNT)
                            .endsWith("DB 는 그대로입니다.");
                });

        // then: 파일 확인까지만 했고 복원 전 백업·복원·마이그레이션은 없다. 점검 모드도 켜지지 않았다
        verify(backups, never()).backup(Kind.PRE_RESTORE);
        verify(migrator, never()).migrate();
        assertThat(maintenance.isActive()).isFalse();
    }

    // 처음 계정 확인이 아이디를 바꾼 뒤의 백업까지 막으면 평소 복원이 안 된다
    @Test
    @DisplayName("관리 계정 아이디를 바꾼 뒤의 백업은 처음 계정 확인을 통과한다")
    void passesBackupAfterInitialAdminAccountChanged() {
        // given: 백업 안 관리 전용 계정의 아이디가 "sysop"(admin 이 아님)
        when(backups.encryptedSystemAccountLoginIdsInDump(file)).thenReturn(List.of(TestCrypto.cipher().encrypt("sysop")));

        // when: 복원
        RestoreService.Result result = service.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 거절 없이 복원된다
        assertThat(result.fileName()).isEqualTo(NAME);
    }

    // 복원 확인 창은 확인 API(check)만 부른다. 거절 이유가 창에 보여야 관리자가 "복원" 을 입력하기 전에 안다
    @Test
    @DisplayName("복원 전 확인에서도 V1 체크섬이 다르면 같은 이유로 거절한다")
    void checkShowsSameReasonForDifferentBaselineChecksum() {
        // given: 백업 안의 V1 체크섬이 다름
        RestoreService checked = serviceWithChecksums();
        when(backups.migrationChecksumsInDump(file)).thenReturn(Map.of("1", 999));

        // when & then: 확인만 해도 같은 안내로 거절
        assertThatThrownBy(() -> checked.check(NAME, Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).startsWith("2026-11-12 이전에 만든 백업이라 복원할 수 없습니다");
                });
    }

    // 지금 앱이 만든 백업(복원 전 백업 포함)은 체크섬이 같다. 확인을 넣었다고 정상 복원이 막히면 안 된다.
    // 이 앱에 없는 버전(V8 등 체크섬을 모르는 것)과 체크섬이 없는 줄은 맞춰 보지 않는다
    @Test
    @DisplayName("백업 안의 체크섬이 이 앱과 같으면 그대로 복원한다")
    void restoresWhenMigrationChecksumsMatch() {
        // given: V1·V2 체크섬이 같고, 백업에는 이 앱이 체크섬을 모르는 V8 기록도 있음
        RestoreService checked = serviceWithChecksums();
        when(backups.migrationChecksumsInDump(file)).thenReturn(Map.of("1", 111, "2", 222, "8", 888));

        // when: 복원
        RestoreService.Result result = checked.restore(NAME, Source.BACKUP, 1L, "관리자");

        // then: 복원 전 백업을 만들고 끝까지 복원했다
        assertThat(result.preRestoreFile()).isEqualTo(PRE);
        verify(backups).backup(Kind.PRE_RESTORE);
        verify(migrator).migrate();
    }

    // V1 이 아닌 마이그레이션이 바뀐 경우(앞으로 같은 실수를 하면)도 DB 를 건드리기 전에 막고, 어느 버전인지 알린다
    @Test
    @DisplayName("V1 이 아닌 마이그레이션 체크섬이 다르면 그 버전을 알려 거절한다")
    void rejectsBackupWithOtherChangedMigrationNamingVersion() {
        // given: V1 은 같고 V2 체크섬만 다름
        RestoreService checked = serviceWithChecksums();
        when(backups.migrationChecksumsInDump(file)).thenReturn(Map.of("1", 111, "2", 5));

        // when & then: 버전 V2 를 적은 안내로 거절
        assertThatThrownBy(() -> checked.check(NAME, Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE);
                    assertThat(e.getMessage()).isEqualTo(
                            "이 앱과 DB 구조 기록(마이그레이션 V2)이 달라 복원할 수 없습니다. DB 는 그대로입니다.");
                });
    }

    // 체크섬을 확인하지 못했는데 확인한 것처럼 보이면 관리자가 깨진 파일을 믿고 복원할 수 있다.
    @Test
    @DisplayName("정보 파일이 없으면 백업 안에서 버전을 읽고 체크섬은 확인하지 않은 것으로 보여 준다")
    void withoutInfoFileReadsVersionFromBackupAndShowsChecksumUnverified() {
        // given: 정보 파일 없음, 덤프 안의 기록은 버전 7
        when(backups.readInfo(file)).thenReturn(Optional.empty());
        when(backups.dbVersionInDump(file)).thenReturn("7");

        // when: 복원 전 확인
        RestoreService.Check check = service.check(NAME, Source.BACKUP);

        // then: 버전 7 → 9, 체크섬 확인 안 함, 종류는 자동 백업
        assertThat(check.dbVersion()).isEqualTo("7");
        assertThat(check.currentVersion()).isEqualTo("9");
        assertThat(check.checksumVerified()).isFalse();
        assertThat(check.kind()).isEqualTo(Kind.AUTO);
    }

    // 덤프 목록(pg_restore --list)조차 읽지 못하는 파일은 복원을 시작하기 전에 거른다.
    @Test
    @DisplayName("깨진 파일은 올바른 백업 파일이 아니다")
    void corruptFileIsNotValidBackup() {
        // given: pg_restore --list 가 실패
        doReturn(new BackupProcessRunner.Result(1, "pg_restore: error: not a valid archive")).when(backups)
                .runTool(argThat(cmd -> cmd != null && cmd.contains("--list")), anyMap(), any(Duration.class));

        // when & then: BACKUP_INVALID_FILE
        assertThatThrownBy(() -> service.check(NAME, Source.BACKUP))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE));
    }

    // 되돌릴 길(복원 전 백업) 없이 DB 를 덮어쓰면 안 된다. 우리가 쓴 실패 문구(디스크 부족 등)는 그대로 보여 준다.
    // 복원 전 백업은 점검 모드를 켠 뒤에 뜬다(그 사이 저장된 것도 백업에 남게). 실패하면 점검 모드를 꼭 꺼야 앱이 다시 열린다.
    @Test
    @DisplayName("복원 전 백업이 실패하면 복원하지 않고 점검 모드를 끈다")
    void preRestoreBackupFailureSkipsRestoreAndEndsMaintenance() {
        // given: 복원 전 백업(점검 모드 중)이 "디스크 부족"으로 실패
        doAnswer(i -> {
            calls.add("pre-restore backup, maintenance=" + maintenance.isActive());
            throw new BusinessException(ErrorCode.BACKUP_FAILED, "디스크 부족");
        }).when(backups).backup(Kind.PRE_RESTORE);

        // when & then: BACKUP_RESTORE_FAILED, "복원 전 백업에 실패해 복원하지 않았습니다" 와 원인
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_RESTORE_FAILED);
                    assertThat(e.getMessage()).contains("복원 전 백업에 실패해 복원하지 않았습니다").contains("디스크 부족");
                });
        // then: 점검 모드에서 복원 전 백업까지만 하고 복원 도구·마이그레이션은 없다, 점검 모드는 꺼졌고 감사 기록은 남는다
        assertThat(calls).containsExactly("pg_restore --list, maintenance=false", "pre-restore backup, maintenance=true");
        verify(migrator, never()).migrate();
        assertThat(maintenance.isActive()).isFalse();
        // then: DB 를 건드리지 않았으니 이벤트 로그 칸도 확인하지 않는다
        verify(partitions, never()).ensureQuietly();
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null), anyString(), anyBoolean());
    }

    // 라이브러리 오류 원문에는 서버 경로가 들어 있어 화면에 내보내지 않는다(SEC-L23 후속). 대신 관리자만 보는 감사 기록에는 남긴다.
    @Test
    @DisplayName("복원 전 백업에서 예상하지 못한 오류가 나면 화면에는 일반 문구를 감사 기록에는 원인을 남긴다")
    void unexpectedPreRestoreBackupErrorShowsGenericMessageAndAuditsCause() {
        // given: 서버 경로가 든 예상 못 한 예외로 복원 전 백업 실패
        doThrow(new IllegalStateException("C:\\app\\backups\\pre_restore.dump (액세스가 거부되었습니다)"))
                .when(backups).backup(Kind.PRE_RESTORE);

        // when & then: 화면 문구는 일반 안내뿐이고 경로가 없다
        assertThatThrownBy(() -> service.restore(NAME, Source.BACKUP, 1L, "관리자"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_RESTORE_FAILED);
                    assertThat(e.getMessage())
                            .isEqualTo("복원하지 않았습니다(DB 는 그대로입니다). 자세한 내용은 서버 로그를 확인하세요.")
                            .doesNotContain("C:\\app");
                });
        verify(migrator, never()).migrate();
        // then: 관리자가 원인을 봐야 하므로 감사 기록에는 원문 그대로(사용자 결정 2026-10-20)
        verify(audit).record(eq(1L), eq("관리자"), eq("restore"), eq("backups"), eq(null),
                argThat(detail -> detail.contains("C:\\app\\backups\\pre_restore.dump")), eq(false));
    }

    // source 값은 URL 파라미터로 들어온다. 정해진 값(backup·import)만 받고 경로처럼 생긴 값은 거부해야 한다.
    @Test
    @DisplayName("가져온 파일은 import 폴더에서 찾는다")
    void importedFileIsFoundInImportFolder() {
        // given: import 폴더에서 찾은 가져온 파일
        when(backups.resolveImport("old.dump")).thenReturn(file);
        when(backups.describe(file, true)).thenReturn(Optional.of(new BackupFile("old.dump", BACKUP_AT, 5, Kind.IMPORTED)));

        // when & then: IMPORT 로 확인하면 가져온 파일 종류, "import"·없음은 각각 IMPORT·BACKUP, "../etc" 는 거부
        assertThat(service.check("old.dump", Source.IMPORT).kind()).isEqualTo(Kind.IMPORTED);
        assertThat(Source.of("import")).isEqualTo(Source.IMPORT);
        assertThat(Source.of(null)).isEqualTo(Source.BACKUP);
        assertThatThrownBy(() -> Source.of("../etc")).isInstanceOf(BusinessException.class);
    }
}
