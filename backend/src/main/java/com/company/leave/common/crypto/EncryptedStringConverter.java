package com.company.leave.common.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * 엔티티 칸 자동 암호화 = JPA 변환기다. 칸에 {@code @Convert(converter = EncryptedStringConverter.class)} 를 달면
 * JPA 가 INSERT·UPDATE 직전에 암호화하고, 조회해서 엔티티에 담을 때 복호화한다. 서비스 코드는 평문만 본다.
 * <ul>
 *   <li>메서드 AOP 대신 이 방식을 쓴 이유: 엔티티 값이 늘 평문이라 dirty checking 으로 평문이 다시 저장될 일이 없고,
 *       JPA 를 거치는 모든 읽기·쓰기에 걸려 빠뜨릴 곳이 없다.</li>
 *   <li>JPA 를 거치지 않는 SQL(native query, JdbcTemplate)에는 걸리지 않는다.</li>
 *   <li>JPQL·조건 검색에서 이 칸을 비교하면 검색어도 새 nonce 로 암호화되어 절대 맞지 않는다. 찾기는 자바에서 하거나
 *       {@link BlindIndex} 지문 칸으로 한다.</li>
 * </ul>
 * Spring Boot 가 Hibernate 에 Spring 빈 컨테이너를 넘기므로 생성자로 {@link FieldCipher} 를 받는다.
 */
@Converter
public class EncryptedStringConverter implements AttributeConverter<String, String> {

    private final FieldCipher cipher;

    public EncryptedStringConverter(FieldCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        return cipher.encrypt(attribute);
    }

    @Override
    public String convertToEntityAttribute(String dbData) {
        return cipher.decrypt(dbData);
    }
}
