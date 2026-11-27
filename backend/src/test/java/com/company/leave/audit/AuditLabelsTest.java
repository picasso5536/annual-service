package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.search.SearchKeywords;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그의 동작·대상 한글 표시 이름. 모르는 코드는 코드 그대로 보여 준다.
 *
 * <p>DB 에는 코드(POST, leave-requests)로 저장하고 화면에 보일 때만 한글로 바꾼다. 새 엔드포인트를 만들고 이름을 빠뜨려도
 * 기록이 사라지거나 빈칸이 되지 않게 코드 그대로 보여 준다. 근거: CLAUDE.md "Audit log"(엔드포인트를 더하면 AuditLabels 도).
 */
@DisplayName("이벤트 로그에서 동작·대상 코드를 한글로 변환")
class AuditLabelsTest {

    // HTTP 메서드, 경로 끝 동사, 서비스가 직접 남기는 코드(LOGIN 등) 모두 한 표에서 바뀌어야 한다.
    @Test
    @DisplayName("동작 코드를 한글로 바꾼다")
    void translatesActionCodesToKorean() {
        // when & then: POST → 생성, cancel_reject → 취소 반려, self_approve → 자가 승인, LOGIN → 로그인, LOGOUT → 로그아웃
        assertThat(AuditLabels.action("POST")).isEqualTo("생성");
        assertThat(AuditLabels.action("cancel_reject")).isEqualTo("취소 반려");
        assertThat(AuditLabels.action("self_approve")).isEqualTo("자가 승인");
        assertThat(AuditLabels.action("LOGIN")).isEqualTo("로그인");
        assertThat(AuditLabels.action("LOGOUT")).isEqualTo("로그아웃");
    }

    // 사용자 테스트(S23-38): 휴직 중 로그인 거부가 "LOGIN" 으로 남아 "휴직"으로 검색되지 않았다. "휴직"은 암호화된 상세에만 있고
    // 상세는 검색하지 않는다. 동작 이름표로 찾히게 코드를 따로 둔다.
    @Test
    @DisplayName("휴직 중 로그인 거부는 휴직·로그인·로그인 거부 어느 말로도 동작 이름표가 찾힌다")
    void absenceLoginRefusalLabelMatchesSearchWords() {
        // when & then: 이름표 "로그인 거부(휴직 중)"
        assertThat(AuditLabels.action(AuditLabels.LOGIN_ABSENCE_BLOCKED)).isEqualTo("로그인 거부(휴직 중)");
        // when & then: "휴직"·"로그인"·"로그인 거부" 검색어가 모두 이 코드를 고른다
        for (String word : new String[] {"휴직", "로그인", "로그인 거부"}) {
            assertThat(SearchKeywords.codesMatching(AuditLabels.ACTIONS, word))
                    .as(word).contains(AuditLabels.LOGIN_ABSENCE_BLOCKED);
        }
    }

    // 보안 점검 2026-10-28 L7: 인사관리자의 본인 휴가 강제 등록은 따로 남기므로 이벤트 로그에서 한글로 찾을 수 있어야 한다.
    @Test
    @DisplayName("본인 휴가 강제 등록 기록은 한글 이름으로 보인다")
    void selfForceRegisterShowsKoreanLabel() {
        // when & then: self_register → 본인 휴가 강제 등록
        assertThat(AuditLabels.action("self_register")).isEqualTo("본인 휴가 강제 등록");
    }

    // 공휴일 반영 기록은 서비스가 직접 남기는 코드라 이름이 없어 화면에 HOLIDAY_ADJUST·leave_request 가 그대로 보였다(2026-11-06).
    @Test
    @DisplayName("공휴일 반영 기록은 동작·대상이 한글 이름으로 보인다")
    void holidayAdjustShowsKoreanLabels() {
        // when & then: HOLIDAY_ADJUST → 공휴일 반영, leave_request → 휴가 신청
        assertThat(AuditLabels.action("HOLIDAY_ADJUST")).isEqualTo("공휴일 반영");
        assertThat(AuditLabels.resource("leave_request")).isEqualTo("휴가 신청");
    }

    // 2026-11-23 UI 테스트 피드백: 처음 관리 계정의 아이디·비밀번호 변경 기록은 "처음 관리 계정 변경"으로 보였는데,
    // 사용자가 알아보기 쉬운 "초기 계정 설정"으로 바꾸기로 했다.
    @Test
    @DisplayName("처음 관리 계정의 아이디·비밀번호 변경 기록은 초기 계정 설정으로 보인다")
    void initialAccountShowsInitialAccountSetupLabel() {
        // when & then: initial_account → 초기 계정 설정
        assertThat(AuditLabels.action("initial_account")).isEqualTo("초기 계정 설정");
    }

    // 대상은 URL 의 /api 다음 칸이라 영어 경로 이름이다. 화면에는 한글로 보여야 한다.
    @Test
    @DisplayName("대상 코드를 한글로 바꾼다")
    void translatesEntityCodesToKorean() {
        // when & then: leave-requests → 휴가 신청, policy → 정책
        assertThat(AuditLabels.resource("leave-requests")).isEqualTo("휴가 신청");
        assertThat(AuditLabels.resource("policy")).isEqualTo("정책");
    }

    // 표에 없는 코드에서 예외가 나거나 빈 값이 되면 이벤트 로그 화면 전체가 깨진다.
    @Test
    @DisplayName("모르는 코드는 그대로 보여주고 대상이 없으면 null 이다")
    void unknownCodeShownAsIsAndNullEntityIsNull() {
        // when & then: 모르는 코드는 코드 그대로, 대상이 없으면 null
        assertThat(AuditLabels.action("unknown_action")).isEqualTo("unknown_action");
        assertThat(AuditLabels.resource("unknown-resource")).isEqualTo("unknown-resource");
        assertThat(AuditLabels.resource(null)).isNull();
    }
}
