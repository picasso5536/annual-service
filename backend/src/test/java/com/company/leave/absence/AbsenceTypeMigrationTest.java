package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V38 휴직 표(2026-11-17 결정, docs/decisions/2026-11-17-leave-of-absence.md 결정 2·"저장 방식").
 * <ul>
 *   <li>기본 휴직 종류 다섯 가지가 결정 표의 값 그대로 한 번만 들어간다(이미 쓰던 DB 에도 들어가고, 지운 종류는 되살아나지 않는다)</li>
 *   <li>최대 기간은 숫자·단위를 함께 두거나 함께 비워야 한다(DB 제약). 숫자는 1~3650(10년, 2026-11-20 사용자 결정(점검 L1): 모두 10년)</li>
 *   <li>종류를 지워도 휴직 기록은 스냅샷과 함께 남고 종류 연결만 비워진다</li>
 * </ul>
 * 실제 PostgreSQL(Testcontainers)이 필요해 Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴직 표 만들기(V38)")
class AbsenceTypeMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("absence_types");

    private static JdbcTemplate jdbc;

    // 공통 준비: 모든 마이그레이션을 적용한다
    @BeforeAll
    static void setUp() {
        DataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        TestCrypto.flyway(ds).load().migrate();
    }

    // 기본값은 결정 표 그대로여야 한다. 특히 육아휴직 18개월·가족돌봄휴직 90일·병역 휴직 "비율 차감"(법제처 해석
    // 20-0289)·약정 휴직 사유 필수를 틀리기 쉽다(2026-11-19 사용자 결정으로 다섯 가지).
    @Test
    @DisplayName("기본 휴직 종류 다섯 가지가 결정 표의 값으로 들어간다")
    void seedsFiveDefaultTypes() {
        // when: 목록 순서대로 읽는다
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT name, category, counts_as_attendance, max_amount, "
                + "max_unit, reason_required FROM absence_types ORDER BY sort_order, id");

        // then: 육아휴직 · 가족돌봄휴직 · 업무상 재해 휴직 · 병역 휴직 · 약정 휴직(개인 사유)
        assertThat(rows).extracting(r -> r.get("name"), r -> r.get("category"), r -> r.get("counts_as_attendance"),
                        r -> r.get("max_amount"), r -> r.get("max_unit"), r -> r.get("reason_required"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("육아휴직", "STATUTORY", true, 18, "MONTHS", false),
                        org.assertj.core.groups.Tuple.tuple("가족돌봄휴직", "STATUTORY", false, 90, "DAYS", false),
                        org.assertj.core.groups.Tuple.tuple("업무상 재해 휴직", "STATUTORY", true, null, null, false),
                        org.assertj.core.groups.Tuple.tuple("병역 휴직", "STATUTORY", false, null, null, false),
                        org.assertj.core.groups.Tuple.tuple("약정 휴직(개인 사유)", "CONTRACTUAL", false, null, null,
                                true));
    }

    // 서비스가 막더라도 SQL 로 직접 넣는 값(복원·수동 수정)도 "18"만 있고 단위가 없으면 안 된다.
    @Test
    @DisplayName("최대 기간의 숫자만 있거나 단위만 있으면 DB 가 거절한다")
    void rejectsHalfOfMaxPair() {
        // when & then: 숫자만, 단위만 모두 제약 위반
        assertThatThrownBy(() -> jdbc.update("INSERT INTO absence_types (name, category, counts_as_attendance, "
                + "max_amount) VALUES ('숫자만', 'CONTRACTUAL', FALSE, 18)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO absence_types (name, category, counts_as_attendance, "
                + "max_unit) VALUES ('단위만', 'CONTRACTUAL', FALSE, 'DAYS')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 2026-11-20 사용자 결정(점검 L1): 모두 10년. 화면·서비스가 받는 상한 3650일과 V38 DB 제약(1~3650)이 같아야 한다.
    // 제약이 더 좁으면 화면에서 받은 값이 DB 에서 500 으로 깨지고, 넓으면 SQL 로 넣은 값이 절대 상한(10년)을 넘는다.
    @Test
    @DisplayName("최대 기간 3650일은 들어가고 3651일은 DB 가 거절한다")
    void maxAmountAllowsUpTo3650() {
        // when: 3650일 종류 추가
        int inserted = jdbc.update("INSERT INTO absence_types (name, category, counts_as_attendance, max_amount, "
                + "max_unit) VALUES ('십년 휴직', 'CONTRACTUAL', FALSE, 3650, 'DAYS')");

        // then: 한 줄 들어감(기본 다섯 종류를 세는 테스트와 섞이지 않게 바로 지운다)
        assertThat(inserted).isEqualTo(1);
        jdbc.update("DELETE FROM absence_types WHERE name = '십년 휴직'");
        // when & then: 3651일은 제약 위반
        assertThatThrownBy(() -> jdbc.update("INSERT INTO absence_types (name, category, counts_as_attendance, "
                + "max_amount, max_unit) VALUES ('넘는 휴직', 'CONTRACTUAL', FALSE, 3651, 'DAYS')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 종류를 지워도 지난 휴직의 연차 계산은 스냅샷(구분·연차 계산)으로 해야 하므로 기록이 남아야 한다.
    @Test
    @DisplayName("종류를 지워도 휴직 기록은 스냅샷과 함께 남는다")
    void deletingTypeKeepsRecordSnapshot() {
        // given: 직원 한 명과 "임시 휴직" 종류로 승인된 휴직 기록
        Map<String, String> sealed = TestCrypto.employee("absence@company.com", "휴직 직원");
        long employeeId = jdbc.queryForObject("INSERT INTO employees (email, email_hash, password_hash, name, hire_date) "
                        + "VALUES (?, ?, 'x', ?, ?) RETURNING id", Long.class,
                sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2024-01-02"));
        long typeId = jdbc.queryForObject("INSERT INTO absence_types (name, category, counts_as_attendance) "
                + "VALUES ('임시 휴직', 'CONTRACTUAL', FALSE) RETURNING id", Long.class);
        long recordId = jdbc.queryForObject("INSERT INTO leave_of_absences (employee_id, type_id, type_name, category, "
                + "counts_as_attendance, start_date, end_date, kind, status) VALUES (?, ?, '임시 휴직', 'CONTRACTUAL', "
                + "FALSE, DATE '2026-03-02', DATE '2026-04-30', 'REGISTER', 'APPROVED') RETURNING id", Long.class,
                employeeId, typeId);

        // when: 종류를 지운다
        jdbc.update("DELETE FROM absence_types WHERE id = ?", typeId);

        // then: 기록은 남고 종류 연결만 비었다
        Map<String, Object> row = jdbc.queryForMap("SELECT type_id, type_name, counts_as_attendance "
                + "FROM leave_of_absences WHERE id = ?", recordId);
        assertThat(row.get("type_id")).isNull();
        assertThat(row.get("type_name")).isEqualTo("임시 휴직");
        assertThat(row.get("counts_as_attendance")).isEqualTo(false);
    }
}
