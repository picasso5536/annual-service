package com.company.leave.common.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.audit.AuditLabels;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 목록 검색어(사용자 관리·이벤트 로그): 검색어를 공백으로 나눠 단어마다 "표의 어느 칸이든 포함"으로 찾고 단어끼리는 모두 만족(AND).
 * 화면에 한글로 보이는 값(권한·상태·동작)은 DB 에 코드로 있으므로 한글 표시 이름에 단어가 들어 있으면 그 코드로도 찾는다.
 * 검색어는 100자, 서로 다른 단어 10개까지만 받는다(2026-11-10 점검 L6: 단어 300개에 30초, 1000개에 500).
 * 근거: {@code SearchKeywords} 클래스 주석.
 */
@DisplayName("목록 검색어")
class SearchKeywordsTest {

    /** 권한 코드 → 한글 이름 표 */
    private static final Map<Role, String> ROLES = Arrays.stream(Role.values())
            .collect(Collectors.toMap(Function.identity(), Role::label));

    // 대소문자를 가리면 "qa"로 "QA팀"을 못 찾는다. 같은 단어가 두 번이면 조건을 한 번만 건다. 빈 검색어는 조건이 없어야 한다.
    @Test
    @DisplayName("검색어는 공백으로 나눠 소문자 단어로 만든다")
    void splitsQueryOnSpacesIntoLowercaseWords() {
        // when & then: 앞뒤·여러 공백은 무시, 소문자로, 중복 단어 제거, 공백·null 은 빈 목록
        assertThat(SearchKeywords.tokens("  QA   팀장 qa ")).containsExactly("qa", "팀장");
        assertThat(SearchKeywords.tokens(" ")).isEmpty();
        assertThat(SearchKeywords.tokens(null)).isEmpty();
    }

    // 화면에는 "강제 취소"로 보이지만 DB 에는 force_cancel 로 있다. 글자로만 찾으면 보이는 그대로 검색해도 안 나온다.
    @Test
    @DisplayName("한글 표시 이름에 단어가 들어 있으면 그 코드로 찾는다")
    void findsCodeWhoseKoreanLabelContainsWord() {
        // when & then: 일부 글자("로그")도, 띄어쓰기 없이 쓴 이름("강제취소")도 코드로 찾고, 없는 말은 빈 결과. "로그인"은 휴직 중 로그인 거부도 찾는다
        assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, "로그인"))
                .containsExactlyInAnyOrder("LOGIN", "LOGIN_ABSENCE_BLOCKED");
        assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, "로그")).containsExactlyInAnyOrder("LOGIN", "LOGIN_ABSENCE_BLOCKED", "LOGOUT");
        assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, "강제취소")).containsExactly("force_cancel");
        // "휴가" 는 휴가 신청(요청 기록 leave-requests, 공휴일 반영 기록 leave_request)과 휴가 종류를 모두 찾는다
        assertThat(SearchKeywords.codesMatching(AuditLabels.RESOURCES, "휴가"))
                .containsExactlyInAnyOrder("leave-requests", "leave_request", "leave-types");
        assertThat(SearchKeywords.codesMatching(ROLES, "관리자")).containsExactlyInAnyOrder(Role.SYSTEM_ADMIN, Role.HR_ADMIN);
        assertThat(SearchKeywords.codesMatching(ROLES, "팀장")).containsExactly(Role.TEAM_LEAD);
        assertThat(SearchKeywords.codesMatching(ROLES, "없는말")).isEmpty();
    }

    // 사용자 관리에서 "퇴사"로 퇴사자만 골라 보는 일이 많다. 같은 방식이 상태에도 통해야 한다.
    @Test
    @DisplayName("상태는 재직 퇴사로 찾고 이름 일부로도 찾는다")
    void findsStatusByActiveResignedLabels() {
        // given: 상태 코드 → 한글 이름 표(재직·퇴사 둘뿐)
        Map<EmployeeStatus, String> statuses = Arrays.stream(EmployeeStatus.values())
                .collect(Collectors.toMap(Function.identity(), EmployeeStatus::label));
        // when & then: "퇴사"는 퇴사만, "재직"은 재직만
        assertThat(SearchKeywords.codesMatching(statuses, "퇴사")).containsExactly(EmployeeStatus.RESIGNED);
        assertThat(SearchKeywords.codesMatching(statuses, "재직")).containsExactly(EmployeeStatus.ACTIVE);
        // when & then: 이름 일부 "직"도 재직을 찾는다
        assertThat(SearchKeywords.codesMatching(statuses, "직")).containsExactly(EmployeeStatus.ACTIVE);
    }

    // 2026-11-10 점검 L6: 단어마다 조건이 붙어 직원 목록은 단어 300개에 30초, 1000개면 StackOverflowError(500)였다.
    // 같은 단어는 하나로 세므로 반복 단어는 한도를 쓰지 않는다.
    @Test
    @DisplayName("서로 다른 단어는 10개까지 받고 11개부터 막는다")
    void acceptsUpToTenDistinctWordsAndRejectsEleven() {
        // given: 서로 다른 단어 10개, 11개, 같은 단어 20번
        String ten = words(10);
        String eleven = words(11);
        String repeated = "같은말 ".repeat(20);

        // when & then: 10개와 반복 단어는 통과, 11개는 한도 안내로 입력 오류
        assertThat(SearchKeywords.tokens(ten)).hasSize(10);
        assertThat(SearchKeywords.tokens(repeated)).containsExactly("같은말");
        assertThatThrownBy(() -> SearchKeywords.tokens(eleven))
                .isInstanceOf(BusinessException.class)
                .hasMessage("검색어는 100자, 단어 10개까지 입력할 수 있습니다.")
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
    }

    // 단어 수와 별개로 긴 한 단어(주소 길이 안의 수천 자)도 막는다. 앞뒤 공백은 길이에 넣지 않는다.
    @Test
    @DisplayName("검색어는 100자까지 받고 101자부터 막는다")
    void acceptsUpToHundredCharsAndRejectsMore() {
        // given: 100자 한 단어(앞뒤 공백 포함), 101자 한 단어
        String hundred = "  " + "가".repeat(100) + "  ";
        String hundredOne = "가".repeat(101);

        // when & then: 100자는 통과, 101자는 같은 안내로 입력 오류
        assertThat(SearchKeywords.tokens(hundred)).containsExactly("가".repeat(100));
        assertThatThrownBy(() -> SearchKeywords.tokens(hundredOne))
                .isInstanceOf(BusinessException.class)
                .hasMessage("검색어는 100자, 단어 10개까지 입력할 수 있습니다.");
    }

    private static String words(int count) {
        return java.util.stream.IntStream.rangeClosed(1, count).mapToObj(i -> "w" + i).collect(Collectors.joining(" "));
    }

    // 이스케이프하지 않으면 "50%"·"_" 가 아무 글자와 맞아 엉뚱한 결과가 잔뜩 나온다.
    @Test
    @DisplayName("LIKE 와일드카드 문자는 글자 그대로 찾도록 이스케이프한다")
    void escapesLikeWildcards() {
        // when & then: % 와 _ 앞에 \ 를 붙이고 앞뒤를 %로 감싼다
        assertThat(SearchKeywords.likePattern("50%")).isEqualTo("%50\\%%");
        assertThat(SearchKeywords.likePattern("a_b")).isEqualTo("%a\\_b%");
    }
}
