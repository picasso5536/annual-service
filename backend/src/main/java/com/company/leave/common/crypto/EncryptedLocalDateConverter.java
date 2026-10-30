package com.company.leave.common.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.time.LocalDate;

/**
 * 날짜 칸 자동 암호화 = {@link EncryptedStringConverter} 의 날짜판이다. 날짜를 "2024-01-02" 글자로 바꿔 암호화해 저장하고,
 * 읽을 때 복호화해 날짜로 되돌린다. 입사일·퇴사일(V35)에 쓴다.
 * DB 칸이 암호문(TEXT)이라 JPQL·SQL 에서 이 칸으로 날짜 비교·정렬을 하면 맞지 않는다. 직원을 불러온 뒤 자바에서 비교한다.
 */
@Converter
public class EncryptedLocalDateConverter implements AttributeConverter<LocalDate, String> {

    private final FieldCipher cipher;

    public EncryptedLocalDateConverter(FieldCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public String convertToDatabaseColumn(LocalDate attribute) {
        return attribute == null ? null : cipher.encrypt(attribute.toString());
    }

    @Override
    public LocalDate convertToEntityAttribute(String dbData) {
        return dbData == null ? null : LocalDate.parse(cipher.decrypt(dbData));
    }
}
