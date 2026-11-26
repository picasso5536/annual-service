package com.company.leave.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 전화번호 저장 모양 정리({@link PhoneNumbers#normalize}): 형식 검사({@link PhoneNumber})를 통과한 번호를 숫자만 뽑아
 * 02-XXX(X)-XXXX, 0XX-XXX(X)-XXXX, 1XXX-XXXX 로 다시 쓴다. 사용자 추가·수정, 내 정보, 엑셀 일괄 등록이 이 정리를 거친다.
 * <p>근거: UI 테스트 S03-04(칸마다 하이픈을 따로 생략할 수 있어 "010-11111111" 같은 반쯤 하이픈이 그대로 저장됨).
 * 화면 입력 칸의 자동 하이픈은 frontend/src/lib/phone.ts 에 같은 규칙이 있다.
 */
@DisplayName("전화번호 저장 모양 정리")
class PhoneNumbersTest {

    // 이미 표준 모양인 번호와 하이픈 없는 번호가 가장 흔하다. 둘 다 같은 표준 모양이 되어야 한다.
    @Test
    @DisplayName("휴대폰 지역 번호는 하이픈 유무와 관계없이 표준 모양이 된다")
    void formatsMobileAndAreaNumbers() {
        // when & then: 10자리는 3-3-4, 11자리는 3-4-4
        assertThat(PhoneNumbers.normalize("010-1234-5678")).isEqualTo("010-1234-5678");
        assertThat(PhoneNumbers.normalize("01012345678")).isEqualTo("010-1234-5678");
        assertThat(PhoneNumbers.normalize("0311234567")).isEqualTo("031-123-4567");
        assertThat(PhoneNumbers.normalize("07012345678")).isEqualTo("070-1234-5678");
    }

    // S03-04 에서 실제로 저장된 모양이다. 검사는 통과하므로 저장 때 정리하지 않으면 그대로 남는다.
    @Test
    @DisplayName("반쯤 하이픈인 번호는 표준 모양으로 고친다")
    void fixesHalfHyphenatedNumbers() {
        // when & then: 한쪽 하이픈만 있는 두 모양 모두 010-1111-1111
        assertThat(PhoneNumbers.normalize("010-11111111")).isEqualTo("010-1111-1111");
        assertThat(PhoneNumbers.normalize("0101111-1111")).isEqualTo("010-1111-1111");
    }

    // 서울(02)만 앞번호가 두 자리라 자르는 자리가 다르다. 9자리와 10자리를 함께 본다.
    @Test
    @DisplayName("서울 번호는 02 뒤에서 자른다")
    void formatsSeoulNumbers() {
        // when & then: 9자리는 02-3-4, 10자리는 02-4-4
        assertThat(PhoneNumbers.normalize("021234567")).isEqualTo("02-123-4567");
        assertThat(PhoneNumbers.normalize("02-1234-5678")).isEqualTo("02-1234-5678");
        assertThat(PhoneNumbers.normalize("0212345678")).isEqualTo("02-1234-5678");
    }

    // 대표 번호는 앞번호가 없는 8자리다. 휴대폰 규칙으로 자르면 안 된다.
    @Test
    @DisplayName("대표 번호는 네 자리씩 자른다")
    void formatsRepresentativeNumbers() {
        // when & then: 1588-1234
        assertThat(PhoneNumbers.normalize("15881234")).isEqualTo("1588-1234");
        assertThat(PhoneNumbers.normalize("1588-1234")).isEqualTo("1588-1234");
    }

    // 전화번호는 비워 둘 수 있다. 빈 문자열과 공백도 "없음"으로 저장한다.
    @Test
    @DisplayName("빈 값은 전화번호 없음으로 둔다")
    void blankBecomesNull() {
        // when & then: null, 빈 문자열, 공백 모두 null
        assertThat(PhoneNumbers.normalize(null)).isNull();
        assertThat(PhoneNumbers.normalize("")).isNull();
        assertThat(PhoneNumbers.normalize("  ")).isNull();
    }

    // 검사는 통과하지만 표준 모양이 없는 자리 수(02 가 아닌 두 자리 앞번호)를 억지로 자르면 틀린 번호가 된다.
    // 검사를 거치지 않은 값도 정리가 고칠 일이 아니다.
    @Test
    @DisplayName("표준 모양을 정할 수 없는 번호는 받은 그대로 둔다")
    void keepsValuesWithoutStandardShape() {
        // when & then: 9자리 05 번호와 형식이 틀린 값은 그대로
        assertThat(PhoneNumbers.normalize("05-123-4567")).isEqualTo("05-123-4567");
        assertThat(PhoneNumbers.normalize("abc")).isEqualTo("abc");
    }
}
