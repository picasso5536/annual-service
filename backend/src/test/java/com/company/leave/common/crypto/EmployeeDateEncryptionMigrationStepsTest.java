package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 입사일·퇴사일 암호화 마이그레이션(V35): 칸을 TEXT 로 바꾼 뒤 기존 날짜를 그 자리에서 암호화한다.
 * DB 없이 JdbcTemplate 을 흉내 내 어떤 순서·값으로 바꾸는지만 본다(실제 DB 확인은 Docker 테스트).
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md "추가 결정 (2026-10-30)".
 */
@DisplayName("입사일·퇴사일 암호화 마이그레이션(V35)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeDateEncryptionMigrationStepsTest {

    private static final String SELECT = "SELECT id, hire_date, resigned_date FROM employees ";

    private final FieldCipher cipher = FieldCipherTest.cipherWith(DataKeysTest.KEY);
    private final EmployeeDateEncryptionMigration migration = new EmployeeDateEncryptionMigration(cipher);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private static Map<String, Object> row(long id, String hireDate, String resignedDate) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("hire_date", hireDate);
        row.put("resigned_date", resignedDate);
        return row;
    }

    // 날짜 칸은 암호문을 담을 수 없다. 칸을 먼저 TEXT 로 바꾸고, 글자 모양은 DB 표시 설정과 상관없이 "YYYY-MM-DD" 여야 풀 때 날짜로 읽힌다
    @Test
    @SuppressWarnings("unchecked")
    void 칸을_TEXT_로_바꾼_뒤_입사일과_퇴사일을_암호화하고_빈_퇴사일은_NULL_로_둔다() {
        // given: 퇴사자 1명, 재직자 1명(퇴사일 없음)
        when(jdbc.queryForList(startsWith(SELECT), eq(0L))).thenReturn(List.of(
                row(1L, "2019-03-04", "2026-06-30"),
                row(2L, "2024-05-13", null)));
        when(jdbc.queryForList(startsWith(SELECT), longThat(id -> id > 0))).thenReturn(List.of());

        // when: 마이그레이션
        migration.migrate(jdbc);

        // then: 칸 바꾸기(to_char) 다음에 암호화 UPDATE
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).execute(eq(EmployeeDateEncryptionMigration.ALTER));
        ArgumentCaptor<List<Object[]>> args = ArgumentCaptor.forClass(List.class);
        order.verify(jdbc).batchUpdate(eq("UPDATE employees SET hire_date = ?, resigned_date = ? WHERE id = ?"), args.capture());
        assertThat(EmployeeDateEncryptionMigration.ALTER)
                .contains("hire_date TYPE TEXT USING to_char(hire_date, 'YYYY-MM-DD')")
                .contains("resigned_date TYPE TEXT USING to_char(resigned_date, 'YYYY-MM-DD')");
        // then: 값은 암호문이고 풀면 원래 날짜 글자, 빈 퇴사일은 NULL
        Object[] resigned = args.getValue().get(0);
        Object[] active = args.getValue().get(1);
        assertThat(cipher.decrypt((String) resigned[0])).isEqualTo("2019-03-04");
        assertThat(cipher.decrypt((String) resigned[1])).isEqualTo("2026-06-30");
        assertThat(resigned[2]).isEqualTo(1L);
        assertThat(cipher.decrypt((String) active[0])).isEqualTo("2024-05-13");
        assertThat(active[1]).isNull();
    }

    // 직원이 없는 새 DB(처음 설치)에서도 칸 바꾸기만 하고 멈추지 않아야 한다
    @Test
    void 직원이_없으면_칸만_바꾸고_UPDATE_는_하지_않는다() {
        // given: 빈 표
        when(jdbc.queryForList(startsWith(SELECT), eq(0L))).thenReturn(List.of());

        // when: 마이그레이션
        migration.migrate(jdbc);

        // then: ALTER 만
        verify(jdbc).execute(EmployeeDateEncryptionMigration.ALTER);
        verify(jdbc, never()).batchUpdate(anyString(), anyList());
    }

    // V34 다음 번호여야 한다. 같은 번호면 Flyway 가 켜지지 않고, 앞 번호면 옛 DB 에서 건너뛴다
    @Test
    void 버전은_V34_다음인_35_다() {
        // when & then: 35
        assertThat(migration.getVersion().getVersion()).isEqualTo("35");
    }
}
