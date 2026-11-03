package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 개인정보 칸 암호화 마이그레이션(V34): 기존 평문을 그 자리에서 암호화하고 이메일 지문을 채운 뒤 중복 금지를 걸고 세션을 지운다.
 * DB 없이 JdbcTemplate 을 흉내 내 어떤 값으로 UPDATE 하는지만 본다(실제 DB 확인은 Docker 테스트).
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md "기능에 생기는 영향"의 기존 데이터.
 */
@DisplayName("개인정보 칸 암호화 마이그레이션(V34)")
class PersonalDataEncryptionMigrationStepsTest {

    private final FieldCipher cipher = FieldCipherTest.cipherWith(DataKeysTest.KEY);
    private final BlindIndex blindIndex = new BlindIndex(new DataKeys(new CryptoProperties(DataKeysTest.KEY)));
    private final PersonalDataEncryptionMigration migration = new PersonalDataEncryptionMigration(cipher, blindIndex);

    private JdbcTemplate jdbc;
    /** 표 이름 → 그 표에 들어 있는 줄(id 와 칸 값) */
    private final Map<String, List<Map<String, Object>>> tables = new HashMap<>();

    /** 표마다 줄을 돌려주는 가짜 JdbcTemplate. 다음 묶음(id > 마지막 id)은 비어 있게 한다 */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        jdbc = mock(JdbcTemplate.class);
        for (PersonalDataEncryptionMigration.Target target : PersonalDataEncryptionMigration.TARGETS) {
            tables.put(target.table(), new ArrayList<>());
            String select = "SELECT id, " + String.join(", ", target.columns()) + " FROM " + target.table();
            when(jdbc.queryForList(startsWith(select + " "), eq(0L))).thenAnswer(inv -> tables.get(target.table()));
            when(jdbc.queryForList(startsWith(select + " "), longThan0())).thenReturn(List.of());
        }
        when(jdbc.query(eq("SELECT id, email FROM employees ORDER BY id"), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<Object[]> mapper = inv.getArgument(1);
            List<Object[]> out = new ArrayList<>();
            for (Map<String, Object> row : tables.get("employees")) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString("email")).thenReturn((String) row.get("email"));
                when(rs.getLong("id")).thenReturn((Long) row.get("id"));
                out.add(mapper.mapRow(rs, 0));
            }
            return out;
        });
        when(jdbc.queryForObject(startsWith("SELECT count(*) FROM (SELECT email_hash"), eq(Long.class))).thenReturn(0L);
    }

    private static long longThan0() {
        return org.mockito.ArgumentMatchers.longThat(id -> id > 0);
    }

    private static Map<String, Object> row(long id, Object... columnValues) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        for (int i = 0; i < columnValues.length; i += 2) {
            row.put((String) columnValues[i], columnValues[i + 1]);
        }
        return row;
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> updatesOf(String sql) {
        ArgumentCaptor<List<Object[]>> args = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(eq(sql), args.capture());
        return args.getValue();
    }

    // 핵심: 칸마다 평문이 암호문으로 바뀌고, 풀면 원래 값이다. 비어 있는 전화번호는 NULL 그대로
    @Test
    @DisplayName("직원의 이메일 이름 전화번호를 암호화하고 NULL 은 그대로 둔다")
    void encryptsEmployeeEmailNamePhoneAndKeepsNull() {
        // given: 전화번호가 없는 직원 한 명
        tables.get("employees").add(row(1L, "email", "Hong@Company.com", "name", "홍길동", "phone", null));

        // when: 마이그레이션
        migration.migrate(jdbc);

        // then: email·name 은 암호문(풀면 원래 값), phone 은 NULL, 마지막 값은 id
        Object[] values = updatesOf("UPDATE employees SET email = ?, name = ?, phone = ? WHERE id = ?").get(0);
        assertThat((String) values[0]).startsWith("v1:");
        assertThat(cipher.decrypt((String) values[0])).isEqualTo("Hong@Company.com");
        assertThat(cipher.decrypt((String) values[1])).isEqualTo("홍길동");
        assertThat(values[2]).isNull();
        assertThat(values[3]).isEqualTo(1L);
    }

    // 로그인은 지문으로 찾으므로 지문은 평문 이메일(소문자)로 만들어야 한다. 암호문으로 만들면 아무도 로그인하지 못한다
    @Test
    @DisplayName("이메일 지문은 평문 이메일로 만든다")
    void emailHashIsBuiltFromPlainEmail() {
        // given: 대문자가 섞인 이메일
        tables.get("employees").add(row(1L, "email", "Hong@Company.com", "name", "홍길동", "phone", null));

        // when: 마이그레이션
        migration.migrate(jdbc);

        // then: 소문자 이메일의 지문과 같다
        Object[] values = updatesOf("UPDATE employees SET email_hash = ? WHERE id = ?").get(0);
        assertThat(values[0]).isEqualTo(blindIndex.email("hong@company.com"));
        assertThat(values[1]).isEqualTo(1L);
    }

    // 이 시점의 값은 모두 평문이다. 사용자가 사유에 "v1:" 로 시작하는 글을 썼어도 건너뛰면 나중에 풀 때 오류가 난다
    @Test
    @DisplayName("v1 로 시작하는 평문도 건너뛰지 않고 암호화한다")
    void encryptsPlaintextStartingWithV1Too() {
        // given: "v1:" 로 시작하는 휴가 사유
        tables.get("leave_requests").add(row(5L, "reason", "v1: 개인 사정", "reject_reason", null, "cancel_reason", null));

        // when: 마이그레이션
        migration.migrate(jdbc);

        // then: 암호화되어 풀면 원래 글
        Object[] values = updatesOf("UPDATE leave_requests SET reason = ?, reject_reason = ?, cancel_reason = ? WHERE id = ?")
                .get(0);
        assertThat(cipher.decrypt((String) values[0])).isEqualTo("v1: 개인 사정");
    }

    // 대소문자만 다른 이메일이 둘이면 지문이 같아 중복 금지를 걸 수 없다. 이메일은 오류 문장(로그)에 남기지 않는다
    @Test
    @DisplayName("대소문자만 다른 이메일이 있으면 멈추고 오류 문장에 이메일을 넣지 않는다")
    void stopsOnCaseOnlyDuplicateEmailsWithoutEmailInMessage() {
        // given: 지문이 같은 이메일 한 쌍
        tables.get("employees").add(row(1L, "email", "hong@company.com", "name", "홍길동", "phone", null));
        tables.get("employees").add(row(2L, "email", "HONG@company.com", "name", "홍길동2", "phone", null));
        when(jdbc.queryForObject(startsWith("SELECT count(*) FROM (SELECT email_hash"), eq(Long.class))).thenReturn(1L);

        // when & then: 1쌍이라고 알리고 멈춘다(암호화·제약 추가까지 가지 않는다)
        assertThatThrownBy(() -> migration.migrate(jdbc))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("1쌍")
                .hasMessageNotContaining("hong@");
        verify(jdbc, never()).execute(startsWith("ALTER TABLE"));
    }

    // 암호화를 다 한 뒤에 제약을 걸고, 평문이 든 옛 세션은 지운다(이제부터 세션은 암호문으로 저장해 옛 것은 못 읽는다)
    @Test
    @DisplayName("지문 칸에 NOT NULL 과 중복 금지를 걸고 세션을 모두 지운다")
    void addsNotNullAndUniqueToHashAndClearsSessions() {
        // when: 마이그레이션(줄 없음)
        migration.migrate(jdbc);

        // then: 두 제약 뒤 세션 삭제
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).execute("ALTER TABLE employees ALTER COLUMN email_hash SET NOT NULL");
        order.verify(jdbc).execute("ALTER TABLE employees ADD CONSTRAINT uq_employees_email_hash UNIQUE (email_hash)");
        order.verify(jdbc).update("DELETE FROM spring_session");
        verify(jdbc, never()).batchUpdate(anyString(), anyList());
    }

    // 결정 문서의 "암호화하는 칸"(세션 표 제외) 16칸이 빠짐없이 들어 있어야 한다
    @Test
    @DisplayName("암호화할 칸은 결정 문서의 16칸이다")
    void encryptedColumnsAreThe16FromDecision() {
        // when: 표마다 칸 수를 센다
        int columns = PersonalDataEncryptionMigration.TARGETS.stream().mapToInt(t -> t.columns().size()).sum();

        // then: 16칸, 7개 표
        assertThat(columns).isEqualTo(16);
        assertThat(PersonalDataEncryptionMigration.TARGETS).hasSize(7);
    }
}
