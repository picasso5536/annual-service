package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.TypeDescriptor;

/**
 * 로그인 세션 표 암호화: Spring Session 이 세션 값을 바이트로 바꿀 때 자바 직렬화 뒤 AES-256-GCM 으로 한 번 더 암호화한다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md 추가 결정 5.
 */
@DisplayName("로그인 세션 표 암호화")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class SessionEncryptionConfigTest {

    private final ConversionService conversion =
            new SessionEncryptionConfig().springSessionConversionService(FieldCipherTest.cipherWith(DataKeysTest.KEY));

    // 세션에는 로그인한 사람의 이메일·이름이 들어간다. DB 바이트에 그 글자가 보이면 안 되고, 다시 읽으면 그대로여야 한다
    @Test
    @DisplayName("세션 값은 암호문 바이트로 저장되고 읽으면 그대로 돌아온다")
    void 세션_값은_암호문_바이트로_저장되고_읽으면_그대로_돌아온다() {
        // given: 이메일·이름이 든 세션 값
        HashMap<String, String> value = new HashMap<>(Map.of("email", "hong@company.com", "name", "홍길동"));

        // when: Spring Session 이 하는 것처럼 Object → byte[] → Object
        byte[] stored = (byte[]) conversion.convert(value, TypeDescriptor.valueOf(Object.class),
                TypeDescriptor.valueOf(byte[].class));
        Object restored = conversion.convert(stored, TypeDescriptor.valueOf(byte[].class),
                TypeDescriptor.valueOf(Object.class));

        // then: 키 버전으로 시작하고 이메일 글자가 없으며, 읽으면 같은 값
        assertThat(new String(stored, 0, 3, StandardCharsets.US_ASCII)).isEqualTo("v1:");
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("hong@company.com");
        assertThat(restored).isEqualTo(value);
    }
}
