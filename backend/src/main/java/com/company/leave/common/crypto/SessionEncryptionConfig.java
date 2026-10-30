package com.company.leave.common.crypto;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;

/**
 * 로그인 세션 표 암호화 = Spring Session 저장 변환이다(2026-10-29 추가 결정 5).
 * 세션 내용(spring_session_attributes.attribute_bytes)에는 로그인한 사람의 이메일·이름이 들어 있어 개인정보다.
 * Spring Session JDBC 는 세션 값을 바이트로 바꿀 때 이 이름({@code springSessionConversionService})의 변환기를 쓴다.
 * 기본 변환(자바 직렬화)을 그대로 하고, 그 바이트를 {@link FieldCipher} 로 한 번 더 암호화한다.
 * <ul>
 *   <li>암호화 전에 저장된 세션은 풀지 못하므로 V34 마이그레이션이 세션을 모두 지운다(모두 다시 로그인)</li>
 *   <li>키가 바뀌면 남은 세션을 풀지 못한다. 키는 바꾸지 않는다(바꿀 때는 세션도 지운다)</li>
 * </ul>
 */
@Configuration
public class SessionEncryptionConfig {

    @Bean("springSessionConversionService")
    public ConversionService springSessionConversionService(FieldCipher cipher) {
        SerializingConverter serializer = new SerializingConverter();
        DeserializingConverter deserializer = new DeserializingConverter(SessionEncryptionConfig.class.getClassLoader());
        GenericConversionService conversion = new GenericConversionService();
        conversion.addConverter(Object.class, byte[].class, value -> cipher.encryptBytes(serializer.convert(value)));
        conversion.addConverter(byte[].class, Object.class, bytes -> deserializer.convert(cipher.decryptBytes(bytes)));
        return conversion;
    }
}
