package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 엔티티 칸 자동 암호화(JPA 변환기): DB 로 갈 때 암호문, 엔티티로 올 때 평문. JPA 가 실제로 부르는지는 DB 테스트로 본다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md ("엔티티 칸 어노테이션 + AttributeConverter").
 */
@DisplayName("엔티티 칸 자동 암호화 변환기")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EncryptedStringConverterTest {

    private final EncryptedStringConverter converter =
            new EncryptedStringConverter(FieldCipherTest.cipherWith(DataKeysTest.KEY));

    // 선임 요구 그대로: 저장(upsert) 전에 암호화, 불러오면 복호화
    @Test
    @DisplayName("DB 로 갈 때는 암호문이고 엔티티로 돌아오면 원래 값이다")
    void DB_로_갈_때는_암호문이고_엔티티로_돌아오면_원래_값이다() {
        // when: 엔티티 값 → DB 값
        String column = converter.convertToDatabaseColumn("홍길동");

        // then: DB 값은 암호문, 다시 엔티티 값으로 바꾸면 평문
        assertThat(column).startsWith("v1:").doesNotContain("홍길동");
        assertThat(converter.convertToEntityAttribute(column)).isEqualTo("홍길동");
    }

    // 비어 있는 칸(전화번호 등)은 DB 에서도 NULL 로 남아야 "값 없음" 검사가 그대로 된다
    @Test
    @DisplayName("NULL 은 양쪽 모두 NULL 이다")
    void NULL_은_양쪽_모두_NULL_이다() {
        // when & then: NULL 그대로
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }
}
