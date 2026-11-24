package com.company.leave.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 관리자가 정한 이름 뒤 조사 고르기. 휴가 종류·경조사 규정·휴직 종류 이름이 받침으로 끝나면
 * "대체휴일는"처럼 틀린 안내가 나갔다(2026-11-24 사용자 요청으로 고침).
 */
@DisplayName("이름 뒤 조사 고르기")
class KoreanParticlesTest {

    // 기본 종류(연차·병가 등)는 받침이 없고, 관리자가 만드는 이름은 받침으로 끝날 수 있다
    @Test
    @DisplayName("은/는: 받침이 있으면 은, 없으면 는")
    void topicFollowsFinalConsonant() {
        // when & then: 받침 없음 / 받침 있음
        assertThat(KoreanParticles.topic("병가")).isEqualTo("병가는");
        assertThat(KoreanParticles.topic("대체휴일")).isEqualTo("대체휴일은");
    }

    // 승인 문장 "신청자의 OO가 연차 기산일을 걸쳐"에 쓰인다
    @Test
    @DisplayName("이/가: 받침이 있으면 이, 없으면 가")
    void subjectFollowsFinalConsonant() {
        // when & then: 받침 없음 / 받침 있음
        assertThat(KoreanParticles.subject("병가")).isEqualTo("병가가");
        assertThat(KoreanParticles.subject("육아시간")).isEqualTo("육아시간이");
    }

    // ㄹ 받침은 "으로"가 아니라 "로"다(대체휴일로). 틀리기 쉬운 경계라 따로 본다
    @Test
    @DisplayName("으로/로: 받침이 없거나 ㄹ 받침이면 로, 다른 받침이면 으로")
    void instrumentalTreatsRieulLikeNoConsonant() {
        // when & then: 받침 없음 / ㄹ 받침 / ㄴ 받침
        assertThat(KoreanParticles.instrumental("병가")).isEqualTo("병가로");
        assertThat(KoreanParticles.instrumental("대체휴일")).isEqualTo("대체휴일로");
        assertThat(KoreanParticles.instrumental("육아시간")).isEqualTo("육아시간으로");
    }

    // 영문·숫자·괄호로 끝나는 이름은 받침을 알 수 없으므로 두 조사를 함께 적는다(예전 "은(는)" 문구와 같다)
    @Test
    @DisplayName("한글로 끝나지 않는 이름은 두 조사를 함께 적는다")
    void nonHangulEndingShowsBoth() {
        // when & then: 괄호·영문으로 끝나는 이름
        assertThat(KoreanParticles.topic("장기 휴직(개월)")).isEqualTo("장기 휴직(개월)은(는)");
        assertThat(KoreanParticles.subject("Refresh")).isEqualTo("Refresh이(가)");
        assertThat(KoreanParticles.instrumental("Refresh")).isEqualTo("Refresh(으)로");
    }
}
