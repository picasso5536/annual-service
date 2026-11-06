package com.company.leave.common.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.audit.AuditLabels;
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
        // when & then: 일부 글자("로그")도, 띄어쓰기 없이 쓴 이름("강제취소")도 코드로 찾고, 없는 말은 빈 결과
        assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, "로그인")).containsExactly("LOGIN");
        assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, "로그")).containsExactlyInAnyOrder("LOGIN", "LOGOUT");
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
    @DisplayName("상태는 재직 휴직 퇴사로 찾는다")
    void findsStatusByActiveLeaveResignedLabels() {
        // given: 상태 코드 → 한글 이름 표
        Map<EmployeeStatus, String> statuses = Arrays.stream(EmployeeStatus.values())
                .collect(Collectors.toMap(Function.identity(), EmployeeStatus::label));
        // when & then: "퇴사"는 퇴사만, "직"은 재직·휴직 둘 다
        assertThat(SearchKeywords.codesMatching(statuses, "퇴사")).containsExactly(EmployeeStatus.RESIGNED);
        assertThat(SearchKeywords.codesMatching(statuses, "직")).containsExactlyInAnyOrder(
                EmployeeStatus.ACTIVE, EmployeeStatus.ON_LEAVE);
    }

    // 이스케이프하지 않으면 "50%"·"_" 가 아무 글자와 맞아 엉뚱한 결과가 잔뜩 나온다.
    @Test
    @DisplayName("LIKE 와일드카드 문자는 글자 그대로 찾도록 이스케이프한다")
    void escapesLikeWildcards() {
        // when & then: % 와 _ 앞에 \ 를 붙이고 앞뒤를 %로 감싼다
        assertThat(SearchKeywords.likePattern("50%")).isEqualTo("%50\\%%");
        assertThat(SearchKeywords.likePattern("a_b")).isEqualTo("%a\\_b%");
    }

    // 검색에 쓰는 한글 이름과 응답에 붙는 한글 이름이 같은 표(AuditLabels)에서 나와야 보이는 대로 찾을 수 있다.
    // (AuditLabelsTest 와 거의 같은 검사다)
    @Test
    @DisplayName("이벤트 로그 응답에는 한글 표시 이름이 함께 간다")
    void auditLogResponseIncludesKoreanLabels() {
        // when & then: LOGOUT → 로그아웃, 모르는 코드는 그대로, leave-requests → 휴가 신청, 대상 없음은 null
        assertThat(AuditLabels.action("LOGOUT")).isEqualTo("로그아웃");
        assertThat(AuditLabels.action("unknown_action")).isEqualTo("unknown_action");
        assertThat(AuditLabels.resource("leave-requests")).isEqualTo("휴가 신청");
        assertThat(AuditLabels.resource(null)).isNull();
    }
}
