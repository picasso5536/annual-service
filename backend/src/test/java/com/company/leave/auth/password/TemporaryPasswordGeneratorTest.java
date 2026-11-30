package com.company.leave.auth.password;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 관리자가 직원을 만들 때 메일로 보내는 임시 비밀번호(TemporaryPasswordGenerator) 규칙을 지키는 테스트.
 * 12자, 대문자·소문자·숫자·특수문자 각 1개 이상, 헷갈리기 쉬운 문자(0/O, 1/l/I) 제외, SecureRandom.
 * 근거: docs/developer/developer-reference.html 6-3장(임시 비밀번호).
 * 무작위 결과라 한 번으로는 우연히 통과할 수 있어, 각 테스트를 여러 번(반복_횟수) 돌려 확인한다.
 */
@DisplayName("임시 비밀번호 생성")
class TemporaryPasswordGeneratorTest {

    // 무작위 생성의 드문 경우까지 걸러 내기 위한 반복 횟수
    private static final int ITERATIONS = 2_000;

    private final TemporaryPasswordGenerator generator = new TemporaryPasswordGenerator();

    // 길이는 안내 메일·첫 로그인 변경 흐름이 전제하는 값이라 매번 같아야 한다.
    @Test
    @DisplayName("항상 12자다")
    void alwaysTwelveChars() {
        // when & then: 여러 번 만들어도 모두 12자다
        for (int i = 0; i < ITERATIONS; i++) {
            assertThat(generator.generate()).hasSize(12);
        }
    }

    // 네 종류를 먼저 한 글자씩 채운 뒤 자리를 섞는 방식이 깨지면 어느 한 종류가 빠질 수 있다.
    @Test
    @DisplayName("대문자 소문자 숫자 특수문자를 각각 하나 이상 포함한다")
    void containsUpperLowerDigitAndSpecialChar() {
        // when & then: 만들 때마다 네 종류가 모두 들어 있다
        for (int i = 0; i < ITERATIONS; i++) {
            String password = generator.generate();
            assertThat(password).as(password)
                    .containsPattern("[A-Z]")
                    .containsPattern("[a-z]")
                    .containsPattern("[0-9]")
                    .matches(p -> p.chars().anyMatch(c -> TemporaryPasswordGenerator.SPECIAL.indexOf(c) >= 0));
        }
    }

    // 직원이 메일을 보고 직접 입력하므로 0/O, 1/l/I 처럼 잘못 읽기 쉬운 문자가 섞이면 첫 로그인에 실패한다.
    @Test
    @DisplayName("헷갈리기 쉬운 문자는 쓰지 않는다")
    void avoidsAmbiguousChars() {
        // when & then: 만든 값 어디에도 0, O, 1, l, I 가 없다
        for (int i = 0; i < ITERATIONS; i++) {
            assertThat(generator.generate()).doesNotContainPattern("[0O1lI]");
        }
    }

    // 고정 값이나 약한 난수로 바뀌면 다른 직원의 임시 비밀번호를 짐작할 수 있게 되므로 겹치지 않는지 본다.
    @Test
    @DisplayName("호출할 때마다 다른 값이 나온다")
    void returnsDifferentValueEachCall() {
        // given: 만든 값을 모아 둘 집합
        Set<String> seen = new HashSet<>();
        // when: 여러 번 만든다
        for (int i = 0; i < ITERATIONS; i++) {
            seen.add(generator.generate());
        }
        // then: 겹친 값이 하나도 없다
        assertThat(seen).hasSize(ITERATIONS);
    }
}
