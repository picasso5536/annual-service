package com.company.leave.backup;

import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.stereotype.Component;

/** Flyway 기록(flyway_schema_history)에서 지금 DB 버전을 읽고, 복원한 DB 를 지금 앱 버전으로 올린다. */
@Component
@RequiredArgsConstructor
public class FlywayDbVersion implements DbVersionSource, SchemaMigrator {

    private final Flyway flyway;

    @Override
    public String current() {
        MigrationInfo current = flyway.info().current();
        return current != null && current.getVersion() != null ? current.getVersion().getVersion() : null;
    }

    @Override
    public String latestAvailable() {
        MigrationInfo latest = null;
        for (MigrationInfo info : flyway.info().all()) {
            if (info.getVersion() != null
                    && (latest == null || info.getVersion().compareTo(latest.getVersion()) > 0)) {
                latest = info;
            }
        }
        return latest != null ? latest.getVersion().getVersion() : null;
    }

    /**
     * 코드에 들어 있는 마이그레이션 파일의 체크섬(getResolvedChecksum: DB 에 적힌 값이 아니라 지금 jar 의 파일로 계산한 값).
     * 지금 DB 에 이미 적용된 것도 파일 값으로 돌려준다.
     */
    @Override
    public Map<String, Integer> migrationChecksums() {
        Map<String, Integer> checksums = new HashMap<>();
        for (MigrationInfo info : flyway.info().all()) {
            if (info.getVersion() != null && info.getResolvedChecksum() != null) {
                checksums.put(info.getVersion().getVersion(), info.getResolvedChecksum());
            }
        }
        return checksums;
    }

    @Override
    public int migrate() {
        return flyway.migrate().migrationsExecuted;
    }
}
