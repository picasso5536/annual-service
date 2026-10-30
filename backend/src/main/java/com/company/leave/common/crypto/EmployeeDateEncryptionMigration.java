package com.company.leave.common.crypto;

import java.util.List;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

/**
 * 입사일·퇴사일 암호화 = Flyway 자바 마이그레이션 V35 이다(2026-10-30 결정, 키가 있어야 해서 자바로 쓴다).
 * <ol>
 *   <li>employees.hire_date·resigned_date 를 DATE 에서 TEXT 로 바꾼다. 값은 "2024-01-02" 글자가 된다
 *       (DB 날짜 표시 설정과 상관없게 to_char 로 바꾼다)</li>
 *   <li>그 글자를 V34 와 같은 방법으로 제자리에서 암호화한다. 빈 퇴사일(NULL)은 그대로 NULL 이다</li>
 * </ol>
 * 입사일만으로는 누구인지 모르지만 평문인 부서·직급과 합치면 사람을 알아볼 수 있어 개인정보로 본다.
 * DB 쿼리에서 이 두 칸으로 찾거나 정렬하는 곳이 없어(계산은 모두 자바) 암호화해도 기능이 그대로다.
 * 옛 백업을 복원해도 복원 뒤 Flyway 가 이 마이그레이션을 다시 돌린다.
 * 결정: docs/decisions/2026-10-29-personal-data-encryption.md "추가 결정 (2026-10-30)"
 */
@Component
public class EmployeeDateEncryptionMigration implements JavaMigration {

    static final PersonalDataEncryptionMigration.Target TARGET =
            new PersonalDataEncryptionMigration.Target("employees", List.of("hire_date", "resigned_date"));

    static final String ALTER = "ALTER TABLE employees"
            + " ALTER COLUMN hire_date TYPE TEXT USING to_char(hire_date, 'YYYY-MM-DD'),"
            + " ALTER COLUMN resigned_date TYPE TEXT USING to_char(resigned_date, 'YYYY-MM-DD')";

    private final FieldCipher cipher;

    public EmployeeDateEncryptionMigration(FieldCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public MigrationVersion getVersion() {
        return MigrationVersion.fromVersion("35");
    }

    @Override
    public String getDescription() {
        return "employee date encryption";
    }

    @Override
    public Integer getChecksum() {
        return null;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) {
        migrate(new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true)));
    }

    void migrate(JdbcTemplate jdbc) {
        jdbc.execute(ALTER);
        PersonalDataEncryptionMigration.encrypt(jdbc, cipher, TARGET);
    }
}
