package com.company.leave.backup;

import java.util.Map;
import org.flywaydb.core.api.MigrationVersion;

/** 앱 DB 버전(Flyway 로 적용된 최신 마이그레이션 버전, 예: "9"). 백업 정보 파일과 복원 전 버전 비교에 쓴다. */
public interface DbVersionSource {

    /** 지금 DB 에 적용된 최신 버전. 알 수 없으면 null. */
    String current();

    /** 이 앱이 가진 마이그레이션 중 가장 새 버전(적용 전 포함). 알 수 없으면 null(그때는 current 로 비교). */
    default String latestAvailable() {
        return null;
    }

    /**
     * 이 앱이 가진 마이그레이션 파일의 체크섬(버전 → Flyway 체크섬). 체크섬이 없는 것(자바 마이그레이션)은 빠진다.
     * 복원 전에 백업 안의 기록과 맞춰 본다: 다르면 복원 뒤 Flyway 검증이 실패한다(2026-11-12 점검 M7).
     * 알 수 없으면 빈 맵(그때는 맞춰 보지 않는다).
     */
    default Map<String, Integer> migrationChecksums() {
        return Map.of();
    }

    /** a 가 b 보다 새 버전이면 양수(Flyway 버전 규칙: "10" > "9", "1.2" > "1.1"). */
    static int compare(String a, String b) {
        return MigrationVersion.fromVersion(a).compareTo(MigrationVersion.fromVersion(b));
    }
}
