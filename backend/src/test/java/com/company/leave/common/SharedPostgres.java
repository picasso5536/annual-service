package com.company.leave.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 통합 테스트가 함께 쓰는 PostgreSQL 컨테이너 하나.
 *
 * <p>예전에는 통합 테스트 클래스마다 {@code @Container} 로 컨테이너를 따로 띄워, 15개 클래스를 돌리면
 * PostgreSQL 이 15번 켜지고 꺼졌다(느리고 메모리를 많이 쓴다). 이제는 처음 쓰는 테스트가 컨테이너를 한 번만 켜고,
 * 클래스마다 그 안에 자기 DB({@code it_이름})를 하나씩 만들어 쓴다. DB 가 다르니 테스트끼리 데이터가 섞이지 않는다.
 *
 * <p>컨테이너는 직접 끄지 않는다. 테스트 JVM 이 끝나면 Testcontainers 의 정리 컨테이너(Ryuk)가 지운다.
 * 클래스에는 {@code @Testcontainers(disabledWithoutDocker = true)} 를 그대로 두어 Docker 가 없으면 건너뛴다.
 */
public final class SharedPostgres {

    private static PostgreSQLContainer container;

    private SharedPostgres() {
    }

    /**
     * 클래스 하나가 쓸 DB 를 예약한다. 실제 컨테이너와 DB 는 처음 주소를 물을 때 만든다
     * (Docker 가 없어 테스트를 건너뛸 때는 아무것도 켜지 않게).
     *
     * @param name DB 이름 뒤에 붙일 짧은 영어 이름(소문자·숫자·밑줄). 실제 DB 이름은 {@code it_} + name
     */
    public static Database newDatabase(String name) {
        if (!name.matches("[a-z0-9_]+")) {
            throw new IllegalArgumentException("DB 이름은 소문자·숫자·밑줄만: " + name);
        }
        return new Database("it_" + name);
    }

    private static synchronized PostgreSQLContainer container() {
        if (container == null) {
            PostgreSQLContainer pg = new PostgreSQLContainer("postgres:16-alpine");
            pg.start();
            container = pg;
        }
        return container;
    }

    /** 공유 컨테이너 안의 DB 하나. 예전 컨테이너 필드({@code PG})와 같은 이름의 메서드를 둬서 테스트 본문은 그대로 둔다 */
    public static final class Database {

        private final String name;
        private boolean created;

        private Database(String name) {
            this.name = name;
        }

        private synchronized PostgreSQLContainer ready() {
            PostgreSQLContainer pg = container();
            if (!created) {
                try (Connection conn = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                        Statement st = conn.createStatement()) {
                    st.execute("CREATE DATABASE " + name);
                } catch (SQLException e) {
                    throw new IllegalStateException("테스트 DB 를 만들지 못했습니다: " + name, e);
                }
                created = true;
            }
            return pg;
        }

        public String getJdbcUrl() {
            PostgreSQLContainer pg = ready();
            return "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                    + "/" + name;
        }

        public String getUsername() {
            return ready().getUsername();
        }

        public String getPassword() {
            return ready().getPassword();
        }

        public String getHost() {
            return ready().getHost();
        }

        public Integer getMappedPort(int originalPort) {
            return ready().getMappedPort(originalPort);
        }

        public String getDatabaseName() {
            return name;
        }
    }
}
