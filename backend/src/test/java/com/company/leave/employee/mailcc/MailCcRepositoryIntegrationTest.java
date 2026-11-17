package com.company.leave.employee.mailcc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.InitialAccountSeed;
import com.company.leave.common.SharedPostgres;
import com.company.leave.common.crypto.TestCrypto;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V16 employee_mail_cc 와 저장소: 통째로 바꾸기, 같은 사람 두 번·본인 고르기는 DB 가 막음, 직원을 지우면 함께 지워짐.
 * <p>서비스 검사를 건너뛴 잘못된 값도 DB 제약(기본 키, 본인 금지 CHECK, ON DELETE CASCADE)이 막는지 실제 PostgreSQL 로 본다.
 * 근거: docs/policy/policy-overview.md 8-1장, 마이그레이션 V16__employee_mail_cc.sql. Docker 가 없으면 건너뛴다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("휴가 메일 참조 표(V16, 실제 PostgreSQL)")
class MailCcRepositoryIntegrationTest {

    /** 공유 PostgreSQL 컨테이너 안의 이 클래스 전용 DB(컨테이너는 통합 테스트 전체가 하나를 같이 쓴다) */
    static final SharedPostgres.Database PG = SharedPostgres.newDatabase("mail_cc");

    private static JdbcTemplate jdbc;
    private static MailCcRepository repository;

    /** 빈 PostgreSQL 에 마이그레이션을 모두 올리고 직원 1~4번을 넣는다. 테스트끼리 이 DB 를 함께 쓴다. */
    @BeforeAll
    static void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        TestCrypto.flyway(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        repository = new MailCcRepository(jdbc);
        // V1 이 넣은 처음 관리 계정(직원 1번)은 지운다: 이 테스트는 직원 1~4번을 직접 넣는다
        InitialAccountSeed.remove(jdbc);
        for (long id = 1; id <= 4; id++) {
            insertEmployee(id, "e" + id + "@company.com", "직원");
        }
    }

    // 직원 행 추가. 이메일·이름은 암호문, email_hash 는 지문으로 넣는다(V34)
    private static void insertEmployee(long id, String email, String name) {
        Map<String, String> sealed = TestCrypto.employee(email, name);
        jdbc.update("INSERT INTO employees (id, email, email_hash, password_hash, name, hire_date) "
                + "VALUES (?, ?, ?, 'x', ?, ?)", id, sealed.get("email"), sealed.get("email_hash"), sealed.get("name"), TestCrypto.date("2024-01-02"));
    }

    // 저장은 "더하기"가 아니라 "바꾸기"다. 예전 행이 남으면 해제한 사람에게도 계속 메일이 간다.
    // 읽는 순서는 저장 시각·ID 순이라 한 번에 저장한 사람들은 고른 순서와 다를 수 있어 순서는 보지 않는다(화면이 정렬해 비교한다, BUG-L10).
    @Test
    @DisplayName("저장하면 통째로 바꾼다")
    void saveReplacesWholeList() {
        // when: 3·2 저장 / then: 두 사람
        repository.replace(1L, List.of(3L, 2L));
        assertThat(repository.findCcIds(1L)).containsExactlyInAnyOrder(3L, 2L);

        // when: 4 만 저장 / then: 3·2 는 사라지고 4 만
        repository.replace(1L, List.of(4L));
        assertThat(repository.findCcIds(1L)).containsExactly(4L);

        // when: 빈 목록 저장 / then: 아무도 없음(재직자 전원에게 보내는 기본)
        repository.replace(1L, List.of());
        assertThat(repository.findCcIds(1L)).isEmpty();
    }

    // 같은 사람이 두 번 들어가면 그 사람에게 참조 메일이 두 통 갈 수 있다. 서비스가 중복을 걸러도 DB 기본 키가 한 번 더 막는다.
    @Test
    @DisplayName("같은 사람을 두 번 넣는 것은 DB가 막는다")
    void dbRejectsDuplicatePerson() {
        // when & then: 4번이 3번을 두 번 고르면 기본 키 위반
        assertThatThrownBy(() -> repository.replace(4L, List.of(3L, 3L)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 서비스 검사가 빠지는 길(다른 코드에서 저장소 직접 호출)이 생겨도 본인에게 참조 메일이 가는 행은 생기지 않아야 한다.
    @Test
    @DisplayName("본인을 참조로 넣는 것은 DB가 막는다")
    void dbRejectsSelfAsCc() {
        // when & then: 2번이 2번을 고르면 CHECK 제약 위반
        assertThatThrownBy(() -> repository.replace(2L, List.of(2L)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 평소에는 직원 행을 지우지 않지만(퇴사는 상태만 바꿈), 지울 때 참조 행이 외래 키로 삭제를 막으면 안 된다.
    @Test
    @DisplayName("직원 행을 지우면 참조도 함께 지워진다")
    void deletingEmployeeRowCascadesToCc() {
        // given: 임시 직원 9번을 3번이 참조로 고름
        insertEmployee(9, "e9@company.com", "임시");
        repository.replace(3L, List.of(9L));

        // when: 9번 직원 행 삭제
        jdbc.update("DELETE FROM employees WHERE id = 9");

        // then: 3번의 참조 목록도 비었다
        assertThat(repository.findCcIds(3L)).isEmpty();
    }
}
