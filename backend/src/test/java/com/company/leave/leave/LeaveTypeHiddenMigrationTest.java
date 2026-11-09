package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V15: 휴가 종류에 "동료에게 종류 숨기기"(hidden_from_coworkers). 예전에 코드로 숨기던 병가·경조사는 켜지고,
 * 나머지(관리자가 만든 종류 포함)는 꺼진 채로 시작한다(보안 점검 L15).
 *
 * <p>실제 PostgreSQL(Testcontainers)에서 V14 까지 올린 뒤 종류를 넣고 V15 이후를 적용해, 운영 DB 를 올릴 때
 * 기존 종류의 값이 어떻게 채워지는지 확인한다. Docker 가 없으면 건너뛴다. 커밋 17bebfb.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 종류 숨기기 열 추가(V15)")
class LeaveTypeHiddenMigrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("leave_type_hidden");

    // 코드(SICK·CONDOLENCE)로 숨기던 예전 동작이 V15 이후에도 그대로 이어져야 한다. 병가·경조사가 갑자기 동료에게 보이면 안 된다.
    @Test
    @DisplayName("기존 병가와 경조사만 숨김으로 켜지고 나머지는 꺼진다")
    void hidesOnlyExistingSickAndCondolenceTypes() {
        // given: V14 까지 적용한 DB 에 연차·경조사·병가·공가와 관리자가 만든 난임치료 종류
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        TestCrypto.flyway(ds).target("14").load().migrate();

        insertType(jdbc, "ANNUAL", "연차");
        insertType(jdbc, "CONDOLENCE", "경조사 휴가");
        insertType(jdbc, "SICK", "병가");
        insertType(jdbc, "OFFICIAL", "공가");
        insertType(jdbc, "FERTILITY", "난임치료"); // 관리자가 만든 종류: 이번 변경 뒤 화면에서 직접 켠다

        // when: 남은 마이그레이션(V15~) 적용
        TestCrypto.flyway(ds).load().migrate();

        // then: 경조사·병가만 숨김 켜짐, 연차·공가·난임치료는 꺼짐
        assertThat(jdbc.queryForList(
                "SELECT code || '=' || hidden_from_coworkers FROM leave_types ORDER BY id", String.class))
                .containsExactly("ANNUAL=false", "CONDOLENCE=true", "SICK=true", "OFFICIAL=false", "FERTILITY=false");
    }

    // 준비: V15 전 스키마에 연차처럼 차감하는 휴가 종류 한 줄을 넣는다
    private static void insertType(JdbcTemplate jdbc, String code, String name) {
        jdbc.update("INSERT INTO leave_types (code, name, annual_deduction_mode) VALUES (?, ?, 'DEDUCT')", code, name);
    }
}
