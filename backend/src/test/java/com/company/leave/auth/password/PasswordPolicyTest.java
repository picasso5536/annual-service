package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

@DisplayName("새 비밀번호 규칙(KISA 기준)")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PasswordPolicyTest {

    private static final String EMAIL = "hong.gildong@company.com";

    @Test
    @DisplayName("대문자·소문자·숫자·특수문자 중 3종류 이상이면 8자부터 통과한다")
    void 세_종류_이상이면_8자부터_통과한다() {
        assertThat(PasswordPolicy.problem("Spring26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("leave!26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("PLAN!@26", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("Ab1!Ab1!", EMAIL)).isNull();
    }

    @Test
    @DisplayName("2종류만 섞으면 10자 이상이어야 한다")
    void 두_종류면_10자부터_통과한다() {
        assertThat(PasswordPolicy.problem("spring2026", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("abcdEFGHij", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("1234!@#$56", EMAIL)).isNull();
    }

    @Test
    @DisplayName("2종류로 8~9자면 10자가 필요하다고 알린다")
    void 두_종류로_10자보다_짧으면_막는다() {
        assertThat(PasswordPolicy.problem("abcd1234", EMAIL)).contains("10자 이상");
        assertThat(PasswordPolicy.problem("abcdEFGHi", EMAIL)).contains("10자 이상");
        assertThat(PasswordPolicy.problem("1234!@#$5", EMAIL)).contains("10자 이상");
    }

    @Test
    @DisplayName("대문자와 소문자는 서로 다른 종류로 센다")
    void 대문자와_소문자는_다른_종류다() {
        assertThat(PasswordPolicy.problem("AbcdEfgh1", EMAIL)).isNull();
        assertThat(PasswordPolicy.problem("abcdefgh1", EMAIL)).contains("10자 이상");
    }

    @Test
    @DisplayName("8자보다 짧으면 종류와 관계없이 막는다")
    void 여덟_자보다_짧으면_막는다() {
        assertThat(PasswordPolicy.problem("Ab1!xyz", EMAIL)).isEqualTo("비밀번호는 8자 이상이어야 합니다.");
    }

    @Test
    @DisplayName("한 종류의 문자만 쓰면 길어도 막는다")
    void 한_종류의_문자만_쓰면_막는다() {
        assertThat(PasswordPolicy.problem("abcdefghijkl", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("ABCDEFGHIJKL", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("123456789012", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("!@#$%^&*()_+", EMAIL)).contains("2종류 이상");
        assertThat(PasswordPolicy.problem("1111111111", EMAIL)).contains("2종류 이상");
    }

    @Test
    @DisplayName("한글·공백·이모지 같은 영문·숫자·특수문자 밖의 문자는 쓸 수 없다")
    void 한글과_공백은_쓸_수_없다() {
        assertThat(PasswordPolicy.problem("연차관리2026!", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Spring 2026!", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Spring26!😀", EMAIL)).contains("영문·숫자·특수문자만");
        assertThat(PasswordPolicy.problem("Ｓｐｒｉｎｇ2026", EMAIL)).contains("영문·숫자·특수문자만");
    }

    @Test
    @DisplayName("키보드의 특수문자는 모두 특수문자 한 종류로 센다")
    void 키보드_특수문자는_모두_허용한다() {
        assertThat(PasswordPolicy.problem("Aa1!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~", EMAIL)).isNull();
    }

    @Test
    void 이메일_앞부분이_들어가면_대소문자와_관계없이_막는다() {
        assertThat(PasswordPolicy.problem("Hong.Gildong1", EMAIL)).contains("아이디");
        assertThat(PasswordPolicy.problem("2026hong.gildong!", EMAIL)).contains("아이디");
    }

    @Test
    void 관리_계정은_아이디_자체를_넣을_수_없다() {
        assertThat(PasswordPolicy.problem("Admin1234!", "admin")).contains("아이디");
    }

    @Test
    void 두_글자_아이디는_포함_검사를_하지_않는다() {
        assertThat(PasswordPolicy.problem("Kimchi2026", "ki@company.com")).isNull();
    }

    @Test
    void 일흔두_자까지_통과하고_73자부터_막는다() {
        String seventyTwo = "Aa1!".repeat(18);

        assertThat(PasswordPolicy.problem(seventyTwo, EMAIL)).isNull();
        assertThat(PasswordPolicy.problem(seventyTwo + "b", EMAIL)).contains("너무 깁니다");
    }

    @Test
    void 규칙에_맞지_않으면_입력_오류로_이유를_알려준다() {
        assertThatThrownBy(() -> PasswordPolicy.check("abcdefgh", EMAIL))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("2종류 이상");
                });
    }

    @Test
    void 비밀번호가_없으면_짧다고_알린다() {
        assertThat(PasswordPolicy.problem(null, EMAIL)).contains("8자 이상");
        assertThat(PasswordPolicy.problem("", EMAIL)).contains("8자 이상");
    }

    @Test
    @DisplayName("임시 비밀번호 생성기가 만든 값은 새 규칙도 통과한다")
    void 임시_비밀번호는_새_규칙을_통과한다() {
        TemporaryPasswordGenerator generator = new TemporaryPasswordGenerator();
        for (int i = 0; i < 200; i++) {
            assertThat(PasswordPolicy.problem(generator.generate(), EMAIL)).isNull();
        }
    }
}
