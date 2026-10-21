package com.company.leave.auth.dto;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * 로그인 요청(LoginRequest)의 입력 검증 규칙을 지키는 테스트.
 * 직원은 회사 이메일로, 관리 전용 계정은 이메일이 아닌 아이디(admin)로 로그인하므로 이메일 형식 검사를 하지 않고
 * 빈 값만 막는다(계정이 있는지는 로그인 처리에서 조회로 판단한다).
 */
@DisplayName("로그인 요청 검증")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LoginRequestTest {

    // 공통 준비: 모든 테스트가 함께 쓰는 Bean Validation 검사기
    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    // 직원의 기본 로그인 방식이 검증에서 막히지 않는지 확인한다.
    @Test
    void 직원은_이메일로_로그인한다() {
        // when & then: 회사 이메일과 비밀번호를 넣으면 검증 오류가 없다
        assertThat(validator.validate(new LoginRequest("user@company.com", "pw"))).isEmpty();
    }

    // 누가 @Email 같은 형식 검사를 붙이면 관리 계정(admin)이 로그인하지 못하게 되므로 그 실수를 잡는다.
    @Test
    void 관리_전용_계정은_이메일_형식이_아닌_아이디_admin으로_로그인한다() {
        // when & then: 이메일 모양이 아닌 "admin" 도 검증을 통과한다
        assertThat(validator.validate(new LoginRequest("admin", "admin1234!"))).isEmpty();
    }

    // 공백만 넣은 아이디나 빈 비밀번호는 DB 조회·비밀번호 비교 전에 입력 오류로 끝내야 한다.
    @Test
    void 아이디나_비밀번호가_비어_있으면_거부한다() {
        // when & then: 공백뿐인 아이디, 빈 비밀번호 모두 검증 오류가 난다
        assertThat(validator.validate(new LoginRequest(" ", "pw"))).isNotEmpty();
        assertThat(validator.validate(new LoginRequest("admin", ""))).isNotEmpty();
    }
}
