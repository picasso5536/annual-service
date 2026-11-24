package com.company.leave.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 관리자가 정한 이름 뒤 조사 고르기. 휴가 종류·경조사 규정·휴직 종류 이름이 받침으로 끝나면
 * "대체휴일는"처럼 틀린 안내가 나갔다(2026-11-24 사용자 요청으로 고침). 와/과 는 자동 작업 이름표("공휴일 동기화(매일 00:10)")
 * 뒤에 쓰며 괄호 앞 말에 맞춘다(2026-11-24 최종 점검 L4).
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

    // 자동 작업 시각 겹침 안내에 쓴다. ㄹ 받침도 "과"다(으로/로와 달리 ㄹ 을 받침 없음처럼 다루지 않는다)
    @Test
    @DisplayName("와/과: 받침이 있으면 ㄹ 받침까지 과, 없으면 와, 한글로 끝나지 않으면 둘 다")
    void comitativeFollowsFinalConsonantIncludingRieul() {
        // when & then: 받침 없음 / ㄹ 받침 / ㅇ 받침 / 영문
        assertThat(KoreanParticles.comitative("공휴일 동기화")).isEqualTo("공휴일 동기화와");
        assertThat(KoreanParticles.comitative("연차 부여·소멸")).isEqualTo("연차 부여·소멸과");
        assertThat(KoreanParticles.comitative("연차 촉진 자동 발송")).isEqualTo("연차 촉진 자동 발송과");
        assertThat(KoreanParticles.comitative("Refresh")).isEqualTo("Refresh와(과)");
    }

    // 작업 이름표는 "공휴일 동기화(매일 00:10)"처럼 시각을 괄호로 덧붙인다. 괄호 안은 읽지 않는 덧붙임이라 조사는 괄호 앞 말에
    // 맞춘다(2026-11-24 최종 점검 L4: 전에는 늘 "과"라 "공휴일 동기화(매일 00:10)과"가 나갔다).
    @Test
    @DisplayName("작업 이름표 뒤 와/과는 괄호 앞 말에 맞춘다")
    void comitativeAfterLabelFollowsWordBeforeParenthesis() {
        // when & then: 받침 없음 / 받침 있음 / 여러 작업을 이은 이름표(마지막 작업 기준) / 괄호 없는 이름 / 괄호 앞이 영문
        assertThat(KoreanParticles.comitativeAfterLabel("공휴일 동기화(매일 00:10)"))
                .isEqualTo("공휴일 동기화(매일 00:10)와");
        assertThat(KoreanParticles.comitativeAfterLabel("자동 백업(매일 02:00)")).isEqualTo("자동 백업(매일 02:00)과");
        assertThat(KoreanParticles.comitativeAfterLabel("공휴일 동기화(매일 00:10)·연차 부여·소멸(매일 00:10)"))
                .isEqualTo("공휴일 동기화(매일 00:10)·연차 부여·소멸(매일 00:10)과");
        assertThat(KoreanParticles.comitativeAfterLabel("자동 백업")).isEqualTo("자동 백업과");
        assertThat(KoreanParticles.comitativeAfterLabel("Backup(02:00)")).isEqualTo("Backup(02:00)와(과)");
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
