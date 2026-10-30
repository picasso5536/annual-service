package com.company.leave.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 날짜 칸 자동 암호화(JPA 변환기, 입사일·퇴사일 V35): DB 로 갈 때 암호문, 엔티티로 올 때 원래 날짜.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md "추가 결정 (2026-10-30)".
 */
@DisplayName("날짜 칸 자동 암호화 변환기")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EncryptedLocalDateConverterTest {

    private final FieldCipher cipher = FieldCipherTest.cipherWith(DataKeysTest.KEY);
    private final EncryptedLocalDateConverter converter = new EncryptedLocalDateConverter(cipher);

    // 입사일은 평문 부서·직급과 합치면 사람을 알아볼 수 있어 암호화한다. DB 에 날짜 글자가 보이면 안 된다
    @Test
    void DB_로_갈_때는_암호문이고_엔티티로_돌아오면_같은_날짜다() {
        // given: 입사일 2019-03-04
        LocalDate hireDate = LocalDate.of(2019, 3, 4);

        // when: 엔티티 값 → DB 값
        String column = converter.convertToDatabaseColumn(hireDate);

        // then: DB 값은 암호문이고, 풀면 "2019-03-04" 글자, 엔티티로 바꾸면 같은 날짜
        assertThat(column).startsWith("v1:").doesNotContain("2019");
        assertThat(cipher.decrypt(column)).isEqualTo("2019-03-04");
        assertThat(converter.convertToEntityAttribute(column)).isEqualTo(hireDate);
    }

    // 재직 중인 직원의 퇴사일은 비어 있다. NULL 이 암호문이 되면 "재직 중" 판단이 깨진다
    @Test
    void NULL_은_양쪽_모두_NULL_이다() {
        // when & then: NULL 그대로
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }

    // V35 가 빠져 평문 날짜가 남은 DB 라면 조용히 읽지 말고 오류로 알려야 한다(키 버전 확인)
    @Test
    void 암호화되지_않은_날짜_글자는_읽지_않는다() {
        // when & then: 평문 "2019-03-04"
        assertThatThrownBy(() -> converter.convertToEntityAttribute("2019-03-04"))
                .isInstanceOf(IllegalStateException.class);
    }
}
