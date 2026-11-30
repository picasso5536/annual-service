package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 직원이 직접 정하는 새 비밀번호 규칙(PasswordPolicy, KISA 기준)을 지키는 테스트.
 * 영문 대문자·소문자·숫자·특수문자(ASCII 기호)만 허용, 3종류 이상이면 8자·2종류면 10자 이상, 72자 이하,
 * 아이디(이메일 @ 앞부분, 3자 이상일 때) 포함 금지.
 * 근거: docs/developer/developer-reference.html 6-3장(새 비밀번호 규칙). 화면 frontend/src/features/auth/passwordSchema.ts 와
 * 같은 규칙이어야 하므로, 여기 값을 바꾸면 화면 쪽도 함께 바꾼다.
 */
@DisplayName("새 비밀번호 규칙(KISA 기준)")
class PasswordPolicyTest {

    // 공통 준비: 아이디 포함 검사에 쓰는 직원 이메일(아이디 = hong.gildong)
    private static final String EMAIL = "hong.gildong@company.com";

    // 3종류의 여러 조합(대·소·숫, 소·숫·특, 대·특·숫, 네 종류)이 정확히 8자에서 통과하는 하한 경계다.
    @Test
    @DisplayName("대문자·소문자·숫자·특수문자 중 3종류 이상이면 8자부터 통과한다")
    void threeOrMoreKindsPassFromEightChars() {
        // when & then: 8자 3종류 이상 조합은 모두 문제없음(null)
        assertThat(PasswordPolicy.problem("Spring26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("leave!26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("PLAN!@26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("Ab1!Ab1!", EMAIL)).isNull();
    }

    // 2종류 조합(소·숫, 소·대, 숫·특)이 정확히 10자에서 통과하는 하한 경계다.
    @Test
    @DisplayName("2종류만 섞으면 10자 이상이어야 한다")
    void twoKindsPassFromTenChars() {
        // when & then: 10자 2종류 조합은 모두 통과한다
        assertThat(PasswordPolicy.problem("spring2026", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("abcdEFGHij", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("1234!@#$56", EMAIL)).isNull();
    }

    // 8자는 넘었지만 2종류라 막히는 구간(8~9자)이다. 문구가 "10자 이상"을 알려 줘야 사용자가 고칠 수 있다.
    @Test
    @DisplayName("2종류로 8~9자면 10자가 필요하다고 알린다")
    void twoKindsShorterThanTenRejected() {
        // when & then: 8자·9자 2종류는 "10자 이상" 안내로 막힌다
        assertThat(PasswordPolicy.problem("abcd1234", EMAIL)).contains("10자 이상");
        assertThat(PasswordPolicy.problem("abcdEFGHi", EMAIL)).contains("10자 이상");
        assertThat(PasswordPolicy.problem("1234!@#$5", EMAIL)).contains("10자 이상");
    }

    // "영문" 하나로 묶어 세면 대문자 하나만 넣은 9자가 막히게 된다. 대·소문자를 따로 세는지 본다.
    @Test
    @DisplayName("대문자와 소문자는 서로 다른 종류로 센다")
    void upperAndLowerCaseAreDifferentKinds() {
        // when & then: 대·소·숫 3종류 9자는 통과, 대문자를 빼 2종류가 되면 10자가 필요하다
        assertThat(PasswordPolicy.problem("AbcdEfgh1", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("abcdefgh1", EMAIL)).contains("10자 이상");
    }

    // 4종류를 모두 섞어도 7자는 안 된다. 최소 길이 문구는 정확한 문장으로 확인한다.
    @Test
    @DisplayName("8자보다 짧으면 종류와 관계없이 막는다")
    void rejectsShorterThanEight() {
        // when & then: 4종류 7자는 "8자 이상" 문구로 막힌다
        assertThat(PasswordPolicy.problem("Ab1!xyz", EMAIL)).isEqualTo("비밀번호는 8자 이상이어야 합니다.");
    }

    // 길이만 길게 해 규칙을 넘기는 것(같은 숫자 반복 포함)을 막는다.
    @Test
    @DisplayName("한 종류의 문자만 쓰면 길어도 막는다")
    void rejectsSingleCharacterKind() {
        // when & then: 소문자만·대문자만·숫자만·특수문자만·같은 숫자 반복 모두 "2종류 이상" 안내로 막힌다
        assertThat(PasswordPolicy.problem("abcdefghijkl", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("ABCDEFGHIJKL", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("123456789012", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("!@#$%^&*()_+", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("1111111111", EMAIL)).contains("2종류 이상");
    }

    // 한글 등 여러 바이트 문자는 BCrypt 72바이트 제한을 넘겨 예전에 500 오류를 냈고, 72자 = 72바이트 전제도 깨진다.
    // 전각 영문(Ｓｐｒｉｎｇ)처럼 영문으로 보이는 문자도 막아야 한다.
    @Test
    @DisplayName("한글·공백·이모지 같은 영문·숫자·특수문자 밖의 문자는 쓸 수 없다")
    void rejectsHangulAndSpaces() {
        // when & then: 한글, 공백, 이모지, 전각 영문이 들어가면 모두 막힌다
        assertThat(PasswordPolicy.problem("연차관리2026!", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Spring 2026!", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Spring26!😀", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Ｓｐｒｉｎｇ2026", EMAIL)).contains("영문·숫자·특수문자만");
    }

    // 특수문자 범위를 몇 개 기호로 좁게 잡으면 사용자가 고른 기호가 "쓸 수 없는 문자"로 막힌다.
    // 키보드 ASCII 기호 32개 전부(따옴표·역슬래시·백틱 포함)가 허용되는지 본다.
    @Test
    @DisplayName("키보드의 특수문자는 모두 특수문자 한 종류로 센다")
    void allowsAllKeyboardSymbols() {
        // when & then: 대·소·숫 각 1자 + 키보드 특수문자 전부를 넣어도 통과한다
        assertThat(PasswordPolicy.problem("Aa1!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~", EMAIL)).isNull();
    }

    // 아이디를 그대로 넣은 비밀번호는 짐작하기 쉽다. 대문자로 바꾸거나 앞뒤에 덧붙여도 잡아야 한다.
    @Test
    @DisplayName("이메일 앞부분이 들어가면 대소문자와 관계없이 막는다")
    void rejectsEmailLocalPartIgnoringCase() {
        // when & then: 아이디를 대소문자만 바꾸거나 중간에 넣어도 "아이디" 안내로 막힌다
        assertThat(PasswordPolicy.problem("Hong.Gildong1", EMAIL)).contains("아이디");
        assertThat(PasswordPolicy.problem("2026hong.gildong!", EMAIL)).contains("아이디");
    }

    // 관리 계정은 @ 가 없는 아이디(admin)라 아이디 전체가 포함 검사 대상이어야 한다.
    @Test
    @DisplayName("관리 계정은 아이디 자체를 넣을 수 없다")
    void adminAccountCannotContainLoginId() {
        // when & then: "admin" 을 넣은 비밀번호는 막힌다
        assertThat(PasswordPolicy.problem("Admin1234!", "admin")).contains("아이디");
    }

    // 1~2자 아이디까지 검사하면 흔한 글자 조합이 막혀 쓸 만한 비밀번호가 거부되므로 3자 이상만 본다.
    @Test
    @DisplayName("두 글자 아이디는 포함 검사를 하지 않는다")
    void skipsContainCheckForTwoCharLoginId() {
        // when & then: 아이디 "ki" 가 들어 있어도 통과한다
        assertThat(PasswordPolicy.problem("Kimchi2026", "ki@company.com")).isNull();
    }

    // BCrypt 는 72바이트까지만 받는다. 72자는 통과, 73자부터 막는 상한 경계다.
    @Test
    @DisplayName("일흔두 자까지 통과하고 73자부터 막는다")
    void passesUpTo72CharsAndRejects73() {
        // given: 4종류를 섞은 정확히 72자
        String seventyTwo = "Aa1!".repeat(18);

        // when & then: 72자는 통과, 한 글자 더한 73자는 "너무 깁니다"로 막힌다
        assertThat(PasswordPolicy.problem(seventyTwo, EMAIL)).isNull();
        assertThat(PasswordPolicy.problem(seventyTwo + "b", EMAIL)).contains("너무 깁니다");
    }

    // 화면은 서버 오류 메시지를 그대로 보여 주므로, check 가 400(INVALID_INPUT)과 이유 문장을 함께 던져야 한다.
    @Test
    @DisplayName("규칙에 맞지 않으면 입력 오류로 이유를 알려준다")
    void violationReturnsValidationErrorWithReason() {
        // when & then: 소문자만 8자는 INVALID_INPUT 과 "2종류 이상" 안내로 거부된다
        assertThatThrownBy(() -> PasswordPolicy.check("abcdefgh", EMAIL))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("2종류 이상");
                });
    }

    // 값이 없을 때 NullPointerException(500)이 아니라 사용자에게 보여 줄 안내가 나와야 한다.
    @Test
    @DisplayName("비밀번호가 없으면 짧다고 알린다")
    void missingPasswordReportedAsTooShort() {
        // when & then: null 과 빈 문자열 모두 "8자 이상" 안내
        assertThat(PasswordPolicy.problem(null, EMAIL)).contains("8자 이상");
        assertThat(PasswordPolicy.problem("", EMAIL)).contains("8자 이상");
    }

    // 임시 비밀번호 규칙과 새 비밀번호 규칙이 따로 바뀌어 어긋나면, 관리자가 만든 비밀번호가 규칙 위반이 된다.
    @Test
    @DisplayName("임시 비밀번호 생성기가 만든 값은 새 규칙도 통과한다")
    void temporaryPasswordPassesNewRules() {
        // given: 실제 임시 비밀번호 생성기
        TemporaryPasswordGenerator generator = new TemporaryPasswordGenerator();
        // when & then: 200개를 만들어 모두 새 규칙을 통과한다
        for (int i = 0; i < 200; i++) {
            assertThat(PasswordPolicy.problem(generator.generate(), EMAIL)).isNull();
        }
    }
}
