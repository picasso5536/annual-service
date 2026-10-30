package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 찾기용 지문(HMAC-SHA256): 암호화한 이메일로 로그인·중복 검사를 하려고 함께 저장하는 값.
 * 대소문자·앞뒤 공백을 가리지 않고, 키가 다르면 다른 값이 된다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md (employees.email 지문 칸).
 */
@DisplayName("찾기용 지문")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BlindIndexTest {

    private final BlindIndex index = new BlindIndex(new DataKeys(new CryptoProperties(DataKeysTest.KEY)));

    // 지금 이메일 중복 검사는 대소문자를 가리지 않는다. 지문도 같게 만들어야 "Hong@"과 "hong@"이 두 계정이 되지 않는다
    @Test
    @DisplayName("대소문자와 앞뒤 공백이 달라도 같은 이메일이면 같은 지문이다")
    void 대소문자와_앞뒤_공백이_달라도_같은_이메일이면_같은_지문이다() {
        // when & then: 모두 같은 지문
        assertThat(index.email(" Hong@Example.COM "))
                .isEqualTo(index.email("hong@example.com"));
    }

    // 지문이 겹치면 다른 사람으로 로그인되거나 중복으로 잘못 막힌다
    @Test
    @DisplayName("다른 이메일은 다른 지문이고 결과는 16진수 64자리다")
    void 다른_이메일은_다른_지문이고_결과는_십육진수_64자리다() {
        // when: 한 글자 다른 두 이메일
        String a = index.email("hong@example.com");
        String b = index.email("hong2@example.com");

        // then: 서로 다르고, 형식은 16진수 64자리(칸 크기 64)
        assertThat(a).isNotEqualTo(b).matches("[0-9a-f]{64}");
        assertThat(b).matches("[0-9a-f]{64}");
    }

    // 키 없이 SHA-256 만 쓰면 DB 를 가진 사람이 직원 이메일을 하나씩 넣어 보며 맞출 수 있다
    @Test
    @DisplayName("키가 다르면 같은 이메일도 다른 지문이다")
    void 키가_다르면_같은_이메일도_다른_지문이다() {
        // given: 다른 키의 지문
        BlindIndex other = new BlindIndex(new DataKeys(new CryptoProperties(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100")));

        // when & then: 같은 이메일, 다른 지문
        assertThat(other.email("hong@example.com")).isNotEqualTo(index.email("hong@example.com"));
    }

    // 이메일이 비어 있는 행은 없지만(NOT NULL), 촉진 기록처럼 비어 있을 수 있는 곳에서 써도 안전하게
    @Test
    @DisplayName("NULL 은 NULL 이다")
    void NULL_은_NULL_이다() {
        // when & then: NULL
        assertThat(index.email(null)).isNull();
    }
}
