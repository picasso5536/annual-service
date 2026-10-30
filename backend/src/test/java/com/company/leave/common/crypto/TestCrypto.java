package com.company.leave.common.crypto;

import java.time.LocalDate;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.hibernate.cfg.AvailableSettings;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;

/**
 * 실제 DB 테스트(Testcontainers)용 개인정보 암호화 도우미. 테스트 키 하나로 앱과 같은 암호화를 준비한다.
 * <ul>
 *   <li>{@link #flyway(DataSource)}: SQL 마이그레이션에 자바 마이그레이션 V34 를 더한 Flyway(앱은 Spring Boot 가 더해 준다)</li>
 *   <li>{@link #useSpringBeans}: Hibernate 가 변환기·리스너를 테스트 키 부품으로 만들게 한다(앱은 Spring Boot 가 자동으로 해 준다)</li>
 *   <li>{@link Beans}: 직원 저장소(EmployeeRepositoryImpl)처럼 스프링 빈으로 부품을 받는 곳에 줄 빈</li>
 *   <li>{@link #employee}: SQL 로 직원을 넣을 때 쓸 암호문 이메일·이름과 지문, {@link #date}: 암호문 입사일·퇴사일</li>
 * </ul>
 */
public final class TestCrypto {

    public static final String KEY = DataKeysTest.KEY;

    private static final DataKeys KEYS = new DataKeys(new CryptoProperties(KEY));
    private static final FieldCipher CIPHER = new FieldCipher(KEYS);
    private static final BlindIndex BLIND_INDEX = new BlindIndex(KEYS);

    private TestCrypto() {
    }

    public static FieldCipher cipher() {
        return CIPHER;
    }

    public static BlindIndex blindIndex() {
        return BLIND_INDEX;
    }

    /** 앱과 같은 마이그레이션 묶음(SQL + 자바 V34·V35) */
    public static FluentConfiguration flyway(DataSource dataSource) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .javaMigrations(new PersonalDataEncryptionMigration(CIPHER, BLIND_INDEX),
                        new EmployeeDateEncryptionMigration(CIPHER));
    }

    /** Hibernate 가 @Convert 변환기와 엔티티 리스너를 테스트 키 부품을 넣어 만들게 한다(생성자 주입) */
    public static void useSpringBeans(LocalContainerEntityManagerFactoryBean emf) {
        emf.getJpaPropertyMap().put(AvailableSettings.BEAN_CONTAINER, beanContainer());
    }

    /** 테스트 키 부품만 든 빈 공장. 변환기·리스너 생성자가 FieldCipher·BlindIndex 를 여기서 받는다 */
    public static SpringBeanContainer beanContainer() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("fieldCipher", CIPHER);
        beans.registerSingleton("blindIndex", BLIND_INDEX);
        return new SpringBeanContainer(beans);
    }

    /** SQL 로 넣을 직원 칸: email·name 은 암호문, email_hash 는 지문 */
    public static Map<String, String> employee(String email, String name) {
        return Map.of("email", CIPHER.encrypt(email), "name", CIPHER.encrypt(name), "email_hash", BLIND_INDEX.email(email));
    }

    /** SQL 로 넣을 입사일·퇴사일 칸(V35 부터 암호문). 예: {@code date("2024-01-02")} */
    public static String date(String isoDate) {
        return CIPHER.encrypt(LocalDate.parse(isoDate).toString());
    }

    /** 스프링 빈으로 받을 부품(테스트 키) */
    @Configuration
    @Import({DataKeys.class, FieldCipher.class, BlindIndex.class})
    public static class Beans {

        @Bean
        CryptoProperties cryptoProperties() {
            return new CryptoProperties(KEY);
        }
    }
}
