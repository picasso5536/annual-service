package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 "상세"에 붙는 조회 조건 문구(AuditDescriptions.conditions). 내보내기·내려받기 요청의 쿼리 문자열을
 * "연도 2026 · 직원 ID 8, 2"처럼 풀어 쓴다.
 *
 * <p>이 기록은 AuditAspect 에서 권한 검사(@PreAuthorize)보다 먼저 돈다. 깨진 % 표기에서 예외가 나면 403 이어야 할 요청이
 * 500 이 되고 기록도 남지 않았다. 근거: docs/decisions/2026-11-19-fable-review.md L4.
 */
@DisplayName("이벤트 로그 상세: 조회 조건 문구")
class AuditDescriptionsConditionsTest {

    // 정상 쿼리는 이름을 한글로 바꾸고 같은 이름의 값은 쉼표로 묶어야 누가 어떤 범위를 가져갔는지 읽힌다.
    @Test
    @DisplayName("정상 쿼리는 한글 이름과 값으로 풀어 쓴다")
    void describesNormalQuery() {
        // when: 연도와 직원 두 명을 고른 내보내기 조건
        String text = AuditDescriptions.conditions("year=2026&employeeIds=8&employeeIds=2");

        // then: 한글 이름 + 값
        assertThat(text).isEqualTo("연도 2026 · 직원 ID 8, 2");
    }

    // L4: GET /api/backups/x/download?%zz 처럼 깨진 % 표기가 오면 URLDecoder 가 예외를 던져 권한 검사 전에 500 이 났다.
    @Test
    @DisplayName("깨진 퍼센트 표기가 있어도 예외 없이 원문을 그대로 쓴다")
    void keepsRawTextWhenPercentEncodingIsBroken() {
        // given: 이름 칸과 값 칸에 각각 깨진 % 표기가 있는 쿼리
        String query = "%zz&year=20%2";

        // when & then: 예외가 나지 않고, 풀 수 없는 칸은 원문 그대로 남는다
        assertThatCode(() -> AuditDescriptions.conditions(query)).doesNotThrowAnyException();
        assertThat(AuditDescriptions.conditions(query)).isEqualTo("%zz  · 연도 20%2");
    }
}
