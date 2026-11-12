package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.InitialAccountSeed;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V20: 권한(employees.role)과 부서장(departments.lead_id)을 직원 | 부서 | 권한 매핑(employee_department_roles, V36 부터 role_assignments)으로 옮긴다.
 * <p>지키는 규칙: 부서장 → 그 부서의 팀장 줄, 인사관리자·시스템 관리자 → 최상위 부서의 줄, 맡은 부서 없는 팀장·사원 → 줄 없음,
 * 한 부서에 팀장 줄은 하나(DB 제약). 근거: docs/decisions/2026-10-23-department-role-mapping.md. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("권한 매핑 테이블 마이그레이션(V20)")
class DepartmentRoleMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("department_role");

    // 로컬 DB 처럼 인사관리자가 경영지원팀 부서장을 겸하던 데이터가 "MLsoft 인사관리자 + 경영지원팀 팀장" 두 줄이 되어야 한다.
    // 팀장 권한만 있고 맡은 부서가 없던 사람(퇴사한 팀장 등)은 줄이 없어 사원이 된다.
    @Test
    @DisplayName("부서장과 회사 전체 권한이 매핑 줄로 옮겨지고 예전 열은 없어진다")
    void movesLeadAndCompanyRolesToMappingRowsAndDropsOldColumns() {
        // given: V19 까지 올린 DB 에 MLsoft › 경영지원팀 › 1팀, 시스템 관리자·인사관리자(경영지원팀장)·1팀장·맡은 부서 없는 팀장·사원
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        TestCrypto.flyway(ds).target("19").load().migrate();
        // V1 이 넣은 처음 관리 계정·부서(전체)는 지우고 이 테스트의 조직만 둔다(번호 1번과 최상위 부서가 겹친다)
        InitialAccountSeed.remove(jdbc);
        jdbc.update("INSERT INTO departments (id, name) VALUES (1, 'MLsoft')");
        jdbc.update("INSERT INTO departments (id, name, parent_id) VALUES (2, '경영지원팀', 1)");
        jdbc.update("INSERT INTO departments (id, name, parent_id) VALUES (3, '1팀', 2)");
        insertPerson(jdbc, 1, "admin", "SYSTEM_ADMIN", 1);
        insertPerson(jdbc, 2, "hr@company.com", "HR_ADMIN", 2);
        insertPerson(jdbc, 3, "lead@company.com", "TEAM_LEAD", 3);
        insertPerson(jdbc, 4, "old@company.com", "TEAM_LEAD", 3);
        insertPerson(jdbc, 5, "emp@company.com", "EMPLOYEE", 3);
        jdbc.update("UPDATE departments SET lead_id = 2 WHERE id = 2");
        jdbc.update("UPDATE departments SET lead_id = 3 WHERE id = 3");

        // when: V20 부터 끝까지 올린다(V36 에서 표 이름이 role_assignments 로 바뀐다)
        TestCrypto.flyway(ds).load().migrate();

        // then: 줄은 (직원, 부서, 권한) 네 개, 예전 열과 예전 표 이름은 없다
        assertThat(jdbc.queryForList("SELECT employee_id || '-' || department_id || '-' || role "
                + "FROM role_assignments ORDER BY employee_id, role", String.class))
                .containsExactly("1-1-SYSTEM_ADMIN", "2-1-HR_ADMIN", "2-2-TEAM_LEAD", "3-3-TEAM_LEAD");
        assertThat(columnExists(jdbc, "employees", "role")).isFalse();
        assertThat(columnExists(jdbc, "departments", "lead_id")).isFalse();
        assertThat(tableExists(jdbc, "employee_department_roles")).isFalse();

        // when & then: 같은 부서에 팀장 줄을 하나 더 넣으면 커밋 때 막힌다(한 부서에 팀장 한 명)
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO role_assignments (employee_id, department_id, role) VALUES (5, 3, 'TEAM_LEAD')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** V20 이전 구조로 직원 한 명(권한 열 포함)을 넣는다. */
    private static void insertPerson(JdbcTemplate jdbc, long id, String email, String role, long departmentId) {
        jdbc.update("INSERT INTO employees (id, email, password_hash, name, hire_date, role, department_id) "
                + "VALUES (?, ?, 'x', '직원', DATE '2024-01-02', ?, ?)", id, email, role, departmentId);
    }

    private static boolean tableExists(JdbcTemplate jdbc, String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM information_schema.tables "
                + "WHERE table_name = ?)", Boolean.class, table));
    }

    private static boolean columnExists(JdbcTemplate jdbc, String table, String column) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM information_schema.columns "
                + "WHERE table_name = ? AND column_name = ?)", Boolean.class, table, column));
    }
}
