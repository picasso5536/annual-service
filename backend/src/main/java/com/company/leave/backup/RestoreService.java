package com.company.leave.backup;

import com.company.leave.audit.AuditLogPartitions;
import com.company.leave.audit.AuditService;
import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.common.crypto.FieldCipher;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 백업 복원(데이터 불러오기). 시스템 관리자만, 서버에서 한 번에 처리한다.
 * <ol>
 *   <li>확인: 체크섬(정보 파일이 있으면), pg_restore --list, DB 버전(백업이 더 새 버전이면 거부), 백업 안의 마이그레이션
 *       체크섬(지금 앱 파일과 다르면 거부: 2026-11-12 전 백업), 마스터 키(백업 안 암호화된 이름을 지금 키로 풀어 보고
 *       안 풀리면 거부: 2026-11-20 점검 L3), 처음 관리 계정(관리 전용 계정의 아이디가 아직 admin)이 남은 백업이면
 *       거부(2026-11-23 정적 점검 L7)</li>
 *   <li>복원 전 백업(pre-restore). 실패하면 복원하지 않는다</li>
 *   <li>점검 모드: 다른 API 는 503, 자동 작업은 건너뜀. 처리 중인 요청이 끝나기를 잠깐 기다린다</li>
 *   <li>한 트랜잭션으로 "모든 표 지우기 → 백업 내용 넣기"(psql --single-transaction). 중간에 실패하면 전부 되돌아가
 *       반만 복원된 상태가 생기지 않는다. pg_restore --clean 은 백업에 없는 표(백업 뒤에 생긴 표)를 남겨 버전이 낮은
 *       백업을 복원한 뒤 마이그레이션이 실패하므로 쓰지 않는다</li>
 *   <li>Flyway migrate 로 지금 앱 버전까지 올림, 이벤트 로그 올해·내년 칸 만들기(지난해 백업에는 올해 칸이 없을 수 있다),
 *       DB 연결 새로 받기, 모든 로그인 세션 삭제</li>
 *   <li>점검 모드 해제 → 감사 로그(복원으로 되돌아간 뒤 새로 씀, 실패도 기록) → 관리자 알림·메일</li>
 * </ol>
 * 복원할 파일을 읽는 곳은 {@link #openForRestore(Path)} 하나로 모아 두었다(다음 단계 암호화 대비).
 */
@Service
public class RestoreService {

    private static final Logger log = LoggerFactory.getLogger(RestoreService.class);

    /** 화면에서 직접 입력해야 하는 확인 문구. */
    public static final String CONFIRM = "복원";
    static final Duration RESTORE_TIMEOUT = Duration.ofMinutes(30);
    static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(30);
    /** 실행 중인 연차 부여·공휴일 동기화를 기다리는 시간. 보통 몇 초면 끝난다 */
    static final Duration JOB_WAIT = Duration.ofMinutes(1);
    private static final Duration CHECK_TIMEOUT = Duration.ofMinutes(2);
    /** 복원 첫 단계: 지금 표를 모두 지운다(같은 트랜잭션). 다른 연결이 표를 붙잡고 있으면 오래 기다리지 않고 실패한다. */
    static final String RESET_SQL = """
            SET lock_timeout = '60s';
            DROP SCHEMA public CASCADE;
            CREATE SCHEMA public;
            """;

    /** 2026-11-12 에 고친 기준 마이그레이션(V1__baseline.sql) 버전. */
    static final String BASELINE_VERSION = "1";
    /** V1 체크섬이 다른 백업(2026-11-12 전에 만든 것)을 거절하는 안내. */
    static final String BEFORE_BASELINE_CHANGE =
            "2026-11-12 이전에 만든 백업이라 복원할 수 없습니다(DB 기준 구조가 바뀜). DB 는 그대로입니다.";
    /** 다른 마스터 키로 만든 백업을 거절하는 안내(2026-11-20 점검 L3). */
    static final String OTHER_MASTER_KEY =
            "다른 서버(다른 마스터 키)에서 만든 백업이라 복원할 수 없습니다. 이 백업을 쓰려면 그 서버의 secrets/master_key 가 "
                    + "이 서버에 있어야 합니다. DB 는 그대로입니다.";
    /** 처음 관리 계정이 남은 백업을 거절하는 안내(2026-11-23 정적 점검 L7). */
    static final String INITIAL_ADMIN_ACCOUNT =
            "처음 관리 계정을 바꾸기 전에 만든 백업이라 복원할 수 없습니다. 복원하면 처음 계정이 되살아나 누구나 로그인할 수 "
                    + "있게 됩니다. DB 는 그대로입니다.";

    /** 복원할 파일 위치: 백업 폴더 / import 폴더(서버 관리자가 넣은 외부 파일). */
    public enum Source {
        BACKUP, IMPORT;

        public static Source of(String value) {
            if (value == null || value.isBlank() || "backup".equalsIgnoreCase(value)) {
                return BACKUP;
            }
            if ("import".equalsIgnoreCase(value)) {
                return IMPORT;
            }
            throw new BusinessException(ErrorCode.BACKUP_INVALID_NAME);
        }
    }

    /**
     * 복원 전 확인 결과(확인 창에 보여 줌).
     *
     * @param dbVersion        백업의 DB 버전
     * @param currentVersion   지금 앱 DB 버전
     * @param checksumVerified 정보 파일의 체크섬과 맞춰 봤는지(정보 파일이 없으면 false)
     */
    public record Check(String fileName, Source source, Kind kind, LocalDateTime createdAt, long size,
                        String dbVersion, String currentVersion, boolean checksumVerified) {
    }

    /** @param preRestoreFile 복원 직전 상태의 백업(되돌릴 때 씀) */
    public record Result(String fileName, String preRestoreFile, String fromVersion, String toVersion,
                         int migrationsApplied, int sessionsCleared) {
    }

    /** 복원이 끝났음(자동 백업 설정처럼 DB 에서 읽어 둔 것을 다시 읽게 한다). */
    public record Restored(String fileName) {
    }

    private final BackupService backups;
    private final MaintenanceMode maintenance;
    private final DbVersionSource dbVersion;
    private final SchemaMigrator migrator;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final AuditService audit;
    private final BackupMessenger messenger;
    private final ApplicationEventPublisher events;
    private final FieldCipher cipher;
    private final AuditLogPartitions auditPartitions;
    private final AtomicBoolean restoring = new AtomicBoolean();
    /** 테스트에서 줄인다 */
    Duration jobWait = JOB_WAIT;

    public RestoreService(BackupService backups, MaintenanceMode maintenance, DbVersionSource dbVersion,
                          SchemaMigrator migrator, JdbcTemplate jdbc, DataSource dataSource, AuditService audit,
                          BackupMessenger messenger, ApplicationEventPublisher events, FieldCipher cipher,
                          AuditLogPartitions auditPartitions) {
        this.backups = backups;
        this.maintenance = maintenance;
        this.dbVersion = dbVersion;
        this.migrator = migrator;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.audit = audit;
        this.messenger = messenger;
        this.events = events;
        this.cipher = cipher;
        this.auditPartitions = auditPartitions;
    }

    /** 복원 전 확인만 한다(확인 창). 문제가 있으면 그 이유로 예외. */
    public Check check(String fileName, Source source) {
        return verify(resolve(fileName, source), source);
    }

    /**
     * 복원. 끝나면 모든 세션이 지워지므로 화면은 로그인 화면으로 보낸다.
     *
     * @throws BusinessException 확인 실패(체크섬·파일·버전), 복원 전 백업 실패, 복원 실패(DB 는 그대로)
     */
    public Result restore(String fileName, Source source, Long actorId, String actorName) {
        if (!restoring.compareAndSet(false, true)) {
            throw new BusinessException(ErrorCode.BACKUP_IN_PROGRESS, "복원이 진행 중입니다.");
        }
        try {
            return doRestore(fileName, source, actorId, actorName);
        } finally {
            restoring.set(false);
        }
    }

    private Result doRestore(String fileName, Source source, Long actorId, String actorName) {
        Check check;
        try {
            check = verify(resolve(fileName, source), source);
        } catch (BusinessException ex) {
            recordAudit(actorId, actorName, false, describe(fileName, source, null, null) + " | " + ex.getMessage());
            throw ex;
        }

        if (!maintenance.begin()) {
            throw new BusinessException(ErrorCode.BACKUP_IN_PROGRESS, "복원이 진행 중입니다.");
        }
        BackupFile pre = null;
        RuntimeException failure = null;
        int migrations = 0;
        int sessions = 0;
        try {
            // 점검 모드로 새 요청을 막고 처리 중인 요청이 끝난 다음에 복원 전 백업을 뜬다:
            // 그 사이에 저장된 것도 복원 전 백업에 남아 "되돌리기"로 살릴 수 있다
            awaitDataJobs();
            drain();
            pre = preRestoreBackup();
            apply(openForRestore(resolve(fileName, source)));
            migrations = migrator.migrate();
            // 백업을 만든 해의 칸까지만 있을 수 있다. 칸이 없으면 아래 복원 기록부터 저장되지 않는다(실패해도 복원은 성공으로 둔다)
            auditPartitions.ensureQuietly();
            evictConnections();
            sessions = clearSessions();
        } catch (RuntimeException ex) {
            failure = ex;
            if (pre != null) {
                // 복원 전 백업 뒤에 실패하면(Flyway 실패 등) DB 가 백업 내용으로 바뀌었을 수 있다. 칸이 없는 채로 두면 아래 실패
                // 기록과 그 뒤 로그인 기록이 저장되지 않으므로 여기서도 칸을 확인한다. 점검 모드가 풀리기 전, 실패 기록을 쓰기 전이다
                // (2026-11-23 정적 점검 L1). 이미 있으면 아무것도 하지 않고, 실패해도 던지지 않는다
                auditPartitions.ensureQuietly();
            }
        } finally {
            maintenance.end();
        }

        if (pre == null) {
            // 복원 전 백업을 못 떠서 복원하지 않았다(DB 는 그대로)
            // 감사 기록에는 원인을 그대로(관리자가 원인을 봐야 함). 화면에는 우리가 쓴 문구만: 예상 못 한 오류의 원문(경로·SQL 등)은
            // 서버 로그로(자동 작업 L23 과 같은 기준)
            recordAudit(actorId, actorName, false, describe(fileName, source, check, null) + " | " + brief(failure));
            if (failure instanceof BusinessException business) {
                throw business;
            }
            log.error("[복원] 복원 전 단계에서 예상하지 못한 오류: {}", fileName, failure);
            throw new BusinessException(ErrorCode.BACKUP_RESTORE_FAILED,
                    "복원하지 않았습니다(DB 는 그대로입니다). 자세한 내용은 서버 로그를 확인하세요.");
        }
        String detail = describe(fileName, source, check, pre.fileName());
        if (failure != null) {
            log.error("[복원] 실패: {} (복원 전 백업 {})", fileName, pre.fileName(), failure);
            recordAudit(actorId, actorName, false, detail + " | " + brief(failure));
            throw new BusinessException(ErrorCode.BACKUP_RESTORE_FAILED,
                    "복원에 실패했습니다. 복원 전 백업(" + pre.fileName() + ")으로 되돌릴 수 있습니다.");
        }
        String toVersion = dbVersion.current();
        log.info("[복원] 완료: {} (DB 버전 {} → {}, 마이그레이션 {}개, 세션 {}개 삭제, 복원 전 백업 {})",
                fileName, check.dbVersion(), toVersion, migrations, sessions, pre.fileName());
        // 감사 로그 표도 복원으로 되돌아갔으므로 복원 기록은 지금 새로 쓴다
        recordAudit(actorId, actorName, true, detail);
        events.publishEvent(new Restored(fileName));
        try {
            messenger.restored(actorName, fileName, check.createdAt(), pre.fileName());
        } catch (RuntimeException ex) {
            log.warn("[복원] 완료 알림 실패: {}", ex.getMessage());
        }
        return new Result(fileName, pre.fileName(), check.dbVersion(), toVersion, migrations, sessions);
    }

    private Path resolve(String fileName, Source source) {
        return source == Source.IMPORT ? backups.resolveImport(fileName) : backups.resolve(fileName);
    }

    /**
     * 복원할 파일을 pg_restore 가 읽을 수 있는 형태로 연다. 복원에서 파일을 읽는 곳은 여기 하나다.
     * 지금은 그대로 돌려주고, 다음 단계(암호화)에서 복호화한 임시 파일을 돌려주게 바꾼다.
     */
    Path openForRestore(Path file) {
        return file;
    }

    /** 체크섬(정보 파일이 있으면) → 정상 백업 파일인지(pg_restore --list) → DB 버전. */
    private Check verify(Path file, Source source) {
        BackupFile meta = backups.describe(file, source == Source.IMPORT)
                .orElseThrow(() -> new BusinessException(ErrorCode.BACKUP_NOT_FOUND));
        Optional<BackupInfo> info = backups.readInfo(file);
        boolean checksumVerified = false;
        if (info.isPresent() && StringUtils.hasText(info.get().sha256())) {
            String actual;
            try {
                actual = BackupService.sha256(file);
            } catch (IOException e) {
                throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE);
            }
            if (!info.get().sha256().equalsIgnoreCase(actual)) {
                throw new BusinessException(ErrorCode.BACKUP_CHECKSUM_MISMATCH);
            }
            checksumVerified = true;
        }
        Path readable = openForRestore(file);
        BackupProcessRunner.Result list = backups.runTool(List.of(backups.tool("pg_restore"), "--list",
                readable.toString()), Map.of(), CHECK_TIMEOUT);
        if (list.exitCode() != 0) {
            log.warn("[복원] 올바른 백업 파일이 아님: {} ({})", file.getFileName(), backups.forLog(list.output()));
            throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE);
        }
        String version = info.map(BackupInfo::dbVersion).filter(StringUtils::hasText)
                .orElseGet(() -> backups.dbVersionInDump(readable));
        if (version == null) {
            throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE,
                    "연차관리 앱의 백업이 아닙니다(백업 안에 DB 버전 기록이 없습니다).");
        }
        String current = dbVersion.current();
        // 지금 DB 가 아니라 이 앱이 아는 최신 버전과 비교한다: 복원 뒤 DB 업그레이드가 실패해 DB 가 옛 버전에
        // 머물러도, 이 앱으로 만든 복원 전 백업으로 되돌릴 수 있어야 한다
        String supported = dbVersion.latestAvailable();
        String limit = supported != null ? supported : current;
        if (limit != null && DbVersionSource.compare(version, limit) > 0) {
            throw new BusinessException(ErrorCode.BACKUP_NEWER_VERSION,
                    "이 백업은 더 새 버전의 앱에서 만들어졌습니다(백업 DB 버전 " + version + ", 이 앱 " + limit
                            + "). 앱을 먼저 업데이트하세요.");
        }
        rejectChangedMigrations(file, readable);
        rejectOtherMasterKey(file, readable);
        rejectInitialAdminAccount(file, readable);
        return new Check(file.getFileName().toString(), source, meta.kind(), meta.createdAt(), meta.size(), version,
                current, checksumVerified);
    }

    /**
     * 백업 안의 마이그레이션 체크섬이 지금 앱의 마이그레이션 파일과 다르면 DB 를 건드리기 전에 거절한다(2026-11-12 점검 M7).
     * 복원은 "덤프 넣기 → Flyway migrate" 순서라, 그대로 진행하면 DB 는 이미 백업 데이터로 바뀐 뒤 migrate 의 검증에서
     * 실패하고(세션 삭제·연결 새로 받기도 건너뜀) 다음 재시작도 같은 검증에 걸린다. 11-12 에 V1__baseline.sql 을 고쳐
     * 그 전 백업은 모두 여기에 걸린다(사용자 결정: 옛 백업은 복원 불가, docs/decisions/2026-11-12-initial-admin-account.md).
     * 체크섬이 없는 줄(Baseline·자바 마이그레이션)과 이 앱에 없는 버전은 맞춰 보지 않는다.
     */
    private void rejectChangedMigrations(Path file, Path readable) {
        Map<String, Integer> app = dbVersion.migrationChecksums();
        if (app.isEmpty()) {
            return;
        }
        Map<String, Integer> inBackup = backups.migrationChecksumsInDump(readable);
        List<String> changed = inBackup.entrySet().stream()
                .filter(e -> app.containsKey(e.getKey()) && !app.get(e.getKey()).equals(e.getValue()))
                .map(Map.Entry::getKey)
                .sorted(DbVersionSource::compare)
                .toList();
        if (changed.isEmpty()) {
            return;
        }
        log.warn("[복원] 백업의 마이그레이션 체크섬이 이 앱과 다름: {} (버전 {})", file.getFileName(), changed);
        if (changed.contains(BASELINE_VERSION)) {
            throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE, BEFORE_BASELINE_CHANGE);
        }
        throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE, "이 앱과 DB 구조 기록(마이그레이션 V"
                + String.join(", V", changed) + ")이 달라 복원할 수 없습니다. DB 는 그대로입니다.");
    }

    /**
     * 다른 마스터 키로 만든 백업이면 DB 를 건드리기 전에 거절한다(2026-11-20 점검 L3). 그대로 복원하면 이름·이메일을 풀 수
     * 없고 이메일 지문도 맞지 않아 시스템 계정까지 누구도 로그인하지 못하고, 화면으로 되돌릴 수 없다. 백업 안의 암호화된 이름
     * 하나를 지금 키로 풀어 본다. 꺼낼 값이 없으면(암호화 전 버전의 백업, 직원 표를 못 꺼냄) 막지 않는다. 키를 바꾸는 기능을
     * 만들면 여기서 옛 키로도 풀어 봐야 한다.
     */
    private void rejectOtherMasterKey(Path file, Path readable) {
        Optional<String> sample = backups.encryptedEmployeeNameInDump(readable);
        if (sample.isEmpty()) {
            return;
        }
        try {
            cipher.decrypt(sample.get());
        } catch (IllegalStateException e) {
            log.warn("[복원] 백업이 다른 마스터 키로 만들어짐: {}", file.getFileName());
            throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE, OTHER_MASTER_KEY);
        }
    }

    /**
     * 처음 관리 계정이 남은 백업이면 DB 를 건드리기 전에 거절한다(2026-11-23 정적 점검 L7). 첫 로그인에서 아이디·비밀번호를
     * 바꾸기 전에 만든 백업에는 관리 전용 계정이 아이디 admin 과 문서에 공개된 처음 비밀번호로 남아 있어, 복원하면 누구나 그
     * 계정으로 들어올 수 있다. 판단 기준은 {@link Employee#isInitialSystemLoginId}(로그인 때 아이디 변경을 강제하는 것과 같다).
     * 백업 안 아이디는 암호문이라 지금 마스터 키로 푼다(다른 키 백업은 바로 앞 확인에서 거절됨). 암호화된 아이디를 찾지 못하거나
     * 풀지 못하면 확인을 건너뛴다(마스터 키 확인과 같은 정책: 확실할 때만 막는다). 아이디는 로그에 남기지 않는다.
     */
    private void rejectInitialAdminAccount(Path file, Path readable) {
        for (String stored : backups.encryptedSystemAccountLoginIdsInDump(readable)) {
            String loginId;
            try {
                loginId = cipher.decrypt(stored);
            } catch (IllegalStateException e) {
                continue;
            }
            if (Employee.isInitialSystemLoginId(loginId)) {
                log.warn("[복원] 처음 관리 계정이 남은 백업이라 거절: {}", file.getFileName());
                throw new BusinessException(ErrorCode.BACKUP_INVALID_FILE, INITIAL_ADMIN_ACCOUNT);
            }
        }
    }

    private BackupFile preRestoreBackup() {
        try {
            return backups.backup(Kind.PRE_RESTORE);
        } catch (BusinessException ex) {
            // BackupService 의 실패 문구는 모두 우리가 쓴 것(L13 이후 pg_dump 원문은 로그에만)이라 덧붙여 알린다.
            // 그 밖의 예외는 doRestore 에서 화면에는 일반 문구, 감사 기록에는 원문으로 남긴다
            throw new BusinessException(ErrorCode.BACKUP_RESTORE_FAILED,
                    "복원 전 백업에 실패해 복원하지 않았습니다. " + ex.getMessage());
        }
    }

    /**
     * 연차 부여·공휴일 동기화가 돌고 있으면 끝나기를 기다린다(점검을 켠 뒤라 새로 시작하지는 못한다).
     * 시간 안에 안 끝나면 복원하지 않는다: 그대로 진행하면 작업이 복원 전에 읽은 직원·정책으로 복원된 DB 에 계속 쓴다
     * (2026-10-21 오류 분석 H4). API 요청 대기({@link #drain})와 달리 넘겨서 진행하지 않는다.
     */
    private void awaitDataJobs() {
        try {
            if (!maintenance.awaitJobsIdle(jobWait)) {
                throw new BusinessException(ErrorCode.BACKUP_IN_PROGRESS,
                        "자동 작업(연차 부여·공휴일 동기화)이 실행 중이라 복원하지 않았습니다. 잠시 뒤 다시 시도해 주세요.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("복원이 중단되었습니다.", e);
        }
    }

    /** 처리 중인 다른 요청이 끝나기를 잠깐 기다린다(복원 요청 자신 1개 제외). 넘기면 그대로 진행한다. */
    private void drain() {
        try {
            if (!maintenance.awaitIdle(1, DRAIN_TIMEOUT)) {
                log.warn("[복원] 처리 중인 요청이 {}초 안에 끝나지 않아 그대로 진행합니다.", DRAIN_TIMEOUT.toSeconds());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("복원이 중단되었습니다.", e);
        }
    }

    /** 한 트랜잭션으로 "모든 표 지우기 → 백업 내용 넣기". 실패하면 psql 이 전부 되돌린다. */
    private void apply(Path readable) {
        Path work = backups.workDir();
        String stamp = String.valueOf(System.currentTimeMillis());
        Path reset = work.resolve(".restore-" + stamp + "-reset.sql.tmp");
        Path sql = work.resolve(".restore-" + stamp + "-data.sql.tmp");
        try {
            Files.writeString(reset, RESET_SQL);
            BackupProcessRunner.Result toSql = backups.runTool(List.of(backups.tool("pg_restore"), "--no-owner",
                    "-f", sql.toString(), readable.toString()), Map.of(), RESTORE_TIMEOUT);
            if (toSql.exitCode() != 0) {
                // 도구 출력은 서버 로그에만(이벤트 로그·화면에는 종료 코드만, 보안 점검 L13)
                log.warn("[복원] pg_restore 실패(종료 코드 {}): {}", toSql.exitCode(), backups.forLog(toSql.output()));
                throw new IllegalStateException("pg_restore 종료 코드 " + toSql.exitCode());
            }
            List<String> psql = new ArrayList<>(List.of(backups.tool("psql"), "-X", "-q", "-v", "ON_ERROR_STOP=1",
                    "--single-transaction"));
            psql.addAll(backups.connectionArgs());
            psql.addAll(List.of("-f", reset.toString(), "-f", sql.toString()));
            BackupProcessRunner.Result applied = backups.runTool(psql, backups.passwordEnv(), RESTORE_TIMEOUT);
            if (applied.exitCode() != 0) {
                log.warn("[복원] psql 실패(종료 코드 {}): {}", applied.exitCode(), backups.forLog(applied.output()));
                throw new IllegalStateException("psql 종료 코드 " + applied.exitCode());
            }
        } catch (IOException e) {
            throw new IllegalStateException("복원 임시 파일을 만들 수 없습니다(백업 폴더의 남은 공간과 권한 확인).", e);
        } finally {
            deleteQuietly(reset);
            deleteQuietly(sql);
        }
    }

    /** 표를 새로 만들었으니 연결 풀의 기존 연결(준비해 둔 쿼리)을 버리고 새로 받게 한다. */
    private void evictConnections() {
        if (dataSource instanceof HikariDataSource hikari) {
            HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
            if (pool != null) {
                pool.softEvictConnections();
            }
        }
    }

    /** 모든 로그인 세션 삭제(복원한 관리자 본인 포함). 복원된 직원·권한 기준으로 다시 로그인하게 한다. */
    private int clearSessions() {
        return jdbc.update("DELETE FROM spring_session");
    }

    private void recordAudit(Long actorId, String actorName, boolean success, String detail) {
        try {
            audit.record(actorId, actorName, "restore", "backups", null,
                    detail.length() > 1000 ? detail.substring(0, 1000) : detail, success);
        } catch (RuntimeException ex) {
            log.warn("[복원] 감사 로그 기록 실패: {}", ex.getMessage());
        }
    }

    private static String describe(String fileName, Source source, Check check, String preRestoreFile) {
        StringBuilder sb = new StringBuilder("파일: ").append(fileName);
        if (source == Source.IMPORT) {
            sb.append("(가져온 파일)");
        }
        if (check != null) {
            sb.append(" · 백업 시점 ").append(check.createdAt())
                    .append(" · DB 버전 ").append(check.dbVersion()).append(" → ").append(check.currentVersion());
        }
        if (preRestoreFile != null) {
            sb.append(" · 복원 전 백업: ").append(preRestoreFile);
        }
        return sb.toString();
    }

    /** 이벤트 로그에는 오류 첫 줄만(자세한 내용은 서버 로그). */
    private static String brief(RuntimeException ex) {
        String m = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage().strip();
        String first = m.lines().findFirst().orElse(m);
        return first.length() > 200 ? first.substring(0, 200) : first;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("[복원] 임시 파일 삭제 실패: {}", path);
        }
    }
}
