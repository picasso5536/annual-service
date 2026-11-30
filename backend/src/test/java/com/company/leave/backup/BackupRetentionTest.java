package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.backup.BackupDtos.BackupFile;
import com.company.leave.backup.BackupDtos.Kind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 자동 백업 보관 규칙: 최근 N개월 동안의 자동 백업은 모두 남기고 그보다 오래된 자동 백업만 지운다.
 *
 * <p>가장 최근 자동 백업은 늘 남기고, 수동·복원 전 백업은 지우지 않는다(관리자가 목록에서 지운다).
 * 근거: docs/developer/developer-reference.html 10-2장 "자동 백업 설정", {@code BackupRetention} 클래스 주석.
 */
@DisplayName("자동 백업 보관 정리")
class BackupRetentionTest {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 8, 14, 0);

    /** 실제 파일 이름 형식(annual_leave_날짜_시각_종류.dump)을 따른 백업 목록 한 줄을 만든다. */
    private static BackupFile file(LocalDateTime at, Kind kind) {
        return new BackupFile("annual_leave_" + at.format(STAMP) + "_" + kind.code() + ".dump", at, 1, kind);
    }

    /** 2026-01-01 ~ 2026-10-08 매일 02:00 자동 백업 + 오래된 수동·복원 전 백업. */
    private static List<BackupFile> files() {
        List<BackupFile> files = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2026, 1, 1); !d.isAfter(LocalDate.of(2026, 10, 8)); d = d.plusDays(1)) {
            files.add(file(d.atTime(2, 0), Kind.AUTO));
        }
        files.add(file(LocalDateTime.of(2026, 1, 1, 9, 0), Kind.MANUAL));
        files.add(file(LocalDateTime.of(2026, 2, 1, 9, 0), Kind.PRE_RESTORE));
        return files;
    }

    // 경계는 "지금으로부터 6개월 전 같은 시각"이다. 날짜만 보거나 시각을 잘못 비교하면 하루치가 더 지워지거나 남는다.
    @Test
    @DisplayName("보관 기간 안의 자동 백업은 하루치도 빠짐없이 남기고 그보다 오래된 것만 지운다")
    void keepsEveryAutoBackupInRetentionAndDeletesOlder() {
        // given: 1월 1일부터 오늘(10월 8일 14:00)까지 매일 자동 백업과 오래된 수동·복원 전 백업
        List<BackupFile> all = files();

        // when: 보관 6개월로 지울 목록을 구함
        List<BackupFile> deleted = BackupRetention.toDelete(all, 6, NOW);

        // then: 6개월 전 = 2026-04-08 14:00. 04-08 02:00 까지는 지우고 04-09 02:00 부터 남긴다
        assertThat(deleted).extracting(BackupFile::createdAt)
                .startsWith(LocalDateTime.of(2026, 1, 1, 2, 0))
                .endsWith(LocalDateTime.of(2026, 4, 8, 2, 0))
                .hasSize(98)  // 1/1 ~ 4/8
                .isSorted();
        List<LocalDateTime> kept = all.stream().filter(f -> f.kind() == Kind.AUTO && !deleted.contains(f))
                .map(BackupFile::createdAt).toList();
        assertThat(kept).hasSize(183)  // 4/9 ~ 10/8 매일
                .contains(LocalDateTime.of(2026, 4, 9, 2, 0), LocalDateTime.of(2026, 7, 15, 2, 0),
                        LocalDateTime.of(2026, 10, 8, 2, 0));
    }

    // 수동 백업과 복원 전 백업은 관리자가 일부러 남긴 것이라 자동 정리 대상이 아니다.
    @Test
    @DisplayName("수동 백업과 복원 전 백업은 아무리 오래돼도 지우지 않는다")
    void neverDeletesManualOrPreRestoreBackups() {
        // when & then: 가장 짧은 1개월로 정리해도 수동·복원 전 백업은 지울 목록에 없다
        assertThat(BackupRetention.toDelete(files(), 1, NOW))
                .noneMatch(f -> f.kind() == Kind.MANUAL || f.kind() == Kind.PRE_RESTORE);
    }

    // 서버를 오래 꺼 뒀다 켜면 모든 자동 백업이 보관 기간 밖이라, 규칙대로면 백업이 0개가 된다.
    @Test
    @DisplayName("서버를 오래 꺼 뒀어도 가장 최근 자동 백업은 남긴다")
    void keepsLatestAutoBackupAfterLongDowntime() {
        // given: 둘 다 6개월보다 오래된 자동 백업 두 개
        List<BackupFile> old = List.of(
                file(LocalDateTime.of(2025, 12, 31, 2, 0), Kind.AUTO),
                file(LocalDateTime.of(2025, 12, 30, 2, 0), Kind.AUTO));

        // when & then: 더 오래된 12월 30일 것만 지우고 가장 최근 12월 31일 것은 남긴다
        assertThat(BackupRetention.toDelete(old, 6, NOW)).extracting(BackupFile::createdAt)
                .containsExactly(LocalDateTime.of(2025, 12, 30, 2, 0));
    }

    // 보관 기간 설정값이 실제 경계를 바꾸는지 본다.
    @Test
    @DisplayName("보관 기간을 늘리면 더 오래된 백업까지 남는다")
    void longerRetentionKeepsOlderBackups() {
        // when & then: 12개월이면 1월 1일 것까지 모두 남고, 1개월이면 9월 8일 02:00 까지 지운다
        assertThat(BackupRetention.toDelete(files(), 12, NOW)).isEmpty();
        assertThat(BackupRetention.toDelete(files(), 1, NOW)).extracting(BackupFile::createdAt)
                .endsWith(LocalDateTime.of(2026, 9, 8, 2, 0));
    }
}
