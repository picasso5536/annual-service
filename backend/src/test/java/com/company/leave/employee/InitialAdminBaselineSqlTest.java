package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 마이그레이션 V1 의 처음 관리 계정 INSERT(2026-11-12 선임 지시)를 DB 없이 글자로 확인한다.
 * <p>지키는 규칙: 처음 관리 계정은 아이디 admin · 비밀번호 admin1234! 이고, 앱과 같은 BCrypt 기본 강도(10)로 만든 해시다.
 * 시스템 계정이고 비밀번호 변경 요구가 켜져 있으며 최상위 부서 "전체"에 SYSTEM_ADMIN 줄이 있다.
 * 실제 DB 에서 V36 까지 올린 모양은 InitialAdminAccountMigrationTest(Docker 필요)가 본다.
 * <p>근거: docs/decisions/2026-11-12-initial-admin-account.md, backend/src/main/resources/db/migration/README.md.
 */
@DisplayName("V1 처음 관리 계정 INSERT")
class InitialAdminBaselineSqlTest {

    // 해시를 손으로 넣었으므로 잘못 붙여 넣으면 아무도 로그인하지 못한다. 강도가 앱 기본값과 다르면 로그인 응답 시간이 달라진다.
    @Test
    @DisplayName("관리 계정 비밀번호 해시는 admin1234! 와 맞고 앱 기본 강도 10이다")
    void adminPasswordHashMatchesDefaultPasswordWithDefaultStrength() throws IOException {
        // given: V1 파일에서 employees INSERT 의 BCrypt 해시
        Matcher hash = Pattern.compile("'(\\$2[aby]\\$(\\d\\d)\\$[./A-Za-z0-9]{53})'").matcher(baseline());
        assertThat(hash.find()).as("V1 에 BCrypt 해시가 있다").isTrue();

        // when: 앱과 같은 기본 BCryptPasswordEncoder 로 비교한다
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

        // then: admin1234! 와 맞고 비슷한 값과는 맞지 않으며 강도는 10이다
        assertThat(encoder.matches("admin1234!", hash.group(1))).isTrue();
        assertThat(encoder.matches("admin1234", hash.group(1))).isFalse();
        assertThat(hash.group(2)).isEqualTo("10");
    }

    // 이 줄이 하나라도 빠지면 첫 로그인 변경 강제(필터)가 걸리지 않거나 관리 기능을 쓸 수 없는 계정이 된다.
    @Test
    @DisplayName("관리 계정은 최상위 부서 전체 소속 시스템 계정이고 변경 요구와 SYSTEM_ADMIN 줄을 가진다")
    void adminIsSystemAccountInTopDepartmentWithChangeRequiredAndSystemAdminRole() throws IOException {
        // given: V1 파일 전체(줄바꿈 차이는 없앤다)
        String sql = baseline().replace("\r", "");

        // when & then: 최상위 부서 "전체"(상위 없음)
        assertThat(sql).contains("INSERT INTO departments (name, parent_id, sort_order) VALUES ('전체', NULL, 0);");
        // when & then: 아이디 admin, 이름 시스템관리자, 입사일은 설치한 날, 시스템 계정, 비밀번호 변경 요구
        assertThat(sql).containsPattern("SELECT 'admin', '\\$2a\\$10\\$[^']+', '시스템관리자', d\\.id, CURRENT_DATE, TRUE, TRUE");
        assertThat(sql).contains("INSERT INTO employees (email, password_hash, name, department_id, hire_date, "
                + "system_account, password_change_required)");
        // when & then: 권한 줄(V11 이 employees.role, V20 이 최상위 부서의 권한 매핑 줄로 옮긴다)
        assertThat(sql).contains("SELECT e.id, 'SYSTEM_ADMIN' FROM employees e WHERE e.email = 'admin';");
    }

    private static String baseline() throws IOException {
        try (InputStream in = InitialAdminBaselineSqlTest.class.getResourceAsStream("/db/migration/V1__baseline.sql")) {
            assertThat(in).as("V1__baseline.sql 이 클래스패스에 있다").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
