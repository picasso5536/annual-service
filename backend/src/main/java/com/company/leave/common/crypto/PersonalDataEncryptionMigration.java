package com.company.leave.common.crypto;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

/**
 * 개인정보 칸 암호화 2/2 = Flyway 자바 마이그레이션 V34 이다. 키가 있어야 해서 SQL 파일이 아니라 자바로 쓴다.
 * V33 이 칸을 TEXT 로 넓히고 email_hash 칸을 만든 뒤, 같은 Flyway 실행(같은 트랜잭션 묶음)에서 이어서 돈다.
 * <ol>
 *   <li>이메일 지문(email_hash)을 평문 이메일로 채우고, 대소문자만 다른 이메일이 있으면 멈춘다(중복 금지를 걸 수 없다)</li>
 *   <li>{@link #TARGETS} 의 칸을 전부 암호화한다. 이 시점의 값은 모두 평문이므로 "v1:" 로 시작해도 건너뛰지 않는다</li>
 *   <li>email_hash 에 NOT NULL·중복 금지를 건다</li>
 *   <li>로그인 세션을 모두 지운다: 세션 내용(이메일·이름)이 평문이고, 이제부터는 암호화해서 저장하므로 옛 세션은 읽지 못한다.
 *       모든 사용자가 다시 로그인한다</li>
 * </ol>
 * 엔티티를 거치지 않고(JPA 변환기가 돌지 않는다) {@link FieldCipher}·{@link BlindIndex} 를 직접 부른다.
 * 옛 백업을 복원해도 복원 뒤 Flyway 가 이 마이그레이션을 다시 돌려 암호화한다.
 * 결정: docs/decisions/2026-10-29-personal-data-encryption.md
 */
@Component
public class PersonalDataEncryptionMigration implements JavaMigration {

    /** 암호화할 표와 칸(결정 문서 "암호화하는 칸"과 같다. 세션 표는 4번에서 지운다) */
    record Target(String table, List<String> columns) {
    }

    static final List<Target> TARGETS = List.of(
            new Target("employees", List.of("email", "name", "phone")),
            new Target("leave_requests", List.of("reason", "reject_reason", "cancel_reason")),
            new Target("leave_awards", List.of("reason", "reject_reason", "revoke_reason")),
            new Target("calendar_events", List.of("title", "content")),
            new Target("notifications", List.of("title", "message")),
            new Target("audit_logs", List.of("actor_name", "detail")),
            new Target("promotion_notices", List.of("email")));

    /** 한 번에 읽고 쓰는 줄 수(이벤트 로그처럼 많은 표도 메모리를 적게 쓰게) */
    static final int CHUNK = 500;

    private final FieldCipher cipher;
    private final BlindIndex blindIndex;

    public PersonalDataEncryptionMigration(FieldCipher cipher, BlindIndex blindIndex) {
        this.cipher = cipher;
        this.blindIndex = blindIndex;
    }

    @Override
    public MigrationVersion getVersion() {
        return MigrationVersion.fromVersion("34");
    }

    @Override
    public String getDescription() {
        return "personal data encryption";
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
        fillEmailHash(jdbc);
        for (Target target : TARGETS) {
            encrypt(jdbc, cipher, target);
        }
        jdbc.execute("ALTER TABLE employees ALTER COLUMN email_hash SET NOT NULL");
        jdbc.execute("ALTER TABLE employees ADD CONSTRAINT uq_employees_email_hash UNIQUE (email_hash)");
        jdbc.update("DELETE FROM spring_session");
    }

    private void fillEmailHash(JdbcTemplate jdbc) {
        List<Object[]> args = jdbc.query("SELECT id, email FROM employees ORDER BY id",
                (rs, n) -> new Object[] {blindIndex.email(rs.getString("email")), rs.getLong("id")});
        if (!args.isEmpty()) {
            jdbc.batchUpdate("UPDATE employees SET email_hash = ? WHERE id = ?", args);
        }
        Long duplicated = jdbc.queryForObject(
                "SELECT count(*) FROM (SELECT email_hash FROM employees GROUP BY email_hash HAVING count(*) > 1) d",
                Long.class);
        if (duplicated != null && duplicated > 0) {
            // 이메일 값은 오류 문장에 넣지 않는다(로그에 남지 않게)
            throw new IllegalStateException("대소문자만 다른 같은 이메일을 쓰는 사용자가 " + duplicated
                    + "쌍 있어 개인정보 암호화를 멈췄습니다. 한쪽 이메일을 바꾼 뒤 다시 켜 주세요");
        }
    }

    /** 표의 칸들을 id 순서로 {@link #CHUNK} 줄씩 읽어 암호화해 다시 쓴다(V35 입사일·퇴사일도 이 방법을 쓴다) */
    static void encrypt(JdbcTemplate jdbc, FieldCipher cipher, Target target) {
        String columns = String.join(", ", target.columns());
        String select = "SELECT id, " + columns + " FROM " + target.table() + " WHERE id > ? ORDER BY id LIMIT " + CHUNK;
        String update = "UPDATE " + target.table() + " SET "
                + target.columns().stream().map(c -> c + " = ?").collect(Collectors.joining(", ")) + " WHERE id = ?";
        long last = 0;
        while (true) {
            List<Map<String, Object>> rows = jdbc.queryForList(select, last);
            if (rows.isEmpty()) {
                return;
            }
            List<Object[]> args = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                Object[] values = new Object[target.columns().size() + 1];
                for (int i = 0; i < target.columns().size(); i++) {
                    values[i] = cipher.encrypt((String) row.get(target.columns().get(i)));
                }
                values[values.length - 1] = row.get("id");
                args.add(values);
            }
            jdbc.batchUpdate(update, args);
            last = ((Number) rows.get(rows.size() - 1).get("id")).longValue();
        }
    }
}
