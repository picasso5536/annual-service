package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import com.company.leave.backup.BackupDtos.Overview;
import com.company.leave.backup.BackupService.DbTarget;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 백업: 파일 이름 검증, pg_dump 실행·실패 처리, 동시 실행 거부, 목록. pg_dump 는 가짜로 바꿔 실행하지 않는다.
 *
 * <p>지키는 규칙: 백업 폴더 바로 아래의 정해진 이름만 다룬다(경로 조작 방지), .tmp 로 쓴 뒤 이름을 바꾼다(미완성 파일이
 * 목록에 보이지 않게), 세션 표는 내용을 빼고, DB 비밀번호는 환경변수로 넘기고, 실패 안내에 도구 출력을 싣지 않는다(SEC-L13).
 * 근거: {@code BackupService} 클래스 주석, docs/developer/developer-reference.html 10-2장.
 */
@DisplayName("백업 서비스")
class BackupServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Clock CLOCK =
            Clock.fixed(ZonedDateTime.of(2026, 10, 8, 9, 30, 0, 0, SEOUL).toInstant(), SEOUL);
    private static final DbTarget DB = new DbTarget("localhost", 5432, "annual_leave", "leave", "secret-pw");
    private static final String NAME = "annual_leave_20261008_093000_manual.dump";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final String INFO = "annual_leave_20261008_093000_manual.json";

    @TempDir
    Path dir;

    /** 가짜 pg_dump: -f 로 받은 파일에 내용을 쓰고 정해진 종료 코드를 돌려준다. */
    private static class FakeRunner extends BackupProcessRunner {
        final int exitCode;
        final String output;
        List<String> command;
        Map<String, String> env;

        FakeRunner(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }

        @Override
        public Result run(List<String> command, Map<String, String> env, Duration timeout)
                throws IOException, InterruptedException, TimeoutException {
            this.command = command;
            this.env = env;
            beforeWrite();
            String out = command.get(command.indexOf("-f") + 1);
            if (!out.equals("-")) {
                Files.writeString(Path.of(out), "PGDMP");
            }
            return new Result(exitCode, output);
        }

        void beforeWrite() throws InterruptedException {
        }
    }

    /** 임시 폴더를 백업 폴더로, 시각은 2026-10-08 09:30, 앱이 아는 DB 버전은 "9" 인 서비스를 만든다. */
    private BackupService service(BackupProcessRunner runner) {
        return new BackupService(new BackupProperties(dir.toString(), ""), runner, DB, CLOCK, () -> "9", JSON);
    }

    /** 폴더 바로 아래에 있는 파일·폴더 이름. */
    private static List<String> namesIn(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).toList();
        }
    }

    // 내려받기·복원은 이름으로 파일을 찾는다. 거부 규칙만 있고 정상 이름을 못 찾으면 기능이 멈춘다.
    @Test
    @DisplayName("정상 이름은 백업 폴더 안의 파일로 찾는다")
    void resolvesValidNameToFileInBackupFolder() throws IOException {
        // given: 백업 폴더에 정상 이름의 파일
        Files.writeString(dir.resolve(NAME), "PGDMP");

        // when & then: 그 파일의 절대 경로를 돌려준다
        assertThat(service(new FakeRunner(0, "")).resolve(NAME)).isEqualTo(dir.resolve(NAME).toAbsolutePath());
    }

    // 파일 이름은 URL 로 들어온다. "../" 등으로 백업 폴더 밖 파일(설정·비밀 파일)을 내려받거나 지우지 못하게 한다.
    @Test
    @DisplayName("경로를 벗어나거나 형식이 다른 이름은 거부한다")
    void rejectsNamesEscapingPathOrWithWrongFormat() {
        BackupService service = service(new FakeRunner(0, ""));
        // when & then: 상위 폴더(/·\), 하위 폴더, 다른 확장자, 진행 중 .tmp, 없는 종류, 빈 이름 모두 BACKUP_INVALID_NAME
        for (String bad : List.of("../x.dump", "..\\x.dump", "x.dump", "annual_leave_20261008_093000_manual.sql",
                "annual_leave_20261008_093000_manual.dump.tmp", "sub/" + NAME, "../" + NAME,
                "annual_leave_20261008_093000_other.dump", "")) {
            assertThatThrownBy(() -> service.resolve(bad))
                    .as(bad)
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_NAME));
        }
    }

    // 이름 형식 오류(400)와 없는 파일(404)을 구분해야 화면이 맞는 안내를 띄운다.
    @Test
    @DisplayName("형식은 맞지만 없는 파일은 찾을 수 없다")
    void cannotFindMissingFileWithValidName() {
        // when & then: 빈 폴더에서 정상 이름을 찾으면 BACKUP_NOT_FOUND
        assertThatThrownBy(() -> service(new FakeRunner(0, "")).resolve(NAME))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_NOT_FOUND));
    }

    // 처음부터 정식 이름으로 쓰면 덤프 도중 목록에 미완성 파일이 보이고, 그 파일로 복원할 수도 있다.
    @Test
    @DisplayName("백업하면 임시 이름으로 쓴 뒤 정해진 이름으로 바꾼다")
    void backupWritesTempFileThenRenames() throws IOException {
        // given: 성공하는 가짜 pg_dump
        FakeRunner runner = new FakeRunner(0, "");

        // when: 수동 백업
        BackupFile file = service(runner).backup(Kind.MANUAL);

        // then: 지금 시각이 든 정식 이름·종류·크기, 폴더에는 백업·정보 파일·import 폴더만, pg_dump 는 .tmp 에 썼다
        assertThat(file.fileName()).isEqualTo(NAME);
        assertThat(file.createdAt()).isEqualTo(LocalDateTime.of(2026, 10, 8, 9, 30, 0));
        assertThat(file.kind()).isEqualTo(Kind.MANUAL);
        assertThat(file.size()).isEqualTo(5);
        assertThat(namesIn(dir)).containsExactlyInAnyOrder(NAME, INFO, BackupService.IMPORT_DIR);
        assertThat(runner.command.get(runner.command.indexOf("-f") + 1)).endsWith(NAME + ".tmp");
    }

    // 세션 내용을 백업하면 복원했을 때 예전 로그인이 살아난다. 명령 인자의 비밀번호는 서버의 프로세스 목록에 보인다.
    @Test
    @DisplayName("세션 데이터는 빼고 비밀번호는 명령 인자가 아닌 환경변수로 넘긴다")
    void excludesSessionDataAndPassesPasswordViaEnvironment() {
        // given: 성공하는 가짜 pg_dump
        FakeRunner runner = new FakeRunner(0, "");

        // when: 수동 백업
        service(runner).backup(Kind.MANUAL);

        // then: 세션 두 표는 데이터 제외, 접속 정보는 인자로, 비밀번호는 인자에 없고 PGPASSWORD 로만
        assertThat(runner.command).contains("-Fc", "-w",
                "--exclude-table-data=spring_session", "--exclude-table-data=spring_session_attributes",
                "-h", "localhost", "-p", "5432", "-U", "leave", "annual_leave");
        assertThat(runner.command).noneMatch(arg -> arg.contains("secret-pw"));
        assertThat(runner.env).containsEntry("PGPASSWORD", "secret-pw");
    }

    // 화면·알림·메일에 DB 호스트·사용자 이름이 나가지 않게 출력은 서버 로그에만(SEC-L13)
    @Test
    @DisplayName("pg dump가 실패하면 종료 코드만 알리고 출력은 내보내지 않으며 만들다 만 파일을 지운다")
    void pgDumpFailureReportsExitCodeOnlyAndDeletesPartialFile() throws IOException {
        // given: DB 주소·사용자 이름이 담긴 출력과 종료 코드 1로 실패하는 pg_dump
        FakeRunner runner = new FakeRunner(1, "pg_dump: error: connection to server at \"db\" (10.0.0.5), port 5432 "
                + "failed: FATAL:  password authentication failed for user \"leave\"\n");

        // when & then: 종료 코드와 "서버 로그"만 알리고 출력 내용은 없다
        assertThatThrownBy(() -> service(runner).backup(Kind.MANUAL))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_FAILED);
                    assertThat(e.getMessage()).contains("종료 코드 1").contains("서버 로그")
                            .doesNotContain("10.0.0.5").doesNotContain("password").doesNotContain("\"leave\"");
                });
        // then: 만들다 만 .tmp 파일은 지워졌다
        assertThat(namesIn(dir)).containsExactly(BackupService.IMPORT_DIR);
    }

    // pg_dump 경로 설정이 틀린 것이 가장 흔한 실패다. 고칠 설정 이름은 알려 주되 서버의 실제 경로는 숨긴다(SEC-L13).
    @Test
    @DisplayName("pg dump를 실행할 수 없으면 실패로 알린다")
    void reportsFailureWhenPgDumpCannotRun() throws IOException {
        // given: 실행 파일을 찾지 못하는 실행기(오류에 서버 경로가 들어 있음)
        BackupProcessRunner missing = new BackupProcessRunner() {
            @Override
            public Result run(List<String> command, Map<String, String> env, Duration timeout) throws IOException {
                throw new IOException("Cannot run program \"C:/secret/pgsql/bin/pg_dump\": CreateProcess error=2");
            }
        };

        // when & then: BACKUP_FAILED, 안내에 설정 이름(app.backup.pg-bin)은 있고 서버 경로는 없다
        assertThatThrownBy(() -> service(missing).backup(Kind.MANUAL))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_FAILED);
                    assertThat(e.getMessage()).contains("app.backup.pg-bin").doesNotContain("C:/secret");
                });
        // then: 남은 파일이 없다
        assertThat(namesIn(dir)).containsExactly(BackupService.IMPORT_DIR);
    }

    // DB 가 응답하지 않아 pg_dump 가 멈추면 백업 잠금이 영영 풀리지 않는다. 10분에서 끊고 반쯤 쓴 파일을 지운다.
    @Test
    @DisplayName("제한 시간을 넘기면 실패로 알리고 임시 파일을 지운다")
    void timeoutReportsFailureAndDeletesTempFile() throws IOException {
        // given: 임시 파일을 조금 쓰다 시간 초과가 나는 pg_dump
        FakeRunner slow = new FakeRunner(0, "") {
            @Override
            public Result run(List<String> command, Map<String, String> env, Duration timeout)
                    throws IOException, TimeoutException {
                Files.writeString(Path.of(command.get(command.indexOf("-f") + 1)), "PG");
                throw new TimeoutException();
            }
        };

        // when & then: "10분" 제한을 넘겼다고 안내
        assertThatThrownBy(() -> service(slow).backup(Kind.MANUAL))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessage()).contains("10분"));
        // then: 임시 파일은 지워졌다
        assertThat(namesIn(dir)).containsExactly(BackupService.IMPORT_DIR);
    }

    // 두 백업이 동시에 돌면 DB 부하가 두 배이고 같은 초면 이름도 부딪힌다. 한 번에 하나만 받는다.
    @Test
    @DisplayName("백업이 진행 중이면 두 번째 요청은 거부한다")
    void rejectsSecondBackupWhileOneIsRunning() throws Exception {
        // given: 신호를 줄 때까지 멈춰 있는 pg_dump
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeRunner blocking = new FakeRunner(0, "") {
            @Override
            void beforeWrite() throws InterruptedException {
                started.countDown();
                release.await(5, TimeUnit.SECONDS);
            }
        };
        BackupService service = service(blocking);

        // when: 첫 백업을 다른 스레드에서 시작하고 pg_dump 가 돌기 시작할 때까지 기다림
        CompletableFuture<BackupFile> first = CompletableFuture.supplyAsync(() -> service.backup(Kind.MANUAL));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        // then: 목록 화면에 "진행 중"으로 보인다
        assertThat(service.overview().running()).isTrue();

        // when & then: 두 번째 백업은 BACKUP_IN_PROGRESS
        assertThatThrownBy(() -> service.backup(Kind.MANUAL))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_IN_PROGRESS));

        // when: 첫 백업을 풀어 줌
        release.countDown();
        // then: 첫 백업은 정상으로 끝나고 "진행 중"이 풀린다
        assertThat(first.get(5, TimeUnit.SECONDS).fileName()).isEqualTo(NAME);
        assertThat(service.overview().running()).isFalse();
    }

    // 새로 설치한 서버는 백업 폴더가 없다. 목록에 진행 중 .tmp·다른 파일·가져온 파일이 섞이면 잘못 고를 수 있다.
    @Test
    @DisplayName("목록은 백업 파일만 최신순으로 보여 주고 폴더가 없으면 만든다")
    void listShowsBackupsNewestFirstAndCreatesFolder() throws IOException {
        // given: 아직 없는 백업 폴더
        Path backups = dir.resolve("backups");
        BackupService service = new BackupService(new BackupProperties(backups.toString(), ""),
                new FakeRunner(0, ""), DB, CLOCK, () -> "9", JSON);
        // when & then: 처음 목록을 보면 빈 목록이고 import 폴더까지 만들어진다
        assertThat(service.overview().files()).isEmpty();
        assertThat(backups.resolve(BackupService.IMPORT_DIR)).isDirectory();

        // given: 자동·수동 백업, 진행 중 .tmp, 메모 파일, import 폴더의 파일
        Files.writeString(backups.resolve("annual_leave_20261001_020000_auto.dump"), "a");
        Files.writeString(backups.resolve("annual_leave_20261007_180000_manual.dump"), "bb");
        Files.writeString(backups.resolve("annual_leave_20261008_090000_manual.dump.tmp"), "미완성");
        Files.writeString(backups.resolve("memo.txt"), "기타");
        Files.writeString(backups.resolve(BackupService.IMPORT_DIR).resolve("annual_leave_20260101_000000_manual.dump"),
                "가져올 파일");

        // when: 목록 조회
        Overview overview = service.overview();

        // then: 백업 파일 두 개만 최신순, 종류·크기·폴더 경로가 맞고 진행 중이 아니다
        assertThat(overview.files()).extracting(BackupFile::fileName)
                .containsExactly("annual_leave_20261007_180000_manual.dump", "annual_leave_20261001_020000_auto.dump");
        assertThat(overview.files()).extracting(BackupFile::kind).containsExactly(Kind.MANUAL, Kind.AUTO);
        assertThat(overview.files()).extracting(BackupFile::size).containsExactly(2L, 1L);
        assertThat(overview.dir()).isEqualTo(backups.toAbsolutePath().normalize().toString());
        assertThat(overview.running()).isFalse();
    }

    // BackupRetention 의 규칙이 실제 파일 삭제까지 이어지는지 본다. 경계(04-08 09:31)는 1분 차이로 남는다.
    @Test
    @DisplayName("보관 정리는 보관 기간이 지난 자동 백업만 지우고 수동 백업은 남긴다")
    void retentionDeletesOnlyExpiredAutoBackups() throws IOException {
        // given: 지금 2026-10-08 09:30, 6개월 → 2026-04-08 09:30 이전 자동 백업만 삭제
        for (String name : List.of("annual_leave_20260401_020000_auto.dump", "annual_leave_20260408_093100_auto.dump",
                "annual_leave_20261008_020000_auto.dump", "annual_leave_20260101_090000_manual.dump")) {
            Files.writeString(dir.resolve(name), "PGDMP");
        }

        // when: 6개월 보관 정리
        List<String> deleted = service(new FakeRunner(0, "")).cleanupAuto(6);

        // then: 4월 1일 자동 백업만 지우고 나머지 세 파일은 남는다
        assertThat(deleted).containsExactly("annual_leave_20260401_020000_auto.dump");
        assertThat(namesIn(dir)).containsExactlyInAnyOrder("annual_leave_20260408_093100_auto.dump",
                "annual_leave_20261008_020000_auto.dump", "annual_leave_20260101_090000_manual.dump");
    }

    // 삭제도 이름이 URL 로 들어오므로 내려받기와 같은 경로 검사를 거쳐야 한다.
    @Test
    @DisplayName("삭제는 정해진 이름의 백업 파일만 지운다")
    void deleteRemovesOnlyValidlyNamedBackups() throws IOException {
        // given: 백업 파일 하나
        Files.writeString(dir.resolve(NAME), "PGDMP");
        BackupService service = service(new FakeRunner(0, ""));

        // when: 그 파일 삭제
        service.delete(NAME);

        // then: 지워졌고, "../" 이름은 형식 오류, 이미 지운 파일은 없음 오류
        assertThat(dir.resolve(NAME)).doesNotExist();
        assertThatThrownBy(() -> service.delete("../" + NAME))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_NAME));
        assertThatThrownBy(() -> service.delete(NAME))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_NOT_FOUND));
    }

    // 복원할 때 DB 버전으로 "이 앱보다 새 백업"을 막고, 체크섬으로 파일이 깨졌는지 본다. 정보 파일이 그 근거다.
    @Test
    @DisplayName("백업할 때 같은 이름의 정보 파일에 만든 시각 종류 DB 버전 크기 체크섬을 남긴다")
    void backupWritesInfoFileWithTimeKindVersionSizeChecksum() throws Exception {
        // when: 수동 백업
        service(new FakeRunner(0, "")).backup(Kind.MANUAL);

        // then: 같은 이름의 .json 에 이름·시각·종류·버전 "9"·크기 5·SHA-256(64자)이 들어 있다
        BackupInfo info = JSON.readValue(Files.readString(dir.resolve(INFO)), BackupInfo.class);
        assertThat(info).isEqualTo(new BackupInfo(NAME, "2026-10-08T09:30", "manual", "9", 5,
                BackupService.sha256(dir.resolve(NAME))));
        assertThat(info.sha256()).hasSize(64);
    }

    // 정보 파일이 생기기 전에 만든 백업도 목록에 보여야 한다. 버전을 모르면 지어내지 않고 비워 둔다.
    @Test
    @DisplayName("목록에 정보 파일의 DB 버전을 붙이고 정보 파일이 없으면 비워 둔다")
    void listAddsDbVersionFromInfoFileOrLeavesBlank() throws IOException {
        // given: 정보 파일이 있는 새 백업과, 정보 파일이 없는 예전 백업
        BackupService service = service(new FakeRunner(0, ""));
        service.backup(Kind.MANUAL);
        Files.writeString(dir.resolve("annual_leave_20261001_020000_auto.dump"), "old");

        // when & then: 새 백업은 버전 "9", 예전 백업은 null, 지금 DB 버전도 "9"
        assertThat(service.overview().files()).extracting(BackupFile::fileName, BackupFile::dbVersion)
                .containsExactly(tuple(NAME, "9"),
                        tuple("annual_leave_20261001_020000_auto.dump", null));
        assertThat(service.overview().dbVersion()).isEqualTo("9");
    }

    // 종류 코드 "pre-restore" 에는 하이픈이 있어 이름 규칙을 잘못 짜면 목록에서 빠진다.
    @Test
    @DisplayName("복원 전 백업은 정해진 이름으로 인식한다")
    void recognizesPreRestoreBackupByName() throws IOException {
        // given: 복원 전 백업 파일
        Files.writeString(dir.resolve("annual_leave_20261008_100000_pre-restore.dump"), "PGDMP");

        // when & then: 목록에 PRE_RESTORE 종류로 보인다
        assertThat(service(new FakeRunner(0, "")).overview().files()).extracting(BackupFile::kind)
                .containsExactly(Kind.PRE_RESTORE);
    }

    // 백업만 지우고 .json 이 남으면 폴더에 주인 없는 정보 파일이 쌓인다.
    @Test
    @DisplayName("삭제와 보관 정리는 정보 파일도 함께 지운다")
    void deleteAndRetentionAlsoRemoveInfoFiles() throws IOException {
        // given: 정보 파일과 함께 만든 백업
        BackupService service = service(new FakeRunner(0, ""));
        service.backup(Kind.MANUAL);

        // when: 백업 삭제
        service.delete(NAME);

        // then: 정보 파일도 지워져 import 폴더만 남는다
        assertThat(namesIn(dir)).containsExactly(BackupService.IMPORT_DIR);

        // given: 보관 기간(6개월)이 지난 자동 백업과 그 정보 파일, 오늘 자동 백업(가장 최근 자동 백업은 늘 남긴다)
        Files.writeString(dir.resolve("annual_leave_20260401_020000_auto.dump"), "PGDMP");
        Files.writeString(dir.resolve("annual_leave_20260401_020000_auto.json"), "{}");
        Files.writeString(dir.resolve("annual_leave_20261008_020000_auto.dump"), "PGDMP");

        // when: 6개월 보관 정리
        service.cleanupAuto(6);

        // then: 오래된 백업과 함께 정보 파일도 지워져 오늘 자동 백업과 import 폴더만 남는다
        assertThat(namesIn(dir)).containsExactlyInAnyOrder("annual_leave_20261008_020000_auto.dump",
                BackupService.IMPORT_DIR);
    }

    // 서버 관리자가 다른 서버의 백업을 import 폴더에 넣어 복원한다. 이름은 자유롭지만 .dump 이고 숨김 파일이 아니어야 한다.
    @Test
    @DisplayName("import 폴더의 파일은 가져온 파일로 보이고 이름 규칙에 맞는 것만 보인다")
    void importFolderFilesShownAsImportedWhenNameMatches() throws IOException {
        // given: import 폴더에 다른 서버 백업, 메모 파일, 숨김 파일
        BackupService service = service(new FakeRunner(0, ""));
        service.overview();
        Path imports = dir.resolve(BackupService.IMPORT_DIR);
        Files.writeString(imports.resolve("old-server_2026.dump"), "PGDMP");
        Files.writeString(imports.resolve("memo.txt"), "x");
        Files.writeString(imports.resolve(".hidden.dump"), "x");

        // when & then: 가져온 파일 목록에는 다른 서버 백업만 IMPORTED 로, 백업 목록에는 섞이지 않고, 이름으로 찾을 수 있다
        assertThat(service.overview().imports()).extracting(BackupFile::fileName, BackupFile::kind)
                .containsExactly(tuple("old-server_2026.dump", Kind.IMPORTED));
        assertThat(service.overview().files()).isEmpty();
        assertThat(service.resolveImport("old-server_2026.dump")).isEqualTo(imports.resolve("old-server_2026.dump"));
    }

    // 가져온 파일 이름 규칙이 느슨한 만큼 경로 조작을 따로 막아야 한다. 상위 폴더의 정식 백업도 import 로는 찾지 않는다.
    @Test
    @DisplayName("가져온 파일도 import 폴더 밖은 찾지 않는다")
    void importedFileLookupStaysInsideImportFolder() throws IOException {
        // given: import 폴더 바깥(백업 폴더)에만 있는 파일
        BackupService service = service(new FakeRunner(0, ""));
        Files.writeString(dir.resolve(NAME), "PGDMP");
        // when & then: 상위 폴더·하위 폴더·다른 확장자·숨김 이름은 형식 오류, 바깥 파일 이름은 없음 오류
        for (String bad : List.of("../" + NAME, "..\\" + NAME, "a/b.dump", "x.sql", ".x.dump")) {
            assertThatThrownBy(() -> service.resolveImport(bad)).as(bad)
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_NAME));
        }
        assertThatThrownBy(() -> service.resolveImport(NAME))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_NOT_FOUND));
    }

    // 정보 파일이 없는 예전·가져온 백업은 덤프 안의 Flyway 기록으로 버전을 판단한다.
    // 실패한 마이그레이션(V10, f)과 버전이 빈 Baseline 줄은 버전으로 치지 않는다. 적용 순서가 아니라 버전 값으로 고른다.
    @Test
    @DisplayName("정보 파일이 없으면 백업 안의 flyway 기록에서 가장 높은 성공 버전을 읽는다")
    void readsHighestFlywayVersionFromBackupWithoutInfoFile() {
        // given: pg_restore 가 꺼낸 flyway_schema_history COPY 블록(성공 1·2·9, 실패 10, Baseline 줄)
        String copy = """
                --
                -- PostgreSQL database dump
                --
                COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
                1\t1\tbaseline\tSQL\tV1__baseline.sql\t1\tleave\t2026-10-06 10:00:00\t50\tt
                2\t2\tleave type\tSQL\tV2__a.sql\t2\tleave\t2026-10-06 10:00:00\t5\tt
                3\t10\tbroken\tSQL\tV10__b.sql\t3\tleave\t2026-10-06 10:00:00\t5\tf
                4\t9\tbackup settings\tSQL\tV9__c.sql\t4\tleave\t2026-10-06 10:00:00\t5\tt
                5\t\\N\t<< Flyway Baseline >>\tBASELINE\t\\N\t\\N\tleave\t2026-10-06 10:00:00\t0\tt
                \\.

                """;

        // when & then: 성공한 가장 높은 버전 "9", 기록이 없으면 null
        assertThat(BackupService.flywayVersionIn(copy)).isEqualTo("9");
        assertThat(BackupService.flywayVersionIn("-- empty")).isNull();
    }

    // 2026-11-12 점검 M7: 복원 전에 백업 안의 마이그레이션 체크섬을 지금 앱과 맞춰 본다. 실패한 줄, 체크섬이 빈 Baseline 줄,
    // 음수 체크섬(Flyway CRC32 는 int 라 음수가 흔하다)을 잘못 읽으면 정상 백업을 거절하거나 옛 백업을 통과시킨다
    @Test
    @DisplayName("백업 안의 flyway 기록에서 성공한 마이그레이션의 체크섬을 읽는다")
    void readsMigrationChecksumsFromBackupHistory() {
        // given: 성공 V1(체크섬 -1234567)·V2(42), 실패 V10, 버전·체크섬이 빈 Baseline 줄, 체크섬이 빈 자바 마이그레이션 V34
        String copy = """
                COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
                1\t1\tbaseline\tSQL\tV1__baseline.sql\t-1234567\tleave\t2026-10-06 10:00:00\t50\tt
                2\t2\tleave type\tSQL\tV2__a.sql\t42\tleave\t2026-10-06 10:00:00\t5\tt
                3\t10\tbroken\tSQL\tV10__b.sql\t3\tleave\t2026-10-06 10:00:00\t5\tf
                4\t\\N\t<< Flyway Baseline >>\tBASELINE\t\\N\t\\N\tleave\t2026-10-06 10:00:00\t0\tt
                5\t34\tencrypt\tJDBC\tdb.migration.V34__encrypt\t\\N\tleave\t2026-10-06 10:00:00\t9\tt
                \\.
                """;

        // when & then: 성공했고 체크섬이 적힌 V1·V2 만, 기록이 없으면 빈 맵
        assertThat(BackupService.flywayChecksumsIn(copy)).containsExactlyInAnyOrderEntriesOf(Map.of("1", -1234567, "2", 42));
        assertThat(BackupService.flywayChecksumsIn("-- empty")).isEmpty();
    }

    // 2026-11-20 점검 L3: 복원 전 마스터 키 확인에 쓸 암호화된 이름 하나를 백업에서 꺼낸다. 시스템 계정 줄을 먼저 보고,
    // 암호화되지 않은 이름(암호화 전 버전의 백업)은 고르지 않는다. 고를 값이 없으면 확인을 건너뛰어 정상 백업을 막지 않는다
    @Test
    @DisplayName("백업 안 직원 표에서 시스템 계정의 암호화된 이름을 먼저 고르고, 없으면 비운다")
    void picksSystemAccountEncryptedNameFromEmployeesCopy() {
        // given: 직원 표 COPY 블록(평문 이름 직원, 암호화된 이름 직원, 암호화된 이름 시스템 계정 순)과 다른 표의 COPY 블록
        String copy = """
                COPY public.employee_departments (id, name) FROM stdin;
                1\tv1:other-table
                \\.
                COPY public.employees (id, email, name, system_account) FROM stdin;
                2\tv1:e2\t홍길동\tf
                3\tv1:e3\tv1:member\tf
                1\tadmin\tv1:system\tt
                \\.
                """;
        String plainOnly = """
                COPY public.employees (id, email, name, system_account) FROM stdin;
                1\tadmin\t시스템관리자\tt
                \\.
                """;

        // when & then: 시스템 계정의 "v1:system", 평문만 있거나 직원 표가 없으면 빈 값
        assertThat(BackupService.encryptedEmployeeNameIn(copy)).contains("v1:system");
        assertThat(BackupService.encryptedEmployeeNameIn(plainOnly)).isEmpty();
        assertThat(BackupService.encryptedEmployeeNameIn("-- empty")).isEmpty();
    }

    // 2026-11-23 정적 점검 L7: 처음 관리 계정 확인은 관리 전용 계정 줄의 아이디(email 칸)만 봐야 한다. 일반 직원의 아이디나
    // 암호화 전 평문까지 보면 엉뚱한 백업을 막거나, 풀 수 없는 값을 다루게 된다
    @Test
    @DisplayName("백업 안에서 관리 전용 계정 줄의 암호화된 아이디만 꺼낸다")
    void extractsOnlyEncryptedSystemAccountLoginIds() {
        // given: 일반 직원(v1:user)과 관리 전용 계정(v1:sys) 줄, 관리 전용 계정이 평문인 옛 백업
        String copy = """
                COPY public.employees (id, email, name, system_account) FROM stdin;
                1\tv1:user\tv1:n1\tf
                2\tv1:sys\tv1:n2\tt
                \\.
                """;
        String plainOnly = """
                COPY public.employees (id, email, name, system_account) FROM stdin;
                1\tadmin\t시스템관리자\tt
                \\.
                """;

        // when & then: 관리 전용 계정의 "v1:sys" 만, 평문뿐이거나 직원 표가 없으면 빈 목록
        assertThat(BackupService.encryptedSystemAccountLoginIdsIn(copy)).containsExactly("v1:sys");
        assertThat(BackupService.encryptedSystemAccountLoginIdsIn(plainOnly)).isEmpty();
        assertThat(BackupService.encryptedSystemAccountLoginIdsIn("-- empty")).isEmpty();
    }

    // 깨진 파일이나 덤프가 아닌 파일로 복원을 시작하기 전에 "올바른 백업 파일이 아님"으로 걸러야 한다.
    @Test
    @DisplayName("백업 안의 버전을 읽다가 pg restore가 실패하면 올바른 백업 파일이 아니다")
    void invalidBackupWhenPgRestoreFailsReadingVersion() throws IOException {
        // given: 덤프가 아닌 파일, 실패하는 pg_restore
        Files.writeString(dir.resolve(NAME), "broken");
        FakeRunner failing = new FakeRunner(1, "pg_restore: error: input file does not appear to be a valid archive");

        // when & then: BACKUP_INVALID_FILE
        assertThatThrownBy(() -> service(failing).dbVersionInDump(dir.resolve(NAME)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.BACKUP_INVALID_FILE));
        // then: 전체가 아니라 Flyway 기록 표의 데이터만 화면 출력(-f -)으로 꺼내려 했다
        assertThat(failing.command).contains("--data-only", "--table=flyway_schema_history", "-f", "-");
    }

    // 파일 이름은 초 단위라 복원 직후 다시 복원하면 같은 초에 "복원 전 백업"을 두 번 만들 수 있다. 덮어쓰면 앞 백업이 사라진다.
    @Test
    @DisplayName("같은 초에 같은 종류를 또 만들면 다음 초까지 기다렸다 만든다")
    void waitsForNextSecondWhenSameKindCreatedInSameSecond() {
        // given: 실제 시계를 쓰는 서비스
        BackupService service = new BackupService(new BackupProperties(dir.toString(), ""), new FakeRunner(0, ""), DB,
                Clock.system(ZoneId.of("Asia/Seoul")), () -> "9", JSON);

        // when: 복원 전 백업을 연달아 두 번
        BackupFile first = service.backup(Kind.PRE_RESTORE);
        BackupFile second = service.backup(Kind.PRE_RESTORE);

        // then: 이름이 다르고 두 번째가 더 늦은 시각이다
        assertThat(second.fileName()).isNotEqualTo(first.fileName());
        assertThat(second.createdAt()).isAfter(first.createdAt());
    }

    // pg_dump 는 JDBC 주소를 모르므로 앱 설정의 주소에서 접속 대상을 꺼낸다. 포트·옵션이 빠진 주소도 흔하다.
    @Test
    @DisplayName("JDBC 주소에서 호스트 포트 DB 이름을 꺼낸다")
    void parsesHostPortAndDbNameFromJdbcUrl() {
        // when & then: 포트가 있으면 그대로, 없으면 5432, ?옵션은 버리고, PostgreSQL 이 아니면 거부
        assertThat(DbTarget.fromJdbcUrl("jdbc:postgresql://postgres:5432/annual_leave", "u", "p"))
                .isEqualTo(new DbTarget("postgres", 5432, "annual_leave", "u", "p"));
        assertThat(DbTarget.fromJdbcUrl("jdbc:postgresql://db.local/leave?sslmode=disable", "u", "p"))
                .isEqualTo(new DbTarget("db.local", 5432, "leave", "u", "p"));
        assertThatThrownBy(() -> DbTarget.fromJdbcUrl("jdbc:h2:mem:test", "u", "p"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // 도구가 실패하면 그 출력이 서버 로그에 남는다. 출력에 든 DB 이름·사용자·호스트는 암호화해 둔 설정값을 푼 값이라 가리고,
    // 원인을 찾을 오류 문장은 남긴다(2026-11-12 재점검 E5 후속). 사용자 leave 가 DB 이름 annual_leave 안에 있어 순서가 중요하다
    @Test
    @DisplayName("도구 출력을 로그에 남길 때 DB 이름 사용자 호스트는 가리고 오류 문장은 남긴다")
    void masksDbNameUserAndHostInToolOutputForLog() {
        // given: 접속 대상 db.internal / annual_leave / leave, psql 이 낸 접속 실패 출력
        DbTarget target = new DbTarget("db.internal", 5432, "annual_leave", "leave", "pw");
        String output = "psql: error: connection to server at \"db.internal\" (10.0.0.5), port 5432 failed: "
                + "FATAL:  password authentication failed for user \"leave\"\n"
                + "pg_dump: error: database \"annual_leave\" does not exist";

        // when: 로그용으로 가린다
        String masked = BackupService.masked(output, target);

        // then: 세 값은 모두 *** 로 바뀌고(DB 이름도 일부만 가려지지 않음) 오류 문장과 포트는 그대로다
        assertThat(masked).doesNotContain("db.internal", "annual_leave", "\"leave\"", "annual_***")
                .contains("connection to server at \"***\"", "password authentication failed for user \"***\"",
                        "database \"***\" does not exist", "port 5432 failed");
    }

    // 2자 이하 값은 흔한 글자 조각이라 가리면 오류 문장까지 망가진다
    @Test
    @DisplayName("2자 이하 값은 가리지 않는다")
    void skipsValuesOfTwoCharactersOrLess() {
        // given: 사용자 이름이 "db" 로 짧다
        DbTarget target = new DbTarget("localhost", 5432, "annual_leave", "db", "pw");

        // when: 로그용으로 가린다
        String masked = BackupService.masked("FATAL: database \"annual_leave\" does not exist", target);

        // then: "database" 안의 db 는 그대로이고 DB 이름만 가려진다
        assertThat(masked).isEqualTo("FATAL: database \"***\" does not exist");
    }

    // 주소를 읽지 못한 이유는 기동 때 서버 로그("백업 비활성")에 남는다. 주소의 호스트·DB 이름은 암호화해 둔 설정값을 푼 값이라
    // 문구에 싣지 않는다(2026-11-12 재점검 E5: 예전에는 주소 전체가 로그에 찍혔다)
    @Test
    @DisplayName("JDBC 주소를 읽지 못해도 오류 문구에 호스트와 DB 이름을 싣지 않는다")
    void parseErrorsDoNotRevealHostOrDbName() {
        // when & then: PostgreSQL 이 아닌 주소, DB 이름이 빠진 주소, 형식이 깨진 주소 모두 문구에 주소 조각이 없다
        assertThatThrownBy(() -> DbTarget.fromJdbcUrl("jdbc:mysql://secret-host:3306/secret_db", "u", "p"))
                .isInstanceOf(IllegalArgumentException.class)
                .message().doesNotContain("secret");
        assertThatThrownBy(() -> DbTarget.fromJdbcUrl("jdbc:postgresql://secret-host:5432/", "u", "p"))
                .isInstanceOf(IllegalArgumentException.class)
                .message().doesNotContain("secret");
        assertThatThrownBy(() -> DbTarget.fromJdbcUrl("jdbc:postgresql://secret host/secret_db", "u", "p"))
                .isInstanceOf(IllegalArgumentException.class)
                .message().doesNotContain("secret");
    }
}
