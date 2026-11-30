package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.InitialAccountSeed;
import com.company.leave.common.SharedPostgres;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 개인정보 칸 암호화 마이그레이션 V33(칸 넓히기·email_hash 칸), V34(제자리 암호화), V35(입사일·퇴사일)를 실제 PostgreSQL 로 본다.
 * 지키는 규칙: V32 시절 평문이 V34 뒤에는 모두 "v1:" 암호문이고 풀면 원래 값이다, 이메일 지문은 소문자 기준이고
 * 유일·NOT NULL 이다, 로그인 세션은 모두 지워진다, 대소문자만 다른 같은 이메일이 있으면 V34 가 멈추고 아무것도 바꾸지 않는다,
 * V35 뒤 입사일·퇴사일은 TEXT 칸의 암호문이고 풀면 "YYYY-MM-DD" 다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md "구현하며 정한 것"·"추가 결정 (2026-10-30)",
 * docs/developer/developer-reference.html 6-10장.
 * 테스트마다 같은 컨테이너 안에 새 DB 를 만들어 따로 올린다. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("개인정보 암호화 마이그레이션 V33·V34·V35(실제 PostgreSQL)")
class PersonalDataEncryptionMigrationIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("crypto_migration");

    private static final FieldCipher CIPHER = TestCrypto.cipher();

    /** 컨테이너 안에 새 DB 를 만들고 그 DB 에 붙는 연결을 돌려준다(테스트끼리 데이터가 섞이지 않게) */
    private static JdbcTemplate newDatabase(String name) {
        new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()))
                .execute("CREATE DATABASE " + name);
        String url = PG.getJdbcUrl().replace("/" + PG.getDatabaseName(), "/" + name);
        return new JdbcTemplate(new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword()));
    }

    /** V32 구조의 직원 한 명(평문) */
    private static long insertEmployee(JdbcTemplate jdbc, String email, String name, String phone) {
        return jdbc.queryForObject("INSERT INTO employees (email, password_hash, name, phone, hire_date) "
                + "VALUES (?, 'x', ?, ?, DATE '2024-01-02') RETURNING id", Long.class, email, name, phone);
    }

    // 운영 DB 를 올릴 때 실제로 지나는 길이다. 평문이 하나라도 남으면 읽을 때 풀기 오류가 나고, 지문이 틀리면 로그인이 안 된다.
    @Test
    @DisplayName("V32의 평문을 V34가 제자리에서 암호화하고 이메일 지문과 유일 제약을 만들고 세션을 지운다")
    void v34EncryptsV32PlaintextAddsEmailHashAndClearsSessions() {
        // given: V32 까지 올린 DB 에 일곱 표의 개인정보 칸을 평문으로 채우고 로그인 세션 하나
        JdbcTemplate jdbc = newDatabase("upgrade");
        TestCrypto.flyway(jdbc.getDataSource()).target("32").load().migrate();
        // V1 이 넣은 처음 관리 계정은 지우고 이 테스트의 두 명만 둔다(아래에서 "홍길동이 아닌 한 명"을 읽는다)
        InitialAccountSeed.remove(jdbc);
        long hong = insertEmployee(jdbc, "Hong@Company.com", "홍길동", "010-1234-5678");
        insertEmployee(jdbc, "kim@company.com", "김철수", null);
        long typeId = jdbc.queryForObject("INSERT INTO leave_types (code, name, deduct_days, deduct_from_annual, "
                + "annual_deduction_mode) VALUES ('SICK', '병가', 1, false, 'EXHAUST_FIRST') RETURNING id", Long.class);
        jdbc.update("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, days, applied_year, "
                + "reason, cancel_reason) VALUES (?, ?, DATE '2026-03-02', DATE '2026-03-02', 1, 2026, '병원 진료', '일정 변경')",
                hong, typeId);
        jdbc.update("INSERT INTO leave_awards (employee_id, item_name, days, kind, status, reason) "
                + "VALUES (?, '우수 사원', 1, 'GRANT', 'APPROVED', '분기 실적')", hong);
        jdbc.update("INSERT INTO calendar_events (title, start_date, end_date, content) "
                + "VALUES ('홍길동 워크숍', DATE '2026-03-03', DATE '2026-03-03', '회의실 A')");
        jdbc.update("INSERT INTO notifications (employee_id, type, title, message) VALUES (?, 'LEAVE_APPROVED', '승인', '홍길동님 휴가 승인')",
                hong);
        jdbc.update("INSERT INTO audit_logs (actor_id, actor_name, action, detail) VALUES (?, '홍길동', 'LOGIN', '로그인')", hong);
        jdbc.update("INSERT INTO promotion_notices (employee_id, balance_year, period_end, remaining_days, days_left, email) "
                + "VALUES (?, 2026, DATE '2026-12-31', 3, 30, 'Hong@Company.com')", hong);
        jdbc.update("INSERT INTO spring_session VALUES ('p1', 's1', 0, 0, 1800, 9999999999999, 'Hong@Company.com')");

        // when: 최신까지(V33 SQL, V34·V35 자바) 올린다
        TestCrypto.flyway(jdbc.getDataSource()).load().migrate();

        // then: 일곱 표 16칸의 값은 빈칸(null)을 빼고 모두 암호문이다
        for (PersonalDataEncryptionMigration.Target target : PersonalDataEncryptionMigration.TARGETS) {
            for (String column : target.columns()) {
                List<String> values = jdbc.queryForList("SELECT " + column + " FROM " + target.table()
                        + " WHERE " + column + " IS NOT NULL", String.class);
                assertThat(values).as(target.table() + "." + column).allMatch(FieldCipher::isEncrypted);
            }
        }
        // then: 풀면 원래 값이고 대소문자도 그대로다. 빈 전화번호는 빈칸으로 남는다
        Map<String, Object> row = jdbc.queryForMap("SELECT email, name, phone, email_hash FROM employees WHERE id = ?", hong);
        assertThat(CIPHER.decrypt((String) row.get("email"))).isEqualTo("Hong@Company.com");
        assertThat(CIPHER.decrypt((String) row.get("name"))).isEqualTo("홍길동");
        assertThat(CIPHER.decrypt((String) row.get("phone"))).isEqualTo("010-1234-5678");
        assertThat(jdbc.queryForObject("SELECT phone FROM employees WHERE id <> ?", String.class, hong)).isNull();
        assertThat(CIPHER.decrypt(jdbc.queryForObject("SELECT reason FROM leave_requests", String.class))).isEqualTo("병원 진료");
        assertThat(CIPHER.decrypt(jdbc.queryForObject("SELECT detail FROM audit_logs", String.class))).isEqualTo("로그인");
        // then: 지문은 소문자 기준이라 로그인 때 대소문자를 달리 써도 같은 값이다
        assertThat(row.get("email_hash")).isEqualTo(TestCrypto.blindIndex().email("hong@company.com"));
        // then: 지문 칸은 NOT NULL, 예전 이메일 유일 제약과 hr_direct_reason 칸은 없다
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns "
                + "WHERE table_name = 'employees' AND column_name = 'email_hash'", String.class)).isEqualTo("NO");
        assertThat(jdbc.queryForList("SELECT conname FROM pg_constraint WHERE conrelid = 'employees'::regclass", String.class))
                .contains("uq_employees_email_hash").doesNotContain("uq_employees_email");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name = 'leave_requests' AND column_name = 'hr_direct_reason'", Integer.class)).isZero();
        // then: 평문 세션은 남지 않는다(다시 로그인)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session", Integer.class)).isZero();
        // when & then: 대소문자만 다른 같은 이메일은 지문이 같아 DB 가 막는다
        Map<String, String> same = TestCrypto.employee("HONG@company.com", "홍길동2");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, 'x', ?, ?)", same.get("email"), same.get("email_hash"), same.get("name"),
                TestCrypto.date("2024-01-02")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 입사일은 평문 부서·직급과 합치면 사람을 알아볼 수 있어 2026-10-30 에 암호화하기로 했다(V35).
    // 날짜 칸을 글자 칸으로 바꾸므로 글자 모양이 하나라도 다르면 앱이 그 직원을 읽지 못한다.
    @Test
    @DisplayName("V35가 입사일과 퇴사일을 TEXT로 바꾸고 제자리에서 암호화한다")
    void v35ConvertsHireAndResignDatesToTextAndEncrypts() {
        // given: V34 까지 올린 DB 에 퇴사자 1명(퇴사일 있음), 재직자 1명(퇴사일 없음). 이때 두 칸은 아직 날짜 칸이다
        JdbcTemplate jdbc = newDatabase("dates");
        TestCrypto.flyway(jdbc.getDataSource()).target("34").load().migrate();
        Map<String, String> left = TestCrypto.employee("left@company.com", "퇴사자");
        long leftId = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date, "
                + "resigned_date, status) VALUES (?, ?, 'x', ?, DATE '2019-03-04', DATE '2026-06-30', 'RESIGNED') RETURNING id",
                Long.class, left.get("email"), left.get("email_hash"), left.get("name"));
        Map<String, String> active = TestCrypto.employee("active@company.com", "재직자");
        long activeId = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, 'x', ?, DATE '2024-05-13') RETURNING id",
                Long.class, active.get("email"), active.get("email_hash"), active.get("name"));

        // when: 최신까지(V35 자바) 올린다
        TestCrypto.flyway(jdbc.getDataSource()).load().migrate();

        // then: 두 칸은 TEXT, 입사일은 계속 NOT NULL
        assertThat(jdbc.queryForList("SELECT column_name || ':' || data_type || ':' || is_nullable FROM information_schema.columns "
                + "WHERE table_name = 'employees' AND column_name IN ('hire_date', 'resigned_date') ORDER BY column_name", String.class))
                .containsExactly("hire_date:text:NO", "resigned_date:text:YES");
        // then: 값은 암호문이고 풀면 "YYYY-MM-DD", 빈 퇴사일은 NULL 그대로
        Map<String, Object> leftRow = jdbc.queryForMap("SELECT hire_date, resigned_date FROM employees WHERE id = ?", leftId);
        assertThat(CIPHER.decrypt((String) leftRow.get("hire_date"))).isEqualTo("2019-03-04");
        assertThat(CIPHER.decrypt((String) leftRow.get("resigned_date"))).isEqualTo("2026-06-30");
        Map<String, Object> activeRow = jdbc.queryForMap("SELECT hire_date, resigned_date FROM employees WHERE id = ?", activeId);
        assertThat(CIPHER.decrypt((String) activeRow.get("hire_date"))).isEqualTo("2024-05-13");
        assertThat(activeRow.get("resigned_date")).isNull();
        // then: 평문 날짜가 남은 줄이 없다
        assertThat(jdbc.queryForList("SELECT hire_date FROM employees", String.class)).allMatch(FieldCipher::isEncrypted);
    }

    // 예전에는 대소문자가 다르면 다른 계정이었다. 지문은 소문자 기준이라 그대로 두면 유일 제약에서 반쯤 실패한다.
    // 사람이 고칠 수 있게 무엇이 문제인지 알리고, 한 트랜잭션이라 평문이 반만 암호화된 채 남지 않아야 한다.
    @Test
    @DisplayName("대소문자만 다른 같은 이메일이 있으면 V34가 멈추고 데이터는 평문 그대로다")
    void v34StopsOnCaseOnlyDuplicateEmailAndKeepsPlaintext() {
        // given: V32 DB 에 a@company.com 과 A@company.com 두 계정
        JdbcTemplate jdbc = newDatabase("duplicate");
        TestCrypto.flyway(jdbc.getDataSource()).target("32").load().migrate();
        // V1 이 넣은 처음 관리 계정은 지우고 이 테스트의 두 계정만 둔다(아래에서 이메일 전체 목록을 비교한다)
        InitialAccountSeed.remove(jdbc);
        insertEmployee(jdbc, "a@company.com", "가", null);
        insertEmployee(jdbc, "A@company.com", "나", null);

        // when & then: 최신까지 올리면 V34 가 이유를 말하며 멈춘다
        assertThatThrownBy(() -> TestCrypto.flyway(jdbc.getDataSource()).load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("대소문자만 다른 같은 이메일");

        // then: V34 는 되돌려져 이메일·이름은 평문, 지문은 비어 있고 DB 버전은 33 이다
        assertThat(jdbc.queryForList("SELECT email FROM employees ORDER BY id", String.class))
                .containsExactly("a@company.com", "A@company.com");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM employees WHERE email_hash IS NOT NULL", Integer.class)).isZero();
        assertThat(TestCrypto.flyway(jdbc.getDataSource()).load().info().current().getVersion().getVersion()).isEqualTo("33");
    }
}
