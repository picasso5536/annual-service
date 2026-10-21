package com.company.leave.common.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import tools.jackson.databind.json.JsonMapper;

/**
 * 목록 API 의 페이지 응답(PageResponse): Spring Data 의 Page 를 그대로 내보내면 JSON 구조가 라이브러리 내부 구현에 묶이므로
 * 화면이 쓰는 다섯 값만 담아 구조를 고정한다. 화면의 표·페이지 이동이 이 다섯 값에 기대고 있다.
 * 근거: {@code PageResponse} 클래스 주석, frontend {@code types/index.ts}.
 */
@DisplayName("페이지 응답")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class PageResponseTest {

    // 값을 하나라도 잘못 옮기면 화면의 "전체 N건"·페이지 번호가 틀린다.
    @Test
    void Page_의_목록과_전체_건수_페이지_정보를_그대로_옮긴다() {
        // given: 전체 5건 중 2번째 쪽(2개씩)
        var page = new PageImpl<>(List.of("c", "d"), PageRequest.of(1, 2), 5);

        // when: 응답으로 바꿈
        PageResponse<String> response = PageResponse.from(page);

        // then: 목록 c·d, 전체 5건, 3쪽, 지금 1(0부터), 크기 2
        assertThat(response.content()).containsExactly("c", "d");
        assertThat(response.totalElements()).isEqualTo(5);
        assertThat(response.totalPages()).isEqualTo(3);
        assertThat(response.number()).isEqualTo(1);
        assertThat(response.size()).isEqualTo(2);
    }

    // 필드를 더하거나 이름을 바꾸면 화면 타입과 어긋난다. JSON 구조 자체를 고정해 둔다.
    @Test
    void JSON_에는_화면이_쓰는_다섯_필드만_나간다() {
        // given: 한 건짜리 페이지
        var page = new PageImpl<>(List.of("a"), PageRequest.of(0, 20), 1);

        // when: JSON 으로 바꿈
        @SuppressWarnings("unchecked")
        Map<String, Object> json = JsonMapper.builder().build()
                .convertValue(PageResponse.from(page), Map.class);

        // then: 다섯 키만 있다
        assertThat(json).containsOnlyKeys("content", "totalElements", "totalPages", "number", "size");
    }

    // 빈 목록에서 페이지 수가 1로 나오면 화면이 "1/1쪽"을 보여 주는 등 빈 상태 표시가 틀어진다.
    @Test
    void 빈_목록이면_전체_건수와_페이지_수가_0이다() {
        // given: 결과가 없는 페이지
        var page = new PageImpl<String>(List.of(), PageRequest.of(0, 20), 0);

        // when: 응답으로 바꿈
        PageResponse<String> response = PageResponse.from(page);

        // then: 빈 목록, 0건, 0쪽
        assertThat(response.content()).isEmpty();
        assertThat(response.totalElements()).isZero();
        assertThat(response.totalPages()).isZero();
    }
}
